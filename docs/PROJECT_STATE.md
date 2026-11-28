# Project state

Last updated: 2026-11-15 (audit remediation). Previous commits: ae62748 (phases 1-2), a8373df, 0753151, 8ea641f.

**Update (0.2.0, messenger implemented):** `:core` (192) and `:messaging` (100) tests were compiled and run in the authoring sandbox with kotlinc + a minimal runner. As of 0.2.1 the user reports `gradlew.bat assembleDebug`, `test` and `lint` pass on Windows. Device behaviour is still largely untested; see README status table.

**Status: BUILDS ON WINDOWS (0.2.1). DEVICE TESTING INCOMPLETE. NOT PRODUCTION READY.**
No compilation, JUnit run, lint result, APK or device test exists for any code in this repository. Phase 3 (and the milestone in
`docs/ARCHITECTURE_NEXT.md`) must not start until `./scripts/verify.sh` prints `OVERALL: PASS` on a real Android toolchain.

## Exact requirements for the verification machine
| Requirement | Detail |
|---|---|
| OS / shell | Linux or macOS with `bash`, `git`, `python3` (3.8+). Windows: `gradlew.bat` works natively from CMD/PowerShell; the `scripts/*.sh` tooling needs Git Bash or WSL. |
| JDK | 17 or newer (AGP 9.2 requirement). |
| Android SDK | `ANDROID_HOME` (or `ANDROID_SDK_ROOT`) set, containing `platforms/android-37` and `build-tools/36.0.0` (provides `aapt2`). Accept SDK licenses (`sdkmanager --licenses`). |
| Gradle | None. The committed wrapper (9.4.1) is used. A local Gradle 9.4.1 is needed only to regenerate the wrapper with `scripts/bootstrap-wrapper.sh`. |
| Network | `services.gradle.org` (distribution), `dl.google.com` (Google Maven + SDK), `repo.maven.apache.org` (Maven Central), `plugins.gradle.org` (plugin portal). |
| Tools | `unzip`, `sha256sum` or `shasum`, `curl` (optional checksum cross-check). |

## Exact procedure
    export ANDROID_HOME=/path/to/android-sdk
    ./scripts/selftest.sh                     # optional: tests the verification tooling (synthetic; not a build)
    scripts/check_wrapper.sh && scripts/check_wrapper_parity.sh   # wrapper present, pinned, committed; gradlew LF / gradlew.bat CRLF
    ./scripts/verify.sh                       # must end with: OVERALL: PASS
    ./scripts/verify.sh --record-baseline     # once, after PASS; commit docs/test-baseline.txt
    ./scripts/package.sh                      # ZIP of the committed tree; wrapper completeness verified

## What `OVERALL: PASS` asserts, and how results are classified
- **FAIL** (ran and failed, or a repository requirement is unmet) always wins over BLOCKED. **BLOCKED** = an environment requirement is missing
  (no JDK/SDK, unreachable network, unaccepted SDK licence); steps that depend on a blocked step are BLOCKED, not run on stale data.
  `OVERALL: PASS` only when every step passed.
- Stale outputs are deleted first: test reports, `app/build/outputs/apk`, lint reports. An APK is claimed only after a successful `assembleDebug` of this run.
| Step | Source of truth |
|---|---|
| JDK >= 17, python3, SDK 36 + build-tools 36.0.0 | version / directory checks |
| Wrapper complete, pinned, committed | `check_wrapper.sh`: 4 files; pinned URL + `distributionSha256Sum`; JAR sha256 = pin and contains `GradleWrapperMain`; tracked, unmodified, `gradlew` committed 100755 (read from the git index) |
| `./gradlew` is Gradle 9.4.1 | `./gradlew --version` |
| `:core:cleanTest :core:test --no-build-cache` | exit code; log line exactly `> Task :core:test` (not UP-TO-DATE / FROM-CACHE / NO-SOURCE) |
| Tests | `check_junit.py` on `core/build/test-results/test/TEST-*.xml`: count = `<testcase>` elements; 0 failures/errors/skips; XML attributes agree with elements; every `*Test` class has a report; matches `docs/test-baseline.txt` once recorded |
| `:app:assembleDebug` | exit 0 and an APK under `app/build/outputs/apk/debug/` (path, size, sha256 printed) |
| `:app:lintDebug` | exit 0 and `lint-results-debug.xml` has 0 Error/Fatal issues |
| APK permissions | `aapt2 dump permissions`: nothing requested except AndroidX's `<applicationId>.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`; INTERNET / ACCESS_NETWORK_STATE rejected |
The static `@Test` annotation count (192 at this commit) is informational only and never decides pass/fail.

