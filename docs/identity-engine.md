# TIARCA Identity Engine — development history

## Stable logical IRC network namespace (IEv2.1)

IEv2.1 scopes the existing IEv2 recognition graph by the IRC `NETWORK`
parameter from numeric 005. The exact server value is normalized with
`Locale.ROOT`; endpoint address, port, TLS and failover order never create a
logical network namespace. The existing offline `network_catalog.json` carries
the measured `NETWORK` values for catalog profiles. A learned 005 value is
saved in the server profile and is included by the existing Server IRC backup
serializer.

If 005 is absent, resolution uses a saved profile association, then the catalog
entry, and finally an explicit user choice. Until the network is resolved,
normal IRC use continues while identity writes remain disabled. PVT rows use
session-only owners; a confirmed nickname transition keeps the same volatile
owner, and a later resolved identity can adopt those rows. This never writes a
temporary endpoint namespace or grants a recycled nickname access to another
session. A mismatch between reported and saved `NETWORK` is surfaced and pauses
IEv2 writes until the user reviews the server setting.

Existing endpoint-scoped archives cannot be safely joined by nickname or by
endpoint similarity. IEv2.1 marks its native export format distinctly and
rejects endpoint-scoped IEv2 exports. The one-time startup cutover clears the
old identity archive and only the incompatible PVT streams/owner protections;
public channel streams, server profiles and UUIDs, credentials, general
preferences, Lua/AutoMod configuration, and Harvester settings are retained.
The no-backup marker makes this reset recoverable and prevents repetition.

## Current normative identity contract (2026-12-15)

Manual exclusions (schema 21): the parameter selector excludes exact
observed nickname, ident, host, account, provider or IP1/IP2 values on the
selected technical node. It preserves the raw observation and message
owners. Individual key exclusions and parameter exclusions remain
independent; reobserving a blocked value does not enable new key
combinations using it. Other unsuppressed OR paths can still connect the
same observations. PVT inventory groups use the same component projection.

Lua delivery uses one private SQLite FIFO per installed script and one active
callback ticket per script, with a second private spool for failed primary
inserts. Storage-approved public observations from ordinary scripts recover
after host death or transport change; persisted source/approval keys, network
scope and current subscriptions are checked again. Recovered observations
may update storage and journal, but never execute old IRC or UI effects.
AutoMod native anchors and numeric authorization IDs come from the live
authoritative registry; no separate membership map or reconstructed tokens.
Session-only payloads (including commands, PVT and scripts without storage
consent) are encrypted with an ephemeral process key. A journal append plan
is recorded before the atomic script storage receipt and completed
idempotently before retiring the row. Transient state and live effects
are not replayed after host death. Read failures in the earlier primary
spool block dispatch rather than overtaking it. Backpressure limits Lua
admission and active callbacks; if neither database can write, background
producers wait and control requests can report refusal. Data not committed
before total storage failure/process death cannot be guaranteed. Android
resource and manual tests belong to final validation.

Within the same network, logical identity is the transitive closure of
**C1 OR C2 OR C3 OR C4 OR C5 OR C6 OR C7 OR C8**. A single valid,
unsuppressed criterion is sufficient; a failed criterion, a different
authenticated account or simultaneous sessions never veto another valid match.

1. Same authenticated account (IRC CASEMAPPING).
2. Server-observed NICK continuity.
3. Same non-generic nickname AND significant ident.
4. Same non-generic nickname AND SimosNap provider suffix.
5. Same non-generic nickname AND (IP1 OR IP2).
6. Same complete non-generic host AND significant ident.
7. Same significant ident AND SimosNap provider suffix.
8. Same significant ident AND (IP1 OR IP2).

IP1/IP2 use respectively one/two trailing labels for short cloaks and
two/three for long cloaks (at least five before .IP); label count separates
formats. These are cloak comparisons, not decoded IP prefixes.
A significant ident has at least five characters and is not one of
guest, webirc, android, user, ident, unknown, anonymous, irccloud, mibbit.
Nickname/account matching uses negotiated CASEMAPPING; ident/host use
case-insensitive comparison. Generic nick/host exclusions remain in
IdentityRecognition. ACCOUNT and CHGHOST are explicit live continuity
events, not new heuristic criteria.

