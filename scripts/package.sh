#!/usr/bin/env bash
# Builds a ZIP of the COMMITTED tree (git archive) and verifies it contains the complete Gradle wrapper.
# Refuses to package an uncommitted/dirty tree or an incomplete wrapper.
# usage: scripts/package.sh [output.zip]      (default: dist/patronhubdevs-secure-messages-<shorthash>.zip)
set -euo pipefail
cd "$(dirname "$0")/.."
. scripts/wrapper-pins.env
PREFIX=patronhubdevs-secure-messages
[ -z "$(git status --porcelain)" ] || { echo "FAIL: working tree is not clean; commit or stash first."; git status --short; exit 1; }
scripts/check_wrapper.sh || { echo "FAIL: wrapper is incomplete or not committed; not packaging."; exit 1; }

HASH=$(git rev-parse HEAD); SHORT=$(git rev-parse --short HEAD)
OUT="${1:-dist/${PREFIX}-${SHORT}.zip}"
mkdir -p "$(dirname "$OUT")"; rm -f "$OUT"
git archive --format=zip --prefix="${PREFIX}/" -o "$OUT" HEAD

PREFIX="$PREFIX" OUT="$OUT" WANT_JAR_SHA="$WRAPPER_JAR_SHA256" python3 - <<'PY'
import hashlib, os, subprocess, sys, zipfile
prefix, out, want = os.environ["PREFIX"] + "/", os.environ["OUT"], os.environ["WANT_JAR_SHA"]
z = zipfile.ZipFile(out)
names = {n for n in z.namelist() if not n.endswith("/")}
tracked = set(subprocess.check_output(["git", "ls-files"], text=True).split("\n")) - {""}
expected = {prefix + t for t in tracked}
problems = []
if names != expected:
    problems.append(f"zip contents differ from git ls-files: missing={sorted(expected-names)[:5]} extra={sorted(names-expected)[:5]}")
for f in ("gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties"):
    if prefix + f not in names:
        problems.append(f"missing {f}")
jar = prefix + "gradle/wrapper/gradle-wrapper.jar"
if jar in names and hashlib.sha256(z.read(jar)).hexdigest() != want:
    problems.append("wrapper jar in zip does not match the pinned sha256")
info = z.getinfo(prefix + "gradlew") if prefix + "gradlew" in names else None
if info is not None and not (info.external_attr >> 16) & 0o100:
    problems.append("gradlew lost its executable bit in the zip")
if problems:
    print("PACKAGE_RESULT: FAIL " + "; ".join(problems)); sys.exit(1)
print(f"PACKAGE_RESULT: PASS files={len(names)} (== git ls-files) wrapper complete, jar sha256 matches, gradlew executable")
PY
echo "commit: $HASH"
echo "zip:    $OUT"
( command -v sha256sum >/dev/null && sha256sum "$OUT" ) || shasum -a 256 "$OUT"
