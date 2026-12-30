#!/usr/bin/env python3
"""Validate and operate TIARCA's versioned development-task registry.

Python standard library only. Mutations require an expected registry revision;
the registry is replaced atomically while holding a non-blocking file lock.
The tool never checks out branches, commits, pushes, or promotes work on its own.
"""
from __future__ import annotations

import argparse
from contextlib import contextmanager
import copy
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from datetime import datetime, timezone

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_REGISTRY = ROOT / "docs/tasks/registry.json"
STATES = {"QUEUED", "READY_FOR_CODEX", "IN_PROGRESS", "BLOCKED",
          "DONE", "SUSPENDED", "CANCELLED"}
ID_RE = re.compile(r"^[A-Z][A-Z0-9]*(?:-[A-Z0-9]+)+(?:\.[0-9]+)?$")
SHA_RE = re.compile(r"^[0-9a-f]{40}$")
ALLOWED = {
    "QUEUED": {"READY_FOR_CODEX", "SUSPENDED", "CANCELLED"},
    "READY_FOR_CODEX": {"QUEUED", "IN_PROGRESS", "SUSPENDED", "CANCELLED"},
    "IN_PROGRESS": {"BLOCKED", "DONE", "SUSPENDED"},
    "BLOCKED": {"QUEUED", "READY_FOR_CODEX", "SUSPENDED", "CANCELLED"},
    "SUSPENDED": {"QUEUED", "CANCELLED"},
    "DONE": set(),
    "CANCELLED": set(),
}


class LifecycleError(ValueError):
    """A fail-closed validation, authorization, or concurrency error."""


def now_utc() -> str:
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def git(root: Path, *args: str) -> str:
    result = subprocess.run(["git", *args], cwd=root, text=True,
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=False)
    if result.returncode:
        raise LifecycleError("git " + " ".join(args) + " failed")
    # Keep leading spaces: porcelain status uses them to distinguish unstaged
    # changes, and stripping them corrupts the first path/status in a checkpoint.
    return result.stdout.rstrip("\n")


def task_map(state: dict) -> dict[str, dict]:
    return {task["id"]: task for task in state.get("tasks", []) if isinstance(task, dict)}


def _nonempty(value: object) -> bool:
    return isinstance(value, str) and bool(value.strip())


def _contract_errors(task: dict) -> list[str]:
    errors = []
    required_text = ("id", "title", "objective", "context")
    for field in required_text:
        if not _nonempty(task.get(field)):
            errors.append("missing " + field)
    for field in ("dependencies", "scope", "prohibited", "acceptance", "verification_required",
                  "evidence", "impediments"):
        if not isinstance(task.get(field), list):
            errors.append("invalid " + field)
    if task.get("status") not in STATES:
        errors.append("invalid status")
    if task.get("authorized_branch") is not None and not _nonempty(task.get("authorized_branch")):
        errors.append("invalid authorized_branch")
    auth = task.get("authorization")
    if not isinstance(auth, dict) or auth.get("state") not in {"NOT_AUTHORIZED", "GRANTED", "HISTORICAL"}:
        errors.append("invalid authorization")
    criteria = task.get("acceptance") if isinstance(task.get("acceptance"), list) else []
    criterion_ids = [item.get("id") for item in criteria if isinstance(item, dict)]
    if (len(criterion_ids) != len(criteria) or any(not _nonempty(x) for x in criterion_ids) or
            len(set(criterion_ids)) != len(criterion_ids)):
        errors.append("invalid or duplicate acceptance criterion IDs")
    for field in ("scope", "prohibited", "verification_required"):
        values = task.get(field) if isinstance(task.get(field), list) else []
        if not values or any(not _nonempty(item) for item in values):
            errors.append(field + " must contain nonempty items")
    evidence = task.get("evidence") if isinstance(task.get("evidence"), list) else []
    for item in evidence:
        if (not isinstance(item, dict) or item.get("acceptance_id") not in criterion_ids or
                not _nonempty(item.get("ref"))):
            errors.append("invalid evidence reference")
            break
    if task.get("status") == "DONE" and set(criterion_ids) - {
            item.get("acceptance_id") for item in evidence if isinstance(item, dict)}:
        errors.append("DONE task lacks evidence for acceptance criteria")
    checkpoint = task.get("checkpoint")
    if task.get("status") == "IN_PROGRESS":
        if (not isinstance(checkpoint, dict) or not SHA_RE.fullmatch(str(checkpoint.get("head", ""))) or
                not _nonempty(checkpoint.get("branch")) or not _nonempty(checkpoint.get("summary")) or
                not _nonempty(checkpoint.get("next_action")) or
                not isinstance(checkpoint.get("changed_paths"), list) or
                not _nonempty(checkpoint.get("created_at"))):
            errors.append("IN_PROGRESS task has an incoherent checkpoint")
        if auth and auth.get("state") != "GRANTED":
            errors.append("IN_PROGRESS task lacks explicit authorization")
        if not _nonempty(task.get("authorized_branch")):
            errors.append("IN_PROGRESS task lacks an authorized branch")
    elif task.get("status") in {"QUEUED", "READY_FOR_CODEX", "BLOCKED", "SUSPENDED", "CANCELLED"}:
        if auth and auth.get("state") == "GRANTED":
            errors.append("inactive task retains execution authorization")
    return errors


