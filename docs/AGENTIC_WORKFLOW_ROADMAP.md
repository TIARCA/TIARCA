# Roadmap del workflow di sviluppo assistito — TIARCA

Stato DEV-0: baseline documentale consolidata, 28 dicembre 2026.
Snapshot analizzato: `b2111e03c1d7da465c43bc731f685322e9333cab`, branch `feature/identity-engine-complete`, PR #346 draft.
Main osservato: `820a3451768e47ed4647acff700f1f7199cfd30d`; versione 0.9.10 (91000), ultimo tag/release stabile v0.9.10 nella ricognizione precedente.

## Scopo e vincoli

Ridurre il lavoro ripetuto e il consumo di contesto/quota durante lo sviluppo, non ridurre i controlli di correttezza. Questa è una roadmap del **metodo**, non un nuovo piano funzionale: [TIARCA leggera](lua/NATIVE_CLEANUP_ROADMAP.md) resta autorevole; [coordinamento](audit/COORDINATION.md), [CPU Lua/AutoMod](AUTOMOD_CPU_ROADMAP.md) e [registro dei lavori sospesi](SUSPENDED_WORK_REGISTER.md) conservano rispettivamente vincoli, piano settoriale e stato delle attività. Nessuna attività funzionale viene riattivata automaticamente.

Rispettare [AGENTS.md](../AGENTS.md): un writer, controllare HEAD e parent atteso, aggiornamento fast-forward senza force; branch e PR esistenti, nessun merge, Candidate, modifica main, versione, tag o release senza autorizzazione. Non cancellare job. Rispettare privacy/consensi, separazione PVT, criteri Identity Engine, FIFO e recupero durabile delle sanzioni prima degli effetti IRC, Standard/F-Droid e riproducibilità. Non ripristinare per inerzia il vecchio watchdog né le attestazioni individuali dell'audit storico.

## Ricognizione comparativa

| Federica: infrastruttura esistente consultata | Adattamento TIARCA |
|---|---|
| AGENTS.md, .codex/config.toml, docs/AGENTIC_WORKFLOW_ROADMAP.md | Protocollo breve, profilo esplicito, escalation autorizzata; non copiare il branch di destinazione né assumere che il modello di Federica sia disponibile. |
| CURRENT_TASK, TASK_REGISTER, check_task_register.py, task_lifecycle.py, validate_planning.py | Una sola attività in corso, ID e stati validabili, checkpoint SHA/diff/azione successiva, blocco delle collisioni. |
| preflight.py, test_inventory.json | Inventario test e invarianti TIARCA, riuso degli strumenti Gradle, audit, Lua e benchmark effettivamente presenti. |
| context_pack.py | Pacchetti mirati a Java, risorse XML, C/JNI, Lua, Gradle, test e docs; Kotlin di produzione non attivo nello snapshot. |
| diagnose_failure.py | Sintesi errori CI con riferimenti precisi, senza rileggere log completi o ripetere job verdi. |

Fonte: ricognizione dei repository GitHub TIARCA/TIARCA e tuxnowar/Federica precedente a DEV-0. Federica DEV-4 ha riportato riduzione del volume delle letture di orientamento 89,9–99,8% in tre scenari (3/3, nessuna omissione rilevata nei casi provati); non è una misura di quota, non è un risultato TIARCA e non è una promessa. Federica usa gpt-6-luna/medium come configurazione di riferimento, da verificare prima di un eventuale adattamento.

TIARCA già possiede `tools/ci_gradle.py`, `install_pinned_gradle.sh`, `prepare_robolectric_jars.sh`, `repository_audit.py`, `ci_lua_stress.py`, `ci_reproducibility.py`, `identity_replay.py`, `perf_irc_fixture.py`, `run_android_benchmark.py`, `summarize_automod_v2.py` e workflow dedicati. CI riusa Gradle/Robolectric verificati, raggruppa invocazioni Gradle e può riusare prova Lua stress per PR con fingerprint esatto. Non sostituire strumenti funzionanti con duplicati. Gradle CI 9.9.0, JDK CI 21, sorgenti app Java 17 e chatlib Java 8, SDK 36/min 28, NDK 28.2.13676358, CMake 3.22.1, Robolectric 4.17 nella ricognizione; sempre verificare live se rilevanti.

## Fasi DEV

| ID | Stato | Deliverable e criterio di accettazione |
|---|---|---|
| DEV-0 | Completato documentale | Baseline SHA, inventario funzionale con evidenze/limiti, benchmark già eseguiti recuperati, confronto Federica e piano. Solo documenti. |
| DEV-1 | DONE | Bootstrap branch-dinamico e protezioni Git verificati; configurazione pubblicata e sessione indipendente riferita dall'utente con helper corrispondenti byte per byte, branch autorizzato e worktree pulito. CI sullo SHA di codice `04cbd219` PASS. |
| DEV-1.1 | DONE | In una root inizialmente vuota nello stesso ambiente Cloud: provisioning dei payload locali verificati, licenze e integrità PASS; cache Robolectric scaricata e SHA-256 verificata; preflight completo PASS; seconda esecuzione senza reinstallazioni; ripristino selettivo di un JAR PASS; Gradle ufficiale riusa archivio/distribuzione verificati senza download duplicato. La persistenza tra sessioni resta un controllo operativo separato per DEV-2. |
| DEV-2 | DONE | Contratto, registro autorevole, lifecycle deterministico e validatore verificati; chiusura ed evidenze nel registro `docs/tasks/registry.json`, istruzioni in `docs/tasks/README.md`. DEV-3 e le attività funzionali restano non autorizzati/sospesi. |
| DEV-3 | DONE | Inventario test/invarianti, selezione d'impatto fail-closed, riuso prove per SHA/fingerprint esatti e test sintetici integrati in CI. |
| DEV-3.1 | DONE con criteri residui riesaminati | Revisione autorizzata ed evidenze disponibili documentate; recepimento automatico Start Skill, esecuzione integrale del nuovo Install script e persistenza cache fra sessioni restano NON VERIFICATI. |
| DEV-JDK-21 | DONE | Workflow Standard/F-Droid/audit/reproducibility validati con JDK 21; sorgenti app Java 17 e chatlib Java 8 invariati. |
| DEV-3.2 | BLOCKED | Provisioning JDK 21, preflight, test/build offline e idempotenza PASS nel runtime corrente; configurazione Install/Start Cloud non accessibile e due sessioni indipendenti NON VERIFICATE. Dettagli e passaggi residui in `docs/tasks/DEV-3.2.md`. |
| DEV-4 | DONE | Context pack TIARCA e tre confronti misurati documentati; test mirati e CI completa PASS sul commit pubblicato. |
| DEV-5 | DONE | Diagnostica compatta deterministica, test sintetici e casi CI reali; log/artifact referenziati, misure e limiti documentati; CI completa PASS sullo SHA pubblicato. |
| DEV-6 | DONE | Collaudo integrato simulato su Identity/PVT, AutoMod/Lua e preset; confronto misurabile limitato ai dati DEV-4/5; residui, procedura operativa e proposta di ripresa registrati qui e nel registro autorevole. |

