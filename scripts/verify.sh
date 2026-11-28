#!/usr/bin/env bash
# External verification for PatronHubDevs Secure Messages.
# Every status comes from an exit code or from parsing real tool output of THIS run. Never from source counting.
#   PASS    proven in this run
#   FAIL    ran and failed, or a repository requirement is unmet (takes precedence over BLOCKED)
#   BLOCKED a missing environment requirement (named) prevented the step: no JDK/SDK, no network, no licence
# Overall: FAIL if any step FAILED; else BLOCKED if any step is BLOCKED; PASS only when every step passed.
# Stale outputs (test reports, APKs, lint reports) are deleted before the step that produces them.
# usage: ./scripts/verify.sh [--record-baseline]
set -u -o pipefail
cd "$(dirname "$0")/.."
. scripts/wrapper-pins.env
LOG=verification; rm -rf "$LOG"; mkdir -p "$LOG"
RECORD=""; [ "${1:-}" = "--record-baseline" ] && RECORD="--record-baseline"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
RESULTS=(); has_fail=0; has_blocked=0; LAST=""

N_VER="./gradlew runs Gradle ${GRADLE_VERSION}"
N_TEST="./gradlew :core:cleanTest :core:test"
N_EXEC=":core:test task actually executed"
N_JUNIT="JUnit reports: all executed, 0 fail/err/skip"
N_MTEST="./gradlew :messaging:cleanTest :messaging:test"
N_MEXEC=":messaging:test task actually executed"
N_MJUNIT="JUnit reports (messaging): 0 fail/err/skip"
N_ASM="./gradlew :app:assembleDebug"
N_APK="APK built"
N_LINT="./gradlew :app:lintDebug"
N_LINTR="lint report: 0 errors"
N_PERM="APK permissions (aapt2)"

record() { # name status detail
  RESULTS+=("$(printf '%-48s %-8s %s' "$1" "$2" "$3")"); printf '%-48s %-8s %s\n' "$1" "$2" "$3"
  case "$2" in FAIL) has_fail=1 ;; BLOCKED) has_blocked=1 ;; esac
  LAST="$2"; return 0
}

finish() {
  echo; echo "== summary =="; printf '%s\n' "${RESULTS[@]}"; echo
  if [ $has_fail -eq 1 ]; then echo "OVERALL: FAIL"; exit 1; fi
  if [ $has_blocked -eq 1 ]; then echo "OVERALL: BLOCKED"; exit 1; fi
  echo "OVERALL: PASS"; exit 0
}

block_rest() { # reason name...  (record the listed steps as BLOCKED, then finish)
  local why="$1"; shift
  for n in "$@"; do record "$n" BLOCKED "$why"; done
  finish
}

blocked_reason() { # logfile -> prints a reason when the failure is an environment problem, else nothing
  local f="$1"
  if grep -Eq 'UnknownHostException|Network is unreachable|No route to host|Connection (timed out|refused|reset)|Read timed out|Temporary failure in name resolution|Could not (GET|HEAD) |SSLHandshakeException|Unable to tunnel through proxy' "$f"; then echo "network unavailable"; return; fi
  if grep -Eq 'have not accepted the license|licenses? .*not .*accepted|Failed to install the following Android SDK packages' "$f"; then echo "Android SDK licence/package not installed"; return; fi
  if grep -Eq 'SDK location not found|Failed to find (Build Tools|target with hash string)' "$f"; then echo "Android SDK missing or incomplete"; return; fi
}

gradle_step() { # name logfile gradle-args...   (sets LAST to PASS/FAIL/BLOCKED)
  local name="$1" log="$2"; shift 2
  ./gradlew --console=plain "$@" >"$LOG/$log" 2>&1; local rc=$?
  if [ $rc -eq 0 ]; then record "$name" PASS "exit 0 ($LOG/$log)"; return 0; fi
  local why; why=$(blocked_reason "$LOG/$log")
  if [ -n "$why" ]; then record "$name" BLOCKED "$why ($LOG/$log)"; else record "$name" FAIL "exit $rc ($LOG/$log)"; fi
  return $rc
}

