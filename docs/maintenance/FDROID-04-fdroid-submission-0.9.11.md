# FDROID-04 — Aggiornamento submission F-Droid alla v0.9.11

## Lifecycle

- Stato: `DONE`
- Branch: `maintenance/fdroid-0.9.10`
- MR #48466 aggiornata e messaggio ai maintainer pubblicato; pipeline GitLab
  `3273675888` PASS sullo SHA aggiornato.
- L’accettazione/merge della submission e la classificazione delle anti-feature
  restano decisioni dei maintainer e non sono criteri di completamento FDROID-04.
- FDROID-01, FDROID-02 e FDROID-03: `DONE`

## Verifica preliminare live

- MR #48466 aperta, source `io.tiarca.irc` → `master`, SHA
  `41d085de50a8836883c159a31f7e9574850fb148`; nessuna modifica concorrente osservata.
- La metadata corrente conserva la build `0.9.10` / `91000` al commit
  `b42c2fadb7e9bbe3a56ae4d8c947f13235f387bb` e il pattern binario
  `TIARCA-v%v_fdroid.apk`.
- Il tag `v0.9.11` punta al commit
  `06861d76c98682ca58036e849b0f9606a44a432c`; la release è pubblica.
- APK F-Droid pubblicato: `TIARCA-fdroid-v0.9.11.apk`; relativo checksum
  pubblicato. Il checksum scaricato è PASS.
- `apksigner verify` passa. La fingerprint pubblica dell’APK è
  `e2141ddf7765bfe99b0eb34cae636cefde0228aeeb1a100ddd8c9d6c8e7718a7`, uguale
  alla `AllowedAPKSigningKeys` live della MR.
- L’URL versionato proposto per l’APK F-Droid risponde HTTP 200.

## Metadata pubblicata

```diff
--- a/metadata/io.tiarca.irc.yml
+++ b/metadata/io.tiarca.irc.yml
@@ -13 +13 @@
-Binaries: https://github.com/TIARCA/TIARCA/releases/download/v%v/TIARCA-v%v_fdroid.apk
+Binaries: https://github.com/TIARCA/TIARCA/releases/download/v%v/TIARCA-fdroid-v%v.apk
@@ -16,3 +16,3 @@
-  - versionName: 0.9.10
-    versionCode: 91000
-    commit: b42c2fadb7e9bbe3a56ae4d8c947f13235f387bb
+  - versionName: 0.9.11
+    versionCode: 91100
+    commit: 06861d76c98682ca58036e849b0f9606a44a432c
@@ -27,2 +27,2 @@
-CurrentVersion: 0.9.10
-CurrentVersionCode: 91000
+CurrentVersion: 0.9.11
+CurrentVersionCode: 91100
```

`AllowedAPKSigningKeys`, `AutoUpdateMode`, `UpdateCheckMode` e gli altri
metadati rimangono invariati. Nessuna anti-feature viene aggiunta.

## Messaggio pubblicato

```text
Hi linsui,

We have published TIARCA v0.9.11, addressing both issues reported by MasterIT:

- Incorrect line breaks in the About dialog.
- The nickname selected during onboarding not being correctly applied to newly configured IRC servers.

The F-Droid build now also provides independent opt-in controls for four optional external integrations:

- YouTube search through YouTube/Piped/Invidious.
- TMDB movie search using the user's own API key.
- SimosNap Media uploads and media link lookup.
- SimosNap account avatars.

All four integrations are disabled by default, require explicit user consent, and can be enabled or disabled independently. Restoring a backup cannot automatically grant consent.

We would like to emphasize that TIARCA does not depend on any of these services to function. It is a general-purpose, fully open-source IRC client, and its core functionality remains available without enabling any of these integrations. They are entirely optional conveniences that users may choose to activate.

Given these changes and the current definition of NonFreeNet, would it be appropriate to list TIARCA without this anti-feature?

Our preference would be a listing without any anti-features, provided this is consistent with F-Droid policy. If you consider an anti-feature necessary, we would also appreciate your assessment of whether TetheredNet might be a more appropriate classification for any of these optional integrations.

We want to ensure full transparency and compliance with F-Droid's policies, and we will respect the maintainers' determination.

Both APK reproducibility and signing certificate verification have passed. The AllowedAPKSigningKeys fingerprint remains unchanged, and the metadata has been updated to match the published F-Droid APK filename.

Thank you for your time and review.
```

## Verifiche successive alla pubblicazione

- MR #48466 resta aperta sul branch sorgente `io.tiarca.irc`.
- SHA aggiornato: `0324f435575601a7dacd9f664b6fae56bfa093fd`.
- Il diff live contiene esclusivamente `metadata/io.tiarca.irc.yml` e coincide
  con il diff autorizzato sopra; la build 0.9.10 è stata sostituita dalla sola
  build 0.9.11. `AllowedAPKSigningKeys`, `AutoUpdateMode`, `UpdateCheckMode` e
  gli altri metadati sono invariati.
- Commento pubblico pubblicato su MR #48466, note ID `4619640094`, associato
  allo SHA aggiornato: https://gitlab.com/fdroid/fdroiddata/-/merge_requests/48466#note_4619640094
- Pipeline della nuova revisione: `3273675888`, SHA
  `0324f435575601a7dacd9f664b6fae56bfa093fd`, stato finale `success`:
  https://gitlab.com/TIARCA/fdroiddata/-/pipelines/3273675888
- La verifica conclusiva conferma la MR aperta, mergeable, senza conflitti né
  discussioni bloccanti irrisolte. La pipeline è PASS sullo SHA esatto.
- L’accettazione definitiva della submission non è ancora avvenuta e resta in
  attesa della revisione dei manutentori.
- Nessun workflow GitHub, build TIARCA, Candidate o nuova release è stato
  avviato. La pubblicazione della MR ha avviato soltanto la pipeline F-Droid
  automatica prevista.
