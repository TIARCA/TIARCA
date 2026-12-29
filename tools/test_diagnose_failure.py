#!/usr/bin/env python3
"""Synthetic regression suite for compact CI diagnostics."""
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import diagnose_failure as diagnosis


class DiagnoseFailureTests(unittest.TestCase):
    def test_categories_cover_ci_build_test_native_lua_audit_benchmark_cloud(self):
        cases = {
            "github-actions": "Error: Process completed with exit code 1",
            "gradle-android": "Execution failed for task ':app:compileStandardDebugJavaWithJavac'.",
            "java-robolectric-junit": "FAIL: testCache (io.example.CacheTest.testCache)\nAssertionError: expected 2 but was 1",
            "c-jni-cmake-ndk": "CMake Error at CMakeLists.txt:12\nfatal error: jni.h: No such file",
            "lua-stress": "HostLuaStressTest: Lua stress assertion failed",
            "repository-audit-reproducibility": "APK checksum mismatch in reproducibility audit",
            "irc-automod-benchmark": "IrcBenchmarkInstrumentedTest failed during emulator boot",
            "bootstrap-cloud": "codex_cloud_bootstrap.py: Robolectric checksum mismatch",
        }
        for expected, log in cases.items():
            with self.subTest(expected=expected):
                result = diagnosis.classify(log, {})
                self.assertEqual(expected, result["category"])

    def test_ambiguity_multiple_errors_cascade_warning_timeout_cancel_and_empty(self):
        ambiguous = diagnosis.classify("Execution failed for task ':app:test'.\n"
            "FAIL: io.example.OneTest.testA\nCMake Error at CMakeLists.txt:9", {})
        self.assertEqual("ambiguous", ambiguous["status"])
        multi = diagnosis.classify("FAIL: io.example.OneTest.testA\nAssertionError: expected true\n"
                                   "WARNING: deprecated API\nDependent task skipped because test failed", {})
        self.assertEqual("java-robolectric-junit", multi["category"])
        self.assertTrue(multi["lines"]["warnings"])
        self.assertTrue(multi["lines"]["cascading"])
        self.assertEqual("timeout", diagnosis.classify("Gradle task timed out after 7 minutes", {})["status"])
        self.assertEqual("external-cancellation", diagnosis.classify("Workflow cancelled by user", {})["status"])
        self.assertEqual("incomplete-log", diagnosis.classify("", {})["status"])
        wrapper = diagnosis.classify("Error: Process completed with exit code 1", {})
        self.assertEqual("incomplete-log", wrapper["status"])
        self.assertEqual("non determinabile", wrapper["cause"]["certainty"])
        self.assertEqual("unknown-format", diagnosis.classify("\x00\x01binary", {})["status"])
        self.assertEqual("no-error-detected", diagnosis.classify("Build completed successfully", {})["status"])

    def test_redaction_determinism_and_fingerprint_stability(self):
        log = "FAIL: io.example.CacheTest.testRead\nAssertionError: token=ghp_abcdefghijklmnopqrstuvwxyzABCDEFGHIJ"
        one = diagnosis.classify(log, {"sha": "abcdef0123456789"})
        two = diagnosis.classify(log, {"sha": "abcdef0123456789"})
        self.assertEqual(one, two)
        self.assertEqual(one["fingerprint"], two["fingerprint"])
        self.assertEqual(one["fingerprint"], diagnosis.classify(log.replace("token=ghp_abcdefghijklmnopqrstuvwxyzABCDEFGHIJ", "token=another-secret-value"), {})["fingerprint"])
        self.assertNotIn("ghp_", json.dumps(one))
        self.assertIn("[REDACTED]", one["cause"]["summary"])
        safe = diagnosis.scrub("Authorization: Bearer abcdef123 Email a.person@example.org phone +1 (212) 555-0182")
        self.assertNotIn("abcdef123", safe)
        self.assertNotIn("a.person@example.org", safe)
        self.assertNotIn("555-0182", safe)

    def test_python_tooling_log_recommends_the_actual_test_command(self):
        log = "Traceback (most recent call last):\nAssertionError: 23 != 24\nRan 11 tests in 0.261s\nFAILED (failures=1)"
        result = diagnosis.classify(log, {"command": "python tools/test_task_lifecycle.py"})
        self.assertEqual("ci-tooling", result["category"])
        self.assertEqual("python tools/test_task_lifecycle.py", result["next_command"])

    def test_sanitized_real_log_excerpt_keeps_original_line_references(self):
        fixture = Path(__file__).with_name("fixtures") / "dev5-ci-lifecycle-failure.log"
        result = diagnosis.classify(fixture.read_text(), {
            "command": "python tools/test_task_lifecycle.py", "line_offset": 308,
            "log_ref": "https://github.com/TIARCA/TIARCA/actions/runs/52538444753/job/162549677908"})
        self.assertEqual("ci-tooling", result["category"])
        self.assertEqual(313, result["lines"]["primary"])
        self.assertEqual("AssertionError: 23 != 24", result["cause"]["summary"])
        self.assertTrue(result["source"].endswith("tools/test_task_lifecycle.py:164"))

    def test_sanitized_real_cancel_excerpt_is_not_a_code_failure(self):
        fixture = Path(__file__).with_name("fixtures") / "dev5-ci-external-cancel.log"
        result = diagnosis.classify(fixture.read_text(), {
            "workflow": "CI", "run": "52522948564", "job": "Native Lua",
            "step": "Stress native Lua at 5, 10, 25 and 50 messages per second",
            "sha": "9047b7e6f6000fae69129003fd50f0d06bd4c55b", "line_offset": 356})
        self.assertEqual("external-cancellation", result["status"])
        self.assertEqual("non determinabile", result["cause"]["certainty"])
        self.assertEqual([357], result["lines"]["cancellations"])
        self.assertIsNone(result["lines"]["primary"])

    def test_cli_json_preserves_metadata_and_missing_artifact(self):
        with tempfile.TemporaryDirectory() as temp:
            log = Path(temp) / "input.log"
            log.write_text("FAIL: io.example.CacheTest.testRead\nAssertionError: mismatch\n")
            result = subprocess.run([sys.executable, str(Path(diagnosis.__file__)), str(log),
                "--workflow", "CI", "--run", "123", "--job", "unit", "--step", "tests",
                "--sha", "0123456789abcdef", "--command", "./gradlew test", "--exit-code", "1",
                "--line-offset", "300",
                "--artifact", "file:" + str(Path(temp) / "missing.zip"), "--format", "json"],
                capture_output=True, text=True, check=True)
            data = json.loads(result.stdout)
            self.assertEqual("CI", data["metadata"]["workflow"])
            self.assertEqual("missing", data["references"]["artifact_status"][0])
            self.assertEqual("./gradlew test", data["metadata"]["command"])
            self.assertEqual(302, data["lines"]["primary"])

    def test_artifact_missing_and_unavailable_are_explicit(self):
        result = diagnosis.classify("AssertionError: mismatch", {
            "artifacts": ["missing:report.xml", "unavailable:GitHub returned 403"]})
        self.assertEqual(["missing", "unavailable"], result["references"]["artifact_status"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
