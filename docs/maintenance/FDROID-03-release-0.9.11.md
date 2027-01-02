# FDROID-03 — Pubblicazione maintenance v0.9.11

## Lifecycle

- Stato: `IN_PROGRESS`
- Branch autorizzato: `maintenance/fdroid-0.9.10`
- Base live verificata: `d8c7fa155cbfb55ed259b3b2e4bc893d44c1d4cd`
- FDROID-01 e FDROID-02: `DONE`

## Controlli preliminari

- Il branch maintenance era pulito e allineato al remoto prima delle modifiche.
- Versione corrente: `versionName 0.9.10`, `versionCode 91000`.
- Il tag `v0.9.10` esiste; `v0.9.11` e la release GitHub `v0.9.11` non esistono.
- MR F-Droid #48466 è aperta su GitLab, source branch `io.tiarca.irc`, target
  `master`; l'ultima pipeline osservata è riuscita. La MR non è stata modificata.
- Il code `91100` non compare nella metadata corrente della MR, che registra
  `0.9.10` / `91000`; non risulta una release/tag `v0.9.11` concorrente.
- Il workflow maintenance `.github/workflows/release.yml` pubblica gli asset
  `TIARCA-v0.9.11.apk` e `TIARCA-fdroid-v0.9.11.apk`; il secondo è il nome da
  usare nella proposta metadata F-Droid.

## Perimetro

Aggiornare `versionName` / `versionCode`, changelog, Fastlane e README sincronizzato.
Documentare con chiarezza che le integrazioni esterne facoltative nel build F-Droid
sono spente per impostazione predefinita, attivabili separatamente e non necessarie
per il normale funzionamento IRC. Non introdurre `NonFreeNet` nella proposta;
chiedere ai maintainer di rivalutare la classificazione.

La CI ufficiale verrà lanciata una sola volta sul commit pubblicato definitivo.
Il tag `v0.9.11` dovrà puntare esattamente a quel commit; il relativo push avvierà
automaticamente il workflow release maintenance. Non avviare manualmente il workflow
release e non creare manualmente una GitHub Release.

La proposta per MR #48466 e il messaggio ai maintainer restano da preparare dopo il
successo della release, senza pubblicarli prima dell'approvazione utente.
