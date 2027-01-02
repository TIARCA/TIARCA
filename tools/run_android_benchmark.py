#!/usr/bin/env python3
"""Disposable Android emulator benchmark. Never run against a physical device."""
import argparse
import base64
import shlex
import hashlib
import json
import re
import socket
import subprocess
import threading
import time
from pathlib import Path

from perf_irc_fixture import workload, serve_connection, CHANNELS, AutoModV2Workload

PKG = "io.tiarca.irc"
SANDBOX = PKG + ":lua_sandbox"
NETWORK = "2598f719-dfb6-4bad-a69c-ff78cecb9315"
SCRIPTS = (
    ("31f369c3-a99f-4ce1-bd2c-5b5d984b24ab", "automod_v4.lua"),
)
TEST = "io.mrarm.irc.lua.IrcBenchmarkInstrumentedTest"
ROOT = Path(__file__).resolve().parents[1]


def adb(*args, check=True, data=None, timeout=30):
    result = subprocess.run(["adb", *args], input=data, capture_output=True, timeout=timeout)
    if check and result.returncode:
        raise RuntimeError(f"adb {args}: {result.stderr.decode(errors='replace')}")
    return result.stdout.decode(errors="replace").strip()


def private_write(name, data):
    if not re.fullmatch(r"[a-zA-Z0-9._/-]+", name):
        raise ValueError(name)
    # No stdin forwarding or nested unquoted shell redirection.
    encoded = base64.b64encode(data).decode("ascii")
    command = f"printf %s {shlex.quote(encoded)} | base64 -d > files/{name}"
    adb("shell", f"run-as {PKG} sh -c {shlex.quote(command)}")
    if private_read(name) != data.decode("utf-8").strip():
        raise RuntimeError(f"Device write verification failed: {name}")


def private_read(name, check=True):
    return adb("shell", "run-as", PKG, "cat", "files/" + name, check=check)


def seed(scripts):
    if adb("shell", "pm", "clear", PKG) != "Success":
        raise RuntimeError("Cannot clear disposable app")
    adb("shell", "pm", "grant", PKG, "android.permission.POST_NOTIFICATIONS")
    # The instrumentation configures the app using its own storage API.
    # Record hashes of the identical sources packaged in the test APK.
    return [dict(name=name, sha256=hashlib.sha256(
        (ROOT / "docs/lua-examples" / name).read_bytes()).hexdigest())
        for _, name in SCRIPTS] if scripts else []


def parse_stat(line):
    # /proc stat names may contain spaces and closing parentheses.
    left, right = line.index("("), line.rindex(")")
    fields = line[right + 2:].split()
    return int(line[:left].strip()), line[left+1:right], int(fields[19]), int(fields[11])+int(fields[12])


def process_key(name):
    if name == PKG:
        return PKG
    # Android 15 appends the isolated service class to its process name.
    if name == SANDBOX or name == SANDBOX + ":io.mrarm.irc.lua.LuaDiagnosticService":
        return SANDBOX
    return None


def parse_sample(lines):
    out = {"uptime_s": float(lines[0].split()[0]), "processes": {}, "threads": {}}
    for line in lines[1:]:
        kind, android_name, stat = line.split(" ", 2)
        process = process_key(android_name)
        if process is None:
            continue
        pid, name, start, ticks = parse_stat(stat)
        entry = dict(pid=pid, name=name, start=start, ticks=ticks)
        if kind == "P":
            if process in out["processes"]:
                raise RuntimeError("Multiple live processes for " + process)
            out["processes"][process] = dict(android_name=android_name, **entry)
        elif kind == "T":
            out["threads"][f"{process}:{pid}:{start}"] = dict(process=process, **entry)
    if PKG not in out["processes"]:
        raise RuntimeError("Application process missing")
    return out


def sample():
    cmd = (
        "cat /proc/uptime; "
        "ps -A -o PID,NAME | awk '$2==\"" + PKG +
        "\" || $2==\"" + SANDBOX + "\" || $2==\"" +
        SANDBOX + ":io.mrarm.irc.lua.LuaDiagnosticService" +
        "\" {print $1, $2}' | while read -r p n; do "
        "printf 'P %s ' \"$n\"; cat /proc/$p/stat || exit 1; "
        "for t in /proc/$p/task/*/stat; do "
        "s=$(cat \"$t\" 2>/dev/null) || continue; printf 'T %s %s\\n' \"$n\" \"$s\"; done; done"
    )
    before=time.monotonic()
    snapshot = parse_sample(adb("shell", cmd).splitlines())
    after=time.monotonic()
    snapshot["host_monotonic_s"] = after
    snapshot["host_sample_before_s"] = before
    return snapshot


