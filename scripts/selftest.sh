#!/usr/bin/env bash
# Self-test of the verification TOOLING. It runs the real scripts against SYNTHETIC fixtures, fake gradlew/aapt2/gradle
# and throwaway git repos in a temp dir; nothing in the working repo is modified.
# These checks prove the scripts accept good input and reject bad input. They are NOT project build/test/lint results
# and never substitute for ./scripts/verify.sh on a real Android toolchain.
set -u -o pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
pass=0; fail=0
ok()  { pass=$((pass+1)); echo "ok    $1"; }
bad() { fail=$((fail+1)); echo "FAIL  $1"; [ -n "${2:-}" ] && sed 's/^/        /' "$2" | head -25; }
expect() { # name want_rc cmd...
  local name=$1 want=$2; shift 2
  "$@" >"$T/out.txt" 2>&1; local rc=$?
  if [ $rc -eq "$want" ]; then ok "$name"; else bad "$name (rc=$rc, wanted $want)" "$T/out.txt"; fi
}

############################ JUnit / lint / permission checkers ############################
mk() { python3 - "$@" <<'PY' || { echo "FIXTURE GENERATION FAILED"; exit 2; }
import sys, os, xml.sax.saxutils as x
d, suite = sys.argv[1], sys.argv[2]; specs = sys.argv[3:]   # name:status  or  attr=key=value
os.makedirs(d, exist_ok=True)
cases = [s.split(":") for s in specs if not s.startswith("attr=")]
over = {k: v for a in specs if a.startswith("attr=") for k, v in [a[5:].split("=")]}
cnt = lambda st: sum(1 for c in cases if c[1] == st)
attrs = {"tests": len(cases), "failures": cnt("fail"), "errors": cnt("error"), "skipped": cnt("skip")}
attrs.update({k: int(v) for k, v in over.items()})
body = ""
for c in cases:
    inner = {"pass": "", "fail": "<failure message='boom'/>", "error": "<error message='boom'/>", "skip": "<skipped/>"}[c[1]]
    body += f"<testcase name={x.quoteattr(c[0])} classname={x.quoteattr(suite)} time='0.001'>{inner}</testcase>"
open(os.path.join(d, f"TEST-{suite}.xml"), "w").write(
    f"<?xml version='1.0'?><testsuite name='{suite}' tests='{attrs['tests']}' skipped='{attrs['skipped']}' failures='{attrs['failures']}' errors='{attrs['errors']}'>{body}</testsuite>")
PY
}
J="python3 $ROOT/scripts/check_junit.py"
mk $T/j1 a.AlphaTest t1:pass t2:pass; mk $T/j1 a.BetaTest t3:pass
expect "junit: all pass"                              0 $J $T/j1
mk $T/j2 a.AlphaTest t1:pass t2:fail;  expect "junit: failure rejected"           1 $J $T/j2
mk $T/j3 a.AlphaTest t1:pass t2:error; expect "junit: error rejected"             1 $J $T/j3
mk $T/j4 a.AlphaTest t1:pass t2:skip;  expect "junit: skipped rejected"           1 $J $T/j4
mkdir -p $T/j5;                        expect "junit: no reports rejected"        1 $J $T/j5
mk $T/j6 a.AlphaTest;                  expect "junit: zero-case suite rejected"   1 $J $T/j6
mk $T/j7 a.AlphaTest t1:pass t2:pass attr=tests=3;   expect "junit: inconsistent attributes rejected" 1 $J $T/j7
mk $T/j8 a.AlphaTest t1:pass t2:fail attr=failures=0; expect "junit: hidden failure (attribute lies) rejected" 1 $J $T/j8
mkdir -p $T/src/a; printf 'package a\nclass AlphaTest { @Test fun x() {} }\nclass BetaTest { @Test fun y() {} }\nclass GammaTest { @Test fun z() {} }\n' >$T/src/a/T.kt
expect "junit: declared test class without report rejected" 1 $J $T/j1 --test-src $T/src
printf 'package a\nclass AlphaTest { @Test fun x() {} @Test fun x2() {} }\nclass BetaTest { @Test fun y() {} }\n' >$T/src/a/T.kt
expect "junit: static count mismatch is only a warning" 0 $J $T/j1 --test-src $T/src
printf 'tests=3\n' >$T/base_ok.txt; printf 'tests=4\n' >$T/base_bad.txt
expect "junit: baseline match"                        0 $J $T/j1 --baseline $T/base_ok.txt
expect "junit: baseline mismatch rejected"            1 $J $T/j1 --baseline $T/base_bad.txt
expect "junit: record-baseline on pass"               0 $J $T/j1 --baseline $T/new_base.txt --record-baseline
grep -qx 'tests=3' $T/new_base.txt && ok "junit: baseline holds the executed count (3)" || bad "baseline content"
expect "junit: record-baseline refused on failure"    1 $J $T/j2 --baseline $T/never.txt --record-baseline
[ ! -e $T/never.txt ] && ok "junit: no baseline written for a failing run" || bad "baseline written on failure"