DEV-2 definisce le fonti autorevoli: `docs/tasks/registry.json` possiede contratto, stato, autorizzazione, checkpoint, evidenze e impedimenti; questa roadmap possiede obiettivi e sequenza delle fasi metodo; `docs/SUSPENDED_WORK_REGISTER.md` conserva evidenze tecniche e stato sorgente degli interventi funzionali sospesi. La conclusione non promuove o autorizza automaticamente un incarico successivo. Non implementare tutte le fasi in un solo blocco; ciascuna ha perimetro e verifica autonomi. Prima di ogni fase leggere solo AGENTS, coordinamento, registro/attività e sorgenti pertinenti; acquisire lo stato GitHub live con una lettura mirata; riusare evidenze immutabili legate a SHA e input, non la memoria come stato corrente. Evitare scansioni e log integrali; filtrare prima di trasmettere al modello; eseguire analisi ripetibili con script. Conservare checkpoint e riferimenti invece di riscrivere riassunti interi. Escalare solo quando mancano evidenze, l'architettura è ambigua o il rischio richiede controllo più profondo; non cambiare autonomamente modello/effort. Alla chiusura: parent/HEAD, file modificati, test effettivi e non verificati, prossimo passo. Misurare letture, byte, comandi, tempo e ripetizioni; quota effettiva solo se osservabile.

## Chiusura DEV-2

DEV-2 è concluso sul branch `feature/identity-engine-complete`. Contratto e lifecycle standard-library, fixture sintetiche, protezione da revisioni/lock concorrenti e gate CI sono descritti in `docs/tasks/README.md`; il registro contiene la conclusione con evidenza per ogni criterio. La suite lifecycle conta 10 test e il validatore copre 23 incarichi (DEV-0/1/1.1 DONE, DEV-2 DONE, DEV-3–6 QUEUED e 15 interventi funzionali SUSPENDED). Nessun task successivo è autorizzato automaticamente.

