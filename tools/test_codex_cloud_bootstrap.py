#!/usr/bin/env python3
"""Synthetic checks for the Codex Cloud bootstrap's fail-safe behavior."""

from pathlib import Path
import hashlib
import fcntl
import os
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import codex_cloud_bootstrap as bootstrap


class BootstrapTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.sdk = self.root / "sdk"
        self.gradle_home = self.root / "gradle-home"
        (self.sdk / "platforms/android-36").mkdir(parents=True)
        (self.sdk / "platforms/android-36/android.jar").write_bytes(b"fixture")
        ndk = self.sdk / "ndk/28.2.13676358"
        ndk.mkdir(parents=True)
        (ndk / "source.properties").write_text("Pkg.Revision = 28.2.13676358\n", encoding="utf-8")
        (ndk / "ndk-build").touch()
        clang = ndk / "toolchains/llvm/prebuilt/linux-x86_64/bin/clang"
        clang.parent.mkdir(parents=True)
        clang.touch()
        (self.sdk / "cmdline-tools/latest/bin").mkdir(parents=True)
        manager = self.sdk / "cmdline-tools/latest/bin/sdkmanager"
        manager.write_text("#!/bin/sh\necho '22.0'\n", encoding="utf-8")
        manager.chmod(0o755)
        (self.sdk / "cmdline-tools/latest/source.properties").write_text(
            "Pkg.Revision=24.0\n", encoding="utf-8")
        cmake = self.sdk / "cmake/3.22.1/bin/cmake"
        cmake.parent.mkdir(parents=True)
        cmake.write_text("#!/bin/sh\necho 'cmake version 3.22.1'\n", encoding="utf-8")
        cmake.chmod(0o755)
        (self.sdk / "cmake/3.22.1/source.properties").write_text(
            "Pkg.Revision = 3.22.1\n", encoding="utf-8")
        (self.sdk / "platforms/android-36/source.properties").write_text(
            "AndroidVersion.ApiLevel=36\n", encoding="utf-8")
        build_tools = self.sdk / "build-tools/36.0.0"
        build_tools.mkdir(parents=True)
        (build_tools / "source.properties").write_text("Pkg.Revision = 36.0.0\n", encoding="utf-8")
        (build_tools / "aapt").touch()
        (build_tools / "aapt2").touch()
        (self.sdk / "licenses").mkdir()
        (self.sdk / "licenses/android-sdk-license").write_text("accepted\n", encoding="utf-8")
        gradle = (self.gradle_home / "wrapper/dists/gradle-9.9.0-bin/hash/"
                  "gradle-9.9.0/bin/gradle")
        gradle.parent.mkdir(parents=True, exist_ok=True)
        gradle.write_text("#!/bin/sh\necho 'Gradle 9.9.0'\n", encoding="utf-8")
        gradle.chmod(0o755)

    def run_environment_check(self, java_major=21):
        def fake_command(args, cwd, check=True):
            if args[0] == "/usr/bin/java":
                output = f'openjdk version "{java_major}.0.1"\n'
            elif args[0].endswith("/cmake"):
                output = "cmake version 3.22.1\n"
            elif args[0].endswith("/bin/gradle"):
                output = f"Gradle {bootstrap.GRADLE_VERSION}\n"
            else:
                raise AssertionError(f"unexpected command: {args}")
            return subprocess.CompletedProcess(args, 0, output)

        def fake_which(name):
            return "/usr/bin/java" if name == "java" else None

        with patch.dict(os.environ, {
            "ANDROID_HOME": str(self.sdk), "ANDROID_SDK_ROOT": "",
            "TIARCA_GRADLE_USER_HOME": str(self.gradle_home),
        }, clear=True), patch.object(bootstrap.shutil, "which", side_effect=fake_which), \
             patch.object(bootstrap, "command", side_effect=fake_command):
            return bootstrap.check_environment(self.root)

    def test_valid_environment_passes(self):
        self.assertEqual([], self.run_environment_check())

    def test_gradle_distribution_outside_operational_cache_is_not_reused(self):
        gradle = self.root / "separate-gradle/gradle-9.9.0/bin/gradle"
        gradle.parent.mkdir(parents=True, exist_ok=True)
        gradle.write_text("#!/bin/sh\necho 'Gradle 9.9.0'\n", encoding="utf-8")
        gradle.chmod(0o755)
        empty_home = self.root / "empty-gradle-home"
        with patch.dict(os.environ, {"GRADLE_HOME": str(gradle.parent.parent),
                                    "TIARCA_GRADLE_USER_HOME": str(empty_home)},
                        clear=False), patch.object(bootstrap.shutil, "which", return_value=None), \
             patch.object(bootstrap, "command", side_effect=lambda args, cwd, check=True:
                          subprocess.CompletedProcess(args, 0, 'openjdk version "17.0.1"\n'
                                                     if args[0] == "/usr/bin/java" else
                                                     "Gradle 9.9.0\n")):
            with patch.object(bootstrap.shutil, "which", side_effect=lambda name:
                              "/usr/bin/java" if name == "java" else None):
                self.assertIsNone(bootstrap.gradle_binary(self.root, empty_home))

    def test_generic_gradle_user_home_cannot_create_a_second_tiarca_cache(self):
        with patch.dict(os.environ, {"GRADLE_USER_HOME": str(self.root / "other")}, clear=True):
            self.assertEqual(bootstrap.CANONICAL_GRADLE_USER_HOME, bootstrap.gradle_user_home())
        with patch.dict(os.environ, {"TIARCA_GRADLE_USER_HOME": str(self.root / "isolated")}, clear=True):
            self.assertEqual(self.root / "isolated", bootstrap.gradle_user_home())

    def test_space_thresholds_are_tested_without_saturating_disk(self):
        gib = 1024 ** 3
        warnings, blockers = bootstrap.space_decision(int(2.4 * gib), 20000, 100000)
        self.assertTrue(any("free disk" in item for item in warnings))
        self.assertEqual([], blockers)
        warnings, blockers = bootstrap.space_decision(int(1.4 * gib), 20000, 100000)
        self.assertTrue(warnings)
        self.assertTrue(any("free disk" in item for item in blockers))
        warnings, blockers = bootstrap.space_decision(4 * gib, 400, 100000)
        self.assertTrue(any("inodes" in item for item in warnings))
        self.assertTrue(any("inodes" in item for item in blockers))

    def test_cleanup_preview_and_apply_touch_only_allowlisted_generated_outputs(self):
        root = self.root / "checkout"
        (root / "app/build/reports").mkdir(parents=True)
        (root / "app/build/reports/out.txt").write_bytes(b"generated" * 10)
        (root / "chatlib/build/classes").mkdir(parents=True)
        (root / "chatlib/build/classes/out.bin").write_bytes(b"generated" * 5)
        protected = root / "docs/tasks/ie04-benchmark/fixture.db"
        protected.parent.mkdir(parents=True)
        protected.write_bytes(b"fixture")
        with patch.object(bootstrap, "gradle_user_home", return_value=self.root / "gradle-home"), \
             patch.object(bootstrap, "workspace_overlay", return_value=True), \
             patch.object(bootstrap, "active_gradle_clients", return_value=[]):
            logical, measured = bootstrap.clean_build_outputs(root, apply=False)
            self.assertGreater(logical, 0)
            self.assertEqual(0, measured)
            self.assertTrue((root / "app/build/reports/out.txt").exists())
            first = bootstrap.clean_build_outputs(root, apply=True)
            self.assertGreater(first[0], 0)
            self.assertTrue(protected.exists())
            self.assertFalse((root / "app/build").exists())
            self.assertFalse((root / "chatlib/build").exists())
            self.assertEqual((0, 0), bootstrap.clean_build_outputs(root, apply=True))

    def test_cleanup_refuses_while_gradle_client_is_active(self):
        root = self.root / "checkout"
        target = root / "app/build"
        target.mkdir(parents=True)
        (target / "generated.bin").write_bytes(b"generated")
        with patch.object(bootstrap, "gradle_user_home", return_value=self.root / "gradle-home"), \
             patch.object(bootstrap, "active_gradle_clients", return_value=["pid 12: Gradle client active"]):
            with self.assertRaisesRegex(bootstrap.BootstrapError, "Gradle client is active"):
                bootstrap.clean_build_outputs(root, apply=True)
        self.assertTrue(target.exists())

    def test_cleanup_refuses_when_managed_gradle_lock_is_held(self):
        root = self.root / "checkout"
        target = root / "app/build"
        target.mkdir(parents=True)
        (target / "generated.bin").write_bytes(b"generated")
        gradle_home = self.root / "gradle-home"
        lock_path = gradle_home / "tiarca/space-maintenance.lock"
        lock_path.parent.mkdir(parents=True)
        with lock_path.open("a+b") as lock, patch.object(bootstrap, "gradle_user_home",
                                                          return_value=gradle_home):
            fcntl.flock(lock.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
            with self.assertRaisesRegex(bootstrap.BootstrapError, "managed Gradle operation"):
                bootstrap.clean_build_outputs(root, apply=True)
        self.assertTrue(target.exists())

    def test_full_dependency_prefetch_is_explicit_not_part_of_provisioning(self):
        root = Path(__file__).resolve().parents[1]
        resolver = (root / "tools/gradle_dependency_prefetch.init.gradle").read_text(encoding="utf-8")
        runner = (root / "tools/prepare_gradle_dependencies.sh").read_text(encoding="utf-8")
        provisioner = (root / "tools/codex_cloud_provision.sh").read_text(encoding="utf-8")
        gradle_wrapper = (root / "tools/codex_cloud_gradle.sh").read_text(encoding="utf-8")
        self.assertIn("configuration.canBeResolved", resolver)
        self.assertIn("configuration.incoming.artifactView", resolver)
        self.assertIn("ProjectComponentIdentifier", resolver)
        self.assertIn("detachedConfiguration", resolver)
        self.assertIn("com.android.tools.build:aapt2", resolver)
        self.assertIn("CompileClasspath|RuntimeClasspath|AnnotationProcessor|Kapt.*Classpath", resolver)
        self.assertIn("check_all_builds", runner)
        self.assertIn("resolve_build true ''", runner)
        self.assertIn("resolve_build true app/ircSettingsPlugin", runner)
        self.assertIn("resolve_build false ''", runner)
        self.assertIn("resolve_build false app/ircSettingsPlugin", runner)
        self.assertNotIn("prepare_gradle_dependencies.sh", provisioner)
        self.assertIn("SKIP full Gradle dependency prefetch", provisioner)
        self.assertIn("--preload-all", gradle_wrapper)
        self.assertIn("bash tools/prepare_gradle_dependencies.sh", gradle_wrapper)

    def test_activation_and_provisioner_share_wrapper_distribution_home(self):
        root = Path(__file__).resolve().parents[1]
        activation = (root / "tools/codex_cloud_activate.sh").read_text(encoding="utf-8")
        provisioner = (root / "tools/codex_cloud_provision.sh").read_text(encoding="utf-8")
        self.assertIn("/workspace/.gradle", activation)
        self.assertEqual(2, activation.count("_tgradle_home=/workspace/.gradle"))
        self.assertIn("/wrapper/dists/gradle-$_tver-bin/$_tkey/gradle-$_tver", activation)
        self.assertIn("GRADLE_HOME_CACHE", provisioner)
        self.assertIn("GRADLE_HOME_CACHE=/workspace/.gradle", provisioner)
        self.assertIn('wrapper_cache="$GRADLE_HOME_CACHE/wrapper/dists/', provisioner)
        runner = (root / "tools/codex_cloud_gradle.sh").read_text(encoding="utf-8")
        self.assertIn("space-maintenance.lock", runner)
        self.assertIn("space --guard-build", runner)

    def test_build_output_allowlist_does_not_include_protected_caches_or_fixtures(self):
        values = {path.as_posix() for path in bootstrap.BUILD_OUTPUT_RELATIVE_PATHS}
        self.assertEqual({"build", "app/build", "app/ircSettingsPlugin/build", "chatlib/build"}, values)
        self.assertFalse(any(".gradle" in value or "robolectric" in value or "fixture" in value
                             for value in values))

    def test_missing_component_fails_preflight(self):
        (self.sdk / "platforms/android-36/android.jar").unlink()
        errors = self.run_environment_check()
        self.assertTrue(any("Android platform 36" in error for error in errors))

    def test_incompatible_command_line_tools_revision_fails_preflight(self):
        properties = self.sdk / "cmdline-tools/latest/source.properties"
        properties.write_text("Pkg.Revision=11.0\n", encoding="utf-8")
        errors = self.run_environment_check()
        self.assertTrue(any("Command-line Tools revision mismatch: expected 24.0, found 11.0" in error
                            for error in errors))

    def test_command_line_tools_archive_pin_is_exact_and_integrity_checked(self):
        self.assertEqual("17093898", bootstrap.CMDLINE_TOOLS_REVISION)
        self.assertEqual("24.0", bootstrap.CMDLINE_TOOLS_PACKAGE_REVISION)
        self.assertEqual("004febf4fc1c08a429c3a8bb9811ce5b48c69652", bootstrap.CMDLINE_TOOLS_SHA1)
        provisioner = (Path(__file__).with_name("codex_cloud_provision.sh")).read_text(encoding="utf-8")
        self.assertIn("commandlinetools-linux-17093898_latest.zip", provisioner)
        self.assertIn("sha 004febf4fc1c08a429c3a8bb9811ce5b48c69652", provisioner)

    def test_missing_build_tools_are_detected_selectively(self):
        (self.sdk / "build-tools/36.0.0/aapt2").unlink()
        self.assertEqual(["build-tools;36.0.0"], bootstrap.missing_sdk_packages(self.sdk))

    def test_incompatible_java_version_fails_preflight(self):
        errors = self.run_environment_check(java_major=8)
        self.assertTrue(any("JDK 21 required" in error for error in errors))

    def test_java_21_is_supported(self):
        self.assertEqual([], self.run_environment_check(java_major=21))

    def test_java_17_is_rejected_by_cloud_preflight(self):
        errors = self.run_environment_check(java_major=17)
        self.assertTrue(any("JDK 21 required" in error for error in errors))

    def test_checkout_requirements_are_read_dynamically(self):
        original = (bootstrap.ANDROID_API, bootstrap.BUILD_TOOLS_VERSION, bootstrap.NDK_VERSION,
                    bootstrap.CMAKE_VERSION, bootstrap.GRADLE_VERSION)
        self.addCleanup(lambda: (
            setattr(bootstrap, "ANDROID_API", original[0]),
            setattr(bootstrap, "BUILD_TOOLS_VERSION", original[1]),
            setattr(bootstrap, "NDK_VERSION", original[2]),
            setattr(bootstrap, "CMAKE_VERSION", original[3]),
            setattr(bootstrap, "GRADLE_VERSION", original[4])))
        app = self.root / "app"
        wrapper = self.root / "gradle/wrapper"
        app.mkdir()
        wrapper.mkdir(parents=True)
        (app / "build.gradle").write_text(
            "compileSdk 35\nbuildToolsVersion '35.0.1'\nndkVersion '27.0.12077973'\n"
            "cmake { version '3.25.0' }\n", encoding="utf-8")
        (self.root / "build.gradle").write_text(
            "classpath 'com.android.tools.build:gradle:8.12.0'\n", encoding="utf-8")
        (wrapper / "gradle-wrapper.properties").write_text(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n",
            encoding="utf-8")
        bootstrap.load_checkout_requirements(self.root)
        self.assertEqual(("35", "35.0.1", "27.0.12077973", "3.25.0", "8.12"),
                         (bootstrap.ANDROID_API, bootstrap.BUILD_TOOLS_VERSION,
                          bootstrap.NDK_VERSION, bootstrap.CMAKE_VERSION, bootstrap.GRADLE_VERSION))

    def test_valid_cache_is_reused_and_second_setup_does_not_install(self):
        valid = False
        installs = []

        def verify():
            return valid

        def prepare():
            nonlocal valid
            installs.append("install")
            valid = True

        self.assertTrue(bootstrap.ensure_cached(verify, prepare, "cache setup failed"))
        self.assertFalse(bootstrap.ensure_cached(verify, prepare, "cache setup failed"))
        self.assertEqual(["install"], installs)

    def test_robolectric_cache_checksum_detects_valid_and_invalid_entries(self):
        cache = self.root / "robolectric"
        cache.mkdir()
        payload = b"verified fixture jar"
        digest = hashlib.sha256(payload).hexdigest()
        version = "9-robolectric-4913185-2-i7"
        helper_dir = self.root / "tools"
        helper_dir.mkdir()
        (helper_dir / "prepare_robolectric_jars.sh").write_text(
            f"ARTIFACT='{version} {digest}'\n", encoding="utf-8")
        jar = cache / f"android-all-instrumented-{version}.jar"
        jar.write_bytes(payload)
        self.assertTrue(bootstrap.robolectric_cache_valid(self.root, cache, 17))
        jar.write_bytes(b"corrupt")
        self.assertFalse(bootstrap.robolectric_cache_valid(self.root, cache, 17))

    def test_android_sdk_uses_stable_default_when_environment_is_unset(self):
        with patch.dict(os.environ, {"ANDROID_HOME": "", "ANDROID_SDK_ROOT": ""}, clear=False), \
             patch.object(bootstrap.Path, "home", return_value=self.root):
            self.assertEqual(self.root / "Android/Sdk", bootstrap.android_sdk())

    def test_sdk_setup_rejects_success_exit_when_packages_remain_missing(self):
        (self.sdk / "platforms/android-36/android.jar").unlink()
        (self.sdk / "ndk/28.2.13676358/source.properties").unlink()
        (self.sdk / "cmake/3.22.1/bin/cmake").unlink()
        manager = self.root / "sdkmanager"
        manager.write_text("#!/bin/sh\nprintf 'Accept? (y/N): Skipping packages\n'\nexit 0\n", encoding="utf-8")
        manager.chmod(0o755)
        with patch.object(bootstrap, "ensure_command_line_tools", return_value=manager):
            with self.assertRaisesRegex(bootstrap.BootstrapError, "Still missing"):
                bootstrap.install_missing_sdk(self.sdk, self.root)

    def test_sdk_setup_installs_only_the_incompatible_component(self):
        (self.sdk / "build-tools/36.0.0/aapt2").unlink()
        manager = self.sdk / "cmdline-tools/latest/bin/sdkmanager"
        calls = []

        def fake_command(args, cwd, check=True):
            calls.append(args)
            self.assertEqual(["build-tools;36.0.0"], args[3:])
            (self.sdk / "build-tools/36.0.0/aapt2").touch()
            return subprocess.CompletedProcess(args, 0, "installed\n")

        with patch.object(bootstrap, "command", side_effect=fake_command):
            bootstrap.install_missing_sdk(self.sdk, self.root)
        self.assertEqual(1, len(calls))
        self.assertEqual([], bootstrap.missing_sdk_packages(self.sdk))

    def make_checkout(self, base: Path, *, divergent=False) -> Path:
        base.mkdir(parents=True)
        remote = base / "remote.git"
        seed = base / "seed"
        checkout = base / "checkout"
        subprocess.run(["git", "init", "--bare", str(remote)], check=True,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        subprocess.run(["git", "init", "-b", "main", str(seed)], check=True,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        subprocess.run(["git", "-C", str(seed), "config", "user.name", "Bootstrap Test"], check=True)
        subprocess.run(["git", "-C", str(seed), "config", "user.email", "test@example.invalid"], check=True)
        (seed / "base.txt").write_text("base\n", encoding="utf-8")
        subprocess.run(["git", "-C", str(seed), "add", "base.txt"], check=True)
        subprocess.run(["git", "-C", str(seed), "commit", "-m", "base"], check=True,
                       stdout=subprocess.DEVNULL)
        subprocess.run(["git", "-C", str(seed), "branch", "feature/example"], check=True)
        subprocess.run(["git", "-C", str(seed), "switch", "feature/example"], check=True,
                       stdout=subprocess.DEVNULL)
        (seed / "feature.txt").write_text("feature\n", encoding="utf-8")
        subprocess.run(["git", "-C", str(seed), "add", "feature.txt"], check=True)
        subprocess.run(["git", "-C", str(seed), "commit", "-m", "feature"], check=True,
                       stdout=subprocess.DEVNULL)
        subprocess.run(["git", "-C", str(seed), "remote", "add", "origin", str(remote)], check=True)
        subprocess.run(["git", "-C", str(seed), "push", "origin", "main",
                        "feature/example"], check=True, stdout=subprocess.DEVNULL)
        subprocess.run(["git", "clone", "--branch", "main", str(remote), str(checkout)], check=True,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        subprocess.run(["git", "-C", str(checkout), "config", "user.name", "Bootstrap Test"], check=True)
        subprocess.run(["git", "-C", str(checkout), "config", "user.email", "test@example.invalid"], check=True)
        if divergent:
            (checkout / "local.txt").write_text("local\n", encoding="utf-8")
            subprocess.run(["git", "-C", str(checkout), "add", "local.txt"], check=True)
            subprocess.run(["git", "-C", str(checkout), "commit", "-m", "local divergence"], check=True,
                           stdout=subprocess.DEVNULL)
        return checkout

    def test_clean_checkout_moves_to_authorized_branch(self):
        checkout = self.make_checkout(self.root / "checkout-case")
        with patch.object(bootstrap, "remote_matches", return_value=True):
            bootstrap.ensure_checkout("feature/example", checkout)
        branch = subprocess.check_output(["git", "-C", str(checkout), "branch", "--show-current"], text=True).strip()
        self.assertEqual("feature/example", branch)
        self.assertTrue((checkout / "feature.txt").is_file())

    def test_dirty_checkout_is_preserved(self):
        checkout = self.make_checkout(self.root / "dirty-case")
        (checkout / "untracked.txt").write_text("preserve\n", encoding="utf-8")
        with patch.object(bootstrap, "remote_matches", return_value=True):
            with self.assertRaisesRegex(bootstrap.BootstrapError, "worktree is dirty"):
                bootstrap.ensure_checkout("feature/example", checkout)
        self.assertTrue((checkout / "untracked.txt").is_file())
        self.assertEqual("main", subprocess.check_output(
            ["git", "-C", str(checkout), "branch", "--show-current"], text=True).strip())

    def test_diverged_checkout_is_preserved(self):
        checkout = self.make_checkout(self.root / "diverged-case", divergent=True)
        local_sha = subprocess.check_output(["git", "-C", str(checkout), "rev-parse", "HEAD"], text=True).strip()
        with patch.object(bootstrap, "remote_matches", return_value=True):
            with self.assertRaisesRegex(bootstrap.BootstrapError, "not an ancestor"):
                bootstrap.ensure_checkout("feature/example", checkout)
        self.assertEqual(local_sha, subprocess.check_output(
            ["git", "-C", str(checkout), "rev-parse", "HEAD"], text=True).strip())
        self.assertTrue((checkout / "local.txt").is_file())

    def test_requested_branch_is_refreshed_when_already_checked_out(self):
        case = self.root / "already-checked-out"
        checkout = self.make_checkout(case)
        subprocess.run(["git", "-C", str(checkout), "fetch", "origin"], check=True,
                       stdout=subprocess.DEVNULL)
        subprocess.run(["git", "-C", str(checkout), "switch", "--track",
                        "origin/feature/example"], check=True,
                       stdout=subprocess.DEVNULL)
        seed = case / "seed"
        (seed / "new-remote-commit.txt").write_text("remote update\n", encoding="utf-8")
        subprocess.run(["git", "-C", str(seed), "add", "new-remote-commit.txt"], check=True)
        subprocess.run(["git", "-C", str(seed), "commit", "-m", "remote update"], check=True,
                       stdout=subprocess.DEVNULL)
        subprocess.run(["git", "-C", str(seed), "push", "origin",
                        "feature/example"], check=True, stdout=subprocess.DEVNULL)
        with patch.object(bootstrap, "remote_matches", return_value=True):
            bootstrap.ensure_checkout("feature/example", checkout)
        self.assertEqual("remote update", subprocess.check_output(
            ["git", "-C", str(checkout), "show", "-s", "--format=%s", "HEAD"], text=True).strip())

    def test_local_branch_ahead_of_remote_is_preserved(self):
        checkout = self.make_checkout(self.root / "ahead-branch")
        subprocess.run(["git", "-C", str(checkout), "fetch", "origin"], check=True,
                       stdout=subprocess.DEVNULL)
        subprocess.run(["git", "-C", str(checkout), "switch", "--track",
                        "origin/feature/example"], check=True,
                       stdout=subprocess.DEVNULL)
        (checkout / "local-only.txt").write_text("preserve\n", encoding="utf-8")
        subprocess.run(["git", "-C", str(checkout), "add", "local-only.txt"], check=True)
        subprocess.run(["git", "-C", str(checkout), "commit", "-m", "local only"], check=True,
                       stdout=subprocess.DEVNULL)
        local_sha = subprocess.check_output(["git", "-C", str(checkout), "rev-parse", "HEAD"],
                                            text=True).strip()
        with patch.object(bootstrap, "remote_matches", return_value=True):
            with self.assertRaisesRegex(bootstrap.BootstrapError, "ahead of remote"):
                bootstrap.ensure_checkout("feature/example", checkout)
        self.assertEqual(local_sha, subprocess.check_output(
            ["git", "-C", str(checkout), "rev-parse", "HEAD"], text=True).strip())

    def test_branch_checked_out_in_another_worktree_is_rejected(self):
        case = self.root / "worktree-collision"
        checkout = self.make_checkout(case)
        other = case / "other-worktree"
        subprocess.run(["git", "-C", str(checkout), "fetch", "origin"], check=True,
                       stdout=subprocess.DEVNULL)
        subprocess.run(["git", "-C", str(checkout), "worktree", "add", "--track", "-b",
                        "feature/example", str(other),
                        "origin/feature/example"], check=True,
                       stdout=subprocess.DEVNULL)
        with patch.object(bootstrap, "remote_matches", return_value=True):
            with self.assertRaisesRegex(bootstrap.BootstrapError, "another worktree"):
                bootstrap.ensure_checkout("feature/example", checkout)
        self.assertEqual("main", subprocess.check_output(
            ["git", "-C", str(checkout), "branch", "--show-current"], text=True).strip())

    def test_detached_checkout_can_switch_to_selected_remote_branch(self):
        checkout = self.make_checkout(self.root / "detached")
        subprocess.run(["git", "-C", str(checkout), "switch", "--detach"], check=True,
                       stdout=subprocess.DEVNULL)
        with patch.object(bootstrap, "remote_matches", return_value=True):
            bootstrap.ensure_checkout("feature/example", checkout)
        self.assertEqual("feature/example", subprocess.check_output(
            ["git", "-C", str(checkout), "branch", "--show-current"], text=True).strip())

    def test_nonexistent_remote_branch_is_rejected(self):
        checkout = self.make_checkout(self.root / "missing-branch")
        with patch.object(bootstrap, "remote_matches", return_value=True):
            with self.assertRaisesRegex(bootstrap.BootstrapError, "remote branch does not exist"):
                bootstrap.ensure_checkout("missing", checkout)

    def test_missing_branch_lists_active_refs_and_requests_selection(self):
        def fake_command(args, cwd, check=True):
            if args[:4] == ["git", "remote", "get-url", "origin"]:
                return subprocess.CompletedProcess(args, 0, "https://github.com/TIARCA/TIARCA.git\n")
            if args[:3] == ["git", "ls-remote", "--heads"]:
                return subprocess.CompletedProcess(args, 0,
                    "abc refs/heads/main\ndef refs/heads/feature/example\n")
            raise AssertionError(args)
        with patch.object(bootstrap, "repo_root", return_value=self.root), \
             patch.object(bootstrap, "command", side_effect=fake_command), \
             patch.object(bootstrap, "remote_matches", return_value=True):
            self.assertEqual(2, bootstrap.main(["checkout", "--root", str(self.root)]))


if __name__ == "__main__":
    unittest.main()
