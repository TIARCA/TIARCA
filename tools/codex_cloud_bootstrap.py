#!/usr/bin/env python3
"""Deterministic TIARCA Codex Cloud checkout and Android toolchain preflight.

`checkout` and `check` never install tools. `setup` is the explicit Cloud
environment setup path: it installs only missing pinned Android SDK packages,
lets the checksum-pinned Gradle wrapper populate its distribution cache when
needed, and optionally reuses/fills the verified Robolectric cache.
"""

from __future__ import annotations

import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from typing import Callable


AUTHORIZED_BRANCH = "feature/identity-engine-complete"
EXPECTED_REMOTE = "TIARCA/TIARCA"
ANDROID_API = "36"
NDK_VERSION = "28.2.13676358"
CMAKE_VERSION = "3.22.1"
GRADLE_VERSION = "9.9.0"
MIN_PYTHON = (3, 9)
SUPPORTED_JAVA = {17, 21}


class BootstrapError(RuntimeError):
    pass


def command(args: list[str], cwd: Path, *, check: bool = True) -> subprocess.CompletedProcess[str]:
    result = subprocess.run(args, cwd=cwd, text=True, stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, check=False)
    if check and result.returncode:
        detail = result.stdout.strip()
        raise BootstrapError(f"command failed ({result.returncode}): {' '.join(args)}"
                             + (f"\n{detail}" if detail else ""))
    return result


def repo_root(path: Path) -> Path:
    result = command(["git", "-C", str(path), "rev-parse", "--show-toplevel"], path)
    return Path(result.stdout.strip()).resolve()


def clean_worktree(root: Path) -> bool:
    result = command(["git", "status", "--porcelain", "--untracked-files=normal"], root)
    return not result.stdout.strip()


def remote_matches(url: str) -> bool:
    value = url.strip()
    if value.startswith("git@github.com:"):
        value = value.removeprefix("git@github.com:")
    else:
        match = re.fullmatch(r"https?://github\.com/(.+)", value)
        if not match:
            return False
        value = match.group(1)
    value = value.removesuffix(".git").strip("/")
    return value.casefold() == EXPECTED_REMOTE.casefold()


def ensure_checkout(path: Path = Path.cwd()) -> Path:
    """Use only the authorized feature branch; preserve dirty/diverged checkouts."""
    root = repo_root(path)
    remote_url = command(["git", "remote", "get-url", "origin"], root).stdout.strip()
    if not remote_matches(remote_url):
        raise BootstrapError("origin is not the TIARCA/TIARCA GitHub repository; refusing checkout")
    if not clean_worktree(root):
        raise BootstrapError("worktree is dirty; preserving local changes and refusing checkout")

    current = command(["git", "branch", "--show-current"], root).stdout.strip()
    if current == AUTHORIZED_BRANCH:
        print(f"PASS checkout: already on {AUTHORIZED_BRANCH}; no files changed")
        return root

    remote_ref = f"refs/remotes/origin/{AUTHORIZED_BRANCH}"
    command(["git", "fetch", "--no-tags", "origin",
             f"refs/heads/{AUTHORIZED_BRANCH}:{remote_ref}"], root)
    target_sha = command(["git", "rev-parse", remote_ref], root).stdout.strip()
    head_sha = command(["git", "rev-parse", "HEAD"], root).stdout.strip()
    if command(["git", "merge-base", "--is-ancestor", head_sha, target_sha], root,
               check=False).returncode:
        raise BootstrapError("current HEAD is not an ancestor of the authorized branch; "
                             "preserving checkout and refusing to switch")

    has_local_target = command(["git", "show-ref", "--verify", "--quiet",
                                f"refs/heads/{AUTHORIZED_BRANCH}"], root,
                               check=False).returncode == 0
    if has_local_target:
        local_sha = command(["git", "rev-parse", f"refs/heads/{AUTHORIZED_BRANCH}"], root).stdout.strip()
        local_is_ancestor = command(["git", "merge-base", "--is-ancestor", local_sha,
                                     target_sha], root, check=False).returncode == 0
        remote_is_ancestor = command(["git", "merge-base", "--is-ancestor", target_sha,
                                      local_sha], root, check=False).returncode == 0
        if not local_is_ancestor and not remote_is_ancestor:
            raise BootstrapError("local and remote authorized branches diverged; preserving both")
        if local_is_ancestor and local_sha != target_sha:
            command(["git", "branch", "-f", AUTHORIZED_BRANCH, target_sha], root)
        command(["git", "switch", AUTHORIZED_BRANCH], root)
    else:
        command(["git", "switch", "--no-track", "-c", AUTHORIZED_BRANCH, remote_ref], root)
    print(f"PASS checkout: switched to {AUTHORIZED_BRANCH} at {target_sha[:12]}")
    return root