All consumers must use the same component, including PVT, AutoMod and
identity search. A component is a logical equivalence class, not a physical
database merge. Existing message IDs and account/node owners are preserved;
PVT projects all reachable owners, including account anchors. Missing or
expired evidence, suppressed edges and incomplete observations are not
positive matches. Nickname alone never suffices. Technical nodes may still
be distinct, and unresolved raw observations remain separate until resolved.
Storage retention and live command authorization are separate concerns.
For technical-node owners with actual retained PVTs, every recorded
criterion and transition between pinned nodes is retained under the same
policy, including provider and IP suffix evidence. Suppression still applies.
Unreferenced nodes expire normally; the last stored reference releases
the pin. This retention applies to the shared graph, not just the PVT view.
Account-owned histories also retain nodes with unsuppressed account keys
while a real account pin exists. Cross-account provider/ident/IP bridges
therefore survive expiry when both endpoints have retained history.
This may retain more technical evidence on disk; deleting the last
history pin restores ordinary expiry. No irreversible component merge.
When multiple exact-mask account observations exist, an account-less
sample with valid recognition keys is recorded as a neutral technical
node, not assigned to a guessed account. Its OR component is visible
to all consumers. Account-less samples with no valid keys remain
unassigned. Previously stored unassigned observations retain their
original dates and expiry; they are not silently attributed to accounts.
Whole-history deletion/maintenance uses aggregate inventories; only
quota deletion builds daily snapshots. Temporary-session lookups are
batched without limiting the number of related histories.

## Shared persistence and Lua scheduling (2026-12-15)

Ordinary Lua events now reserve raw work without the former 32-event
admission cutoff. A per-script FIFO serializes activation across networks;
at most 32 ordinary tickets materialize concurrently. AutoMod disk ranges
and Harvester retain independent ordering. The pending ordinary queue is
in host memory, not crash-durable; transport/policy invalidation still
cancels stale work. Queue growth and on-device resource consumption need
stress testing. AutoMod inbox write-failure recovery and parameter-level
exclusion remain open.
This contract supersedes conflicting statements in the historical phases below.

> Current branch: schema v24. The v22 upgrade removes the detailed NICK/ACCOUNT session-event table while preserving aliases, recognition keys, identity links, account anchors and private-history owners. Schema v24 adds deduplicated GECOS atoms and per-node real-name associations with monotonic first/last timestamps; GECOS never participates in recognition or ownership. Existing v22 and v23 archives migrate without changing identity IDs, and maintenance applies retention, quota and PVT pins to the new associations. The sections below document historical phases, not the current storage contract. Current technical observations are stored in `observed_nodes`, with independently dated aliases, recognition keys and explicit transitions. The old phase-1 recording API, duplicate `masks`/`accounts` tables, exact-case anchors without a trusted CASEMAPPING and `private_query_accounts` are removed. PVTs use the central engine's owner namespace in `tiarca_private_history_v2`; old nickname/channel message tables are reset once (daily schema v3). Valid account anchors and existing current owner IDs survive the v14/v15 upgrades. In v16, account anchors follow the configured 7/14/30-day identity retention unless referenced by an actual private-history owner (direct account ID or retained verified node evidence). Existing Candidate archives first reconcile stored private owners across configured and retained log directories before expiring old accounts. Failed inventories postpone account expiry rather than detach histories; deleting the last referencing PVT releases the retention pin. No change to PVT history retention itself. A bounded, separate in-memory LRU cache holds small (16 MiB) and large (8 MiB) SimosNap avatars with a 24-hour refresh-on-access interval. No persistent avatar files are created.

**Passive GECOS collection (IE-01 extension):** extended JOIN, standard WHO,
WHOX and completed live WHOIS replies carry real name from their raw server
fields into the shared writer. WHOX field masks request the existing `r`
field in the same WHO command, with the parser's field order matching the
request. Values are preserved exactly after the existing 256-byte UTF-8 and
control-character checks. `identity_real_names` associates an atom with an
observed node and stores `first_seen`/`last_seen`; duplicate observations
update the row with `min`/`max`. Shared GECOS strings reuse `atoms` entries.
The association table is excluded from all recognition-key and PVT-owner
queries; node deletion cascades it, retention and size pruning honor real PVT
pins, and orphan real-name atoms are collected by existing atom cleanup.

**Current integration (2026-12-12):** v17 persists only verified links
from temporary PVT sessions to actual owners. Historical messages retain
observed accounts; rows without an observed account use an initial avatar. PVT strong-evidence projection and the paginated
archive browser are no longer truncated at 64 or 512 nodes. Live shared
rosters and session hints follow membership/transport lifetimes, not a
fixed user count. The passive writer admits distinct observations without
the former 4096-event drop threshold and retries transient SQLite write
failures in order (the queue is still process-local). Transactions remain
batched. AutoMod refreshes the exact live alias/account; its detector
samples and infraction shards still require the native migration.
Automatic worker-side VACUUM runs only with >25% free pages, at least
10 MiB recoverable and enough temporary disk space. Quota enforcement
distinguishes occupied pages from reusable free pages. The dated
historical experiments below are not current performance measurements.

Current AutoMod contract: only central native node components authorize detector grouping and escalation. Explicit live AutoMod observations can be recorded even when optional passive collection is disabled. The Lua fallback graph, shadow bridge and legacy escalation adoption are removed; maintenance deletes obsolete links and non-native escalation rows while preserving valid native sanctions, configuration and statistics. The existing user-imported script must be updated in place. The sections below are historical.

## Phase 1 (historical)

