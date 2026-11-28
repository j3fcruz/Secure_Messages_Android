#!/usr/bin/env python3
"""Check `aapt2 dump permissions` output. Policy: no network permission, ever. Tolerated entries:
  - AndroidX's own signature permission <applicationId>.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION
  - android.permission.CAMERA (QR scanning, requested at runtime only when the user opens the scanner)
  - android.permission.WAKE_LOCK and RECEIVE_BOOT_COMPLETED (merged in by WorkManager for the auto-delete job)
usage: check_apk_permissions.py AAPT2_OUTPUT_FILE"""
import re, sys

ALLOWED = re.compile(
    r"^([\w.]+\.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION|android\.permission\.(CAMERA|WAKE_LOCK|RECEIVE_BOOT_COMPLETED))$"
)

def main() -> int:
    text = open(sys.argv[1], encoding="utf-8", errors="replace").read()
    pkg = re.search(r"^package:\s*(?:name=')?([\w.]+)", text, re.M)
    if not pkg:
        print("PERMISSIONS_RESULT: FAIL output is not valid aapt2 permission output (no package line)")
        return 1
    perms = re.findall(r"^uses-permission(?:-sdk-23)?:\s*name='([^']+)'", text, re.M)
    bad = [p for p in perms if not ALLOWED.match(p)]
    if bad:
        print("PERMISSIONS_RESULT: FAIL unexpected permissions:", ", ".join(bad))
        return 1
    print(f"PERMISSIONS_RESULT: PASS package={pkg.group(1)} requested={perms or 'none'} (no network permission)")
    return 0

if __name__ == "__main__":
    sys.exit(main())
