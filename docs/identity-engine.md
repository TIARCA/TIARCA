# TIARCA Identity Engine — phase 1

This is storage infrastructure only. It does not collect IRC observations yet and does
not change PVT, MONITOR, Harvester or AutoMod behavior. The archive is opt-in (default
off); the Storage settings row explicitly identifies the preparation stage.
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
* Settings are included in existing settings backups. The derived archive is
  intentionally local-only and not included in automatic Android or explicit
  settings backups. Reset and settings restore clear it, so unrelated restored
  network configurations cannot inherit observations. Revisit explicit
  identity-history migration when PVT links and moderation state depend on IDs.
* The eight matching criteria, cloak interpretation, reversible indirect evidence,
  live event ingestion and integration are deliberately deferred. No release
  version changes. Phase 1 must pass both distribution CI variants before phase 2.
