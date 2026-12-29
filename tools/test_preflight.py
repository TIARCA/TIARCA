#!/usr/bin/env python3
"""Representative synthetic tests for TIARCA impact selection and evidence reuse."""
from __future__ import annotations

import json
from pathlib import Path
import subprocess
import tempfile
import unittest

import preflight


class PreflightTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.old_root = preflight.ROOT
        self.temp_root = Path(self.temp.name)
        preflight.ROOT = self.temp_root / "repo"
        self.root = preflight.ROOT
        self.root.mkdir()
        subprocess.run(["git", "init", "-q", "-b", "main"], cwd=self.root, check=True)
        subprocess.run(["git", "config", "user.name", "Preflight Test"], cwd=self.root, check=True)
        subprocess.run(["git", "config", "user.email", "preflight@example.invalid"], cwd=self.root, check=True)
        self.write("app/src/main/java/Example.java", "class Example {}\n")
        subprocess.run(["git", "add", "."], cwd=self.root, check=True)
        subprocess.run(["git", "commit", "-qm", "base"], cwd=self.root, check=True)
        self.base = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=self.root, text=True).strip()
        self.write("app/src/main/java/Example.java", "class Example { int value; }\n")
        self.write("tools/test_preflight.py", "# synthetic changed test file\n")
        subprocess.run(["git", "add", "."], cwd=self.root, check=True)
        subprocess.run(["git", "commit", "-qm", "head"], cwd=self.root, check=True)
        self.head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=self.root, text=True).strip()
        self.inventory_path = self.temp_root / "inventory.json"
        self.inventory = {
            "schema_version": 1,
            "full_gate": {"id": "full", "description": "full"},
            "commands": {
                "unit": {"argv": ["unit"], "source": "CI unit"},
                "mapping": {"argv": ["mapping"], "source": "CI mapping"},
                "tool": {"argv": ["tool"], "source": "CI tool"},
                "preflight_tests": {"argv": ["preflight"], "source": "CI preflight"},
            },
            "areas": [
                {"id": "app", "paths": ["app/src/main/java/**"], "commands": ["unit"], "full_gate": False},
                {"id": "task_lifecycle", "paths": ["docs/tasks/**"], "commands": ["mapping"], "full_gate": False},
                {"id": "method", "paths": ["tools/**"], "commands": ["tool"], "full_gate": False},
            ],
            "unknown_path_policy": "full_gate",
        }
        self.inventory_path.write_text(json.dumps(self.inventory), encoding="utf-8")

    def tearDown(self):
        preflight.ROOT = self.old_root
        self.temp.cleanup()

    def write(self, relative: str, content: str):
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")

    def test_selects_impacted_area_commands_deterministically(self):
        result = preflight.select(self.base, self.head, inventory_path=self.inventory_path)
        self.assertEqual(["app", "method"], result["areas"])
        self.assertEqual(["tool", "unit"], [item["id"] for item in result["commands"]])
        self.assertFalse(result["full_gate"])
        self.assertEqual(sorted(result["changed_paths"]), result["changed_paths"])

    def test_unknown_path_falls_back_to_full_gate(self):
        result = preflight.select(self.base, self.head, inventory_path=self.inventory_path,
                                  extra_paths=["vendor/unmapped/input.bin"])
        self.assertTrue(result["full_gate"])
        self.assertEqual(["vendor/unmapped/input.bin"], result["unknown_paths"])
        self.assertIn("full", [item["id"] for item in result["commands"]])

    def test_registry_only_change_does_not_select_application_suite(self):
        result = preflight.select(self.head, self.head, inventory_path=self.inventory_path,
                                  extra_paths=["docs/tasks/registry.json"])
        self.assertIn("docs/tasks/registry.json", result["changed_paths"])
        self.assertNotIn("unit", [item["id"] for item in result["commands"]])
        self.assertIn("mapping", [item["id"] for item in result["commands"]])

    def test_reuses_only_exact_sha_and_input_fingerprint_pass_evidence(self):
        initial = preflight.select(self.base, self.head, inventory_path=self.inventory_path)
        command = next(item for item in initial["commands"] if item["id"] == "unit")
        evidence_path = self.temp_root / "evidence.json"
        evidence_path.write_text(json.dumps({"schema_version": 1, "entries": [{
            "command_id": "unit", "head_sha": self.head,
            "input_fingerprint": command["input_fingerprint"], "result": "PASS", "ref": "run://exact"
        }]}), encoding="utf-8")
        exact = preflight.select(self.base, self.head, inventory_path=self.inventory_path,
                                 evidence_path=evidence_path)
        unit = next(item for item in exact["commands"] if item["id"] == "unit")
        self.assertEqual("run://exact", unit["reusable_evidence"]["ref"])

        evidence = json.loads(evidence_path.read_text(encoding="utf-8"))
        evidence["entries"][0]["head_sha"] = self.base
        evidence_path.write_text(json.dumps(evidence), encoding="utf-8")
        stale = preflight.select(self.base, self.head, inventory_path=self.inventory_path,
                                 evidence_path=evidence_path)
        unit = next(item for item in stale["commands"] if item["id"] == "unit")
        self.assertIsNone(unit["reusable_evidence"])

        evidence = json.loads(evidence_path.read_text(encoding="utf-8"))
        evidence["entries"][0]["head_sha"] = self.head
        evidence["entries"][0]["input_fingerprint"] = "0" * 64
        evidence_path.write_text(json.dumps(evidence), encoding="utf-8")
        changed_input = preflight.select(self.base, self.head, inventory_path=self.inventory_path,
                                         evidence_path=evidence_path)
        unit = next(item for item in changed_input["commands"] if item["id"] == "unit")
        self.assertIsNone(unit["reusable_evidence"])

    def test_build_configuration_and_unknown_base_require_full_gate(self):
        build = preflight.select(self.head, self.head, inventory_path=self.inventory_path,
                                 extra_paths=["build.gradle"])
        self.assertTrue(build["full_gate"])
        self.assertEqual(["full"], [item["id"] for item in build["commands"]])
        missing_base = preflight.select("missing-base", self.head, inventory_path=self.inventory_path)
        self.assertTrue(missing_base["full_gate"])

    def test_documentation_change_is_reported_for_review_without_android_gate(self):
        self.inventory["areas"].append({
            "id": "docs", "paths": ["docs/**"], "commands": [],
            "review": "Review documented behavior.", "full_gate": False,
        })
        self.inventory_path.write_text(json.dumps(self.inventory), encoding="utf-8")
        result = preflight.select(self.head, self.head, inventory_path=self.inventory_path,
                                  extra_paths=["docs/identity-engine.md"])
        self.assertIn("docs", result["areas"])
        self.assertEqual("Review documented behavior.", result["manual_reviews"][0]["instruction"])
        self.assertFalse(result["full_gate"])
        self.assertEqual([], result["commands"])

    def test_documentation_change_is_reported_for_review_without_android_gate(self):
        self.inventory["areas"].append({
            "id": "docs", "paths": ["docs/**"], "commands": [],
            "review": "Review documented behavior.", "full_gate": False,
        })
        self.inventory_path.write_text(json.dumps(self.inventory), encoding="utf-8")
        result = preflight.select(self.head, self.head, inventory_path=self.inventory_path,
                                  extra_paths=["docs/identity-engine.md"])
        self.assertIn("docs", result["areas"])
        self.assertEqual("Review documented behavior.", result["manual_reviews"][0]["instruction"])
        self.assertFalse(result["full_gate"])
        self.assertEqual([], result["commands"])


if __name__ == "__main__":
    unittest.main()