def pss(snapshot):
    result = {}
    for name, process in snapshot["processes"].items():
        text = adb("shell", "dumpsys", "meminfo", str(process["pid"]))
        match = re.search(r"TOTAL PSS:\s*(\d+)", text)
        if not match:
            raise RuntimeError(f"Cannot read PSS for {name}")
        result[name] = int(match.group(1))
    return result


def group(thread, proc):
    name = thread["name"]
    if thread["process"] == SANDBOX:
        return "lua_sandbox"
    if thread["pid"] == proc["pid"]:
        return "main_ui"
    if name.startswith(("IRC Connection", "TiarcaIRC")):
        return "irc_parser_events"
    if name.startswith(("IdentityArchive", "PrivateRoute", "HistoricalAvata")):
        return "identity"
    if name == "TiarcaStorage":
        return "history"
    if name.startswith("tiarca-lua-"):
        return "lua_host"
    if name.startswith("RenderThread"):
        return "render"
    if name.startswith(("HeapTaskDaemon", "GC", "ReferenceQueue", "Finalizer")):
        return "gc_art"
    if name.lower().startswith("jit"):
        return "jit"
    return "other"


def interval(first, last, hz):
    seconds = last["uptime_s"] - first["uptime_s"]
    if seconds <= 0 or first["processes"].keys() != last["processes"].keys():
        raise RuntimeError("Invalid sample window or process set changed")
    process_cpu = {}
    for name, before in first["processes"].items():
        after = last["processes"][name]
        if (before["pid"], before["start"]) != (after["pid"], after["start"]):
            raise RuntimeError("Process restarted: " + name)
        ticks = after["ticks"] - before["ticks"]
        if ticks < 0:
            raise RuntimeError("Nonmonotonic CPU counter")
        process_cpu[name] = 100 * ticks / hz / seconds
    groups = {}
    for key, after in last["threads"].items():
        before = first["threads"].get(key)
        if before is None:
            continue
        category = group(after, last["processes"][after["process"]])
        cpu = 100 * (after["ticks"] - before["ticks"]) / hz / seconds
        groups[category] = groups.get(category, 0) + cpu
    total = sum(process_cpu.values())
    return dict(seconds=seconds, total_pct=total, process_pct=process_cpu,
                thread_pct=groups, unattributed_pct=total-sum(groups.values()))


