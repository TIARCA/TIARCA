#!/usr/bin/env python3
"""Build deterministic, bounded TIARCA source context packs.

This is a reference navigator, not an index service: it uses the checked-in
catalog below and Git-tracked paths only. It never follows symlinks or reads
outside the repository. Ambiguous and stale selections are reported explicitly.
"""
from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]

# Small, reviewed anchors keep common TIARCA work navigable without copying a
# second index implementation or scanning application source at runtime.
PACKS: dict[str, dict[str, list[tuple[str, str]]]] = {
    "identity": {"java": [
        ("chatlib/src/main/java/io/mrarm/chatlib/irc/IRCConnection.java", "class IRCConnection"),
        ("chatlib/src/main/java/io/mrarm/chatlib/irc/IrcIdentityCache.java", "class IrcIdentityCache"),
        ("chatlib/src/main/java/io/mrarm/chatlib/irc/PassiveIdentityObserver.java", "class PassiveIdentityObserver"),
        ("app/src/main/java/io/mrarm/irc/identity/IdentityRecognition.java", "class IdentityRecognition"),
        ("app/src/main/java/io/mrarm/irc/identity/IdentityCollector.java", "class IdentityCollector"),
        ("app/src/main/java/io/mrarm/irc/identity/IdentityArchive.java", "class IdentityArchive"),
        ("app/src/main/java/io/mrarm/irc/identity/IdentityArchiveImport.java", "class IdentityArchiveImport"),
        ("app/src/main/java/io/mrarm/irc/identity/IdentityArchiveSettings.java", "class IdentityArchiveSettings"),
        ("app/src/main/java/io/mrarm/irc/config/IdentitySettings.java", "class IdentitySettings"),
        ("app/src/main/java/io/mrarm/irc/IdentityArchiveTransferActivity.java", "class IdentityArchiveTransferActivity"),
        ("app/src/main/java/io/mrarm/irc/dialog/IdentityArchiveBrowser.java", "class IdentityArchiveBrowser"),
        ("app/src/main/java/io/mrarm/irc/PrivateOpenIdentity.java", "class PrivateOpenIdentity"),
    ], "test": [
        ("chatlib/src/test/java/io/mrarm/chatlib/irc/IrcIdentityCacheTest.java", "class IrcIdentityCacheTest"),
        ("chatlib/src/test/java/io/mrarm/chatlib/irc/IRCConnectionLifecycleTest.java", "class IRCConnectionLifecycleTest"),
        ("chatlib/src/test/java/io/mrarm/chatlib/irc/PassiveIdentityObserverTest.java", "class PassiveIdentityObserverTest"),
        ("app/src/test/java/io/mrarm/irc/identity/IdentityRecognitionTest.java", "class IdentityRecognitionTest"),
        ("app/src/test/java/io/mrarm/irc/identity/IdentityArchiveTest.java", "class IdentityArchiveTest"),
        ("app/src/test/java/io/mrarm/irc/config/IdentitySettingsTest.java", "class IdentitySettingsTest"),
        ("app/src/test/java/io/mrarm/irc/IdentityArchiveBrowserStructureTest.java", "class IdentityArchiveBrowserStructureTest"),
        ("app/src/test/java/io/mrarm/irc/identity/IdentityArchiveBrowserTest.java", "class IdentityArchiveBrowserTest"),
        ("app/src/test/java/io/mrarm/irc/PrivateOpenIdentityTest.java", "class PrivateOpenIdentityTest"),
    ], "build": [("chatlib/build.gradle", "plugins"), ("app/build.gradle", "android") ]},
    "automod": {"java": [
        ("app/src/main/java/io/mrarm/irc/lua/NativeLuaRuntime.java", "class NativeLuaRuntime"),
        ("app/src/main/java/io/mrarm/irc/lua/LuaAutoModConfig.java", "class LuaAutoModConfig"),
        ("app/src/main/java/io/mrarm/irc/lua/LuaAutoModSamples.java", "class LuaAutoModSamples"),
        ("app/src/main/java/io/mrarm/irc/lua/LuaAutoModStorage.java", "class LuaAutoModStorage"),
        ("app/src/main/java/io/mrarm/irc/lua/LuaAutoModReport.java", "class LuaAutoModReport"),
    ], "c": [
        ("app/src/main/cpp/CMakeLists.txt", "add_library"),
        ("app/src/main/cpp/lua_script_runtime.c", "JNIEXPORT"),
    ], "lua": [("app/src/main/res/values/lua_scripts.xml", "automod")], "test": [
        ("tools/lua-native-poc/HostLuaRuntimeTest.java", "class HostLuaRuntimeTest"),
        ("tools/lua-native-poc/HostAutoModSamples.java", "class HostAutoModSamples"),
        ("tools/lua-native-poc/lua_poc_tests.c", "int main"),
        ("tools/lua-native-poc/fixtures/automod_annunci.lua", "STORAGE_PREFIX"),
        ("tools/lua-native-poc/fixtures/automod_antiripetizione.lua", "local MAX_UTENTI"),
        ("app/src/test/java/io/mrarm/irc/lua/LuaAutoModStorageTest.java", "class LuaAutoModStorageTest"),
        ("app/src/test/java/io/mrarm/irc/lua/LuaAutoModReportTest.java", "class LuaAutoModReportTest"),
    ], "build": [("app/build.gradle", "externalNativeBuild") ]},
    "preset": {"java": [
        ("app/src/main/java/io/mrarm/irc/util/theme/AppearancePresetManager.java", "class AppearancePresetManager"),
        ("app/src/main/java/io/mrarm/irc/util/theme/AppearancePreset.java", "class AppearancePreset"),
        ("app/src/main/java/io/mrarm/irc/util/theme/UserPresetStore.java", "class UserPresetStore"),
        ("app/src/main/java/io/mrarm/irc/util/theme/ThemePresetMigrator.java", "class ThemePresetMigrator"),
        ("app/src/main/java/io/mrarm/irc/setting/fragment/theme/CommonThemeSettings.java", "class CommonThemeSettings"),
        ("app/src/main/java/io/mrarm/irc/setting/fragment/theme/ChatThemeSettings.java", "class ChatThemeSettings"),
        ("app/src/main/java/io/mrarm/irc/ThemeEditorActivity.java", "class ThemeEditorActivity"),
        ("app/src/main/java/io/mrarm/irc/PresetImportActivity.java", "class PresetImportActivity"),
    ], "xml": [
        ("app/src/main/res/values/strings.xml", "theme"),
        ("app/src/main/res/xml/backup_rules.xml", "include"),
    ], "test": [
        ("app/src/test/java/io/mrarm/irc/util/theme/AppearancePresetManagerTest.java", "class AppearancePresetManagerTest"),
        ("app/src/test/java/io/mrarm/irc/util/theme/UserPresetStoreTest.java", "class UserPresetStoreTest"),
        ("app/src/test/java/io/mrarm/irc/util/theme/ThemeBackupRecoveryTest.java", "class ThemeBackupRecoveryTest"),
        ("app/src/test/java/io/mrarm/irc/util/theme/ThemePresetMigratorTest.java", "class ThemePresetMigratorTest"),
        ("app/src/test/java/io/mrarm/irc/PresetImportActivityTest.java", "class PresetImportActivityTest"),
    ], "build": [("app/build.gradle", "productFlavors"), ("docs/distribution-builds.md", "Standard") ]},
}

