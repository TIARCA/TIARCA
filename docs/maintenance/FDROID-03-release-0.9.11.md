# FDROID-03 — Pubblicazione maintenance v0.9.11

## Lifecycle

- Stato: `READY_FOR_CLOSURE` (chiusura proposta dopo verifica della selezione per nome)
- Branch autorizzato: `maintenance/fdroid-0.9.10`
- Commit workflow pubblicato: `62e80c43950ebfdd2a7fa6e2d782888fb2733d11`
- Commit controllo asset per nome: `7801f27979692aa5290b9e622b9db336514d58e8`
- Tag `v0.9.11` invariato: oggetto `90b5099ce6d495ff8aaf6cfb41db3cf904ddbb12`, commit `06861d76c98682ca58036e849b0f9606a44a432c`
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
- La modifica `62e80c43` ha interessato solo `.github/workflows/release.yml` ed è
  stata pubblicata in fast-forward. Il tag non è stato spostato o ricreato.
- La release pubblicata contiene `TIARCA-v0.9.11.apk`,
  `TIARCA-v0.9.11.apk.sha256`, `TIARCA-fdroid-v0.9.11.apk` e
  `TIARCA-fdroid-v0.9.11.apk.sha256`. Il nome F-Droid per la proposta metadata è
  `TIARCA-fdroid-v0.9.11.apk`.

## Perimetro

Aggiornare `versionName` / `versionCode`, changelog, Fastlane e README sincronizzato.
Documentare con chiarezza che le integrazioni esterne facoltative nel build F-Droid
sono spente per impostazione predefinita, attivabili separatamente e non necessarie
per il normale funzionamento IRC. Non introdurre `NonFreeNet` nella proposta;
chiedere ai maintainer di rivalutare la classificazione.

La CI ufficiale pre-release è stata lanciata una sola volta sul commit pubblicato
definitivo ed è PASS. La release workflow è stata eseguita automaticamente al push
del tag, è poi fallita sulla verifica della firma. Dopo la correzione selettiva del
workflow è stato effettuato un solo dispatch manuale, run `53285262256`, con
`release_tag=v0.9.11` e `verified_run_id=53278562557`. Non è stata creata
manualmente la GitHub Release.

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
  GitHub Release. `v0.9.11` esiste e punta al commit verificato.

## Recupero e verifica della release

- Il workflow maintenance è stato corretto selettivamente in `62e80c43`: verifica
  crittografica con `apksigner verify --verbose`, estrazione diretta del
  certificato dal blocco APK, confronto con il pin esistente e input
  `release_tag` / `verified_run_id` con verifica del workflow, dello SHA e del
  job `verify-reproducible` con step `Compare APKs` riuscito. Sono rimasti
  invariati toolchain, wrapper e nome degli asset F-Droid.
- La run di prova `53278562557` è stata verificata via API: workflow
  `Build TIARCA Release`, `head_sha=06861d76c98682ca58036e849b0f9606a44a432c`,
  job `verify-reproducible` PASS e step `Compare APKs` PASS. La validazione nel
  nuovo workflow l’ha accettata; `verify-reproducible` è stato saltato.
- La run manuale autorizzata
  [53285262256](https://github.com/TIARCA/TIARCA/actions/runs/53285262256) ha
  risolto il tag al commit `06861d76c98682ca58036e849b0f9606a44a432c`. Il log
  del build firmato mostra checkout a quello SHA e `Welcome to Gradle 8.11.1!`.
- `Verify signing certificates` è PASS per Standard e F-Droid. Entrambi i
  certificati pubblici estratti sono
  `e2141ddf7765bfe99b0eb34cae636cefde0228aeeb1a100ddd8c9d6c8e7718a7`, uguale
  al pin atteso. `Verify distribution APKs`, generazione checksum e upload sono
  PASS.
- GitHub Release `v0.9.11` è pubblica con tutti e quattro gli asset attesi. I
  checksum scaricati sono PASS; entrambi gli APK pubblicati superano
  `apksigner verify` e hanno la fingerprint sopra indicata.
- La run `53285262256` termina comunque FAIL nel solo step `Verify published
  assets`: la risposta API elenca `TIARCA-fdroid-v0.9.11.apk` prima di
  `TIARCA-v0.9.11.apk`. I timestamp API mostrano però che gli asset Standard
  furono creati prima (10:37:01 UTC) degli asset F-Droid (10:37:06 UTC): l’ordine
  della lista API non è quello di creazione.
- L’updater legacy in `app/src/main/java/io/mrarm/irc/UpdateManager.java` non
  sceglie il primo APK. Scorre `assets` e seleziona il nome esatto
  `TIARCA-v<versione>.apk`; `isStandardApkAsset` esclude esplicitamente
  `TIARCA-fdroid-v<versione>.apk` e i checksum. Il test esistente
  `app/src/test/java/io/mrarm/irc/UpdateAssetSelectionTest.java` copre queste
  selezioni.
- Ho rimosso dal controllo `Verify published assets` la sola assunzione che il
  primo elemento APK dell’array API sia Standard. La verifica della presenza e
  dimensione di tutti e quattro gli asset, inclusi i nomi distinti Standard e
  F-Droid, resta invariata. Firma, fingerprint e controlli distributivi non
  sono stati toccati. Nessun APK o asset pubblicato è stato modificato.
- Non ho ripetuto il workflow release. Il test unitario mirato non è partito:
  il wrapper non ha potuto scaricare Gradle 8.11.1 perché l’ambiente locale non
  risolve `services.gradle.org` (`UnknownHostException`). Il criterio di
  selezione è stato verificato direttamente nel codice e nel test di regressione
  già presente.

Il certificato usato corrisponde al pin senza esporre materiale privato. Propongo
la chiusura di FDROID-03: il release FAIL storico era causato unicamente da un
controllo workflow che contraddiceva la selezione effettiva per nome usata
dall’updater; la release pubblicata e i suoi APK/checksum sono già stati
verificati. Il tag resta immutato.

## Bozza non pubblicata per MR F-Droid #48466

La MR è ancora aperta e non è stata modificata. La bozza resta subordinata alla
risoluzione della verifica dell’ordine degli asset. La metadata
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