echo "== prerequisites =="
gate=""
# match the 'version "N' line anywhere: JAVA_TOOL_OPTIONS makes the JVM print a 'Picked up ...' line first
jm=$(java -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -n1)
if [ -n "$jm" ] && [ "$jm" -ge 17 ]; then record "prereq JDK >= 17" PASS "JDK $jm"; else record "prereq JDK >= 17" BLOCKED "found: ${jm:-none}"; gate="JDK 17+ missing"; fi
if command -v python3 >/dev/null 2>&1; then record "prereq python3" PASS "$(python3 --version 2>&1)"; else record "prereq python3" BLOCKED "python3 not found"; gate="python3 missing"; fi
if [ -n "$SDK" ] && [ -d "$SDK/platforms/android-37" ] && [ -d "$SDK/build-tools/36.0.0" ]; then
  record "prereq Android SDK 37 + build-tools 36.0.0" PASS "$SDK"
else
  record "prereq Android SDK 37 + build-tools 36.0.0" BLOCKED "set ANDROID_HOME; install platforms;android-37 and build-tools;36.0.0"
  gate="Android SDK 37 / build-tools 36.0.0 missing"
fi

echo "== wrapper =="
if [ ! -f gradle/wrapper/gradle-wrapper.jar ] || [ ! -f gradlew ]; then
  scripts/bootstrap-wrapper.sh >"$LOG/bootstrap.log" 2>&1; rc=$?
  case $rc in
    0) record "wrapper generated (bootstrap-wrapper.sh)" PASS "see $LOG/bootstrap.log; commit it" ;;
    3) record "wrapper generated (bootstrap-wrapper.sh)" BLOCKED "needs 'gradle' on PATH + network (see $LOG/bootstrap.log)" ;;
    *) record "wrapper generated (bootstrap-wrapper.sh)" FAIL "exit $rc ($LOG/bootstrap.log)" ;;
  esac
fi
if scripts/check_wrapper.sh >"$LOG/wrapper-check.txt" 2>&1; then
  record "wrapper complete, pinned and committed" PASS "$(tail -1 "$LOG/wrapper-check.txt")"
else
  record "wrapper complete, pinned and committed" FAIL "$(tr '\n' ';' <"$LOG/wrapper-check.txt")"
fi
[ -x ./gradlew ] || gate="${gate:+$gate; }no executable ./gradlew"

DEPENDENT=("$N_VER" "$N_TEST" "$N_EXEC" "$N_JUNIT" "$N_MTEST" "$N_MEXEC" "$N_MJUNIT" "$N_ASM" "$N_APK" "$N_LINT" "$N_LINTR" "$N_PERM")
[ -z "$gate" ] || block_rest "$gate" "${DEPENDENT[@]}"

echo "== gradle =="
./gradlew --version >"$LOG/gradle-version.txt" 2>&1; rc=$?
if [ $rc -eq 0 ] && grep -q "^Gradle ${GRADLE_VERSION}\$" "$LOG/gradle-version.txt"; then
  record "$N_VER" PASS "$(grep '^Gradle ' "$LOG/gradle-version.txt")"
else
  why=$(blocked_reason "$LOG/gradle-version.txt")
  if [ -n "$why" ]; then block_rest "$why" "$N_VER" "${DEPENDENT[@]:1}"; fi
  record "$N_VER" FAIL "see $LOG/gradle-version.txt"
fi

echo "== core tests (forced execution: no cache, no stale reports) =="
rm -rf core/build/test-results
gradle_step "$N_TEST" core-test.log :core:cleanTest :core:test --no-build-cache
if [ "$LAST" = BLOCKED ]; then
  record "$N_EXEC" BLOCKED "depends on the blocked test run"
  record "$N_JUNIT" BLOCKED "depends on the blocked test run"
else
  line=$(grep -E '^> Task :core:test( |$)' "$LOG/core-test.log" | tail -1)
  if [ "$line" = "> Task :core:test" ]; then record "$N_EXEC" PASS "no UP-TO-DATE/FROM-CACHE/NO-SOURCE"
  else record "$N_EXEC" FAIL "task line: '${line:-not found}'"; fi
  python3 scripts/check_junit.py core/build/test-results/test --test-src core/src/test/kotlin --baseline docs/test-baseline.txt $RECORD >"$LOG/junit-summary.txt" 2>&1
  if [ $? -eq 0 ]; then record "$N_JUNIT" PASS "$(grep JUNIT_RESULT "$LOG/junit-summary.txt")"
  else record "$N_JUNIT" FAIL "$(grep -E 'JUNIT_RESULT|problem' "$LOG/junit-summary.txt" | tr '\n' ';')"; fi
