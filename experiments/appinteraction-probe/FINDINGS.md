# App Interaction on Android 17 QPR2 (API 37.2) — probe findings

Date: 2026-10-27
Author: research subagent
Workspace: `experiments/appinteraction-probe/`

---

## Verdict (short)

| Capability | Verdict | Why |
|---|---|---|
| (a) Launch another app via App Interaction | **Refuted** | The framework has no launch API. `AppInteractionSession` exposes only `update`/`close`/lifecycle; the only `IntentSender` in the flow launches the *consent UI*, not the target app. |
| (b) Capture the target app's screen via App Interaction | **Refuted** | No pixel/surface/display API anywhere in the surface. `AppInteractionSession` has no screenshot method and no `InputManager`/`Surface`/`VirtualDisplay`/`MediaProjection` accessor. Hidden `AppInteractionAccessServiceInterface` is access-control only. |
| (c) Inject taps/swipes/text via App Interaction | **Refuted** | Same: no input API. Injection exists only in the separate, `@Hide`, `signature\|privileged` **Computer Control** framework (`android.companion.virtual.computercontrol`). |
| Consent/allow-list layer itself | **Confirmed shipped, but not wired on the stock 37.2 image** | Classes and the history provider exist and the Settings UI launches, but `app_interaction` binder is absent, `getSystemService()` returns `null`, and `MANAGE_APP_INTERACTION_ACCESS` is not even a declared permission on this build. |

**One-line answer:** App Interaction is a *user-consent + audit* layer for pre-existing automation providers (App Functions and Computer Control). It does not itself launch, capture, or inject, and on the shipping 37.2 AOSP/Google emulator image a normal third-party app cannot even obtain the manager (`null`), let alone create a session.

---

## Environment verified

```
ro.build.version.sdk        = 37
ro.build.version.sdk_full   = 37.2          <-- QPR2
ro.build.version.release    = 17
ro.build.fingerprint        = google/sdk_gphone16k_x86_64/emu64xa16k:17/CP41.260831.007/16416850:userdebug/dev-keys
ro.build.type               = userdebug
```

AVD: `appinteraction-372` (system image `system-images;android-37.2;google_apis_ps16k;x86_64`, pixel_9_pro profile), headless, port 5590.

---

## 1. What the framework actually is

`android/app/AppInteractionSession.java` (SDK sources for android-37.2, copied to `evidence/AppInteractionSession.java`):

- Line 46-53 (class javadoc): *"The session is used to associate app interactions with a continuous context. For example, a session can be used to keep track of the user consent for the lifetime of the session… if they need to access the same apps twice during that thread, they don't need to ask permission twice."*
- Line 63: `public final class AppInteractionSession implements AutoCloseable`
- Line 86: the **only** state is `private final IAppInteractionSession mSession;` — a pure binder token.

`android/app/AppInteractionAccessInfo.java` (the model behind Settings) has exactly three properties:

```
L88: public boolean isAppFunctionSupported()
L93: public boolean isComputerControlSupported()
L99: public int getAccessFlags()
```

So the consent record says: *"interactor X may use App Functions and/or Computer Control against target Y."* It is a grant record, not an automation engine.

`android/app/AppInteractionAccessServiceInterface.java` (hidden) confirms this — its entire surface is:

```
int checkAccess(interactor, target, userId)
IntentSender createRequestAccessIntentSender(interactor, targets[], userId, displayId, executor, callback)
int getAccessFlags(...) / boolean updateAccessFlags(...)
List<String> getInteractorPackageNames(userId)
Map<String,Integer> getInteractorAccessFlags(pkg,userId) / getTargetAccessFlags(pkg,userId)
AppInteractionAccessInfo getAccessInfo(...)
void onUserStarting(int) / addOnAccessChangedListener(...) / removeOnAccessChangedListener(...)
```

No pixels, no input, no display, no surface, no launch.

---

## 2. The real public method list of `AppInteractionSession` (37.2)

From `javap -public` against `platforms/android-37.2/android.jar` (and identical to the source):

```
public final class android.app.AppInteractionSession implements java.lang.AutoCloseable {
  public static final int CLOSE_REASON_CALLER_INITIATED;   // 2
  public static final int CLOSE_REASON_TIMEOUT;            // 1
  public static final int CLOSE_REASON_UNKNOWN;            // 0
  public void addLifecycleListener(java.util.concurrent.Executor,
                                   android.app.AppInteractionSession$LifecycleListener);
  public void close();
  public void removeLifecycleListener(android.app.AppInteractionSession$LifecycleListener);
  public void update(android.app.AppInteractionSession$UpdateParams,
                     java.util.concurrent.Executor,
                     android.os.OutcomeReceiver<java.lang.Void, android.app.AppInteractionException>);
}
```

