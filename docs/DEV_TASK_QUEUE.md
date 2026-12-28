# Coda incarichi DEV — 28 dicembre 2026

Baseline DEV-0: 0338d47fc08ac4cfd08a84acdc93fca273dbc34b. Roadmap: [AGENTIC_WORKFLOW_ROADMAP](AGENTIC_WORKFLOW_ROADMAP.md). Lavori funzionali [sospesi](SUSPENDED_WORK_REGISTER.md), non autorizzati da questa coda.

| ID | Stato | Dipendenza |
|---|---|---|
| DEV-1 | BLOCKED | DEV-0 DONE; DEV-1.1 consolidation in progress |
| DEV-1.1 | BLOCKED | Consolidates DEV-1; persistent Cloud publication and clean-start verification pending |
| DEV-2 | QUEUED | DEV-1 DONE |
| DEV-3 | QUEUED | DEV-2 DONE |
| DEV-4 | QUEUED | DEV-3 DONE |
| DEV-5 | QUEUED | DEV-4 DONE |
| DEV-6 | QUEUED | DEV-5 DONE |

## Contratto comune vincolante per ciascun incarico

Repository TIARCA/TIARCA, destinazione branch selezionata secondo AGENTS.md, PR #346; modello richiesto gpt-6-luna, reasoning effort medium. Verificare disponibilità effettiva; non cambiare modello autonomamente. Configurazione non prova routing. Un solo writer, nessuna promozione automatica: READY indica predisposizione, non avvio. Leggere AGENTS, coordinamento, roadmap e solo sezioni pertinenti della coda; rispettare istruzioni live. Verificare HEAD, main, versione, release/tag, PR/issue, workflow e parent atteso prima di scrivere. Stop su collisione; no force, merge, main, Candidate, tag, release, version bump, modifiche funzionali o cancellazione job. Nessun nuovo branch remoto salvo esplicita autorizzazione. Riusare strumenti Federica (tuxnowar/Federica) e TIARCA dopo verifica live, non copiare dipendenze o convenzioni incompatibili. Preferire Python stdlib e strumenti già disponibili. Usare rg/git diff mirati, filtrare output prima di leggerlo, evitare scansioni ripetute, riusare evidenze con SHA e fingerprint pertinenti; non ripetere benchmark o build per sola documentazione. Test focalizzati prima, gate CI esistenti invariati; non dichiarare verde senza esito sullo SHA pertinente. Se quota/ambiente impediscono completamento, checkpoint con SHA, diff, test, blocco e prossimo comando; non dichiarare DONE. Report compatto con file, commit, test, run ID, limiti, non verificato. Non promuovere successore senza richiesta. Ogni fase pubblica solo il proprio perimetro e aggiorna stato con evidenze; dopo DEV-2 il registro validato sostituisce questa coda come fonte operativa.

## DEV-1 — Protocollo e ambiente

Obiettivo: rendere avvio Codex deterministico e poco costoso. Consultare AGENTS, build.gradle, gradle wrapper, ci.yml, strumenti ci_gradle/install_pinned_gradle/prepare_robolectric_jars e Federica AGENTS, .codex/config.toml, bootstrap Cloud e DEV-6 ambiente. Preservare tutte le regole TIARCA. Integrare protocollo di lettura selettiva, riuso prove, escalation, checkpoint e modello/effort; configurare Codex solo con chiavi supportate e verificate. Definire bootstrap idempotente che controlli Java, Gradle, SDK/NDK/CMake, Python e cache effettivamente richiesti; riutilizzare installazioni valide, installare solo mancanti nel setup autorizzato, mai nel preflight. Non alterare toolchain o dipendenze applicative. Separare errori ambiente da codice. Documentare comandi locali e Cloud e limiti offline. Test sintetici: ambiente valido, componente mancante, versione incompatibile, cache valida riusata, secondo avvio senza reinstallazione; verificare messaggi e exit code. Accettazione: tutti i casi passano, configurazione verificata o limite esplicito, nessuna modifica applicativa, CI pertinente verificata. Non avviare DEV-2.

Checkpoint DEV-1 consolidato da DEV-1.1: il commit `62f2ee9` è stato recuperato dal branch autorizzato. Il protocollo branch hard-coded e il provisioning Android senza SDK sono in aggiornamento. La configurazione persistente Cloud non espone in questa sessione un'azione per editare/pubblicare la configurazione sorgente e un avvio pulito con SDK/JDK non è verificato; DEV-1 resta BLOCKED finché queste verifiche operative non sono completate. DEV-2–DEV-6 restano QUEUED.

## DEV-1.1 — Consolidamento bootstrap e ambiente Cloud

Consolidamento di DEV-1, non incarico duplicato. Recuperare `62f2ee9`, rendere branch e checkout espliciti e sicuri, separare installazione persistente dall'avvio di ciascun incarico, predisporre Android SDK da ambiente pulito senza auto-accettare licenze. Verificare il bootstrap sintetico, CI sullo SHA pubblicato e le funzionalità persistenti Cloud reali. DEV-1 e DEV-1.1 si chiudono solo quando la configurazione persistente è pubblicata e un nuovo avvio Cloud verifica toolchain e selezione dinamica; altrimenti mantenere entrambi BLOCKED indicando i passi manuali esatti. DEV-2–DEV-6 restano QUEUED.

