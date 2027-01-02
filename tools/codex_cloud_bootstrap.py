#!/usr/bin/env python3
"""Deterministic TIARCA Codex Cloud checkout and Android toolchain preflight.

`checkout` and `check` never install tools. `setup` is the explicit Cloud
environment setup path: it installs only missing pinned Android SDK packages,
lets the checksum-pinned Gradle wrapper populate its distribution cache when
needed, and optionally reuses/fills the verified Robolectric cache.
"""

from __future__ import annotations

import argparse
import fcntl
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.request
import zipfile
from typing import Callable


EXPECTED_REMOTE = "TIARCA/TIARCA"
CMDLINE_TOOLS_REVISION = "17093898"
CMDLINE_TOOLS_SHA1 = "004febf4fc1c08a429c3a8bb9811ce5b48c69652"
CMDLINE_TOOLS_PACKAGE_REVISION = "24.0"
ANDROID_API = "36"
BUILD_TOOLS_VERSION = "36.0.0"
NDK_VERSION = "28.2.13676358"
CMAKE_VERSION = "3.22.1"
GRADLE_VERSION = "9.9.0"
MIN_PYTHON = (3, 9)
REQUIRED_JAVA = 21
SUPPORTED_JAVA = {REQUIRED_JAVA}
CANONICAL_GRADLE_USER_HOME = Path("/workspace/.gradle")
SPACE_WARN_BYTES = int(2.5 * 1024 ** 3)
SPACE_BLOCK_BYTES = int(1.5 * 1024 ** 3)
INODE_WARN_PERCENT = 5
INODE_BLOCK_PERCENT = 1
BUILD_OUTPUT_RELATIVE_PATHS = (
    Path("build"), Path("app/build"), Path("app/ircSettingsPlugin/build"),
    Path("chatlib/build"),
)


def gradle_user_home() -> Path:
    """Return TIARCA's one Cloud cache, with a named override for isolated tests."""
    return Path(os.environ.get("TIARCA_GRADLE_USER_HOME", str(CANONICAL_GRADLE_USER_HOME))).expanduser()


def load_checkout_requirements(root: Path) -> None:
    """Set Android and Gradle requirements from the selected checkout."""
    global ANDROID_API, BUILD_TOOLS_VERSION, NDK_VERSION, CMAKE_VERSION, GRADLE_VERSION
    app = (root / "app" / "build.gradle").read_text(encoding="utf-8")
    build = (root / "build.gradle").read_text(encoding="utf-8")
    wrapper = (root / "gradle" / "wrapper" / "gradle-wrapper.properties").read_text(encoding="utf-8")

    def one(pattern: str, text: str, label: str) -> str:
        matches = re.findall(pattern, text, re.MULTILINE | re.DOTALL)
        if len(matches) != 1 or not matches[0]:
            raise BootstrapError(f"cannot determine exactly one {label} from selected checkout")
        return matches[0]

    ANDROID_API = one(r"^\s*compileSdk\s+(\d+)", app, "compileSdk")
    build_tools = re.findall(r"^\s*buildToolsVersion\s+['\"]([^'\"]+)", app,
                             re.MULTILINE)
    if build_tools:
        if len(build_tools) != 1:
            raise BootstrapError("cannot determine exactly one Build Tools version from selected checkout")
        BUILD_TOOLS_VERSION = build_tools[0]
    else:
        agp = one(r"com\.android\.tools\.build:gradle:([^'\"\s]+)", build, "AGP version")
        # AGP 9.5 currently supplies Build Tools 36.0.0 by default. Fail closed
        # for a future default that has not been reviewed in this helper.
        defaults = {"9.5.0": "36.0.0"}
        if agp not in defaults:
            raise BootstrapError(f"Build Tools default for AGP {agp} is not recorded; set buildToolsVersion explicitly")
        BUILD_TOOLS_VERSION = defaults[agp]
    NDK_VERSION = one(r"^\s*ndkVersion\s+['\"]([^'\"]+)", app, "NDK version")
    CMAKE_VERSION = one(r"cmake\s*\{[^}]*?\bversion\s+['\"]([^'\"]+)", app, "CMake version")
    GRADLE_VERSION = one(r"^distributionUrl=.*?gradle-([0-9.]+)-bin\.zip$", wrapper,
                         "Gradle wrapper version")


