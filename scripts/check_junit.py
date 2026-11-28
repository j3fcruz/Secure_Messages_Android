#!/usr/bin/env python3
"""Validate JUnit XML reports produced by an actual Gradle test run.

Counts come ONLY from the <testcase> elements and attributes of the execution reports.
Source annotation counts are printed for information and never decide pass/fail.

usage: check_junit.py RESULTS_DIR [--test-src DIR] [--baseline FILE] [--record-baseline]
exit:  0 = PASS, 1 = FAIL
"""
import argparse, glob, os, re, sys
import xml.etree.ElementTree as ET


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("results_dir")
    ap.add_argument("--test-src")
    ap.add_argument("--baseline")
    ap.add_argument("--record-baseline", action="store_true")
    a = ap.parse_args()

    problems, notes = [], []
    files = sorted(glob.glob(os.path.join(a.results_dir, "TEST-*.xml")))
    cases = failed = errored = skipped = 0
    suites = set()

    if not files:
        problems.append(f"no TEST-*.xml reports in {a.results_dir} (tests did not execute)")

    for path in files:
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError as e:
            problems.append(f"{os.path.basename(path)}: unreadable XML ({e})")
            continue
        for suite in ([root] if root.tag == "testsuite" else root.findall("testsuite")):
            name = suite.get("name", os.path.basename(path))
            suites.add(name)
            tcs = suite.findall("testcase")
            n_fail = sum(1 for t in tcs if t.find("failure") is not None)
            n_err = sum(1 for t in tcs if t.find("error") is not None)
            n_skip = sum(1 for t in tcs if t.find("skipped") is not None)
            for attr, actual in (("tests", len(tcs)), ("failures", n_fail), ("errors", n_err), ("skipped", n_skip)):
                declared = int(suite.get(attr, 0))
                if declared != actual:
                    problems.append(f"{name}: attribute {attr}={declared} but report contains {actual}")
            if not tcs:
                problems.append(f"{name}: suite contains zero test cases")
            cases += len(tcs); failed += n_fail; errored += n_err; skipped += n_skip

    passed = cases - failed - errored - skipped
    if files and cases == 0:
        problems.append("zero tests executed")
    if failed:
        problems.append(f"{failed} failed test(s)")
    if errored:
        problems.append(f"{errored} errored test(s)")
    if skipped:
        problems.append(f"{skipped} skipped test(s) (zero skips are required)")

    if a.test_src:
        declared_classes, static_count = set(), 0
        for p in glob.glob(os.path.join(a.test_src, "**", "*.kt"), recursive=True):
            src = open(p, encoding="utf-8").read()
            static_count += len(re.findall(r"^\s*@Test\b", src, re.M))
            pkg = re.search(r"^package\s+([\w.]+)", src, re.M)
            for cm in re.finditer(r"^\s*(?:internal\s+|private\s+|open\s+)*class\s+(\w+Test)\b", src, re.M):
                declared_classes.add((pkg.group(1) + "." if pkg else "") + cm.group(1))
        missing = sorted(declared_classes - suites)
        if missing:
            problems.append("test classes with no execution report: " + ", ".join(missing))
        print(f"info: static @Test annotations (informational only, not used for pass/fail): {static_count}")
        if cases != static_count:
            notes.append(f"WARN executed={cases} differs from static annotation count={static_count}; inspect for undiscovered tests")

    if a.baseline and not a.record_baseline:
        if os.path.exists(a.baseline):
            m = re.search(r"tests=(\d+)", open(a.baseline).read())
            if not m:
                problems.append(f"baseline {a.baseline} is unreadable")
            elif int(m.group(1)) != cases:
                problems.append(f"executed tests={cases} but committed baseline says {m.group(1)}")
        else:
            notes.append(f"NOTE no baseline recorded; after this passes run verify.sh --record-baseline and commit {a.baseline}")

    for n in notes:
        print(n)
    summary = f"executed={cases} passed={passed} failed={failed} errors={errored} skipped={skipped} suites={len(suites)}"
    if problems:
        for p in problems:
            print("problem:", p)
        print("JUNIT_RESULT: FAIL", summary)
        return 1
    if a.record_baseline and a.baseline:
        with open(a.baseline, "w") as f:
            f.write(f"tests={cases}\n")
        print(f"recorded baseline {a.baseline}: tests={cases}")
    print("JUNIT_RESULT: PASS", summary)
    return 0


if __name__ == "__main__":
    sys.exit(main())
