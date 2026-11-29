# Andiuse

A 100% free, offline, open-source Universal Assistive Agent for Android designed for users with motor, visual, and cognitive impairments. Andiuse follows natural-language requests by reading the current screen, performing on-device neural reasoning with a user-selected Liquid Foundation Model (LFM2 700M, LFM2.5 1.2B Instruct QAD Q4, or LFM3 1.7B QAD Q4) paired with Needle 3 121M for grammar-constrained function calling, executing native Accessibility Service gestures and actions, and checking the result.

Current build: **0.6.0** (Android version code **24**, package `com.nealware.andiuse`).

Turnkey offline operation:
- **Zero ADB / Wireless Pairing**: Runs purely through Android's standard Accessibility Service (`dispatchGesture` and `AccessibilityNodeInfo.performAction`). No developer settings or computer required.
- **Two-Stage On-Device Brain**:
  - **Reasoning & Planning**: User-selected **LFM2 700M** (`Q4_0`), **LFM2.5 1.2B Instruct** (`QAD-Q4_0`), or **LFM3 1.7B** (`QAD-Q4_0`, thinking disabled by default and enabled selectively) via `llama.cpp` (`com.llamatik:library`).
  - **Function Calling**: **Needle 3 121M** (`.cact`) via Cactus (`com.cactuscompute:cactus`) with `InferenceMode.LOCAL`.
  - **Device Capability Detection & Local Benchmarking**: Recommends a compatible model from hardware specs and verifies actual tokens/sec and tool-call latency on-device.
  - **Selective Download**: Downloads only Needle 3 and the chosen LFM model; 100% offline thereafter with zero cloud inference, API keys, or monetization.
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

- `app/src/main/java/agent/brain/`: `LocalAgentLlmClient` (Needle 3 + LFM orchestrator), `ModelCatalog`, `DeviceCapabilityDetector`, `ModelManager`, `LocalModelBenchmark`, `IntentEnricher`, and `AgentOrchestrator`.
- `app/src/main/java/agent/action/`: `ActionExecutor` (native A11y click, input, scroll gestures).
- `app/src/main/java/agent/perception/`: `ScreenParser` (interactive node tree).
- `app/src/main/java/com/nealware/andiuse/`: `AdbMainActivity` (Compose UI), `AdbRuntime`, accessibility service, overlay, and panic stop monitor.

## Validation

Run automated verification:

```powershell
./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```