class BootstrapError(RuntimeError):
    pass


def command(args: list[str], cwd: Path, *, check: bool = True) -> subprocess.CompletedProcess[str]:
    try:
        result = subprocess.run(args, cwd=cwd, text=True, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, check=False)
    except OSError as exc:
        raise BootstrapError(f"command could not start ({exc}): {' '.join(args)}") from exc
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


def ensure_checkout(branch: str, path: Path = Path.cwd()) -> Path:
    """Checkout an explicitly selected remote branch without discarding local work."""
    if not branch or branch.startswith("-") or ".." in branch or branch.endswith(("/", ".")):
        raise BootstrapError("a valid explicit remote branch name is required")
    root = repo_root(path)
    if command(["git", "check-ref-format", "--branch", branch], root, check=False).returncode:
        raise BootstrapError(f"invalid branch name: {branch}")
    remote_url = command(["git", "remote", "get-url", "origin"], root).stdout.strip()
    if not remote_matches(remote_url):
        raise BootstrapError("origin is not the TIARCA/TIARCA GitHub repository; refusing checkout")
    if not clean_worktree(root):
        raise BootstrapError("worktree is dirty; preserving local changes and refusing checkout")

    remote_ref = f"refs/remotes/origin/{branch}"
    initial_head = command(["git", "rev-parse", "HEAD"], root).stdout.strip()
    result = command(["git", "ls-remote", "--exit-code", "--heads", "origin", f"refs/heads/{branch}"], root,
                     check=False)
    if result.returncode:
        if result.returncode == 2 and not result.stdout.strip():
            raise BootstrapError(f"remote branch does not exist: {branch}")
        raise BootstrapError(f"could not verify remote branch {branch}: {result.stdout.strip()}")
    command(["git", "fetch", "--no-tags", "origin", f"refs/heads/{branch}:{remote_ref}"], root)
    if command(["git", "rev-parse", "HEAD"], root).stdout.strip() != initial_head or not clean_worktree(root):
        raise BootstrapError("checkout changed while remote was fetched; preserving concurrent work")
    target_sha = command(["git", "rev-parse", remote_ref], root).stdout.strip()
    current_remote_sha = command(["git", "ls-remote", "--exit-code", "--heads", "origin",
                                  f"refs/heads/{branch}"], root).stdout.split()[0]
    if current_remote_sha != target_sha:
        raise BootstrapError(f"remote branch {branch} changed during fetch; retry from a clean checkout")
    head_sha = command(["git", "rev-parse", "HEAD"], root).stdout.strip()
    head_is_ancestor = command(["git", "merge-base", "--is-ancestor", head_sha, target_sha], root,
                               check=False).returncode == 0
    has_local_target = command(["git", "show-ref", "--verify", "--quiet", f"refs/heads/{branch}"],
                               root, check=False).returncode == 0
    if has_local_target:
        worktrees = command(["git", "worktree", "list", "--porcelain"], root).stdout
        for block in worktrees.split("\n\n"):
            if f"branch refs/heads/{branch}" in block and f"worktree {root}" not in block:
                raise BootstrapError(f"local branch {branch} is checked out in another worktree; preserving both")
    if has_local_target:
        local_sha = command(["git", "rev-parse", f"refs/heads/{branch}"], root).stdout.strip()
        local_is_ancestor = command(["git", "merge-base", "--is-ancestor", local_sha, target_sha],
                                    root, check=False).returncode == 0
        remote_is_ancestor = command(["git", "merge-base", "--is-ancestor", target_sha, local_sha],
                                     root, check=False).returncode == 0
        if not local_is_ancestor and not remote_is_ancestor:
            raise BootstrapError(f"local and remote {branch} branches diverged; preserving both")
        if remote_is_ancestor and local_sha != target_sha:
            raise BootstrapError(f"local branch {branch} is ahead of remote; refusing to discard commits")
        command(["git", "switch", branch], root)
        if local_sha != target_sha:
            command(["git", "merge", "--ff-only", remote_ref], root)
    else:
        if not head_is_ancestor:
            raise BootstrapError("current HEAD is not an ancestor of selected remote branch; "
                                 "preserving checkout and refusing to switch")
        command(["git", "switch", "--no-track", "-c", branch, remote_ref], root)
    checked_out_sha = command(["git", "rev-parse", "HEAD"], root).stdout.strip()
    if checked_out_sha != target_sha:
        raise BootstrapError(f"checkout HEAD {checked_out_sha} does not match remote {target_sha}")
    if not clean_worktree(root):
        raise BootstrapError("checkout became dirty during switch; preserving concurrent work")
    final_remote_sha = command(["git", "ls-remote", "--exit-code", "--heads", "origin",
                                f"refs/heads/{branch}"], root).stdout.split()[0]
    if final_remote_sha != target_sha:
        raise BootstrapError(f"remote branch {branch} moved during checkout; local work is preserved at {target_sha}")
    print(f"PASS checkout: {branch} aligned with origin at {target_sha[:12]}")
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
    # Accept only the wrapper distribution inside the selected cache. A PATH
    # or GRADLE_HOME install elsewhere can silently revive the duplicate cache
    # that the Cloud helpers are meant to avoid.
    candidate = gradle_distribution(root, gradle_home)
    if candidate is None:
        return None
    result = command([str(candidate), "--version"], root, check=False)
    if result.returncode == 0 and re.search(rf"Gradle {re.escape(GRADLE_VERSION)}\b", result.stdout):
        return candidate
    return None


