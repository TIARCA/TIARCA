#!/usr/bin/env python3
"""Check that generated preferences and static SQLite tables are in the backup catalog."""
from __future__ import annotations

import json
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
CATALOG = ROOT / "docs/backup/backup-persistence.yml"


def camel_key(value: str) -> str:
    return re.sub(r"([A-Z])", lambda m: "_" + m.group(1).lower(), value)


def generated_keys(path: Path) -> set[str]:
    text = path.read_text(encoding="utf-8")
    current_prefix = ""
    keys: set[str] = set()
    lines = text.splitlines()
    i = 0
    while i < len(lines):
        line = lines[i]
        prefix = re.match(r"^\s*pref_prefix:\s*([A-Za-z0-9_-]+)\s*$", line)
        if prefix:
            current_prefix = prefix.group(1)
        spec = re.match(r"^\s*-\s*spec:\s*.*?\b([A-Za-z][A-Za-z0-9_]*)\s*(?:=.*)?$", line)
        if spec:
            key = None
            j = i + 1
            while j < len(lines) and not re.match(r"^\s*-\s*spec:", lines[j]):
                explicit = re.match(r"^\s*pref:\s*([A-Za-z0-9_-]+)\s*$", lines[j])
                if explicit:
                    key = explicit.group(1)
                    break
                if re.match(r"^[A-Za-z][A-Za-z0-9_]*:\s*$", lines[j]):
                    break
                j += 1
            if key is None:
                key = camel_key(spec.group(1))
                if current_prefix:
                    key = current_prefix + "_" + key
            keys.add(key)
        i += 1
    return keys


def check(root: Path = ROOT) -> list[str]:
    catalog_path = root / "docs/backup/backup-persistence.yml"
    try:
        data = json.loads(catalog_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        return ["catalog is not valid JSON-compatible YAML: " + str(error)]
    errors: list[str] = []
    expected_categories = {"interface", "servers", "identity", "pvt", "public", "automation", "general"}
    categories = data.get("categories", {})
    if set(categories) != expected_categories:
        errors.append("catalog must define exactly the seven approved categories")
    expected_deps = {"pvt": {"servers", "identity"}, "public": {"servers"}, "automation": {"servers"}}
    for category in expected_categories & set(categories):
        required = expected_deps.get(category, set())
        if set(categories.get(category, [])) != required:
            errors.append("incorrect category dependencies for " + category)
    items = data.get("items", [])
    ids = [row.get("id") for row in items]
    if len(ids) != len(set(ids)):
        errors.append("duplicate catalog item IDs")
    if len(items) != 208:
        errors.append("expected 208 catalog entries (206 census rows plus two current-checkout findings), found " + str(len(items)))
    for row in items:
        if row.get("restore_policy") not in {"include", "exclude", "split"}:
            errors.append("unclassified item " + str(row.get("id")))
        if not row.get("reason"):
            errors.append("missing classification reason for " + str(row.get("id")))

    generated = generated_keys(root / "app/settings.yml")
    catalog_generated = {row["key"] for row in items if row["type"] == "SharedPreferences generata"}
    for key in sorted(generated - catalog_generated):
        errors.append("settings.yml preference missing from catalog: " + key)
    for key in sorted(catalog_generated - generated):
        errors.append("stale generated preference in catalog: " + key)

    catalog_tables = set()
    for row in items:
        if row["type"] == "SQLite tabella":
            match = re.search(r"::\s*([A-Za-z_][A-Za-z0-9_]*)\s*$", row["key"])
            if match:
                catalog_tables.add(match.group(1).lower())
    catalog_keys = {str(row.get("key", "")) for row in items}
    pref_pattern = re.compile(r"\bPREF_[A-Z0-9_]+\s*=\s*\"([^\"]+)\"")
    pref_source_roots = [root / "app/src/main/java"]
    for base in pref_source_roots:
        for path in base.rglob("*.java"):
            try:
                source = path.read_text(encoding="utf-8")
            except (OSError, UnicodeDecodeError):
                continue
            for key in pref_pattern.findall(source):
                if key not in catalog_keys:
                    errors.append(f"literal PREF_* key missing from catalog: {path.relative_to(root)}:{key}")

    source_roots = [root / "app/src/main/java", root / "app/src/main/cpp"]
    ddl = re.compile(r"CREATE\s+TABLE(?:\s+IF\s+NOT\s+EXISTS)?\s+['\"]?([A-Za-z_][A-Za-z0-9_]*)", re.I)
    for base in source_roots:
        for path in base.rglob("*"):
            if path.suffix not in {".java", ".c", ".cc", ".cpp", ".h"}:
                continue
            try:
                text = path.read_text(encoding="utf-8")
            except (OSError, UnicodeDecodeError):
                continue
            for match in ddl.finditer(text):
                table = match.group(1).lower()
                if table not in catalog_tables and table not in {"sqlite_sequence", "android_metadata", "if"}:
                    errors.append(f"SQLite table missing from catalog: {path.relative_to(root)}:{table}")
    return errors


def main() -> int:
    errors = check()
    if errors:
        for error in errors:
            print("FAIL " + error)
        return 1
    print("BACKUP PERSISTENCE CATALOG PASS: 208 entries; generated settings and static SQLite DDL covered")
    print("LIMIT: runtime-generated preference/Lua keys and Android platform state need explicit catalog families or device verification")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
