# Identity Engine — phase 3 validation report

> This file retains historical phase-3 replay and SQLite evidence. It is not a
> current app-level baseline. The IE-01 source audit, schema-v24 GECOS work,
> synthetic marginal-cost measures, and current verification limits are in
> [`docs/tasks/IE-01.md`](tasks/IE-01.md).

## Scope and reproducibility

Baseline code: phase 2 commit e5dee5f520127c7325600a26aae2996017de346b.
CI #1384 and #1385 and reproducibility audit #556 were green.
The private journal itself is not in this repository. Only aggregate
results are recorded here. Run locally:

    python3 tools/identity_replay.py /path/to/private-harvester.jsonl

The tested input contained 463,745,913 bytes, 2,282,742 valid compact JSONL
rows, no malformed JSON and no unresolved user definitions. Time bounds
2026-11-28 09:18:05 UTC to 2026-12-11 12:34:09 UTC (13.136 days, including
disconnect gaps). SHA-256:
2f3e4fd2bd6bdbb24d6a8fb4c34ee82e5afb7ebac90862b61638af7a74d5496a.
The local aggregate script reproduced the counts in a second execution.

This is a snapshot simulation of the phase-2 recognition rules, not a
chronological replay of all Android parser/writer events. It assumes
SimosNap / RFC1459, retains the entire input (less than 30 days), collapses
exact raw tuples and reconstructs NICK edges where possible. Harvester
observations may include cached account/mask fields, while the actual live
parser uses raw observations; WHO/WHOX coverage differs. Old/new ACCOUNT
and CHGHOST edges cannot be reconstructed reliably from the recorded
fields. Forty-four keyless raw tuples are excluded from the component
counts (the actual collector separates their lifetimes).
No known-person ground truth or false-positive rate is available.

## Aggregate results

| Measurement | Count |
| --- | ---: |
| Raw distinct tuples, including reconstructed NICK destinations | 343,385 |
| Keyed nodes | 343,341 |
| Unique keys | 991,189 |
| Key memberships | 1,730,123 |
| Groups from keys alone | 77,035 |
| Distinct undirected NICK links | 20,471 |
| Groups after NICK links | 77,025 |
| Groups with multiple observed authenticated accounts | 402 |
| Distinct normalized authenticated accounts | 8,721 |
| Groups larger than 512 nodes | 4 |
| Groups with more than 4,096 pairwise evidence rows | 448 |
| Keyed nodes in those 448 groups | 44,965 |

Largest groups: 763, 730, 711, 590, 496, 442, 385, 384, 355, 330 nodes.
Multiple accounts are not automatically different people; the graph
remains candidate evidence. The largest key membership count is 727.
The eight agreed criteria remain enabled. No account-conflict veto
or new policy is introduced.

A full traversal of every pair sharing a key would emit up to 1,103,588
evidence rows in one group. Expanding each key once (a representative
star) and each explicit transition once reduces the maximum to 4,034.
No full component exceeds the 4,096 absolute evidence limit under this
representation. Node limits still apply; lower requested limits also
reduce the evidence budget. The six largest components under 512 nodes
were fully returned in a local SQL walk, whereas the old walk truncated
all six. The four larger components remain correctly incomplete.
The change preserves edges as evidence of shared keys, not a permanent
union. It does not assert that every member is the same human.

## Desktop SQLite model

A local SQLite 3.46.1 model used the actual phase-2 DDL, exact key packing,
one tuple node per observed raw tuple, first/last timestamps, and 20,471
NICK links (transition timestamps approximated from tuple observations).
It was bulk-populated, without Android queue throttling or durability
overhead, so neither the write time nor size is a device measurement.
No private rows or database file are committed.

| Structure | Occupied bytes |
| --- | ---: |
| Whole database including indexes | 445,399,040 |
| atoms plus unique index | 190,554,112 |
| recognition_keys plus two indexes | 187,568,128 |
| Old recognition_lookup index | 57,544,704 |
| Narrow replacement index (kind,key_atom) | 39,288,832 |
| Difference in occupied pages | 18,255,872 |

At the observed rate, a linear 30-day projection of the original schema
is approximately 1.02 GB; actual growth is unverified and may be lower
with returning users. A narrower index reduces used pages, not necessarily
the physical size of an existing database; freed pages are reused. The
initial 100–170 MB target for 30 days is not supported by this measurement.
Further compact storage design is a remaining task; do not silently
shorten retention or remove recognition criteria.

