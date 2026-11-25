package agent.brain

import agent.model.*
import agent.perception.ScreenParser
import agent.supervisor.SelfHealingSupervisor
import android.graphics.Rect
import org.junit.Assert.*
import org.junit.Test

class BenchmarkExecutionTest {

    @Test
    fun testMessagesBenchmarkExecutionFlow() {
        val supervisor = SelfHealingSupervisor()
        val userPrompt = "open Messages and tell me who I still need to respond to"

        // --- Turn 1: Initial Launch ---
        val step1 = 1
        val turn0Snapshot = ScreenParser.buildPerceptionSnapshot(
            windowPackageName = "com.google.android.apps.nexuslauncher",
            windowTitle = "Home",
            allNodes = emptyList(),
            imeActive = false,
            imeBounds = null,
            displayWidth = 1080,
            displayHeight = 2400,
            supervisor = supervisor
        )

        val gearTurn1 = selectGear(
            turnIndex = step1 - 1,
            hasScreenshot = false,
            readabilityScore = turn0Snapshot.readabilityScore,
            lastActionFailed = false,
            isFinalVerificationCandidate = false
        )
        // Fix 1: Turn 1 must use SMART_FLASH for high-intelligence decomposition + action
        assertEquals(AgentGear.SMART_FLASH, gearTurn1)
        assertEquals(128, gearTurn1.thinkingBudget)
        assertEquals("gemini-3.5-flash", gearTurn1.modelId)

        // Mock Turn 1 Decision (merged planning + open Messages)
        val turn1Decision = AgentDecision(
            checkpoints = listOf(
                StateCheckpoint(1, "Open Messages app", "IN_PROGRESS"),
                StateCheckpoint(2, "Inspect conversation list for unread/unanswered messages", "PENDING"),
                StateCheckpoint(3, "Identify who needs a response", "PENDING")
            ),
            scratchpad = "Launching Messages to check recent conversations.",
            taskStatus = TaskStatus.IN_PROGRESS,
            statusReason = "Opening Messages",
            requestScreenshot = false,
            actionChain = listOf(
                ActionStep(
                    actionType = ActionType.LAUNCH_APP,
                    appQuery = "Messages"
                )
            )
        )
        assertEquals(3, turn1Decision.checkpoints.size)
        assertEquals(1, turn1Decision.actionChain.size)
        assertEquals(ActionType.LAUNCH_APP, turn1Decision.actionChain[0].actionType)
        assertEquals("Messages", turn1Decision.actionChain[0].appQuery)

        // Rolling action history update (Fix 4)
        val actionHistory = mutableListOf<String>()
        val step1Summary = "open_app(\"Messages\") -> Hash changed"
        actionHistory.add("Step 1: $step1Summary")
        assertEquals(1, actionHistory.size)

        // --- Turn 2: Messages Conversation List Parsing ---
        val step2 = 2
        val messagesNodes = mutableListOf<SemanticNode>()
        val rv = SemanticNode(
            id = 1,
            resId = "list",
            className = "androidx.recyclerview.widget.RecyclerView",
            text = null,
            contentDescription = "Conversation list",
            bounds = Rect(0, 297, 960, 2142),
            isClickable = false,
            isEditable = false,
            isCheckable = false,
            isChecked = false,
            isScrollable = true,
            isEnabled = true,
            isFocused = false,
            packageName = "com.google.android.apps.messaging"
        )
        messagesNodes.add(rv)

        fun addRow(rowId: Int, name: String, snippet: String, time: String, unread: String? = null) {
            val row = SemanticNode(
                id = rowId,
                resId = "swipeableContainer",
                className = "android.view.ViewGroup",
                text = null,
                contentDescription = null,
                bounds = Rect(0, 300, 960, 480),
                isClickable = true,
                isEditable = false,
                isCheckable = false,
                isChecked = false,
                isScrollable = false,
                isEnabled = true,
                isFocused = false,
                packageName = "com.google.android.apps.messaging",
                parent = rv
            )
            rv.children.add(row)
            messagesNodes.add(row)

            val n = SemanticNode(id = rowId + 1, resId = "conversation_name", className = "android.widget.TextView", text = name, contentDescription = null, bounds = Rect(0, 0, 100, 50), isClickable = false, isEditable = false, isCheckable = false, isChecked = false, isScrollable = false, isEnabled = true, isFocused = false, packageName = "com.google.android.apps.messaging", parent = row)
            val s = SemanticNode(id = rowId + 2, resId = "conversation_snippet", className = "android.widget.TextView", text = snippet, contentDescription = null, bounds = Rect(0, 50, 100, 100), isClickable = false, isEditable = false, isCheckable = false, isChecked = false, isScrollable = false, isEnabled = true, isFocused = false, packageName = "com.google.android.apps.messaging", parent = row)
            val t = SemanticNode(id = rowId + 3, resId = "conversation_timestamp", className = "android.widget.TextView", text = time, contentDescription = null, bounds = Rect(100, 0, 150, 50), isClickable = false, isEditable = false, isCheckable = false, isChecked = false, isScrollable = false, isEnabled = true, isFocused = false, packageName = "com.google.android.apps.messaging", parent = row)
            row.children.add(n); messagesNodes.add(n)
            row.children.add(s); messagesNodes.add(s)
            row.children.add(t); messagesNodes.add(t)

            if (unread != null) {
                val u = SemanticNode(id = rowId + 4, resId = "unread_badge", className = "android.widget.TextView", text = unread, contentDescription = null, bounds = Rect(100, 50, 150, 100), isClickable = false, isEditable = false, isCheckable = false, isChecked = false, isScrollable = false, isEnabled = true, isFocused = false, packageName = "com.google.android.apps.messaging", parent = row)
                row.children.add(u); messagesNodes.add(u)
            }
        }

        addRow(10, "Balcfd Balaclava", "You: ah oaky i love you", "28 min")
        addRow(20, "Dad", "You: Test", "Sat")
        addRow(30, "Miles Olen", "You: I'm at the e", "Draft")
        addRow(40, "Mom Neal", "Remember the gym on campus is FREE!!!", "Sat", "1")
        addRow(50, "Father Neal", "You: Image", "Sat")
        addRow(60, "Ballista Stafford", "Image", "Sat", "2")
        addRow(70, "Aiden Peer Coach", "Yo, Zachary! Heads up about these deadlines...", "Fri")

        val turn2Snapshot = ScreenParser.buildPerceptionSnapshot(
            windowPackageName = "com.google.android.apps.messaging",
            windowTitle = "Messages",
            allNodes = messagesNodes,
            imeActive = false,
            imeBounds = null,
            displayWidth = 960,
            displayHeight = 2142,
            supervisor = supervisor
        )

        // Fix 3: Grouped list rows verify
        assertEquals(7, turn2Snapshot.rowContainers.size)
        assertTrue(turn2Snapshot.labeledInteractiveNodes >= 5)
        assertEquals(1.0f, turn2Snapshot.readabilityScore, 0.001f)

        // Fix 3: Automatic screenshot disabled!
        val autoVisionDisabled = turn2Snapshot.labeledInteractiveNodes >= 5 && turn2Snapshot.readabilityScore >= 0.75f
        assertTrue(autoVisionDisabled)

        // Fix 1: Turn 2 Gear selection on data extraction candidate
        val isFinalCandidate = listOf("tell me", "who", "what").any { userPrompt.contains(it, ignoreCase = true) }
        val gearTurn2 = selectGear(
            turnIndex = step2 - 1,
            hasScreenshot = false,
            readabilityScore = turn2Snapshot.readabilityScore,
            lastActionFailed = false,
            isFinalVerificationCandidate = isFinalCandidate
        )
        assertEquals(AgentGear.SMART_FLASH, gearTurn2)

        // Turn 2 Decision: completes task directly from the grouped row perception tree!
        val turn2Decision = AgentDecision(
            checkpoints = listOf(
                StateCheckpoint(1, "Open Messages app", "DONE"),
                StateCheckpoint(2, "Inspect conversation list for unread/unanswered messages", "DONE"),
                StateCheckpoint(3, "Identify who needs a response", "DONE")
            ),
            scratchpad = "Found unanswered incoming messages: Mom Neal (1 unread reminder), Ballista Stafford (2 unread images), and Aiden Peer Coach (deadlines notice).",
            taskStatus = TaskStatus.COMPLETE,
            statusReason = "You still need to respond to Mom Neal, Ballista Stafford, and Aiden Peer Coach.",
            requestScreenshot = false,
            actionChain = emptyList()
        )

        assertEquals(TaskStatus.COMPLETE, turn2Decision.taskStatus)
        assertTrue(turn2Decision.statusReason.contains("Mom Neal"))
        assertTrue(turn2Decision.statusReason.contains("Ballista Stafford"))
        assertTrue(turn2Decision.statusReason.contains("Aiden Peer Coach"))
    }
}
