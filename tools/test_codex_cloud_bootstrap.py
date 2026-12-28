#!/usr/bin/env python3
"""Synthetic checks for the Codex Cloud bootstrap's fail-safe behavior."""

from pathlib import Path
import hashlib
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
        cmake = self.sdk / "cmake/3.22.1/bin/cmake"
        cmake.parent.mkdir(parents=True)
        cmake.write_text("#!/bin/sh\necho 'cmake version 3.22.1'\n", encoding="utf-8")
        cmake.chmod(0o755)
        gradle = (self.gradle_home / "wrapper/dists/gradle-9.9.0-bin/hash/"
                  "gradle-9.9.0/bin/gradle")
        gradle.parent.mkdir(parents=True)
        gradle.write_text("#!/bin/sh\necho 'Gradle 9.9.0'\n", encoding="utf-8")
        gradle.chmod(0o755)

    def run_environment_check(self, java_major=17):
        def fake_command(args, cwd, check=True):
            if args[0] == "/usr/bin/java":
                output = f'openjdk version "{java_major}.0.1"\n'
            elif args[0].endswith("/cmake"):
                output = "cmake version 3.22.1\n"
            else:
                raise AssertionError(f"unexpected command: {args}")
            return subprocess.CompletedProcess(args, 0, output)

        def fake_which(name):
            return "/usr/bin/java" if name == "java" else None

        with patch.dict(os.environ, {
            "ANDROID_HOME": str(self.sdk), "ANDROID_SDK_ROOT": "",
            "GRADLE_USER_HOME": str(self.gradle_home),
        }, clear=False), patch.object(bootstrap.shutil, "which", side_effect=fake_which), \
             patch.object(bootstrap, "command", side_effect=fake_command):
            return bootstrap.check_environment(self.root)

    def test_valid_environment_passes(self):
        self.assertEqual([], self.run_environment_check())

    def test_missing_component_fails_preflight(self):
        (self.sdk / "platforms/android-36/android.jar").unlink()
        errors = self.run_environment_check()
        self.assertTrue(any("Android platform 36" in error for error in errors))

    def test_incompatible_java_version_fails_preflight(self):
        errors = self.run_environment_check(java_major=8)
        self.assertTrue(any("JDK 17 or 21 required" in error for error in errors))

    def test_java_21_is_supported(self):
        self.assertEqual([], self.run_environment_check(java_major=21))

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
        subprocess.run(["git", "-C", str(seed), "branch", "feature/identity-engine-complete"], check=True)
        subprocess.run(["git", "-C", str(seed), "switch", "feature/identity-engine-complete"], check=True,
                       stdout=subprocess.DEVNULL)
        (seed / "feature.txt").write_text("feature\n", encoding="utf-8")
        subprocess.run(["git", "-C", str(seed), "add", "feature.txt"], check=True)
        subprocess.run(["git", "-C", str(seed), "commit", "-m", "feature"], check=True,
                       stdout=subprocess.DEVNULL)
        subprocess.run(["git", "-C", str(seed), "remote", "add", "origin", str(remote)], check=True)
        subprocess.run(["git", "-C", str(seed), "push", "origin", "main",
                        "feature/identity-engine-complete"], check=True, stdout=subprocess.DEVNULL)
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
            bootstrap.ensure_checkout(checkout)
        branch = subprocess.check_output(["git", "-C", str(checkout), "branch", "--show-current"], text=True).strip()
        self.assertEqual("feature/identity-engine-complete", branch)
        self.assertTrue((checkout / "feature.txt").is_file())

    def test_dirty_checkout_is_preserved(self):
        checkout = self.make_checkout(self.root / "dirty-case")
        (checkout / "untracked.txt").write_text("preserve\n", encoding="utf-8")
        with patch.object(bootstrap, "remote_matches", return_value=True):
            with self.assertRaisesRegex(bootstrap.BootstrapError, "worktree is dirty"):
                bootstrap.ensure_checkout(checkout)
        self.assertTrue((checkout / "untracked.txt").is_file())
        self.assertEqual("main", subprocess.check_output(
            ["git", "-C", str(checkout), "branch", "--show-current"], text=True).strip())

    def test_diverged_checkout_is_preserved(self):
        checkout = self.make_checkout(self.root / "diverged-case", divergent=True)
        local_sha = subprocess.check_output(["git", "-C", str(checkout), "rev-parse", "HEAD"], text=True).strip()
        with patch.object(bootstrap, "remote_matches", return_value=True):
            with self.assertRaisesRegex(bootstrap.BootstrapError, "not an ancestor"):
                bootstrap.ensure_checkout(checkout)
        self.assertEqual(local_sha, subprocess.check_output(
            ["git", "-C", str(checkout), "rev-parse", "HEAD"], text=True).strip())
        self.assertTrue((checkout / "local.txt").is_file())


if __name__ == "__main__":
    unittest.main()