Phase 1 introduced storage infrastructure only; phase 2 below adds passive collection.
Neither phase changes PVT, MONITOR, Harvester or AutoMod behavior. The archive is opt-in (default
off); the Storage settings row controls collection.
The next phase will supply trusted network keys, IRC case mapping, observation sources,
continuity and the agreed matching rules. No nick/host/account match or graph union is
performed here. IDs are local to the lifetime of the archive; deleting it invalidates
all IDs, and no existing feature currently stores references to them.

* One SQLite database in the app-private no-backup directory; no network calls,
  no new permissions, dependencies or message contents. Raw masks are interned as
  integer references to deduplicated strings. Observed tuples are exact, and
  first/last timestamps are updated independently of other tuples.
* Network key is supplied by the future caller (not a display name). Account
  candidates are scoped by network, and multiple candidates are retained.
  Unknown account and explicit logout are distinct. Account evidence is retained
  without ordinary expiry; technical observations expire individually after 30
  days by default (7/14/30 configurable). Account links do not prove personal
  identity. No stale account is inferred from a nickname.
* Worker-only synchronous storage API, serialized transactions up to 512 observations,
  read cache of at most 4,096 complete raw-mask snapshots and an estimated 2 MiB
  payload budget, with pagination for large identities. These are limits, not
  measured Android heap usage. SQLite reuses freed pages; physical shrink and
  performance/size measurements belong to phase 3.
* Maintenance on application start and after write batches (at most once per day),
  and when retention is changed. Clearing the archive is separate from clearing
  conversations or moderation. Disabling collection does not immediately delete
  existing records; maintenance still expires ordinary observations.
* Current selective TIARCA backups can include the complete IEv2 archive as an
  explicit category. A general restore that omits that category leaves the
  local archive and UUID unchanged. An explicit archive import validates the
  incoming UUID and every retained/imported PVT owner before atomically
  replacing IEv2; it never converts or reintroduces the retired identity graph.
  Android Auto Backup/device transfer excludes local recovery markers; use the
  explicit TIARCA archive for identity portability. See
  docs/backup/RESTORE_POLICY.md for current merge and recovery behavior.
* The eight matching criteria, cloak interpretation, reversible indirect evidence,
  live event ingestion and integration are deliberately deferred. No release
  version changes. Phase 1 must pass both distribution CI variants before phase 2.

## Phase 2 — passive recognition and reversible evidence

The archive remains disabled by default; enabling it now enables passive collection.
PVT, MONITOR and Lua consumers are unchanged. Only the local archive receives these
observations, not Lua or a remote service. A tuple node is an observation anchor, NOT
a person or a resolved identity. The graph exposes direct candidates and a bounded
transitive component with explicit evidence and a completeness flag. Neither result
is authorization to merge a PVT or transfer an infraction. Phase 3 must measure
ambiguities and component sizes before consumers are connected.

* Account, observed NICK, nick+ident, nick+provider, nick+IP cloak suffix,
  host+ident, ident+provider, ident+IP cloak suffix. ACCOUNT and CHGHOST are
  explicit server-observed continuity, not independent weak matching keys.
  Different accounts and simultaneous sessions are not automatic vetoes.
* Keep the existing AutoMod generic ident/nick/host filters, but no host-only,
  nick-only, ident-only, provider-only or IP-only matches. Account keys are permanent;
  other keys and explicit continuity edges expire individually after the selected
  retention interval. IRC CASEMAPPING is applied to nickname/account keys.
* SimosNap provider extraction follows the previous AutoMod heuristic. IP1/IP2
  compare the last one/two labels before .IP for shorter cloaks, and the last
  two/three labels for long cloaks (at least five labels before .IP). Total label
  count remains part of the key. Schema 20 removes obsolete broad long-cloak
  IP1 keys and migrates old long-cloak IP2 keys to new IP1, preserving dates and
  blocks. New IP2 keys are generated on subsequent observation; raw masks and
  other criteria remain unchanged.
  These are cloak equality heuristics, not decoded IPs or verified CIDR/provider.
  See https://www.unrealircd.org/docs/Cloaking; SimosNap-specific mapping is unverified.
* The official irc.simosnap.com and legacy .org endpoint share a scope; other endpoints
  are conservatively isolated by actual hostname and port, not display name.
  Mapping other servers of the same network remains future work.
* Keyed raw tuples are deduplicated within the retention window; unkeyed tuples are
  isolated by observed nickname lifetime/transport (JOIN, PART, QUIT and NICK reset
  that lifetime conservatively). No raw tuple alone is a match rule. Candidate edges are
  derived from currently valid keys or explicit transitions. No physical merge.
  Suppression of one key membership/transition is reversible; alternate graph paths
  may still connect nodes. Limits expose incomplete results instead of selecting
  an arbitrary candidate. Sgamanick UI and final ambiguity policy remain later phases.
