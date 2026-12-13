# Audit 4.5 — baseline e registro

Baseline immutabile: `93bb75f35eb6c97353ffa75d811831861163c8b8`. Tree: `8350526ab94703cd4084aa1341caf1ec32807f4b`. Inventario live completo (nessuna troncatura): **1362 blob, 12.265.618 byte**. CI #1501 e audit riproducibilità #672 verdi sul baseline. [PR #346](https://github.com/TIARCA/TIARCA/pull/346).

- `4.5-baseline.tsv`: un record per ogni blob (path, SHA, modalità, dimensione, categoria), ordinato per percorso. Questo è il denominatore, non una attestazione di revisione.
- `tools/repository_audit.py`: verifica esatta del registro con Git; lettura e SHA di ogni blob; XML, JSON, AST Python, sintassi bash, immagini/font/JAR, riferimenti risorse e link, candidati limiti/legacy/errori ignorati, blocchi duplicati, verifica byte-per-byte sorgenti Lua contro archivio upstream SHA-256 già documentato. Non esegue codice non fidato. I risultati per file e tutti i candidati sono negli artifact `repository-audit-4.5`.
- Workflow dedicato alla fase 4.5, con lint Standard/Fdroid sul baseline. Non sostituisce la CI e non pubblica APK. Un esito verde della scansione significa che i controlli previsti sono stati eseguiti, non assenza di problemi.
- Registro semantico: inizialmente **pending** per ogni file. Candidati da confermare con lettura del sorgente e chiamanti; distinguere limiti intenzionali, false positività e difetti. Riferimenti dinamici, reflection, JNI, risorse generate, licenze e comportamento Android non sono provati dai soli pattern. Nessuna rimozione sulla sola base di una ricerca testuale.
- Verificare anche la provenienza/licenza delle risorse e dei binari e la conformità F-Droid, con report delle dipendenze della CI sullo stesso baseline.
- Copertura semantica da consolidare per SHA nei passaggi successivi. La 4.5 rimane aperta fino a copertura documentata 100% e decisione esplicita per tutti i problemi confermati. Le nuove modifiche sono delta della 4.6 o richiedono un nuovo baseline.

## Riscontri iniziali da chiudere

| ID | File e riscontro | Stato |
|---|---|---|
| A45-01 | `ServerConfigManager.java`: scrittura AtomicFile in saveServer/persistServerOrder, ma loadServers/loadSavedServerOrder usano FileReader e ignorano eventuale .bak; verificare recupero e cancellazione dei sidecar dopo interruzione. `ServerCertificateManager.java`: percorso analogo. | Confermato dal sorgente, test crash/recovery da aggiungere |
| A45-02 | `tools/ci_lua_stress.py`: il pattern *Lua* include documentazione; `ci.yml`: controllo parità inventari usa la base main in PR, quindi ripete confronto a ogni commit anche se la generazione non è cambiata. | Confermato dal sorgente, ottimizzazione da progettare senza indebolire i controlli |
| A45-03 | `tools/ci_lua_stress_required.sh`: possibile residuo del precedente classificatore; verificare riferimenti anche in release/manuali prima di rimuovere. | Candidato, non verificato |
| A45-04 | `IdentityArchive.java` e `LuaArchiveIdentity.java`: cache membership conservativa e fallback completo oltre limite wire; misurare hit/miss e costo con workload ripetuto e revisione modificata. Nessuna variazione di budget o riconoscimento senza misura. | Test host aggiunto; risultato non verificato |
| A45-05 | `BackupManager.java`: restore non transazionale fra archivi; la 4.4 protegge i singoli file ma il crash tra sezioni può lasciare stato misto. | Limite noto, verifiche di interruzione da progettare |

Lettura diretta parziale: i riscontri sopra derivano da file consultati sul baseline; non sono una revisione semantica completa dei file. Il registro deve conservare questa distinzione. Nessuna Candidate.

### Misura cache

Il test `auditComponentCacheWorkload` usa 32 identità con lo stesso account, 20 query a cache invalidata e 200 a cache calda. Verifica equivalenza degli insiemi e identità dell'oggetto restituito (hit), registra nanosecondi aggregati delle query escludendo l'invalidazione. L'audit Standard esegue soltanto il test aggiunto sul codice di produzione del baseline; risultato e log XML nell'artifact. Nessun dato IRC reale, soglia temporale o pretesa di benchmark su dispositivo; misure con churn, componenti diversi e journal reale ancora da eseguire.