Direct SQL lookup, 1,000 deterministic randomly sampled keyed tuples,
all their keys, local desktop database: median 0.161 ms, p95 0.632 ms,
max 3.094 ms, before the index change. These are not Android timings.
The narrower index removes the temporary ORDER BY sort in EXPLAIN QUERY PLAN.
For 100 randomly chosen components, median old/new bounded SQL walks
were 1.675/0.091 ms. This comparison is descriptive only: the new walk
can do more work to return results that were previously truncated.
For the six largest complete components the new local walk took
approximately 32–344 ms. These are worker-only queries.

## Implementation and verification gates

- Representative evidence traversal, regression tests for dense keys and
  explicit incompleteness; schema v3 index migration and migration test.
- Aggregate IDENTITY diagnostic records include queue, deduplication,
  dropped/failed/invalidated/written events, batch count and timings,
  peak queue and database/sidecar size; only when debug logging is enabled.
- New CI and reproducibility results must be checked on the actual phase-3 head.
- Do not connect PVT or AutoMod to candidate evidence yet.
- For a signed Candidate choose the phase-3 branch in the existing manual
  Build TIARCA Candidate workflow; do not create a release or tag.
- Compare on the same handset, comparable network/channels and durations,
  archive disabled vs enabled, preferably at least 24 hours each. Record
  message/event volume and connection gaps, diagnostics, Android PSS
  (adb shell dumpsys meminfo io.tiarca.irc), CPU and batterystats before/after.
  Keep screen activity, charging, Wi-Fi/mobile, debug logging and Lua scripts
  comparable. Check no drops/failures under normal load, bounded queue,
  process restart, archive disable/clear, retention, reset, backup/restore.
- On-device RAM, CPU, battery, exact 30-day size, session continuity and
  false associations remain unverified. Separate general correlation from
  authorization to reuse a private conversation or moderation history.


## Phase 3bis — compact storage experiment

A second local SQLite 3.46.1 experiment used the first 25,000 distinct
valid raw tuples in the accessible journal prefix. The source prefix
contained 149,529 valid JSONL rows, zero malformed lines through the
cutoff, from 2026-11-28 09:18:05 UTC to 2026-11-29 06:50:24 UTC
(21h 32m 19s, including connection gaps). The input was the locally
accessible portion of harvester-simosnap-mmv-20261211-133409-full.jsonl;
it was not assumed to be the entire export.

All three models used the same 25,000 raw tuples, 95,154 distinct
recognition keys and 127,967 key memberships, with original millisecond
timestamps. The experiment is a bulk snapshot model: explicit NICK
transition rows are not populated, and keyless raw tuples are not split
by historical session lifetimes. No actual Android writer, concurrent
load or 30-day observation is simulated. The measured sizes are after
VACUUM so that free pages and allocation differences do not dominate
the comparison.

| Model | SQLite file bytes after VACUUM |
| --- | ---: |
| Phase 3 (v3) | 31,277,056 |
| Numeric tuple/key components and kinds | 19,304,448 |
| Numeric components plus shared node recognition dates (v4) | 15,233,024 |

The compact v4 model is 51.30% smaller than the v3 model on this sample.
Numeric components alone saved 38.28%. The timestamp-sharing invariant
held for every keyed node in the model. The actual code checks it during
migration. No criterion or association was removed. The original
full-sample v3 projection of approximately 975 MB per 30 days, scaled by
this sample's size ratio, gives approximately 475 MB per 30 days.
This is a projection from two differently sized samples, not a measured
30-day file size or an upper bound. Permanent accounts, repeated users,
SQLite page fragmentation and real event ingestion may change growth.

Migration preserves existing IDs and explicit links, original dates and
suppression flags. Reclaimed pages in an already populated database are
reused without an automatic VACUUM; actual physical shrink is not
guaranteed. The implementation and device measurements must be validated
by CI and a signed Candidate before dependent features consume the graph.


## Phase 3bis follow-up — bounded technical history

The schema-v4 code retained authenticated observation nodes indefinitely,
including when their masks and technical recognition keys had expired.
Schema v5 retains a separate normalized account record instead. The live
graph is still reversible; permanent account metadata never reattaches an
expired mask. A synthetic 60-day regression test checks that one account
changing masks daily leaves exactly one account anchor and only the
31 inclusive daily observations in the rolling 30-day window. This test
is an intended verification gate, not a measured Android file size.
The previous approximately 475 MB projection was for v4 and remains an
order-of-magnitude estimate for the technical window; v5 needs a new
size benchmark. Existing file pages freed at cleanup are reusable.