* Passive observations from parsed live IRC prefixes, extended JOIN, account-tag,
  NICK/ACCOUNT/CHGHOST, standard WHO/WHOIS and validated WHOX. Account-only
  replies never inherit a historical cached mask. Batch playback and timestamps
  more than five minutes away are excluded from the central parser; untagged replay
  cannot be distinguished.
* One serial background writer, 200 ms coalescing, at most 4096 queued events, batches up to 128
  (archive supports 512), per-tuple 60-second dedup refresh, bounded 4096-key
  recent cache. Queue saturation and failed writes are logged without identity data.
  Disable/clear invalidates pending writes. Timing is approximate by up to the
  refresh interval; resource costs are not measured yet.
* Database schema v2 adds key/transition indexes without deleting v1 raw records.
  Existing phase-1 observations are not retroactively matched because no live
  collector existed then. No new dependencies/permissions or version changes.


## Phase 3 — graph validation and representative evidence

The phase-2 graph walk enumerated every ordered pair sharing a key. This
exhausted the evidence budget even for components well below 512 nodes.
The walk now expands each active key once, retaining its membership evidence
as a representative star, and visits each explicit transition once.
It preserves connectivity and per-membership suppression, but does not
enumerate every redundant pair. Direct lookup remains unchanged. Results
that exceed the node/evidence cap are still marked incomplete.
A dense synthetic account component and a node-limit regression test cover
this behavior. See the separate phase-3 validation report for aggregate
journal measurements and unresolved resource limits.

Schema v3 narrows the recognition lookup index to (kind,key_atom). SQLite's
WITHOUT ROWID secondary index already contains identity_id, allowing the
candidate order without a temporary sort. Migration from v1 and v2 retains
existing observations; index rebuild does not immediately shrink an existing
file, whose freed pages remain reusable.

When debug logging is enabled, the background writer emits at most one
aggregate IDENTITY record per five minutes of active collection (also the
first batch). It contains process-lifetime offered, accepted, deduplicated,
dropped, invalidated, written and failed event counters, queue high-water mark,
batch timings and database/sidecar bytes. No raw nickname, host, account,
network label or message body is logged. This is diagnostic instrumentation,
not an Android battery or RAM measurement.


## Phase 3bis — compact, lossless archive storage (schema v4)

The matching rules and retention periods are unchanged. Raw tuple fields and
recognition-key components are stored as numeric references to the existing
atom dictionary; full packed strings are no longer duplicated on disk.
Recognition kinds and IRC case mappings have explicit stable integer codes.
Public evidence still returns exactly the previous packed key representation.
No hashes, approximate matching, lossy compression or reduced timestamp
precision are introduced.

All recognition keys of a single exact observation node are generated and
updated together. Their first/last timestamp pair is therefore stored once in
recognition_dates. Different raw tuples/nodes keep independent dates even
when they belong to the same correlated component. Account keys retain
their ordinary non-expiring behavior; technical memberships are pruned on
their own node dates. Key suppression remains per membership.

SQLiteOpenHelper migrates v1, v2 and v3 archives transactionally, retaining
raw masks, identity IDs, account records, explicit transitions, timestamp
precision and blocked flags. Migration checks that legacy key dates agree
within each exact tuple node, and verifies copied row counts; inconsistent
data causes rollback, not a silent destructive rewrite. Legacy packed
values are decoded in bounded pages. Migrating a large existing file may
temporarily require substantial free disk space. Freed SQLite pages are
reused; the file is not automatically VACUUMed. New archives use the compact
schema from creation.

See the phase-3 validation report for the measured comparison of the
desktop SQLite models. Actual Android size, migration time, peak temporary
space and runtime remain unverified until Candidate/device tests.


## Phase 3bis follow-up — permanent account anchors (schema v5)

Schema v4 retained one permanent account membership, recognition-date row
and identity node per distinct authenticated mask. This could grow forever
even for the same account. Schema v5 separates permanent account metadata
from the 7/14/30-day technical graph:

* One stable `account_anchors` row per network, trusted CASEMAPPING and
  normalized authenticated account, with first/last observation times.
  The raw phase-1 API has no trusted CASEMAPPING, so its legacy exact-case
  records remain in a separate scope. No guessed cross-mapping links.
* All live node memberships (including ACCOUNT), raw account records and
  recognition dates expire with their own technical observation. Expired
  nodes are deleted when no remaining evidence requires them. The account
  anchor and its dictionary string remain; old nick/ident/host values do
  not survive solely because the account authenticated.
* `findAccountAnchor` and `readAccountAnchor` use a separate ID namespace.
  Direct `Candidates.accountAnchor` is account metadata, not a graph node,
  not a match to a person and not a way to bypass suppressed edges.
  `findAccount` now returns only non-expired raw node memberships.
  Existing live graph criteria and per-node suppression are unchanged.
  Expired technical node IDs are deliberately not aliases of account IDs.
  Future PVT/moderation integrations must use the appropriate ID type.
