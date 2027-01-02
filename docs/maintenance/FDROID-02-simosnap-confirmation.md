# FDROID-02 — collaudo Android SimosNap

## Evidenza riportata dall’utente

Il collaudo funzionale Android è stato completato dall’utente. Nella conferma di upload SimosNap Media è comparso «invia il collegamento temporaneo a null»; upload e invio delle immagini hanno comunque funzionato. Modello del dispositivo, versione Android e build collaudata non sono stati comunicati.

## Correzione e verifiche locali

La conferma usa ora un destinatario normalizzato condiviso con l’azione di invio. Un destinatario PVT o canale viene mostrato e inoltrato con lo stesso valore; un destinatario assente non avvia un invio diretto e il percorso di inserimento in bozza mantiene il proprio testo di conferma. Sono stati aggiunti test di regressione per destinatario PVT, canale e assente.

Il collaudo Android dopo la correzione resta da effettuare. I test Gradle locali non sono partiti: il wrapper richiede Gradle 8.11.1, non presente nella cache; il runtime non risolve `services.gradle.org`. Non è stata avviata alcuna GitHub Action.

## Riproducibilità APK

La verifica locale di riproducibilità non è stata completata: non sono disponibili APK prodotti per questi commit e manca la distribuzione Gradle richiesta. Le build Standard/F-Droid indipendenti e il confronto SHA-256 restano da eseguire in un ambiente con dipendenze disponibili.
