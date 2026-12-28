# DEV-1 — avvio Codex e checkout Cloud

## Profilo Codex

`.codex/config.toml` imposta `gpt-6-luna` e `medium`. Il binario Codex CLI 0.172.0-alpha.2 disponibile durante DEV-1 elenca questo modello e il livello medium; la configurazione supera la validazione stretta CLI. Questo verifica la disponibilità e la sintassi, non il routing del modello nella conversazione.

## Codex Cloud: configurazione una tantum

Nel setup persistente dell'ambiente Codex Cloud configurare il repository `TIARCA/TIARCA` con ref `refs/heads/feature/identity-engine-complete` e usare come setup command:

```sh
python tools/codex_cloud_bootstrap.py setup
```

Così ogni nuovo checkout parte dal branch autorizzato; il comando controlla anche il checkout e l'ambiente. Per gli incarichi che eseguono test unitari Robolectric, aggiungere `--robolectric` al setup command. La pubblicazione delle impostazioni persistenti dell'ambiente si gestisce nell'editor Cloud; il comando del repository non può pubblicare da solo la configurazione dell'ambiente.

L'entrypoint per un controllo senza installazioni è:

```sh
python tools/codex_cloud_bootstrap.py checkout
python tools/codex_cloud_bootstrap.py check
```

`checkout` non cambia file quando il branch è già corretto. Se il branch è diverso, rifiuta worktree sporchi e HEAD che non sia antenato del branch autorizzato; in caso di divergenza non sposta ref né elimina lavoro. `check` non esegue fetch, wrapper o installer.

## Versioni e installazioni

Il preflight verifica Python 3.9+, JDK 17 o 21, Gradle 9.9.0, Android SDK platform 36, NDK 28.2.13676358 e CMake 3.22.1. Questi valori corrispondono al build TIARCA e al workflow CI correnti. Per setup:

- SDK/NDK/CMake mancanti: usa `sdkmanager` già presente e installa solo i package mancanti; non accetta licenze automaticamente.
- Gradle mancante: invoca `./gradlew --version`; il wrapper usa la versione e lo SHA-256 già fissati in `gradle-wrapper.properties`.
- Robolectric richiesto: verifica gli SHA-256 del cache contro `tools/prepare_robolectric_jars.sh` e riusa il cache completo; solo file mancanti o non validi passano a quello helper.
- Python o JDK mancanti/incompatibili, SDK senza `sdkmanager`, licenze non accettate o rete bloccata: setup fallisce con una causa esplicita, senza sostituire toolchain o dipendenze applicative.

Per riusare i jar Robolectric con Gradle, mantenere `ROBOLECTRIC_DEPENDENCY_DIR` impostata alla directory indicata dal setup. CI continua a usare i propri helper e cache esistenti.

## Verifiche DEV-1

```sh
python tools/test_codex_cloud_bootstrap.py
python tools/codex_cloud_bootstrap.py checkout
python tools/codex_cloud_bootstrap.py check
```

I test sintetici coprono ambiente valido, componente assente, Java incompatibile, cache valida riutilizzata e secondo avvio senza reinstallazione. Il checkout Cloud è verificabile indipendentemente dal preflight Android: un checkout corretto deve passare anche se l'ambiente non ha SDK o cache build.

Nel runtime Cloud usato per DEV-1 erano presenti Python 3.12 e Java 21; non erano presenti SDK Android, NDK, CMake o cache Gradle. Perciò il preflight reale deve segnalare l'ambiente incompleto, mentre l'installazione completa e la compilazione vanno verificate nel setup Cloud configurato o nella CI. Non usare un errore ambiente come errore applicativo.

Federica non era accessibile tramite la connessione GitHub disponibile né via Git HTTPS al momento della verifica. Sono stati consultati e riutilizzati gli helper TIARCA già presenti; non sono state copiate dipendenze o convenzioni esterne.

## Stato e limite di pubblicazione Cloud

Il codice non può aggiornare da solo la configurazione sorgente persistente dell'ambiente Codex Cloud. In questa chat l'API di ambiente permette modifiche alla sola istanza corrente e non espone l'elenco completo dei repository né un'azione di pubblicazione per i task futuri. Per evitare di sostituire impostazioni non visibili, il ref e il setup command qui sopra non sono stati applicati. DEV-1 resta `BLOCKED` fino al salvataggio una tantum nell'editor Cloud e alla verifica di un nuovo avvio. Il branch e la procedura locale restano pronti per quella verifica.