* Transactional migration from v1-v4 groups existing observations into
  account anchors (min first_seen/max last_seen); existing technical nodes,
  explicit links and blocked flags remain until their ordinary expiration.
  Legacy records without mapping metadata keep exact-case scope. Reset,
  restore and explicit archive deletion clear both stores together.
* Regression tests cover 60 days of rotating masks with one persistent
  account, distinct networks and case mappings, suppression, v4 migration,
  earlier migrations and legacy raw accounts. Disk pages are reused, not
  automatically VACUUMed. Permanent growth now depends on newly observed
  accounts/scopes rather than expired masks; physical file size, migration
  and performance on Android are not measured by these tests.

This supersedes earlier statements that each account-bearing observation
node itself remains permanent. No PVT or AutoMod consumer is connected yet.


## Phase 4 — Sgamanick native archive browser

The nickname context menu opens Sgamanick next to WHOIS, and the WHOIS
panel also includes a local archive action, scoped to the same actual
endpoint/network as the collector. Storage settings → Identity archive
→ Sgamanick opens the offline browser across all stored networks. Collection
can be disabled without losing access to existing, non-expired records.
No new IRC requests are issued, and the browser does not open private
conversations, modify AutoMod or identify a currently connected user.

- Exact-field discovery by nickname, ident, host or authenticated account.
  Nick and account use the stored tuple CASEMAPPING where available; legacy
  raw searches and ident/host use ASCII case-insensitive comparison.
  Permanent legacy account records retain exact spelling.
- Results are separate observations, with network, raw mask, account and
  first/last dates. Permanent account anchors appear separately on account
  searches, with their own ID namespace. No nickname-only identity merge.
- Explicit search, 50 observations and 50 account anchors per page. Expired
  technical observations are filtered even before physical pruning.
  No new large search indexes or schema changes; explicit local scans
  use existing tables on a worker. Actual Android latency is unverified.
- Inspect an observation's raw masks, related graph and active/excluded
  key memberships or explicit transitions. The graph initially displays
  up to 128 nodes, expandable to 512, and explicitly reports incomplete
  results. A nickname summary lists observed spellings and representative path evidence
includes the source node and key; paths may be indirect. Cloak suffixes
  are not decoded IP addresses. Search pages are live snapshots, not a
  frozen cursor across edits/collection.
- Tap an evidence row to confirm exclusion or restoration. The operation
  affects only that exact membership or transition; alternate paths may
  still connect the nodes. Exclusion expires with the underlying technical
  evidence. A generation and previous-state check reject stale edits
  after clear/restore or another edit. No account-anchor or history fusion.
- UI uses themed native dialog widgets, English and Italian translations
  (other locales fall back to English). All SQLite reads/writes execute on
  a worker; closed/stale dialog callbacks are ignored.
- Tests cover search scope, CASEMAPPING, exact matching, pagination,
  expiry, account anchors, reversible exclusions, stale edit prevention
  and no database creation on empty archive searches. Device testing of
  layout/theme/accessibility, large-archive search latency and navigation
  remains necessary. PVT and AutoMod integrations remain later phases.


## Phase 5 — scoped private-query account continuity (schema v6)

The archive's stable account anchor is distinct from a chat-history nickname.
A small `private_query_accounts` table associates a particular private
history (server configuration UUID, actual network, CASEMAPPING, folded nick)
with an authenticated account anchor. It stores first/last observation times
and a sticky conflict flag. It is not a new account/host recognition criterion.
An archive reset/restore/deletion clears this derived association with the
archive; private message storage itself is unchanged by archive deletion.
Migration v1–v5 creates the table without guessing ownership from old masks.

With collection enabled, a live incoming PVT with an account tag can establish
a binding for a new history. Without an account tag, one WHOIS per observed
mask/session may verify the exact sender mask and account. Batch playback and
old server-time are excluded; untagged replay is not distinguishable in all
cases. The unused-history check is queued before the incoming message is
stored. Existing unbound nick-based histories are not automatically assigned
to a current account. A conflicting authenticated account blocks automatic moves rather than silently
replacing the stored account. Conflict resolution UI is not provided yet.

On reconnect, the existing SimosNap WHOX path uses request-local observations
for open, persistently bound private tabs. The candidate must be unique among
the scanned joined channels and among old tabs, not already open, and confirmed
by a new WHOIS with the same account and mask. The old nick must receive numeric
401 (not a timeout or transport failure). Transport, archive generation,
scope, current peer identity and binding are checked again before and during
a move. This is not a claim of global nickname uniqueness on the network.
The other technical recognition rules remain available to Sgamanick, but do
not independently authorize a private history move.

Actual live NICK continuity uses the existing nick event plus the observed
peer account (or a new history observed in this session with matching mask).
A reused old nickname receiving a new PVT stops being an alias of the renamed
tab. With the archive disabled, legacy behavior remains; reconnect no longer
treats arbitrary WHOIS errors as nickname absence.

