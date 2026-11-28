#!/usr/bin/env python3
"""Parse an Android lint XML report. Fails on any Error/Fatal issue or if no report exists.
usage: check_lint.py SEARCH_DIR [FILENAME]   (default FILENAME: lint-results-debug.xml)"""
import os, sys
import xml.etree.ElementTree as ET

def main() -> int:
    root_dir = sys.argv[1]
    name = sys.argv[2] if len(sys.argv) > 2 else "lint-results-debug.xml"
    found = [os.path.join(d, name) for d, _, fs in os.walk(root_dir) if name in fs]
    if not found:
        print(f"LINT_RESULT: FAIL no {name} under {root_dir}")
        return 1
    counts = {}
    for path in found:
        for issue in ET.parse(path).getroot().iter("issue"):
            sev = issue.get("severity", "Unknown")
            counts[sev] = counts.get(sev, 0) + 1
    bad = counts.get("Error", 0) + counts.get("Fatal", 0)
    summary = " ".join(f"{k}={v}" for k, v in sorted(counts.items())) or "no issues"
    print(f"LINT_RESULT: {'FAIL' if bad else 'PASS'} report={found[0]} {summary}")
    return 1 if bad else 0

if __name__ == "__main__":
    sys.exit(main())
