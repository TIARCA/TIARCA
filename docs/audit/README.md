# Audit 4.5 — baseline e registro

Baseline immutabile: `93bb75f35eb6c97353ffa75d811831861163c8b8`. Tree: `8350526ab94703cd4084aa1341caf1ec32807f4b`. Inventario live completo (nessuna troncatura): **1362 blob, 12.265.618 byte**. CI #1501 e audit riproducibilità #672 verdi sul baseline. [PR #346](https://github.com/TIARCA/TIARCA/pull/346).

- `4.5-baseline.tsv`: un record per ogni blob (path, SHA, modalità, dimensione, categoria), ordinato per percorso. Questo è il denominatore, non una attestazione di revisione.
- `tools/repository_audit.py`: verifica esatta del registro con Git; lettura e SHA di ogni blob; XML, JSON, AST Python, sintassi bash, immagini/font/JAR, riferimenti risorse e link, candidati limiti/legacy/errori ignorati, blocchi duplicati, verifica byte-per-byte sorgenti Lua contro archivio upstream SHA-256 già documentato. Non esegue codice non fidato. I risultati per file e tutti i candidati sono negli artifact `repository-audit-4.5`.
- Workflow dedicato alla fase 4.5, con lint Standard/Fdroid: prima esecuzione sul baseline, successive sul checkout corrente con commit/tree registrati nell'artifact. Non sostituisce la CI e non pubblica APK. Un esito verde della scansione significa che i controlli previsti sono stati eseguiti, non assenza di problemi.
- Registro semantico: inizialmente **pending** per ogni file. Candidati da confermare con lettura del sorgente e chiamanti; distinguere limiti intenzionali, false positività e difetti. Riferimenti dinamici, reflection, JNI, risorse generate, licenze e comportamento Android non sono provati dai soli pattern. Nessuna rimozione sulla sola base di una ricerca testuale.
- Verificare anche la provenienza/licenza delle risorse e dei binari e la conformità F-Droid, con report delle dipendenze della CI sullo stesso baseline.
- Copertura semantica da consolidare per SHA nei passaggi successivi. La 4.5 rimane aperta fino a copertura documentata 100% e decisione esplicita per tutti i problemi confermati. Le nuove modifiche sono delta della 4.6 o richiedono un nuovo baseline.

## Riscontri iniziali da chiudere

| ID | File e riscontro | Stato |
|---|---|---|
| A45-01 | `ServerConfigManager.java`: scrittura AtomicFile in saveServer/persistServerOrder, ma loadServers/loadSavedServerOrder usano FileReader e ignorano eventuale .bak; verificare recupero e cancellazione dei sidecar dopo interruzione. `ServerCertificateManager.java`: percorso analogo. | Correzione implementata; test di recovery aggiunti, CI non verificata |
| A45-02 | `tools/ci_lua_stress.py`: il pattern *Lua* include documentazione; `ci.yml`: controllo parità inventari usa la base main in PR, quindi ripete confronto a ogni commit anche se la generazione non è cambiata. | Confermato dal sorgente, ottimizzazione da progettare senza indebolire i controlli |
| A45-03 | `tools/ci_lua_stress_required.sh`: possibile residuo del precedente classificatore; verificare riferimenti anche in release/manuali prima di rimuovere. | Candidato, non verificato |
| A45-04 | `IdentityArchive.java` e `LuaArchiveIdentity.java`: cache membership conservativa e fallback completo oltre limite wire; misurare hit/miss e costo con workload ripetuto e revisione modificata. Nessuna variazione di budget o riconoscimento senza misura. | Test host eseguito: 200/200 hit a caldo, 0/20 a freddo; carico reale non verificato |
| A45-05 | `BackupManager.java`: restore non transazionale fra archivi; la 4.4 protegge i singoli file ma il crash tra sezioni può lasciare stato misto. | Limite noto, verifiche di interruzione da progettare |

Lettura diretta parziale: i riscontri sopra derivano da file consultati sul baseline; non sono una revisione semantica completa dei file. Il registro deve conservare questa distinzione. Nessuna Candidate.

### Misura cache

Il test `auditComponentCacheWorkload` usa 32 identità con lo stesso account, 20 query a cache invalidata e 200 a cache calda. Verifica equivalenza degli insiemi e identità dell'oggetto restituito (hit), registra nanosecondi aggregati delle query escludendo l'invalidazione. L'audit Standard esegue soltanto il test aggiunto sul codice di produzione del baseline; risultato e log XML nell'artifact. Nessun dato IRC reale, soglia temporale o pretesa di benchmark su dispositivo; misure con churn, componenti diversi e journal reale ancora da eseguire.