CI sul commit di implementazione `ba4033fdba12e66eb8a8e630b4e7c9520cb1ca89`: workflow CI [52527875503](https://github.com/TIARCA/TIARCA/actions/runs/52527875503) PASS, audit repository [52527875533](https://github.com/TIARCA/TIARCA/actions/runs/52527875533) PASS e riproducibilità [52527875565](https://github.com/TIARCA/TIARCA/actions/runs/52527875565) PASS. La chiusura è registrata con revisione successiva nel registro.

## Chiusura DEV-3 — inventario e selezione delle verifiche

Sul branch autorizzato `feature/identity-engine-complete`, DEV-3 aggiunge `docs/tasks/test_inventory.json` e `tools/preflight.py`. Il selettore mappa i percorsi modificati a invarianti e comandi dei workflow correnti; percorsi non mappati, base non risolvibili o cambi a build/workflow richiedono il gate completo. Le prove PASS sono candidabili al riuso solo quando SHA, fingerprint dell'input e riferimento coincidono; il tool non esegue né salta test. I soli cambi al registro selezionano i test lifecycle, non la suite Android.

| Criterio/verifica | Esito | Evidenza |
|---|---|---|
| Inventario e impatto | PASS | `docs/tasks/test_inventory.json`, `tools/preflight.py`; il piano live contro `origin/main` ha identificato i percorsi e richiesto il gate CI completo per il diff ampio del branch. |
| Test di selezione e riuso prove | PASS | `python3 tools/test_preflight.py`: 6/6 casi sintetici, inclusi selezione, file sconosciuti, cambi al solo registro, documentazione da revisionare, fallback completo e SHA/fingerprint non corrispondenti. Il test è aggiunto al job Standard di `.github/workflows/ci.yml`. |
| Integrità del checkpoint | PASS | Corretta la conservazione degli spazi iniziali nell'output `git status`; la regressione `tools/test_task_lifecycle.py` verifica il percorso `.github/workflows/ci.yml`, la colonna di stato e il digest. Suite lifecycle: 11/11. |
| Verifica workflow attuale | PASS | Confrontati comandi e gate con `.github/workflows/ci.yml`, `repository-audit.yml` e `reproducible-audit.yml`; il preflight seleziona il gate completo per modifiche alla configurazione CI. |
| Lifecycle | PASS | `python3 tools/task_lifecycle.py validate`: 23 incarichi validi, DEV-3 attivo durante l'esecuzione; nessun altro incarico attivato. |
| Helper persistenti | DIVERGENZA OSSERVATA | `activate.sh` e `provision.sh` in `/workspace/scratch/tiarca` differiscono dai file correnti nel repository; `proxy-options.py` coincide. Nessun helper persistente è stato sovrascritto. |
| Preflight toolchain read-only | PASS parziale | Dopo l'attivazione JDK 17, `python3 tools/codex_cloud_bootstrap.py check` passa. `check --robolectric` segnala che la cache Robolectric verificata non è presente; nessun setup o download è stato avviato. |
| Persistenza cache fra sessioni | NON VERIFICATO | La cache attesa non è presente nel runtime corrente. Lo stato Cloud indica che l'istanza usa la configurazione pubblicata corrente, ma non espone l'identità della sessione precedente; non è possibile stabilire se questa sia effettivamente indipendente né attribuire la cache mancante a una mancata persistenza. |

Non sono state avviate sessioni dedicate, non sono stati ripetuti i collaudi DEV-1.1, e non sono stati attivati DEV-4 o incarichi funzionali sospesi. Nessun sorgente applicativo, versione, tag, release o `main` è stato modificato.

## Chiusura DEV-1 / DEV-1.1 — 29 dicembre 2026

Branch autorizzato per il solo incarico: `feature/identity-engine-complete`. La sessione Cloud era iniziata sul branch `work` (`1acd5e3c`), che non conteneva la roadmap né gli script; il branch remoto autorizzato era `fea2515b` e aveva la PR draft #346. Il lavoro precedente è stato recuperato, non ricreato da zero. Nessun file applicativo o versione app modificati.

| Verifica | Esito | Evidenza |
|---|---|---|
| Recupero requisiti reali da progetto/CI | PASS | Java 17, Gradle 9.9.0, SDK 36, Build Tools 36.0.0, NDK 28.2.13676358, CMake 3.22.1, Robolectric 4.17; `app/build.gradle`, wrapper e workflow CI. |
| Bootstrap esplicito, branch omesso, branch dirty/divergente/avanti | PASS | `tools/test_codex_cloud_bootstrap.py`: 20 test sintetici, inclusi elenco branch remoti, collisione worktree e rifiuto senza eliminare modifiche. |
| Install/check incrementale e Gradle `GRADLE_HOME` | PASS | Test sintetici per riparazione selettiva e riuso Gradle; `codex_cloud_install_config.sh --check-only` riusa JDK 17/21 e Gradle SHA-256; preflight live con Start activation PASS. |
| Provisioning toolchain nel runtime attuale | PASS | JDK 17/21, SDK, platform, Build Tools, NDK, CMake e licenze esistenti riusati; setup Robolectric iniziale 228,2 s. |
| Secondo setup, nessun download/reinstall | PASS | 7,5 s; output `verified cache reused`, nessun componente installato/scaricato. |
| Robolectric checksum | PASS | 4 JAR verificati via helper esistente, circa 584 MiB. |
| Variabili/proxy nel processo avviato | PASS | `activate.sh 17` ripristina i percorsi; Gradle ha usato il proxy e il mirror Maven iniziale. |
| Risoluzione dipendenze Gradle e test Android | PASS | `python3 tools/ci_gradle.py :app:testStandardDebugUnitTest :app:testFdroidDebugUnitTest`: BUILD SUCCESSFUL in 10m48s; 1.044 test per flavor, 0 failure/error/skipped. Cache Gradle/Maven circa 1,4 GiB. |
| Pubblicazione Config Cloud e avvio indipendente | NON VERIFICATO | Strumenti disponibili espongono solo lo stato/patch dell'istanza corrente, non la configurazione sorgente o pubblicazione; nuovi ambienti non provati. |
| CI sullo SHA applicabile | PASS | CI run [52506571330](https://github.com/TIARCA/TIARCA/actions/runs/52506571330) completata con successo sul commit `63344952b9f3200778c6f316fc6db0b4111104aa`: Android Standard/F-Droid, test, build release, verifica APK, OSV e Native Lua PASS. Audit [52506571334](https://github.com/TIARCA/TIARCA/actions/runs/52506571334) e riproducibilità [52506571403](https://github.com/TIARCA/TIARCA/actions/runs/52506571403) PASS. |

Correzioni recuperate e applicate: rilevamento della distribuzione Gradle via `GRADLE_HOME` (il precedente codice controllava solo PATH/cache wrapper e avrebbe scaricato di nuovo); verifica di Build Tools, SDK platform, NDK/CMake e licenze; installazione dei soli pacchetti mancanti/non validi; accettazione automatica delle licenze Android autorizzata; elenco dei branch remoti quando `--branch` manca; esecuzione dell'helper Robolectric tramite `bash` perché non è eseguibile nel checkout. Nessun aggiornamento dipendenze o cache esistente.

Commit pertinenti: `49ff691e` (bootstrap, test e script integrale Cloud), `70759825` (evidenze) e `63344952` (isolamento fixture da GRADLE_HOME ereditato). Branch della PR draft #346; default branch `main` a `820a3451`, release/tag stabile `v0.9.10`, nessun issue aperto trovato per DEV-1. CI, audit e riproducibilità sui nuovi SHA sono PASS come sopra.

Stato registrato al precedente checkpoint: **DEV-1 BLOCKED**, **DEV-1.1 BLOCKED** in attesa della pubblicazione Cloud e del nuovo avvio. Questo checkpoint è superato dagli esiti del collaudo finale riportati sotto. DEV-2 resta in attesa di autorizzazione.

## Collaudo finale — cache Robolectric e sessione Cloud

Ricognizione su `feature/identity-engine-complete`, HEAD `04cbd219a150ae04fa2d206ac83e4a833c179b6a`, worktree pulito. `origin/feature/identity-engine-complete` coincide con HEAD; `main` è `820a3451768e47ed4647acff700f1f7199cfd30d`; PR #346 è OPEN/DRAFT. Release `v0.9.10`, `versionName 0.9.10`, `versionCode 91000`, nessun issue aperto corrispondente. CI run [52507794559](https://github.com/TIARCA/TIARCA/actions/runs/52507794559), audit [52507794582](https://github.com/TIARCA/TIARCA/actions/runs/52507794582) e riproducibilità [52507794552](https://github.com/TIARCA/TIARCA/actions/runs/52507794552) sono PASS sullo SHA `04cbd219`.

| Verifica residua | Esito | Evidenza |
|---|---|---|
| Script Install persistiti byte per byte | PASS | `cmp` ha confermato uguaglianza di `provision.sh`, `activate.sh` e `proxy-options.py` sotto `/workspace/scratch/tiarca` con i tre helper nel checkout. |
| JDK 17/21, Gradle, SDK, NDK, CMake, licenze | PASS | Activation JDK 17/21; Gradle 9.9.0; SDK `/workspace/scratch/tiarca/android-sdk`, piattaforma 36, Build Tools 36.0.0, NDK 28.2.13676358, CMake 3.22.1 e licenze accettate. `check` con JDK 21 PASS. |
| Cache Robolectric Java 17 e checksum | PASS | Quattro JAR presenti in `$GRADLE_USER_HOME/tiarca/robolectric`; tutti i SHA-256 corrispondono a `tools/prepare_robolectric_jars.sh`; totale 621.149.371 byte. Timestamp osservati 10:37–10:40 UTC del 29 dicembre. |
| Preflight completo senza rete/installazione | PASS | Dopo `source /workspace/scratch/tiarca/activate.sh 17` e `ROBOLECTRIC_DEPENDENCY_DIR=$GRADLE_USER_HOME/tiarca/robolectric`, `python3 tools/codex_cloud_bootstrap.py check --robolectric` ha restituito `PASS preflight`. Il percorso `check` è read-only e non invoca downloader o sdkmanager. |
| Download cache in sessione indipendente | PASS con evidenza riferita | L'utente riferisce che una sessione indipendente ha scaricato i JAR mancanti; i quattro file con timestamp successivi sono ora presenti e checksum-validi in questa istanza. Non è stato possibile leggere direttamente la conversazione linkata né associare un environment ID alla sessione citata. |
| Versione Cloud usata dal runtime attuale | NON VERIFICATO per la sessione pubblicata | API Cloud: latest published config `...f139ee4472908197a57f44c05f5b0a96`, source config di questo runtime `...6b3372556fd881978e4f559f5120e759`; la sessione corrente è quindi stata avviata da una versione precedente. L'utente riferisce che una sessione nuova ha verificato la configurazione aggiornata; questa prova non è leggibile da qui. |
| Provisioning in root isolata senza componenti | NON VERIFICATO | Non eseguito: gli script esistenti hanno base fissata a `/workspace/scratch/tiarca`; nessun runner isolato o snapshot separato è disponibile in questa sessione. La precedente misura 228,2 s / 7,5 s resta prova sullo stesso ambiente, non equivale a un cold start isolato. |

Durante una verifica diagnostica è stato invocato una volta `./gradlew --version`: il wrapper ha scaricato Gradle 9.9.0 perché il suo `wrapper/dists` non conteneva la distribuzione, sebbene Gradle fosse già disponibile in `GRADLE_HOME`. Il download è terminato e il wrapper cache ora contiene la distribuzione; byte trasferiti non misurati. Questo non è stato il preflight read-only e non ha reinstallato SDK/JDK/Robolectric. La CI sullo SHA corrente ha inoltre passato gli step di install Gradle verificato e preparazione Robolectric.

Stato registrato al checkpoint precedente: **DEV-1 DONE**, **DEV-1.1 BLOCKED**. Il collaudo isolato e i relativi esiti sono aggiornati nel checkpoint successivo. Nessun file applicativo è stato modificato. DEV-2 resta in attesa di autorizzazione.

## Chiusura DEV-1.1 — provisioning isolato

Il criterio non richiede un secondo ambiente Cloud. È sufficiente una root inizialmente vuota creata nel TIARCA Cloud corrente, popolata con payload già verificati mediante copie hardlink isolate, quindi collaudata end-to-end. La verifica di persistenza tra sessioni non è un gate DEV-1.1 e va eseguita durante un incarico ordinario DEV-2, senza avviare sessioni dedicate.

| Controllo | Esito | Evidenza |
|---|---|---|
| Provisioning in root isolata | PASS | `/workspace/scratch/tiarca-dev1.1-isolated`, verificata vuota alla creazione; SDK, JDK e Gradle riusati tramite hardlink dei payload locali verificati. Prima esecuzione 3,1 s; seconda 5,1 s. Requisiti letti dal checkout `c603cc8b3bb33ba13e3674dfff03eeb6deb863d2`. |
| Componenti, licenze, integrità e attivazione | PASS | JDK 17/21, Gradle 9.9.0 SHA-256 `0b00b0…deb177a`, SDK 36, Build Tools 36.0.0, NDK 28.2.13676358, CMake 3.22.1 e licenza Android riutilizzati/verificati; attivazione JDK 17 e `--check-only` PASS. Nessuna reinstallazione SDK/JDK/Gradle. |
| Wrapper Gradle ufficiale | PASS dopo correzione | `GRADLE_HOME` da solo non viene consultato dal wrapper. Il provisioning crea nel layout canonico `wrapper/dists` link all'archivio verificato e alla distribuzione esistente, con marker solo dopo la verifica SHA-256; `./gradlew --version` PASS in 1,5 s senza download e senza copia della distribuzione. Un primo tentativo solo con link alla directory ha scaricato 129 MiB nel root temporaneo; quel percorso è stato rimosso e il test finale con archivio+distribuzione linkati ha avuto zero download. |
| Cache Robolectric | PASS | Nessun JAR era presente nella cache live all'inizio. Quattro JAR scaricati dalla mirror Maven e verificati SHA-256 in 278,8 s; primo preflight isolato PASS. Secondo setup 4,4 s, zero download. Rimosso un solo JAR nel root temporaneo e ripristinato selettivamente in 70,9 s; gli altri tre sono stati riusati. Gli stessi quattro payload verificati sono stati copiati localmente nella cache operativa attiva; preflight live PASS. |
| Download | PASS | Setup Robolectric: 4 JAR (circa 584 MiB) iniziali e 1 JAR per il ripristino. Nessun download di JDK, SDK, Build Tools, NDK, CMake o Gradle provisioning. Il tentativo wrapper non corretto ha trasferito 129 MiB aggiuntivi solo nel root temporaneo, poi eliminati assieme alla cache di prova; configurazione finale senza duplicati. |
| Test/CI pertinente | PASS locale; GitHub CI NON ESEGUITA | `python3 tools/test_codex_cloud_bootstrap.py` (20/20, stesso comando dello step CI Standard), `bash -n` sugli script e `git diff --check`: PASS. Nessun workflow GitHub associato al commit dopo push; non esiste una PR aperta per questo branch e `ci.yml` non esegue su push ai branch feature. |
| Persistenza tra sessioni | NON VERIFICATO | L'identità di sessione indipendente e la persistenza effettiva non sono dimostrabili dalla telemetria disponibile. Controllare nel prossimo incarico ordinario DEV-2, senza sessione dedicata. |

DEV-1 resta **DONE**; DEV-1.1 è **DONE**. Non avviare DEV-2 senza autorizzazione separata.

## Baseline verificata — benchmark esistenti

Run del 24 dicembre 2026 sullo stesso SHA `b2111e03c1d7da465c43bc731f685322e9333cab`:
[CI #1759](https://github.com/TIARCA/TIARCA/actions/runs/51577297509), [audit #250](https://github.com/TIARCA/TIARCA/actions/runs/51577297363), [riproducibilità](https://github.com/TIARCA/TIARCA/actions/runs/51577297296), [V1](https://github.com/TIARCA/TIARCA/actions/runs/51577290109), [V2](https://github.com/TIARCA/TIARCA/actions/runs/51577290315): SUCCESS a livello run nella ricognizione (non attestazione di ogni step o nuova doppia build).

DEV-0 ha scaricato e verificato l'integrità ZIP di 9 artifact; estratti esclusivamente i 40 `result.json`, senza lanciare benchmark. Tutti riportano source identico, device emulator Android 15 x86_64, variante fdroidDebug, Harvester disattivato. Per V2, stesso workload SHA256 tra le quattro configurazioni di ogni profilo. Artifact (scadenza osservata 23 gennaio 2027); ID e run consentono il recupero finché disponibili.

CPU = `cpu.total_pct` del processo app + sandbox nella finestra di carico osservata; percentuali arrotondate a due decimali, BG = background, FG = foreground, NS = senza script, AM = AutoMod. Latenza AM = stima wire-to-completion p95/max in secondi, non tempo di effettiva sanzione IRC. Durata nominale fixture e conteggio eventi per scenario. Le misure BG/FG sono esecuzioni distinte, non repliche.

| V2 profilo / artifact ID | Eventi / durata (rate/s) | CPU BG NS / AM (%) | CPU FG NS / AM (%) | Latenza AM BG p95/max s | Latenza AM FG p95/max s |
|---|---:|---:|---:|---:|---:|
| Normal / 17765942717 | 30 / 60 s (0,5) | 0,29 / 0,70 | 1,65 / 1,99 | 0,75 / 0,76 | 0,80 / 0,80 |
| Hour2x / 17766970403 | 86 / 60 s (1,43) | 0,43 / 1,37 | 2,24 / 3,21 | 0,75 / 0,77 | 0,76 / 0,78 |
| Minute / 17766126395 | 192 / 60 s (3,2) | 0,86 / 2,95 | 4,07 / 5,78 | 0,82 / 0,90 | 0,82 / 0,86 |
| Burst1 / 17765641525 | 16 / 1 s (16) | 3,01 / 5,96 | 21,99 / 26,92 | 0,75 / 0,75 | 0,77 / 0,77 |
| Burst5 / 17764774734 | 40 / 5 s (8) | 1,86 / 5,97 | 13,84 / 15,83 | 0,76 / 0,78 | 0,79 / 0,79 |
| Burst10 / 17765942354 | 62 / 10 s (6,2) | 1,56 / 5,82 | 10,20 / 14,39 | 0,82 / 0,84 | 0,83 / 0,84 |
| Burst30 / 17765173139 | 150 / 30 s (5) | 1,18 / 4,71 | 7,29 / 9,94 | 0,84 / 0,92 | 0,85 / 0,86 |
| Sustained / 17766872080 | 694 / 300 s (2,31) | 0,68 / 2,28 | 3,09 / 4,63 | 0,83 / 2,12 | 0,84 / 0,86 |

V2: 32/32 passed, 5080/5080 messaggi numerati attesi osservati e persistiti, zero duplicati; 2540/2540 completamenti AutoMod, zero stime oltre 30 s. Normal +0,41 punti percentuali BG e +0,34 FG; Sustained +1,60 BG e +1,54 FG. Su Normal BG AM: 3 flush / 30 campioni, 31 chiamate cancellazione FIFO / 31 righe; Sustained BG AM: 11/694 e 699/699. Burst30 BG AM: 2/150 e 151/151. La cancellazione è misurata per chiamate, non per transazioni; questi risultati non dimostrano un accorpamento FIFO efficace su tali fixture. Cronologia V2: una transazione per riga in questi scenari. Normal recovery CPU BG NS/AM 0,09/0,11%; Sustained 0,07/0,15%; PSS peak BG Normal 81,5/102,9 MiB, Sustained 81,5/107,3 MiB.

| V1 / artifact 17765737133 | Carico per scenario | CPU BG NS / AM (%) | CPU FG NS / AM (%) | Picco CPU BG NS / AM (%) | Picco CPU FG NS / AM (%) |
|---|---|---:|---:|---:|---:|
| Normal | 120 eventi / 30 s, 35 messaggi numerati | 1,67 / 2,69 | 3,37 / 5,44 | 2,61 / 4,48 | 7,69 / 11,23 |
| Peaks | 1850 eventi wire / 131 s nominali, 444 messaggi numerati | 4,53 / 7,46 | 7,72 / 10,60 | 34,18 / 37,97 | 35,90 / 37,11 |

V1: 8/8 passed, 1916/1916 messaggi numerati osservati/persistiti, zero duplicati. Peaks include 420/60 s + 780/60 s + 500/10 s + 150/1 s; non equivale a V2 Burst30. Non confrontare V1 e V2 Normal come stesso workload. Aggregati per suite sommano gli stessi messaggi fixture ripetuti in configurazioni diverse, non utenti reali. Punti percentuali CPU non sono percentuali di risparmio tra versioni. CPU Burst1 ha una finestra campionata di circa 1,3–1,5 s: sensibile a rumore. Nessuna replica, misura su telefono reale, Harvester concorrente, idle prolungato, tre connessioni SimosNap reali o dimostrazione di recupero dopo arresto improvviso; non verificato. Il budget utente di circa 25 s a Burst30 lascia margine nel test attuale, ma il profilo concreto è 5 eventi/s, non 30 eventi/s. Nessuna conclusione sulla quota dai benchmark applicativi.

## Prossimo passo

Questa indicazione storica è superata dalla revisione esplicita dei criteri residui registrata il 29 dicembre 2026; DEV-4 è stato poi autorizzato separatamente dall'utente. Il registro è la fonte corrente.

## DEV-3.1 — consolidamento Cloud (29 dicembre 2026)

Lavoro autorizzato su `feature/identity-engine-complete`, inizialmente a
`7a73c1dd529547107fe9047f4fa35c1d5064a1de`. Il runtime è
`ccarenv_b64_Y2NhcmVudl83Y2Q3OWI4YzNjZTA4MTkxYTE0MTdmN2FiOGQxYTFlNg`,
sessione `6b33bfe0-7d54-83ed-9735-3fa48f35905c`. L'API Cloud riporta source
configuration version uguale all'ultima pubblicata:
`bc897268-56bd-4bb7-ade0-132ed33c7efe~cecfgver_f139ee4472908197a57f44c05f5b0a96`.
Questi identificativi non rivelano Install script o Start Skill e non attestano
un secondo avvio indipendente.

| Controllo | Esito | Evidenza |
|---|---|---|
| Checkout e helper | PASS parziale | Branch autorizzato. `proxy-options.py` coincideva già. Il `provision.sh` live differiva dal sorgente perché non collegava il payload Gradle verificato nel layout canonico del wrapper; `activate.sh` live non esponeva la cache Robolectric senza marker `.ready-*`. Entrambi sono stati sostituiti dai sorgenti del branch. Hash: activate `fa7a9f7c693ff545389f0a6a92606721eecc086f93f935127aa422efa5abbbdc`; provision `b569dbbaadcf944af2922ecb1156aba1ab1eb90bbeb6714b9272d1eb333d59c6`; proxy `ff71a26200c8fed8ec71f52f1675dd14f798c02206cef62e07378a6d900ad463`. Install script pubblicato e Start Skill restano non leggibili via API disponibile. |
| Causa cache assente | PARZIALE | Nel runtime non c'erano JAR nella directory con hash helper e non c'era il wrapper Gradle 9.9.0 nel layout canonicale. La divergenza del provisioner spiegava il wrapper mancante; il gating dell'attivatore nascondeva il percorso Robolectric fino al marker. La causa per cui i JAR non erano persistiti tra sessioni non è dimostrabile senza una seconda sessione identificata. |
| Ripristino e verifica Robolectric | PASS | Quattro JAR Java 17 scaricati nella directory hash `4ee2893665e3adbb9e32e9247858241eea4f7dd1db81e8c94524fb63efe3a98d`, tutti SHA-256 validi: 9=`dbb1c88987b54cef3132695a1b4d2f4851ba06286a6fa7d15772f98fd1f0cdf7` (106.130.412 B); 13=`1c3fd182c03d47626686ca3b39c4ec5bdb0898b1056f4eb8f96f32c6209a5c04` (163.233.590 B); 14=`3fdac2d463f431c6b8d83b9d0ca739e795de75fffedee648c6761bd4bd864701` (151.142.227 B); 15=`06c4c8602d6db7486266a982bc55834ed6dfebd62a0b88daca204139ecf142cb` (200.643.142 B). Totale 621.149.371 B, setup 81 s; successivo setup 3 s, cache riusata e nessun nuovo download. |
| Riparazione selettiva isolata | PASS con evidenza precedente | Il collaudo DEV-1.1 documenta una root isolata con un solo JAR rimosso e ripristinato; gli altri tre furono riusati e la seconda esecuzione non scaricò payload. Gli helper rilevanti e `prepare_robolectric_jars.sh` sono identici a quelli di quel collaudo. In questo runtime il ripristino ha riguardato solo i quattro JAR mancanti; nessun payload valido JDK, SDK o Gradle è stato riscaricato. |
| Toolchain e wrapper | PASS | JDK 17 e 21, SDK 36, Build Tools 36.0.0, NDK 28.2.13676358, CMake 3.22.1 e licenze accettate. Preflight completo Java 17 con Robolectric e JDK 21 senza cache Robolectric PASS. Il provisioning ha riusato Gradle 9.9.0 con SHA-256 `0b00b0ffe07c4d4789c12d4935a44a7057d55774b7540bd4a3f76f336deb177a`; ha creato i collegamenti ufficiali del wrapper senza duplicare i 151.952.495 B del payload. `./gradlew --version` PASS su entrambi i JDK. |
| Test mirati e registro | PASS locale | Bootstrap `20/20`, preflight `6/6`, lifecycle `11/11`, registro valido. Aggiornato il test lifecycle che assumeva 23 task; DEV-3.1 porta il registro a 24. |
| Sessioni indipendenti e persistenza | NON VERIFICATO | È identificata solo la sessione corrente. Nessuna prova lega una seconda sessione indipendente agli stessi percorsi o dimostra il riuso della cache senza download duplicati. |
| CI sullo SHA pubblicato | PASS | Sul commit `63b3d33d6863a4943523f586519210e3d15bf25f`: [CI run 52540611937](https://github.com/TIARCA/TIARCA/actions/runs/52540611937), [audit 4.5 run 52540612011](https://github.com/TIARCA/TIARCA/actions/runs/52540612011) e [riproducibilità run 52540611956](https://github.com/TIARCA/TIARCA/actions/runs/52540611956) conclusi SUCCESS. I job del bootstrap, lifecycle e preflight passano anche nella CI pubblicata. |

Al checkpoint originario DEV-3.1 era **BLOCKED** per i gate Cloud non osservabili e l'istruzione allora corrente era non avviare DEV-4. Quella istruzione storica è stata superata dalla revisione autorizzata qui sotto; DEV-3.1 è DONE secondo i criteri rivisti e DEV-4 è stato poi autorizzato e completato. Gli esiti non verificati restano tali.

### Revisione autorizzata dei residui DEV-3.1

L'utente ha autorizzato una revisione esplicita dei criteri per proseguire la
roadmap. La revisione è registrata come evento `CRITERIA_REVIEW` nel lifecycle
(registro revisione 18). Restano **NON VERIFICATI**: il recepimento automatico
della Start Skill, l'esecuzione integrale del nuovo Install script e il riuso
della cache in due sessioni indipendenti. Nessuno di questi è registrato PASS.

Il tentativo di aprire i tre riferimenti di collaudo locali non è riuscito:
la superficie browser non si è inizializzata, quindi nessun contenuto è stato
osservato. Sono riportati come **NON ACCESSIBILI**, senza ricostruirne o
attribuirne esiti:

| Evidenza | Riferimento | Esito accesso |
|---|---|---|
| DEV-3.1-a | `https://chatgpt.com/local/6b33d4e6-e06c-83ed-989e-48d4eb1811ac` | NON ACCESSIBILE |
| DEV-3.1-b | `https://chatgpt.com/local/6b33feb5-5d0c-83ed-a56c-3593047bd0c5` | NON ACCESSIBILE |
| DEV-3.1-c | `https://chatgpt.com/local/6b33fee0-7f98-83eb-af49-8443db5860cd` | NON ACCESSIBILE |

Restano consultabili le prove già registrate nella sezione DEV-3.1 precedente,
compresi i risultati di CI sui rispettivi SHA storici. Non si presume che quei
run dimostrino i residui ora dichiarati NON VERIFICATI.

## DEV-4 — Context pack deterministico

Implementazione in `tools/context_pack.py`, con test sintetici in
`tools/test_context_pack.py` e comparazione ripetibile in
`tools/measure_context_pack.py`. I pacchetti `identity`, `automod` e `preset`
collegano codice, test, risorse e build TIARCA pertinenti. La CLI supporta
anche aree Java/C/Lua/XML/Gradle/docs e percorsi Git-tracked; fornisce file,
riga, tipo, byte letti, stato parziale/fallback e limite. Non aggiunge servizi,
embedding, dipendenze esterne o codice applicativo.

Confronto sul medesimo checkout e insiemi ampi dichiarati prima della misura:

| Scenario | Lettura ampia: file / byte / ms | Context pack: file / byte / ms | Riduzione byte | Omissioni critiche |
|---|---:|---:|---:|---:|
| Identity cache/recognition/archive | 116 / 831.005 / 1,727 | 23 / 362.779 / 7,353 | 56,34% | 0 |
| AutoMod Java/JNI/Lua | 102 / 1.193.910 / 1,673 | 16 / 411.421 / 6,655 | 65,54% | 0 |
| Preset e distribuzione | 44 / 295.333 / 0,610 | 17 / 177.984 / 10,138 | 39,73% | 0 |

I riferimenti critici sono stati fissati nel comparatore e verificati come
sottoinsieme del pack. Il processo context-pack ha maggiore overhead temporale
di avvio su queste letture ampie già calde; sono misure di byte letti localmente,
non consumo effettivo di quota. Test determinismo, riferimenti tracciati,
simbolo assente, percorso sconosciuto e limiti: 7/7 PASS. La CI completa sullo
SHA `90de9fdd74774a83fe42bd4d831cab125d1e3c72` è PASS: [CI
52599248893](https://github.com/TIARCA/TIARCA/actions/runs/52599248893), [audit
4.5 52599247999](https://github.com/TIARCA/TIARCA/actions/runs/52599247999) e
[riproducibilità 52599247985](https://github.com/TIARCA/TIARCA/actions/runs/52599247985).

## DEV-5 — Diagnostica compatta CI

Implementazione in `tools/diagnose_failure.py`, senza duplicare i parser e gli
auditor già presenti per Gradle, Lua stress, riproducibilità, repository audit,
benchmark e provisioning. L'input è un log testuale esistente; l'output è testo
compatto o JSON schema 1 con metadati GitHub, comando/exit code, test e sorgente
quando ricavabili, righe, classificazione, impronta, riferimenti e prossimo
comando. L'analisi segnala esplicitamente log vuoti, categoria sconosciuta,
ambiguità, timeout, cancellazioni e infrastruttura. Le credenziali riconoscibili
sono oscurate. Non modifica codice, non rilancia workflow e non deduce PASS.

La fixture `tools/fixtures/dev5-ci-lifecycle-failure.log` è un estratto
sanitizzato dal log CI reale [run 52538444753, job 162549677908](https://github.com/TIARCA/TIARCA/actions/runs/52538444753/job/162549677908), SHA
`7a73c1dd529547107fe9047f4fa35c1d5064a1de`: test lifecycle fallito con
`AssertionError: 23 != 24` (log righe 309–320, step “Test task lifecycle”).
La lettura ampia sanificata del job conteneva 358 righe e 28.207 byte. Sulla
stessa input il riepilogo testo misura 810 byte/12 righe (riduzione byte 97,13%,
righe 96,65%); il JSON pretty misura 1.958 byte/54 righe (riduzione byte
93,06%, righe 84,92%). Elaborazione JSON osservata 28,254 ms in quella misura;
il riepilogo testo riportò 29,618 ms in esecuzione separata. Il tempo varia fra
esecuzioni. GitHub CLI riceveva HTTP 403 per log/artifact; il connettore GitHub
ha reso disponibile il log e il riferimento all'artifact `dependency-inventory-Fdroid`
(`18152905519`, generato dal job F-Droid passato). L'artifact è stato recuperato
come riferimento ma non usato per diagnosticare il job Standard fallito.
L'output conserva test, assertion, categoria, SHA, job/step, comando, exit code e riferimento, ma omette
gran parte del contesto ambiente. Il job Android F-Droid dello stesso run è
PASS e il job Native Lua è PASS, quindi il fallimento non è attribuito a quelle
categorie.

Secondo caso live, senza riesecuzione: [run 52522948564, job Native Lua
162496729747](https://github.com/TIARCA/TIARCA/actions/runs/52522948564/job/162496729747), SHA
`9047b7e6f6000fae69129003fd50f0d06bd4c55b`. La step stress terminò con
`The operation was canceled` alla riga 357 del log. La diagnostica restituisce
`external-cancellation`, causa non determinabile e nessuna riga primaria di
errore; non attribuisce il risultato a un difetto Lua. Il run è concluso
cancelled; il motivo esterno specifico resta non verificato.

Verifiche locali sul commit `8ec3f3431e8681d2a501963c781246eaf6638445`:
diagnostica 8/8, lifecycle 14/14, context pack 7/7, preflight 6/6; registro e
JSON validi, `git diff --check` PASS. Sullo stesso SHA la [CI
52614441116](https://github.com/TIARCA/TIARCA/actions/runs/52614441116), [audit
4.5 52614440878](https://github.com/TIARCA/TIARCA/actions/runs/52614440878) e
[riproducibilità 52614440887](https://github.com/TIARCA/TIARCA/actions/runs/52614440887)
sono tutte SUCCESS; i check includono test Standard/F-Droid, Native Lua,
compilazioni, lint, inventario e confronti riproducibili.

Le fixture sintetiche coprono Actions, Gradle/Android, JUnit/Robolectric,
C/JNI/CMake/NDK, Lua stress, audit/riproducibilità, benchmark IRC/AutoMod e
bootstrap Cloud, oltre a log ambiguo, errori multipli, warning, cascata,
timeout, cancellazione, log incompleto, nessun errore, segreti e artefatto
mancante. La stabilità verificata è quella dell'impronta, non dei tempi di
elaborazione. La sintesi non garantisce di preservare ogni dettaglio del log;
per cause multiple o incomplete rimanda ai riferimenti originali. I byte
misurati sono volume testuale, non consumo di quota.

Come riferimento, `tuxnowar/Federica/tools/diagnose_failure.py` al blob
`6f4a8fcf0675b906da1d6138403624b9e45b546b` restringe i log Python al blocco
FAIL, cerca assertion/posizioni e produce una sola riga sanificata. TIARCA ne
riusa l'approccio di filtraggio e redazione, estendendolo ai metadati Actions,
formati JSON/testo, righe log originali, categorie TIARCA, impronte, ambiguità,
timeout/cancellazioni/infrastruttura e log/artifact mancanti. La CI esegue il
test sintetico dedicato.

## DEV-6 — validazione end-to-end e consolidamento

Collaudo eseguito sul branch `feature/identity-engine-complete`, inizialmente
allineato al remoto `c40879808d762b4678d9b7b6a216b234bebfd4e0`, PR #346 aperta
verso `main`. I tre incarichi rappresentativi sono scenari di navigazione e
verifica in sola lettura: Identity Engine/PVT (`identity`), AutoMod con Lua e
JNI (`automod`), preset/UI Android e risorse (`preset`). Non sono stati
riattivati incarichi funzionali né eseguiti test Android o benchmark applicativi.

| Passo coordinato | Esito osservato | Limite |
|---|---|---|
| Bootstrap e selezione branch | PASS: `codex_cloud_bootstrap.py checkout --branch feature/identity-engine-complete` ha allineato HEAD al remoto `c4087980`; la worktree dedicata era pulita. Il branch operativo iniziale `work` su `main` è rimasto intatto. | Test sintetici coprono branch assente/divergente, HEAD detached e worktree sporca; non sono stati provocati nel checkout operativo. |
| Toolchain e cache | In questa istanza `check` è FAIL per Gradle 9.9.0, Android cmdline tools/platform 36/build-tools 36, NDK/CMake e licenze mancanti. | Nessun setup, download o riprovisioning eseguito. Le prove storiche DEV-1.1 restano valide per la loro root/sessione; l'attuale Snapshot Lab non dimostra persistenza di cache. CI sullo SHA `c4087980` ha invece eseguito e passato cache/prepare Gradle e Robolectric. |
| Acquisizione/lifecycle | PASS: registro revisioni 36→37 (`ready`) e 37→38 (`acquire`), branch e richiesta utente espliciti; DEV-0, DEV-1, DEV-1.1, DEV-2, DEV-3, DEV-3.1, DEV-4 e DEV-5 sono DONE prima dell'acquisizione. | La selezione non autorizza alcun task funzionale. |
| Context pack | PASS: pacchetti identity, automod e preset generati; `measure_context_pack.py` non ha rilevato omissioni critiche. Dettagli numerici sotto. | Il pack riduce byte locali nei casi provati ma parte più lentamente delle letture ampie calde; byte letti non sono byte trasmessi al modello. |
| Preflight | PASS come selettore: diff del branch contro `origin/main` ha selezionato gate completo perché include percorsi applicativi, workflow/build e documentazione. | Nessun test viene eseguito o saltato dal preflight. La selezione è per il branch ampio esistente, non una prova isolata del solo DEV-6; il fingerprint varia quando cambia l'input. |
| Anomalie | PASS in fixture: bootstrap prova branch errato/assente, branch divergente, HEAD detached e worktree sporca; preflight prova input/base non risolvibili e riuso con SHA/fingerprint vecchi; context pack rende ambiguità/troncamento/fallback espliciti; diagnostica prova failure, ambiguità, timeout, cancellation, log vuoto/incompleto e artifact mancante. | Le fixture provano la risposta degli strumenti, non un guasto Android o IRC live. Nessun errore artificiale è stato introdotto nella worktree. |
| Diagnostica/checkpoint/ripresa | PASS: suite mirate e storico DEV-5 coprono un FAIL CI reale, una cancellation esterna e input incompleti; il lifecycle salva branch/HEAD/diff/hash nel checkpoint. | Le cause non estraibili dal log restano non verificate; il motivo della cancellation esterna storica non è noto. |
| Validazione finale/gate | Su `3f970940104bbf4dc3440db35fd796c9ac0d1deb`, CI [#52618968555](https://github.com/TIARCA/TIARCA/actions/runs/52618968555), audit [#52618968603](https://github.com/TIARCA/TIARCA/actions/runs/52618968603) e riproducibilità [#52618968588](https://github.com/TIARCA/TIARCA/actions/runs/52618968588) sono SUCCESS. Standard/F-Droid unit test+build, Native Lua, lint Standard/F-Droid e audit inventario sono PASS. | Native Lua stress è stato saltato con prova di stress a fingerprint corrispondente; F-Droid ha saltato i test tooling Standard-only; audit ha saltato preparazione Robolectric/misura Identity Engine non richieste e riproducibilità ha saltato `audit` usando prove APK/catalogo precedenti. Il commit finale che registra DONE è solo registro/documentazione e riceve comunque una nuova verifica CI sul suo SHA. |

### Misure e confronto prima/dopo

Il confronto quantitativo di orientamento è quello DEV-4, ripetuto ora con lo
stesso script e gli stessi insiemi ampi dichiarati; gli assoluti sono letture
locali e il tempo è solo elaborazione dello script. I valori originari restano
la misura principale; la nuova esecuzione mostra rumore temporale senza
cambiare file/byte o omissioni:

| Scenario | Prima: file/byte/ms | Pack: file/byte/ms | Riduzione byte | Omissioni |
|---|---:|---:|---:|---:|
| Identity/PVT | 116 / 831.005 / 1,727 (DEV-4); 2,717 nuova misura | 23 / 362.779 / 7,353 (DEV-4); 9,570 nuova misura | 56,34% | 0 |
| AutoMod/Lua | 102 / 1.193.910 / 1,673; 4,055 nuova misura | 16 / 411.421 / 6,655; 10,779 nuova misura | 65,54% | 0 |
| Preset/UI | 44 / 295.333 / 0,610; 0,852 nuova misura | 17 / 177.984 / 10,138; 7,335 nuova misura | 39,73% | 0 |

Per DEV-5 il caso comparabile è il log sanificato del job Android Standard:
358 righe/28.207 byte letti in modo ampio contro testo 12/810 e JSON
54/1.958; riduzioni 96,65%/97,13% e 84,92%/93,06% rispettivamente. Elaborazione
JSON 28,254 ms e testo 29,618 ms in esecuzioni separate. Questo è volume
diagnostico, non quota. Non esiste un confronto end-to-end osservato con uguali
incarico, checkout, gate, stato cache e workflow pre-DEV: numero complessivo di
comandi, byte effettivamente trasmessi al modello, tempo umano di orientamento,
tempo complessivo, quota/token e download evitati tra sessioni sono **NON
VERIFICATO**. Non si sommano percentuali di fasi diverse. Nessun test,
compilazione o download è stato ripetuto in questa sessione; i test Python
mirati sono stati eseguiti una volta.

### Riesame esiti precedenti e riserve

| Evidenza/esito residuo | Limite e impatto ordinario | Bloccante? | Verifica futura |
|---|---|---|---|
| DEV-1 e DEV-1.1: toolchain/provisioning PASS nelle root collaudate; persistenza fra sessioni non provata. | Il bootstrap può dover riusare o riparare componenti; l'istanza attuale ha cache/toolchain mancanti e non può fare build locale Android. | Non blocca analisi, Python e gate remoti; blocca una build Android locale in questa istanza. | Nel prossimo incarico ordinario osservare `check` e checksum senza sessioni dedicate; setup solo se autorizzato e necessario. |
| DEV-3/3.1: `Start Skill` recepita automaticamente, esecuzione integrale del nuovo `Install script` e persistenza delle cache tra sessioni indipendenti restano NON VERIFICATO. | Le API viste non espongono quei dettagli o identità indipendenti; non si può attribuire la cache mancante. | Non bloccante secondo revisione autorizzata dei criteri DEV-3.1. | Solo nuova evidenza diretta dell'ambiente/configurazione, senza riaprire DEV-3.1 o ripetere provisioning valido. |
| DEV-3.1 helper/cache inizialmente divergenti; ripristino selettivo e toolchain storici PASS. | La divergenza osservata era in helper/cache di una sessione precedente; nessuna prova che tutte le sessioni future persistano. | Nessun difetto di codice applicativo dimostrato. | Check read-only nel lavoro ordinario; preservare checksum e riferimenti esistenti. |
| DEV-5 log reale: assertion `23 != 24` nel test lifecycle; successivamente suite 14/14 e CI sullo SHA DEV-5 PASS. | Il fallimento era reale per quel commit e il tool preserva righe/asserzione; causa corretta in seguito. | Risolto per la suite corrente sullo SHA documentato. | Conservare run storico; riaprire solo se una nuova prova fallisce. |
| DEV-5 cancellation reale del Native Lua stress. | Riga di cancellation nota, causa primaria e attore non ricavabili. | Non prova un difetto Lua; non blocca gate successivi. | Nuovo log/run solo se la cancellation si ripete; non attribuire causalità per assenza di errori. |
| DEV-4 pack: letture/byte diminuiscono ma tempo di avvio aumenta nel workload caldo; pack può essere parziale/ambiguo. | Utilità maggiore per contesto selezionato, non per velocità dello script in questi casi. | Non bloccante se fallback/limiti vengono revisionati e gate completi scelti quando serve. | Ampliare il pack in base ai riferimenti mancanti; eseguire test completi su impatto condiviso o incerto. |
| Altre prove CI DEV-0–5: CI storiche sui rispettivi SHA passate, con run DEV-1 che non ebbe CI GitHub. | Uno stato di run storico non certifica un nuovo SHA e lo status CI DEV-1 è dichiarato non eseguito. | DEV-1: non bloccante per le successive prove; il commit non ha una CI retroattiva. | Usare run esatti e gate del nuovo SHA; non promuovere la CI DEV-1 a PASS. |

Non risultano altre righe `FAIL` residue nelle evidenze documentate dei DEV; i
fallimenti diagnostici storici sono conservati come prove di classificazione,
non cancellati né riscritti come successo originario.

### Procedura consolidata e scelta di ripresa

La procedura sintetica per branch, bootstrap, acquisizione, ripresa, context
pack, preflight, diagnostica, gate e chiusura è in
[`docs/tasks/README.md`](tasks/README.md); `registry.json` resta la sola fonte
autorevole per contratto, autorizzazioni, stato e prove.

Il registro funzionale resta tutto `SUSPENDED`; i livelli tecnici nel registro
di ricognizione sono fonti storiche datate 28/12/2026 e vanno interpretati con
il codice corrente, non come prova di comportamento completo. L'ispezione
attuale conferma presenza di `PrivateOpenCheck`, router/archive Identity,
fixture/test PVT e local echo; motori AutoMod A/B1 ancora assenti dallo script
v4, tabelle storage repetition/credit presenti, ma uso operativo e recovery
non dimostrati. I file e workflow Android/UI sono presenti; screenshot,
device, storage transfer reale e IRC live restano non verificati.

Ordine proposto alla prossima autorizzazione:

1. **PVT-01**, riprodurre il problema di visibilità/apertura con fixture e
   percorso controllato, prima di modificare; priorità alta e impatto diretto
   sull'accesso alla conversazione. Se la causa coincide con doppia apertura,
   collegare il test a PVT-02 senza fondere identità non verificate.
2. **PVT-02 e Identity Engine**: verificare dedup/riconciliazione attraverso
   cambi nick, account e riconnessioni; poi IE-01/02/03 secondo superficie
   (collector, correlazioni, archive/transfer). Alto rischio privacy e
   regressione, quindi fissare i test prima di cambiare persistenza.
3. **AM-02 → AM-01 → AM-03**: completare storage operativo, poi ripristinare A/B1
   sopra dati persistenti, quindi verificare veto/escalation e autorizzazioni.
   Le dipendenze documentate rendono AM-02 prerequisito concreto; evitare
   sanzioni IRC prima di gate durable-state.
4. **CPU-01**, quindi valutare CPU-02/03 sullo stesso workload e semantica FIFO;
   **BEN-01** solo per un confronto same-workload richiesto, riusando gli
   artifact V1/V2 esistenti senza duplicarli. **HAR-01** separato perché
   persistenza/export e concorrenza non sono coperti dai benchmark precedenti.
5. **UI-01** e **IRC-01** dopo riscontro/manuale: la prima ha priorità minore e
   richiede controllo visuale; la seconda richiede chiarire il caso concreto.

Primo incarico raccomandato: **PVT-01, limitato alla riproduzione e alla
definizione dei test**. È una priorità alta aperta/da verificare, circoscrive
il rischio conversazionale prima del lavoro più ampio sull'Identity Engine e
non presume che la correzione storica abbia risolto il report più recente.
Resta sospeso fino ad autorizzazione esplicita dell'utente; nessuna modifica
funzionale è stata avviata in DEV-6.
