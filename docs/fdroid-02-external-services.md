# External integrations in the v0.9.10 F-Droid maintenance build

This inventory describes network integrations in the maintenance branch based on v0.9.10.
F-Droid-only opt-ins are independent preferences, false when absent, and checked at the
application entry point that would start a request. The Standard flavor keeps its existing
behavior.

| Integration | Purpose and endpoints | Activation and data | F-Droid policy |
|---|---|---|---|
| YouTube search | `www.youtube.com/results`, `pipedapi.kavin.rocks/search`, and the configured Invidious API hosts | Explicit `!yt` command; sends the search text | Separate opt-in, off by default; no request before consent |
| TMDB | `api.themoviedb.org/3/search/movie` | Explicit `!movie` command with the user's own TMDB API key; sends query and key in the existing request | Separate opt-in, off by default; checked before reading/using the key for a request |
| SimosNap Media | `media.simosnap.com` TUS upload and media-link lookup | User selects/shares a file or opens a SimosNap Media link; sends selected file and upload metadata, with EXTJWT when obtained | Separate opt-in, off by default; application restricts uploads to SimosNap connections |
| SimosNap avatars | `www.simosnap.org/uploads/avatars/{40,default}/` | Avatar rendering for a known SimosNap account; the account-derived MD5 is in the image URL | Separate opt-in, off by default; checked before cache lookup or HTTP request and limited to SimosNap |
| Wikipedia | `it.wikipedia.org/w/rest.php/v1/search/page` | User runs the Wikipedia quick command; sends query | Unchanged, user initiated |
| Wiktionary | `it.wiktionary.org/w/api.php` | User runs the dictionary quick command; sends query | Unchanged, user initiated |
| GitHub updater | `api.github.com/repos/TIARCA/TIARCA/releases/latest` | Standard updater setting and updater flow | `GITHUB_UPDATER_ENABLED=false` in F-Droid; no updater request in that flavor |
| Media viewer | HTTP(S) `HEAD` on a link selected by the user; SimosNap Media direct lookup when applicable | User taps a chat link | General user-initiated viewing remains available. SimosNap Media links require its consent in F-Droid |
| IRC, DCC, and UPnP | Configured IRC endpoints, peer-to-peer DCC, and local-network UPnP discovery/control | Core user-configured IRC or explicit file/device actions | Not third-party service integrations covered by these opt-ins |

### Consent and backup behavior

The F-Droid onboarding page starts with all four choices off and permits continuing without
any choice. Settings exposes the same four controls for later activation and revocation.
Missing keys on an upgraded installation are denied. Theme/preset changes do not affect them.
The general preferences backup neither exports nor imports these local consents; restoring
an older or newer backup therefore cannot grant service access. Standard's behavior does not
depend on these values.

### Verification limits and policy

The environment's outbound request to `media.simosnap.com` was blocked by the network proxy,
so the current acceptance of anonymous TUS uploads could not be established. The existing
anonymous fallback is retained after explicit consent; this build does not claim that
anonymous uploads remain supported or that the fallback has been removed. Authenticated
uploads are guarded by the same consent and network checks.

The user and maintainer have not definitively approved removing F-Droid's `NonFreeNet`
anti-feature. Keep it in the proposed fdroiddata metadata until F-Droid maintainers make that
classification decision. Opt-in changes alone are not treated here as a confirmed exemption.

No alternate hosting provider is added by this maintenance release.
