#!/usr/bin/env python3
"""Classify expensive PR-only audits and fingerprint their build inputs.

A cache hit is an optimization for PRs, never a release proof. Invalid or
unavailable Git comparisons request both audits without reusable keys.
"""
import fnmatch
import hashlib
import subprocess
import sys

COMMON = (
    "*.gradle", "*.gradle.kts", "*.toml", "*.lockfile", "*.properties",
    "gradle.lockfile", "gradle/*", "gradlew", "gradlew.bat",
    "app/ircSettingsPlugin/*", "buildSrc/*", "build-logic/*",
    ".github/workflows/ci.yml", ".github/workflows/candidate.yml",
    ".github/workflows/release.yml", ".github/workflows/reproducible*.yml",
    ".github/actions/*", ".gitattributes", ".gitmodules",
    "tools/install_pinned_gradle.sh", "tools/ci_reproducibility.py",
    "*.jar", "*.aar", "*.so", "*.apk", "*.aab",
)
APK = (
    "app/src/main/cpp/*", "third_party/*", "*/jniLibs/*",
    "*/AndroidManifest.xml", "*CMakeLists.txt", "*.cmake",
    "*proguard*", "*consumer-rules*", "*.jks", "*.keystore",
    "app/libs/*",
)
CATALOG = (
    "tools/audit_kotlin_compiler.init.gradle",
    "tools/prepare_robolectric_jars.sh",
)

def matches(path, patterns):
    return any(fnmatch.fnmatchcase(path, pattern) for pattern in patterns)

def relevant(path, kind):
    return matches(path, COMMON + (APK if kind == "apk" else CATALOG))

def git(*args):
    return subprocess.check_output(["git", *args])

def classify(base):
    if len(base) != 40 or any(c not in "0123456789abcdefABCDEF" for c in base):
        raise ValueError("invalid base SHA")
    merge_base = git("merge-base", base, "HEAD").decode("ascii").strip()
    changed = [
        p.decode("utf-8", "surrogateescape")
        for p in git("diff", "--no-renames", "--name-only", "-z", merge_base, "HEAD", "--").split(b"\0")
        if p
    ]
    entries = git("ls-tree", "-r", "-z", "--full-tree", "HEAD").split(b"\0")
    result = {}
    for kind in ("apk", "catalog"):
        reasons = [p for p in changed if relevant(p, kind)]
        digest = hashlib.sha256()
        for entry in entries:
            if entry:
                _, path = entry.split(b"\t", 1)
                if relevant(path.decode("utf-8", "surrogateescape"), kind):
                    digest.update(entry + b"\0")
        result[kind] = (bool(reasons), digest.hexdigest())
        if reasons:
            print(f"{kind}: {reasons!r}", file=sys.stderr)
    return result

def main():
    try:
        result = classify(sys.argv[1])
    except (IndexError, ValueError, OSError, subprocess.CalledProcessError):
        print("Unable to classify safely; both audits required.", file=sys.stderr)
        result = {kind: (True, "") for kind in ("apk", "catalog")}
    for kind, (required, fingerprint) in result.items():
        print(f"{kind}={'true' if required else 'false'}")
        print(f"{kind}_fingerprint={fingerprint}")

if __name__ == "__main__":
    main()