L="python3 $ROOT/scripts/check_lint.py"
mkdir -p $T/l1 $T/l2 $T/l3
echo "<issues><issue severity='Warning'/><issue severity='Informational'/></issues>" >$T/l1/lint-results-debug.xml
echo "<issues><issue severity='Error'/></issues>" >$T/l2/lint-results-debug.xml
expect "lint: warnings only"          0 $L $T/l1
expect "lint: error rejected"         1 $L $T/l2
expect "lint: missing report rejected" 1 $L $T/l3
P="python3 $ROOT/scripts/check_apk_permissions.py"
printf "package: com.patronhubdevs.securemessages.debug\n" >$T/p_none.txt
printf "package: com.patronhubdevs.securemessages.debug\nuses-permission: name='com.patronhubdevs.securemessages.debug.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'\n" >$T/p_dyn.txt
printf "package: x.y\nuses-permission: name='android.permission.INTERNET'\n" >$T/p_net.txt
printf "package: x.y\nuses-permission: name='android.permission.READ_SMS'\n" >$T/p_sms.txt
printf "package: x.y\nuses-permission: name='android.permission.CAMERA'\nuses-permission: name='android.permission.WAKE_LOCK'\nuses-permission: name='android.permission.RECEIVE_BOOT_COMPLETED'\n" >$T/p_ok3.txt
printf "package: x.y\nuses-permission: name='android.permission.CAMERA'\nuses-permission: name='android.permission.ACCESS_NETWORK_STATE'\n" >$T/p_netstate.txt
printf "package: x.y\nuses-permission: name='android.permission.FOREGROUND_SERVICE'\n" >$T/p_fgs.txt
printf "aapt2: error: not an apk\n" >$T/p_junk.txt
expect "permissions: none"                            0 $P $T/p_none.txt
expect "permissions: AndroidX signature permission tolerated" 0 $P $T/p_dyn.txt
expect "permissions: INTERNET rejected"               1 $P $T/p_net.txt
expect "permissions: other android permission rejected" 1 $P $T/p_sms.txt
expect "permissions: CAMERA + WorkManager permissions tolerated" 0 $P $T/p_ok3.txt
expect "permissions: ACCESS_NETWORK_STATE rejected"   1 $P $T/p_netstate.txt
expect "permissions: FOREGROUND_SERVICE rejected"     1 $P $T/p_fgs.txt
expect "permissions: unparseable output rejected"     1 $P $T/p_junk.txt