def major_version(output: str, pattern: str) -> int | None:
    match = re.search(pattern, output, re.IGNORECASE | re.MULTILINE)
    return int(match.group(1)) if match else None


def gradle_distribution(root: Path, gradle_home: Path) -> Path | None:
    candidates = list(gradle_home.glob(
        f"wrapper/dists/gradle-{GRADLE_VERSION}-bin/*/gradle-{GRADLE_VERSION}/bin/gradle"))
    return next((candidate for candidate in candidates
                 if candidate.is_file() and os.access(candidate, os.X_OK)), None)


def gradle_binary(root: Path, gradle_home: Path) -> Path | None:
    installed = shutil.which("gradle")
    if installed:
        result = command([installed, "--version"], root, check=False)
        if result.returncode == 0 and re.search(rf"Gradle {re.escape(GRADLE_VERSION)}\b", result.stdout):
            return Path(installed)
    return gradle_distribution(root, gradle_home)


def android_sdk() -> Path | None:
    values = [os.environ.get(name) for name in ("ANDROID_HOME", "ANDROID_SDK_ROOT")]
    values = [value for value in values if value]
    if not values:
        return None
    paths = {Path(value).expanduser().resolve() for value in values}
    if len(paths) != 1:
        raise BootstrapError("ANDROID_HOME and ANDROID_SDK_ROOT point to different SDKs")
    return paths.pop()


def sdkmanager(sdk: Path) -> Path | None:
    candidates = [
        sdk / "cmdline-tools" / "latest" / "bin" / "sdkmanager",
        sdk / "tools" / "bin" / "sdkmanager",
    ]
    found = shutil.which("sdkmanager")
    if found:
        candidates.insert(0, Path(found))
    return next((path for path in candidates if path.is_file()), None)


def cmake_binary(sdk: Path) -> Path | None:
    candidate = sdk / "cmake" / CMAKE_VERSION / "bin" / "cmake"
    if candidate.is_file():
        return candidate
    found = shutil.which("cmake")
    return Path(found) if found else None


def cache_destination() -> Path:
    gradle_home = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")).expanduser()
    configured = os.environ.get("ROBOLECTRIC_DEPENDENCY_DIR")
    return Path(configured).expanduser() if configured else gradle_home / "tiarca" / "robolectric"


def robolectric_artifacts(root: Path, java_major: int) -> list[tuple[str, str]]:
    source = (root / "tools" / "prepare_robolectric_jars.sh").read_text(encoding="utf-8")
    artifacts = re.findall(r"'([0-9]+-robolectric-[0-9]+(?:-[0-9]+)?-i7) ([a-f0-9]{64})'", source)
    if java_major == 17:
        artifacts = artifacts[:4]
    elif java_major == 21:
        artifacts = artifacts[:6]
    else:
        raise BootstrapError(f"Robolectric cache supports Java 17 or 21, not Java {java_major}")
    return artifacts


