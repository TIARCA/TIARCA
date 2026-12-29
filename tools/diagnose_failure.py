#!/usr/bin/env python3
"""Create a deterministic, secret-redacted compact diagnosis from CI logs.

This is a correlator over existing logs, not a replacement for task-specific
parsers such as ci_gradle.py, ci_lua_stress.py, or ci_reproducibility.py.
It never executes commands, edits source, or infers success from missing logs.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
import time
from pathlib import Path


RULES = [
    ("github-actions", re.compile(r"##\[error\]|Error: Process completed with exit code|Error: The process .* failed", re.I),
     "Inspect the failed Actions step and its uploaded logs/artifacts."),
    ("ci-tooling", re.compile(r"Traceback \(most recent call last\)|Ran \d+ tests in|FAILED \(failures=|unittest.*(?:failed|error)", re.I),
     "Rerun the identified Python test module directly."),
    ("bootstrap-cloud", re.compile(r"codex_cloud_(?:bootstrap|install|provision)|sdkmanager|ANDROID_HOME|Robolectric.*(?:missing|checksum|download)|Gradle distribution.*(?:checksum|missing)", re.I),
     "python3 tools/codex_cloud_bootstrap.py check"),
    ("gradle-android", re.compile(r"Execution failed for task|Could not resolve all files|A failure occurred while executing|FAILURE: Build failed|Android resource linking failed|Manifest merger failed|Could not find .*\.aar", re.I),
     "./gradlew :app:testStandardDebugUnitTest --stacktrace --console=plain"),
    ("java-robolectric-junit", re.compile(r"(?:AssertionError|ComparisonFailure|^\s*FAIL(?:ED)?[: ]|failure in|Tests run: .*Failures: [1-9]|There were failing tests|test[A-Z]\w+.*(?:failed|FAIL))", re.I),
     "./gradlew :app:testStandardDebugUnitTest --tests '<failing test class>' --stacktrace --console=plain"),
    ("c-jni-cmake-ndk", re.compile(r"(?:fatal error:|undefined reference|CMake Error|ninja: build stopped|\[C\+\+\d+\] .* failed|NDK.*(?:not found|failed))", re.I),
     "cmake --build <existing-cmake-build-dir> --verbose"),
    ("lua-stress", re.compile(r"(?:HostLuaStressTest|Lua stress|stress proof|messages per second|Lua.*(?:assertion|timeout|failed))", re.I),
     "python tools/test_ci_lua_stress.py"),
    ("repository-audit-reproducibility", re.compile(r"(?:repository_audit|reproducib(?:le|ility)|APK.*(?:differs|mismatch)|manifest.*(?:mismatch|invalid)|blob mismatch)", re.I),
     "python tools/test_ci_reproducibility.py"),
    ("irc-automod-benchmark", re.compile(r"(?:benchmark|AutoMod|IrcBenchmark|emulator.*(?:boot|accel)|instrumented test)", re.I),
     "python tools/perf_irc_fixture.py --self-test"),
]

SECRET = re.compile(
    r"(?i)(\b(?:token|password|passwd|secret|authorization|api[_-]?key|gh[_-]?token)\b\s*[:=]\s*)([^\s,;]+)"
    r"|(\b(?:gh[pousr]_[A-Za-z0-9_]{12,}|github_pat_[A-Za-z0-9_]{12,}|AKIA[A-Z0-9]{16})\b)"
    r"|(https?://[^\s/@:]+:[^\s/@]+@[^\s]+)"
)
BEARER = re.compile(r"(?i)\b(Bearer)\s+\S+")
EMAIL = re.compile(r"(?i)\b[\w.+-]+@[\w.-]+\.[a-z]{2,}\b")
IBAN = re.compile(r"\b[A-Z]{2}\d{2}[A-Z0-9]{10,30}\b")
PHONE = re.compile(r"(?<!\w)\+?\d[\d ().-]{7,}\d(?!\w)")
ANSI = re.compile(r"\x1b\[[0-?]*[ -/]*[@-~]")
ERROR = re.compile(r"\b(error|failed|failure|exception|assertionerror|undefined reference|fatal error)\b", re.I)
WARNING = re.compile(r"\bwarning\b", re.I)
CASCADE = re.compile(r"(?:skipped due to previous|could not proceed|stopped because|dependent task|because .*failed|build failed)", re.I)
TEST_NAME = re.compile(r"(?:FAIL(?:ED)?[: ]+)?([\w.$]+(?:Test|Tests)\.[\w$]+)|(?:test[A-Z]\w+)")
FILE_LINE = re.compile(r"([\w./-]+\.(?:java|kt|c|cc|cpp|h|lua|py|xml|gradle)):(\d+)(?::(\d+))?")
REDACT = "[REDACTED]"


def scrub(text: str) -> str:
    text = ANSI.sub("", text).replace("\r", "")
    text = BEARER.sub(r"\1 " + REDACT, text)
    text = SECRET.sub(lambda m: (m.group(1) + REDACT) if m.group(1) else REDACT, text)
    text = EMAIL.sub("[REDACTED_EMAIL]", text)
    text = IBAN.sub("[REDACTED_IBAN]", text)
    return PHONE.sub("[REDACTED_NUMBER]", text)


def scrub_reference(text: str) -> str:
    """Keep opaque GitHub run/artifact identifiers while removing credentials."""
    text = ANSI.sub("", text).replace("\r", "")
    text = BEARER.sub(r"\1 " + REDACT, text)
    text = SECRET.sub(lambda m: (m.group(1) + REDACT) if m.group(1) else REDACT, text)
    text = EMAIL.sub("[REDACTED_EMAIL]", text)
    return IBAN.sub("[REDACTED_IBAN]", text)


def classify(log: str, metadata: dict, measure: bool = False) -> dict:
    start = time.perf_counter()
    safe = scrub(log)
    lines = safe.splitlines()
    nontext = "\x00" in log or (bool(log) and log.count("\ufffd") / max(1, len(log)) > 0.02)
    categories = []
    for name, pattern, _ in RULES:
        hits = [(i + 1, line.strip()) for i, line in enumerate(lines) if pattern.search(line)]
        if hits:
            categories.append((name, hits))
    # Prefer a domain whose signature is on an actual error line. Other
    # categories are retained as context and may describe cascades.
    specialized = [x for x in categories if x[0] != "github-actions"]
    selected = specialized[-1] if specialized else (categories[0] if categories else None)
    timeout_lines = [(i + 1, line.strip()) for i, line in enumerate(lines)
                     if re.search(r"timed out|timeout|deadline exceeded", line, re.I)]
    cancel_lines = [(i + 1, line.strip()) for i, line in enumerate(lines)
                    if re.search(r"cancelled|canceled|terminated by.*(?:user|github|concurrency)", line, re.I)]
    infra_lines = [(i + 1, line.strip()) for i, line in enumerate(lines)
                   if re.search(r"runner.*(?:lost|unavailable)|temporary failure in name resolution|connection reset|HTTP 5\d\d", line, re.I)]
    warnings = [(i + 1, line.strip()) for i, line in enumerate(lines) if WARNING.search(line)]
    errors = [(i + 1, line.strip()) for i, line in enumerate(lines) if ERROR.search(line)]
    # Ignore generic runner annotations when a more useful compiler/test line exists.
    runner_only = [(i + 1, line.strip()) for i, line in enumerate(lines)
                   if re.search(r"Process completed with exit code|The process .* failed", line, re.I)]
    root_candidates = [(n, line) for n, line in errors
                       if not CASCADE.search(line) and
                       not re.search(r"Process completed with exit code|operation was canceled|workflow (?:was )?cancelled", line, re.I)]
    primary = root_candidates[0] if root_candidates else None
    primary_domains = {name for name, hits in specialized if any(n == number for n, _ in hits for number, _ in root_candidates)}
    if nontext:
        kind = "unknown-format"
    elif timeout_lines:
        kind = "timeout"
    elif cancel_lines:
        kind = "external-cancellation"
    elif infra_lines and not primary:
        kind = "infrastructure"
    elif primary:
        kind = "failure"
    elif runner_only:
        kind = "incomplete-log"
    elif not lines or not safe.strip():
        kind = "incomplete-log"
    else:
        kind = "no-error-detected"
    category = selected[0] if selected else "unknown"
    if metadata.get("command") and re.search(r"\bpython(?:3)?\s+tools/test_", str(metadata["command"])):
        category = "ci-tooling"
    tooling_command = bool(metadata.get("command") and
                           re.search(r"\bpython(?:3)?\s+tools/test_", str(metadata["command"])))
    if kind == "failure" and len(primary_domains) > 1 and not tooling_command:
        kind = "ambiguous"
    if primary and primary_domains:
        # A single cross-category root line can still be resolved by rule order,
        # while multiple independent domain roots remain explicitly ambiguous.
        selected = next((item for item in specialized if item[0] in primary_domains), selected)
    relevant = (primary[1] if primary else
                timeout_lines[0][1] if timeout_lines else
                cancel_lines[0][1] if cancel_lines else
                infra_lines[0][1] if infra_lines else
                "Il log contiene solo un errore wrapper; dettaglio non disponibile." if runner_only else
                "Formato non testuale o sconosciuto." if nontext else "")
    certainty = "accertata" if primary and kind == "failure" else ("ipotesi" if selected else "non determinabile")
    if kind in {"incomplete-log", "timeout", "external-cancellation", "infrastructure", "unknown-format"}:
        certainty = "non determinabile" if kind != "infrastructure" else "ipotesi"
    normalized = re.sub(r"\b\d+\b", "#", relevant.lower())
    normalized = re.sub(r"[A-Fa-f0-9]{12,}", "<id>", normalized)
    fingerprint = hashlib.sha256((category + "\n" + kind + "\n" + normalized).encode("utf-8")).hexdigest()[:20]
    test = next((m.group(0) for line in lines if (m := TEST_NAME.search(line))), None)
    source = next((f"{m.group(1)}:{m.group(2)}" for line in lines if (m := FILE_LINE.search(line))), None)
    if source is None:
        source = next((f"{m.group(1)}:{m.group(2)}" for line in lines
                       if (m := re.search(r'File "([^"\n]+)", line (\d+)', line))), None)
    if source:
        path, line_number = source.rsplit(":", 1)
        for marker in ("tools/", "app/", "chatlib/"):
            if marker in path:
                path = marker + path.rsplit(marker, 1)[1]
                break
        source = path + ":" + line_number
    command = metadata.get("command") or next((m.group(1).strip() for line in lines
                    if (m := re.search(r"(?:Run|Command)[: ]+(.+)", line, re.I))), None)
    code = metadata.get("exit_code")
    if code is None:
        match = re.search(r"exit code\s*(-?\d+)", safe, re.I)
        code = int(match.group(1)) if match else None
    next_command = (str(metadata["command"]) if category == "ci-tooling" and metadata.get("command") else
                    next((command for name, _, command in RULES if name == category),
                        "Inspect the cited lines and attach the complete original log/artifact.")
                    )
    diagnosis = {
        "schema_version": 1,
        "metadata": {k: metadata.get(k) for k in ("workflow", "run", "job", "step", "sha", "command", "exit_code")},
        "status": kind,
        "category": category,
        "detected_categories": [name for name, _ in categories],
        "cause": {"certainty": certainty, "summary": relevant or "Nessuna causa ricavabile dalle righe disponibili."},
        "test": test,
        "source": source,
        "fingerprint": fingerprint,
        "references": {"log": metadata.get("log_ref"), "artifacts": metadata.get("artifacts", []),
                       "artifact_status": [artifact_status(ref) for ref in metadata.get("artifacts", [])]},
        "lines": {"primary": primary[0] if primary else None,
                  "cascading": [n for n, line in errors if CASCADE.search(line)],
                  "warnings": [n for n, _ in warnings], "timeouts": [n for n, _ in timeout_lines],
                  "cancellations": [n for n, _ in cancel_lines], "infrastructure": [n for n, _ in infra_lines]},
        "next_command": next_command,
        "input": {"bytes": len(log.encode("utf-8")), "lines": len(log.splitlines())},
    }
    if measure:
        diagnosis["processing_ms"] = round((time.perf_counter() - start) * 1000, 3)
    offset = int(metadata.get("line_offset", 0) or 0)
    if offset:
        for key in ("primary",):
            if diagnosis["lines"][key] is not None:
                diagnosis["lines"][key] += offset
        for key in ("cascading", "warnings", "timeouts", "cancellations", "infrastructure"):
            diagnosis["lines"][key] = [number + offset for number in diagnosis["lines"][key]]
    diagnosis["summary"] = render(diagnosis)
    return diagnosis


def artifact_status(ref: str) -> str:
    if str(ref).startswith("missing:"):
        return "missing"
    if str(ref).startswith("unavailable:"):
        return "unavailable"
    if str(ref).startswith("file:"):
        return "referenced" if Path(str(ref)[5:]).exists() else "missing"
    return "referenced"


def render(d: dict) -> str:
    m = d["metadata"]
    identity = " · ".join(str(m[k]) for k in ("workflow", "run", "job", "step", "sha") if m.get(k))
    cause = d["cause"]["summary"]
    signals = d["lines"]
    signal_line = (f"Segnali: cascata={len(signals['cascading'])}, warning={len(signals['warnings'])}, "
                   f"timeout={len(signals['timeouts'])}, cancellazioni={len(signals['cancellations'])}, "
                   f"infrastruttura={len(signals['infrastructure'])}\n")
    has_signals = any(signals[key] for key in ("cascading", "warnings", "timeouts", "cancellations", "infrastructure"))
    return (f"[{d['status']}] {d['category']} ({d['cause']['certainty']})\n"
            + (f"CI: {identity}\n" if identity else "")
            + (f"Comando: {m['command']} (exit {m['exit_code']})\n" if m.get("command") or m.get("exit_code") is not None else "")
            + f"Causa: {cause}\nImpronta: {d['fingerprint']}\n"
            + f"Log line: {d['lines']['primary'] or 'n/d'} · Test: {d.get('test') or 'n/d'} · File: {d.get('source') or 'n/d'}\n"
            + (signal_line if has_signals else "")
            + f"Prossimo passo: {d['next_command']}"
            + (f"\nElaborazione: {d['processing_ms']} ms" if "processing_ms" in d else ""))


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path, help="original text log (use - for stdin)")
    for flag in ("workflow", "run", "job", "step", "sha", "command", "log-ref"):
        parser.add_argument("--" + flag, dest=flag.replace("-", "_"))
    parser.add_argument("--exit-code", type=int)
    parser.add_argument("--line-offset", type=int, default=0,
                        help="number of original log lines before this excerpt")
    parser.add_argument("--artifact", action="append", default=[])
    parser.add_argument("--format", choices=("text", "json"), default="text")
    parser.add_argument("--measure", action="store_true", help="include observational processing time")
    args = parser.parse_args(argv)
    try:
        raw = sys.stdin.read() if str(args.log) == "-" else args.log.read_text(encoding="utf-8", errors="replace")
    except OSError as error:
        print("diagnose_failure: cannot read log: " + str(error), file=sys.stderr)
        return 2
    metadata = {k: getattr(args, k) for k in ("workflow", "run", "job", "step", "sha", "exit_code", "line_offset")}
    metadata["command"] = scrub(args.command) if args.command else None
    metadata.update(log_ref=scrub_reference(args.log_ref or ("stdin" if str(args.log) == "-" else str(args.log))),
                    artifacts=[scrub_reference(ref) for ref in args.artifact])
    result = classify(raw, metadata, measure=args.measure)
    if args.format == "json":
        print(json.dumps(result, ensure_ascii=False, sort_keys=True, indent=2))
    else:
        print(result["summary"])
        print("Riferimento: " + str(result["references"]["log"] or "n/d"))
        if result["references"]["artifacts"]:
            print("Artifact: " + ", ".join(result["references"]["artifacts"]))
        count = f"Input: {result['input']['bytes']} byte, {result['input']['lines']} righe"
        if "processing_ms" in result:
            count += f"; elaborazione {result['processing_ms']} ms"
        print(count)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
