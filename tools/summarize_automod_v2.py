#!/usr/bin/env python3
"""Summarize synthetic benchmark artifacts without loading user data."""
import json
import os
from pathlib import Path


def number(value, suffix=""):
    return "n/d" if value is None else f"{value:.2f}{suffix}"


def render(root):
    lines=["## AutoMod benchmark v2", "", "CPU is mean over the measured workload; "
           "latency includes test observer overhead and cross-clock uncertainty.", "",
           "| Scenario | Status | CPU | Peak PSS | Messages saved | p95 send→completion | "
           "Max send→completion | Clock sample uncertainty | 30 s target estimate |",
           "|---|---|---:|---:|---:|---:|---:|---:|---|"]
    paths=sorted(Path(root).glob("*/result.json"))
    if not paths:
        return "\n".join(lines+["| No scenario result found | incomplete | n/d | n/d | n/d | n/d | n/d | n/d | incomplete |",""])
    for path in paths:
        result=json.loads(path.read_text())
        app=result.get("app",{})
        latency=result.get("automod_v2_latency",{})
        row=next(iter(latency.values()),{})
        saved=app.get("numbered_messages_persisted")
        expected=app.get("numbered_messages_expected")
        stored="n/d" if saved is None or expected is None else f"{saved}/{expected}"
        cpu=result.get("cpu",{}).get("total_pct")
        pss=result.get("pss_total_peak_kib")
        values=[result.get("scenario",path.parent.name),result.get("status","incomplete"),
                number(cpu,"%"),number(pss/1024 if pss is not None else None," MiB"),stored,
                number(row.get("wire_to_completion_estimate_p95_ms")," ms"),
                number(row.get("wire_to_completion_estimate_max_ms")," ms"),
                number(row.get("clock_sample_uncertainty_max_ms")," ms"),
                row.get("peak_30s_target_estimate","n/d")]
        lines.append("| "+" | ".join(str(v) for v in values)+" |")
    lines.extend(["", "Timing ends at AutoMod callback completion, not confirmed IRC action. "
                  "Clock sampling error excludes possible clock drift. See the artifact for "
                  "per-event samples, queue proxy and decision drain time.", ""])
    return "\n".join(lines)


if __name__ == "__main__":
    summary=render("benchmark-output")
    print(summary)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"],"a",encoding="utf-8") as out:
            out.write(summary)
