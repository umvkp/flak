#!/usr/bin/env python3
"""Writes EVIDENCE.md beside a release APK: what was verified for it, read from this checkout's reports (the audit of 8.2.7:
a release folder held the APK, its SHA-256 and mapping, but no test or lint results, and the numbers in the docs could not be
traced to a build).

Usage: tools/release_evidence.py /path/to/releases/FlaK-x.y.z [--device "what was checked on the device"]
Run it after the full suite (testDebugUnitTest), lintDebug and the signed assembleRelease of the same commit.
"""
import argparse, glob, hashlib, os, subprocess, sys, time
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def sh(*args):
    return subprocess.run(args, cwd=ROOT, capture_output=True, text=True).stdout.strip()


def tests():
    total = failures = errors = skipped = 0
    failed, newest = [], 0.0
    for p in glob.glob(os.path.join(ROOT, "app/build/test-results/testDebugUnitTest/*.xml")):
        newest = max(newest, os.path.getmtime(p))
        r = ET.parse(p).getroot()
        total += int(r.get("tests")); failures += int(r.get("failures")); errors += int(r.get("errors")); skipped += int(r.get("skipped"))
        for c in r.iter("testcase"):
            if c.find("failure") is not None or c.find("error") is not None:
                failed.append(f"{c.get('classname')}#{c.get('name')}")
    return total, failures, errors, skipped, failed, newest, len(glob.glob(os.path.join(ROOT, "app/build/test-results/testDebugUnitTest/*.xml")))


def test_classes():
    """How many test classes the sources hold: a report folder with far fewer is a filtered run, never the full suite."""
    return sum(1 for p in glob.glob(os.path.join(ROOT, "app/src/test/java/**/*.kt"), recursive=True)
               if "@Test" in open(p, encoding="utf-8").read())


def lint():
    p = os.path.join(ROOT, "app/build/reports/lint-results-debug.xml")
    if not os.path.exists(p):
        return None
    counts = {}
    for i in ET.parse(p).getroot().iter("issue"):
        counts[i.get("severity")] = counts.get(i.get("severity"), 0) + 1
    return counts, os.path.getmtime(p)


def certificate(apk):
    sdk = os.environ.get("ANDROID_HOME", os.path.expanduser("~/Library/Android/sdk"))
    tools = sorted(glob.glob(os.path.join(sdk, "build-tools/*/apksigner")))
    if not tools:
        return "apksigner not found"
    # apksigner is a Java tool: without java on PATH it fails, which read as «unsigned» (8.2.13's EVIDENCE.md).
    env = dict(os.environ)
    java_home = env.get("JAVA_HOME") or "/opt/homebrew/opt/openjdk@21"
    if os.path.isdir(os.path.join(java_home, "bin")):
        env["JAVA_HOME"] = java_home
        env["PATH"] = os.path.join(java_home, "bin") + os.pathsep + env.get("PATH", "")
    run = subprocess.run([tools[-1], "verify", "--print-certs", apk], capture_output=True, text=True, env=env)
    found = next((l.rsplit(":", 1)[1].strip() for l in run.stdout.splitlines() if "certificate SHA-256" in l), None)
    if found:
        return found
    return "unsigned or unreadable" + (f" (apksigner: {run.stderr.strip().splitlines()[0]})" if run.stderr.strip() else "")


def main():
    a = argparse.ArgumentParser()
    a.add_argument("release_dir")
    a.add_argument("--device", default="not checked on a device for this build")
    args = a.parse_args()
    apks = glob.glob(os.path.join(args.release_dir, "*.apk"))
    if len(apks) != 1:
        sys.exit(f"expected one APK in {args.release_dir}, found {len(apks)}")
    apk = apks[0]
    digest = hashlib.sha256(open(apk, "rb").read()).hexdigest()
    total, failures, errors, skipped, failed, tested_at, reports = tests()
    classes = test_classes()
    partial = reports < classes * 0.9
    lint_result = lint()
    dirty = sh("git", "status", "--porcelain", "--untracked-files=no")
    version = dict(l.split("=", 1) for l in open(os.path.join(ROOT, "version.properties")) if "=" in l and not l.startswith("#"))
    lines = [
        f"# {os.path.basename(apk)}", "",
        f"- Version: {version.get('VERSION', '?').strip()} ({version.get('VERSION_CODE', '?').strip()})",
        f"- Commit: {sh('git', 'rev-parse', 'HEAD')}" + (" (working tree had uncommitted changes)" if dirty else ""),
        f"- APK SHA-256: `{digest}`",
        f"- Signing certificate SHA-256: `{certificate(apk)}`",
        f"- Unit and Robolectric suite ({time.strftime('%Y-%m-%d %H:%M', time.localtime(tested_at)) if tested_at else 'no reports'}): "
        f"{total} tests, {failures} failures, {errors} errors, {skipped} skipped"
        + (f" — PARTIAL RUN ({reports} of {classes} test classes reported), not a full-suite pass" if partial else ""),
    ]
    lines += [f"  - failed: {f}" for f in failed]
    if lint_result:
        counts, at = lint_result
        lines.append(f"- Lint ({time.strftime('%Y-%m-%d %H:%M', time.localtime(at))}): {counts.get('Error', 0) + counts.get('Fatal', 0)} errors, "
                     f"{counts.get('Warning', 0)} warnings, {counts.get('Hint', 0) + counts.get('Information', 0)} hints")
    else:
        lines.append("- Lint: no report")
    lines.append(f"- Device: {args.device}")
    out = os.path.join(args.release_dir, "EVIDENCE.md")
    open(out, "w").write("\n".join(lines) + "\n")
    print(open(out).read())


if __name__ == "__main__":
    main()
