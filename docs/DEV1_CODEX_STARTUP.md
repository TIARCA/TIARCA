# Codex Cloud TIARCA — avvio e toolchain JDK 21

DEV-1, DEV-1.1 e DEV-JDK-21 sono `DONE`. La configurazione Cloud pubblicata non è modificabile con gli strumenti disponibili in questo task; il checkout contiene ora la configurazione proposta, mentre l'applicazione agli script Cloud e la persistenza cross-sessione richiedono ancora i passaggi espliciti in fondo a questo documento.

## Start Skill: selezione branch e ripristino runtime

La selezione avviene prima di ogni modifica: usare il branch esplicitamente autorizzato nel task o indicato dall'utente. Se manca, eseguire `checkout` senza `--branch`, mostrare i branch remoti e chiedere la scelta. Non scegliere automaticamente `main`, `work` o un branch precedente. Il testo completo proposto per Cloud **Start Skill** è [tools/codex_cloud_start_skill.md](../tools/codex_cloud_start_skill.md); il file completo per **Install script** è [tools/codex_cloud_install_config.sh](../tools/codex_cloud_install_config.sh).

```sh
python3 tools/codex_cloud_bootstrap.py checkout --branch <branch-selezionato>
# Se --branch manca, leggere l'elenco stampato e chiedere la selezione.
```

Il comando controlla `origin`, worktree pulito, branch remoto esistente, HEAD/antenati e aggiorna solo con fast-forward. Se non è possibile recuperare lo script dal checkout iniziale, verificare `origin` e worktree, elencare i ref remoti, poi recuperare il branch scelto con `git fetch` e `git switch`; non eseguire reset o stash automatici. Un worktree sporco, un branch locale avanti/divergente, un branch già usato da un worktree concorrente o una divergenza HEAD fermano l'operazione senza rimuovere modifiche.

Ogni avvio riapplica le variabili nella nuova shell tramite l'unico helper versionato. I sorgenti app restano compatibili con Java 17, ma la toolchain Codex Cloud usa esclusivamente JDK 21:

```sh
set -euo pipefail
source tools/codex_cloud_activate.sh 21
python3 tools/codex_cloud_bootstrap.py check --robolectric
```

L'helper ripristina `JAVA_HOME`, `PATH`, `ANDROID_HOME`, `ANDROID_SDK_ROOT`, `ANDROID_USER_HOME`, `GRADLE_HOME`, `GRADLE_USER_HOME`, il percorso Robolectric derivato dall'hash dello script e proxy/truststore JVM senza credenziali. Il preflight è read-only: non installa né scarica nulla. Se fallisce, registrare l'errore e lanciare il provisioning solo come passaggio esplicito dopo avere selezionato il branch.

## Spazio e cache Gradle

Il cache home operativo TIARCA è `/workspace/.gradle`. L'attivatore ignora cache home ereditati o overrides di sessione e imposta insieme `GRADLE_USER_HOME`, `TIARCA_GRADLE_USER_HOME` e la distribuzione verificata dal wrapper. Le fixture Python possono usare `TIARCA_GRADLE_USER_HOME` isolato; non creare un secondo cache home nel normale provisioning.

Prima di una diagnosi dettagliata usare:

```sh
python3 tools/codex_cloud_bootstrap.py space --diagnose
```

Il comando riporta byte liberi e inode, le directory logiche più grandi e le quattro directory di output Gradle ammesse alla pulizia. Su OverlayFS la dimensione `du` non equivale a blocchi recuperabili; dopo una pulizia l'effetto sul filesystem va misurato con `df`, senza attribuire al file cancellato un delta non dimostrato. I test/build avviati con `tools/codex_cloud_gradle.sh` condividono un lock con la pulizia; i task di build completa avvisano sotto 2,5 GiB e si fermano sotto 1,5 GiB liberi. La soglia inode è separata: avviso sotto il 5% disponibile e blocco sotto l'1%.

La pulizia è esplicita e ha preview predefinita:

```sh
python3 tools/codex_cloud_bootstrap.py clean-space
python3 tools/codex_cloud_bootstrap.py clean-space --apply
```

Agisce solo su `build/`, `app/build/`, `app/ircSettingsPlugin/build/` e `chatlib/build/` del checkout. Non rimuove cache Gradle, JDK, SDK/NDK/CMake, Robolectric, fixture, benchmark o checkpoint. Se un task Gradle diretto è attivo o il lock Cloud è occupato, l'applicazione si interrompe senza cancellare.

Per un controllo cache in sola modalità offline usare `tools/codex_cloud_gradle.sh --offline-only ...`; questa modalità non tenta la risoluzione online. Il comportamento usuale resta offline-first con un unico retry online quando Gradle segnala una dipendenza non presente.

## Install script: provisioning branch-indipendente

Il provisioning non seleziona né cambia branch. `tools/codex_cloud_install_config.sh` è un entry point sottile che richiama il provisioner canonico nel checkout selezionato. `tools/codex_cloud_provision.sh` legge le versioni dal checkout, prepara esclusivamente JDK 21 e cache, verifica checksum, prova jitpack.io nella policy esistente e riscalda dipendenze/target Standard e F-Droid. L'attivatore canonico è `tools/codex_cloud_activate.sh`; non viene copiato in uno script concorrente sotto scratch.

