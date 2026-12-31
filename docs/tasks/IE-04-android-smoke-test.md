# IE-04 Android smoke test

Run this only on a dedicated test device or emulator with a controlled account. Keep the existing app installed during upgrade; do not clear app data or uninstall it. Record device/Android version, source APK SHA-256, starting app version, and screenshots/logcat for failures.

## Before upgrade

- Install the previous TIARCA build and seed an IRC account with credentials, a server and connection settings, general preferences, a theme/preset, compatible Lua/AutoMod configuration, identity observations, channel history, and private history.
- Confirm the server connection and the saved values. Make a general backup and store it outside the test device.

## Upgrade and one-time reset

- Install the authorized Candidate APK over the previous installation, signed with the same application signing key. Launch once and allow the selective cutover to finish.
- Confirm the old identity archive and channel/PVT histories are cleared. Confirm account names, credentials, servers, connection options, general preferences, theme/preset, and compatible Lua/AutoMod settings remain intact.
- Confirm the saved account can reconnect to the IRC server without re-entering credentials.

## IEv2 and consumer checks

- Observe an authenticated account and an unrelated identity. Confirm the authenticated observations consolidate and the unrelated identity stays separate.
- Change nickname and account on a controlled test user; disconnect and reconnect; then reuse the old nickname from a different account. Confirm only permitted transitions continue/merge identity and PVT ownership does not cross between users.
- Exchange private messages before and after the allowed nick/account transition. Confirm history is continuous for the same owner, distinct for unrelated peers, and has no lost or duplicated messages.
- Open the Identity Archive browser. Check search, consolidated details, manual value removal, network isolation, and UI refresh after removal/retention.
- Run a compatible Lua script and an AutoMod rule. Confirm both load and use current identity data while their configuration/state remains present.

## Backup, import, and restart

- Create and restore a general backup on a second disposable test installation. Confirm accounts, credentials, servers, and preferences survive.
- Export a native IEv2 archive, import it into a disposable test installation, and verify identities, values, network scope, and PVT owner integrity. Attempt an old Identity Archive export and confirm a clear rejection with no partial state change.
- Create fresh identity and PVT data after cutover, force-stop the app, and relaunch twice. Confirm the fresh data remains and the one-time reset does not run again.

Keep the backup, export files, device details, screenshots, and test log with the final SHA. Do not mark IE-04 DONE until this real-device pass is recorded.