The guarded move runs on the serialized daily message-storage executor:
preflight all files; if any destination history table exists, leave both
histories separate. Otherwise rename source tables without merging or changing
row IDs. Ordinary failures or stale guards roll back completed table moves.
The visible tab and scoped binding change only after storage reports success.
Separate daily SQLite files and the identity archive are not one crash-atomic
transaction. Abrupt process death during a move and nick reuse in the legacy
nick-keyed message store remain limitations; this is not a complete replacement
of the chat storage model. Existing conflicting/ambiguous PVTs stay separate.
No new PVT consumer is enabled if archive collection is off.

New tests cover migration without backfill, durable scoped bindings, conflict,
generation, exact account matching, clone/destination ambiguity, storage
no-merge and stale guard rollback, and WHOX request-local observations.
Device verification of incoming messages, NICK chains, reconnect after process
death, alias reuse and large daily-history scans remains required. Per user
instruction, the signed Candidate is deferred until the end of phase 6.


## Phase 6a — read-only AutoMod shadow bridge (preparatory stage)

The existing V4 Lua graph and sanctions remain authoritative while we compare
native and legacy recognition. No escalation history is migrated in this
stage and no native ID becomes a moderation key. A live ordinary channel
message can carry optional `e.sender.archive_identity` for AutoMod V4 only,
with the existing user-info permission, identity-v2 opt-in and archive opt-in.
Scope/CASEMAPPING and archive generation are captured from the actual message
callback; the coordinator samples at most one lookup per two seconds. The
lookup is read-only, exact observation anchor followed by the reversible
native graph (64-node cap); it never synthesizes edges. Because the collector
is asynchronous, missing observations are normal and are reported separately.
Unkeyed observations are not guessed from a nickname/host; they are missing.

Wire format: `status|generation|node|account|node,node,...`. IDs are decimal
strings, not Lua floating-point numbers; account anchors and technical nodes
have different namespaces. Only complete results contain IDs. No IDs should
be persisted by a script across archive clear or restore. Missing/incomplete
results do not change legacy behavior. `/lua mod identita` reports process/VM
sample counters and possible disagreements against the most recent 64
comparisons, without logging nicknames, hosts, accounts or IDs. Differences
can reflect root changes, graph expiry, asynchronous observations, sampling
or genuine matching differences; counters overlap and are not percentages
or proof that a sanction should be transferred. Reset clears comparison state
without touching the native archive. No new preferences or backup contents.

This preparatory stage deliberately does not implement the final reversible
escalation binding/migration or remove the Lua graph. Permanent account IDs
cannot stand in for expiring observation nodes, and a graph component cannot
be assigned a permanent canonical ID without a split/reconciliation policy.
Migration must preserve timestamps, escalation levels, server scope, resets
and previously suppressed links; never import a host-only legacy association
as approved evidence. Device measurements and regression tests remain needed
before activation. No Candidate or release at this stage.


## Phase 6b — native AutoMod recognition and reversible escalation anchors (schema v7)

When the identity archive is enabled, the existing AutoMod V4 consumer receives
native evidence on every eligible live ordinary message instead of the sampled
6a shadow payload. The coordinator resolves the exact observed sender in the
actual endpoint/mapping scope, then reads its bounded component (64 nodes).
If the asynchronous collector has not yet committed a keyed live observation,
the worker records that exact sample first; raw tuples remain deduplicated.
No IRC requests or new permissions. Unknown/unkeyed/oversized/incomplete evidence
abstains rather than falling back to host-only recognition. Old APKs and disabled
archives retain the legacy path for compatibility. Update the installed V4
script in place (same script ID) to activate native behavior on the new APK.

All four detectors consume a bounded volatile watchdog group using the native
component. The old Lua recognition rules and persistent graph links are not
used in native mode. A single growing component may retain its samples; a split
or multiple previously sampled groups joining resets volatile samples rather
than contaminating them. Manual exclusion/restoration or retention changes
invalidate queued evidence and reset volatile native state on the next message.
Ordinary expiry is recognized on subsequent component lookup. A lost/incomplete
lookup abstains; this may reduce recall. The legacy fallback is still present
in source for disabled archives and older APKs. The existing per-engine sample
and action budgets, thresholds, permissions and durations are unchanged.

A small v7 metadata table provides a durable random archive namespace. Native
escalation rows use server UUID, archive namespace and actual observation ID
in the existing twenty Lua history shards, never a permanent component root.
Each decision considers only current component members, choosing maximum fresh
level (latest timestamp on ties), and records a new actual sanction only on the
sender's own observation. Suppression cannot retroactively undo a sanction
already applied but stops future transfer of the other node's stored history.
The 24h escalation expiry and 10s level-five cooldown are preserved, as is the
reset epoch. Existing Lua storage quotas and transactional commit-before-action
policy remain; no new storage keys or duplicated persistent native graph.