def validate_state(state: dict) -> list[str]:
    errors = []
    if not isinstance(state, dict) or state.get("schema_version") != 1:
        return ["unsupported registry schema"]
    if not isinstance(state.get("revision"), int) or state["revision"] < 1:
        errors.append("invalid registry revision")
    if not isinstance(state.get("tasks"), list):
        return errors + ["tasks must be an array"]
    ids = [task.get("id") for task in state["tasks"] if isinstance(task, dict)]
    if len(ids) != len(state["tasks"]):
        errors.append("task entries must be objects")
    if len(set(ids)) != len(ids):
        errors.append("duplicate task ID")
    for task in state["tasks"]:
        if not isinstance(task, dict):
            continue
        task_id = str(task.get("id", "?"))
        if not ID_RE.fullmatch(task_id):
            errors.append(task_id + ": invalid task ID")
        errors.extend(task_id + ": " + error for error in _contract_errors(task))
        dependencies = task.get("dependencies", [])
        if (not isinstance(dependencies, list) or len(dependencies) != len(set(dependencies)) or
                task_id in dependencies):
            errors.append(task_id + ": invalid dependencies")
    by_id = task_map(state)
    for task in state["tasks"]:
        if not isinstance(task, dict):
            continue
        for dependency in task.get("dependencies", []):
            if dependency not in by_id:
                errors.append(task["id"] + ": missing dependency " + str(dependency))
        if task.get("status") in {"READY_FOR_CODEX", "IN_PROGRESS", "DONE"}:
            unfinished = [dep for dep in task.get("dependencies", [])
                          if dep in by_id and by_id[dep].get("status") != "DONE"]
            if unfinished:
                errors.append(task["id"] + ": unsatisfied dependencies " + ", ".join(unfinished))
    visiting: set[str] = set()
    visited: set[str] = set()

    def visit(task_id: str) -> None:
        if task_id in visiting:
            errors.append("dependency cycle at " + task_id)
            return
        if task_id in visited or task_id not in by_id:
            return
        visiting.add(task_id)
        for dependency in by_id[task_id].get("dependencies", []):
            visit(dependency)
        visiting.remove(task_id)
        visited.add(task_id)

    for task_id in by_id:
        visit(task_id)
    active = [task["id"] for task in state["tasks"]
              if isinstance(task, dict) and task.get("status") == "IN_PROGRESS"]
    current = state.get("current_task_id")
    if len(active) > 1:
        errors.append("multiple IN_PROGRESS tasks")
    if (active[0] if active else None) != current:
        errors.append("current_task_id disagrees with IN_PROGRESS task")
    events = state.get("events")
    if not isinstance(events, list) or not isinstance(state.get("event_seq"), int):
        return errors + ["invalid event log"]
    seqs = [event.get("seq") for event in events if isinstance(event, dict)]
    if (len(seqs) != len(events) or len(set(seqs)) != len(seqs) or
            sorted(seqs) != list(range(1, state["event_seq"] + 1))):
        errors.append("event sequence has a gap or duplicate")
    last_status = {}
    for event in sorted((item for item in events if isinstance(item, dict)),
                        key=lambda item: item.get("seq", 0)):
        task_id = event.get("task_id")
        destination = event.get("to_status")
        source = event.get("from_status")
        if task_id not in by_id or destination not in STATES:
            errors.append("event refers to missing task or invalid status")
            continue
        if source is not None and destination not in ALLOWED.get(source, set()) and not (
                event.get("operation") in {"CHECKPOINT", "CRITERIA_REVIEW", "CONTRACT_REVIEW",
                                            "RESOLVE_IMPEDIMENTS"} and source == destination):
            errors.append("illegal transition in event log for " + task_id)
        if source is not None and last_status.get(task_id) != source:
            errors.append("event history is discontinuous for " + task_id)
        last_status[task_id] = destination
    for task_id, task in by_id.items():
        if last_status.get(task_id) != task.get("status"):
            errors.append(task_id + ": status disagrees with event history")
    return errors


