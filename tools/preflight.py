#!/usr/bin/env python3
"""Select TIARCA checks from changed paths and exact source evidence."""
from __future__ import annotations

import argparse
import fnmatch
import hashlib
import json
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
INVENTORY = ROOT / "docs/tasks/test_inventory.json"


def git(*args: str, check: bool = True) -> subprocess.CompletedProcess[bytes]:
    result = subprocess.run(["git", *args], cwd=ROOT, stdout=subprocess.PIPE,
                            stderr=subprocess.PIPE, check=False)
    if check and result.returncode:
        raise RuntimeError(result.stderr.decode("utf-8", "replace").strip() or
                           "git " + " ".join(args) + " failed")
    return result


def resolve_sha(revision: str) -> str:
    result = git("rev-parse", "--verify", revision + "^{commit}", check=False)
    if result.returncode:
        return ""
    return result.stdout.decode().strip()


def tracked_paths(base: str, head: str) -> list[str]:
    if not base or not head:
        return []
    result = git("diff", "--name-status", "--diff-filter=ACDMRTUXB", "-z", base, head)
    entries = result.stdout.split(b"\0")
    paths = set()
    index = 0
    while index < len(entries):
        status = entries[index]
        index += 1
        if not status:
            continue
        paths.add(entries[index].decode("utf-8", "surrogateescape"))
        index += 1
        if status[:1] in (b"R", b"C") and index < len(entries):
            paths.add(entries[index].decode("utf-8", "surrogateescape"))
            index += 1
    return sorted(paths)


def working_paths() -> list[str]:
    result = git("status", "--porcelain", "--untracked-files=all", "-z")
    paths = set()
    entries = result.stdout.split(b"\0")
    index = 0
    while index < len(entries):
        entry = entries[index]
        index += 1
        if not entry:
            continue
        path = entry[3:]
        # Rename/copy records contain a second NUL-delimited path; both sides matter.
        if entry[:2] in (b"R ", b" R", b"C ", b" C", b"RC", b"CR"):
            paths.add(entries[index].decode("utf-8", "surrogateescape"))
            index += 1
        paths.add(path.decode("utf-8", "surrogateescape"))
    return sorted(paths)


def source_fingerprint(base_sha: str, head_sha: str, paths: list[str], inventory_bytes: bytes) -> str:
    digest = hashlib.sha256()
    digest.update(b"tiarca-preflight-v1\0")
    digest.update(base_sha.encode() + b"\0" + head_sha.encode() + b"\0")
    digest.update(hashlib.sha256(inventory_bytes).digest())
    for path in paths:
        digest.update(path.encode("utf-8", "surrogateescape") + b"\0")
        file_path = ROOT / path
        try:
            if file_path.is_symlink():
                content = b"symlink\0" + str(file_path.readlink()).encode()
            elif file_path.is_file():
                content = file_path.read_bytes()
            else:
                content = b"<deleted-or-non-file>"
        except OSError:
            content = b"<unreadable>"
        digest.update(hashlib.sha256(content).digest())
    for mode in ("--cached", ""):
        args = ["diff", "--binary", "--no-ext-diff"]
        if mode:
            args.append(mode)
        args.append("HEAD")
        result = git(*args, check=False)
        digest.update(result.stdout)
        digest.update(result.stderr)
    return digest.hexdigest()


def evidence_by_command(path: Path | None) -> dict[str, list[dict]]:
    if path is None:
        return {}
    try:
        state = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise RuntimeError(f"cannot read evidence file: {exc}") from exc
    if (not isinstance(state, dict) or state.get("schema_version") != 1 or
            not isinstance(state.get("entries"), list)):
        raise RuntimeError("invalid evidence file schema")
    evidence: dict[str, list[dict]] = {}
    for entry in state["entries"]:
        if isinstance(entry, dict) and isinstance(entry.get("command_id"), str):
            evidence.setdefault(entry["command_id"], []).append(entry)
    return evidence