fi

echo "== messaging tests (forced execution: no cache, no stale reports) =="
rm -rf messaging/build/test-results
gradle_step "$N_MTEST" messaging-test.log :messaging:cleanTest :messaging:test --no-build-cache
if [ "$LAST" = BLOCKED ]; then
  record "$N_MEXEC" BLOCKED "depends on the blocked test run"
  record "$N_MJUNIT" BLOCKED "depends on the blocked test run"
else
  line=$(grep -E '^> Task :messaging:test( |$)' "$LOG/messaging-test.log" | tail -1)
  if [ "$line" = "> Task :messaging:test" ]; then record "$N_MEXEC" PASS "no UP-TO-DATE/FROM-CACHE/NO-SOURCE"
  else record "$N_MEXEC" FAIL "task line: '${line:-not found}'"; fi
  python3 scripts/check_junit.py messaging/build/test-results/test --test-src messaging/src/test/kotlin --baseline docs/test-baseline-messaging.txt $RECORD >"$LOG/junit-summary-messaging.txt" 2>&1
  if [ $? -eq 0 ]; then record "$N_MJUNIT" PASS "$(grep JUNIT_RESULT "$LOG/junit-summary-messaging.txt")"
  else record "$N_MJUNIT" FAIL "$(grep -E 'JUNIT_RESULT|problem' "$LOG/junit-summary-messaging.txt" | tr '\n' ';')"; fi
fi

echo "== app build =="
rm -rf app/build/outputs/apk                                   # stale APKs must never be claimed
gradle_step "$N_ASM" assemble.log :app:assembleDebug; asm=$LAST
APK=""; [ "$asm" = PASS ] && APK=$(ls app/build/outputs/apk/debug/*.apk 2>/dev/null | head -1)
case "$asm" in
  BLOCKED) record "$N_APK" BLOCKED "depends on the blocked assembleDebug" ;;
  FAIL)    record "$N_APK" FAIL "assembleDebug failed; no APK is claimed" ;;
  PASS)    if [ -z "$APK" ]; then record "$N_APK" FAIL "assembleDebug succeeded but no APK under app/build/outputs/apk/debug"
           else
             sz=$(wc -c <"$APK" | tr -d ' '); sha=$( (command -v sha256sum >/dev/null && sha256sum "$APK") || shasum -a 256 "$APK"); sha=${sha%% *}
             record "$N_APK" PASS "$APK (${sz} bytes, sha256 ${sha})"
           fi ;;
esac

echo "== lint =="
find app -type f \( -name 'lint-results*' -o -name 'lint-report*' \) -delete 2>/dev/null   # stale lint reports
gradle_step "$N_LINT" lint.log :app:lintDebug; lint=$LAST
if [ "$lint" = BLOCKED ]; then record "$N_LINTR" BLOCKED "depends on the blocked lint run"
else
  python3 scripts/check_lint.py app >"$LOG/lint-summary.txt" 2>&1
  if [ $? -eq 0 ]; then record "$N_LINTR" PASS "$(cat "$LOG/lint-summary.txt")"; else record "$N_LINTR" FAIL "$(cat "$LOG/lint-summary.txt")"; fi
fi

echo "== APK permissions =="
AAPT2=""; [ -n "$SDK" ] && AAPT2=$(ls "$SDK"/build-tools/36.0.0/aapt2 2>/dev/null | head -1)
if [ -z "$APK" ]; then
  [ "$asm" = BLOCKED ] && record "$N_PERM" BLOCKED "no APK (assemble blocked)" || record "$N_PERM" FAIL "no APK to inspect"
elif [ -z "$AAPT2" ]; then
  record "$N_PERM" BLOCKED "aapt2 not found in \$ANDROID_HOME/build-tools/36.0.0"
else
  "$AAPT2" dump permissions "$APK" >"$LOG/apk-permissions.txt" 2>&1
  if python3 scripts/check_apk_permissions.py "$LOG/apk-permissions.txt" >"$LOG/apk-permissions-summary.txt" 2>&1; then
    record "$N_PERM" PASS "$(cat "$LOG/apk-permissions-summary.txt")"
  else
    record "$N_PERM" FAIL "$(cat "$LOG/apk-permissions-summary.txt")"
  fi
fi

finish