def run_scenario(args, trace, profile, scripts, background):
    name = profile + "-" + ("automod" if scripts else "no-scripts") + ("-background" if background else "-foreground")
    event_count = len(trace.events)
    out = args.output / name
    out.mkdir(parents=True, exist_ok=True)
    index = seed(scripts)
    adb("logcat", "-c")
    gate, joined, complete, stop = (threading.Event() for _ in range(4))
    errors, emitted, accepted, phase_times = [], [], [], []
    sent_times = {}
    server = socket.socket()
    server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    server.bind(("127.0.0.1", 0))
    server.listen(1)
    server.settimeout(0.5)
    port = server.getsockname()[1]

    def report(line):
        print(name, line, flush=True)
        with (out / "fixture.log").open("a") as log:
            log.write(line + "\n")
        if line == "READY all channels joined":
            joined.set()
        if line.startswith("PHASE "):
            phase_times.append({"line": line, "host_monotonic_s": time.monotonic()})
        if line == f"COMPLETE emitted={event_count}/{event_count}":
            emitted.append(event_count)
            complete.set()

    report(f"LISTEN host=127.0.0.1 port={port}; emulator alias=10.0.2.2")

    def fixture():
        try:
            with server:
                while not stop.is_set():
                    try:
                        client, _ = server.accept()
                    except socket.timeout:
                        continue
                    accepted.append(client)
                    report("ACCEPT TCP connection")
                    with client:
                        count = serve_connection(client, trace, 0, report, gate,
                                (lambda number,at:sent_times.__setitem__(number,at)) if profile == "automod-v2" else None)
                        if count != event_count and not stop.is_set():
                            errors.append(f"Fixture disconnected after {count}/{event_count} events")
                    return
        except OSError as error:
            # Android stops the target process at instrumentation completion.
            # A reset after COMPLETE does not invalidate already emitted events.
            if not stop.is_set() and not complete.is_set():
                errors.append(str(error))
        except Exception as error:
            errors.append(str(error))

    worker = threading.Thread(target=fixture, daemon=True)
    worker.start()
    instrument_log = (out / "instrumentation.txt").open("w")
    manifest = base64.b64encode(json.dumps(trace.manifest(), separators=(",", ":")).encode()).decode("ascii")
    (out / "expectations.json").write_text(json.dumps(trace.manifest(), indent=2))
    proc = subprocess.Popen(["adb", "shell", "am", "instrument", "-w", "-r",
                             "-e", "class", TEST + "#benchmark", "-e", "scripts", str(scripts).lower(),
                             "-e", "v2", str(profile == "automod-v2").lower(),
                             "-e", "background", str(background).lower(), "-e", "events", str(event_count),
                             "-e", "manifest", manifest,
                             "-e", "fixturePort", str(port),
                             PKG + ".test/androidx.test.runner.AndroidJUnitRunner"],
                            stdout=instrument_log, stderr=subprocess.STDOUT)
    samples, memory = [], []
    summary = {"scenario": name, "profile": profile, "events": event_count,
               "channels": list(CHANNELS), "visible_channel": None if background else CHANNELS[0],
               "automod_channel": CHANNELS[0] if scripts else None, "harvester": False,
               "workload_sha256": trace.digest, "phases": trace.summary(),
               "phase_times": phase_times,
               "source": subprocess.check_output(["git","rev-parse","HEAD"], text=True).strip(),
               "script_sources": [{"name": s["name"], "sha256": s["sha256"]} for s in index],
               "device": adb("shell", "getprop", "ro.build.fingerprint"),
               "variant": "fdroidDebug", "fixture_port": port, "status": "incomplete"}
    try:
        deadline = time.monotonic() + 180
        while time.monotonic() < deadline:
            if proc.poll() is not None or errors:
                instrument_log.flush()
                detail = (out / "instrumentation.txt").read_text(errors="replace")[-3000:]
                raise RuntimeError("Instrumentation or fixture stopped during setup: " + detail +
                                   "; fixture errors=" + repr(errors))
            ready = private_read("benchmark-ready", check=False)
            if joined.is_set() and ready.isdigit():
                hz = int(ready)
                if hz <= 0:
                    raise RuntimeError("Invalid CLK_TCK")
                break
            time.sleep(0.5)
        else:
            raise RuntimeError("Timed out waiting for benchmark setup")
        first = sample()
        if scripts and SANDBOX not in first["processes"]:
            raise RuntimeError("Lua sandbox not running")
        memory.append({"uptime_s": first["uptime_s"], "pss_kib": pss(first)})
        samples.append(sample())
        summary["gate_host_monotonic_s"] = time.monotonic()
        gate.set()
        deadline = time.monotonic() + trace.duration + 30
        next_pss = time.monotonic() + 15
        while not complete.wait(2):
            if time.monotonic() > deadline or proc.poll() is not None or errors:
                raise RuntimeError("Workload did not complete")
            snap = sample()
            interval(samples[-1], snap, hz)
            samples.append(snap)
            if time.monotonic() >= next_pss:
                memory.append({"uptime_s": snap["uptime_s"], "pss_kib": pss(snap)})
                next_pss = time.monotonic() + 15
        last = sample()
        samples.append(last)
        windows = [interval(x,y,hz) for x,y in zip(samples,samples[1:])]
        summary["cpu"] = interval(samples[0],last,hz)
        summary["cpu"]["sample_peak_pct"] = max(x["total_pct"] for x in windows)
        # Do not pretend a ~2 s kernel sample resolves the 1 s mass quit.
        # Report mean only for wholly contained intervals, and the maximum
        # of overlapping intervals as an explicitly approximate peak.
        for phase in summary["phases"]:
            records = [t for t in phase_times if t["line"].startswith("PHASE " + phase["phase"] + " ")]
            if len(records) != 2:
                raise RuntimeError("Missing phase timestamps: " + phase["phase"])
            start, end = [t["host_monotonic_s"] for t in records]
            contained, overlapping = [], []
            for a, b, window in zip(samples, samples[1:], windows):
                lo, hi = a["host_monotonic_s"], b["host_monotonic_s"]
                if start <= lo and hi <= end:
                    contained.append(window)
                if lo <= end and hi >= start:
                    overlapping.append(window)
            covered = sum(w["seconds"] for w in contained)
            phase["cpu_sampled_seconds"] = covered
            phase["cpu_mean_pct_contained"] = (sum(w["total_pct"] * w["seconds"]
                    for w in contained) / covered if covered else None)
            phase["cpu_peak_pct_overlapping"] = max(
                (w["total_pct"] for w in overlapping), default=None)
            phase["actual_send_span_s"] = end - start
        memory.append({"uptime_s": last["uptime_s"], "pss_kib": pss(last)})
        # Sample recovery separately, including work queued by the final burst.
        recovery_deadline = time.monotonic() + (45 if profile == "automod-v2" else 10)
        while time.monotonic() < recovery_deadline:
            time.sleep(min(2, max(0, recovery_deadline - time.monotonic())))
            snap = sample()
            interval(samples[-1], snap, hz)
            samples.append(snap)
        recovered = samples[-1]
        summary["recovery_cpu"] = interval(last, recovered, hz)
        memory.append({"uptime_s": recovered["uptime_s"], "pss_kib": pss(recovered)})
        summary["pss_total_peak_kib"] = max(sum(x["pss_kib"].values()) for x in memory)
        summary["pss_initial_kib"] = memory[0]["pss_kib"]
        summary["pss_load_end_kib"] = memory[-2]["pss_kib"]
        summary["pss_final_kib"] = memory[-1]["pss_kib"]
        private_write("benchmark-finished", b"done")
        proc.wait(timeout=90)
        instrument_log.flush()
        result = private_read("benchmark-result.json", check=False)
        if result:
            summary["app"] = json.loads(result)
            if profile == "automod-v2" and scripts:
                summary["automod_v2_latency"] = v2_latency(trace,summary["app"],sent_times,samples)
        if proc.returncode != 0 or "OK (1 test)" not in (out / "instrumentation.txt").read_text():
            raise RuntimeError("Instrumentation correctness check failed")
        if not result:
            raise RuntimeError("Missing application benchmark result")
        summary["status"] = "passed"
    except Exception as error:
        summary["status"] = "failed"
        summary["error"] = str(error)
        raise
    finally:
        try:
            adb("shell", "am", "force-stop", PKG, check=False)
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=10)
        finally:
            instrument_log.close()
            (out / "samples.json").write_text(json.dumps({"cpu": samples,"memory":memory},indent=2))
            (out / "result.json").write_text(json.dumps(summary,indent=2))
            (out / "logcat.txt").write_text(adb("logcat", "-d", check=False))
            setup_failure = private_read("benchmark-setup-failure.json", check=False)
            if setup_failure:
                (out / "setup-failure.json").write_text(setup_failure)
            for diagnostic in ("tiarca-debug.log", "tiarca-debug.1.log"):
                data = private_read("diagnostics/" + diagnostic, check=False)
                if data:
                    (out / diagnostic).write_text(data)
            stop.set()
            for client in accepted:
                try:
                    client.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass
            worker.join(timeout=10)
            server.close()
            if worker.is_alive():
                errors.append("Fixture worker did not stop")
    if emitted != [event_count] or errors:
        summary["status"] = "failed"
        summary["error"] = f"Fixture completion not verified: emitted={emitted}, errors={errors}"
        (out / "result.json").write_text(json.dumps(summary,indent=2))
        raise RuntimeError(summary["error"])
    return summary