Il file Install richiama il provisioner dal checkout montato e non contiene una seconda copia della logica. Il provisioner verifica e riusa Gradle per SHA-256; installa solo componenti Android mancanti/incompatibili/danneggiati e mantiene l'accettazione licenze nell'ambito del setup autorizzato; non cancella cache valide. Dopo il provisioning esegue i target online per popolare Gradle/Maven/JUnit/Hamcrest/Robolectric/JitPack e poi gli stessi target offline. Le versioni Android/Gradle sono lette da `app/build.gradle` e dal wrapper del checkout.

## Configurazione Cloud e rollback

La revisione effettiva dell'istanza corrente osservata durante DEV-3.2 è `spec_revision=1`, con source version `cecfgver_ddbe84a880a88196bc8db5026657dca3`; la policy è restricted, enforcement attivo, `jitpack.io` già consentito. L'API non mostra né modifica Install script/Start Skill e il desktop Cloud non è disponibile in questa chat. Quindi la configurazione precedente è ancora quella attiva e costituisce il rollback: non sovrascriverla finché il proprietario non salva una copia esportata dei due campi. Per applicare la proposta, conservare prima i campi precedenti, poi sostituire Install script con il file linkato sopra e impostare Start Skill sui comandi di selezione branch, `source tools/codex_cloud_activate.sh 21` e preflight read-only. Non cambiare network policy.

La prova di due sessioni realmente indipendenti non è disponibile in questa istanza. Per chiudere DEV-3.2 servono due sessioni Cloud nuove con la configurazione aggiornata, i rispettivi identificativi, check/preflight e test offline; in una seconda esecuzione del provisioning vanno registrati zero download/reinstallazioni. Non dichiarare questi punti PASS sulla sola base dei file preparati.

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

## Persistenza e configurazione Cloud

Lo strumento Cloud disponibile in questa sessione espone stato e richieste di modifica dell'istanza corrente, ma non espone Install script, Start Skill, modifica della configurazione sorgente o pubblicazione per i task futuri. Non è stato pubblicato alcun cambiamento Cloud. La configurazione osservata ha `source_config_version_id` uguale a `latest_published_config_version_id`; ciò identifica la versione sorgente dell'istanza, ma non rivela i campi script o prova il ripristino degli asset in un'istanza nuova.

Le modifiche agli helper sono nel branch autorizzato e verificate nella root isolata. La configurazione Cloud esposta dal runtime non consente di leggere o aggiornare i campi Install/Start Skill. La persistenza delle directory e la corrispondenza byte per byte degli helper nel prossimo task restano quindi un controllo operativo futuro.

La prova isolata nello stesso ambiente è stata completata e chiude DEV-1.1; non è stata creata una seconda istanza Cloud. La persistenza cross-sessione rimane `NON VERIFICATO` e va osservata durante un incarico ordinario DEV-2. Non avviare DEV-2.

## Evidenze finali DEV-1.1

- Root temporanea inizialmente vuota: `/workspace/scratch/tiarca-dev1.1-isolated`. Sono stati riutilizzati payload locali verificati via hardlink, senza scritture sulla toolchain operativa. Provisioning: prima esecuzione 3,1 s; seconda 5,1 s; `--check-only` 3,0 s.
- JDK 17/21, SDK 36, Build Tools 36.0.0, NDK 28.2.13676358, CMake 3.22.1, Gradle 9.9.0 e licenze: PASS e riutilizzati. Quattro JAR Robolectric erano assenti dal runtime live iniziale, quindi sono stati scaricati e verificati con SHA-256 nella root temporanea in 278,8 s. Il setup successivo è durato 4,4 s senza download; rimozione e ripristino di un solo JAR hanno richiesto 70,9 s e lasciato gli altri tre riutilizzati.
- `./gradlew --version` nella root isolata: PASS in 1,5 s, zero download finale. La causa era l'assenza dell'archivio nella cache canonica del wrapper: `GRADLE_HOME` da solo non è consultato da `gradlew`. Il provisioning ora espone archivio già verificato e distribuzione mediante link nel layout wrapper ufficiale, senza copie duplicate. Il primo tentativo diagnostico con il solo link alla distribuzione ha scaricato 129 MiB nel temporaneo; il payload temporaneo è stato rimosso dopo aver corretto il pre-seed.
- I quattro payload verificati sono stati riusati localmente anche nella cache Robolectric operativa; preflight live con la directory attiva impostata correttamente: PASS. `python3 tools/codex_cloud_bootstrap.py check --robolectric` PASS dopo setup e dopo ripristino selettivo. L'API Cloud attesta che la versione sorgente dell'istanza coincide con la versione pubblicata, ma non identifica una sessione indipendente né la persistenza delle directory: questo controllo resta `NON VERIFICATO`.
- `python3 tools/test_codex_cloud_bootstrap.py`: 20/20 PASS, pari allo step CI Standard; `bash -n` e `git diff --check` PASS. GitHub non ha un workflow associato al nuovo commit: `ci.yml` non ha trigger su push ai branch feature e non c'è una PR aperta per il branch. Nessuna CI remota viene dichiarata superata.
