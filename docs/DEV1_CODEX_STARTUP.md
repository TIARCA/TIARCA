# DEV-1 / DEV-1.1 — avvio Codex e ambiente Cloud

DEV-1.1 consolida DEV-1. Entrambi restano `BLOCKED` finché una configurazione Cloud pubblicata non viene verificata in un ambiente nuovo. Questa sessione ha recuperato il lavoro già presente sul branch `feature/identity-engine-complete`, senza selezionare o fissare quel branch nei comandi di provisioning.

## Start Skill: selezione branch e ripristino runtime

La selezione avviene prima di qualsiasi modifica: usare prima un branch esplicitamente autorizzato nel task o indicato dall'utente. Se manca, eseguire il comando `checkout` senza `--branch`: il bootstrap mostra i branch remoti attivi e Codex chiede quale usare. Non scegliere automaticamente `main`, `work` o un branch precedente. Il contenuto completo e branch-indipendente da inserire nel campo Cloud **Install script** è [tools/codex_cloud_install_config.sh](../tools/codex_cloud_install_config.sh); incollare il file intero, non il suo percorso come comando.

```sh
python3 tools/codex_cloud_bootstrap.py checkout --branch <branch-selezionato>
# Se --branch manca, leggere l'elenco stampato e chiedere la selezione.
```

Il comando controlla `origin`, worktree pulito, branch remoto esistente, HEAD/antenati e aggiorna solo con fast-forward. Se non è possibile recuperare lo script dal checkout iniziale, verificare `origin` e worktree, elencare i ref remoti, poi recuperare il branch scelto con `git fetch` e `git switch`; non eseguire reset o stash automatici. Un worktree sporco, un branch locale avanti/divergente, un branch già usato da un worktree concorrente o una divergenza HEAD fermano l'operazione senza rimuovere modifiche.

Ogni avvio deve riapplicare le variabili shell: le variabili del processo di Install script non sono ereditate automaticamente da una nuova shell. In questa istanza l'attivatore fornito dal provisioning è `/workspace/scratch/tiarca/activate.sh`; usare JDK 17 perché CI e il source/target Java del progetto sono 17. JDK 21 è supportato per uso esplicito, non è il default.

```sh
set -euo pipefail
source /workspace/scratch/tiarca/activate.sh 17
export ROBOLECTRIC_DEPENDENCY_DIR="$GRADLE_USER_HOME/tiarca/robolectric"
python3 tools/codex_cloud_bootstrap.py check --robolectric
```

L'attivatore ripristina `JAVA_HOME`, `PATH`, `ANDROID_HOME`, `ANDROID_SDK_ROOT`, `ANDROID_USER_HOME`, `GRADLE_HOME`, `GRADLE_USER_HOME` e proxy Java. La cache Robolectric usa `GRADLE_USER_HOME/tiarca/robolectric`, gli stessi JAR e checksum di `tools/prepare_robolectric_jars.sh`. Se il file di attivazione manca in un nuovo ambiente, fermarsi: ciò prova che lo script/asset Install non è stato ripristinato. Non scaricare né clonare un branch predefinito per sostituirlo.

## Install script: provisioning branch-indipendente

Il provisioning non seleziona o cambia branch. `tools/codex_cloud_install_config.sh` contiene integralmente il provisioning recuperato e gli helper attuali; crea gli helper solo se assenti, confronta e preserva quelli già presenti, poi richiama `provision.sh`. Il provisioning prepara i runtime/cache in `/workspace/scratch/tiarca` e legge i requisiti dal checkout corrente. Questi file non appartengono al checkout Git; la loro presenza qui non prova la persistenza in un nuovo ambiente.

La configurazione Install deve contenere il file integrale sopra, non `python tools/codex_cloud_bootstrap.py setup` da un branch iniziale potenzialmente privo dello script. La versione: verifica i requisiti live da `app/build.gradle`, `build.gradle` e `gradle/wrapper/gradle-wrapper.properties`; predispone JDK 17 e 21; verifica e riusa Gradle 9.9.0 per SHA-256; installa solo componenti Android mancanti/incompatibili/danneggiati (Command-line Tools, platform 36, Build Tools 36.0.0, NDK 28.2.13676358, CMake 3.22.1); accetta le licenze ufficiali con `sdkmanager --licenses`; non pulisce cache valide. La risoluzione Maven/Gradle e la cache Robolectric checksum-verificata si eseguono dopo checkout con gli strumenti repository esistenti.

