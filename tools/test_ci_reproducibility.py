#!/usr/bin/env python3
import os
import pathlib
import subprocess
import tempfile
import unittest
from ci_reproducibility import classify, relevant

class ClassificationTest(unittest.TestCase):
    def test_paths(self):
        for path in ("app/src/main/java/io/mrarm/irc/lua/LuaAutoModStorage.java",
                     "chatlib/src/main/java/Example.java", "docs/lua-examples/automod_v4.lua",
                     "app/src/main/res/values/strings.xml", "tools/identity_replay.py",
                     "tools/lua-native-poc/HostLuaStressTest.java"):
            self.assertFalse(relevant(path, "apk"), path)
            self.assertFalse(relevant(path, "catalog"), path)
        for path in ("app/build.gradle", "gradle/wrapper/gradle-wrapper.properties",
                     ".github/workflows/reproducible-builds.yml", "libs/example.jar"):
            self.assertTrue(relevant(path, "apk"), path)
            self.assertTrue(relevant(path, "catalog"), path)
        self.assertTrue(relevant("app/src/main/cpp/lua_script_runtime.c", "apk"))
        self.assertFalse(relevant("app/src/main/cpp/lua_script_runtime.c", "catalog"))
        self.assertTrue(relevant("tools/prepare_robolectric_jars.sh", "catalog"))

    def test_tree_fingerprint(self):
        original = os.getcwd()
        with tempfile.TemporaryDirectory() as directory:
            os.chdir(directory)
            try:
                def git(*args):
                    return subprocess.check_output(["git", *args]).decode().strip()
                def commit():
                    git("add", "-A")
                    git("-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                        "commit", "-m", "fixture")
                    return git("rev-parse", "HEAD")
                git("init", "-q")
                pathlib.Path("build.gradle").write_text("one")
                pathlib.Path("Example.java").write_text("one")
                base = commit()
                self.assertFalse(classify(base)["apk"][0])
                pathlib.Path("build.gradle").write_text("two")
                commit()
                previous = classify(base)
                self.assertTrue(previous["apk"][0])
                self.assertTrue(previous["catalog"][0])
                pathlib.Path("Example.java").write_text("two")
                commit()
                self.assertEqual(previous, classify(base))
                pathlib.Path("build.gradle").unlink()
                commit()
                self.assertTrue(classify(base)["apk"][0])
                self.assertNotEqual(previous["apk"][1], classify(base)["apk"][1])
            finally:
                os.chdir(original)

if __name__ == "__main__":
    unittest.main()
