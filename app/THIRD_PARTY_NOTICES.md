# Third-party notices

The Android application is `:app`. Its embedded, same-phone ADB transport is
`:phonebridge`; that module keeps the original Java/Kotlin package names. The
private model backend has its own package manifest and lockfile in `backend/`.
Original notices in retained source files remain applicable.

## Ghost screen reader

`GhostScreenReaderService.kt` adapts the native accessibility tree traversal from
[Ghost in the Droid Portal v1.5.1](https://github.com/ghost-in-the-droid/android-agent/blob/v1.5.1/portal/app/src/main/java/com/ghostinthedroid/portal/GhostAccessibilityService.kt).
Copyright (c) 2026 Ghost in the Droid Contributors, MIT license. Full license:
`third_party/ghost/LICENSE`, also packaged in `assets/licenses/ghost-in-the-droid.txt`.
The adaptation is read-only, bounded and password-redacting. Portal's HTTP server,
WebRTC, automatic permission acceptance, keyboard and desktop MCP are not embedded.

## Embedded ADB source

The attributed Java source in `phonebridge/src/main/java/io/github/muntashirakon/adb/`
comes from [libadb-android](https://github.com/MuntashirAkon/libadb-android), version
3.1.1, commit `c849886ebc6d48e7b46d967e78a6bb65c90c3b74` (2025-12-08). Its `COPYING`
offers GPL-3.0-or-later OR Apache-2.0; this project selects Apache-2.0 where offered.
Individual files retain BSD-3-Clause and MIT notices, including Cameron Gutman's
ADB stream/protocol work. Full upstream license texts are in `third_party/libadb/`.

The retained local changes provide bounded TCP connection, stream opening and
connection shutdown; safe stream EOF/draining; atomic stream IDs for concurrent
command and volume-monitor streams; TLS-only authentication; reuse of the app-owned
identity; cancellable pairing with worker-owned native cleanup; removal of peer-info
debug output; and mandatory bundled Conscrypt with no private-platform TLS exporter
fallback. The module was previously named `adbbridge`; its transport source is
retained from the working Andiuse implementation.

Upstream pairing comments credit Shizuku's implementation. A copy of its Apache-2.0
license is retained in `third_party/shizuku/LICENSE`. No Shizuku service, manager or
IPC transport is included. No LADB source was copied. Original application Kotlin
sources are provided under the root Apache-2.0 license.

## Android dependencies

| Component | Declared version/source | License or terms record |
| --- | --- | --- |
| SPAKE2 Android | `com.github.MuntashirAkon.spake2-java:spake2-android:2.2.1`, commit `7615ddd680b990e14513ebb66eac4cb0dbf82464` | LGPL-3.0; exact source and notices in `third_party/spake2/` |
| SPAKE2 native C submodule | `MuntashirAkon/spake2-c`, commit `0d15933e5ba3e662cb01245a7ac0dc9fca3eac31` | LGPL-3.0 repository; individual ISC/BoringSSL and LGPL-2.1-or-later SHA512 notices retained |
| Conscrypt Android | 2.5.3 | Apache-2.0 with native crypto notices; `third_party/conscrypt/LICENSE` |
| Bouncy Castle `bcpkix-jdk15to18`, transitive `bcprov-jdk15to18` / `bcutil-jdk15to18` | 1.81 | MIT-style license; `third_party/bouncycastle/LICENSE.html` |
| AndroidX Compose / Material3 / UI | Compose BOM 2024.12.01 | Apache-2.0; upstream artifact notices |
| AndroidX Activity Compose / Core KTX / Annotation | 1.9.3 / 1.15.0 / 1.9.1 | Apache-2.0 |
| Kotlin and Compose compiler plugin | 2.0.21 | Apache-2.0 |
| kotlinx.coroutines Android | 1.9.0 | Apache-2.0 |
| Gradle / Android Gradle Plugin | 8.9 / 8.7.3 | Apache-2.0 |
| JUnit (host tests only) | 4.13.2 | EPL-1.0; transitive Hamcrest BSD-3-Clause |
| JSON-java (host tests only) | 20240303 | Upstream artifact license |

Reproduce the active Android dependency graph from the repository root with
`gradlew.bat :app:dependencies --configuration debugRuntimeClasspath`. A license
listed here does not replace a component's original notices.

## SPAKE2 source and relinking

The exact SPAKE2 Android/Java/native source and build files are retained under
`third_party/spake2/`, including the pinned C submodule. They are source for
inspection and relinking, not additional modules in the main Gradle build.
Upstream metadata uses the internal version 2.2.0 while the dependency/tag is 2.2.1.

To replace the native dependency, build the retained source using its declared
Android Gradle/NDK requirements and replace the SPAKE2 AAR in `phonebridge`
dependencies, or include its Android library as a local source module and use that
project dependency. Rebuild the app with this repository's Gradle wrapper. Debug
builds can be signed with a developer key; updating an existing approved phone in
place requires that phone's existing signing key.

This project imposes no contractual restriction on reverse engineering for debugging
LGPL modifications. Retain applicable notices and source availability with APK
redistribution. The native dependency graph includes LGPL components.
