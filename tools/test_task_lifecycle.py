#!/usr/bin/env python3
"""Focused, isolated tests for the TIARCA task lifecycle."""
import copy
import json
from pathlib import Path
import subprocess
import tempfile
import unittest

import task_lifecycle as life


def task(task_id, status="QUEUED", dependencies=None):
    value = {
        "id": task_id, "title": "Synthetic task", "objective": "Test lifecycle behavior.",
        "context": "Isolated fixture.", "dependencies": dependencies or [],
        "authorized_branch": None, "scope": ["test"], "prohibited": ["touch real registry"],
        "acceptance": [{"id": "result", "description": "result exists"}],
        "verification_required": ["run this test"], "status": status,
        "authorization": {"state": "NOT_AUTHORIZED"}, "checkpoint": None,
        "evidence": [], "impediments": [],
    }
    if status == "DONE":
        value["authorization"] = {"state": "HISTORICAL"}
        value["evidence"] = [{"acceptance_id": "result", "ref": "fixture evidence"}]
    return value


def state(tasks):
    events = []
    current = None
    for item in tasks:
        if item["status"] == "IN_PROGRESS":
            current = item["id"]
        events.append({"seq": len(events)+1, "revision": 1, "task_id": item["id"],
                       "operation": "SEED", "from_status": None, "to_status": item["status"],
                       "actor": "fixture", "at": "2026-01-01T00:00:00Z", "details": {}})
    return {"schema_version": 1, "revision": 1, "event_seq": len(events),
            "current_task_id": current, "tasks": tasks, "events": events}


