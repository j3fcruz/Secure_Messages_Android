#!/usr/bin/env bash
# FAKE gradlew for scripts/selftest.sh ONLY. It imitates Gradle task output and output files under env control.
# It is not a build, and nothing it produces is a project result.
set -u
args="$*"

gen_reports() { # mode: pass|fail|skip, module  -> JUnit XML for every *Test class found in <module>/src/test/kotlin
  python3 - "$1" "${2:-core}" <<'PY'
import glob, os, re, sys
mode, mod = sys.argv[1], sys.argv[2]
out = mod + "/build/test-results/test"
os.makedirs(out, exist_ok=True)
injected = False
for p in sorted(glob.glob(mod + "/src/test/kotlin/**/*.kt", recursive=True)):
    src = open(p, encoding="utf-8").read()
    pkg = re.search(r"^package\s+([\w.]+)", src, re.M)
    for m in re.finditer(r"^\s*(?:internal\s+|private\s+|open\s+)*class\s+(\w+Test)\b", src, re.M):
        fq = (pkg.group(1) + "." if pkg else "") + m.group(1)
        a, b = "<testcase name='a' classname='%s'/>" % fq, "<testcase name='b' classname='%s'/>" % fq
        fails = skips = 0
        if not injected and mode == "fail":
            a = "<testcase name='a' classname='%s'><failure message='boom'/></testcase>" % fq; fails = 1; injected = True
        if not injected and mode == "skip":
            a = "<testcase name='a' classname='%s'><skipped/></testcase>" % fq; skips = 1; injected = True
        open(os.path.join(out, "TEST-%s.xml" % fq), "w").write(
            "<?xml version='1.0'?><testsuite name='%s' tests='2' skipped='%d' failures='%d' errors='0'>%s%s</testsuite>" % (fq, skips, fails, a, b))
PY
}

case "$args" in
  *--version*)
    if [ "${FAKE_VERSION:-ok}" = wrong ]; then printf '\nGradle 8.0\n'; else printf '\n------------------------------\nGradle 9.4.1\n------------------------------\n'; fi
    exit 0 ;;
  *:core:cleanTest*)
    echo "> Task :core:cleanTest"
    case "${FAKE_TESTS:-pass}" in
      netfail)  echo "Caused by: java.net.UnknownHostException: repo.maven.apache.org" >&2; exit 1 ;;
      none)     echo "> Task :core:test NO-SOURCE"; exit 0 ;;
      uptodate) echo "> Task :core:test UP-TO-DATE"; exit 0 ;;
      fail)     echo "> Task :core:test FAILED"; gen_reports fail; exit 1 ;;
      skip)     echo "> Task :core:test"; gen_reports skip; exit 0 ;;
      *)        echo "> Task :core:test"; gen_reports pass; exit 0 ;;
    esac ;;
  *:messaging:cleanTest*)
    echo "> Task :messaging:cleanTest"
    case "${FAKE_TESTS:-pass}" in
      netfail)  echo "Caused by: java.net.UnknownHostException: repo.maven.apache.org" >&2; exit 1 ;;
      none)     echo "> Task :messaging:test NO-SOURCE"; exit 0 ;;
      uptodate) echo "> Task :messaging:test UP-TO-DATE"; exit 0 ;;
      fail)     echo "> Task :messaging:test FAILED"; gen_reports fail messaging; exit 1 ;;
      skip)     echo "> Task :messaging:test"; gen_reports skip messaging; exit 0 ;;
      *)        echo "> Task :messaging:test"; gen_reports pass messaging; exit 0 ;;
    esac ;;
  *:app:assembleDebug*)
    case "${FAKE_ASSEMBLE:-pass}" in
      fail)      echo "> Task :app:compileDebugKotlin FAILED" >&2; exit 1 ;;
      netfail)   echo "Could not GET 'https://dl.google.com/dl/android/maven2/x.pom'" >&2; exit 1 ;;
      nolicense) echo "You have not accepted the license agreements of the following SDK components" >&2; exit 1 ;;
      *)         mkdir -p app/build/outputs/apk/debug; head -c 2048 /dev/urandom >app/build/outputs/apk/debug/app-debug.apk
                 echo "> Task :app:assembleDebug"; exit 0 ;;
    esac ;;
  *:app:lintDebug*)
    mkdir -p app/build/reports
    case "${FAKE_LINT:-pass}" in
      fail)     echo "<issues><issue severity='Error'/></issues>" >app/build/reports/lint-results-debug.xml; echo "Lint found errors" >&2; exit 1 ;;
      noreport) echo "> Task :app:lintDebug"; exit 0 ;;
      *)        echo "<issues><issue severity='Warning'/></issues>" >app/build/reports/lint-results-debug.xml; echo "> Task :app:lintDebug"; exit 0 ;;
    esac ;;
  *) echo "fake gradlew: unexpected arguments: $args" >&2; exit 2 ;;
esac
