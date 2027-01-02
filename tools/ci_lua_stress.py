#!/usr/bin/env python3
"""PR-only exact-input fingerprint for the native Lua host stress workload.

The path filter is deliberately conservative, including the previous stress
classifier's inputs and build/repository metadata. Git entry modes, names and
blob IDs include deletions, renames and content changes. Unknown environment or
Git errors never produce a reusable proof.
"""
import fnmatch
import hashlib
import os
import subprocess
import sys

INPUTS = (
    "*[Ll][Uu][Aa]*", "*.lua", "app/src/main/cpp/*", "third_party/*",
    "chatlib/*", "app/ircSettingsPlugin/*", "app/src/*/AndroidManifest.xml",
    "app/src/main/java/io/mrarm/irc/IRCService.java",
    "app/src/main/java/io/mrarm/irc/config/BackupManager.java",
    ".github/*", "tools/*", "gradle/*", "gradlew", "gradlew.bat",
    "*.gradle", "*.gradle.kts", "gradle.properties", "*/CMakeLists.txt",
    "*.cmake", ".gitattributes", ".gitmodules", "*.toml", "*.lockfile",
    "*.jar", "*.aar", "*.so", "*.h", "*.c", "*.cpp",
)


def relevant(path):
    # Markdown in docs is not read by HostLuaRuntimeTest/HostLuaStressTest.
    # Lua examples remain inputs, even when stored under docs.
    if path.startswith("docs/") and path.endswith(".md"):
        return False
    return any(fnmatch.fnmatchcase(path, pattern) for pattern in INPUTS)


def fingerprint(environment):
    if not environment or any(not value for value in environment):
        raise ValueError("Missing toolchain identity")
    digest = hashlib.sha256()
    for value in environment:
        digest.update(value.encode("utf-8") + b"\0")
    entries = subprocess.check_output(
        ["git", "ls-tree", "-r", "-z", "--full-tree", "HEAD"]
    ).split(b"\0")
    count = 0
    for entry in entries:
        if not entry:
            continue
        metadata, raw_path = entry.split(b"\t", 1)
        if relevant(raw_path.decode("utf-8", "surrogateescape")):
            # Gitlinks can conceal untracked inputs: do not reuse proofs.
            if not metadata.startswith((b"100644 blob ", b"100755 blob ")):
                raise ValueError("Unsupported Git input: " + repr(raw_path))
            digest.update(entry + b"\0")
            count += 1
    if not count:
        raise ValueError("Empty input inventory")
    return digest.hexdigest()


def toolchain():
    env = [os.environ.get(name, "") for name in
           ("ImageOS", "ImageVersion", "RUNNER_OS", "RUNNER_ARCH")]
    for command in (["java", "-version"], ["javac", "-version"],
                    ["cmake", "--version"], ["cc", "--version"]):
        env.append(subprocess.check_output(
            command, stderr=subprocess.STDOUT).decode("utf-8").strip())
    return env


def main():
    try:
        result = fingerprint(toolchain())
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        print("Lua stress proof unavailable: " + str(error), file=sys.stderr)
        result = ""
    print("fingerprint=" + result)


if __name__ == "__main__":
    main()
