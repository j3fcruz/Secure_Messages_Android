# PatronHubDevs Secure Messages

Offline, end-to-end encrypted messenger for Android by **PatronHubDevs**. There is no server, no account and no network permission:
you carry the encrypted text yourself (share sheet, clipboard, file, QR code).
Package `com.patronhubdevs.securemessages` · Kotlin · Jetpack Compose · Material 3 · minSdk 26.

## Status: what is and is not verified (read this)
| Layer | State |
|---|---|
| `:core` (filters, retention, clock guard, validation) | Compiled with kotlinc 2.3.10 in the authoring sandbox; **192 tests passed** with a minimal JUnit-style runner (not Gradle/JUnit). |
| `:messaging` (identity, PHD-SM1 crypto, vault codec v2, filtering, delivery states, retention, rotation, backup, attachments, QR chunking, transports) | Compiled with kotlinc 2.3.10; **100 tests passed** with the same runner, including known-answer tests and a message sealed by an independent Python/OpenSSL implementation. |
| `:app` storage, view model, transports, worker | Compiled in the sandbox against a real `android.jar` with hand-written stubs for Compose/AndroidX/WorkManager signatures. **Not** run, not built with Gradle. |
| `:app` Compose screens (17), CameraX/ZXing scanner | **Compiles** (user-run `gradlew.bat assembleDebug`, v0.2.1, after one fix). Not exercised on a device by the author; one on-device bug (unscrollable welcome screen) was reported and fixed. |
| Gradle `test`, `lint`, `assembleDebug` | **Passed on the user's Windows machine** (user-reported; the author did not see the full logs). APK produced at `app/build/outputs/apk/debug/`. |
| Two physical devices, camera scan, WorkManager timing, full flows on a phone | **Not tested by the author.** The "two identity" tests run two in-memory vaults in one JVM. |

## What the app does
Create an identity, exchange contact cards (QR, paste, file, share), verify fingerprints, send and receive encrypted text and
attachments, keep per-contact allow/block lists with message requests, auto-delete with a clock-manipulation guard, a private vault,
encrypted backup and key rotation. Screens: onboarding, create identity, chats, chat, new conversation, contacts, contact verification,
QR exchange, allowed list, blocked list, message requests, private vault, auto-delete, security dashboard, identity, backup, settings.

Documents: `docs/SECURITY_MODEL.md` (crypto, trust model, transports, deletion limits, Signal evaluation), `docs/SECURITY_REVIEW.md`,
`docs/PROJECT_STATE.md`, `CHANGELOG.md`.

## Modules
| Module | Type | Purpose |
|---|---|---|
| `:core` | pure JVM | retention/clock guard, filter rules, validation. No Android, UI or network code. |
| `:messaging` | pure JVM | everything cryptographic and every rule of the messenger. Depends on `:core` only; no Android imports (enforced by `MessagingIsolationTest`). |
| `:app` | Android | Compose UI, Keystore vault file, WorkManager cleanup, transports, camera QR scanner. Manifest has CAMERA (runtime, scanner only); WorkManager adds WAKE_LOCK and RECEIVE_BOOT_COMPLETED; INTERNET is removed by the manifest merger. |

## Requirements
JDK 17+, Android SDK (`platforms;android-37`, `build-tools;36.0.0`, `ANDROID_HOME` set), `bash`, `git`, `python3`,
and network access. No installed Gradle is needed: the committed Gradle 9.4.1 wrapper downloads and checksum-verifies the distribution on first run. Exact list: `docs/PROJECT_STATE.md`.

## Verify everything
    export ANDROID_HOME=/path/to/android-sdk
    scripts/check_wrapper.sh && scripts/check_wrapper_parity.sh   # wrapper complete, pinned, committed; Linux/Windows entry points identical
    ./scripts/verify.sh                       # prints PASS/FAIL/BLOCKED per step; success is exactly "OVERALL: PASS"
    ./scripts/package.sh                      # ZIP of the committed tree; refuses if the wrapper is incomplete
    ./scripts/selftest.sh                     # optional: tests the verification tooling itself (synthetic fixtures)

Test counts come from the JUnit XML reports of the run, never from source annotations. Zero failed, errored or skipped tests
are required. Logs: `verification/`. Phase 3 starts only after `OVERALL: PASS` on a real Android toolchain.

## Build commands (Gradle 9.4.1 wrapper, committed)
| Linux / macOS | Windows (CMD or PowerShell) |
|---|---|
| `./gradlew --version` | `gradlew.bat --version` |
| `./gradlew clean` | `gradlew.bat clean` |
| `./gradlew test` | `gradlew.bat test` |
| `./gradlew lint` | `gradlew.bat lint` |
| `./gradlew assembleDebug` | `gradlew.bat assembleDebug` |
| `./gradlew assembleRelease` (unsigned by design) | `gradlew.bat assembleRelease` |

In PowerShell use `.\gradlew.bat ...`. Both entry points load the same `gradle/wrapper/gradle-wrapper.jar` and
`gradle-wrapper.properties` (official `services.gradle.org` URL + pinned `distributionSha256Sum`). `.gitattributes` keeps `gradlew` LF and
`gradlew.bat` CRLF on every platform. `scripts/*.sh` (verify/package/selftest) need bash: use Git Bash or WSL on Windows.
Set `ANDROID_HOME` (or `sdk.dir` in `local.properties`) on both platforms. Regenerating the wrapper: see the header of `scripts/bootstrap-wrapper.sh`.
