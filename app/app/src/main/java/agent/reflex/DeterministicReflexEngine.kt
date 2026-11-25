package agent.reflex

import agent.model.*
import android.graphics.Rect

sealed class ReflexResult {
    data class ExecuteImmediately(val action: ActionStep, val reason: String) : ReflexResult()
    object DeferToBrain : ReflexResult()
}

class DeterministicReflexEngine {

    fun evaluate(
        snapshot: PerceptionSnapshot,
        currentCheckpoint: StateCheckpoint?,
        lastAction: ActionStep?
    ): ReflexResult {
        // REFLEX 1: Active App Launch Settle Guard
        // If an app launch was initiated but the foreground is still SystemUI or Launcher,
        // do NOT call the LLM. Yield a local wait/no-op action.
        if ((lastAction is ActionStep.LaunchApp || lastAction?.actionType == ActionType.LAUNCH_APP) && 
            (snapshot.foregroundPackage == "com.android.systemui" || snapshot.interactiveNodes.isEmpty())) {
            return ReflexResult.ExecuteImmediately(
                ActionStep.Wait(300),
                "App launch in transit; waiting for window surface to settle"
            )
        }

        // REFLEX 2: Child Thread / Deep View Escape Reflex
        // If checkpoint requires an inbox or top-level list, but the app resumed into a child chat/detail view,
        // immediately click the navigate-up / back arrow without asking the cloud.
        val needsTopLevel = currentCheckpoint?.goal?.contains("inbox", ignoreCase = true) == true ||
                            currentCheckpoint?.goal?.contains("conversation list", ignoreCase = true) == true ||
                            currentCheckpoint?.goal?.contains("classes", ignoreCase = true) == true

        if (needsTopLevel) {
            val backNavNode = snapshot.interactiveNodes.firstOrNull { node ->
                node.contentDescription?.contains("Navigate up", ignoreCase = true) == true ||
                node.contentDescription?.contains("Back", ignoreCase = true) == true ||
                node.resId?.endsWith("action_bar_root") == true ||
                node.resId?.endsWith("back_button") == true
            }
            // Ensure we are actually on a detail screen (not the root activity)
            if (backNavNode != null && snapshot.interactiveNodes.none { it.text?.contains("Messages", ignoreCase = true) == true || it.text?.contains("Chats", ignoreCase = true) == true }) {
                return ReflexResult.ExecuteImmediately(
                    ActionStep.Tap(backNavNode.id),
                    "Reflex: Auto-navigating up to reach top-level inbox"
                )
            }
        }

        // REFLEX 3: Standard System & Safety Confirmation Dialogs
        if (snapshot.isModalDialog) {
            val isForceStop = currentCheckpoint?.goal?.contains("Force stop", ignoreCase = true) == true
            val isDeleteAlarm = currentCheckpoint?.goal?.contains("delete", ignoreCase = true) == true
            
            if (isForceStop || isDeleteAlarm) {
                val confirmNode = snapshot.interactiveNodes.firstOrNull { node ->
                    node.text.equals("OK", ignoreCase = true) ||
                    node.text.equals("Force stop", ignoreCase = true) ||
                    node.text.equals("Delete", ignoreCase = true)
                }
                if (confirmNode != null) {
                    return ReflexResult.ExecuteImmediately(
                        ActionStep.Tap(confirmNode.id),
                        "Reflex: Auto-confirming modal dialog for target action"
                    )
                }
            }
        }

        // REFLEX 4: Search Box Submit
        // If the immediate preceding action was typing into a search field with submitEnter = true,
        // and the soft keyboard is still visible, fire IME_ACTION / Enter immediately.
        if ((lastAction is ActionStep.TypeText || lastAction?.actionType == ActionType.TYPE_TEXT) && 
            (lastAction?.submitEnter == true) && snapshot.isImeVisible) {
            return ReflexResult.ExecuteImmediately(
                ActionStep.PressImeAction,
                "Reflex: Auto-submitting search query via IME"
            )
        }

        // No mechanical reflex matches -> Defer to the LLM Brain
        return ReflexResult.DeferToBrain
    }
}
