#!/usr/bin/env bash
# Verifies the Gradle wrapper is complete, matches the pinned inputs and (unless --allow-uncommitted) is committed.
# exit 0 = OK, 1 = problem (reasons printed)
set -u
cd "$(dirname "$0")/.."
. scripts/wrapper-pins.env
ALLOW_UNCOMMITTED=0; [ "${1:-}" = "--allow-uncommitted" ] && ALLOW_UNCOMMITTED=1
FILES=(gradlew gradlew.bat gradle/wrapper/gradle-wrapper.jar gradle/wrapper/gradle-wrapper.properties)
problems=0
bad() { echo "wrapper problem: $*"; problems=$((problems+1)); }

sha256() { if command -v sha256sum >/dev/null 2>&1; then sha256sum "$1" | cut -d' ' -f1; else shasum -a 256 "$1" | cut -d' ' -f1; fi; }

for f in "${FILES[@]}"; do [ -f "$f" ] || bad "missing $f"; done
if [ -f gradle/wrapper/gradle-wrapper.properties ]; then
  grep -Fxq "distributionUrl=https\\://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-${DISTRIBUTION_TYPE}.zip" gradle/wrapper/gradle-wrapper.properties \
    || bad "distributionUrl is not gradle-${GRADLE_VERSION}-${DISTRIBUTION_TYPE}.zip"
  grep -Fxq "distributionSha256Sum=${DISTRIBUTION_SHA256}" gradle/wrapper/gradle-wrapper.properties \
    || bad "distributionSha256Sum missing or different from the pinned value"
fi
if [ -f gradle/wrapper/gradle-wrapper.jar ]; then
  got=$(sha256 gradle/wrapper/gradle-wrapper.jar)
  [ "$got" = "$WRAPPER_JAR_SHA256" ] || bad "wrapper jar sha256 $got != pinned $WRAPPER_JAR_SHA256"
  python3 - <<'PY' || bad "wrapper jar is not a valid jar containing GradleWrapperMain"
import sys, zipfile
z = zipfile.ZipFile("gradle/wrapper/gradle-wrapper.jar")
sys.exit(0 if "org/gradle/wrapper/GradleWrapperMain.class" in z.namelist() and z.testzip() is None else 1)
PY
fi
[ -f gradlew ] && { head -c 2 gradlew | grep -q '#!' || bad "gradlew has no shebang"; }

if [ $ALLOW_UNCOMMITTED -eq 0 ]; then
  if ! git rev-parse --git-dir >/dev/null 2>&1; then
    bad "not a git repository"
  else
    for f in "${FILES[@]}"; do git ls-files --error-unmatch "$f" >/dev/null 2>&1 || bad "$f is not tracked by git (commit it)"; done
    [ -z "$(git status --porcelain -- "${FILES[@]}")" ] || bad "wrapper files have uncommitted changes"
    mode=$(git ls-files -s gradlew | cut -d' ' -f1)
    [ "$mode" = "100755" ] || bad "gradlew is not committed as executable (mode ${mode:-none}, need 100755)"
  fi
fi

if [ $problems -eq 0 ]; then echo "wrapper OK: ${GRADLE_VERSION}-${DISTRIBUTION_TYPE}, jar sha256 matches pin$([ $ALLOW_UNCOMMITTED -eq 0 ] && echo ', committed')"; exit 0; fi
exit 1
