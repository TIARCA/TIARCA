# AutoMod benchmark v2

This benchmark uses synthetic messages and a disposable emulator. It does not
replay journal text or send moderation commands to a real network. AutoMod is
enabled only on `#bench`; the other two joined channels remain idle. Every
window is an independent test and the app is reset before each scenario.

| Window | Messages | Duration | Rationale |
|---|---:|---:|---|
| normal | 30 | 60 s | Approximate one-minute rate from the Simosnap screenshot's busy hour |
| hour2x | 86 | 60 s | Twice the average rate of the busiest observed 3,600-second window, rounded up |
| burst1 | 16 | 1 s | Twice observed 8 |
| burst5 | 40 | 5 s | Twice observed 20 |
| burst10 | 62 | 10 s | Twice observed 31 |
| burst30 | 150 | 30 s | Twice observed 75 |
| minute | 192 | 60 s | Twice observed 96 |
| sustained | 694 | 300 s | Twice observed 347 |

The reference is the analysis of `#amicizia` Harvester exports covering
28 November–11 December and 15–16 December 2026. The 5 December export was
an exact prefix of the 11 December archive and was not counted twice. The
analysis counted 302,543 message rows (including ACTION and NOTICE) in
1,161,523 channel records; coverage is intermittent, with a gap between
the two archives. No duplicate message source IDs were found within the
analysed archive/epoch/segment. A previous project summary reports a different
aggregate; its discrepancy remains unresolved. The v2 load uses only normal
messages: it does not reproduce the original message texts, users, presence
events, moderation reports, or all possible IRC scenarios.

The 86-message phase is a one-minute probe at the doubled hourly-average rate;
it is not a full-hour endurance run. The screenshot and journals cover
different periods and may use different definitions of a message.

The workflow runs each window with AutoMod on/off, foreground/background,
for 32 independently reset scenarios. It measures process and Lua sandbox CPU,
sampled PSS, stored/delivered message counts, durable inbox counters, and
45 seconds of sampled recovery. No fixed CPU or latency threshold is imposed:
the 30-second peak latency is a design target to assess, not a guarantee or
a reason to hide lost events. Every synthetic message must be observed and
persisted once; with AutoMod on, its completion must also be observed once.

The debug-only instrumentation observer records synthetic message numbers
and callback completion timestamps; it is not enabled in release builds.
Report p50, p95, maximum and counts over 30 s for dispatcher-to-completion.
The fixture also records its own send time and correlates it with the Android
elapsed-realtime completion using midpoint samples of guest uptime and host
monotonic time. `wire_to_completion_estimate_*` includes send, parsing, storage
and dispatch, but is an estimate: `clock_sample_uncertainty_max_ms` reflects
half the adb sampling interval plus uptime resolution, not clock drift or
scheduling distortion. Negative estimates and clock uncertainty must be
inspected rather than clamped. Completion means the script's callback/decision
has completed; it does not establish that an IRC moderation action was sent or
accepted by a server. Timed test observers themselves add CPU and memory cost.

The inbox pending proxy is sampled once per second as the change in
written-minus-committed/discarded/abandoned counters. It is not an authoritative
database queue length and may miss brief peaks or include unrelated inbox work.
The time from the final synthetic send to the last observed completion is an
estimate of decision drain time, not proof that all external action queues are
empty. The existing v1 benchmark remains unchanged and remains necessary for
mixed IRC events, including mass QUIT.

CPU samples are spaced approximately two seconds apart. A one-second burst
cannot have an isolated mean CPU derived from those samples; its reported
overlapping peak and whole measurement window are approximate. Foreground
and background do not run concurrently; compare only matching windows and
repeat runs before attributing small differences to the code.

Run only on a disposable emulator with root adbd:

```sh
python tools/run_android_benchmark.py --suite v2 --v2-phase burst10
```

The new workflow uses one job for each window. Artifacts retain per-scenario
reports and clock samples. The workflow file currently exists only on the
development branch; GitHub's manual Run workflow button requires the file on
the default branch. Re-run a completed run to repeat the same commit.
