# FDROID-02 — collaudo Android SimosNap

## Evidenza riportata dall’utente

Il collaudo funzionale Android è stato completato dall’utente. Nella conferma di upload SimosNap Media è comparso «invia il collegamento temporaneo a null»; upload e invio delle immagini hanno comunque funzionato. Modello del dispositivo, versione Android e build collaudata non sono stati comunicati.

## Correzione e CI

Il destinatario normalizzato condiviso dalla conferma e dall’azione di invio copre PVT e canale; un target assente interrompe l’invio diretto, mentre l’inserimento in bozza ha una conferma dedicata. Test di regressione per destinatario PVT, canale e assente sono inclusi.

- CI sul commit `1135142249d0d84c58f1bb8f39965db4cf46ce66`: run [53265100536](https://github.com/TIARCA/TIARCA/actions/runs/53265100536), PASS per Native Lua, Android Standard, Android F-Droid, build release e verifica distribuzione APK.
- Il workflow di riproducibilità [53265100559](https://github.com/TIARCA/TIARCA/actions/runs/53265100559) ha completato la classificazione; il job `audit` è stato `skipped`, quindi quel run non prova una riproducibilità APK diretta.
- Per richiesta utente, l’architettura dei consensi esterni F-Droid non è stata estesa al branch feature. Il branch usa `SharingSettings.uploadsEnabled` per mostrare/nascondere le azioni Simosnap.

La build locale ha usato il wrapper Gradle 9.9.0 del branch. Con JDK 21 e Android SDK selezionati correttamente, l’esecuzione offline si è fermata perché dipendenze Android/JUnit richieste non erano in cache; la CI ufficiale sullo SHA pubblicato ha completato i test.