Hidden members present in source but not in the SDK stub (`evidence/AppInteractionSession.java`):

```
L104: @Hide public IAppInteractionSession getInterface()   // raw AIDL token
L97 : @Hide AppInteractionSession(IAppInteractionSession session)
```

`IAppInteractionSession` AIDL is only `update`, `close`, `addLifecycleListener`, `removeLifecycleListener` (that is all `AppInteractionSession` calls on it: lines 124, 185, 210, 247). The AIDL files are not yet published on `android.googlesource.com` (404 on `main` and `android17-release`).

`CreateParams`/`UpdateParams` are buildable via public nested `Builder`s (verified with `javap`):

```
CreateParams.Builder: setOnStartIntentSenderCallback(Executor, Consumer<IntentSender>),
                      setTargetPackages(List<String>), setExtras(Bundle), build()
UpdateParams.Builder: setOnStartIntentSenderCallback(...), setAdditionalTargetPackages(List<String>),
                      setExtras(Bundle), build()
```

---

## 3. Permissions / protection levels

`createSession` itself carries **no `@RequiresPermission`**. Verbatim from `javap -v` on `android.jar`:

```
public void createSession(android.app.AppInteractionSession$CreateParams,
                          java.util.concurrent.Executor,
                          android.os.OutcomeReceiver<...>);
  RuntimeInvisibleParameterAnnotations:
        android.annotation.NonNull
        android.annotation.NonNull
        android.annotation.NonNull
```

Only `@UserHandleAware` (source L545). Contrast with the system-only getters in the same class, which all carry `@RequiresPermission(MANAGE_APP_INTERACTION_ACCESS)` (source L330, 358, 383, 400, 420, 442, 466, 496).

Protection levels decoded from the **shipped** `framework-res.apk` (`aapt2 dump xmltree ... --file AndroidManifest.xml`, saved as `framework-res-manifest.txt`):

| Permission | protectionLevel (raw) | Meaning | Declared on 37.2 image? |
|---|---|---|---|
| `android.permission.EXECUTE_APP_FUNCTIONS` | `0x00000000` | normal | yes |
| `android.permission.EXECUTE_APP_FUNCTIONS_SYSTEM` | `0x06000004` | signature + internal/role flags | yes |
| `android.permission.READ_APP_INTERACTION` | `0x00000102` | signature\|installer | yes |
| `android.permission.ACCESS_COMPUTER_CONTROL` | `0x00000014` | signature\|privileged | yes |
| `android.permission.MANAGE_COMPUTER_CONTROL_CONSENT` | `0x00000002` | signature | yes |
| `android.permission.MANAGE_APP_INTERACTION_ACCESS` | — | referenced by source, **not declared** | **no** |

Evidence for the last row:

```
$ adb shell pm grant com.example.appinteractionprobe android.permission.MANAGE_APP_INTERACTION_ACCESS
java.lang.IllegalArgumentException: Unknown permission android.permission.MANAGE_APP_INTERACTION_ACCESS

$ adb shell pm grant com.example.appinteractionprobe android.permission.READ_APP_INTERACTION
java.lang.SecurityException: Permission ... READ_APP_INTERACTION ... is not a changeable permission type
```

`MANAGE_APP_INTERACTION_ACCESS` is requested by GooglePermissionController's manifest but is not defined by the platform on this build, and `aapt2` shows no `app_interaction` permission node at all in framework-res.

`AppInteractionContract.getDeviceAssistancePackageNames()` is gated by `anyOf{EXECUTE_APP_FUNCTIONS, EXECUTE_APP_FUNCTIONS_SYSTEM, READ_APP_INTERACTION}` (source L179-190) and throws for an ordinary app (see probe log).

---

## 4. Runtime result on the 37.2 system image

Probe APK (Java, `com.example.appinteractionprobe`, no permissions, targetSdk 37) log (`evidence/probe-logcat.txt`):

```
I AIProbe : SDK_INT=37 RELEASE=17 FINGERPRINT=...CP41.260831.007...
I AIProbe : getSystemService("app_interaction") = null
I AIProbe : getSystemService(AppInteractionManager.class) = null
I AIProbe : ServiceManager.getService("app_interaction") = null
I AIProbe : getSystemServiceName(AppInteractionManager.class) = null
E AIProbe : getDeviceAssistancePackageNames threw java.lang.SecurityException: Caller does not have permission to get device assistance package names.
E AIProbe : RESULT: AppInteractionManager unavailable -> cannot createSession
```

