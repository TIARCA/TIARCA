#!/usr/bin/env python3
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from ci_lua_stress import fingerprint, relevant


class LuaStressProofTest(unittest.TestCase):
    def test_paths(self):
        for path in ("app/src/main/cpp/lua_script_runtime.c",
                     "docs/lua-examples/automod_v4.lua",
                     "tools/lua-native-poc/HostLuaStressTest.java",
                     "app/src/main/java/io/mrarm/irc/lua/NativeLuaRuntime.java",
                     "third_party/lua-5.5.1/lapi.c",
                     "chatlib/src/main/java/Example.java",
                     ".github/workflows/ci.yml",
                     "tools/ci_lua_stress.py"):
            self.assertTrue(relevant(path), path)
        for path in ("app/src/main/java/io/mrarm/irc/DCCManager.java",
                     "app/src/main/java/io/mrarm/irc/NotificationManager.java",
                     "app/src/main/java/io/mrarm/chatlib/android/storage/SQLiteMessageStorageApi.java",
                     "README.md",
                     "docs/lua/NATIVE_CLEANUP_ROADMAP.md",
                     "docs/lua/it/API_REFERENCE.md"):
            self.assertFalse(relevant(path), path)

    def test_git_tree_and_environment(self):
        original = os.getcwd()
        with tempfile.TemporaryDirectory() as directory:
            os.chdir(directory)
            try:
                def git(*args):
                    subprocess.check_call(["git", *args], stdout=subprocess.DEVNULL)
                def commit():
                    git("add", "-A")
                    git("-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                        "commit", "-qm", "fixture")

                git("init", "-q")
                Path("tools").mkdir()
                source = Path("tools/runtime.lua")
                source.write_text("one")
                Path("Example.java").write_text("one")
                commit()
                baseline = fingerprint(["runner", "compiler"])
                self.assertEqual(64, len(baseline))
                Path("docs/lua").mkdir(parents=True)
                Path("docs/lua/NATIVE_CLEANUP_ROADMAP.md").write_text("audit progress")
                commit()
                self.assertEqual(baseline, fingerprint(["runner", "compiler"]))
                Path("Example.java").write_text("two")
                commit()
                self.assertEqual(baseline, fingerprint(["runner", "compiler"]))
                self.assertNotEqual(baseline, fingerprint(["runner2", "compiler"]))
                with self.assertRaises(ValueError):
                    fingerprint(["", "compiler"])
                source.write_text("two")
                commit()
                modified = fingerprint(["runner", "compiler"])
                self.assertNotEqual(baseline, modified)
                source.rename("tools/renamed.lua")
                commit()
                self.assertNotEqual(modified, fingerprint(["runner", "compiler"]))
                Path("tools/renamed.lua").unlink()
                commit()
                with self.assertRaises(ValueError):
                    fingerprint(["runner", "compiler"])
            finally:
                os.chdir(original)


if __name__ == "__main__":
    unittest.main()