class LifecycleTests(unittest.TestCase):
    def setUp(self):
        self.real_registry_before = life.DEFAULT_REGISTRY.read_bytes()
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.repo = self.root / "repo"
        self.repo.mkdir()
        subprocess.run(["git", "init", "-q", "-b", "task-fixture"], cwd=self.repo, check=True)
        subprocess.run(["git", "config", "user.name", "Lifecycle Test"], cwd=self.repo, check=True)
        subprocess.run(["git", "config", "user.email", "lifecycle@example.invalid"], cwd=self.repo, check=True)
        (self.repo / "tracked").write_text("fixture\n")
        nested = self.repo / ".github" / "workflows" / "ci.yml"
        nested.parent.mkdir(parents=True)
        nested.write_text("name: fixture\n")
        subprocess.run(["git", "add", "tracked", ".github/workflows/ci.yml"], cwd=self.repo, check=True)
        subprocess.run(["git", "commit", "-qm", "fixture"], cwd=self.repo, check=True)
        self.path = self.root / "registry.json"
        self.write(state([task("DEV-TEST")]))

    def tearDown(self):
        self.temp.cleanup()

    def write(self, data):
        self.path.write_text(json.dumps(data))

    def read(self):
        return json.loads(self.path.read_text())

    def test_contract_rejects_duplicate_ids_and_invalid_status(self):
        s = state([task("DEV-TEST"), task("DEV-TEST")])
        self.assertTrue(any("duplicate task ID" in e for e in life.validate_state(s)))
        s = state([task("DEV-TEST")]); s["tasks"][0]["status"] = "RUNNING"
        self.assertTrue(any("invalid status" in e for e in life.validate_state(s)))

    def test_ready_checks_dependency_and_never_authorizes(self):
        self.write(state([task("DEV-DEP"), task("DEV-TEST", dependencies=["DEV-DEP"])]))
        with self.assertRaisesRegex(life.LifecycleError, "dependencies not DONE"):
            life.mark_ready(self.path, "DEV-TEST", 1, "user")
        done = task("DEV-DEP", "DONE")
        self.write(state([done, task("DEV-TEST", dependencies=["DEV-DEP"])]))
        updated = life.mark_ready(self.path, "DEV-TEST", 1, "user")
        self.assertEqual("READY_FOR_CODEX", life.task_map(updated)["DEV-TEST"]["status"])
        self.assertEqual("NOT_AUTHORIZED", life.task_map(updated)["DEV-TEST"]["authorization"]["state"])

    def test_acquire_requires_explicit_auth_and_authorized_branch(self):
        self.write(state([task("DEV-TEST", "READY_FOR_CODEX")]))
        with self.assertRaisesRegex(life.LifecycleError, "explicit authorization"):
            life.acquire(self.path, self.repo, "DEV-TEST", 1, "", "", None)
        updated = life.acquire(self.path, self.repo, "DEV-TEST", 1, "user", "user request", "task-fixture")
        self.assertEqual("DEV-TEST", updated["current_task_id"])
        self.assertEqual("IN_PROGRESS", life.task_map(updated)["DEV-TEST"]["status"])
        self.assertTrue(life.resume(self.path, self.repo, "DEV-TEST")[0])

    def test_second_active_task_and_illegal_transition_are_rejected(self):
        running = task("DEV-TEST", "IN_PROGRESS")
        running["authorized_branch"] = "task-fixture"
        running["authorization"] = {"state": "GRANTED", "authorized_by": "user", "reference": "test", "at": "now", "branch": "task-fixture"}
        running["checkpoint"] = {"sequence": 1, "created_at": "now", "head": "a"*40, "branch": "task-fixture", "summary": "start", "next_action": "continue", "changed_paths": []}
        self.write(state([running, task("DEV-OTHER", "READY_FOR_CODEX")]))
        with self.assertRaisesRegex(life.LifecycleError, "another task"):
            life.acquire(self.path, self.repo, "DEV-OTHER", 1, "user", "explicit", "task-fixture")
        with self.assertRaisesRegex(life.LifecycleError, "illegal transition"):
            life.transition(self.path, "DEV-OTHER", 1, "user", "DONE", evidence={"result": "x"})

    def test_checkpoint_resume_and_worktree_collision(self):
        item = task("DEV-TEST", "IN_PROGRESS")
        item["authorized_branch"] = "task-fixture"
        item["authorization"] = {"state": "GRANTED", "authorized_by": "user", "reference": "test", "at": "now", "branch": "task-fixture"}
        item["checkpoint"] = {"sequence": 1, "created_at": "now", "head": subprocess.check_output(["git","rev-parse","HEAD"],cwd=self.repo,text=True).strip(), "branch": "task-fixture", "summary": "start", "next_action": "continue", "changed_paths": []}
        self.write(state([item]))
        self.assertTrue(life.resume(self.path, self.repo, "DEV-TEST")[0])
        (self.repo / "new-file").write_text("change")
        self.assertFalse(life.resume(self.path, self.repo, "DEV-TEST")[0])
        updated = life.checkpoint(self.path, self.repo, "DEV-TEST", 1, "user", "record change", "continue")
        self.assertEqual(2, life.task_map(updated)["DEV-TEST"]["checkpoint"]["sequence"])
        self.assertTrue(life.resume(self.path, self.repo, "DEV-TEST")[0])

    def test_done_requires_evidence_and_evidence_closes(self):
        item = task("DEV-TEST", "IN_PROGRESS"); item["authorized_branch"] = "task-fixture"
        item["authorization"] = {"state": "GRANTED", "authorized_by": "user", "reference": "test", "at": "now", "branch": "task-fixture"}
        item["checkpoint"] = {"sequence": 1, "created_at": "now", "head": "a"*40, "branch": "task-fixture", "summary": "start", "next_action": "done", "changed_paths": []}
        self.write(state([item]))
        with self.assertRaisesRegex(life.LifecycleError, "closure evidence missing"):
            life.transition(self.path, "DEV-TEST", 1, "user", "DONE", evidence={})
        updated = life.transition(self.path, "DEV-TEST", 1, "user", "DONE", evidence={"result": "test output"})
        self.assertEqual("DONE", life.task_map(updated)["DEV-TEST"]["status"])
        self.assertEqual(None, updated["current_task_id"])

    def test_revision_collision_fails_closed(self):
        with self.assertRaisesRegex(life.LifecycleError, "revision conflict"):
            life.mark_ready(self.path, "DEV-TEST", 0, "user")

    def test_inactive_impediment_resolution_is_explicit_and_recorded(self):
        suspended = task("DEV-TEST", "SUSPENDED")
        suspended["impediments"] = ["old CI failure"]
        self.write(state([suspended]))
        with self.assertRaisesRegex(life.LifecycleError, "requires a reason"):
            life.resolve_impediments(self.path, "DEV-TEST", 1, "user", "")
        self.assertEqual(["old CI failure"], life.task_map(self.read())["DEV-TEST"]["impediments"])

        updated = life.resolve_impediments(self.path, "DEV-TEST", 1, "user",
                                           "CI #1795 and reproducibility #968 pass")
        resolved = life.task_map(updated)["DEV-TEST"]
        self.assertEqual([], resolved["impediments"])
        self.assertEqual("SUSPENDED", resolved["status"])
        self.assertEqual("RESOLVE_IMPEDIMENTS", updated["events"][-1]["operation"])
        self.assertEqual(["old CI failure"], updated["events"][-1]["details"]["resolved"])

    def test_active_task_cannot_clear_impediments(self):
        active = task("DEV-TEST", "IN_PROGRESS")
        active["authorized_branch"] = "task-fixture"
        active["authorization"] = {"state": "GRANTED", "authorized_by": "user",
                                    "reference": "test", "at": "now", "branch": "task-fixture"}
        active["checkpoint"] = {"sequence": 1, "created_at": "now", "head": "a"*40,
                                 "branch": "task-fixture", "summary": "active",
                                 "next_action": "continue", "changed_paths": []}
        active["impediments"] = ["must not clear during execution"]
        self.write(state([active]))
        with self.assertRaisesRegex(life.LifecycleError, "inactive tasks"):
            life.resolve_impediments(self.path, "DEV-TEST", 1, "user", "not allowed")
        self.assertEqual(["must not clear during execution"],
                         life.task_map(self.read())["DEV-TEST"]["impediments"])

    def test_explicit_criteria_review_is_recorded_and_preserves_ids(self):
        blocked = task("DEV-TEST", "BLOCKED")
        blocked["impediments"] = ["external gate"]
        self.write(state([blocked]))
        revised = [{"id": "result", "description": "document the verified outcome and limits"}]
        updated = life.review_acceptance(self.path, "DEV-TEST", 1, "user", "explicit review", revised)
        self.assertEqual(revised, life.task_map(updated)["DEV-TEST"]["acceptance"])
        self.assertEqual("CRITERIA_REVIEW", updated["events"][-1]["operation"])
        self.assertEqual("BLOCKED", life.task_map(updated)["DEV-TEST"]["status"])
        with self.assertRaisesRegex(life.LifecycleError, "preserve the existing unique criterion IDs"):
            life.review_acceptance(self.path, "DEV-TEST", 2, "user", "bad review",
                                   [{"id": "other", "description": "bad"}])

    def test_verification_review_preserves_done_status_and_evidence(self):
        done = task("DEV-TEST", "DONE")
        original_evidence = copy.deepcopy(done["evidence"])
        self.write(state([done]))
        revised = ["Keep the recorded nonverified outcomes unchanged."]
        updated = life.review_acceptance(self.path, "DEV-TEST", 1, "user",
                                         "Align residual instructions with accepted criteria.",
                                         verification=revised)
        reviewed = life.task_map(updated)["DEV-TEST"]
        self.assertEqual("DONE", reviewed["status"])
        self.assertEqual(original_evidence, reviewed["evidence"])
        self.assertEqual(revised, reviewed["verification_required"])
        self.assertEqual("CONTRACT_REVIEW", updated["events"][-1]["operation"])

    def test_contract_review_can_align_verification_and_prohibitions(self):
        done = task("DEV-TEST", "DONE")
        original_acceptance = copy.deepcopy(done["acceptance"])
        self.write(state([done]))
        verification = ["Keep unknown outcomes explicit."]
        prohibited = ["Do not report unverified checks as PASS."]
        updated = life.review_acceptance(self.path, "DEV-TEST", 1, "user", "align contract",
                                         verification=verification, prohibited=prohibited)
        reviewed = life.task_map(updated)["DEV-TEST"]
        self.assertEqual("DONE", reviewed["status"])
        self.assertEqual(original_acceptance, reviewed["acceptance"])
        self.assertEqual(verification, reviewed["verification_required"])
        self.assertEqual(prohibited, reviewed["prohibited"])
        self.assertEqual("CONTRACT_REVIEW", updated["events"][-1]["operation"])
        with self.assertRaisesRegex(life.LifecycleError, "acceptance criteria can be reviewed only"):
            life.review_acceptance(self.path, "DEV-TEST", 2, "user", "cannot reopen done criteria",
                                   criteria=original_acceptance)

    def test_lock_collision_fails_without_mutation(self):
        before = self.path.read_bytes()
        with life.registry_lock(self.path):
            with self.assertRaisesRegex(life.LifecycleError, "another process"):
                life.mark_ready(self.path, "DEV-TEST", 1, "user")
        self.assertEqual(before, self.path.read_bytes())

    def test_resume_accepts_checkpointed_changes_committed_unchanged(self):
        item = task("DEV-TEST", "IN_PROGRESS")
        item["authorized_branch"] = "task-fixture"
        item["authorization"] = {"state": "GRANTED", "authorized_by": "user", "reference": "test", "at": "now", "branch": "task-fixture"}
        item["checkpoint"] = {"sequence": 1, "created_at": "now", "head": subprocess.check_output(["git","rev-parse","HEAD"],cwd=self.repo,text=True).strip(), "branch": "task-fixture", "summary": "work ready", "next_action": "continue", "changed_paths": []}
        (self.repo / "new-file").write_text("finished change\n")
        item["checkpoint"]["changed_paths"] = life._git_status_paths(self.repo, self.path)
        self.write(state([item]))
        subprocess.run(["git", "add", "new-file"], cwd=self.repo, check=True)
        subprocess.run(["git", "commit", "-qm", "checkpointed change"], cwd=self.repo, check=True)
        self.assertTrue(life.resume(self.path, self.repo, "DEV-TEST")[0])

    def test_checkpoint_preserves_leading_status_space_and_dot_path(self):
        target = self.repo / ".github/workflows/ci.yml"
        target.write_text("name: changed fixture\n")
        changed = life._git_status_paths(self.repo, self.path)
        self.assertEqual(1, len(changed))
        self.assertEqual(".github/workflows/ci.yml", changed[0]["path"])
        self.assertEqual(" M", changed[0]["git_status"])
        self.assertRegex(changed[0]["sha256"], r"^[0-9a-f]{64}$")

    def test_real_registry_is_not_mutated_by_synthetic_fixture(self):
        real = life.load_state(life.DEFAULT_REGISTRY)
        self.assertIn("DEV-3.1", life.task_map(real))
        self.assertEqual("DONE", life.task_map(real)["DEV-2"]["status"])
        self.assertEqual(self.real_registry_before, life.DEFAULT_REGISTRY.read_bytes())


if __name__ == "__main__":
    unittest.main()