def select(base: str, head: str, *, inventory_path: Path = INVENTORY,
           evidence_path: Path | None = None, extra_paths: list[str] | None = None) -> dict:
    inventory_bytes = inventory_path.read_bytes()
    inventory = json.loads(inventory_bytes)
    if not isinstance(inventory, dict) or inventory.get("schema_version") != 1:
        raise RuntimeError("unsupported test inventory schema")
    if (not isinstance(inventory.get("full_gate"), dict) or
            not isinstance(inventory.get("full_gate", {}).get("id"), str) or
            not isinstance(inventory.get("commands"), dict) or
            not isinstance(inventory.get("areas"), list)):
        raise RuntimeError("invalid test inventory structure")
    command_ids = set(inventory["commands"])
    command_ids.add(inventory["full_gate"]["id"])
    for area in inventory["areas"]:
        if (not isinstance(area, dict) or not isinstance(area.get("id"), str) or
                not isinstance(area.get("paths"), list) or
                any(not isinstance(item, str) or not item for item in area["paths"]) or
                not isinstance(area.get("commands"), list) or
                any(command_id not in command_ids for command_id in area["commands"])):
            raise RuntimeError("invalid area in test inventory")

    base_sha, head_sha = resolve_sha(base), resolve_sha(head)
    if base_sha and head_sha:
        paths = tracked_paths(base_sha, head_sha)
    else:
        paths = []
    paths = sorted(set(paths) | set(working_paths()) | set(extra_paths or []))
    selected_areas = []
    area_reviews = {}
    selected_commands: dict[str, set[str]] = {}
    unknown_paths = []
    full_gate = not (base_sha and head_sha)
    for path in paths:
        matched = [area for area in inventory["areas"]
                   if any(fnmatch.fnmatchcase(path, pattern) for pattern in area["paths"])]
        if not matched:
            unknown_paths.append(path)
            full_gate = True
            continue
        for area in matched:
            selected_areas.append(area["id"])
            if area.get("review"):
                area_reviews[area["id"]] = area["review"]
            full_gate = full_gate or bool(area.get("full_gate"))
            for command_id in area["commands"]:
                selected_commands.setdefault(command_id, set()).add(area["id"])

    if full_gate:
        full = inventory["full_gate"]
        # A full CI gate subsumes focused checks; retaining both would repeat
        # work and make the plan ambiguous about what must actually run.
        selected_commands = {full["id"]: {"full_gate"}}
    if not paths:
        selected_commands.setdefault("preflight_tests", set()).add("clean_or_no_diff")

    source_fp = source_fingerprint(base_sha, head_sha, paths, inventory_bytes)
    evidence = evidence_by_command(evidence_path)
    commands = []
    for command_id in sorted(selected_commands):
        spec = inventory["full_gate"] if command_id == inventory["full_gate"]["id"] else inventory["commands"][command_id]
        reusable = [entry for entry in evidence.get(command_id, [])
                    if entry.get("result") == "PASS" and entry.get("head_sha") == head_sha
                    and entry.get("input_fingerprint") == source_fp
                    and isinstance(entry.get("ref"), str) and entry["ref"].strip()]
        commands.append({
            "id": command_id,
            "steps": spec.get("steps", [spec["argv"]] if "argv" in spec else []),
            "additional_steps": spec.get("additional_steps", ""),
            "source": spec.get("source", spec.get("description", "")),
            "selected_by": sorted(selected_commands[command_id]),
            "input_fingerprint": source_fp,
            "reusable_evidence": reusable[-1] if reusable else None,
        })

    return {
        "schema_version": 1,
        "base_sha": base_sha or None,
        "head_sha": head_sha or None,
        "changed_paths": paths,
        "areas": sorted(set(selected_areas)),
        "manual_reviews": [{"area": area, "instruction": area_reviews[area]}
                           for area in sorted(area_reviews)],
        "unknown_paths": unknown_paths,
        "full_gate": full_gate,
        "commands": commands,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", required=True, help="comparison base commit or ref")
    parser.add_argument("--head", default="HEAD", help="comparison head commit or ref (default: HEAD)")
    parser.add_argument("--evidence-file", type=Path, help="optional exact-SHA/fingerprint PASS evidence JSON")
    parser.add_argument("--path", action="append", default=[], help="additional changed path; repeatable")
    parser.add_argument("--json", action="store_true", help="emit machine-readable JSON")
    parser.add_argument("--show-paths", action="store_true", help="print changed paths (first 30 in text mode)")
    args = parser.parse_args(argv)
    try:
        result = select(args.base, args.head, evidence_path=args.evidence_file, extra_paths=args.path)
    except (OSError, RuntimeError, json.JSONDecodeError, KeyError, TypeError, ValueError) as exc:
        print(f"FAIL preflight selection: {exc}", file=sys.stderr)
        return 2
    if args.json:
        print(json.dumps(result, ensure_ascii=False, indent=2))
    else:
        print(f"Preflight: base={result['base_sha'] or 'unknown'} head={result['head_sha'] or 'unknown'}")
        print(f"Changed paths: {len(result['changed_paths'])}")
        if args.show_paths and result["changed_paths"]:
            shown = result["changed_paths"][:30]
            print("  " + ", ".join(shown))
            if len(result["changed_paths"]) > len(shown):
                print(f"  ... {len(result['changed_paths']) - len(shown)} more; use --json for the complete list")
        print("Areas: " + (", ".join(result["areas"]) or "none"))
        for review in result["manual_reviews"]:
            print(f"- review {review['area']}: {review['instruction']}")
        print("Full gate: " + ("required" if result["full_gate"] else "not selected"))
        for command in result["commands"]:
            proof = command["reusable_evidence"]
            print(f"- {command['id']}: {command['source']}; " +
                  (f"reuse exact proof {proof.get('ref', '<no-ref')}" if proof else "run or verify existing CI"))
            print(f"  fingerprint={command['input_fingerprint']}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
