# DEV-3.2 — Consolidamento Cloud TIARCA esclusivamente JDK 21

## Stato e scope

Incarico collegato a DEV-3.1 (`DONE`, storico preservato) e DEV-JDK-21 (`DONE`). Acquisito su `feature/identity-engine-complete`, iniziale SHA `0b290fbf669ad1010958bea43661dfae1c5ed2f3`. Non sono stati modificati codice applicativo, routing PVT, workflow, `main`, versioni, tag o release. IE-01 è rimasto `SUSPENDED`; IE-02 non è stato acquisito.

## Implementazione locale e verifiche

File infrastrutturali proposti:

- `tools/codex_cloud_activate.sh`: unico helper di attivazione, JDK 21 only, con codici di errore distinti e proxy/truststore JVM derivati dall'ambiente;
- `tools/codex_cloud_provision.sh`: provisioning incrementale, checksum, versioni lette dal checkout, test JitPack e warm-up dei target;
- `tools/codex_cloud_install_config.sh`: entry point sottile che delega al provisioner del checkout, senza copia della logica;
- `tools/codex_cloud_start_skill.md`: Start Skill pronto da copiare, selezione esplicita del branch, attivazione helper e preflight read-only;
- `tools/codex_cloud_bootstrap.py` e `tools/test_codex_cloud_bootstrap.py`: requisiti Gradle/Android dal checkout e preflight che rifiuta JDK diverso da 21.

Prove sul runtime corrente:

| Criterio | Esito | Evidenza |
|---|---|---|
| JDK richiesto dalla toolchain | PASS | `java`/`javac` 21.0.13.1; Gradle JVM Temurin 21.0.13.1; attivazione con 17 restituisce exit code 2. |
| Preflight completo | PASS | `python3 tools/codex_cloud_bootstrap.py check --robolectric`. |
| chatlib offline | PASS | 85 test, 0 failure/error/skipped. |
| Standard offline/Robolectric | PASS | 1054 test, 0 failure/error/skipped. |
| F-Droid offline/Robolectric | PASS | 1054 test, 0 failure/error/skipped. |
| Compilazioni offline | PASS | `:app:assembleStandardDebug --offline` e `:app:assembleFdroidDebug --offline`. |
| Provisioning idempotente | PASS in questo runtime | Secondo avvio ha riusato JDK 21, Gradle 9.9.0, SDK, Robolectric e warm-up fingerprint; nessuna riga `INSTALL` né nuovo warm-up. |
| Install/Start/helper coerenti | PASS sul checkout; NON VERIFICATO nella configurazione Cloud | Install delega al provisioner; Start usa helper e check read-only; non duplicano la logica. `codex_cloud_install_config.sh --check-only` è passato da `/workspace` con 0 byte aggiunti. I campi Cloud non sono leggibili/applicabili dagli strumenti della chat. |
| JitPack/proxy/truststore | PASS nel runtime corrente | `curl https://jitpack.io/` HTTP 200; target Gradle online e offline PASS. JVM usa proxy host/porta e `/etc/ssl/certs/java/cacerts`; credenziali assenti dall'output e dai file. |
| Due sessioni Cloud indipendenti | BLOCKED | È disponibile un solo runtime; nessuna prova è stata eseguita in una seconda sessione. |

Warm-up online: `BUILD SUCCESSFUL` in 7m14s (112 task, 108 eseguiti e 4 up-to-date). Ripetizione offline: `BUILD SUCCESSFUL` in 21s (112 task, 8 eseguiti e 104 up-to-date). Provisioning completo, warm-up compreso: 586s. Il secondo provisioning ha verificato il fingerprint delle definizioni Gradle e ha saltato il warm-up.

Verifiche sintetiche helper/bootstrap: `tools/test_codex_cloud_bootstrap.py`, 22/22 PASS; lifecycle `tools/test_task_lifecycle.py`, 16/16 PASS e registro valido; `bash -n` sui tre script shell, `py_compile` dei due moduli Python e `git diff --check` PASS.

Conteggi correnti: chatlib 85; ciascun flavor app 1054. DEV-1.1 documenta 1044 per flavor in un checkout precedente JDK 17; SHA e sorgenti non coincidono, quindi la differenza di 10 non è attribuita alla migrazione. Il conteggio esatto della CI JDK-17 sul medesimo input non è disponibile e resta NON VERIFICATO. Nessun test è stato disabilitato o modificato.

## Spazio, download e cache

