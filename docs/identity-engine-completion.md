# TIARCA — Identity Engine completion plan

Approved work started 2026-12-12, baseline `4b4f356` on
`feature/identity-engine-complete`, PR #346. Baseline CI #1437 and
reproducibility #608 passed. Version 0.9.10 (91000) unchanged.
This is the completion checklist, not a claim that the features are finished.

Principles: one authoritative identity engine; no legacy recognizer as a
fallback; no arbitrary threshold that silently stops a feature or loses
useful data. Bound memory by incremental queries, batching, deduplication
and time-based expiration. Safety limits must have explicit behavior and
diagnostics; do not remove isolation or make ambiguous associations.
Prefer minimal changes and keep unrelated functionality intact.
Keep main unchanged until Candidate validation. Do not tag, publish or
advance version. Check live code and CI at every phase boundary.

## 1. History administration
- [ ] Public channel history inventory (including closed channels),
  searchable by name/server, sort by activity/name/count/size, real
  message count/date, estimated payload size, single/multi deletion,
  protection, direct chat menu and live refresh.
- [ ] Independent public retention: 30/60/90/180/365 days or unlimited;
  inactivity based on actual message, not presence events; manual cleanup.
- [ ] Shared storage administration for public/private histories, including
  removed server configurations with retained logs; preserve unrelated
  histories, protected rows and pending message IDs.
- [ ] Replace automatic whole-daily-file quota deletion with selective
  oldest unprotected daily portions of histories; retain configured limits
  and today's rows, explain soft limits when protected data/current-day
  data/SQLite overhead prevent reaching them. Entire conversation removal
  is reserved for explicit manual deletion or the agreed inactivity policy.
- [ ] Release identity pins and local protection references after all
  deletion paths (manual, timed, quota, server removal, clear logs);
  remove empty daily files safely without reusing live message IDs.
- [ ] Preferences/defaults/reset/backup; local protection ownership follows
  retained data, not a backup that does not contain histories.
- [ ] Regression tests for mixed daily databases, multi-day activity,
  protection, quota, offline histories, and UI refresh; CI and reproducibility.

### Phase 1 implementation status (2026-12-12)

Implemented on this branch: public history list/settings and shared UI
with private histories; 30-day public default (independent of private
retention); server console listed separately; selected and inactive
history removal; old unprotected daily slices for both quotas; today's
rows retained under quotas; older empty daily files deleted; account
and protection reconciliation after deletion; maintenance for orphan
server directories; local protection excluded from backups. Earlier
CI #1442 passed before the quota-slice refinement. Regression tests
have been added; final CI, physical handset verification, and
concurrent connection/offline maintenance validation are still required.
Do not mark the phase finished solely on compilation.

## 2. Identity Engine integration
- [ ] Recover initially unresolved private messages only when subsequent
  live evidence authorizes association; never use a reused nickname alone.
- [ ] Reconnect PVT routing independent of optional passive collection.
- [ ] Refresh observed timestamps for direct PVT/AutoMod usage without
  redundant rows; ensure maintenance even without fresh observations.
- [ ] Recover historical avatars from verified message identity; no avatar
  inheritance by nickname reuse; keep 16/8 MiB RAM caches.
- [ ] Investigate duplicate visible channel users separately from archive.
- [ ] Replace PVT 64-node and engine 512-node/4096-edge functional
  truncation with incremental authoritative queries. Preserve ambiguity
  and suppressed evidence; paginate presentation, not recognition.
- [ ] Review the existing seven-daily-file reply-original lookup limit;
  use actual retained history rather than a fixed horizon.
- [ ] Review retained 32 aliases/16 keys per criterion; avoid loss of
  needed strong PVT evidence; review 4096-event collector queue/drop path.
- [ ] Test cross-nick, restart, account changes, suppression, expired data,
  passive disabled and crowded channels.

### IE-01 extension — passive real name

Schema v24 stores GECOS as shared dictionary atoms plus independent
`identity_real_names(identity_id, real_name, first_seen, last_seen)` rows.
Acquisition uses the real-name fields already returned by extended JOIN,
WHO, WHOX, and WHOIS; WHOX asks for `r` in the same request. The value is not
a recognition key or a PVT owner signal. Retention and quotas prune
unpinned associations and atom cleanup removes unreferenced strings. Android
test execution and real-server field-order validation are tracked in
[`docs/tasks/IE-01.md`](tasks/IE-01.md).

### Phase 2 implementation status (2026-12-12)