def robolectric_cache_valid(root: Path, destination: Path, java_major: int) -> bool:
    try:
        artifacts = robolectric_artifacts(root, java_major)
    except (OSError, BootstrapError):
        return False
    for version, expected in artifacts:
        jar = destination / f"android-all-instrumented-{version}.jar"
        if not jar.is_file():
            return False
        digest_state = hashlib.sha256()
        with jar.open("rb") as source:
            for block in iter(lambda: source.read(1024 * 1024), b""):
                digest_state.update(block)
        digest = digest_state.hexdigest()
        if digest != expected:
            return False
    return True


def missing_sdk_packages(sdk: Path) -> list[str]:
    platform = sdk / f"platforms/android-{ANDROID_API}/android.jar"
    ndk_properties = sdk / "ndk" / NDK_VERSION / "source.properties"
    ndk_ok = ndk_properties.is_file() and f"Pkg.Revision = {NDK_VERSION}" in ndk_properties.read_text(
        encoding="utf-8", errors="replace")
    cmake = sdk / "cmake" / CMAKE_VERSION / "bin" / "cmake"
    required = (
        (platform.is_file(), f"platforms;android-{ANDROID_API}"),
        (ndk_ok, f"ndk;{NDK_VERSION}"),
        (cmake.is_file(), f"cmake;{CMAKE_VERSION}"),
    )
    return [package for installed, package in required if not installed]


def check_environment(root: Path, *, require_robolectric: bool = False) -> list[str]:
    errors: list[str] = []
    if sys.version_info[:2] < MIN_PYTHON:
        errors.append(f"Python {MIN_PYTHON[0]}.{MIN_PYTHON[1]} or newer required; found {sys.version.split()[0]}")

    java = shutil.which("java")
    java_major = None
    if java:
        result = command([java, "-version"], root, check=False)
        java_major = major_version(result.stdout, r'version\s+"?(?:1\.)?(\d+)')
    if java_major not in SUPPORTED_JAVA:
        errors.append(f"JDK 17 or 21 required; found {java_major or 'unavailable'}")

    gradle_home = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")).expanduser()
    if gradle_binary(root, gradle_home) is None:
        errors.append(f"Gradle {GRADLE_VERSION} is not cached; run setup mode to populate the pinned wrapper cache")

    try:
        sdk = android_sdk()
    except BootstrapError as exc:
        errors.append(str(exc))
        sdk = None
    if sdk is None:
        errors.append("Android SDK root unavailable; set ANDROID_HOME or ANDROID_SDK_ROOT")
    else:
        if not (sdk / f"platforms/android-{ANDROID_API}/android.jar").is_file():
            errors.append(f"Android platform {ANDROID_API} is not installed")
        source_properties = sdk / "ndk" / NDK_VERSION / "source.properties"
        if not source_properties.is_file() or f"Pkg.Revision = {NDK_VERSION}" not in source_properties.read_text(encoding="utf-8", errors="replace"):
            errors.append(f"Android NDK {NDK_VERSION} is not installed or does not match")
        cmake = cmake_binary(sdk)
        if not cmake:
            errors.append(f"CMake {CMAKE_VERSION} is unavailable")
        else:
            result = command([str(cmake), "--version"], root, check=False)
            if result.returncode or not re.search(rf"cmake version {re.escape(CMAKE_VERSION)}\b", result.stdout, re.IGNORECASE):
                errors.append(f"CMake {CMAKE_VERSION} required; installed version differs")
        if require_robolectric and java_major:
            if not robolectric_cache_valid(root, cache_destination(), java_major):
                errors.append("verified Robolectric framework cache is missing or incomplete")
    return errors


def install_missing_sdk(sdk: Path, root: Path) -> None:
    missing = missing_sdk_packages(sdk)
    if not missing:
        print("PASS Android SDK packages: pinned platform, NDK and CMake already present")
        return
    manager = sdkmanager(sdk)
    if not manager:
        raise BootstrapError("sdkmanager is unavailable; setup cannot install missing pinned SDK packages")
    print("SETUP installing missing Android SDK packages: " + ", ".join(missing))
    command([str(manager), f"--sdk_root={sdk}", "--install", *missing], root)