Legacy escalation is adopted lazily at the next actual live sanction: an exact
current authenticated account or distinctive host+ident root must have an active
unblocked native key, matching server UUID and no conflicting legacy primary
or redirect. Old alias links are never imported as evidence; ambiguous, host-only,
and unmatched old rows stay untouched until their original expiry. Original
levels/timestamps are read without renewal until an actual new sanction; then
the adopted row is removed in the same Lua storage transaction as the new row.
The old format did not record actual endpoint or originating observation, so
historical provenance of even exact roots cannot be independently established.
This is a conservative migration, not a guarantee of transferring every previous
infraction. Backups preserve Lua history but not the local native archive;
restoring settings into a new archive or clearing it isolates old native IDs,
which remain inert until expiry. Disabling native collection uses the legacy
history only; re-enabling the same archive reuses its native rows. Clear does
not delete chats or Lua settings. No new preference or release version.

Revisions are checked before accepting callback effects, before the storage
transaction and before delivering actions. An edit between a completed Lua
storage transaction and action delivery can leave a recorded escalation with
no sanction delivered; cross-store/IRC atomicity is not guaranteed. Native
queries are bounded but per-message database work, RAM, queue losses, retention
behavior and real-device performance must be measured with the final Candidate.
Tests cover native component growth/split, scope, archive namespace persistence,
legacy adoption, reset and B2/C shared escalation. Host JNI tests inject
synthetic native components; they are not end-to-end IRC/device verification.

The phase-6b stress follow-up removes the superseded Lua shadow comparison and reduces transient statistics allocations (exact wire-size accounting, prefix offsets and one final serialization). A full pending statistics queue retries instead of dropping all subsequent entries until a timer. No heap/CPU limit or stress assertion is relaxed.

When VM heap pressure reaches 1450 KiB, AutoMod can evict older volatile quiet groups down to a target of 720 (512 above 1700 KiB). Groups with any watchdog, conversation, slow-engine or cooldown state are protected from this pressure sweep. The existing hard group and heap limits remain unchanged. This may discard legacy presence-only continuity, but not active detector samples or persisted escalation; native recognition stays in SQLite.


## Complete technical observations — WHOIS follow-up

WHOIS is now recorded by the existing handler once at 318, combining its fresh
311 mask and optional 330 account within the same reply, never a cached mask
looked up by nickname. A new 311 replaces an unfinished reply; replay-tagged or
stale replies are excluded. WHO/WHOX and user prefixes retain their observed
fields. Native technical samples require nickname, ident and host; an isolated
authenticated account observation can update only permanent account metadata,
without creating a graph node or weak key. The eight recognition criteria and
explicit transition semantics are unchanged. Existing fragmented nodes are not
retroactively guessed or merged; the user can explicitly clear the archive.

The browser is now named Identity archive / Archivio identità. Structured rows display nickname, full mask, account and dates; long-press copies exact mask/account. No fabricated mask for older incomplete observations. The network label is shown only in cross-network searches. The local `/archivio reset` command and Storage settings share an explicit confirmation, clear the entire derived archive and keep chat messages, Lua settings and journals. Native AutoMod history tied to the old archive namespace is no longer applicable; collection resumes if enabled. No automatic reset.

The identity browser is now a non-exported full-screen themed Activity. Horizontal field filters, expandable result cards, exact-value copy buttons and long press for nickname/ident/host/authenticated account/full mask replace the dialog. Missing fields are not copyable as invented values. Search scope, paging, evidence controls and archive reset are unchanged. The first result is expanded by default; other cards expand independently. The current query and page survive Activity recreation, returning to search rather than restoring a stale detail node. Theme colors are derived from TIARCA's active theme. No schema or recognition changes.

Evidence cards now display the available mask and account of linked observations instead of database IDs. ACCOUNT denotes a server event, not necessarily a change between two authenticated accounts; stored links are undirected, so the UI does not claim a direction. The automatic private-history binding remains restricted to verified live evidence and unused histories. The old message store has no reliable marker distinguishing pre-engine histories from newer unbound messages, so no blanket deletion is performed. No schema change.

## Schema v8 — continuous technical segments

A transport-local collector token now identifies one continuous observed mask segment. The same segment retains its stable technical ID across NICK, account discovery and login/logout, retaining exact raw masks and individually dated nickname/account keys. A different authenticated account (including after a logout), different ident/host, or uncertain JOIN/PART/QUIT boundary starts a separate segment; actual server transitions across segments remain reversible graph edges. Missing account tags never invent authentication or refresh an account key. Generic unkeyed observations remain scoped, and anonymous observations cannot reuse a previous session's authenticated segment via a historical alias. Exact authenticated masks can resume an existing node; ambiguous alias lookup does not choose one. Existing v7 IDs and exclusions are retained without retroactive merging; older fragmented nodes expire normally or can be explicitly reset.