`getSystemServiceName()` returning `null` is decisive: the class is **not registered in `SystemServiceRegistry`** on this build, so even a hidden binder would not be reachable through `Context`.

Other platform checks:

```
$ adb shell service list | grep -i interaction        -> only "voiceinteraction"
$ adb shell cmd app_interaction                       -> cmd: Can't find service: app_interaction
$ adb shell dumpsys app_interaction                   -> Can't find service: app_interaction
$ adb shell pm list packages | grep -i interaction    -> (nothing)
```

But parts of the feature **are** present and live:

- `framework.jar` contains `AppInteractionManager` / `AppInteractionSession` (string scan of `classes.dex`).
- `services.jar` contains `com.android.server.appinteraction.{AppInteractionService, AppInteractionServiceImpl, AppInteractionHistory, AppInteractionHistoryProvider, AppInteractionSQLiteHistory, ServiceConfig}` and `com.android.server.permission.access.appinteraction.{AppInteractionAccessService, AppInteractionAccessPolicy, AppInteractionAccessPersistence, AppInteractionAccessMigration}`.
- The history provider is registered and queryable:
  `dumpsys activity providers` → `android/com.android.server.appinteraction.AppInteractionHistoryProvider, authority=com.android.appinteraction.history`
  (query returns empty; it is single-user and feature-flagged by `android.app.appfunctions.flags.enable_app_interaction_api`, which `aflags list` shows **enabled**).
- Settings UI ships in the APEX Permission Controller (5 activities):
  ```
  com.google.android.permissioncontroller/com.android.permissioncontroller.appinteraction.ui.InteractorListActivity
  ...InteractorAccessActivity / TargetAccessActivity / ManageAccessActivity / RequestAccessActivity
  ```

**Interpretation:** consent/audit plumbing exists, but the `AppInteractionManager` service + `MANAGE_APP_INTERACTION_ACCESS` permission are compiled out / flag-disabled on `CP41.260831.007`. `aflags list` (3417 flags) contains `android.permission.flags.app_interaction_access_control_enabled` nowhere, while the string only survives inside `@FlaggedApi` annotations in the dex. Treat "enabled on retail 17 QPR2 devices" as **unknown**; it is definitively not enabled on the stock image I could test.

---

## 5. Where capture + injection actually live (and why a Play app cannot use it)

`android/companion/virtual/computercontrol/` (present in the 37.2 SDK sources):

- `ComputerControlSession.java` L74-75 → `@Hide public final class ComputerControlSession`
- `ComputerControlSessionParams.java` L34-37 → `@Hide`, `MAX_TARGET_PACKAGES = 6`
- `ComputerControlUiSnapshot.java` L44 → `@Hide` (this is the accessibility-tree snapshot)
- The session provides the UI snapshot + actions (`ACTION_GO_BACK`, taps/swipes/text via its `@Hide` methods) on a **virtual display**.
- Gated by `android.permission.ACCESS_COMPUTER_CONTROL`, protectionLevel `0x14` = **signature|privileged** (verified in framework-res on the image).

This matches the prior finding: Computer Control is OEM-preloaded-assistant-only (`signature|privileged`), max 6 targets, virtual display. App Interaction is the user-facing consent database that such an interactor must consult; it is not and does not become a public automation API.

---

## 6. What the "consent UI" looks like

There is no dialog in the normal flow. `MANAGE_APP_INTERACTION_ACCESS` opens a Settings-style list in Permission Controller.

- Screenshot: `experiments/appinteraction-probe/settings-manage-app-interaction.png`
- UI text (from `uiautomator dump`, `ui-settings.xml`):

```
"Digital assistant apps can interact with apps you allow to help you complete tasks"
"Digital assistants"
"No apps allowed"
```

So eligibility is framed as *digital assistants* (interactors), and on a clean device the list is empty — a freshly installed normal app does not appear and cannot appear without being classified as an interactor by the system.

---

## 7. Reproduction

