# TIARCA backup and restore policy

TIARCA backups use a ZIP container with `tiarca-manifest.json` (format 1).
The manifest distinguishes a category that is present but empty from one that
is absent, records each payload's category, byte count and SHA-256, and lists
the required category dependencies. New exports can use the existing optional
AES-256 ZIP encryption; encryption remains off unless the user enters a
password. Secrets are payload data and are never written to diagnostic logs.

## Categories and dependencies

The picker exposes Interface, Server IRC, Identity archive, Private
conversations, Public chats, Automations and scripts, and General settings and
services. Private conversations require Server IRC and Identity archive;
Public chats and Automations require Server IRC. If a parent is deselected,
dependent selections are removed. A missing category in an older archive is
not a deletion instruction.

## Restore policy

Restore is a merge. Incoming server records are matched by stable UUID and
replace only the matching server configuration; local servers absent from the
archive remain installed. Server order is applied to incoming UUIDs while
retaining local-only servers. User notification rules and aliases merge by
case-insensitive name, with the imported matching entry taking precedence.
Preference keys are imported only when classified in the selected category;
other local keys remain untouched. Theme assets and preset IDs are merged
through the existing theme staging/publish operation.

PVT and public messages are merged as separate streams in each server's
existing SQLite store. Existing owners, stream rows, protections and public
metadata outside the selected streams are retained. The `history_imports`
ledger rejects conflicting batch fingerprints and repeated identical imports
deduplicate. PVT archive import is an explicit IEv2 replacement: its archive
UUID and every incoming PVT owner are validated before any live store changes.
An import that would leave a local, unselected PVT owner unsupported is
rejected before publication. No identity graph conversion or owner remapping
is attempted.

The operation stages and validates all selected payloads before mutation. It
then writes a complete private pre-operation backup and an atomic recovery
marker. If a process stops during publication, startup restores that snapshot
before opening ordinary stores. Maintenance obtains a shared restore lease and
is deferred while the restore marker or exclusive restore session is active.
Selecting more restrictive retention, expiry or size settings displays the
affected settings and requires an explicit confirmation; the subsequent
maintenance behavior is therefore not silent. The user can cancel before
restore begins.

Legacy TIARCA ZIP archives without a manifest remain readable. The importer
uses the entries that actually exist and classifies known preference keys;
absent sections never clear local data. Standalone IEv2 archive export/import
continues to use its own format and UUID checks.

## Portability and exclusions

Server records keep their UUIDs and portable settings. Certificate exception
stores are exported as portable key stores, but Android Keystore-bound private
keys and URI permissions cannot be transferred as portable secrets. On the
destination device, grant Storage Access Framework access again where
required. App-local connection state, migration/recovery markers, Lua
execution approvals, unread counts, transfer history, caches, diagnostics and
Harvester journals are not backup payloads. Lua sources, server associations,
portable configuration, AutoMod configuration and valid statistics are
included; restored scripts require fresh execution consent.

## Harvester journal purge

`/lua harvester purge confirm` asks Android for confirmation and removes active
and archived journals for the current network. `/lua harvester purge all
confirm` removes them for every network in that Harvester installation. Both
commands serialize with journal writes, drain committed appends where
possible, discard pending journal-only appends only inside the selected purge
scope, and leave the epoch, scripts, configurations, AutoMod statistics and
other TIARCA stores unchanged. The displayed reclaimable size is an estimate
of the journal files at confirmation time.

## Device checks still required

After the automated gates pass, verify on Android: restore a legacy and a new
backup on an existing installation and a clean installation; exercise all
seven selections and parent dependencies; verify server merge and local-only
server retention; test encrypted and plain archives; test explicit identity
replacement with and without matching PVT; confirm theme/preset assets, Lua
re-consent, AutoMod statistics, SAF reauthorization, and both Harvester purge
commands while the script is actively collecting.