CI #1449/#1451 and reproducibility #620/#622 passed on the earlier
integration changes: PVT reconnect and isolated-session recovery,
historical account/avatar evidence, unique channel UUID roster, complete
PVT strong-evidence projection and paginated archive consultation,
without fixed 32-alias/16-key truncation of PVT-pinned evidence.
CI #1453 passed the writer burst/retry and SQLite compaction tests.

Additional changes: no fixed shared-roster membership or live-session
hint count, routing hints released when PVT tabs close, reply-original
lookup across retained daily files, and refresh of exact observations
during AutoMod even with passive collection disabled. New regression
tests cover the former count boundaries and ten retained daily files.
These additional changes require CI, reproducibility and real Android
validation; the complete AutoMod migration below is still open.

## 3. AutoMod
- [ ] No complete loss of moderation above 64 nodes or incomplete identity
  graph; verify current sender without inheriting unverified infractions.
- [ ] Move observation/sample and infraction storage to Java/SQLite with
  Lua rules retained; one native identity graph; preserve rule behavior.
  Infraction persistence: Java SQLite row storage with atomic settings/statistics commits, event-scoped highest-level projection, 24-hour expiry and one-time native row import. Full verified component infraction lookup now runs on the host, in SQL batches without a node ceiling. B2/C sample storage now uses timestamped SQLite rows and a two-pass classification/aggregation callback; full verified component, no 128-identity or 16-row ceiling, no slow-engine heap suspension. A/B1 watchdog state now persists per verified component/channel with conservative split/merge invalidation, time expiry, atomic commits and no global detector group ceiling. Five A references and six B groups are unchanged rule semantics. The alias-label cache remains bounded and presentation-only. Review remaining per-rule bounds, queue, statistics, and full load validation.
- [ ] Review 1024 groups, 128 B2/C sampled identities, 16 observations,
  1400/1200 KiB heap suspension, Lua 32-event input queue and 20 x 8192
  byte infraction shards; no silent loss of actionable events or blocked
  sanctions due to full storage. Review additional limits in A/B1/B2/C.
- [ ] Preserve isolation, watchdog/safety, authorization, whitelist,
  credits, statistics and escalation semantics; explicitly report gaps.
- [ ] Remove obsolete recognition/infraction data; installed script must
  be updated in place for Candidate, not silently replaced.
- [ ] Regression and realistic burst/long-window load tests.

## 4. Kill / Espelli
- [ ] Verify remaining SimosNap cloak case ending 37.IP, all supported
  host shapes and ban scope; avoid unnecessary broad bans.
- [ ] Test command routing and observed target evidence.
- [ ] Native confirmation for manual Kill/Espelli: edit and select generated commands, reset, cancel, recheck operator consent and target continuity before sending. No AutoMod confirmation.

The short SimosNap cloak with one suffix label before .IP now follows
the same reduction as longer cloaks: e.g. *.37.IP, *.100.37.IP or
*.npn.100.37.IP. The existing permission gates, 6-hour host restrictions,
RealMask realname matching and permanent nickname/account bans are
unchanged. Tests cover both Kill and Espelli; live server behavior
requires Candidate verification.

## 5. Cleanup and storage
- [ ] Full repository/runtime audit of old schemas, code, references and
  documentation; one implementation, cleanup-only legacy references.
- [ ] Verify lifecycles of account anchors, node pins, protections,
  orphan atoms, Lua state and retained files; account anchors without PVT
  follow ordinary retention; PVT-owned anchors remain while needed.
- [ ] Automatic SQLite compaction on a worker only when free pages are
  **more than 25%** of total and **at least 10 MiB** recoverable;
  check free disk, avoid concurrent writes, defer safely if needed.
  Implemented shared compaction policy for identity and chat DBs;
  threshold tests and real SQLite manual-VACUUM test passed #1453.
  Quota deletion counts occupied pages instead of deleting useful history
  to remove reusable pages. Additional free-disk guard requires final CI.
- [ ] Measure current schema at 7/14/30/60/90 days with comparable input;
  distinguish live data, reusable pages and physical file bytes.
- [ ] Update final architecture and user-facing docs; historical
  experiments clearly labelled, not current measurements.

## 6. Validation and merge
- [ ] Feature/regression tests, realistic thousands-user stress and
  multi-day replay; verify resource use, retention, reset, backup/restore.
- [ ] CI and reproducibility on final HEAD.
- [ ] Signed Candidate; update installed AutoMod V4 in place.
- [ ] Real Android tests including away auto/manual reconnect,
  correct PVT destination, horizontal close controls, identities, public
  and private history administration, avatars, Kill/Espelli, AutoMod.
- [ ] Merge to main only after validation; no version bump/release.