############################ throwaway repos ############################
SDK=$T/sdk;        mkdir -p $SDK/platforms/android-37 $SDK/build-tools/36.0.0;  cp $ROOT/scripts/selftest/fake_aapt2.sh $SDK/build-tools/36.0.0/aapt2
SDK2=$T/sdk_noaapt; mkdir -p $SDK2/platforms/android-37 $SDK2/build-tools/36.0.0
mkrepo() { # dir   (honours NOWRAP=1)
  local R=$1; rm -rf "$R"; mkdir -p "$R/scripts" "$R/gradle/wrapper" "$R/core/src" "$R/docs"
  cp "$ROOT"/scripts/*.sh "$ROOT"/scripts/*.py "$R/scripts/"; cp -r "$ROOT/core/src/test" "$R/core/src/"; mkdir -p "$R/messaging/src"; cp -r "$ROOT/messaging/src/test" "$R/messaging/src/"; echo src >"$R/README.md"
  python3 - "$R" <<'PY'
import hashlib, sys, zipfile
r = sys.argv[1]
with zipfile.ZipFile(f"{r}/dummy.jar", "w") as z:
    z.writestr("org/gradle/wrapper/GradleWrapperMain.class", b"dummy")
jar = open(f"{r}/dummy.jar", "rb").read()
open(f"{r}/scripts/wrapper-pins.env", "w").write(
    f"GRADLE_VERSION=9.4.1\nDISTRIBUTION_TYPE=bin\nDISTRIBUTION_SHA256={'a'*64}\nWRAPPER_JAR_SHA256={hashlib.sha256(jar).hexdigest()}\n")
PY
  if [ "${NOWRAP:-0}" != 1 ]; then
    cp "$ROOT/scripts/selftest/fake_gradlew.sh" "$R/gradlew"; chmod +x "$R/gradlew"; echo "@echo fake" >"$R/gradlew.bat"
    cp "$R/dummy.jar" "$R/gradle/wrapper/gradle-wrapper.jar"
    printf 'distributionUrl=https\\://services.gradle.org/distributions/gradle-9.4.1-bin.zip\ndistributionSha256Sum=%s\n' "$(printf 'a%.0s' $(seq 64))" >"$R/gradle/wrapper/gradle-wrapper.properties"
  fi
  git -C "$R" init -q -b main; git -C "$R" add -A
  [ "${NOWRAP:-0}" != 1 ] && git -C "$R" update-index --chmod=+x gradlew
  git -C "$R" -c user.name=t -c user.email=t@t commit -qm base
}

############################ verify.sh end-to-end scenarios (fake toolchain) ############################
VR=$T/vrepo
vcase() { # name want_rc must_match|- must_not_match|- env-args...   (optional: NOWRAP=1, PREP_CMD='...', VARGS='...')
  local name=$1 want=$2 must=$3 mustnot=$4; shift 4
  mkrepo "$VR"
  if [ -n "${PREP_CMD:-}" ]; then (cd "$VR" && eval "$PREP_CMD"); fi
  env -u ANDROID_HOME -u ANDROID_SDK_ROOT "$@" "$VR/scripts/verify.sh" ${VARGS:-} >"$T/v.out" 2>&1; local rc=$?
  local good=1
  [ $rc -eq "$want" ] || good=0
  [ "$must" = "-" ]    || grep -Eq -- "$must" "$T/v.out"    || good=0
  [ "$mustnot" = "-" ] || ! grep -Eq -- "$mustnot" "$T/v.out" || good=0
  if [ $good -eq 1 ]; then ok "verify: $name"; else bad "verify: $name (rc=$rc, want $want; must='$must' mustnot='$mustnot')" "$T/v.out"; fi
}
ANY_BAD=' (FAIL|BLOCKED)  +'
vcase "all steps pass => OVERALL: PASS"                       0 'OVERALL: PASS' "$ANY_BAD"                  ANDROID_HOME=$SDK
vcase "AndroidX signature permission tolerated"              0 'OVERALL: PASS' "$ANY_BAD"                  ANDROID_HOME=$SDK FAKE_PERMS=com.x.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION
vcase "INTERNET in APK => FAIL"                              1 'OVERALL: FAIL' 'APK permissions.* PASS'    ANDROID_HOME=$SDK FAKE_PERMS=android.permission.INTERNET
vcase "failing test => FAIL"                                 1 'OVERALL: FAIL' 'JUnit reports.* PASS'      ANDROID_HOME=$SDK FAKE_TESTS=fail
vcase "skipped test => FAIL"                                 1 'OVERALL: FAIL' 'JUnit reports.* PASS'      ANDROID_HOME=$SDK FAKE_TESTS=skip
vcase "UP-TO-DATE test task => FAIL (not executed)"          1 'OVERALL: FAIL' 'task actually executed +PASS' ANDROID_HOME=$SDK FAKE_TESTS=uptodate
PREP_CMD='mkdir -p core/build/test-results/test && cp -r /dev/null /dev/null; echo "<testsuite name=\"s.StaleTest\" tests=\"1\" skipped=\"0\" failures=\"0\" errors=\"0\"><testcase name=\"x\"/></testsuite>" > core/build/test-results/test/TEST-s.StaleTest.xml' \
  vcase "stale JUnit reports are removed (NO-SOURCE run) => FAIL" 1 'OVERALL: FAIL' 'JUnit reports.* PASS'      ANDROID_HOME=$SDK FAKE_TESTS=none
PREP_CMD='mkdir -p app/build/outputs/apk/debug && echo stale > app/build/outputs/apk/debug/app-debug.apk' \
  vcase "stale APK is not claimed when assemble fails => FAIL"  1 'OVERALL: FAIL' 'APK built +PASS'          ANDROID_HOME=$SDK FAKE_ASSEMBLE=fail
PREP_CMD='mkdir -p app/build/reports && echo "<issues><issue severity=\"Warning\"/></issues>" > app/build/reports/lint-results-debug.xml' \
  vcase "stale lint report is removed (no new report) => FAIL"  1 'OVERALL: FAIL' 'lint report.* PASS'        ANDROID_HOME=$SDK FAKE_LINT=noreport
vcase "lint errors => FAIL"                                  1 'OVERALL: FAIL' 'lint report.* PASS'        ANDROID_HOME=$SDK FAKE_LINT=fail
vcase "wrong Gradle version => FAIL"                         1 'OVERALL: FAIL' 'runs Gradle 9.4.1 +PASS'   ANDROID_HOME=$SDK FAKE_VERSION=wrong
vcase "FAIL takes precedence over BLOCKED"                   1 'OVERALL: FAIL' 'OVERALL: BLOCKED'          ANDROID_HOME=$SDK2 FAKE_TESTS=fail
grep -Eq ' BLOCKED  +' $T/v.out && ok "verify: (precedence scenario really contained a BLOCKED step)" || bad "precedence scenario had no BLOCKED step" "$T/v.out"
vcase "SDK missing => OVERALL: BLOCKED, nothing reported FAIL" 1 'OVERALL: BLOCKED' ' FAIL  +'               FAKE_TESTS=pass
NOWRAP=1 vcase "missing wrapper + blocked tools => FAIL wins over BLOCKED" 1 'OVERALL: FAIL' 'OVERALL: BLOCKED' GRADLE_BIN=/nonexistent/gradle
grep -Eq ' BLOCKED  +' $T/v.out && ok "verify: (wrapper scenario really contained BLOCKED steps)" || bad "wrapper scenario had no BLOCKED step" "$T/v.out"
vcase "network failure running tests => BLOCKED not FAIL"    1 'OVERALL: BLOCKED' ' FAIL  +'               ANDROID_HOME=$SDK FAKE_TESTS=netfail
vcase "network failure assembling => BLOCKED, no APK claimed" 1 'OVERALL: BLOCKED' 'APK built +PASS| FAIL  +' ANDROID_HOME=$SDK FAKE_ASSEMBLE=netfail
vcase "unaccepted SDK licence => BLOCKED"                    1 'OVERALL: BLOCKED' ' FAIL  +'               ANDROID_HOME=$SDK FAKE_ASSEMBLE=nolicense
# baseline recording
mkrepo "$VR"
env -u ANDROID_SDK_ROOT ANDROID_HOME=$SDK "$VR/scripts/verify.sh" --record-baseline >"$T/v.out" 2>&1; rc=$?
if [ $rc -eq 0 ] && grep -Eq '^tests=[0-9]+$' "$VR/docs/test-baseline.txt"; then ok "verify: --record-baseline writes the executed count"; else bad "record-baseline" "$T/v.out"; fi
env -u ANDROID_SDK_ROOT ANDROID_HOME=$SDK "$VR/scripts/verify.sh" >"$T/v.out" 2>&1 && ok "verify: passes against the recorded baseline" || bad "baseline run" "$T/v.out"
echo "tests=1" >"$VR/docs/test-baseline.txt"
env -u ANDROID_SDK_ROOT ANDROID_HOME=$SDK "$VR/scripts/verify.sh" >"$T/v.out" 2>&1; rc=$?
{ [ $rc -eq 1 ] && grep -q 'OVERALL: FAIL' "$T/v.out"; } && ok "verify: baseline mismatch => FAIL" || bad "baseline mismatch" "$T/v.out"

############################ wrapper / bootstrap / package ############################
R=$T/repo; NOWRAP=1 mkrepo "$R"; G="git -C $R -c user.name=t -c user.email=t@t"
expect "wrapper check: missing wrapper rejected"            1 $R/scripts/check_wrapper.sh
expect "bootstrap: BLOCKED (rc 3) when gradle is unavailable" 3 env GRADLE_BIN=/nonexistent/gradle $R/scripts/bootstrap-wrapper.sh
expect "bootstrap: passes pinned args, verifies jar (fake gradle)" 0 env GRADLE_BIN=$ROOT/scripts/selftest/fake_gradle.sh FAKE_JAR=$R/dummy.jar SKIP_OFFICIAL_SHA_CHECK=1 $R/scripts/bootstrap-wrapper.sh
expect "wrapper check: uncommitted wrapper rejected"        1 $R/scripts/check_wrapper.sh
expect "wrapper check: --allow-uncommitted accepts"         0 $R/scripts/check_wrapper.sh --allow-uncommitted
expect "package: refuses a dirty tree"                      1 $R/scripts/package.sh $T/out/x.zip
$G add -A; $G update-index --chmod=+x gradlew; $G commit -qm wrapper
expect "wrapper check: committed wrapper accepted"          0 $R/scripts/check_wrapper.sh
expect "package: zip with complete wrapper"                 0 $R/scripts/package.sh $T/out/ok.zip
python3 - $T/out/ok.zip <<'PY' && ok "package: zip independently inspected (wrapper files, exec bit)" || bad "zip inspection"
import sys, zipfile
z = zipfile.ZipFile(sys.argv[1]); n = set(z.namelist()); p = "patronhubdevs-secure-messages/"
need = [p+f for f in ("gradlew","gradlew.bat","gradle/wrapper/gradle-wrapper.jar","gradle/wrapper/gradle-wrapper.properties")]
sys.exit(0 if all(x in n for x in need) and (z.getinfo(p+"gradlew").external_attr>>16)&0o100 else 1)
PY
printf 'x' >>$R/gradle/wrapper/gradle-wrapper.jar; $G commit -qam tamper
expect "wrapper check: tampered jar rejected (pin mismatch)" 1 $R/scripts/check_wrapper.sh
expect "package: refuses a tampered wrapper"                1 $R/scripts/package.sh $T/out/bad.zip
$G checkout -q HEAD~1 -- gradle/wrapper/gradle-wrapper.jar; $G commit -qm "restore jar"
expect "wrapper check: restored wrapper accepted again"     0 $R/scripts/check_wrapper.sh

# --- executable-bit investigation ---
$G update-index --chmod=-x gradlew; $G commit -qm "drop exec bit in the index"
expect "exec bit: index mode 100644 is rejected even though the working file is +x" 1 $R/scripts/check_wrapper.sh
[ -x $R/gradlew ] && ok "exec bit: (working-tree file is still executable, so the check reads the INDEX)" || bad "worktree exec bit"
$G commit -a -q --allow-empty -m "commit -a"
mode=$($G ls-files -s gradlew | cut -d' ' -f1)
[ "$mode" = 100755 ] && ok "exec bit: root cause confirmed, 'git commit -a' re-stages the working-tree +x (mode $mode)" || bad "commit -a behaviour (mode $mode)"
expect "exec bit: check accepts after the bit was silently restored" 0 $R/scripts/check_wrapper.sh

echo; echo "SELFTEST: ${pass} passed, ${fail} failed"
[ $fail -eq 0 ]
