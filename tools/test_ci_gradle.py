#!/usr/bin/env python3
import io
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import Mock

from ci_gradle import INIT, REPOSITORIES, command_for, retryable, run_gradle


def failure(endpoint, code=429):
    return ("Could not GET '" + REPOSITORIES[endpoint] + "/g/a/1/a-1.pom'.\n"
            f" > Received status code {code} from server\n")


def result(code, stdout="", stderr=""):
    return subprocess.CompletedProcess([], code, stdout, stderr)


class RetryTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.state = Path(self.temp.name) / "endpoint"
        self.out, self.err = io.StringIO(), io.StringIO()

    def invoke(self, *results):
        runner = Mock(side_effect=results)
        code = run_gradle(["buildEnvironment"], self.state, runner, self.out, self.err)
        return code, [call.args[0] for call in runner.call_args_list]

    def test_primary_success_does_not_add_init_script(self):
        code, calls = self.invoke(result(0, "inventory\n"))
        self.assertEqual(0, code)
        self.assertEqual([command_for("central", ["buildEnvironment"])], calls)
        self.assertEqual("inventory\n", self.out.getvalue())

    def test_both_fallbacks_and_clean_report_stdout(self):
        code, calls = self.invoke(result(1, "FAILED\n", failure("central")),
                                  result(1, "FAILED\n", failure("google-us", 503)),
                                  result(0, "BUILD SUCCESSFUL\n"))
        self.assertEqual(0, code)
        self.assertEqual([command_for(e, ["buildEnvironment"]) for e in REPOSITORIES], calls)
        self.assertEqual("BUILD SUCCESSFUL\n", self.out.getvalue())
        self.assertIn("FAILED", self.err.getvalue())
        self.assertEqual("google-eu", self.state.read_text().strip())
        self.out.seek(0)
        self.out.truncate()
        code, calls = self.invoke(result(0, "another report\n"))
        self.assertEqual(0, code)
        self.assertEqual([command_for("google-eu", ["buildEnvironment"])], calls)

    def test_real_test_or_lint_failure_is_not_retried(self):
        for error in ("Lint found 350 errors", "1 test FAILED", "error: cannot find symbol",
                      "TLS certificate validation failed", "HTTP 429 from OSV"):
            with self.subTest(error=error):
                code, calls = self.invoke(result(1, stderr=error))
                self.assertEqual(1, code)
                self.assertEqual(1, len(calls))

    def test_unrelated_repository_not_retried(self):
        text = failure("central").replace(REPOSITORIES["central"], "https://jitpack.io")
        self.assertFalse(retryable(text, "central"))
        self.assertFalse(retryable(failure("central", 401), "central"))
        self.assertFalse(retryable(failure("central", 404), "central"))
        self.assertTrue(retryable(failure("google-us", 404), "google-us"))
        self.assertTrue(retryable(failure("central").replace("Received status code 429 from server",
                                                            "Read timed out"), "central"))

    def test_missing_module_with_selected_repository_search_list(self):
        def missing(endpoint):
            return ("   > Could not find com.google.guava:guava:33.7.2-jre.\n"
                    "     Searched in the following locations:\n"
                    "       - https://dl.google.com/dl/android/maven2/g/a/1/a-1.pom\n"
                    "       - " + REPOSITORIES[endpoint] + "/g/a/1/a-1.pom\n"
                    "     Required by:\n"
                    "         buildscript of root project 'TIARCA'\n")
        for endpoint in REPOSITORIES:
            self.assertTrue(retryable(missing(endpoint), endpoint))
        self.assertFalse(retryable(missing("google-us"), "central"))
        self.assertFalse(retryable("Could not find g:a:1.\n"
                                   "Required by:\n" + REPOSITORIES["central"], "central"))
        self.assertFalse(retryable("Could not find g:a:1.\n"
                                   "Searched in the following locations:\n"
                                   " - https://jitpack.io/g/a/1/a-1.pom\n"
                                   "Required by:\n"
                                   " - " + REPOSITORIES["central"] + "/unrelated", "central"))
        code, calls = self.invoke(result(1, stderr=missing("central")),
                                  result(1, stderr=missing("google-us")),
                                  result(0, "BUILD SUCCESSFUL\n"))
        self.assertEqual(0, code)
        self.assertEqual(3, len(calls))
        self.assertEqual("google-eu", self.state.read_text().strip())
        self.state.unlink()
        code, calls = self.invoke(*(result(1, stderr=missing(e)) for e in REPOSITORIES))
        self.assertEqual(1, code)
        self.assertEqual(3, len(calls))
        self.assertFalse(self.state.exists())

    def test_exhaustion_fails_closed(self):
        code, calls = self.invoke(*(result(7, stderr=failure(e)) for e in REPOSITORIES))
        self.assertEqual(7, code)
        self.assertEqual(3, len(calls))
        self.assertFalse(self.state.exists())

    def test_non_network_failure_on_mirror_stops(self):
        code, calls = self.invoke(result(1, stderr=failure("central")),
                                  result(1, stderr="Compilation failed"))
        self.assertEqual(1, code)
        self.assertEqual(2, len(calls))

    def test_unknown_state_fails_closed(self):
        self.state.write_text("https://untrusted.invalid")
        with self.assertRaises(ValueError):
            self.invoke()


@unittest.skipUnless(os.environ.get("TIARCA_TEST_GRADLE") == "1", "requires pinned Gradle")
class GradleIntegrationTest(unittest.TestCase):
    def test_repo_redirect_for_project_buildscript_and_included_build(self):
        # Offline fixture: exercise the actual Gradle lifecycle and composite
        # build, not a string match against the init script.
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            included = root / "included"
            included.mkdir()
            (root / "settings.gradle").write_text("rootProject.name = 'fixture'\nincludeBuild 'included'\n")
            (included / "settings.gradle").write_text("rootProject.name = 'included'\n")
            build = """
buildscript { repositories { google(); mavenCentral() } }
repositories { mavenCentral(); google(); maven { url 'https://jitpack.io' } }
def expected = System.getProperty('tiarca.fixture.expected')
assert buildscript.repositories.findByName('MavenRepo').url.toString().replaceAll('/+$', '') == expected
assert repositories.findByName('MavenRepo').url.toString().replaceAll('/+$', '') == expected
assert repositories.findByName('Google').url.toString().contains('dl.google.com')
assert repositories.any { it.url.toString() == 'https://jitpack.io' }
tasks.register('verifyMirror')
"""
            (included / "build.gradle").write_text(build)
            (root / "build.gradle").write_text(build +
                "tasks.named('verifyMirror') { dependsOn gradle.includedBuild('included').task(':verifyMirror') }\n")
            for endpoint in REPOSITORIES:
                with self.subTest(endpoint=endpoint):
                    cmd = command_for(endpoint, ["--offline", "-p", str(root),
                        "-Dtiarca.fixture.expected=" + REPOSITORIES[endpoint], "verifyMirror"])
                    subprocess.run(cmd, check=True)


if __name__ == "__main__":
    unittest.main()