## Risultati audit #1 (13 dicembre 2026)

[Run originale](https://github.com/TIARCA/TIARCA/actions/runs/49133356876) — baseline invariato. Scansione: 1362/1362 file, 0 errori di formato/integrità, 1792 candidati (965 occorrenze risorse potenzialmente senza riferimenti, 368 limiti, 213 legacy, 161 errori ignorati, 43 sicurezza, 31 lifecycle, 11 TODO); 167 gruppi di blocchi duplicati, 9 gruppi blob identici. Non sono altrettanti difetti. Lint Standard e F-Droid: 580 errori e 855 warning ciascuno, non sommare distribuzioni. Report XML Standard consultato integralmente: 570 MissingTranslation, 4 MissingQuantity, 2 ImpliedQuantity, 2 UseAppTint, 1 WrongConstant, 1 SuspiciousIndentation. 157 warning UnusedResources. Risultato CI #1502: verde dopo rerun per HTTP 429 Maven Central. Riproducibilità #673: classificazione verde, audit doppio APK saltato.

Cache host: 32 nodi, 20 query a freddo 345549958 ns totali (0 hit), 200 query a caldo 5001594 ns totali (200 hit). Media 17,2775 ms vs 0,025008 ms, rapporto ~691; workload sintetico, non prestazioni su Android reale.

### A45-06 — correzioni puntuali Lint

- `PrivateHistoryRouter.scopeForNode`: allineata indentazione del return finale (nessun cambio logica).
- `IdentityArchiveBrowser`: costante LineBreaker.BREAK_STRATEGY_SIMPLE richiesta dal parametro.
- `activity_main.xml`, `chat_topic.xml`: app:tint per ImageButton AppCompat.
- `notification_in_app_more`: numero esplicito anche in singolare, coerente in tutte le nove lingue; MainActivity già passa waiting come argomento di formato. Aggiunte categorie few/many per polacco e few per rumeno; plurali corretti anche in `channel_list_secure_wait`. Il controllo strutturale confronta anche le nuove categorie con other.
- Lint mantiene severità e controlli; dopo il primo report sul baseline esamina il nuovo checkout, registra commit e tree; inventario originale immutato. Nessuna baseline Lint di soppressione.

Stato: correzioni implementate, esiti nuova CI/Lint non verificati. 570 segnalazioni di traduzioni mancanti da trattare separatamente: non sono 570 singole traduzioni (una chiave può mancare in più lingue); nessuna soppressione, nessun copia-incolla inglese nelle lingue. Revisione semantica, 855 warning e altri candidati ancora aperti. Il rapporto 4.5 non è concluso.


## Audit #2 — esito e A45-01

CI #1503 e classificazione riproducibilità #674 verdi. Lint F-Droid: 570 MissingTranslation, 856 warning; i 10 errori non traduzione del primo report non risultano più. Lint Standard e misurazione cache del secondo audit interrotti dal download Maven HTTP 429; non sono un risultato di test negativo. Recupero A45-01: loadServers considera base e .bak una sola volta, non .new isolato; lettura UTF-8 tramite AtomicFile per configurazioni, ordine e certificati. Verifica UUID prima della pubblicazione, eliminazione base/.bak/.new con verifica, reset cache trust manager, export certificati attraverso openRead. Due test recovery con riavvio del manager, sidecar orfani e reset certificati. Non è un test di crash fisico su Android. Traduzioni, revisione warning e copertura semantica restano aperte.


## Audit #3 — esito e A45-07

CI #1504 e classificazione riproducibilità #675 verdi; A45-01 test automatici superati, interruzione reale Android non verificata. Lint delle due distribuzioni: 570 MissingTranslation e 856 warning. Secondo workload cache riuscito: 20 query a freddo 162292098 ns, 200 a caldo 1581673 ns, 200/200 hit. Report XML Standard consultato integralmente; StaticFieldLeak in SelectableLinkMovementMethod confermato dal sorgente: singleton conserva TextView, buffer/spans e overlay fino a fine gesto. Rimosso singleton, installazione per vista in entrambi gli adapter, cancellazione callback/overlay al detach e al cambio testo, rilascio intercettazione parent. Test indipendenza e rebind aggiunto. Rimossi 17 TargetApi obsoleti da DrawableWrapper (erano solo annotazioni) e due condizioni SDK O sempre vere/falso, minSdk 28; controllo POST_NOTIFICATIONS >=33 mantenuto. A45-02 parziale: stress fingerprint esclude solo Markdown sotto docs, esempi Lua e codice restano input; aggiunto test di stabilità, cache hit non verificato. Parità inventario Gradle e vecchio classificatore restano aperti. Nessuna soppressione Lint; traduzioni, warning residui e revisione semantica da completare.


## Audit #4 — A45-07 verifica e correzione fixture

CI #1505 fallita in entrambi i flavor per 1 test su 776: `SelectableLinkMovementHitTest.gestureStateIsIndependentAndRebindingCancelsOldNickname`, NullPointerException alla riga 132 nella preparazione della TextView (setText dopo layout, prima del gesto). Il log non contiene stack completo; ipotesi concreta: layout params assenti nella fixture, necessari nel percorso checkForRelayout. Il test ora inizializza direttamente lo span desiderato, imposta layout params come una riga reale e mantiene la sostituzione del testo a gesto in corso e tutte le asserzioni. Nessuna modifica alla logica produttiva o rimozione del test. Esito da verificare. Lint #4: 570 MissingTranslation e 819 warning per flavor, 37 warning in meno rispetto a #3. Inventario e test cache verdi (200/200 hit). Classificazione riproducibilità #676 verde, doppia build saltata.


## Audit #5 — esito e A45-08 localizzazione (primo gruppo)

CI #1506 verde in entrambi i flavor (fixture A45-07 corretta), classificazione riproducibilità #677 verde, doppia build saltata. Cache stress Lua: hit esatto sul job 151159580476; esclusione Markdown verificata in questa sequenza. Lint #5 conferma 570 MissingTranslation e 819 warning per flavor, nessun altro errore. Test cache Identity: 200/200 hit, 196902071 ns/20 query fredde, 1788834 ns/200 query calde. Consultato report XML Standard completo (artifact 16686791819): tutti i 35 rilievi nei gruppi identity_archive.xml (10), lua_eject_strings.xml (12), lua_journal_export.xml (13) riguardano sette lingue. Aggiunte 245 traduzioni effettive in 21 nuovi XML, senza sovrascrivere risorse esistenti, preservando placeholder, a capo Android e comandi Lua letterali. Verifica strutturale durante generazione; ampliato controllo CI con gate di completezza e placeholder su questi tre gruppi in tutte le otto lingue localizzate. Previsti 535 rilievi MissingTranslation residui se Lint conferma il delta; non verificato. Revisione linguistica madrelingua non eseguita. Altri gruppi (identity_browser, private_history, lua_scripts, ecc.), warning e revisione semantica restano aperti.


## Audit #6 — A45-08 localizzazione (secondo gruppo)

CI #1507 verde; classificazione riproducibilità #678 verde, doppia build saltata. Lint #6: 535 MissingTranslation e 819 warning per flavor, confermati 35 rilievi eliminati. XML Standard completo (artifact 16687830248): 44 chiavi mancanti in private_history.xml e 4 in strings_private_presence.xml. Aggiunte 336 traduzioni in sette lingue per questi 48 elementi (14 nuovi XML), preservando i significati delle conferme di cancellazione, protezioni, limiti, comandi IRC e placeholder. Esteso il gate strutturale di completezza ai due gruppi. Attesi 487 MissingTranslation residui se Lint conferma il delta; verifica CI/Lint e revisione madrelingua non ancora eseguite. Nessuna modifica funzionale, nessuna soppressione di Lint. Restano aperti i gruppi non localizzati, 819 warning e la revisione semantica del baseline.


## Audit #7 — A45-08 localizzazione (terzo gruppo)

CI #1508 verde; classificazione riproducibilità #679 verde, doppia build saltata. Lint #7: 487 errori e 819 warning per flavor, prima segnalazione MissingTranslation su identity_browser.xml. Confermato il delta di 48 errori rispetto al precedente audit. Localizzato identity_browser.xml nelle sette lingue mancanti: 76 stringhe e un array di quattro voci per lingua, 539 risorse localizzate complessive (532 stringhe e sette array). Controllati corrispondenza delle chiavi inglese/italiano, numero delle voci, placeholder, comando /archivio reset e valore 512 prima della pubblicazione; esteso il gate strutturale. Attesi 410 errori Lint residui, da verificare. Revisione linguistica madrelingua non eseguita. Nessuna modifica funzionale o soppressione Lint. Restano aperte altre traduzioni, warning e revisione semantica.


## Audit #8 — A45-08 localizzazione (quarto gruppo) e A45-09 testi obsoleti

CI #1509 verde dopo retry Maven HTTP 429; classificazione riproducibilità #680 verde, doppia build saltata. Lint #8: 411 MissingTranslation e 825 warning per flavor, delta -76 errori rispetto a #7; il precedente conteggio atteso includeva un array che Lint non segnalava. Sei avvisi ortografici aggiunti sulle sigle tecniche, non errori funzionali. Localizzati lua_diagnostics.xml e lua_scripts.xml: 61 chiavi in 7 lingue, 427 nuove traduzioni, 14 nuovi XML. Verificati conteggio, placeholder, comando /lua ping, API tiarca.send e versione Lua. Corretto testo diagnostica che affermava erroneamente che gli script utente non erano ancora attivi: la schermata esegue solo probe predefiniti. LuaScriptStorage attuale MAX_KEYS=32, MAX_VALUE_BYTES=8192, MAX_TOTAL_BYTES=131072; vecchio testo 16 chiavi/4 KiB non corrispondeva al codice. LuaScriptsActivity ora formatta il testo con le costanti, anche MAX_NETWORKS_PER_SCRIPT (16), in tutte le lingue; limiti effettivi invariati. Esteso gate strutturale, incluso placeholder booleano. Attesi 350 MissingTranslation residui se Lint conferma il delta; compilazione e revisione madrelingua non verificate. Altri rilievi e revisione semantica aperti.


## A45-02 — fallback Maven Central per CI e audit

CI #1510 verde dopo retry; audit #9 350 errori/827 warning per flavor, confermato il delta di 61 errori. HTTP 429 ricorrente in Inventory resolved dependencies Standard (#1509 e #1510). Introdotto wrapper `tools/ci_gradle.py`: Central primario, Google Cloud USA e Google Cloud EU (massimo tre tentativi per comando; riuso ultimo endpoint riuscito nel job). Retry solo su errore di trasporto o HTTP temporaneo esplicitamente attribuibile all'endpoint selezionato; 404 esplicito solo su mirror. Errori di compilazione, test, Lint, sicurezza e dipendenze non risolte restano bloccanti. Output dei tentativi falliti su stderr per non contaminare inventari/parità. Init Gradle opt-in `tools/ci_maven_mirror.init.gradle` sostituisce solo URL Central, anche buildscript e build incluso, senza modificare Google Maven/JitPack. CI e audit usano wrapper, Candidate, release, verifica riproducibilità e build.gradle non modificati. Test simulati della policy e fixture Gradle offline con included build aggiunti alla CI Standard. Verifica effettiva dei mirror, test CI e completezza dipendenze sui mirror non ancora eseguite. OSV resta controllo coordinate/CVE, non verifica byte-per-byte dei singoli artefatti Maven; hash Gradle/Robolectric esistenti invariati. Fonte URL: https://storage-download.googleapis.com/maven-central/index.html (13/12/2026).


## Audit #10 — A45-02 fallback su risoluzione mancante

CI #1511 verde: 8/8 test del fallback, inclusa fixture Gradle offline con i due URL alternativi, buildscript, repository di progetto e included build. Le normali build CI hanno usato Central, quindi il download reale delle dipendenze attraverso il wrapper sui mirror resta non verificato. Riproducibilità #682: entrambe le build indipendenti e confronti APK/cataloghi verdi. Audit #10 F-Droid: 350 errori/827 warning; Standard non verificato (job 151181507452). Gradle ha riportato `Could not find` per numerose coordinate, incluse Guava e Kotlin, con URL Central nella lista `Searched in the following locations`, senza codice HTTP; il wrapper precedente non effettuava retry. Esteso il fallback al blocco strutturato di risoluzione mancante solo se l'endpoint selezionato compare fra gli URL effettivamente cercati per quel modulo. Non è prova di guasto temporaneo: stessi comandi e coordinate, massimo tre tentativi, fallimento definitivo se nessun endpoint risolve. Aggiunto test su report reale rappresentativo, repository estraneo, assenza di lista, recupero ed esaurimento. Nessuna modifica alle dipendenze, ai repository ordinari o ai controlli. Nuova CI da verificare.


## Audit #11 — A45-08 localizzazione (quinto gruppo) e sorgente per revisione semantica

CI #1512 verde, 9/9 test fallback superati; audit riproducibilità #683 classificazione verde, doppia build saltata. Entrambi i flavor Lint: 350 errori/827 warning; nessun problema Maven, download Gradle via mirror ancora non verificati. Localizzati mode_descriptions.xml (38) e mode_registry_strings.xml (66), 104 chiavi/728 traduzioni in sette lingue, con controllo placeholder e token IRC, gate strutturale esteso. Esaminato IrcModeRegistry.java: `irc_mode_channel_insp_K` non referenziato dal registro corrente, che usa `irc_mode_channel_no_knock` per K; candidato a rimozione soltanto dopo ricerca completa di riferimenti. Nessuna modifica alle regole dei mode. Aggiunto artifact separato `repository-audit-source` con snapshot Git baseline e HEAD del checkout, commit/tree, SHA-256 degli archivi e verifica di ogni blob e modalità eseguibile rispetto a git ls-tree. Solo file tracciati, nessuna directory di lavoro, credenziale o cache non tracciata. Serve per revisione semantica completa e analisi riferimenti incrociati; non è prova di revisione. Attesi 246 MissingTranslation residui se Lint conferma il delta; CI, export, revisione madrelingua non verificati. 4.5 aperta.


## Audit #12 — A45-01 migrazione storici senza sovrascrittura

CI #1513 verde, riproducibilità #684 classificata verde, Lint entrambi i flavor 246 errori/827 warning. Snapshot artifact 16689967963 scaricato: 1362 blob baseline e 1440 blob checkout corrente (tree 6044fab6012b740f620e8364dc37960e7e57dae1), SHA-256 archivi verificati localmente. Revisione di ServerConfigManager e chiamanti storage: il vecchio migrateServerLogs cancellava una destinazione preesistente, ignorava renameTo e cancellava comunque il sorgente. Sostituito con LegacyLogMigration: staging per albero server su filesystem destinazione, copia con sync, pubblicazione senza sostituzione, confronto byte-per-byte prima di eliminare sorgente, conflitti preservati interamente e log esplicito, ripresa dopo copia pubblicata e cleanup interrotto. Nessun merge di storici SQLite differenti. Cinque test JUnit aggiunti (copia DB/WAL, conflitto e altro server, ripresa, errore destinazione, stesso percorso). CI e test su dispositivo non verificati. In caso di conflitto rimane autorevole lo storico esterno e quello interno conservato richiede recupero esplicito; non implementata fusione SQLite. Arresto durante staging può lasciare directory temporanee fuori dai log attivi; durabilità rename dopo perdita di alimentazione non verificata. Restano aperti traduzioni, warning e copertura semantica integrale.


## Audit #13 — A45-03 eliminazione residui e layout duplicati

CI #1514 verde; classificazione riproducibilità #685 verde (doppia build saltata). Lint entrambi i flavor 246 errori MissingTranslation/827 warning. Snapshot corrente artifact 16689849743: 1442 blob, tree 46fbf702d303a80b279ed4d95faeca7d2d82d84e, SHA-256 archivio verificato. Ricerca nomi esatti su tutti i file testuali dello snapshot, escludendo dichiarazioni risorse e registro audit; verifica Lint Standard #13. Rimossi 27 nomi risorsa del vecchio registro mode e 2 del registro attuale non referenziati (29 chiavi, 261 dichiarazioni in 9 directory values). Nessun cambiamento a IrcModeRegistry o logica IRC. Due layout byte-identici activity_monitored_servers e activity_server_reorder avevano un solo chiamante ciascuno: unificati in activity_server_list_items, aggiornati entrambi i chiamanti. Nessun getIdentifier o riferimento dinamico a questi nomi trovato nel sorgente. Rimosso tools/ci_lua_stress_required.sh: nessun riferimento operativo nel tree corrente, sostituito dai classificatori Python; verificati workflow CI, Candidate, Release e riproducibilità. I riferimenti storici nel registro audit restano per tracciabilità. Attesi 29 warning UnusedResources in meno, non verificati. Nuova CI e verifica su dispositivo da eseguire; nessuna attestazione di revisione semantica integrale. 4.5 aperta.