## DEV-2 — Registro, lifecycle, checkpoint e planning

Dipendenza DEV-1 DONE. Consultare Federica check_task_register, task_lifecycle, validate_planning, contratti, CURRENT_TASK e acquisizioni planning. Adattare a branch unico TIARCA: registro ufficiale, CURRENT_TASK, contratti individuali, archivio e checkpoint; migrare integralmente questa coda senza perdere ID, dipendenze o vincoli. Stati QUEUED, READY_FOR_CODEX, IN_PROGRESS, BLOCKED, DONE; validare unicità attivo, dipendenze, transizioni, SHA e evidenze di chiusura. Promozione esplicita, operazioni idempotenti, stop su checkout sporco o divergenza non autorizzata; preservare lavoro locale. Progettare planning concorrente separato da sviluppo; non creare branch planning finché autorizzazione esplicita e AGENTS coerente, documentare alternativa senza scritture concorrenti. Test sintetici: doppio attivo, dipendenza incompleta, collisione, checkpoint/ripresa, chiusura senza prove rifiutata, acquisizione duplicata, migrazione 6/6 contratti. Accettazione: validatore deterministico, test pass, registro unico e CI di registro verificata; nessun gate esistente indebolito.

## DEV-3 — Preflight e inventario

Dipendenza DEV-2 DONE. Consultare ci.yml e strumenti TIARCA esistenti, Federica preflight/test_inventory/platform_check. Inventariare test Java/chatlib/app, native Lua, Python, traduzioni, distribuzione Standard/Fdroid, audit e riproducibilità. Mappare percorsi modificati a test e invarianti; rilevare ambiente e SHA senza installare nulla. Modalità documentale, mirata e completa, motivazione dei test selezionati; fallback conservativo per file ignoti, runtime condiviso, manifest, Gradle, JNI, sicurezza e distribuzione. Non sostituire CI né inventare task Gradle: verificarli live. Test sintetici per docs, PVT/IE, Lua, risorse, build/flavor, percorso sconosciuto, ambiente errato; confrontare inventario con CI, segnalare omissioni. Accettazione: tutti i casi selezionano gate necessari, nessun falso PASS su ambiente errato, inventario verificabile e comandi riproducibili; CI pertinente verde.

## DEV-4 — Context Pack

Dipendenza DEV-3 DONE. Adattare context_pack Federica a Java, C/JNI, Lua, XML, Gradle, docs e test TIARCA. CLI deterministica per area/simbolo/percorso: riferimenti con file e righe, chiamanti, dipendenze, test candidati, limiti output, fallback esplicito per simboli mancanti o ambigui e codice condiviso. Nessun indice remoto, embedding o servizio nuovo. Confrontare almeno tre scenari rappresentativi (PVT/IE, AutoMod/JNI, preset o distribuzione) con orientamento ampio sullo stesso SHA; definire riferimenti attesi prima della misura. Contare byte e letture effettivi, tempo e omissioni, non inferire quota. Test sintetici per riferimenti obsoleti, ambiguità, fallback e limiti. Accettazione: 3/3 scenari senza omissioni critiche identificate, riduzione misurata delle letture rispetto al baseline, test pass; se non raggiunto riportare BLOCKED o limite, non inventare target raggiunto.

## DEV-5 — Diagnostica

Dipendenza DEV-4 DONE. Adattare diagnose_failure Federica e riusare log/artifact TIARCA. CLI deterministica per log salvati e metadati CI: distinguere ambiente, Gradle/SDK, test Java, native Lua, traduzioni, audit, distribuzione, riproducibilità e benchmark; conservare exit code originale, SHA/run/job e righe pertinenti, separare causa accertata da ipotesi e suggerire prossimo controllo. Redigere credenziali, token, chat e dati personali; output limitato e fallback per errori ignoti. Non rilanciare job per diagnosi già disponibile. Test sintetici per ciascuna classe, log troncato, errore ignoto, redazione, exit code; almeno due esempi reali storici accessibili, senza nuove esecuzioni. Accettazione: classificazione corretta sui casi attesi, nessun segreto sintetico in output, nessun falso successo, guida operativa e CI verificata.

## DEV-6 — Misurazione e consolidamento

Dipendenza DEV-5 DONE. Verificare flusso end-to-end con almeno tre incarichi rappresentativi simulati o in sola lettura (non riattivare funzionalità): avvio, acquisizione, context pack, preflight, diagnosi, checkpoint, ripresa e chiusura simulata. Confrontare metodo precedente e nuovo sullo stesso SHA e perimetro, stessi gate: letture, byte, comandi, tempo, ripetizioni, errori di orientamento, collisioni; quota effettiva solo se osservabile. Riusare baseline DEV-0 e prove DEV-1–5; non ripetere benchmark applicativi per misurare processo. Verificare setup idempotente, invarianti e registro, eliminare solo duplicazioni infrastrutturali dimostrate. Documentare risultati, limiti e procedura operativa finale. Accettazione: 3/3 scenari completati senza perdita di lavoro o gate, risparmio misurato e limiti espliciti, CI pertinente verificata; se beneficio non dimostrato non dichiararlo. Proporre prossimo lavoro dal registro sospesi, senza promuoverlo.

