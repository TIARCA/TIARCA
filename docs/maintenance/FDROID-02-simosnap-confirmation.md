# FDROID-02 — collaudo Android SimosNap

## Evidenza riportata dall’utente

Il collaudo funzionale Android è stato completato dall’utente. Nella conferma di upload SimosNap Media è comparso «invia il collegamento temporaneo a null»; upload e invio delle immagini hanno comunque funzionato. Modello del dispositivo, versione Android e build collaudata non sono stati comunicati.

## Correzione e CI

Il destinatario normalizzato condiviso dalla conferma e dall’azione di invio copre PVT e canale; un target assente interrompe l’invio diretto, mentre l’inserimento in bozza ha una conferma dedicata. Test di regressione per destinatario PVT, canale e assente sono inclusi.

- CI sul commit finale `1282cb0006692788ef5295bb40fef0d09bd2b451`: run [53266236373](https://github.com/TIARCA/TIARCA/actions/runs/53266236373), PASS per test/build/verifica distribuzione Standard e F-Droid.
- Il gate F-Droid `SIMOSNAP_MEDIA` e il relativo test di consenso restano presenti; il test suite F-Droid è PASS nello stesso run.
- Nessuna Candidate è stata avviata.

## Riproducibilità APK

Nel job `reproducible-release-apks` del run [53266236373](https://github.com/TIARCA/TIARCA/actions/runs/53266236373) sono stati costruiti due APK release indipendenti per flavor e confrontati direttamente con `cmp` (senza confronto di ZIP artifact). Entrambi i confronti sono PASS:

| Flavor | SHA-256 dei due APK identici |
| --- | --- |
| Standard | `7b6bcd477d3fe5bb944fec2397190271f17210b8f5ac25580e71f83a33c566d8` |
| F-Droid | `ef37930588b721ca61716c8821dccf625e5ed19274f4ce78b52574d62229c90e` |

Il job deterministico è stato aggiunto a `ci.yml` ed è limitato al dispatch sul branch `maintenance/fdroid-0.9.10`.