def v2_latency(trace, app, sent_times=None, clock_samples=None):
    """Correlate synthetic send and completion; cross-clock results are estimates."""
    samples=app.get("automod_v2_completion_samples",[])
    by_id={x["number"]:x for x in samples}
    sent_times=sent_times or {}
    clocks=[x for x in (clock_samples or []) if "host_sample_before_s" in x]
    out={}
    for phase in trace.summary():
        ids=[e.message for e in trace.events if e.phase==phase["phase"] and e.message>=0]
        values=sorted(by_id[i]["dispatcher_to_completion_ms"] for i in ids if i in by_id)
        def rank(data,frac):
            if not data:return None
            import math
            return data[max(0,math.ceil(frac*len(data))-1)]
        observed=[by_id[i].get("history_notification_to_completion_ms") for i in ids if i in by_id]
        usable=sorted(x for x in observed if x is not None and x>=0)
        end_to_end=[]
        uncertainty=[]
        completion_times=[]
        if clocks:
            for i in ids:
                if i not in by_id or i not in sent_times or "completed_elapsed_ns" not in by_id[i]:continue
                guest=by_id[i]["completed_elapsed_ns"]/1e9
                clock=min(clocks,key=lambda x:abs(x["uptime_s"]-guest))
                midpoint=(clock["host_sample_before_s"]+clock["host_monotonic_s"])/2
                completed_host=guest+midpoint-clock["uptime_s"]
                completion_times.append(completed_host)
                end_to_end.append((completed_host-sent_times[i])*1000)
                uncertainty.append((clock["host_monotonic_s"]-clock["host_sample_before_s"])*500+10)
        end_to_end.sort()
        clock_error=max(uncertainty,default=None)
        if len(end_to_end)!=len(ids) or clock_error is None or min(end_to_end,default=-1)<0:
            target="incomplete"
        elif max(end_to_end)+clock_error<=30000:
            target="within_estimated_30s"
        elif max(end_to_end)-clock_error>30000:
            target="exceeded_estimated_30s"
        else:
            target="uncertain_near_30s"
        out[phase["phase"]]={"expected":len(ids),"completed":len(values),
                "dispatcher_p50_ms":rank(values,.5),"dispatcher_p95_ms":rank(values,.95),
                "dispatcher_max_ms":max(values,default=None),
                "dispatcher_over_30_seconds":sum(x>30000 for x in values),
                "history_notification_pairs":len(usable),
                "history_notification_negative_or_missing":len(values)-len(usable),
                "history_notification_p50_ms":rank(usable,.5),
                "history_notification_p95_ms":rank(usable,.95),
                "history_notification_max_ms":max(usable,default=None),
                "wire_to_completion_estimate_count":len(end_to_end),
                "wire_to_completion_estimate_p50_ms":rank(end_to_end,.5),
                "wire_to_completion_estimate_p95_ms":rank(end_to_end,.95),
                "wire_to_completion_estimate_max_ms":max(end_to_end,default=None),
                "wire_to_completion_estimate_over_30_seconds":sum(x>30000 for x in end_to_end),
                "after_last_send_until_all_completions_ms":max(0,(max(completion_times)-max(sent_times[i] for i in ids if i in sent_times))*1000)
                    if len(completion_times)==len(ids) and all(i in sent_times for i in ids) else None,
                "clock_sample_uncertainty_max_ms":clock_error,
                "peak_30s_target_estimate":target}
    return out


