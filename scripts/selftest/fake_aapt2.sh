#!/usr/bin/env bash
# FAKE aapt2 for scripts/selftest.sh ONLY. Prints permissions from $FAKE_PERMS.
[ "${1:-}" = dump ] && [ "${2:-}" = permissions ] || { echo "fake aapt2: unexpected arguments: $*" >&2; exit 2; }
echo "package: com.patronhubdevs.securemessages.debug"
for p in ${FAKE_PERMS:-}; do echo "uses-permission: name='$p'"; done