Prima: `/workspace/scratch/tiarca` assente (0 byte); filesystem con 61.087.744 byte usati e 7.910.047.744 byte disponibili. Dopo provisioning e secondo avvio, `du -sxB1` misura 6.067.580.928 byte (circa 5,65 GiB); filesystem con 6.423.080.960 byte usati e 1.548.054.528 byte disponibili. Le cifre filesystem e directory hanno ambiti diversi.

Il primo provisioning ha scaricato/risolto Temurin JDK 21 da release GitHub con SHA-256 pubblicato e verificato; Gradle 9.9.0 con SHA-256 wrapper `0b00b0ffe07c4d4789c12d4935a44a7057d55774b7540bd4a3f76f336deb177a`; Android Command-line Tools, platform-tools, platform 36, Build Tools 36.0.0, NDK 28.2.13676358, CMake 3.22.1; sei JAR Robolectric API 9, 13, 14, 15, 16 e 17 con gli SHA-256 del helper del repository; dipendenze Gradle/Maven, JUnit, Hamcrest e JitPack richieste dai target. La risoluzione online seguita dai target offline PASS verifica il riuso della cache. `api.adoptium.net` ha restituito HTTP 403 nella policy corrente; il fallback ha usato solo `github.com`, già autorizzato, con checksum pubblicato. Nessuna destinazione di rete è stata aggiunta. Il processo JDK 17 già presente in `/workspace/tiarca-lab` è rimasto intatto; il provisioner DEV-3.2 non l'ha installato né selezionato.

## Configurazione Cloud e impedimenti

Lo stato Cloud osservato è rimasto invariato: `spec_revision=1`, source configuration version `10df5f00c86f707671d9d81ed960712bb5046bf7faa7786461d31b0a130abbcd~cecfgver_ddbe84a880a88196bc8db5026657dca3`, rete restricted/enforced e `jitpack.io` già consentito. L'API espone stato e policy, ma non i campi Install script/Start Skill. Il desktop Cloud ha restituito `the gaas-browser node_repl sandbox cannot be disabled`; non è stata modificata la configurazione. Il record precedente resta attivo e costituisce il rollback conservato.

Runtime ID esposto: `ccarenv_b64_Y2NhcmVudl82NTZkZTNlMTAzZWM4MTkxYmJjMDE5Njg3ZjM1ZThkMg`. Un ID sessione distinto non è esposto. Non è stata creata una seconda sessione indipendente. I requisiti Java esterni del processo di pubblicazione F-Droid non sono stati ispezionati; il flavor F-Droid del checkout è stato compilato e testato offline con JDK 21.

## Passaggi necessari per completare DEV-3.2

1. Nel proprietario Cloud, esportare/conservare Install script e Start Skill correnti per rollback. Non cambiare la policy di rete.
2. Nella configurazione Snapshot Lab, incollare il contenuto completo di `tools/codex_cloud_install_config.sh` nel campo Install script e quello di `tools/codex_cloud_start_skill.md` nel campo Start Skill; applicare la configurazione e registrare il nuovo `source_config_version_id` effettivo.
3. Aprire due sessioni Cloud realmente indipendenti con quella revisione. Registrare entrambi gli ID, verificare preflight, JDK 21 e i tre target offline in entrambe, e verificare che una ripetizione del provisioning nella seconda sessione non scarichi né reinstalli componenti.
4. Confermare che la normale toolchain non produca errori DNS/proxy e solo allora chiudere il gate `sessions` e rivalutare lo stato lifecycle.

Fino a tali passaggi DEV-3.2 resta **BLOCKED**; i PASS locali sopra non certificano la configurazione effettiva di nuove sessioni Cloud.

## GitHub Actions sullo SHA implementazione

Gli esiti osservati sullo SHA `6b33073221d27835410125df51ef51c5ebefe118`:

- [CI #1799](https://github.com/TIARCA/TIARCA/actions/runs/52737059519) — SUCCESS; Android Standard, test F-Droid, test Standard e Native Lua PASS.
- [Repository audit #290](https://github.com/TIARCA/TIARCA/actions/runs/52737059525) — SUCCESS; lint Standard/F-Droid e audit immutable source inventory PASS.
- [Riproducibilità #972](https://github.com/TIARCA/TIARCA/actions/runs/52737059531) — SUCCESS; `classify` PASS e `audit` SKIPPED per riuso della prova classificata. Non è registrata come una nuova doppia build APK effettivamente eseguita.

Il report e la transizione lifecycle BLOCKED successivi sono soltanto documentazione/registro e non cambiano gli helper verificati sullo SHA sopra.
