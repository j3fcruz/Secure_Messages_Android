#!/usr/bin/env bash
# FAKE `gradle` for scripts/selftest.sh ONLY: checks the arguments bootstrap-wrapper.sh passes and emits dummy wrapper files.
sha="$(printf 'a%.0s' $(seq 64))"
want="wrapper --gradle-version 9.4.1 --distribution-type bin --gradle-distribution-sha256-sum $sha"
[[ "$*" == "$want"* ]] || { echo "fake gradle: unexpected args: $*" >&2; exit 2; }
[ -f settings.gradle ] || { echo "fake gradle: expected a settings file" >&2; exit 2; }
mkdir -p gradle/wrapper; printf '#!/bin/sh\necho fake\n' >gradlew; echo "@echo fake" >gradlew.bat
cp "$FAKE_JAR" gradle/wrapper/gradle-wrapper.jar
printf 'distributionUrl=https\\://services.gradle.org/distributions/gradle-9.4.1-bin.zip\ndistributionSha256Sum=%s\n' "$sha" >gradle/wrapper/gradle-wrapper.properties