def ensure_gradle(root: Path) -> None:
    gradle_home = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")).expanduser()
    if gradle_binary(root, gradle_home):
        print(f"PASS Gradle cache: pinned {GRADLE_VERSION} already available")
        return
    wrapper = root / "gradlew"
    if not wrapper.is_file():
        raise BootstrapError("Gradle wrapper is missing; cannot prepare the pinned Gradle distribution")
    print(f"SETUP invoking checksum-pinned Gradle wrapper {GRADLE_VERSION}")
    result = command([str(wrapper), "--version"], root, check=False)
    if result.returncode:
        detail = result.stdout.strip()
        raise BootstrapError("Gradle wrapper setup failed"
                             + (f":\n{detail}" if detail else ""))
    print(result.stdout.strip())
    if gradle_binary(root, gradle_home) is None:
        raise BootstrapError(f"Gradle wrapper completed without a verified {GRADLE_VERSION} installation")


def ensure_robolectric(root: Path, java_major: int) -> None:
    destination = cache_destination()
    helper = root / "tools" / "prepare_robolectric_jars.sh"
    if not helper.is_file():
        raise BootstrapError("existing TIARCA Robolectric preparation helper is missing")

    def prepare() -> None:
        print(f"SETUP preparing only missing or invalid Robolectric cache entries at {destination}")
        command([str(helper), str(destination), str(java_major)], root)

    prepared = ensure_cached(
        lambda: robolectric_cache_valid(root, destination, java_major), prepare,
        "Robolectric helper returned without a complete checksum-verified cache")
    if prepared:
        print(f"PASS Robolectric cache: ready at {destination}")
    else:
        print(f"PASS Robolectric cache: verified cache reused at {destination}")


def ensure_cached(is_valid: Callable[[], bool], prepare: Callable[[], None], error: str) -> bool:
    """Prepare a cache only when verification fails; return whether preparation ran."""
    if is_valid():
        return False
    prepare()
    if not is_valid():
        raise BootstrapError(error)
    return True


def setup(root: Path, *, require_robolectric: bool = False) -> None:
    # JDK and Python are host runtimes; never replace them implicitly.
    java = shutil.which("java")
    java_major = None
    if java:
        result = command([java, "-version"], root, check=False)
        java_major = major_version(result.stdout, r'version\s+"?(?:1\.)?(\d+)')
    if sys.version_info[:2] < MIN_PYTHON or java_major not in SUPPORTED_JAVA:
        raise BootstrapError("setup requires Python 3.9+ and an existing JDK 17 or 21; "
                             "host runtimes are never replaced automatically")

    sdk = android_sdk()
    if sdk is None:
        raise BootstrapError("setup requires ANDROID_HOME or ANDROID_SDK_ROOT; "
                             "no SDK path is guessed or created")
    install_missing_sdk(sdk, root)
    ensure_gradle(root)
    if require_robolectric:
        ensure_robolectric(root, java_major)
    errors = check_environment(root, require_robolectric=require_robolectric)
    if errors:
        raise BootstrapError("setup finished with an invalid environment:\n- " + "\n- ".join(errors))
    print("PASS setup: pinned TIARCA toolchain is ready")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("checkout", "check", "setup"))
    parser.add_argument("--root", type=Path, default=Path.cwd(), help="repository checkout (default: current directory)")
    parser.add_argument("--robolectric", action="store_true", help="also require/prepare TIARCA's verified Robolectric jars")
    args = parser.parse_args(argv)
    try:
        root = repo_root(args.root)
        if args.mode == "checkout":
            ensure_checkout(root)
            return 0
        if args.mode == "setup":
            root = ensure_checkout(root)
            setup(root, require_robolectric=args.robolectric)
            return 0
        errors = check_environment(root, require_robolectric=args.robolectric)
        if errors:
            for error in errors:
                print(f"FAIL preflight: {error}", file=sys.stderr)
            return 1
        print("PASS preflight: pinned TIARCA toolchain is ready")
        return 0
    except BootstrapError as exc:
        print(f"FAIL bootstrap: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
