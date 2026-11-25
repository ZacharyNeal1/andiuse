# Andiuse

A 100% on-device, open-source Universal Assistive Agent for Android designed for users with motor, visual, and cognitive impairments. Andiuse follows natural-language requests by reading the current screen, performing on-device neural reasoning with FunctionGemma, executing native Accessibility Service gestures and actions, and checking the result.

Current build: **0.6.0** (Android version code **24**, package `com.nealware.andiuse`).

Turnkey offline operation:
- **Zero ADB / Wireless Pairing**: Runs purely through Android's standard Accessibility Service (`dispatchGesture` and `AccessibilityNodeInfo.performAction`). No developer settings or computer required.
- **On-Device Brain**: Pre-bundled **FunctionGemma 270M** executing locally via Google MediaPipe GenAI / LLM Inference API without cloud backends, API keys, or accounts.
- **Deterministic Intent Enrichment**: Pre-processes colloquial/vague instructions into grounded constraints (temporal time windows, contact aliases, boolean states) before prompting.
- **Instant Emergency Stop**: Hardware volume buttons and floating overlay stop cancel tasks immediately.

## Run

Open this root in Android Studio, or use JDK 17 and Android SDK 36:

```powershell
./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Setup & Usage

1. Accept the prominent accessibility disclosure.
2. In Setup, enable:
   - **Accessibility Service**: Reads screen controls and dispatches native gestures.
   - **Display over other apps**: Shows the soft task border overlay.
3. Type a task (e.g., *"clear morning alarms"* or *"open calculator"*) and tap Start.
4. Physical volume buttons act as an instant emergency abort at any time.

## Architecture

- `app/src/main/java/agent/brain/`: `LocalGemmaLlmClient` (MediaPipe GenAI runner), `IntentEnricher` (deterministic grounding), and `AgentOrchestrator`.
- `app/src/main/java/agent/action/`: `ActionExecutor` (native A11y click, input, scroll gestures).
- `app/src/main/java/agent/perception/`: `ScreenParser` (interactive node tree).
- `app/src/main/java/com/nealware/andiuse/`: `AdbMainActivity` (Compose UI), `AdbRuntime`, accessibility service, overlay, and panic stop monitor.

## Validation

Run automated verification:

```powershell
./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```
