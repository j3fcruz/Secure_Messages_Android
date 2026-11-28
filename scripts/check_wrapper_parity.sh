#!/usr/bin/env bash
# Verifies the Linux/macOS (gradlew) and Windows (gradlew.bat) entry points are genuine, unmodified, correctly
# line-ended, and bootstrap the SAME distribution through the SAME jar + gradle-wrapper.properties.
# Complements check_wrapper.sh (completeness/pins/commit state). No network or Gradle needed.
# exit 0 = OK, 1 = problem
set -u
cd "$(dirname "$0")/.."
. scripts/wrapper-pins.env
problems=0; bad() { echo "parity problem: $*"; problems=$((problems+1)); }
sha256() { if command -v sha256sum >/dev/null 2>&1; then sha256sum | cut -d' ' -f1; else shasum -a 256 | cut -d' ' -f1; fi; }

[ -f gradlew ] && [ -f gradlew.bat ] || { echo "parity problem: gradlew and/or gradlew.bat missing"; exit 1; }

# 1. line endings
grep -q $'\r' gradlew && bad "gradlew contains CR characters (must be LF-only; Linux/macOS would fail with 'bad interpreter')"
[ "$(grep -vc $'\r$' gradlew.bat)" = "0" ] || bad "gradlew.bat has lines without CRLF (must be CRLF for cmd.exe)"

# 2. scripts are the unmodified Gradle ${GRADLE_VERSION} originals
[ "$(sha256 < gradlew)" = "$GRADLEW_SHA256" ] || bad "gradlew differs from the pinned Gradle ${GRADLE_VERSION} original"
[ "$(tr -d '\r' < gradlew.bat | sha256)" = "$GRADLEW_BAT_LF_SHA256" ] || bad "gradlew.bat differs from the pinned Gradle ${GRADLE_VERSION} original"

# 3. both entry points load the same jar; the jar reads the single gradle-wrapper.properties next to it
grep -Fq 'gradle/wrapper/gradle-wrapper.jar' gradlew     || bad "gradlew does not launch gradle/wrapper/gradle-wrapper.jar"
grep -Fq 'gradle\wrapper\gradle-wrapper.jar' gradlew.bat || bad "gradlew.bat does not launch gradle\\wrapper\\gradle-wrapper.jar"
n=$(find . -name gradle-wrapper.properties -not -path './.git/*' -not -path '*/build/*' | wc -l)
[ "$n" = "1" ] || bad "expected exactly one gradle-wrapper.properties, found $n"
grep -Fxq "distributionUrl=https\\://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-${DISTRIBUTION_TYPE}.zip" gradle/wrapper/gradle-wrapper.properties \
  || bad "distributionUrl is not the official services.gradle.org gradle-${GRADLE_VERSION}-${DISTRIBUTION_TYPE}.zip"
grep -Fxq "distributionSha256Sum=${DISTRIBUTION_SHA256}" gradle/wrapper/gradle-wrapper.properties || bad "distributionSha256Sum not pinned"
grep -Fxq "validateDistributionUrl=true" gradle/wrapper/gradle-wrapper.properties || bad "validateDistributionUrl is not true"

# 4. git keeps the line endings stable on every platform
for rule in 'gradlew *text eol=lf' '\*\.bat *text eol=crlf' '\*\.jar *binary'; do
  grep -Eq "^${rule}" .gitattributes 2>/dev/null || bad ".gitattributes lacks rule: ${rule}"
done

[ $problems -eq 0 ] && { echo "wrapper parity OK: gradlew (LF) and gradlew.bat (CRLF) are the pinned Gradle ${GRADLE_VERSION} originals sharing one jar and one properties file"; exit 0; }
exit 1
