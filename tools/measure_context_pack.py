#!/usr/bin/env python3
"""Compare curated context packs with broad package reads on this checkout."""
from __future__ import annotations

import json
from pathlib import Path
import subprocess
import time

import context_pack

ROOT = context_pack.ROOT
SCENARIOS = {
    "identity": ["chatlib/src/main/java/io/mrarm/chatlib/irc/", "chatlib/src/test/java/io/mrarm/chatlib/irc/",
                 "app/src/main/java/io/mrarm/irc/identity/", "app/src/main/java/io/mrarm/irc/config/Identity",
                 "app/src/main/java/io/mrarm/irc/config/IdentitySettings.java", "app/src/main/java/io/mrarm/irc/IdentityArchive",
                 "app/src/main/java/io/mrarm/irc/dialog/IdentityArchiveBrowser.java", "app/src/main/java/io/mrarm/irc/PrivateOpenIdentity.java",
                 "app/src/test/java/io/mrarm/irc/identity/", "app/src/test/java/io/mrarm/irc/config/Identity",
                 "app/src/test/java/io/mrarm/irc/IdentityArchive", "app/src/test/java/io/mrarm/irc/PrivateOpenIdentityTest.java"],
    "automod": ["app/src/main/java/io/mrarm/irc/lua/", "app/src/main/cpp/",
                "app/src/main/res/values/lua_scripts.xml", "app/src/test/java/io/mrarm/irc/lua/",
                "tools/lua-native-poc/"],
    "preset": ["app/src/main/java/io/mrarm/irc/util/theme/", "app/src/main/java/io/mrarm/irc/ThemeEditorActivity.java",
               "app/src/main/java/io/mrarm/irc/PresetImportActivity.java", "app/src/test/java/io/mrarm/irc/util/theme/",
               "app/src/main/java/io/mrarm/irc/setting/fragment/theme/", "app/src/test/java/io/mrarm/irc/PresetImportActivityTest.java", "app/src/main/res/xml/",
               "docs/distribution-builds.md"],
}
REQUIRED = {
    "identity": ["IRCConnection.java", "IrcIdentityCache.java", "PassiveIdentityObserver.java", "IdentityRecognition.java",
                 "IdentityCollector.java", "IdentityArchive.java", "IdentityArchiveImport.java",
                 "IdentityArchiveSettings.java", "IdentitySettings.java", "IdentityArchiveTransferActivity.java",
                 "IdentityArchiveBrowser.java", "PrivateOpenIdentity.java", "IRCConnectionLifecycleTest.java",
                 "IrcIdentityCacheTest.java", "PassiveIdentityObserverTest.java", "IdentityRecognitionTest.java",
                 "IdentityArchiveTest.java", "IdentitySettingsTest.java", "IdentityArchiveBrowserStructureTest.java",
                 "IdentityArchiveBrowserTest.java", "PrivateOpenIdentityTest.java"],
    "automod": ["NativeLuaRuntime.java", "LuaAutoModConfig.java", "LuaAutoModSamples.java", "LuaAutoModStorage.java",
                "LuaAutoModReport.java", "CMakeLists.txt", "lua_script_runtime.c", "lua_scripts.xml",
                "HostLuaRuntimeTest.java", "HostAutoModSamples.java", "lua_poc_tests.c", "automod_annunci.lua",
                "automod_antiripetizione.lua", "LuaAutoModStorageTest.java", "LuaAutoModReportTest.java"],
    "preset": ["AppearancePresetManager.java", "AppearancePreset.java", "UserPresetStore.java", "ThemePresetMigrator.java",
               "CommonThemeSettings.java", "ChatThemeSettings.java", "ThemeEditorActivity.java", "PresetImportActivity.java", "strings.xml",
               "backup_rules.xml", "AppearancePresetManagerTest.java", "UserPresetStoreTest.java",
               "ThemeBackupRecoveryTest.java", "ThemePresetMigratorTest.java", "PresetImportActivityTest.java", "app/build.gradle", "distribution-builds.md"],
}


def broad_files(prefixes: list[str]) -> list[str]:
    paths = subprocess.run(["git", "ls-files"], cwd=ROOT, capture_output=True, text=True, check=True).stdout.splitlines()
    return [p for p in paths if any(p == prefix or p.startswith(prefix) for prefix in prefixes)]


def read_all(paths: list[str]) -> tuple[int, float]:
    start = time.perf_counter()
    size = 0
    for path in paths:
        size += len((ROOT / path).read_bytes())
    return size, (time.perf_counter() - start) * 1000


def main() -> int:
    rows = []
    for scenario, prefixes in SCENARIOS.items():
        broad = broad_files(prefixes)
        broad_bytes, broad_ms = read_all(broad)
        pack = context_pack.build_pack(scenario, None, None, 1000)
        pack_paths = [item["path"] for item in pack["references"]]
        # Required critical references were fixed before this comparison.
        missing = sorted(item for item in REQUIRED[scenario] if not any(path.endswith(item) for path in pack_paths))
        rows.append({"scenario": scenario, "broad_files": len(broad), "broad_bytes": broad_bytes,
                     "broad_ms": round(broad_ms, 3), "pack_files": pack["files_consulted"],
                     "pack_bytes": pack["bytes_read"], "pack_ms": pack["elapsed_ms"],
                     "pack_files_in_broad_scope": len(set(pack_paths) & set(broad)),
                     "critical_omissions": missing,
                     "byte_reduction_percent": round((1 - pack["bytes_read"] / broad_bytes) * 100, 2) if broad_bytes else None})
    print(json.dumps(rows, indent=2, sort_keys=True))
    return 0 if all(not item["critical_omissions"] for item in rows) else 1


if __name__ == "__main__":
    raise SystemExit(main())