def android_sdk() -> Path | None:
    values = [os.environ.get(name) for name in ("ANDROID_HOME", "ANDROID_SDK_ROOT")]
    values = [value for value in values if value]
    if not values:
        return (Path.home() / "Android" / "Sdk").resolve()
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


def ensure_command_line_tools(sdk: Path, root: Path) -> Path:
    existing = sdkmanager(sdk)
    if existing:
        if not os.access(existing, os.X_OK):
            existing.chmod(existing.stat().st_mode | 0o111)
        return existing
    archive_name = f"commandlinetools-linux-{CMDLINE_TOOLS_REVISION}_latest.zip"
    url = f"https://dl.google.com/android/repository/{archive_name}"
    sdk.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="tiarca-android-tools-") as temp_name:
        archive = Path(temp_name) / archive_name
        print(f"SETUP downloading official Android Command-line Tools {CMDLINE_TOOLS_REVISION}")
        urllib.request.urlretrieve(url, archive)
        digest_state = hashlib.sha1()
        with archive.open("rb") as source_file:
            for block in iter(lambda: source_file.read(1024 * 1024), b""):
                digest_state.update(block)
        digest = digest_state.hexdigest()
        if digest != CMDLINE_TOOLS_SHA1:
            raise BootstrapError("Android Command-line Tools checksum mismatch; refusing extraction")
        with zipfile.ZipFile(archive) as bundle:
            bundle.extractall(temp_name)
        source = Path(temp_name) / "cmdline-tools"
        for launcher in (source / "bin").iterdir():
            if launcher.is_file():
                launcher.chmod(launcher.stat().st_mode | 0o111)
        destination = sdk / "cmdline-tools" / "latest"
        if destination.exists():
            raise BootstrapError(f"sdkmanager unavailable although {destination} exists; preserving files")
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.move(str(source), destination)
    manager = sdkmanager(sdk)
    if not manager:
        raise BootstrapError("official Command-line Tools archive did not contain sdkmanager")
    return manager


def cmake_binary(sdk: Path) -> Path | None:
    candidate = sdk / "cmake" / CMAKE_VERSION / "bin" / "cmake"
    if candidate.is_file():
        return candidate
    found = shutil.which("cmake")
    return Path(found) if found else None