The collector observes valid-shaped PRIVMSG before handler delivery so the same immutable live segment scope is captured by the V4 bridge. Native moderation history remains anchored to the stable technical ID, rather than a new ID at each nickname change. Legacy adoption flags require the current sender's exact active key. Individual key dates, masks and intra-segment NICK/ACCOUNT events expire independently. Search shows one latest matching mask per technical ID, with other observed masks and explicit session events in details. Permanent account anchors, private PVT bindings, archive settings and the 24-hour AutoMod expiry remain unchanged. No new recognition heuristic or permission. No automatic archive reset. Conservative session boundaries can still produce separate technical segments; exact space savings, real network coverage, and timing must be measured on a Candidate.

## Schema v9 — compact live observations

A transport-scoped technical segment stores one latest actually observed full mask, not the Cartesian product of nickname and account states. A compact, independently dated nickname alias index retains searchability (including generic nicknames); authenticated account memberships, recognition keys and explicit session events retain their own dates. Old nickname and account searches return the current recorded mask of the segment, not a synthesized historical mask. The v8 upgrade compacts only nodes with recorded session continuity, without merging IDs or altering exclusions. Unscoped legacy observations are unchanged. Exact authenticated reconnect matching uses only retained exact masks; ambiguous or uncertain sessions still remain separate. Existing Lua APIs are unchanged; historical full masks of a scoped segment are no longer enumerated. The real disk savings require Candidate measurements.

## Schema v10 — exact technical masks, not channel sessions

Additional shared-channel JOIN/PART events do not split live continuity. Across sessions a distinctive, exact anonymous nick/ident/host on the same network and CASEMAPPING reuses the existing technical node; unknown and explicit logout do not create separate nodes. Previously authenticated segments are not adopted by a fresh anonymous connection, and generic masks without HOST_IDENT evidence remain isolated. The upgrade removes redundant anonymous nodes with the same current exact mask, preserving actual alias/evidence dates and excluding nodes with authenticated history, blocked memberships or explicit inter-node links. Removed node IDs have no redirects or compatibility records; old AutoMod references to those IDs are not recovered. No additional permanent tables. Account anchors and PVT bindings are unchanged. SQLite reuses freed pages. Candidate validation is required.

## Schema v11 — unique technical mask ownership

A single resolver serves insertion and read lookup. A retained nickname/ident/host within its network and CASEMAPPING has one owner for each verified account; missing account metadata is not another owner. An initially anonymous owner is promoted in place when the account becomes known. Unknown values and logout never erase the last observed account or refresh its authenticated date. Different verified accounts remain separate; an accountless observation with several possible owners is not stored as a third identity. SQLite enforces UNIQUE(mask_key,account_key) on dated aliases. Explicit NICK continuity uses the existing owner and records the alias, while actual ident/host changes remain distinct. Current cards show the last observed account, not live authentication proof.

The persistent identity_sessions and recognition_dates tables and the separate anonymous/authenticated/tuple lookup paths are removed. Live hints are bounded RAM state, validated against network, mapping, mask and account. The v11 upgrade discards technical observations and obsolete candidate-only migration machinery; permanent authenticated account anchors and existing verified PVT bindings are retained for v5+ databases. The native archive namespace is regenerated, so old AutoMod native IDs cannot be mistaken for new ones. Chat messages, scripts and journals are not modified. Tests cover the reported Ferdinand25 sequence across different transport scopes, 1000 messages, 20 NICK changes, repeated login/logout, 10 reconnect scopes, two authenticated accounts, actual host change, independent expiry and native bridge continuity. Device testing and measured storage savings remain required.

## Schema v18 — normalized technical masks and session events

A shared `technical_masks` row interns the exact network, CASEMAPPING, case-sensitive ident and lowercase host. `identity_aliases` references it and an IRC-folded nickname atom, retaining the actual displayed nickname, technical node ID, owner account and independent first/last timestamps. SQLite preserves unique exact-mask/account ownership semantics; sharing a technical mask never merges people or their histories. Raw NICK/ACCOUNT transition strings now reference atoms too. The v17 upgrade decodes the original length-prefixed key losslessly in a transaction, preserving nodes, namespace, account anchors, exclusions, graph edges and PVT pins. Expired unreferenced masks/atoms are collected during ordinary maintenance. Existing rows are updated rather than repeatedly attempting inserts; transaction-local atom lookup avoids redundant insertion attempts. No change in recognition criteria, retention or portable backup semantics. Real device size and latency remain unmeasured.

## Lua / AutoMod ingress recovery (2026-12-15)

An ordered coordinator queue retries failed inbox inserts; later ingress
waits behind the failed write rather than overtaking it. Successful recipients
are removed from retry work; duplicate script/source inserts reuse the
existing row. One FIFO per script replaces separate active/waiting maps.
The same retention predicate applies to local identity search and retained
identity details. Ordinary slot peak is exposed in perf. The retry backlog
remains in host RAM during a storage outage, and ordinary host-process crash
recovery and parameter-level exclusion are not complete.
