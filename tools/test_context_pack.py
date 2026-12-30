#!/usr/bin/env python3
"""Synthetic contract tests for the deterministic TIARCA context navigator."""
from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import context_pack


class ContextPackTest(unittest.TestCase):
    def test_scenario_references_are_repeatable_and_tracked(self):
        for area in ("identity", "automod", "preset"):
            first = context_pack.build_pack(area, None, None, 40)
            second = context_pack.build_pack(area, None, None, 40)
            self.assertIn(first["status"], {"ok", "partial"})
            self.assertEqual(first["references"], second["references"])
            self.assertEqual(first["omissions"], second["omissions"])
            self.assertEqual(first["bytes_read"], second["bytes_read"])
            self.assertGreaterEqual(first["files_consulted"], len(first["references"]))
            self.assertTrue(all(item["path"] in context_pack.tracked_paths() for item in first["references"]))
            if first["status"] == "partial":
                self.assertTrue(first["omissions"])

    def test_symbol_refines_candidates_and_unknown_symbol_falls_back(self):
        found = context_pack.build_pack("identity", "IrcIdentityCache", None, 40)
        self.assertIn(found["status"], {"ok", "partial"})
        self.assertTrue(any(ref["path"].endswith("IrcIdentityCache.java") for ref in found["references"]))
        missing = context_pack.build_pack("identity", "SymbolThatDoesNotExist", None, 40)
        self.assertEqual(missing["status"], "fallback")
        self.assertEqual(missing["references"], [])

    def test_untracked_path_and_unknown_area_fail_closed(self):
        self.assertEqual(context_pack.build_pack(None, None, "no/such/file.java", 40)["status"], "fallback")
        self.assertEqual(context_pack.build_pack("unknown", None, None, 40)["status"], "fallback")

    def test_ambiguous_symbol_is_explicitly_partial(self):
        result = context_pack.build_pack("preset", "Theme", None, 40)
        self.assertEqual("partial", result["status"])
        self.assertTrue(result["ambiguities"])

    def test_limit_is_explicit_partial_result(self):
        result = context_pack.build_pack("identity", None, None, 2)
        self.assertEqual(result["status"], "partial")
        self.assertTrue(result["truncated"])
        self.assertEqual(len(result["references"]), 2)

    def test_path_mode_returns_exact_reference(self):
        result = context_pack.build_pack(None, None, "tools/task_lifecycle.py", 40)
        self.assertEqual(result["status"], "ok")
        self.assertEqual([item["path"] for item in result["references"]], ["tools/task_lifecycle.py"])

    def test_generic_test_area_returns_tracked_test_references(self):
        result = context_pack.build_pack("test", None, None, 2)
        self.assertEqual("partial", result["status"])
        self.assertTrue(all("/src/test/" in item["path"] or item["path"].startswith("tools/test_")
                            for item in result["references"]))


if __name__ == "__main__":
    unittest.main(verbosity=2)
