# Permissions and security

[Guide](README.md) · [Italiano](../it/PERMISSIONS.md)

Imported scripts start **disabled**. Users explicitly select networks and grant optional capabilities separately. Importing a file does not grant consent.

| Capability | Enables | Examples |
|---|---|---|
| No additional consent | Events, logs, channel summaries, local output | `tiarca.on`, `log`, `get_channels`, `show` |
| Send messages | Replies in the approved conversation; PM/NOTICE only to the allowed event sender | `send`, `pm`, `notice` |
| Channel members and identities | Member snapshots, consented WHO, mask search | `event.sender`, `get_user`, `get_users`, `refresh_users`, `maskfind` |
| Moderation | Structured actions subject to operator privileges and host validation | `kick`, `ban`, `mute`, `tban`, `kickban`, `eject`, `eject_real` |
| Persistent script data | Private per-script text state | `storage.get/set/delete` |
| Script JSONL journal | Incremental private storage per script/network; historic last-message lookup additionally needs Identities | `journal.append/export/rotate/export_archive`, `last_message` |

Key limits: **8 scripts** maximum, **131,072 UTF-8 bytes** per source, up to **16 approved networks** per script; **2 MiB** per VM, **200,000 instructions** per load/event, **8 callbacks** and **32 actions** per event (including logs and storage writes). Overflow discards the event actions and disables the script; Android error notifications can be enabled in Lua settings, and are off by default. Sends are rate-limited and may be dropped; moderation actions are requests, **not proof that IRC executed them**.

`io`, `os`, `package`, `debug`, `require`, `load`, `loadfile`, `dofile`, `string.dump`, `print`, and `collectgarbage` are unavailable. No arbitrary filesystem, sockets, Java/Android, or raw IRC. APIs enforce network/channel scope, consent, and observed identity data.

Backups retain eligible scripts and state but **revoke all approvals** on restore; users must reauthorize them. For quotas and edge cases see the [technical notes](../../LUA_SCRIPTING_MVP.md).

V2 opt-in does not grant permission. Identities required for sender and lookup. Aggregate Lua allocations 32 MiB; private disk FIFO, one active callback per script and backpressured admission. Host transient buffering does not grant script storage. Recovery of ordinary public observations after process death requires storage consent; transient payloads use an ephemeral key. Storage 32 keys, 8192 bytes/value, 128 KiB total, JSON max 160 KiB. Effects released after successful commit. [Migration](MIGRATION.md).