## Gradle wrapper reproducibility
- `scripts/wrapper-pins.env` pins: version 9.4.1, distribution type `bin`, distribution SHA-256 and wrapper-JAR SHA-256 (from Gradle's published release checksums, as quoted by the official wrapper-update bot in several independent repositories; `bootstrap-wrapper.sh` also compares the distribution checksum with services.gradle.org when reachable).
- `bootstrap-wrapper.sh` runs `gradle wrapper` in an empty temp build with `--gradle-distribution-sha256-sum`, so output does not depend on this project's plugins or on the installed Gradle version, and it refuses to install a JAR whose sha256 differs from the pin.
- `gradle-wrapper.properties` already carries the pinned `distributionSha256Sum`.
- `gradlew` / `gradlew.bat` are generated from Gradle 9.4.1's own templates and are not separately hash-pinned.
- The wrapper (`gradlew`, `gradlew.bat`, JAR, properties) IS committed. JAR and scripts are byte-identical to Gradle's own tag v9.4.1 (gradle/gradle commit 2d63270; `gradlew.bat` stored CRLF here). JAR sha256 matches the pin; script hashes are pinned too (`check_wrapper_parity.sh`). The wrapper JAR comes from the running Gradle, so regeneration needs Gradle 9.4.1 itself.
- NOT verified in the authoring sandbox: the distribution zip checksum (services.gradle.org unreachable) and any real build (Gradle distribution, Google Maven and plugin portal unreachable). The wrapper enforces `distributionSha256Sum` on first run and fails closed if the pin is wrong.

## Evidence available now (authoring sandbox: no Gradle, Kotlin compiler, Android SDK or network)
| Check | Result |
|---|---|
| `./scripts/selftest.sh` | **62 passed, 0 failed** (synthetic fixtures, fake gradlew/aapt2/gradle, throwaway git repos): JUnit/lint/permission checkers, 21 end-to-end `verify.sh` scenarios (FAIL beats BLOCKED, stale APK/lint/test reports, network/licence/SDK classification, baseline), wrapper/bootstrap/package, exec-bit investigation. This is tooling evidence only, not a project result. |
| Mutation check of the self-test | Restoring the previous `verify.sh` makes **6 of the new scenarios fail**, so the scenarios detect the defects they target. |
| `./scripts/verify.sh` in the real repository | `OVERALL: FAIL`: wrapper missing (FAIL); SDK prerequisite, wrapper generation and every Gradle step BLOCKED. |
| Static checks | 49 Kotlin files bracket-balanced; all project imports resolve; new API symbols defined; catalog parses; 0 granted manifest permissions; `CoreIsolationTest` logic finds no Android/network references in 22 core sources. |
| Python cross-check of new logic | 0 mismatches against the expected values in the new tests (clock guard, codec, validator, canonical keys, mass-deletion thresholds, ticket TTL). Not the Kotlin code. |
| Existing tests | No pre-existing test file modified or deleted; 63 test annotations added in 8 new files. |
| Compilation, JUnit execution, build, lint, APK, device | **NOT VERIFIED / BLOCKED.** No APK exists. |

## Exec-bit investigation (self-test, previously failing last test)
Root cause was in the test, not in `check_wrapper.sh`: `git commit -a` re-stages the working-tree mode, silently restoring `+x` after
`git update-index --chmod=-x`. The self-test now reproduces that, then proves `check_wrapper.sh` reads the index mode (rejects mode 100644 even while the working file is executable).

## Changes in this pass
- `verify.sh`: single `finish()` path (the early exit printed BLOCKED after a recorded FAIL); stale APK/lint/test outputs removed; environment failures are BLOCKED not FAIL; dependent steps BLOCKED; no APK claimed from a failed assemble.
- `selftest.sh`: 62 checks including end-to-end `verify.sh` runs; `scripts/selftest/` fakes; `GRADLE_BIN` override in `bootstrap-wrapper.sh`.
- `:core` hardening (existing behaviour and tests preserved): `AddressKeys`; validated `SenderListManager.restore`; normalizer input bound; `ThrottleStateValidator` / `ThrottleStateCodec` / `ThrottleRecovery`; `ClockGuard` + `RetentionEvaluator.planGuarded` + mass-deletion hold; `DeletionTicket` and vault flag; `RetentionPolicyValidator`.
- Docs: `docs/SECURITY_REVIEW.md` (findings, status), `docs/ARCHITECTURE_NEXT.md` (Keystore, AES-256-GCM, encrypted DB, rotation, recovery, SMS/MMS, default SMS role; decisions D-1..D-8), `CHANGELOG.md`.

## Remaining BLOCKED requirements (exact)
1. Gradle on PATH + network to services.gradle.org (wrapper generation; first `./gradlew` run downloads the distribution).
2. Network to dl.google.com / repo.maven.apache.org / plugins.gradle.org (plugin and dependency resolution).
3. Android SDK: `ANDROID_HOME` with `platforms;android-37`, `build-tools;36.0.0`, licences accepted.
4. A physical device (and SIM for SMS/MMS) for any device-level claim; none of this has been done.

## Review findings
**Dependency versions**
| Item | Version | Status |
|---|---|---|
| AGP | 9.2.1 | VERIFIED to exist; requires Gradle >= 9.4.1, JDK 17, Build Tools 36.0.0, max API 37 (official release notes) |
| Gradle | 9.4.1 | VERIFIED as the AGP 9.2 requirement; newer Gradle exists but is not validated against AGP 9.2 |
| Kotlin | 2.3.10 | VERIFIED to exist as a stable release (Feb 2026); a newer patch may exist. AGP 9 needs KGP >= 2.2.10 |
| Compose BOM | 2026.08.00 | VERIFIED in official BOM docs |
| activity-compose | 1.11.0 | NOT VERIFIED as latest (older but valid); raise after first green build |
| JUnit Jupiter / JUnit 4 | 5.13.4 / 4.13.2 | ASSUMPTION; both exist, newer releases likely |
Build setup matches AGP 9 guidance: no `kotlin-android` plugin (built-in Kotlin), Compose compiler plugin applied, `compileSdk = 37` assignment, `android.useAndroidX=true`. `:core` uses `kotlin-jvm` 2.3.10 alongside AGP: NOT VERIFIED (needs a real build).

**Manifest / privacy:** no granted permissions, network permissions removed by merger, backup/transfer excluded for all domains. Merged-manifest and APK-level confirmation are pending (`aapt2`).

**Test coverage:** every `:core` source file has direct tests (192 test annotations in 20 test files at this commit, none executed yet). No coverage tool is configured, so a coverage percentage is NOT VERIFIED. `:app` has no tests (only the Compose shell).

## Architecture decisions
1. `:core` is pure JVM; business rules are testable without an emulator and cannot depend on Android or the network.
2. AGP 9 built-in Kotlin: `:app` applies only the Compose compiler plugin; `:core` uses `kotlin-jvm`.
3. No network, structurally: network permissions removed by manifest merger, cleartext off, backup off, all data domains excluded.
4. Fail-safe matching: only resolvable addresses have a key, so unresolvable or ambiguous senders can never be blocked.
5. Absolute-time retention: expiry is `timestamp + millis`; no timezone or calendar input exists in the evaluator.
6. `AuthThrottle` is a pure function over an immutable `ThrottleState`; persistence comes in a later phase.
7. Phone parsing is deliberately small (`RegionRules`: PH, US, CA, GB, AU, SG, IN); anything uncertain is Unresolvable. Next step: a numbering-plan library behind `AddressNormalizer`.

## Filtering precedence
1. Whitelist -> INBOX. 2. Active blacklist -> BLOCKED. 3. Mode rules. BLOCKED/FILTERED are app-side routing; the carrier has already delivered the message.
Modes: NORMAL_INBOX, TRUSTED_ONLY, UNKNOWN_TO_FILTERED, CUSTOM ("Blacklisted Senders" is a view over blocked history, not a mode).
## Retention resolution
conversation override > sender override > filtered-messages default (FILTERED/BLOCKED only) > global. Drafts and in-flight messages are never auto-deleted; unread incoming messages are kept unless `deleteUnread`.
Scheduled cleanup must use `RetentionEvaluator.planGuarded`: a non-OK `ClockGuard` verdict pauses deletion until the user confirms (never for an implausible clock), and deleting >=100 messages that are >=50% of all messages is held for confirmation. The unguarded `plan()` remains for compatibility.
## Known limitations
See `docs/SECURITY_REVIEW.md`. Headlines: no cryptography exists yet; normal SMS in the system provider is plaintext by Android design; "blocked" means hidden, not undelivered;
whitelisting a spoofable sender (alphanumeric ID, caller ID) bypasses filtering; throttle locks use the wall clock after a reboot; deletion is not forensically unrecoverable on flash storage.
