# FDROID-03 — Pubblicazione maintenance v0.9.11

## Lifecycle

- Stato: `BLOCKED`
- Branch autorizzato: `maintenance/fdroid-0.9.10`
- Base live verificata: `d8c7fa155cbfb55ed259b3b2e4bc893d44c1d4cd`
- FDROID-01 e FDROID-02: `DONE`

## Controlli preliminari

- Il branch maintenance era pulito e allineato al remoto prima delle modifiche.
- Prima delle modifiche: `versionName 0.9.10`, `versionCode 91000`.
- Nel preflight il tag `v0.9.10` esisteva; `v0.9.11` e la release GitHub
  `v0.9.11` non esistevano.
- MR F-Droid #48466 è aperta su GitLab, source branch `io.tiarca.irc`, target
  `master`; l'ultima pipeline osservata è riuscita. La MR non è stata modificata.
- Il code `91100` non compare nella metadata corrente della MR, che registra
  `0.9.10` / `91000`; non risulta una release/tag `v0.9.11` concorrente.
- Il workflow maintenance `.github/workflows/release.yml` è configurato per
  pubblicare gli asset `TIARCA-v0.9.11.apk` e `TIARCA-fdroid-v0.9.11.apk`; il
  secondo è il nome da usare nella proposta metadata F-Droid. La release è poi
  fallita prima della pubblicazione degli asset.

## Perimetro

Aggiornare `versionName` / `versionCode`, changelog, Fastlane e README sincronizzato.
Documentare con chiarezza che le integrazioni esterne facoltative nel build F-Droid
sono spente per impostazione predefinita, attivabili separatamente e non necessarie
per il normale funzionamento IRC. Non introdurre `NonFreeNet` nella proposta;
chiedere ai maintainer di rivalutare la classificazione.

La CI ufficiale è stata lanciata una sola volta sul commit pubblicato definitivo
ed è PASS. Il tag `v0.9.11` punta esattamente a quel commit; il push ha avviato
automaticamente il workflow release maintenance. Non è stato avviato manualmente
il workflow release né creata manualmente una GitHub Release.

## Diagnosi del workflow Release

- La CI singola sul commit `06861d76c98682ca58036e849b0f9606a44a432c` è PASS
  (Standard, F-Droid, build riproducibili e confronto APK diretto), run
  [53277772463](https://github.com/TIARCA/TIARCA/actions/runs/53277772463).
- Il push del tag `v0.9.11` ha avviato automaticamente
  [Build TIARCA Release #53278562557](https://github.com/TIARCA/TIARCA/actions/runs/53278562557).
  `prepare-release` e `verify-reproducible` sono PASS; `build-release` si è
  fermato in `Verify signing certificates` (step 8), exit code 1.
- La build firmata degli APK è riuscita. Il controllo estrae il digest del
  signer e lo confronta con
  `e2141ddf7765bfe99b0eb34cae636cefde0228aeeb1a100ddd8c9d6c8e7718a7`, lo
  stesso pin configurato come `AllowedAPKSigningKeys` nell’attuale MR F-Droid.
  Il digest effettivamente estratto non è stampato nei log: è accertato che il
  confronto non ha passato, ma il log non distingue una firma diversa dal pin
  da un problema nel parsing dell’output di `apksigner`.
- Il workflow si è fermato prima dell’upload degli asset e della creazione della
  GitHub Release. `v0.9.11` esiste e punta al commit verificato; la release e gli
  asset non esistono ancora. Non è stato eseguito alcun retry o dispatch manuale.

FDROID-03 resta `BLOCKED` fino alla verifica controllata del certificato usato
dalla secret di release e della sua corrispondenza col pin, senza condividere
la chiave privata. Non ripetere il workflow o spostare il tag prima di aver
risolto la causa e ricevuto indicazioni/autorizzazione sul percorso di recupero.

## Bozza non pubblicata per MR F-Droid #48466

La MR è ancora aperta e non è stata modificata. La bozza resta subordinata alla
risoluzione della firma e alla pubblicazione verificata degli asset. La metadata
attuale usa un nome APK diverso da quello generato dal workflow maintenance;
la proposta corregge il link al nome effettivo dichiarato da `release.yml`.

```yaml
Binaries: https://github.com/TIARCA/TIARCA/releases/download/v%v/TIARCA-fdroid-v%v.apk

Builds:
  - versionName: 0.9.10
    versionCode: 91000
    commit: b42c2fadb7e9bbe3a56ae4d8c947f13235f387bb
    subdir: app
    gradle:
      - fdroid
  - versionName: 0.9.11
    versionCode: 91100
    commit: 06861d76c98682ca58036e849b0f9606a44a432c
    subdir: app
    gradle:
      - fdroid

CurrentVersion: 0.9.11
CurrentVersionCode: 91100
```

Non viene aggiunta un’impostazione `AntiFeatures: NonFreeNet` alla proposta.
Messaggio proposto ai maintainer, da inviare solo dopo approvazione utente e
disponibilità dell’asset firmato:

> Hello F-Droid maintainers, we are preparing the v0.9.11 update for TIARCA.
> The F-Droid build documents its optional external integrations: YouTube/Piped/
> Invidious and TMDB searches, plus SimosNap Media uploads and account avatars.
> These integrations are separately controlled, disabled by default in the
> F-Droid build, and not required for ordinary IRC connectivity or messaging.
> Could you please reassess whether `NonFreeNet` is appropriate under the
> current policy for these disclosed, opt-in integrations? We have not added or
> removed an anti-feature in this proposal and will follow your classification.
> The proposed `Binaries` URL uses the release workflow's actual F-Droid asset
> name, `TIARCA-fdroid-v0.9.11.apk`.