def self_test():
    assert parse_stat("12 (name with ) spaces) S " + " ".join(map(str,range(1,21)))) == (12,"name with ) spaces",19,23)
    proc = dict(pid=7,name="app",start=1,ticks=100)
    a = dict(uptime_s=1,processes={PKG:proc},threads={})
    b = dict(uptime_s=3,processes={PKG:dict(proc,ticks=150)},threads={})
    assert interval(a,b,100)["total_pct"] == 25
    try:
        interval(a,dict(b,processes={PKG:dict(proc,pid=8)}),100)
    except RuntimeError:
        pass
    else:
        raise AssertionError("Restart must fail")
    # Exact process name seen in the Android 15 benchmark artifact.
    android_name = SANDBOX + ":io.mrarm.irc.lua.LuaDiagnosticService"
    assert process_key(android_name) == SANDBOX
    assert process_key(SANDBOX) == SANDBOX
    assert process_key(SANDBOX + "_unrelated") is None
    stat = " (isolated service) S " + " ".join(map(str, range(1,21)))
    sample_lines = ["100.0 0.0", "P " + PKG + " 12" + stat,
                    "P " + android_name + " 13" + stat,
                    "T " + android_name + " 14" + stat]
    snapshot = parse_sample(sample_lines)
    assert set(snapshot["processes"]) == {PKG, SANDBOX}
    assert snapshot["processes"][SANDBOX]["pid"] == 13
    assert snapshot["processes"][SANDBOX]["android_name"] == android_name
    assert snapshot["threads"][SANDBOX + ":14:19"]["process"] == SANDBOX
    try:
        parse_sample(sample_lines + ["P " + SANDBOX + " 15" + stat])
    except RuntimeError as error:
        assert "Multiple live processes" in str(error)
    else:
        raise AssertionError("Multiple sandbox processes must not be silently merged")
    # CPU intervals must include the isolated service, not just the host.
    before = parse_sample(sample_lines)
    after = parse_sample(["102.0 0.0", *sample_lines[1:]])
    after["processes"][PKG]["ticks"] += 4
    after["processes"][SANDBOX]["ticks"] += 12
    assert interval(before, after, 100)["total_pct"] == 8.0
    trace=AutoModV2Workload()
    assert len(trace.events)==1270 and trace.duration==526
    assert all(e.channels==(CHANNELS[0],) and e.message>=0 for e in trace.events)
    assert trace.digest==AutoModV2Workload().digest
    assert v2_latency(trace,{"automod_v2_completion_samples":[]})["burst1"]["expected"]==16
    for phase,count,duration in AutoModV2Workload.WINDOWS:
        window=AutoModV2Workload(phase)
        assert len(window.events)==count and abs(window.duration-duration)<1e-8
        assert all(e.phase==phase for e in window.events)
    probe=AutoModV2Workload("burst1")
    probe_app={"automod_v2_completion_samples":[{"number":0,"dispatcher_to_completion_ms":50,
                "completed_elapsed_ns":12_000_000_000,"history_notification_to_completion_ms":75}]}
    probe_clock=[{"uptime_s":10,"host_sample_before_s":100,"host_monotonic_s":100.02}]
    probe_result=v2_latency(probe,probe_app,{0:100},probe_clock)["burst1"]
    assert probe_result["completed"]==1 and probe_result["expected"]==16
    assert abs(probe_result["wire_to_completion_estimate_p95_ms"]-2010)<1e-6
    result=v2_latency(probe,{"automod_v2_completion_samples":[
        {"number":0,"dispatcher_to_completion_ms":5},
        {"number":1,"dispatcher_to_completion_ms":500},
        {"number":2,"dispatcher_to_completion_ms":31000}]})["burst1"]
    assert result["dispatcher_p50_ms"]==500 and result["dispatcher_p95_ms"]==31000
    assert result["dispatcher_over_30_seconds"]==1 and result["wire_to_completion_estimate_count"]==0
    print("Benchmark parser self-test passed (main and isolated service)")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--self-test", action="store_true")
    parser.add_argument("--output", type=Path, default=Path("benchmark-output"))
    parser.add_argument("--suite", choices=("all", "normal", "peaks", "v2"), default="all")
    parser.add_argument("--v2-phase", choices=tuple(x[0] for x in AutoModV2Workload.WINDOWS))
    parser.add_argument("--rate", type=int)
    parser.add_argument("--events", type=int)
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return
    try:
        custom = args.rate is not None or args.events is not None
        if args.v2_phase and args.suite != "v2":
            raise ValueError("--v2-phase requires --suite v2")
        if custom and args.suite in ("peaks","v2"):
            raise ValueError("Custom load is only available for the normal suite")
        normal = workload("normal", args.rate, args.events)
        peaks = workload("peaks")
    except ValueError as error:
        parser.error(str(error))
    # Explicit safety boundary: no data clearing or adb root on a real phone.
    devices = [line.split()[0] for line in adb("devices").splitlines()[1:] if line.endswith("\tdevice")]
    if len(devices) != 1 or not devices[0].startswith("emulator-") or adb("shell","getprop","ro.kernel.qemu") != "1":
        raise SystemExit("Exactly one disposable Android emulator is required")
    if adb("shell","id","-u") != "0":
        raise SystemExit("Root adbd required for isolated sandbox CPU statistics")
    failures = []
    scenarios = []
    if args.suite not in ("peaks","v2"):
        scenarios += [("custom" if custom else "normal", normal, scripts, background)
                      for scripts in (False, True) for background in (False, True)]
    if not custom and args.suite not in ("normal","v2"):
        scenarios += [("peaks", peaks, scripts, background)
                      for scripts in (False, True) for background in (False, True)]
    if args.suite == "v2":
        scenarios += [("automod-v2", AutoModV2Workload(args.v2_phase), scripts, background)
                      for scripts in (False,True) for background in (False,True)]
    for profile, trace, scripts, background in scenarios:
        try:
            run_scenario(args, trace, profile, scripts, background)
        except Exception as error:
            failures.append(str(error))
            print("Scenario failed:",error,flush=True)
    if failures:
        raise SystemExit("Benchmark failed: " + "; ".join(failures))


if __name__ == "__main__":
    main()
