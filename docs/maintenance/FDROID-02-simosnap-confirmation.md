# FDROID-02 — collaudo Android SimosNap

## Evidenza riportata dall’utente

Il collaudo funzionale Android è stato completato dall’utente. Nella conferma di upload SimosNap Media è comparso «invia il collegamento temporaneo a null»; upload e invio delle immagini hanno comunque funzionato. Modello del dispositivo, versione Android e build collaudata non sono stati comunicati.

## Correzione e CI

Il destinatario normalizzato condiviso dalla conferma e dall’azione di invio copre PVT e canale; un target assente interrompe l’invio diretto, mentre l’inserimento in bozza ha una conferma dedicata. Test di regressione per destinatario PVT, canale e assente sono inclusi.

- CI sul commit finale `1282cb0006692788ef5295bb40fef0d09bd2b451`: run [53266236373](https://github.com/TIARCA/TIARCA/actions/runs/53266236373), PASS per test/build/verifica distribuzione Standard e F-Droid.
- Il gate F-Droid `SIMOSNAP_MEDIA` e il relativo test di consenso restano presenti; il test suite F-Droid è PASS nello stesso run.
- La Candidate maintenance è stata generata e verificata: run
  [53269594384](https://github.com/TIARCA/TIARCA/actions/runs/53269594384), PASS
  sullo SHA `0e063890ef389b3c95e53ff811c8955924fd8809`. Artifact
  `TIARCA-candidate-0e063890ef389b3c95e53ff811c8955924fd8809` disponibile.

## Riproducibilità APK

Nel job `reproducible-release-apks` del run [53266236373](https://github.com/TIARCA/TIARCA/actions/runs/53266236373) sono stati costruiti due APK release indipendenti per flavor e confrontati direttamente con `cmp` (senza confronto di ZIP artifact). Entrambi i confronti sono PASS:

| Flavor | SHA-256 dei due APK identici |
| --- | --- |
| Standard | `7b6bcd477d3fe5bb944fec2397190271f17210b8f5ac25580e71f83a33c566d8` |
| F-Droid | `ef37930588b721ca61716c8821dccf625e5ed19274f4ce78b52574d62229c90e` |

Il job deterministico è stato aggiunto a `ci.yml` ed è limitato al dispatch sul branch `maintenance/fdroid-0.9.10`.

## Lifecycle maintenance

FDROID-02 resta `IN_PROGRESS` sul branch `maintenance/fdroid-0.9.10`. Il
collaudo Android conclusivo della correzione del destinatario `null` è ancora
pendente; la conferma dell’upload, il destinatario effettivo e il consenso
F-Droid devono essere verificati sul dispositivo prima di chiudere l’incarico.
Non viene importato in questo branch il lifecycle del branch feature.

La Candidate autorizzata è stata avviata sullo SHA esatto
`0e063890ef389b3c95e53ff811c8955924fd8809`: run
[53269594384](https://github.com/TIARCA/TIARCA/actions/runs/53269594384),
con build e verifica distribuzione PASS. L’artifact
`TIARCA-candidate-0e063890ef389b3c95e53ff811c8955924fd8809` è stato caricato.
Il dispatch è senza input perché la definizione workflow riconosciuta da
GitHub non accetta input; la run usa il ref maintenance richiesto.

## Collaudo Android conclusivo e chiusura

L’utente conferma **6/6 PASS** sulla Candidate maintenance del commit
`0e063890ef389b3c95e53ff811c8955924fd8809`, run
[53269594384](https://github.com/TIARCA/TIARCA/actions/runs/53269594384):

1. destinatario PVT corretto nella conferma;
2. destinatario canale corretto nella conferma;
3. collegamento inviato effettivamente in PVT;
4. collegamento inviato effettivamente nel canale;
5. upload bloccato con consenso SimosNap Media revocato;
6. funzionalità ripristinata riattivando il consenso.

FDROID-02 è **DONE** sul lifecycle maintenance. La chiusura riguarda questo
branch e la Candidate indicata; il lifecycle feature rimane separato.
