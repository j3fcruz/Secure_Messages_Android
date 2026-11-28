# Changelog (cumulative)

## 0.2.2 (build 4)
- New app identity: blue envelope with padlock (original vector artwork) replaces the plain padlock on the welcome screen and as the launcher icon (light background).

## 0.2.1 (build 3)
- First Gradle-verified build: `assembleDebug`, `test`, `lint` pass on Windows (user-run). Fixed `VaultScreen` compile error.
- Fixed welcome/lock/unreadable screens not scrolling (Get started button was off-screen) and not respecting system bars.
- Settings now has an About card (version, build, package, protocol/format versions, Android version) read from the installed package.
- Release ZIPs are named `patronhubdevs-secure-messages-v<versionName>-<commit>.zip` and include `.git`.

## Real application implementation (0.2.0)
- New `:messaging` module (kotlinc-compiled, 100 tests passed in the sandbox): vault v2 + v1 migration, trust model (allow/block/requests/unverified), persistent replay protection, delivery states with signed receipts, retention built on `:core` guards, key rotation (`PHDROT1`), password backup (`PHDBAK1`), attachments (`PHDATT1`), QR chunking, transport abstraction.
- `:app` rewritten: 17 Compose Material 3 screens, Keystore vault repository (atomic read-modify-write shared with the WorkManager cleanup worker), offline transports (share, copy, file, QR), CameraX + ZXing scanner, device-credential app lock and vault gate, FLAG_SECURE.
- Manifest: CAMERA (runtime), FileProvider (ciphertext exports); INTERNET/ACCESS_NETWORK_STATE/FOREGROUND_SERVICE removed. `check_apk_permissions.py` allows only CAMERA, WAKE_LOCK, RECEIVE_BOOT_COMPLETED (selftest 65/65).
- New dependencies (versions NOT yet resolved by a real build): work-runtime 2.10.1, camerax 1.4.2, zxing core 3.5.3, material-icons-core (BOM).
- NOT verified: Gradle build, lint, APK, Compose UI, devices, camera scanning, WorkManager.

## compileSdk 37 fix
- Build failed at `:app:checkDebugAarMetadata` (user-run `gradlew assembleDebug`, Windows): Compose 1.12.0 from BOM 2026.08.00 needs compileSdk 37. Raised compileSdk 36 -> 37; targetSdk stays 36. SDK prerequisite is now `platforms;android-37` (+ `build-tools;36.0.0`). First real evidence: the Windows wrapper bootstraps and runs.

## Gradle wrapper + Windows support
- Added genuine Gradle 9.4.1 wrapper: `gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar` (sha256 = pin), existing properties (official URL + `distributionSha256Sum`). Sourced from Gradle's tag v9.4.1, not fabricated.
- `.gitattributes`: gradlew LF, gradlew.bat CRLF, jar binary (prevents autocrlf corruption on Windows/Linux).
- `scripts/check_wrapper_parity.sh` + pinned script hashes: Linux and Windows entry points are unmodified originals using one jar and one properties file.
- `bootstrap-wrapper.sh`: documented/diagnosed that the JAR comes from the running Gradle (must be 9.4.1); README/PROJECT_STATE no longer claim "any Gradle".
- verify.sh: JDK detection no longer fails when `JAVA_TOOL_OPTIONS` prints a `Picked up ...` line before the version (selftest 47/62 -> 62/62 in such environments).
- Still NOT build-verified (no Android toolchain in the authoring sandbox).

## Audit remediation release (this ZIP)
- verify.sh: FAIL takes precedence over BLOCKED; stale APK, lint and test outputs removed before their steps; environment problems are BLOCKED; no APK claimed from a failed build.
- selftest.sh: 62 checks including end-to-end verify.sh scenarios; mutation-checked. Exec-bit test investigated (root cause: `git commit -a`).
- :core hardening: canonical validation of restored state, throttle-state validation/codec/fail-closed recovery, clock-jump guard with guarded cleanup and mass-deletion hold, request-bound deletion confirmation, retention-policy validation, normalizer input bound.
- Docs: security review, next-milestone architecture plan (plan only).
- Status: NOT build-verified. No APK. No device testing.

## Preparation for external verification (0753151)
- Verification tooling: JUnit-report-based test counting, wrapper pinning and checks, packaging script, self-test.

## Verification pass 1 (a8373df)
- Adaptive launcher icon; first verify script; honest BLOCKED results.

## Phases 1-2 (ae62748)
- Project foundation (Gradle KTS, version catalog, Compose shell, privacy manifest) and the pure Kotlin core: address normalization, whitelist/blacklist, filter precedence, retention, deletion rules, throttling, validation.