```powershell
$sdk="C:\Users\zachn\AppData\Local\Android\Sdk"
# 1. SDK + image (canary channel)
& "$sdk\cmdline-tools\latest\bin\sdkmanager.bat" --channel=3 "platforms;android-37.2" "system-images;android-37.2;google_apis_ps16k;x86_64"
# 2. AVD (avdmanager prints spurious devices.xml errors but still creates it)
& "$sdk\cmdline-tools\latest\bin\avdmanager.bat" create avd -n appinteraction-372 -k "system-images;android-37.2;google_apis_ps16k;x86_64" -d pixel_9_pro --force
# 3. boot
& "$sdk\emulator\emulator.exe" -avd appinteraction-372 -port 5590 -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot
& "$sdk\platform-tools\adb.exe" -s emulator-5590 wait-for-device
# 4. build probe (no Gradle/Kotlin needed; Java + aapt2/javac/d8/apksigner)
& "$sdk\build-tools\36.0.0\aapt2.exe" link -o base.apk -I "$sdk\platforms\android-37.2\android.jar" --manifest src\AndroidManifest.xml --min-sdk-version 37 --target-sdk-version 37
javac -source 8 -target 8 -bootclasspath "$sdk\platforms\android-37.2\android.jar" -d classes src\MainActivity.java
& "$sdk\build-tools\36.0.0\d8.bat" --lib "$sdk\platforms\android-37.2\android.jar" --min-api 37 --output dex classes\*.class
# (add classes.dex to base.apk, zipalign -f 4, apksigner sign --ks %USERPROFILE%\.android\debug.keystore)
# 5. run
& "$sdk\platform-tools\adb.exe" -s emulator-5590 install -r probe.apk
& "$sdk\platform-tools\adb.exe" -s emulator-5590 logcat -c
& "$sdk\platform-tools\adb.exe" -s emulator-5590 shell am start -W -n com.example.appinteractionprobe/.MainActivity
& "$sdk\platform-tools\adb.exe" -s emulator-5590 logcat -d -s AIProbe
# 6. consent/Settings surface + screenshot
& "$sdk\platform-tools\adb.exe" -s emulator-5590 shell am start -a android.app.action.MANAGE_APP_INTERACTION_ACCESS
& "$sdk\platform-tools\adb.exe" -s emulator-5590 exec-out screencap -p > settings-manage-app-interaction.png
```

Artifacts in this folder: `probe.apk`, `src/`, `evidence/probe-logcat.txt`, `evidence/aflags.txt`,
`evidence/pm-permissions.txt`, `evidence/permissioncontroller-activities.txt`,
`framework-res-manifest.txt`, `framework.jar`, `services.jar`, `settings-manage-app-interaction.png`.

Deviation from the brief: the probe is Java, not Kotlin (no `kotlinc` on this machine); built with `aapt2`+`javac`+`d8`+`apksigner` rather than Gradle. Behaviourally identical.

---

## 8. What blocks a Play-distributed app

1. **No service on the shipping build.** `SystemServiceRegistry` has no `AppInteractionManager` entry, no `app_interaction` binder, `getSystemService()` returns `null`. Nothing to call.
2. **No permission to hold.** `MANAGE_APP_INTERACTION_ACCESS` is undefined on 37.2 (`Unknown permission`), so the privileged management half is unusable by anyone, including shell.
3. **Even if the service existed, it grants nothing by itself.** The session is a consent token consumed by App Functions / Computer Control. It exposes no capture or input surface.
4. **The actual automation APIs are closed.**
   - `ACCESS_COMPUTER_CONTROL` = signature|privileged (OEM assistant only), `ComputerControlSession` is `@Hide`.
   - `EXECUTE_APP_FUNCTIONS` is `normal`, but the platform requires the caller to be on a device allow-list: `config_defaultAppFunctionAgentAllowlist` and `config_executeAppFunctionsKnownSigners` are both **empty arrays** on the stock image (`aapt2 dump resources framework-res.apk`), so a Play app is not an eligible agent.
5. **Interactor status is a system classification.** The Settings list is titled "Digital assistants" and shows "No apps allowed"; there is no public API to enrol yourself as an interactor (`ACTION_REQUEST_APP_INTERACTION_ACCESS` is `@SystemApi`, source L122-125).

---

## 9. Open questions / cheapest next checks

- Whether any retail 17 QPR2 device enables `app_interaction` (would need a production fingerprint; the `aflags`-absent `app_interaction_access_control_enabled` suggests it is still pre-launch). Check: `adb shell getprop ro.build.fingerprint` + `service list | grep app_interaction` + `pm list permissions | grep MANAGE_APP_INTERACTION_ACCESS` on a Pixel with 17 QPR2.
- Whether the server checks `ROLE_ASSISTANT` / `config_appInteractionDeviceAssistancePackages`. That config array is **empty** on this image, so no package qualifies as "device assistance" out of the box.
- If the 37.2 branch is ever published (`refs/heads/android17-qpr2-release` currently 404s), reading `AppInteractionServiceImpl.createSession` would settle the server-side eligibility check. Today only `main` and `android17-release` are public, and both lack `AppInteractionManager.java` entirely.