Per il runtime attuale le directory osservate sono `/workspace/scratch/tiarca/android-sdk`, `/workspace/scratch/tiarca/gradle`, `/workspace/scratch/tiarca/gradle-dist`, `/workspace/scratch/tiarca/android-user` e `/workspace/scratch/tiarca/robolectric` (quest'ultima sotto `GRADLE_USER_HOME`). L'API di stato Cloud non espone il tipo di mount o la persistenza cross-sessione: non dichiarare queste directory persistenti fino al test in un nuovo ambiente.

## Check read-only e riparazione incrementale

`python3 tools/codex_cloud_bootstrap.py check [--robolectric]` non installa né modifica componenti. `setup [--robolectric]` installa solo ciò che la verifica selettiva trova mancante o non valido; non reinstalla JDK host, non aggiorna dipendenze in modo indiscriminato e delega la cache Robolectric all'helper esistente via `bash`.

Requisiti rilevati sul checkout: Java source/target 17; CI usa JDK 17; Android API 36/min API 28; NDK `28.2.13676358`; CMake `3.22.1`; Gradle wrapper `9.9.0` con SHA-256 in `gradle-wrapper.properties`; AGP `9.5.0` e Build Tools `36.0.0`; Robolectric 4.17. Android Build Tools sono verificati tramite revision e `aapt`/`aapt2`; SDK platform tramite API level e `android.jar`; NDK tramite revision e toolchain clang; CMake tramite revision/versione eseguibile; licenza tramite il file acceptance; Gradle tramite versione effettivamente eseguita.

## Evidenze raccolte in questa sessione

- Il checkout Cloud iniziale era sul branch `work` a `1acd5e3c`, pulito, e non conteneva la roadmap o il bootstrap. Il branch remoto autorizzato esisteva a `fea2515b` e aveva la PR draft #346. Lo script nel checkout `work` era quindi indisponibile perché la selezione iniziale del checkout dipende dal ref assegnato da Cloud.
- Il provisioning già presente in `/workspace/scratch/tiarca` era partito il 29 dicembre alle 08:36:01 e aveva terminato alle 08:37:45 (`install-exit-code.txt` = `0`). Erano presenti JDK 17/21, SDK 36, Build Tools 36.0.0, NDK, CMake, licenze e Gradle 9.9.0. La causa del falso errore Gradle era che il bootstrap controllava PATH e `GRADLE_USER_HOME/wrapper/dists`, ma il provisioning installava Gradle sotto `GRADLE_HOME`.
- La configurazione Cloud osservata dichiara Android/Gradle runtime variables; la shell corrente le espone. Il bootstrap ha richiesto il source dell'attivatore per rendere disponibile `GRADLE_HOME` e il JDK 17 a ogni processo.
- La toolchain contiene un proxy HTTP/HTTPS funzionante. La policy osservata è restricted e include Google SDK, Gradle, GitHub e i repository Maven utilizzati. Non attribuire a questa verifica rete in fasi diverse: la nuova sessione deve provarla di nuovo.
- Primo setup selettivo del bootstrap: 228,2 s, principalmente per 4 JAR Robolectric da maven-central.storage-download.googleapis.com, verificati con SHA-256 (circa 584 MiB). JDK, Gradle, SDK, Build Tools, NDK, CMake e licenze sono stati riutilizzati, senza nuovi download. Seconda esecuzione: 7,5 s; zero download e zero reinstallazioni. Storage osservato: 4,25 GiB per SDK/Gradle/cache, liberi 6,83 GiB al completamento.
- `tools/test_codex_cloud_bootstrap.py`: 20 test sintetici PASS; copre checkout esplicito, branch assente con elenco, worktree sporco, divergenza/branch avanti, collisione worktree, aggiornamento fast-forward, componenti Android selettivi, JDK 17/21 e riuso Gradle via `GRADLE_HOME`.
- `python3 tools/codex_cloud_bootstrap.py check --robolectric`, dopo attivazione JDK 17 e ripristino variabili: PASS.
- Verifica JDK 17 (Temurin 17.0.21.1), JDK 21 (Temurin 21.0.13), Gradle 9.9.0, SDK e licenze: PASS; `check --robolectric` con JDK 17 e `check` con JDK 21: PASS.
- `python3 tools/ci_gradle.py :app:testStandardDebugUnitTest :app:testFdroidDebugUnitTest`: PASS in 10m48s; 1.044 test per flavor, 0 failure, 0 error, 0 skipped. Gradle/Maven e Robolectric sono stati risolti/usati; la cache occupata osservata è circa 1,4 GiB.
- La CI GitHub al SHA precedente `fea2515b` era PASS; la CI sul nuovo commit è da verificare dopo push.

## Configurazione Cloud e criterio di chiusura

Lo strumento Cloud disponibile in questa sessione espone stato e richieste di modifica dell'istanza corrente, ma non espone Install script, Start Skill, modifica della configurazione sorgente o pubblicazione per i task futuri. Non è stato pubblicato alcun cambiamento Cloud. La configurazione osservata ha `source_config_version_id` uguale a `latest_published_config_version_id`; ciò identifica la versione sorgente dell'istanza, ma non rivela i campi script o prova il ripristino degli asset in un'istanza nuova.

Un amministratore deve compiere una sola operazione: incollare il contenuto integrale del file Install sopra, inserire le istruzioni della sezione Start Skill e salvarle/pubblicarle nella configurazione Cloud effettivamente selezionata per i task futuri. Dopo la pubblicazione, un task nuovo deve dimostrare: script disponibili; directory/cache realmente persistenti; provisioning ripetuto senza download; selezione dinamica del branch; ripristino env; `check --robolectric`; risoluzione dipendenze e test mirato.

Finché questa prova indipendente non è eseguita, DEV-1 e DEV-1.1 restano `BLOCKED`. Non avviare DEV-2.