def load_state(path: Path) -> dict:
    try:
        state = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        raise LifecycleError("cannot read registry: " + str(error)) from error
    errors = validate_state(state)
    if errors:
        raise LifecycleError("invalid registry: " + "; ".join(errors))
    return state


@contextmanager
def registry_lock(path: Path):
    lock_path = path.with_name("." + path.name + ".lock")
    lock_path.parent.mkdir(parents=True, exist_ok=True)
    with lock_path.open("a+b") as lock_file:
        try:
            fcntl.flock(lock_file.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError as error:
            raise LifecycleError("registry is being updated by another process") from error
        try:
            yield
        finally:
            fcntl.flock(lock_file.fileno(), fcntl.LOCK_UN)


def write_atomic(path: Path, state: dict) -> None:
    payload = (json.dumps(state, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    fd, temp_name = tempfile.mkstemp(prefix=".registry-", suffix=".tmp", dir=path.parent)
    try:
        with os.fdopen(fd, "wb") as stream:
            stream.write(payload)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temp_name, path)
        directory_fd = os.open(path.parent, os.O_RDONLY)
        try:
            os.fsync(directory_fd)
        finally:
            os.close(directory_fd)
    finally:
        if os.path.exists(temp_name):
            os.unlink(temp_name)


def append_event(state: dict, task: dict, operation: str, to_status: str,
                 actor: str, details: dict | None = None) -> None:
    state["revision"] += 1
    state["event_seq"] += 1
    state["events"].append({
        "seq": state["event_seq"], "revision": state["revision"],
        "task_id": task["id"], "operation": operation,
        "from_status": task["status"], "to_status": to_status,
        "actor": actor, "at": now_utc(), "details": details or {},
    })


def mutate(path: Path, expected_revision: int, operation: str, actor: str, change) -> dict:
    if expected_revision is None:
        raise LifecycleError("mutation requires --expected-revision")
    with registry_lock(path):
        current = load_state(path)
        if current["revision"] != expected_revision:
            raise LifecycleError("revision conflict: expected %d, found %d" %
                                 (expected_revision, current["revision"]))
        candidate = copy.deepcopy(current)
        change(candidate)
        errors = validate_state(candidate)
        if errors:
            raise LifecycleError("mutation violates registry: " + "; ".join(errors))
        write_atomic(path, candidate)
        return candidate


def _task(state: dict, task_id: str) -> dict:
    task = task_map(state).get(task_id)
    if not task:
        raise LifecycleError("unknown task ID: " + task_id)
    return task


def _dependencies_done(state: dict, task: dict) -> None:
    by_id = task_map(state)
    unfinished = [dep for dep in task["dependencies"] if by_id[dep]["status"] != "DONE"]
    if unfinished:
        raise LifecycleError("dependencies not DONE: " + ", ".join(unfinished))


def mark_ready(path: Path, task_id: str, expected_revision: int, actor: str) -> dict:
    def change(state: dict) -> None:
        task = _task(state, task_id)
        if task["status"] not in {"QUEUED", "BLOCKED"}:
            raise LifecycleError("only QUEUED or unblocked BLOCKED tasks can become READY_FOR_CODEX")
        _dependencies_done(state, task)
        if task.get("impediments"):
            raise LifecycleError("task still has impediments")
        append_event(state, task, "READY", "READY_FOR_CODEX", actor)
        task["status"] = "READY_FOR_CODEX"
        task["authorization"] = {"state": "NOT_AUTHORIZED"}
    return mutate(path, expected_revision, "READY", actor, change)


def available_branches(root: Path) -> list[str]:
    raw = git(root, "for-each-ref", "--format=%(refname:short)", "refs/heads", "refs/remotes/origin")
    return sorted({line for line in raw.splitlines()
                   if line and line != "origin/HEAD" and not line.endswith("/HEAD")})


def acquire(path: Path, root: Path, task_id: str, expected_revision: int,
            actor: str, authorization_ref: str, branch: str | None = None) -> dict:
    if not _nonempty(actor) or not _nonempty(authorization_ref):
        raise LifecycleError("explicit authorization requires --authorized-by and --authorization-ref")

    def change(state: dict) -> None:
        task = _task(state, task_id)
        if task["status"] != "READY_FOR_CODEX":
            raise LifecycleError("only READY_FOR_CODEX tasks can be acquired")
        _dependencies_done(state, task)
        if state.get("current_task_id") is not None:
            raise LifecycleError("another task is already IN_PROGRESS")
        chosen = branch or task.get("authorized_branch")
        if not chosen:
            raise LifecycleError("branch authorization missing; choose explicitly from: " +
                                 ", ".join(available_branches(root)))
        if task.get("authorized_branch") and task["authorized_branch"] != chosen:
            raise LifecycleError("branch differs from task's authorized branch")
        if git(root, "branch", "--show-current") != chosen:
            raise LifecycleError("checkout is not on authorized branch " + chosen +
                                 "; no branch switch was attempted")
        git(root, "check-ref-format", "--branch", chosen)
        old = task["status"]
        task["authorized_branch"] = chosen
        task["authorization"] = {"state": "GRANTED", "authorized_by": actor,
                                 "reference": authorization_ref, "at": now_utc(), "branch": chosen}
        task["status"] = "IN_PROGRESS"
        state["current_task_id"] = task_id
        task["checkpoint"] = make_checkpoint(root, path, task, 1,
                                             "Task acquired under explicit authorization.",
                                             "Read the task contract and record the next implementation checkpoint.")
        append_event(state, task, "ACQUIRE", "IN_PROGRESS", actor,
                     {"authorization_ref": authorization_ref, "branch": chosen})
        # append_event reads the source status from task; preserve the real transition.
        state["events"][-1]["from_status"] = old
    return mutate(path, expected_revision, "ACQUIRE", actor, change)


def _git_status_paths(root: Path, registry_path: Path) -> list[dict]:
    raw = git(root, "status", "--porcelain=v1", "--untracked-files=all")
    try:
        registry_rel = registry_path.resolve().relative_to(root.resolve()).as_posix()
    except ValueError:
        registry_rel = None
    items = []
    for line in raw.splitlines():
        if len(line) < 4:
            continue
        name = line[3:]
        if " -> " in name:
            name = name.rsplit(" -> ", 1)[1]
        name = name.strip('"')
        if registry_rel and name == registry_rel:
            continue
        file_path = root / name
        digest = None
        if file_path.is_file() and not file_path.is_symlink():
            hasher = hashlib.sha256()
            with file_path.open("rb") as stream:
                for block in iter(lambda: stream.read(1024 * 1024), b""):
                    hasher.update(block)
            digest = hasher.hexdigest()
        items.append({"path": name, "git_status": line[:2], "sha256": digest})
    return sorted(items, key=lambda item: item["path"])


def make_checkpoint(root: Path, registry_path: Path, task: dict, sequence: int,
                    summary: str, next_action: str) -> dict:
    branch = git(root, "branch", "--show-current")
    if branch != task.get("authorized_branch"):
        raise LifecycleError("checkpoint branch differs from authorized branch")
    head = git(root, "rev-parse", "HEAD")
    if not SHA_RE.fullmatch(head):
        raise LifecycleError("cannot record a valid HEAD SHA")
    changed = _git_status_paths(root, registry_path)
    return {"sequence": sequence, "created_at": now_utc(), "head": head,
            "branch": branch, "summary": summary, "next_action": next_action,
            "changed_paths": changed}


def checkpoint(path: Path, root: Path, task_id: str, expected_revision: int,
               actor: str, summary: str, next_action: str) -> dict:
    def change(state: dict) -> None:
        task = _task(state, task_id)
        if task["status"] != "IN_PROGRESS" or state.get("current_task_id") != task_id:
            raise LifecycleError("checkpoint requires the current IN_PROGRESS task")
        sequence = task["checkpoint"]["sequence"] + 1
        task["checkpoint"] = make_checkpoint(root, path, task, sequence, summary, next_action)
        append_event(state, task, "CHECKPOINT", "IN_PROGRESS", actor,
                     {"checkpoint_sequence": sequence})
    return mutate(path, expected_revision, "CHECKPOINT", actor, change)


def resolve_impediments(path: Path, task_id: str, expected_revision: int,
                        actor: str, reason: str) -> dict:
    if not _nonempty(reason):
        raise LifecycleError("resolving impediments requires a reason")

    def change(state: dict) -> None:
        task = _task(state, task_id)
        if task["status"] not in {"SUSPENDED", "QUEUED", "BLOCKED"}:
            raise LifecycleError("impediments can be resolved only on inactive tasks")
        previous = task.get("impediments", [])
        if not previous:
            raise LifecycleError("task has no impediments to resolve")
        task["impediments"] = []
        append_event(state, task, "RESOLVE_IMPEDIMENTS", task["status"], actor,
                     {"reason": reason.strip(), "resolved": previous})
    return mutate(path, expected_revision, "RESOLVE_IMPEDIMENTS", actor, change)


def review_acceptance(path: Path, task_id: str, expected_revision: int, actor: str,
                      reason: str, criteria: list[dict] | None = None,
                      verification: list[str] | None = None,
                      prohibited: list[str] | None = None) -> dict:
    """Record an explicitly authorized contract clarification without reopening a task."""
    if not _nonempty(reason):
        raise LifecycleError("criteria review requires a reason")
    if criteria is None and verification is None and prohibited is None:
        raise LifecycleError("review requires contract fields")
    if criteria is not None and (not isinstance(criteria, list) or not criteria):
        raise LifecycleError("criteria review requires a nonempty acceptance list")
    if verification is not None and (not isinstance(verification, list) or
                                     not verification or
                                     any(not _nonempty(item) for item in verification)):
        raise LifecycleError("verification review requires nonempty string instructions")
    if prohibited is not None and (not isinstance(prohibited, list) or
                                   not prohibited or
                                   any(not _nonempty(item) for item in prohibited)):
        raise LifecycleError("prohibited review requires nonempty string instructions")

    def change(state: dict) -> None:
        task = _task(state, task_id)
        if task["status"] == "IN_PROGRESS":
            raise LifecycleError("cannot review the contract of an active task")
        if criteria is not None and task["status"] not in {"BLOCKED", "QUEUED"}:
            raise LifecycleError("acceptance criteria can be reviewed only on an inactive BLOCKED or QUEUED task")
        details = {"reason": reason}
        if criteria is not None:
            old_ids = {item["id"] for item in task["acceptance"]}
            new_ids = [item.get("id") for item in criteria if isinstance(item, dict)]
            if len(new_ids) != len(criteria) or set(new_ids) != old_ids or len(set(new_ids)) != len(new_ids):
                raise LifecycleError("criteria review must preserve the existing unique criterion IDs")
            if any(not _nonempty(item.get("description")) for item in criteria):
                raise LifecycleError("each reviewed criterion needs a description")
            task["acceptance"] = copy.deepcopy(criteria)
            details["acceptance"] = criteria
        if verification is not None:
            task["verification_required"] = copy.deepcopy(verification)
            details["verification_required"] = verification
        if prohibited is not None:
            task["prohibited"] = copy.deepcopy(prohibited)
            details["prohibited"] = prohibited
        append_event(state, task,
                     "CONTRACT_REVIEW" if verification is not None or prohibited is not None else "CRITERIA_REVIEW",
                     task["status"], actor, details)
    return mutate(path, expected_revision, "CRITERIA_REVIEW", actor, change)


def resume(path: Path, root: Path, task_id: str) -> tuple[bool, list[str]]:
    state = load_state(path)
    task = _task(state, task_id)
    findings = []
    if task["status"] != "IN_PROGRESS" or state.get("current_task_id") != task_id:
        return False, ["task is not the current IN_PROGRESS task"]
    checkpoint_data = task.get("checkpoint") or {}
    branch = git(root, "branch", "--show-current")
    if branch != checkpoint_data.get("branch"):
        findings.append("branch changed")
    head = git(root, "rev-parse", "HEAD")
    checkpoint_head = checkpoint_data.get("head")
    captured = {item.get("path"): item for item in checkpoint_data.get("changed_paths", [])
                if isinstance(item, dict) and _nonempty(item.get("path"))}
    if head != checkpoint_head:
        ancestor = subprocess.run(["git", "merge-base", "--is-ancestor", checkpoint_head, head],
                                  cwd=root, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                  check=False)
        paths = git(root, "diff", "--name-only", checkpoint_head, head).splitlines()
        try:
            registry_rel = path.resolve().relative_to(root.resolve()).as_posix()
        except ValueError:
            registry_rel = None
        relevant = [name for name in paths if not registry_rel or name != registry_rel]
        if ancestor.returncode or any(name not in captured for name in relevant):
            findings.append("committed inputs changed since checkpoint")
        else:
            for name in relevant:
                current = root / name
                expected_hash = captured[name].get("sha256")
                if not current.is_file() or current.is_symlink() or not expected_hash:
                    findings.append("committed checkpoint input cannot be verified: " + name)
                    break
                digest = hashlib.sha256(current.read_bytes()).hexdigest()
                if digest != expected_hash:
                    findings.append("committed checkpoint input changed: " + name)
                    break
    current_changes = _git_status_paths(root, path)
    for item in current_changes:
        expected = captured.get(item["path"])
        if not expected or item.get("sha256") != expected.get("sha256"):
            findings.append("working tree inputs changed since checkpoint")
            break
    return not findings, findings


def transition(path: Path, task_id: str, expected_revision: int, actor: str,
               destination: str, reason: str | None = None,
               evidence: dict[str, str] | None = None) -> dict:
    if destination not in STATES:
        raise LifecycleError("invalid destination status")
    evidence = evidence or {}

    def change(state: dict) -> None:
        task = _task(state, task_id)
        source = task["status"]
        if destination not in ALLOWED[source]:
            raise LifecycleError("illegal transition %s -> %s" % (source, destination))
        if destination == "IN_PROGRESS":
            raise LifecycleError("use acquire to start only after explicit authorization")
        if destination == "READY_FOR_CODEX":
            raise LifecycleError("use ready after checking dependencies")
        if destination in {"BLOCKED", "SUSPENDED", "CANCELLED"} and not _nonempty(reason):
            raise LifecycleError(destination + " transition requires a reason")
        if destination == "DONE":
            if source != "IN_PROGRESS" or state.get("current_task_id") != task_id:
                raise LifecycleError("DONE requires the current IN_PROGRESS task")
            required = {item["id"] for item in task["acceptance"]}
            missing = required - set(evidence)
            if missing:
                raise LifecycleError("closure evidence missing for: " + ", ".join(sorted(missing)))
            task["evidence"].extend({"acceptance_id": criterion, "ref": evidence[criterion]}
                                    for criterion in sorted(required))
            task["authorization"] = {"state": "HISTORICAL"}
        elif destination != "IN_PROGRESS":
            task["authorization"] = {"state": "NOT_AUTHORIZED"}
        if destination == "BLOCKED":
            task["impediments"] = [reason.strip()]
        elif source == "BLOCKED" and destination in {"QUEUED", "READY_FOR_CODEX"}:
            task["impediments"] = []
        old_status = task["status"]
        task["status"] = destination
        if state.get("current_task_id") == task_id:
            state["current_task_id"] = None
        task["status"] = old_status
        append_event(state, task, "TRANSITION", destination, actor,
                     {"reason": reason, "evidence": evidence})
        task["status"] = destination
    return mutate(path, expected_revision, "TRANSITION", actor, change)


def print_status(state: dict) -> None:
    print("revision=%d current=%s" % (state["revision"], state.get("current_task_id") or "none"))
    for task in state["tasks"]:
        print("%-8s %-16s %s" % (task["id"], task["status"], task["title"]))


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--registry", type=Path, default=DEFAULT_REGISTRY)
    parser.add_argument("command", choices=("validate", "status", "branches", "ready",
                                             "acquire", "checkpoint", "resume", "transition",
                                             "resolve-impediments", "review"))
    parser.add_argument("task_id", nargs="?")
    parser.add_argument("--expected-revision", type=int)
    parser.add_argument("--actor")
    parser.add_argument("--authorized-by")
    parser.add_argument("--authorization-ref")
    parser.add_argument("--branch")
    parser.add_argument("--summary")
    parser.add_argument("--next-action")
    parser.add_argument("--to", choices=sorted(STATES))
    parser.add_argument("--reason")
    parser.add_argument("--acceptance-json", type=Path)
    parser.add_argument("--verification-json", type=Path)
    parser.add_argument("--prohibited-json", type=Path)
    parser.add_argument("--evidence", action="append", default=[], metavar="CRITERION=REFERENCE")
    args = parser.parse_args(argv)
    root = args.registry.resolve().parents[2] if args.registry.resolve().parent.name == "tasks" else ROOT
    try:
        if args.command == "branches":
            for branch in available_branches(root):
                print(branch)
            return 0
        if args.command == "validate":
            state = load_state(args.registry)
            print("TASK LIFECYCLE PASS: revision %d, %d tasks, current %s" %
                  (state["revision"], len(state["tasks"]), state.get("current_task_id") or "none"))
            return 0
        state = load_state(args.registry)
        if args.command == "status":
            print_status(state)
            return 0
        if not args.task_id:
            raise LifecycleError("task ID required")
        actor = args.actor or "Codex"
        if args.command == "ready":
            updated = mark_ready(args.registry, args.task_id, args.expected_revision, actor)
        elif args.command == "acquire":
            updated = acquire(args.registry, root, args.task_id, args.expected_revision,
                              args.authorized_by or "",
                              args.authorization_ref, args.branch)
        elif args.command == "checkpoint":
            if not args.summary or not args.next_action:
                raise LifecycleError("checkpoint requires --summary and --next-action")
            updated = checkpoint(args.registry, root, args.task_id, args.expected_revision,
                                 actor, args.summary, args.next_action)
        elif args.command == "resume":
            ok, findings = resume(args.registry, root, args.task_id)
            print("RESUME PASS" if ok else "RESUME BLOCKED: " + "; ".join(findings))
            return 0 if ok else 2
        elif args.command == "resolve-impediments":
            updated = resolve_impediments(args.registry, args.task_id, args.expected_revision,
                                          actor, args.reason or "")
        elif args.command == "transition":
            if not args.to:
                raise LifecycleError("transition requires --to")
            parsed = {}
            for item in args.evidence:
                key, separator, value = item.partition("=")
                if not separator or not key or not value or key in parsed:
                    raise LifecycleError("evidence must be unique CRITERION=REFERENCE pairs")
                parsed[key] = value
            updated = transition(args.registry, args.task_id, args.expected_revision,
                                 actor, args.to, args.reason, parsed)
        elif args.command == "review":
            criteria = verification = prohibited = None
            try:
                if args.acceptance_json:
                    criteria = json.loads(args.acceptance_json.read_text(encoding="utf-8"))
                if args.verification_json:
                    verification = json.loads(args.verification_json.read_text(encoding="utf-8"))
                if args.prohibited_json:
                    prohibited = json.loads(args.prohibited_json.read_text(encoding="utf-8"))
            except (OSError, json.JSONDecodeError) as error:
                raise LifecycleError("cannot read review JSON: " + str(error)) from error
            updated = review_acceptance(args.registry, args.task_id, args.expected_revision,
                                        actor, args.reason or "", criteria, verification, prohibited)
        else:
            raise LifecycleError("unsupported operation")
        print("PASS %s: %s revision %d" % (args.command, args.task_id, updated["revision"]))
        return 0
    except (LifecycleError, OSError, ValueError) as error:
        print("TASK LIFECYCLE BLOCKED: " + str(error), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