AREAS = {"java": {".java"}, "c": {".c", ".h", ".cpp", ".cc", ".cmake"},
         "lua": {".lua"}, "xml": {".xml"}, "gradle": {".gradle", ".kts"},
         "docs": {".md"}, "test": set()}


def tracked_paths() -> set[str]:
    result = subprocess.run(["git", "ls-files"], cwd=ROOT, capture_output=True, text=True, check=True)
    return set(result.stdout.splitlines())


def line_for(path: Path, anchor: str, symbol: str | None) -> tuple[int, str]:
    try:
        lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    except OSError:
        return 0, "missing"
    needle = symbol or anchor
    if not needle:
        return (1, "ok") if lines else (0, "empty file")
    found = [i + 1 for i, line in enumerate(lines) if needle.casefold() in line.casefold()]
    if not found and symbol:
        return 0, "symbol not found in reviewed candidate"
    if not found:
        found = [1] if lines else []
    return (found[0], "multiple matches; first match reported" if len(found) > 1 else "ok") if found else (0, "empty file")


def build_pack(area: str | None, symbol: str | None, path: str | None, limit: int) -> dict:
    started = time.perf_counter()
    tracked = tracked_paths()
    selected: list[tuple[str, str, str]] = []
    if path:
        candidate = Path(path).as_posix()
        while candidate.startswith("./"):
            candidate = candidate[2:]
        if candidate not in tracked:
            return {"status": "fallback", "reason": "path is not Git-tracked", "references": [], "omissions": [candidate]}
        selected.append((candidate, "path", Path(candidate).suffix.lower()))
    elif area in PACKS:
        for kind, entries in PACKS[area].items():
            for candidate, anchor in entries:
                selected.append((candidate, kind, anchor))
    elif area in AREAS:
        selected = [(p, area, "") for p in subprocess.run(["git", "ls-files"], cwd=ROOT,
                    capture_output=True, text=True, check=True).stdout.splitlines()
                    if (Path(p).suffix.lower() in AREAS[area] if area != "test" else
                        "/src/test/" in p or p.startswith("tools/test_"))]
    else:
        return {"status": "fallback", "reason": "provide a supported area, scenario, or tracked path", "references": [], "omissions": []}

    refs, omissions, ambiguities, consulted_bytes = [], [], [], 0
    seen = set()
    for candidate, kind, anchor in selected:
        if candidate in seen:
            continue
        seen.add(candidate)
        if candidate not in tracked:
            omissions.append({"path": candidate, "reason": "catalog reference is stale or untracked"})
            continue
        file = ROOT / candidate
        try:
            file.resolve().relative_to(ROOT.resolve())
        except ValueError:
            omissions.append({"path": candidate, "reason": "path resolves outside repository"})
            continue
        size = file.stat().st_size
        line, note = line_for(file, anchor, symbol)
        consulted_bytes += size
        if line == 0:
            if not symbol:
                omissions.append({"path": candidate, "reason": note})
            continue
        if symbol and note != "ok":
            ambiguities.append({"path": candidate, "reason": note})
        refs.append({"path": candidate, "line": line, "kind": kind, "bytes_read": size, "note": note})
    if symbol and not refs:
        return {"status": "fallback", "reason": "symbol not found in selected context", "references": [],
                "omissions": omissions, "files_consulted": len(seen), "bytes_read": consulted_bytes,
                "elapsed_ms": round((time.perf_counter() - started) * 1000, 3)}
    truncated = len(refs) > limit
    refs = refs[:limit]
    return {"status": "partial" if omissions or ambiguities or truncated else "ok", "area": area, "symbol": symbol,
            "references": refs, "files_consulted": len(seen), "bytes_read": consulted_bytes,
            "omissions": omissions, "ambiguities": ambiguities, "truncated": truncated, "limit": limit,
            "fallback": "Review omissions and broaden to area/path or full CI when impact is shared/unknown.",
            "elapsed_ms": round((time.perf_counter() - started) * 1000, 3)}


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--area", choices=sorted((*AREAS, *PACKS)))
    parser.add_argument("--symbol")
    parser.add_argument("--path")
    parser.add_argument("--limit", type=int, default=40)
    parser.add_argument("--json", action="store_true", help="emit deterministic JSON (timing is observational)")
    args = parser.parse_args(argv)
    if args.limit < 1:
        parser.error("--limit must be positive")
    result = build_pack(args.area, args.symbol, args.path, args.limit)
    if args.json:
        print(json.dumps(result, ensure_ascii=False, sort_keys=True, indent=2))
    else:
        print(f"status={result['status']} files={result.get('files_consulted', len(result['references']))} bytes={result.get('bytes_read', 0)} elapsed_ms={result.get('elapsed_ms', 0)}")
        for ref in result["references"]:
            print(f"{ref['path']}:{ref['line']} [{ref['kind']}] ({ref['bytes_read']} B)")
        for item in result.get("omissions", []):
            print(f"OMISSION {item['path']}: {item['reason']}")
        for item in result.get("ambiguities", []):
            print(f"AMBIGUITY {item['path']}: {item['reason']}")
        if result.get("reason"):
            print("FALLBACK " + result["reason"])
    return 0 if result["status"] == "ok" else 2


if __name__ == "__main__":
    sys.exit(main())