def cache_destination() -> Path:
    gradle_home = gradle_user_home()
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
        raise BootstrapError(f"Robolectric cache in TIARCA Cloud requires Java {REQUIRED_JAVA}, not Java {java_major}")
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
    def has_property(path: Path, key: str, value: str) -> bool:
        if not path.is_file():
            return False
        content = path.read_text(encoding="utf-8", errors="replace")
        match = re.search(rf"^\s*{re.escape(key)}\s*=\s*(.*?)\s*$", content, re.MULTILINE)
        return bool(match and match.group(1) == value)

    platform_dir = sdk / f"platforms/android-{ANDROID_API}"
    platform = platform_dir / "android.jar"
    build_tools = sdk / "build-tools" / BUILD_TOOLS_VERSION
    build_tools_props = build_tools / "source.properties"
    build_tools_ok = (has_property(build_tools_props, "Pkg.Revision", BUILD_TOOLS_VERSION) and
                      (build_tools / "aapt2").is_file() and (build_tools / "aapt").is_file())
    platform_props = platform_dir / "source.properties"
    platform_ok = platform.is_file() and has_property(platform_props, "AndroidVersion.ApiLevel", ANDROID_API)
    ndk_properties = sdk / "ndk" / NDK_VERSION / "source.properties"
    ndk_dir = sdk / "ndk" / NDK_VERSION
    ndk_ok = (has_property(ndk_properties, "Pkg.Revision", NDK_VERSION) and
        (ndk_dir / "ndk-build").is_file() and
        (ndk_dir / "toolchains/llvm/prebuilt/linux-x86_64/bin/clang").is_file())
    cmake = sdk / "cmake" / CMAKE_VERSION / "bin" / "cmake"
    cmake_properties = sdk / "cmake" / CMAKE_VERSION / "source.properties"
    cmake_ok = cmake.is_file() and has_property(cmake_properties, "Pkg.Revision", CMAKE_VERSION)
    required = (
        (platform_ok, f"platforms;android-{ANDROID_API}"),
        (build_tools_ok, f"build-tools;{BUILD_TOOLS_VERSION}"),
        (ndk_ok, f"ndk;{NDK_VERSION}"),
        (cmake_ok, f"cmake;{CMAKE_VERSION}"),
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
        errors.append(f"JDK {REQUIRED_JAVA} required; found {java_major or 'unavailable'}")

    gradle_home = gradle_user_home()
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
        sdk_missing = set(missing_sdk_packages(sdk))
        manager = sdkmanager(sdk)
        if not manager or not os.access(manager, os.X_OK):
            errors.append("Android SDK Command-line Tools (sdkmanager) are unavailable")
        properties = sdk / "cmdline-tools" / "latest" / "source.properties"
        try:
            property_text = properties.read_text(encoding="utf-8", errors="replace")
        except OSError:
            property_text = ""
        revision_match = re.search(r"^\s*Pkg\.Revision\s*=\s*(.*?)\s*$", property_text, re.MULTILINE)
        installed_revision = revision_match.group(1) if revision_match else "unavailable"
        if installed_revision != CMDLINE_TOOLS_PACKAGE_REVISION:
            errors.append("Android SDK Command-line Tools revision mismatch: "
                          f"expected {CMDLINE_TOOLS_PACKAGE_REVISION}, found {installed_revision}")
        if f"platforms;android-{ANDROID_API}" in sdk_missing:
            errors.append(f"Android platform {ANDROID_API} is not installed")
        if f"build-tools;{BUILD_TOOLS_VERSION}" in sdk_missing:
            errors.append(f"Android Build Tools {BUILD_TOOLS_VERSION} are missing or incomplete")
        if f"ndk;{NDK_VERSION}" in sdk_missing:
            errors.append(f"Android NDK {NDK_VERSION} is not installed or does not match")
        if f"cmake;{CMAKE_VERSION}" in sdk_missing:
            errors.append(f"CMake {CMAKE_VERSION} is missing or incompatible")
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
        if not (sdk / "licenses" / "android-sdk-license").is_file():
            errors.append("Android SDK license acceptance is missing")
    return errors


def install_missing_sdk(sdk: Path, root: Path) -> None:
    manager = ensure_command_line_tools(sdk, root)
    missing = missing_sdk_packages(sdk)
    license_file = sdk / "licenses" / "android-sdk-license"
    if not missing and license_file.is_file():
        print("PASS Android SDK packages: pinned platform, Build Tools, NDK and CMake already present")
        return
    if missing:
        print("SETUP installing missing or invalid Android SDK packages: " + ", ".join(missing))
    if not license_file.is_file():
        print("SETUP accepting official Android SDK licenses")
        try:
            accepted = subprocess.run([str(manager), f"--sdk_root={sdk}", "--licenses"], cwd=root,
                                      input="y\n" * 64, text=True, stdout=subprocess.PIPE,
                                      stderr=subprocess.STDOUT, check=False)
        except OSError as exc:
            raise BootstrapError(f"Android SDK license acceptance could not start: {exc}") from exc
        if accepted.returncode or not license_file.is_file():
            raise BootstrapError("Android SDK license acceptance failed; preserving existing SDK files"
                                 + (f"\n{accepted.stdout.strip()}" if accepted.stdout.strip() else ""))
    if not missing:
        return
    result = command([str(manager), f"--sdk_root={sdk}", "--install", *missing], root, check=False)
    remaining = missing_sdk_packages(sdk)
    if result.returncode or remaining:
        detail = result.stdout.strip()
        detail = "\n".join(detail.splitlines()[-20:])
        still_missing = ", ".join(remaining)
        raise BootstrapError("Android SDK package installation failed. If the output requests licenses, "
                             "run sdkmanager --licenses interactively, then rerun setup."
                             + (f"\nStill missing: {still_missing}" if still_missing else "")
                             + (f"\n{detail}" if detail else ""))
    if result.stdout.strip():
        print(result.stdout.strip())


def ensure_gradle(root: Path) -> None:
    gradle_home = gradle_user_home()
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
        command(["bash", str(helper), str(destination), str(java_major)], root)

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


def directory_size(path: Path) -> int:
    if not path.exists():
        return 0
    return sum(item.stat().st_size for item in path.rglob("*") if item.is_file())


def report_storage(sdk: Path, gradle_home: Path, robolectric: Path) -> None:
    usage = shutil.disk_usage(sdk.parent if sdk.parent.exists() else Path.home())
    paths = {path.resolve() for path in (sdk, gradle_home, robolectric)}
    top_level = [path for path in paths if not any(path != other and path.is_relative_to(other)
                                                   for other in paths)]
    component_bytes = sum(directory_size(path) for path in top_level)
    print(f"INFO toolchain/cache occupied: {component_bytes / (1024 ** 3):.2f} GiB; "
          f"filesystem free: {usage.free / (1024 ** 3):.2f} GiB")


def space_decision(free_bytes: int, available_inodes: int, total_inodes: int) -> tuple[list[str], list[str]]:
    """Return warnings and build blockers; pure so thresholds can be simulated."""
    warnings: list[str] = []
    blockers: list[str] = []
    if free_bytes < SPACE_WARN_BYTES:
        warnings.append(f"free disk is below {SPACE_WARN_BYTES / 1024**3:.1f} GiB")
    if free_bytes < SPACE_BLOCK_BYTES:
        blockers.append(f"free disk is below {SPACE_BLOCK_BYTES / 1024**3:.1f} GiB")
    if total_inodes > 0:
        inode_percent = available_inodes * 100 / total_inodes
        if inode_percent < INODE_WARN_PERCENT:
            warnings.append(f"available inodes are below {INODE_WARN_PERCENT}%")
        if inode_percent < INODE_BLOCK_PERCENT:
            blockers.append(f"available inodes are below {INODE_BLOCK_PERCENT}%")
    return warnings, blockers


def workspace_overlay(root: Path) -> bool:
    """Detect the backing mount without assuming logical du bytes are reclaimable."""
    try:
        entries = Path("/proc/self/mountinfo").read_text(encoding="utf-8").splitlines()
        candidates: list[tuple[int, str]] = []
        resolved = str(root.resolve())
        for line in entries:
            fields = line.split()
            if "-" not in fields or len(fields) < 10:
                continue
            mountpoint = fields[4].replace("\\040", " ")
            if resolved == mountpoint or resolved.startswith(mountpoint.rstrip("/") + "/"):
                fs_type = fields[fields.index("-") + 1]
                candidates.append((len(mountpoint), fs_type))
        return bool(candidates and max(candidates)[1] == "overlay")
    except OSError:
        return False


def output_candidates(root: Path) -> list[tuple[Path, int]]:
    result: list[tuple[Path, int]] = []
    resolved_root = root.resolve()
    for relative in BUILD_OUTPUT_RELATIVE_PATHS:
        path = root / relative
        if not path.exists():
            continue
        if path.is_symlink() or not path.is_dir():
            continue
        resolved = path.resolve()
        if not resolved.is_relative_to(resolved_root):
            continue
        result.append((path, directory_size(path)))
    return result


def active_gradle_clients() -> list[str]:
    """Detect direct Gradle clients; idle Gradle daemons are deliberately ignored."""
    found: list[str] = []
    proc = Path("/proc")
    if not proc.is_dir():
        return found
    for entry in proc.iterdir():
        if not entry.name.isdigit() or int(entry.name) == os.getpid():
            continue
        try:
            args = (entry / "cmdline").read_bytes().replace(b"\0", b" ").decode(errors="replace")
        except OSError:
            continue
        if "org.gradle.wrapper.GradleWrapperMain" in args or "org.gradle.launcher.GradleMain" in args:
            found.append(f"pid {entry.name}: Gradle client active")
    return found


def print_space(root: Path, *, diagnose: bool = False, guard_build: bool = False) -> bool:
    usage = shutil.disk_usage(root)
    stats = os.statvfs(root)
    free_inodes = int(stats.f_favail)
    total_inodes = int(stats.f_files)
    print(f"SPACE filesystem={usage.total}B used={usage.used}B free={usage.free}B "
          f"inodes_free={free_inodes}/{total_inodes}")
    warnings, blockers = space_decision(usage.free, free_inodes, total_inodes)
    for message in warnings:
        print("WARN space: " + message)
    candidates = output_candidates(root)
    candidate_bytes = sum(size for _, size in candidates)
    print(f"INFO generated build outputs (logical size): {candidate_bytes}B")
    overlay = workspace_overlay(root)
    if overlay:
        print("INFO reclaim estimate: unknown on overlay until df is measured after cleanup")
    else:
        print(f"INFO reclaim estimate if allowlisted outputs are removed: at most {candidate_bytes}B")
    if diagnose:
        workspace = root.parent
        result = subprocess.run(["du", "-x", "-B1", "--max-depth=1", str(workspace)],
                                text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                check=False, timeout=60)
        if result.returncode == 0:
            rows = []
            for line in result.stdout.splitlines():
                size, _, path = line.partition("\t")
                if size.isdigit() and path != str(workspace):
                    rows.append((int(size), path))
            for size, path in sorted(rows, reverse=True)[:12]:
                print(f"DIR logical_bytes={size} path={path}")
            if overlay:
                print("INFO directory sizes are logical; overlay lower-layer deletion may reclaim no blocks")
        else:
            print("WARN directory diagnostics unavailable: " + result.stdout.strip().splitlines()[-1])
    for message in blockers:
        print("BLOCK build: " + message)
    if guard_build and blockers:
        return False
    return True


def clean_build_outputs(root: Path, *, apply: bool = False) -> tuple[int, int]:
    """Preview or remove only known generated Gradle output directories."""
    candidates = output_candidates(root)
    logical_bytes = sum(size for _, size in candidates)
    for path, size in candidates:
        print(f"{'REMOVE' if apply else 'PREVIEW'} {path} logical_bytes={size}")
    if not candidates:
        print("INFO no allowlisted build outputs found")
        return 0, 0
    before = shutil.disk_usage(root).free
    if not apply:
        if workspace_overlay(root):
            print("INFO preview only; physical reclaim is unknown until df after an explicit cleanup")
        return logical_bytes, 0

    lock_path = gradle_user_home() / "tiarca" / "space-maintenance.lock"
    lock_path.parent.mkdir(parents=True, exist_ok=True)
    with lock_path.open("a+b") as lock:
        try:
            fcntl.flock(lock.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError as exc:
            raise BootstrapError("cleanup refused: a managed Gradle operation holds the space lock") from exc
        clients = active_gradle_clients()
        if clients:
            raise BootstrapError("cleanup refused while a Gradle client is active: " + "; ".join(clients))
        # Re-enumerate after obtaining the lock; never trust a stale preview.
        for path, _ in output_candidates(root):
            if path.is_symlink() or not path.resolve().is_relative_to(root.resolve()):
                raise BootstrapError(f"cleanup refused unsafe output path: {path}")
            shutil.rmtree(path)
    after = shutil.disk_usage(root).free
    measured = max(0, after - before)
    print(f"CLEANUP logical_bytes={logical_bytes} observed_df_free_delta={measured}B")
    if workspace_overlay(root):
        print("INFO observed df delta is not causally attributed to deletion on overlay; "
              "no logical-size reclaim is claimed")
    return logical_bytes, measured


def setup(root: Path, *, require_robolectric: bool = False) -> None:
    # JDK and Python are host runtimes; never replace them implicitly.
    java = shutil.which("java")
    java_major = None
    if java:
        result = command([java, "-version"], root, check=False)
        java_major = major_version(result.stdout, r'version\s+"?(?:1\.)?(\d+)')
    if sys.version_info[:2] < MIN_PYTHON or java_major not in SUPPORTED_JAVA:
        raise BootstrapError(f"setup requires Python 3.9+ and an existing JDK {REQUIRED_JAVA}; "
                             "host runtimes are never replaced automatically")

    sdk = android_sdk()
    if not os.environ.get("ANDROID_HOME") and not os.environ.get("ANDROID_SDK_ROOT"):
        os.environ["ANDROID_HOME"] = str(sdk)
        os.environ["ANDROID_SDK_ROOT"] = str(sdk)
    elif not os.environ.get("ANDROID_HOME"):
        os.environ["ANDROID_HOME"] = str(sdk)
    elif not os.environ.get("ANDROID_SDK_ROOT"):
        os.environ["ANDROID_SDK_ROOT"] = str(sdk)
    gradle_home = gradle_user_home()
    os.environ["TIARCA_GRADLE_USER_HOME"] = str(gradle_home)
    os.environ["GRADLE_USER_HOME"] = str(gradle_home)
    robolectric = cache_destination()
    report_storage(sdk, gradle_home, robolectric)
    install_missing_sdk(sdk, root)
    ensure_gradle(root)
    if require_robolectric:
        ensure_robolectric(root, java_major)
    errors = check_environment(root, require_robolectric=require_robolectric)
    if errors:
        raise BootstrapError("setup finished with an invalid environment:\n- " + "\n- ".join(errors))
    report_storage(sdk, gradle_home, robolectric)
    print("PASS setup: pinned TIARCA toolchain is ready")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("checkout", "check", "setup", "space", "clean-space"))
    parser.add_argument("--root", type=Path, default=Path.cwd(), help="repository checkout (default: current directory)")
    parser.add_argument("--branch", help="explicit remote branch for checkout mode; never inferred")
    parser.add_argument("--robolectric", action="store_true", help="also require/prepare TIARCA's verified Robolectric jars")
    parser.add_argument("--diagnose", action="store_true", help="include largest logical workspace directories")
    parser.add_argument("--guard-build", action="store_true", help="fail when disk/inode safety thresholds are crossed")
    parser.add_argument("--apply", action="store_true", help="apply allowlisted output cleanup; default is preview")
    args = parser.parse_args(argv)
    try:
        if args.mode == "checkout" and not args.branch:
            root = repo_root(args.root)
            remote_url = command(["git", "remote", "get-url", "origin"], root).stdout.strip()
            if not remote_matches(remote_url):
                raise BootstrapError("origin is not the TIARCA/TIARCA GitHub repository; cannot list branches")
            result = command(["git", "ls-remote", "--heads", "origin"], root, check=False)
            if result.returncode:
                raise BootstrapError("could not list active remote branches: " + result.stdout.strip())
            branches = sorted(line.split("refs/heads/", 1)[1] for line in result.stdout.splitlines()
                              if "refs/heads/" in line)
            print("Active remote branches:")
            for branch in branches:
                print(f"  {branch}")
            print("Select a branch explicitly, then rerun: python tools/codex_cloud_bootstrap.py checkout --branch <name>")
            return 2
        root = repo_root(args.root)
        if args.mode in {"check", "setup"}:
            load_checkout_requirements(root)
        if args.mode == "checkout":
            ensure_checkout(args.branch, root)
            return 0
        if args.mode == "setup":
            setup(root, require_robolectric=args.robolectric)
            return 0
        if args.mode == "space":
            if args.apply:
                raise BootstrapError("--apply is valid only with clean-space")
            passed = print_space(root, diagnose=args.diagnose, guard_build=args.guard_build)
            return 0 if passed else 1
        if args.mode == "clean-space":
            if args.guard_build:
                raise BootstrapError("--guard-build is valid only with space")
            clean_build_outputs(root, apply=args.apply)
            return 0
        errors = check_environment(root, require_robolectric=args.robolectric)
        if errors:
            for error in errors:
                print(f"FAIL preflight: {error}", file=sys.stderr)
            return 1
        print("PASS preflight: pinned TIARCA toolchain is ready")
        print_space(root)
        return 0
    except BootstrapError as exc:
        print(f"FAIL bootstrap: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
