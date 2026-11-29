# TIARCA

**TIARCA Is Another Relay Chat App** — a modern, actively maintained IRC client for Android, based on Revolution IRC and evolved as an independent GPLv3 project.

TIARCA keeps the speed and directness of classic IRC while adding a modern Android interface, current Android compatibility, richer moderation and user tools, configurable appearance, MONITOR support, structured IRC information, search, mentions, quick commands and an integrated update flow.

> **Current stable version: 0.9.10** · Android 9+ · Open source · GPLv3

[Download TIARCA 0.9.10](https://github.com/TIARCA/TIARCA/releases/download/v0.9.10/TIARCA-v0.9.10.apk) · [Release notes](https://github.com/TIARCA/TIARCA/releases/tag/v0.9.10) · [Changelog](CHANGELOG.md) · [Documentation](docs/README.md)

---

## What's new in 0.9.10

See the full [0.9.10 release notes](https://github.com/TIARCA/TIARCA/releases/tag/v0.9.10) and [changelog](CHANGELOG.md).

## What TIARCA offers

- Guided first-run setup for identity, appearance, network/SASL and channel selection.
- Six complete built-in appearance presets plus portable `.ircpreset` files and legacy `.irctheme` import.
- Portable chat backgrounds with a WYSIWYG image editor, pan/zoom and opacity.
- Hidden opt-in sanitized diagnostic logging for reproducible bug reports.
- Multiple IRC networks and servers, TLS/SSL and SASL authentication.
- Channels and private conversations with persistent history and unread counters.
- Channel topic editing directly from the right drawer, with explicit confirmation before sending the native IRC `TOPIC` command.
- WHOIS and structured WHOWAS information with direct user actions.
- IRC user modes and channel modes with descriptions and server-aware handling.
- Ban lists and channel exceptions in a unified interface.
- IRC `MONITOR` support with a dedicated monitored-users screen.
- Caller-ID (`+g`) support, numeric 718 handling and automatic `ACCEPT` for private conversations initiated by the user while `+g` is active.
- Message search with chronological/context navigation, plus compact in-app alerts for private messages and mentions.
- Nick, channel and command autocomplete; mIRC formatting and colors.
- Ignore management and fast actions directly from private conversations.
- Sharing of images, files, audio and video through temporary links.
- Quick commands with usage guides such as `!yt`, `!wiki`, `!calc`, `!movie`, `!ora` and `!dizionario` (development builds also include `!dice` and `!moneta`).
- Extensive appearance customization: light/dark theme, app colors, chat font, simplified/advanced message formatting, optional channel-event monochrome rendering and optional chat avatars.
- Manual server/network ordering and configurable connection behavior.
- Standard builds include an opt-in GitHub updater; F-Droid builds delegate updates to the F-Droid client.
- Configurable nickname swipes with visual feedback and an offline searchable IRC guide.
- Android encrypted backup/device transfer support, separate from TIARCA manual backup.
- Direct native IRC commands including `/whowas`, `/accept`, `/invite`, `/ison`, `/userhost`, `/motd`, `/version`, `/time`, `/admin`, `/info`, `/lusers`, `/links`, `/stats`, `/knock`, `/list`, `/names` and `/who`.

## Screenshots

The following screens use privacy-safe demonstration data.

![Channel conversation](docs/images/02_chat_canale.jpg)
![Server, channel and conversation drawer](docs/images/01_drawer_menu.jpg)
![WHOIS](docs/images/04_whois.jpg)
![Interface settings](docs/images/10_impostazioni_interfaccia.jpg)

## Documentation / Wiki

The detailed guide explains guided setup, configuration and connection, channels, private chats, WHOIS/WHOWAS, user and channel modes, caller-ID `+g`, MONITOR, moderation, search, mentions, quick commands, appearance presets, portable preset/background files, diagnostics, updates and troubleshooting.

Documentation is available in every language currently supported by TIARCA:

**[Italiano](docs/it/README.md)** · **[English](docs/en/README.md)** · **[Deutsch](docs/de/README.md)** · **[Español](docs/es/README.md)** · **[Français](docs/fr/README.md)** · **[Polski](docs/pl/README.md)** · **[Português (Brasil)](docs/pt-BR/README.md)** · **[Suomi](docs/fi/README.md)** · **[Română](docs/ro/README.md)**

## Lua scripting developer documentation (experimental)

Build Lua scripts for TIARCA without reverse-engineering the Android app:

**[🇮🇹 Guida per sviluppatori Lua](docs/lua/it/README.md)** · **[🇬🇧 Lua Scripting Developer Guide](docs/lua/en/README.md)** · [API reference](docs/lua/README.md) · [AI agent instructions](docs/lua/AGENTS.md)

Lua scripting is available on development `main`, **not in the published stable v0.9.10 APK**.

## Installation

Download the signed APK from the latest GitHub Release. Android may ask you to allow installation from the browser or file manager used to open the APK. Official TIARCA APKs are distributed through this repository's **Releases** section.

TIARCA is not distributed through Google Play. Version 0.9.10 is the current stable release. TIARCA is under review for inclusion in the official F-Droid repository; recent release-engineering work targets F-Droid policy compliance and reproducible verification. Availability on F-Droid still depends on completion of the F-Droid review and build process.

## Building from source

Open the project in Android Studio. The project uses Android SDK 36; use JDK 21 for Gradle. A development build can be produced with:

```text
gradlew :app:assembleStandardDebug
# F-Droid distribution:
gradlew :app:assembleFdroidDebug
```

Both distributions share the same app data and package name. [Download the F-Droid APK](https://github.com/TIARCA/TIARCA/releases/download/v0.9.10/TIARCA-v0.9.10_fdroid.apk) or read the [distribution build guide](docs/distribution-builds.md).

Public releases are signed with a private signing key that is never stored in the repository. See `keystore.properties.example`.

## Project origin and license

TIARCA is a fork of [Revolution IRC](https://github.com/MCMrARM/revolution-irc), originally developed by MrARM/MCMrARM. TIARCA continues development independently while preserving the original copyright notices and the **GNU GPLv3** license.

The `!movie` quick command uses TMDB. This product uses the TMDB API but is not endorsed or certified by TMDB.
