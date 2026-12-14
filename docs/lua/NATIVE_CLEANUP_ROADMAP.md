# Roadmap unica — terzo consolidamento TIARCA

Concordata il 13 dicembre 2026. Sostituisce integralmente le roadmap precedenti, conservate nella storia Git. Baseline: `a6df713` (CI #1489 e riproducibilità #660 verdi); PR #346, branch `feature/identity-engine-complete`. Versione pubblica invariata 0.9.10 (91000). Le fasi già verificate restano acquisite, ma la Candidate è sospesa.

| Fase | Obiettivo | Stato |
| --- | --- | --- |
| 3.1 | Storage e cronologia: ricerca su tutto l'archivio, eliminazione scansioni ripetute e migrazioni inutilmente ripetute, inventari efficienti | Verificata (CI #1490, riproducibilità #661); inventari incrementali da riesaminare nel 3.6 |
| 3.2 | Gestione RAM: finestra mobile chat, cache e richieste avatar | Verificata (CI #1491, riproducibilità #662) |
| 3.3 | AutoMod e Identity Engine: ridurre operazioni per evento, proiezioni numeriche e riuso cache senza alterare evidenze | Verificata (CI #1492, riproducibilità #663) |
| 3.4 | Rimozione del legacy: chiamanti reali, API, strutture duplicate e overload, temi e importazione | Verificata (CI #1493, riproducibilità #664) |
| 3.5 | Affidabilità: quote metadati coerenti, salvataggi, migrazioni e backup | Verificata (CI #1495, riproducibilità #666) |
| 3.6 | Nuovo audit generale: codice morto, duplicazioni, risorse, dipendenze, notifiche, DCC, limiti residui | Primo passaggio positivo: interventi residui sotto; perimetro non esaustivo |

## Criterio di avanzamento

Prima di ogni modifica verificare lo stato live e il codice reale. Ogni fase richiede test pertinenti e CI verde; non interrompere workflow già in esecuzione. Restare nella stessa PR e branch. Nessuna modifica automatica di versione, tag, release o main. La Candidate è consentita soltanto dopo una nuova revisione che non individui ulteriori interventi concreti e giustificati, e dopo il via dell'utente. Le verifiche Android e le misurazioni reali restano indispensabili. Non rimuovere migrazioni ancora necessarie dalla release pubblica, protezioni della sandbox, scope PVT, autorizzazioni IRC o limiti motivati dalle risorse. Non dichiarare un audit esaustivo senza averne coperto il perimetro.

## 3.1 — primo intervento

Ricerca manuale e ricerca storica Lua usano lo stesso scanner SQLite: 128 righe per batch (non un limite totale), coda storage esistente, uscita anticipata per il primo risultato Lua, cancellazione e debounce nella UI, verifica della vista PVT fra batch. La ricerca manuale conserva solo le corrispondenze e mantiene ricerca letterale, parole intere, eventi e navigazione; un termine molto frequente può ancora produrre molte corrispondenze in RAM (da migliorare nella 3.2). La ricerca Lua mantiene permessi, scope pubblico, cutoff temporale e budget testo IPC. Gli inventari congiunti canali/PVT dopo cancellazione percorrono una sola volta la lista dei DB giornalieri; rimossi inventari canali ripetuti in manutenzione. Non viene introdotto un secondo archivio. La migrazione viene verificata una volta per istanza aperta e ripetuta dopo riapertura, scoperta di nuovi file o errore; nessun marker persistente che possa saltare un ripristino. Le quote aggregano i PVT e raccolgono le porzioni giornaliere nella stessa scansione, mantenendo la ricontrollo delle protezioni prima della cancellazione. Test su 5.202 righe, scope PVT, quote e riapertura. Restano da riesaminare nella 3.1 gli inventari incrementali per giorno e le scansioni ancora ripetute fra manutenzioni separate, con misure prima/dopo. Misure Android non verificate.

## 3.2 — memoria e finestre

La finestra della chat usa il budget preesistente di 500 elementi visivi (messaggi e marcatori giorno), anche dopo la consultazione dello storico. Al superamento rilascia un blocco dal lato opposto al viewport, conservando circa 400 elementi e ricostruendo i cursori fisici da SQLite; nessuna cancellazione su disco. Gli arrivi live non spostano una finestra storica piena; la paginazione può recuperare entrambi i lati. Notifiche incrementali, ID stabili per i messaggi conservati; la selezione viene chiusa se si riduce la finestra, la conferma di cancellazione usa ID non posizioni. Le pagine sono vincolate alla vista privata di origine e rifiutano una variazione dello scope. La ricerca conserva solo ID compatti e una sola anteprima ricaricata, verifica owner/view prima della lettura puntuale; nessun tetto al numero di corrispondenze (indice ancora proporzionale al numero di risultati). Avatar: coda condivisa di richieste coalescenti, una risoluzione/download per chiave attualmente in attesa, cancellazione e rimozione dei task in coda quando l'ultimo subscriber è rilasciato; chiave storica include maschera/tempo/revisioni, non un nuovo riconoscitore o cache persistente. Cache bitmap e TTL esistenti invariati. Test automatici da eseguire; scorrimento, selezione, avatar e consumo effettivo su Android non verificati. Gli inventari incrementali e la valutazione delle scansioni di manutenzione rimasti dal 3.1 sono esplicitamente riportati al prossimo audit 3.6.

## 3.3 — percorsi AutoMod e grafo

AutoMod: memoizzazione della sola migrazione completata per script e istanza SQLite, marker durevole sempre autorevole dopo riapertura, remove o clear; cleanup del vecchio AtomicFile ripetuto solo se non è riuscito. Lettura configurazione/canale/whitelist con una sola query a tre subquery indicizzate durante gli eventi senza comando; i comandi e tutte le modifiche continuano a usare le preferenze attuali, nessuna cache persistente dei consensi o delle whitelist. Il commit di campioni/infrazioni/statistiche non rilegge le impostazioni generiche se non le modifica; quota e transazione rimangono in vigore per le scritture generiche. Restore invalida la decisione pendente. Identity Engine: un solo algoritmo di traversata per UI e moderazione; il percorso degli ID non risolve gli atomi testuali e non alloca oggetti Evidence, conserva gli stessi limiti di proiezione e scadenza delle evidenze. Cache da 4096 riferimenti nodo invariata; LRU per componente intera invece di svuotamento totale per pressione del budget, rimozione integrale di componenti scadute o sovrapposte. Le invalidazioni conservative per nuova/revivificata evidenza, soppressione, retention e cambio generazione restano; nessun cambiamento a soglie, sanzioni, criteri di riconoscimento o schema. Nuovi test su parità proiezioni, migrazione/riapertura, restore, LRU e sovrapposizione; test automatici in corso, benefici reali su Android non verificati. L'efficacia della cache in presenza di molte nuove osservazioni e gli inventari incrementali rimangono da misurare nel 3.6.

## 3.4 — normalizzazione e rimozione duplicati

Verifica dei chiamanti sul ramo corrente e ricerca codice sul ramo principale: rimosso `Script.serverId`, unica lista immutabile `serverIds`; scrittura JSON solo `servers`, lettura del vecchio `server` ancora necessaria per aggiornamenti e backup. Un solo costruttore e un solo percorso di configurazione; `withoutApprovals` esplicito per ripristino/export e marker di consenso. Rimossi overload Java senza chiamanti di `enable`, `storageRevision` e `commitStorage`. Diagnostica del caricamento VM globale usa ancora la prima rete approvata solo per il messaggio di errore, non per autorizzare il traffico. Roster sincrono e paginato condividono il serializzatore di righe osservate; mantenuti i vincoli storici del primo e allineati i byte al limite IPC (esclusivo lato ricevente). I cinque script ufficiali non usano le API sincrone; non è possibile verificare gli script personali installati, perciò l'API Lua documentata resta disponibile (nessuna rimozione indiscriminata). `last_message` ha già la scansione estesa di 3.1. Rimosso import JSON alternativo `ThemeManager.importTheme(BufferedReader)` senza chiamanti, overload export font singolo, accessori duplicati `ImportedTheme.fontData/fontEntryName` e helper single-font. L'unico percorso di importazione JSON/ZIP mantiene la lettura dei vecchi preset, font e migrazioni. L'importazione riserva l'UUID, copia gli asset e salva una sola volta i metadati prima di pubblicare il preset; pulizia del nuovo preset se la copia o il salvataggio falliscono. Test di upgrade riscrittura metadati, equivalenza roster, font v2 tramite asset map e pubblicazione preset con una sola scrittura; test automatici in corso. Il limite dei metadati e la scrittura atomica rimangono nel 3.5; API Lua pubbliche e risorse ancora da riesaminare nel 3.6. Nessun aggiornamento versione, Candidate o release.

## 3.5 — metadati, salvataggi e backup

Indice Lua: limite unico di 32 KiB (8 script × 4 KiB), dimensionato per UUID, 16 reti per script e caratteri JSON escaped; lettura bounded anche per il ripristino del file AtomicFile, controllo prima della scrittura e sul manifest ZIP. Errori normalizzati a 240 caratteri; approvazioni sempre revocate nei backup. Preflight del manifest, hash, storage e config/statistiche AutoMod prima di modificare le preferenze; i dati bounded già verificati vengono riusati per il ripristino. Preset: metadati UTF-8 bounded al limite già usato per il formato portabile, scrittura AtomicFile con verifica, pubblicazione dopo successo, recupero del .bak, file malformati conservati; errore di persistenza migrazione non cancella il preset. Font/asset e sfondo: staging e rename atomico senza cancellare preventivamente il file precedente. Backup generale: JSON e asset dichiarati dei preset con UUID invariati, sfondo attivo, nessuna cattura delle preferenze del preset attivo sugli altri; validazione dimensionale e staging prima delle modifiche alle preferenze, sostituzione della directory dei preset con recupero della precedente se il rename fallisce. Vecchi backup JSON senza asset rimangono leggibili; nessun riutilizzo implicito di immagini locali non presenti nel backup. Test aggiunti su indice oltre 16 KiB, salvataggio/rilettura preset e backup con sfondo distinto. Ripristino globale (server, preferenze, SQLite, Lua) non è una singola transazione: resta da approfondire la resistenza a guasti di I/O durante il ripristino globale. Test CI e misurazioni Android non ancora verificati.


## 3.6 — esiti del nuovo audit (13 dicembre 2026)

Baseline verificata `44075db`, CI #1495 e riproducibilità #666 verdi. L'inventario Git ricorsivo non è troncato: 1.523 elementi (file e directory), 721 sorgenti Java inclusi test, 430 file in app/src/main/res, 177 sorgenti Java di test. Non equivale alla revisione semantica di tutti i file. Il primo passaggio ha letto i percorsi effettivi di quota/retention, grafo, backup, DCC, notifiche, Gradle e manifest.

Problemi concreti (analisi statica, non riprodotti su Android):
- DCCManager.onClosed, entrambe le varianti: la variabile download viene assegnata anche ai candidati non corrispondenti; se nessuno corrisponde e la lista non è vuota, si scrive nello storico un download estraneo. onDownloadDestroyed aggiunge allo storico anche se remove non ha rimosso nulla. DCCReverseClient.close può notificare la chiusura sia attraverso client.close sia direttamente; finalizzazione una sola volta da verificare.
- DCCTransferListAdapter.onHistoryEntryCreated/Removed notifica posizioni rispetto a getDownloadsStart invece di getHistoryStart. Le eliminazioni fuori dalla porzione caricata non aggiornano il contatore. La cache incrementale usa OFFSET e conserva tutte le righe già visitate. DCCNotificationManager e DCCTransferListAdapter duplicano il calcolo del progresso e non proteggono la divisione da una dimensione zero; DCCClient accetta dimensioni non positive come sconosciute. Verificare anche la chiusura di stream/socket durante setup abortito e la cancellazione UPnP fuori dal lock.
- ChatLogStorageManager.enforceQuota ripete occupiedBytes su tutti i server prima del batch e prima di ciascuna cancellazione; ogni invocazione apre i DB giornalieri. maintainAllHistories apre sessioni separate per PVT/canali/prune; deleteQuotaSegments rifà inventario per protezioni e dopo la cancellazione. Ottimizzare le scansioni e misurare aperture/query prima e dopo, senza riutilizzare stime stale per decisioni distruttive e senza aggirare le protezioni.
- NotificationManager.onMessage (blocco synchronized(channelManager)) chiama updateSummaryNotification che acquisisce i lock delle mappe di tutti i server e legge i manager; clearAllNotifications fa l'inverso, tenendo il lock della mappa durante cancelNotification. Inversione dell'ordine dei lock concreta; deadlock su Android non riprodotto. Anche la cache mCompiledPatterns conserva chiavi NotificationRule: verificare invalidazione su modifica/rimozione e restore delle regole. NotificationRuleManager.saveUserRuleSettings scrive direttamente il file; non atomico.
- BackupManager.importPreferencesFromJson chiama SettingsHelper.clear prima di decodificare/validare l'intero JSON. La 3.5 ha anticipato preflight Lua e preset, ma un JSON preferenze malformato può ancora produrre modifiche irreversibili; ripristino globale con guasti I/O non atomico. Verificare anche coerenza di asset/preset durante restore interrotto.
- IdentityArchive.moderationIds svuota tutte le componenti al cambio della revisione globale; invalidazione conservativa intenzionale. Il beneficio di un'invalidazione selettiva non è verificato: prima misurare hit/miss e costo, non indebolire la correttezza.
- Dipendenze: CI verde include inventari Maven risolti, controllo OSV, test Standard/Fdroid e verifica APK; release usa minifyEnabled e shrinkResources. Nell'albero Git l'unico .jar/.aar/.so trovato è gradle-wrapper.jar. Non dimostra assenza di dipendenze inutilizzate, vulnerabilità non note o risorse morte. Non rimuovere CameraX, UPnP, updater o risorse dinamiche solo per assenza di riferimenti diretti. Lint UnusedResources e verifica dei riferimenti Java/XML/JNI/manifest/reflection e inventari APK ancora da eseguire.

### Coda di consolidamento successiva (proposta dall'audit; Candidate sospesa)

| Fase | Obiettivo | Stato |
| --- | --- | --- |
| 4.1 | DCC: finalizzazione idempotente, associazione corretta, storico/posizioni e progresso robusto; test diretti/reverse | Verificata (CI #1497, riproducibilità #668); Android non verificato |
| 4.2 | Storage: ridurre le aperture e gli inventari duplicati, mantenere la protezione live, misurare costi per quota/retention | Verificata (CI #1498, riproducibilità #669); Android non verificato |
| 4.2-bis | Efficienza CI: job Lua parallelo, prova esatta dello stress per PR, inventari Gradle accorpati e controllo obbligatorio invariato | Verificata (CI #1499, riproducibilità #670); cache hit e tempi a regime da verificare |
| 4.3 | Notifiche: ordine lock, aggiornamento riepilogo, cache delle regole e persistenza atomica | Verificata (CI #1500, riproducibilità #671); Android non verificato |
| 4.4 | Backup: preflight preferenze e altri dati, comportamento in caso di restore interrotto e fallimenti I/O | Verificata (CI #1501, riproducibilità #672); interruzione reale non verificata |
| 4.5 | Audit esaustivo dell'intero repository, registro di copertura per file, analisi automatizzate e revisione semantica, misure cache Identity Engine | In corso: baseline 1362 file, registro e scansione integrale predisposti; revisione semantica non completata |
| 4.6 | Ripetere audit sul nuovo HEAD; Candidate solo con esito negativo e via utente | Da fare |

Non dichiarare il 3.6 esaustivo o la Candidate pronta: i problemi sopra sono sufficienti a mantenere il blocco concordato. Nessuna modifica di produzione in questo commit di audit.


## 4.1 — DCC

Chiusure: associazione esatta al client diretto/reverse e rimozione una sola volta; chiusura transport idempotente, callback fuori dal lock del reverse, rimozione sessioni upload una sola volta e snapshot durante chiusura server. Rimozione UPnP fuori dal lock; niente aggiornamenti download dopo finalizzazione. Stream non compatibili e socket di setup abortito chiusi. I byte ricevuti vengono scritti prima della chiusura EOF. Progresso comune, indeterminato per totale non positivo, saturato e senza overflow. Storico: ordinamento data/id deterministico con indice SQLite, callback solo per inserimenti/cancellazioni riusciti, pagina RAM di 32 righe (nessun limite storico), invalidazione e ricalcolo count dopo modifica, bind sicuro in caso di pagina cambiata. Selector: rimuove chiavi processate dall'insieme selectedKeys. Test: matching/duplicati, progressi zero e long, chiusure diretta/reverse prima di avvio, trasferimenti loopback con EOF e dimensione ignota, upload loopback con ACK finale e pagine SQLite. Socket di connessione diretta cancellabile durante setup, creazione file locale CREATE_NEW per collisioni concorrenti, cleanup mapping una volta senza fallback se la cancellazione è già stata reclamata. Selector espelle chiavi cancellate e non mantiene interesse OP_WRITE dopo EOF upload; formattazione dimensioni senza overflow e indice unità fuori scala. Trasferimenti reali su Android, UPnP/NAT, file >4 GiB, protocollo ACK e robustezza a I/O non verificati; non modificare protocollo/semantica di file senza test reali. Candidate resta sospesa.


## 4.5 — criterio di copertura obbligatorio (decisione del 13 dicembre 2026)

Audit **integrale**, non campionamento. Congelare l'HEAD di partenza e costruire un inventario di tutti i blob versionati (path, SHA, categoria); aggiornare il registro quando l'HEAD cambia. Ogni file deve avere una riga di copertura con metodo di verifica effettivamente eseguito, esito e motivazione/riscontro. Suddividere per moduli, Java applicativo/test, C/C++/JNI, Lua, XML e tutte le risorse/localizzazioni, manifest, Gradle/dipendenze, strumenti Python/shell, workflow, documentazione e asset/binari. Per i sorgenti vendorizzati/generati verificare provenienza, versione, integrità, patch locali, uso e licenza; per gli asset binari usare controlli di formato, dimensione e riferimenti invece di una finta revisione testuale. Nessun file ignorato senza motivazione esplicita e verifica adeguata al tipo.

Analisi automatizzate dell'intero perimetro (compilatore/lint, riferimenti Java/XML/JNI/reflection e risorse dinamiche, duplicazioni, dipendenze effettive, test, schemi/migrazioni DB, permessi, ciclo vita, cache, limiti, backup, configurazione, sicurezza) seguite da revisione semantica per modulo e verifica dei candidati alla rimozione; non confondere assenza di riferimento statico con codice morto. Registrare risultati e falsi positivi, interventi, test e misure prima/dopo. Misurare separatamente cache Identity Engine con hit/miss e costo, non modificare soglie/consensi per migliorare una metrica.

Denominatore: numero di file effettivamente versionati sul commit auditato (non directory). Riportare coperti/totale per categoria, analisi automatiche vs revisione semantica, elementi non verificati e metodo per chiuderli. Stato 4.5 completata solo con copertura documentata del 100% del perimetro e nessun finding giustificato lasciato aperto senza decisione esplicita. 4.6 verifica delta dal baseline e ripete le analisi sui file modificati e sui chiamanti impattati, rivaluta gli esiti e verifica CI. Non equivale a prova matematica dell'assenza di bug né sostituisce test Android. Candidate sospesa fino al via dell'utente.

## 4.2 — manutenzione storage

Un'unica sessione offline e operazione serializzata per retention canali/PVT e prune. Snapshot giornaliero transitorio (non persistente, non riusato tra operazioni), aggregazione comune e rilettura dei soli giorni modificati dopo la cancellazione; gruppi PVT e protezioni rivalutati sulla coda prima delle modifiche. Quota: stessa fotografia per validare i segmenti esatti, nuovo inventario solo dei DB modificati e prune limitato ai giorni modificati; gli altri giorni vengono compattati dalla manutenzione giornaliera. Nessuna modifica alle durate, soglie VACUUM, limiti o autorizzazioni. Controllo globale occupiedBytes effettivo dopo ciascun batch, non sostituito dalle stime logiche; eliminati i controlli consecutivi duplicati prima del batch e della cancellazione. Test con contatore di acquisizioni dei file (non aperture fisiche): su un DB con retention disattivata 3 attese nel percorso separato vs 2 nel nuovo; cancellazione combinata 3, con canali protetti, PVT collegati e protezioni; quota su due DB, uno modificato, 4 attese invece delle 7 del percorso precedente (inventario PVT 2 + mutazione 1 + prune 2 + inventario finale 2). Conteggi attesi da codice e assert, non misurati finché la CI non li esegue. Tempo reale, allocazioni e I/O Android non verificati. Rimangono le misure globali effettive necessarie prima di nuove cancellazioni; non introdotto cache persistente dei conteggi. 


## 4.2-bis — efficienza dello sviluppo (13 dicembre 2026)

CI #1496 Standard 407 s, CI #1497 Standard 361 s (media 384 s, tempi dei job, senza coda); stress Lua 182 s in entrambe, inventari Standard 44/38 s, build/test 147/104 s. I controlli richiesti nel ruleset Protect main restano esattamente `test (Standard)` e `test (Fdroid)`: Standard è ora un gate fail-closed con esito della matrice Android e del job Native Lua, non uno skip. Native Lua esegue sempre regressioni host; stress 5/10/25/50 msg/s eseguito sempre su main, in PR può riusare solo un proof positivo con fingerprint identico e chiave esatta circoscritta alla PR. Fingerprint include tutti gli input rilevanti conservativi, entry Git (path/mode/blob) e identità del runner/toolchain; errore di calcolo o mancato cache hit impone stress. Nessun proof release. Prima esecuzione nuova chiave: stress completo in parallelo. Inventario Gradle: report nativi separati, stessa configurazione e nomi file, esecuzione accorpata per app/chatlib; buildscript e plugin restano distinti, OSV online ad ogni CI e gate invariato. Verifica obbligatoria di parità dei coordinate set con i report CLI originali quando cambia la generazione inventario (o confronto Git incerto); prima esecuzione può essere più lunga per questa verifica. Controllare tempi effettivi nei run successivi; test automatici del classificatore e gate ancora da verificare. Nessuna modifica a release, candidate, riproducibilità, versione o protezione main. Preparare le fasi successive senza interrompere i workflow; audit 4.5 con registro per file da automatizzare nella sua fase, nessuna riduzione della copertura.


## 4.3 — notifiche

Riepilogo: richieste coalescenti sulla coda UI, snapshot delle mappe senza lock annidati con i manager canale, snapshot atomico dell'ultimo messaggio effettivamente notificato e del relativo channel ID. Nessun accesso a indice basato su count non più valido; ricalcolo anche dopo dismiss; rimozione dei manager prima della cancellazione fuori dal lock mappa, retire impedisce nuove notifiche su un manager rimosso; stato di visualizzazione/cancel sotto un solo monitor per canale, identificatori atomici. Callback unread su copia delle liste, senza lock della lista durante chiamate esterne. Cache pattern a chiavi deboli per connessione, compilazione statica lazy dopo Gson e rimozione cache dinamica quando passa a statica/null, invalidazione a cambio nick/regex mantenuta; confronto UUID per valore, precedenza regole invariata, regole disabilitate non valutate. Lista utente copy-on-write per iterazioni durante modifica. Regole: parsing e validazione completa prima di pubblicare, AtomicFile UTF-8 con serializzazione preventiva, chiusura stream, sync e recupero; backup globale rimane nella 4.4. Test su snapshot dell'ultimo messaggio effettivamente pubblicato, dismiss/retire, cache dinamica/statica e ripristino AtomicFile dopo scrittura abortita; verifica readback della scrittura. Android, concorrenza reale, durata e allocazioni non verificati. CI #1499 durata 252 s dal primo job all'ultimo; #1496/#1497 media 384 s, -34,4%; primo run ha fatto stress completo 182 s e parità inventari 76/79 s, riproducibilità #670 completa 313 s. Misurare #1500/seguito per cache hit e tempi a regime.


## 4.4 — preflight e ripristino

Preflight di tutte le sezioni note prima di modificare preferenze, connessioni e archivi: JSON preferenze, tipi numerici opzionali (compatibili con vecchi backup), regole, alias, UUID server/registry e certificati, file custom con nomi foglia, doppioni ZIP, staging dei binari e ricostruzione del database contatori in schema noto dopo quick_check. Lua e preset mantengono il proprio preflight. Una sola commit clear+put delle preferenze, verifica risultato; controllo tipi rispetto ai default generati (inclusi getter String[] serializzati come stringa e long legacy); asset disponibili prima della preferenza; font mancante nei backup legacy torna al default. Export su file temporaneo, rename atomico e riapertura contatori in finally; flush dei contatori prima di close. Salvataggi server/ordine/alias/certificati atomici con readback, aggiornamento del trust manager su sostituzione; vecchi server esclusi e dati derivati eliminati solo dopo scrittura delle nuove configurazioni; DB contatori sostituito dopo chiusura senza unlink preventivo. Soppressione della cattura grafica durante restore e rollback directory preset se installazione sfondo fallisce. Test nuovi: JSON invalido, alias invalido, UUID incoerente, DB corrotto, tipi numerici esatti. Nessuna garanzia di transazione globale fra SQLite, file, preferenze, preset e Lua: arresto a metà installazione, errore fisico di disco, concorrenza reale con listener e font/preset su Android non verificati. Non dichiarare rollback totale; eseguire test di interruzione e ripristino reale prima della Candidate. CI #1500 294 s; Fdroid 288 s (test/build 185 s, inventario 84 s), Lua 198 s in parallelo; stress non riutilizzato; il filtro conservativo include anche docs/lua/NATIVE_CLEANUP_ROADMAP.md, modificato tra #1499 e #1500, e quindi cambia l'impronta; ulteriore variabilità ambiente non verificata, riproducibilità #671 classificata senza doppia build. Nessun cambio workflow in questa fase.


## 4.5 — registro operativo

[Baseline e registro audit](../audit/README.md), inventario immutabile di 1362 blob. Scansione automatizzata per file sul baseline e lint delle due distribuzioni separati dalla CI ordinaria. Non chiudere la fase solo perché la scansione o la CI sono verdi. Leggere report, confermare i candidati, registrare la revisione semantica e misure cache; risolvere i finding confermati o documentare la decisione.


### 4.5 — primo esito e correzioni puntuali

Audit #1: 1362/1362 file esaminati automaticamente, zero errori di formato/integrità; 1792 candidati e Lint 580 errori/855 warning per flavor, non equivalenti a bug confermati. Cache host 200/200 hit, media 0,025 ms vs 17,28 ms a freddo. Correzioni per 10 errori non MissingTranslation implementate; Lint successivo sul checkout corrente, senza soppressioni. 570 chiavi con traduzioni mancanti e revisione semantica ancora aperte. Dettagli nel [registro](../audit/README.md). CI #1502 verde dopo retry HTTP 429; riproducibilità #673 classificata verde.


### 4.5 — A45-01 recupero configurazioni

CI #1503 verde; audit #2 F-Droid 570 errori di traduzione, 856 warning, 10 errori puntuali eliminati; Standard non verificato per HTTP 429. Implementato recupero AtomicFile anche in lettura/cancellazione server, ordine, certificati e backup; due test di regressione da eseguire. Nessun cambio versione o Candidate.


### 4.5 — A45-07 gesti e codice compatibilità

CI #1504 verde, Lint #3 570 errori traduzione/856 warning per flavor, cache sintetica 200/200 hit. Rimosso singleton stateful dei gesti nickname, annullamento su rebind/detach, test di regressione; rimosse annotazioni TargetApi ridondanti e condizioni SDK O impossibili. Fingerprint stress esclude Markdown sotto docs (non gli script Lua). Verifiche nuove in corso, audit non chiuso.


### 4.5 — verifica A45-07

CI #1505: un test su 776 fallito in ciascun flavor durante la preparazione della TextView; corretta fixture con layout params e inizializzazione diretta dello span, mantenute asserzioni e rebind durante gesto. Nuova CI da verificare. Lint #4: 570 errori di traduzione, 819 warning per flavor (-37). Nessuna nuova funzione, versione invariata.


### 4.5 — A45-08 primo gruppo traduzioni

CI #1506 verde, audit #5 570 MissingTranslation/819 warning, cache stress Lua riutilizzata. Aggiunte 245 traduzioni per 35 chiavi in 7 lingue (archivio identità, conferma Kill/Espelli, esportazione journal), gate strutturale su gruppi completi. Attesi 535 MissingTranslation residui, verifica Lint e revisione linguistica non ancora eseguite. 4.5 aperta.


### 4.5 — A45-08 secondo gruppo traduzioni

CI #1507 verde; audit #6 conferma 535 MissingTranslation/819 warning per flavor. Aggiunte 336 traduzioni di 48 chiavi in 7 lingue (storici privati/canali e presenza nei PVT), esteso gate strutturale; attesi 487 errori residui, non verificati. 4.5 resta aperta.


### 4.5 — A45-08 terzo gruppo traduzioni

CI #1508 verde; audit #7 conferma 487 errori/819 warning per flavor. Localizzato Identity Browser (76 stringhe e un array per ciascuna delle 7 lingue mancanti), 539 risorse, gate strutturale esteso. Attesi 410 errori residui, non verificati. 4.5 aperta.


### 4.5 — A45-08 quarto gruppo e A45-09 testi obsoleti

CI #1509 verde dopo retry HTTP 429; audit #8 411 errori/825 warning per flavor. Localizzati diagnostica e gestione script Lua (61 chiavi, 427 traduzioni), rimossa dicitura obsoleta sulla disponibilità script, limiti storage/reti mostrati dalle costanti reali. Attesi 350 errori residui, non verificati. 4.5 aperta.


### 4.5 — A45-02 fallback repository Maven

CI #1510 verde dopo retry HTTP 429; audit #9 conferma 350 errori/827 warning. Aggiunto fallback CI/audit Central → Google USA → Google EU su errori temporanei specifici, riuso endpoint per job, test policy e fixture Gradle offline. Build locale, Candidate, release, riproducibilità invariati. Nuova CI e funzionamento su download reali non verificati. 4.5 aperta.


### 4.5 — verifica A45-02 fallback

CI #1511 verde, 8/8 test fallback; riproducibilità #682 doppia build e confronti verdi. Audit #10 F-Droid 350 errori/827 warning, Standard non verificato per dipendenze `Could not find` con URL Central nella lista di ricerca. Esteso retry a questo formato preciso, stessi artifact e massimo tre tentativi, test aggiunto. Nuova CI da verificare; download effettivi con fallback Gradle non verificati. 4.5 aperta.


### 4.5 — A45-08 quinto gruppo e snapshot semantico

CI #1512 verde, fallback 9/9 test; audit #11 conferma 350 errori/827 warning per flavor. Localizzati mode IRC (104 chiavi, 728 traduzioni), esteso gate. Aggiunto export verificato di baseline e checkout corrente per revisione semantica, candidato risorsa insp_K da verificare su tutto il tree. Attesi 246 errori residui, non verificati. 4.5 aperta.


### 4.5 — A45-01 trasferimento storici

CI #1513 verde, audit #12 246 errori/827 warning, snapshot scaricati e hash verificati (1362/1440 blob). Eliminato rischio di cancellazione sorgente dopo rename fallita/sovrascrittura: migrazione per albero server senza merge, confronto byte-per-byte, conflitti conservati, 5 test aggiunti. Nuova CI e verifica su Android non eseguite. 4.5 aperta.


### 4.5 — A45-03 rimozione residui verificati

CI #1514 verde; audit #13 246 errori/827 warning. Ricerca sul tree completo di 1442 blob e Lint: eliminate 29 chiavi mode inutilizzate (261 dichiarazioni), unificati due layout identici, rimosso vecchio classificatore shell senza chiamanti operativi. Attesi 29 warning in meno, nuova CI non verificata. 4.5 aperta.


### 4.5 — A45-08 sesto gruppo e A45-03 residui

CI #1515 e classificazione riproducibilità #686 verdi. Audit #14: 246 errori MissingTranslation, 795/798 warning; fallback Maven Google US riuscito. Aggiunte 154 traduzioni per 22 chiavi in 7 lingue, gate strutturale esteso a 9 gruppi; eliminate 2 chiavi legacy della vecchia preferenza messaggi privilegiati (16 dichiarazioni), nessuna modifica alle migrazioni. Attesi 222 errori residui, non verificati. 4.5 resta aperta, nessuna Candidate.


### 4.5 — A45-08 settimo gruppo

Audit #15: 222 errori MissingTranslation, 796 warning per flavor, CI #1516 e workflow riproducibilità #687 verdi. Aggiunte 203 traduzioni per 29 chiavi in 7 lingue (configurazione server, verifica SimosNap, WHOWAS e utenti ignorati); gate esteso. Attesi 193 errori residui, non verificati. 4.5 aperta, nessuna Candidate.


### 4.5 — A45-08 ottavo gruppo

Audit #16: 193 errori MissingTranslation, 793/796 warning; CI #1517 e workflow riproducibilità #688 verdi. Aggiunte 280 traduzioni e 7 array completi (sfondi, preset, stato utente e guida offline), gate esteso. Attesi 153 errori residui, non verificati. 4.5 aperta, nessuna Candidate.


### 4.5 — A45-08 configurazione iniziale e interazioni

Audit #17: 153 MissingTranslation, 796 warning per flavor, CI #1518 e workflow riproducibilità #689 verdi. Aggiunte 371 traduzioni di 53 stringhe e 21 array (configurazione iniziale, swipe nickname, messaggi privilegiati); gate esteso ai tre gruppi. Attesi 100 errori residui in strings.xml, non verificati. 4.5 aperta, nessuna Candidate.


### 4.5 — A45-08 blocco conclusivo e strategia di consolidamento

Audit #18: 100 MissingTranslation, 796 warning per flavor, CI #1519 e workflow riproducibilità #690 verdi. Aggiunte tutte le 700 traduzioni segnalate (100 chiavi × 7 lingue), gate strutturale esteso. Attesi zero errori Lint, non verificato. Su indicazione dell'utente, proseguire per blocchi ampi di correzioni a basso rischio, separando interventi funzionali delicati. Dopo le traduzioni: warning per categoria, riferimenti e risorse inutilizzate, duplicazioni e limiti, revisione semantica e verifica finale. Nessuna Candidate.


### 4.5 — A45-03 blocco ampio risorse inutilizzate

Audit #19, CI #1520 e classificazione riproducibilità #691 verdi; zero errori Lint Standard, 796 warning (126 UnusedResources), Lint F-Droid verde. Verificate 126 risorse: rimosse 115, conservate 11 per licenza o strumenti di traduzione. Rimosse 803 dichiarazioni XML e 20 drawable, preservati i riferimenti delle impostazioni e tutti gli elementi non interessati. Controllo strutturale traduzioni, README e diff locali superati; nuova CI/Lint non verificati. Prossimo blocco: warning funzionali e qualità del codice, poi strumenti legacy, duplicazioni, limiti e copertura semantica. 4.5 aperta, nessuna Candidate.


### 4.5 — A45-10 normalizzazione indipendente dalla lingua

Audit #20 e CI #1521 verdi: zero errori Standard, 670 warning (-126), UnusedResources 11 (-115). Corretti tutti i 19 rilievi DefaultLocale in 8 classi, mantenendo la formattazione locale dei valori visibili, protetti filtri nulli/vuoti; due test aggiunti per stato chat con locale turco. Nessun cambiamento a CASEMAPPING o database. CI/Lint nuovi non verificati. Rilievi leak, persistenza, API e accessibilità da approfondire come registrato nell'audit. 4.5 aperta, nessuna Candidate.


### 4.5 — A45-11 plurali e prima tranche accessibilità

Audit #21 e CI #1522 verdi: 0 errori, 651 warning Standard (-19), DefaultLocale azzerati. Completati tutti i 92 plurali MissingQuantity e corretti 16 gruppi di testi singolare/plurale; accessibilità: 20 immagini decorative dichiarate tali e tre FAB etichettati. 23 XML verificati localmente, gate traduzioni e README verdi, SHA blob remoti coincidenti. Nuovo Lint/CI e verifica TalkBack non eseguiti. Continuare con warning funzionali e prestazioni, strumenti legacy e revisione semantica. 4.5 aperta, nessuna Candidate.


### 4.5 — A45-12 aggiornamenti liste e guida

Audit #22 e CI #1523 verdi: 0 errori, 533/536 warning Standard/F-Droid, MissingQuantity azzerati, ContentDescription 16. Scheda server: eliminati riferimenti alle righe espanse espulse, aggiornamenti puntuali, posizione holder corrente e guardie null; limite 200 invariato. Chat: rimozione puntuale delle righe al rilascio offscreen. Guida: normalizzazione ricerca per voce immutabile e DiffUtil con intestazioni. Tre test aggiunti, nuova CI/Lint e misure reali non verificati. Restano call site più complessi, altri warning e copertura semantica. 4.5 aperta, nessuna Candidate.


### 4.5 — A45-13 strumenti obsoleti e risorse residue

Audit #23 e CI #1524 verdi: 0 errori, 533 warning per flavor, NotifyDataSetChanged 32, UnusedResources 11. Eliminati otto strumenti di traduzione legacy senza chiamanti attivi e dieci risorse residue (90 dichiarazioni); conservata licenza font. Localizzati tre array di impostazioni formato in sette lingue (21 array, 70 voci). Rafforzato gate CI per completezza, duplicati, riferimenti e non-vuoto; 810 risorse generali per lingua, zero anomalie, sei prove negative respinte, README e diff locali verdi, tree locale/remoto identico. Nuovo Lint/CI non verificati. Proseguire con duplicazioni, limiti e warning funzionali aperti; copertura semantica non conclusa. 4.5 aperta, nessuna Candidate.


### 4.5 — A45-14 validazione e quote storage Lua

Audit #24 e CI #1525 verdi: zero errori, 522 warning per flavor, UnusedResources 1 (licenza conservata). Unificata la validazione storage e mirror IPC; conteggio UTF-8 incrementale per batch generici, niente scansione senza mutazioni, quote e atomicità immutate. Tre test JUnit aggiunti; confronto locale Java 17 su 2000 batch sintetici: zero differenze, 215 accettati e 1785 respinti. Tree locale/remoto identico. Nuova CI/Lint, test Android e misure reali non verificati. Ulteriori limiti e duplicazioni, backup, sicurezza e copertura semantica restano aperti. Nessuna Candidate.


### 4.5 — A45-15 ordine server nel backup

Audit #25 e CI #1526 verdi: zero errori e 522 warning per flavor. Ripristino dell'ordine dei server tramite sezione opzionale server_order.json, validata prima di mutare i dati, fallback legacy all'ordine delle voci ZIP; nessun effetto collaterale sul riordino delle connessioni automatiche. Due test aggiunti, gate traduzioni/README/diff e corrispondenza tree tecnico locale/remoto verificati; nuova CI/Lint/test Android non verificati. A45-05 (transazione globale del restore) rimane aperto, richiede strategia di recovery e test dedicati. 4.5 aperta, nessuna Candidate.

### 4.5 — A45-16 riconnessione automatica e riordino

CI #1528, audit #27 e workflow riproducibilità #699 verdi; A45-15 verificato automaticamente. Stato riconnessione atomico con recupero, lettura chiusa, snapshot/scritture serializzati, filtro righe invalide e duplicati, formato esistente conservato. Riordino con mappa UUID-posizione; tre test aggiunti. Nuova CI/Lint e comportamento Android non verificati, nessuna garanzia di flush al termine del processo. A45-05 e copertura semantica aperti, nessuna Candidate.

### 4.5 — A45-17 contatori notifiche

CI #1529, audit #28 e riproducibilità #700 verdi. Corretta duplicazione delle righe contatori al secondo setFirstMessageId, indice univoco e recupero transazionale della riga originale senza sommare duplicati, DB/backup versione 2 invariata. Due test aggiunti, CI/Lint e DB reale non verificati. A45-05 e copertura semantica aperti, nessuna Candidate.

### 4.5 — A45-18 revisione per moduli e copertura corrente

CI #1530, audit #29 e riproducibilità #701 verdi. Mantenuta baseline immutabile e aggiunta scansione completa del checkout corrente; registro per path/SHA, conteggi per modulo e stati pending/partial/reviewed/reviewed-open/stale. Due letture integrali documentate e cinque parziali, nessuna falsa attestazione del resto. Test del registro aggiunti. Nuova CI/audit non verificati. Proseguire con moduli completi, iniziando da notifiche/coda contatori e backup, poi altri moduli; A45-05 aperto. Nessuna Candidate.

### 4.5 — A45-19 coda contatori

CI #1531 e audit #30 verdi; corrente 1538 file, 840 candidati. Coda ordinata sul worker, batch atomici, retry senza scavalcare il primo fallito, reset/letture/marker come barriere, nessun blocco in attesa del DB chiuso. Due test aggiunti. Nuova CI/Lint e comportamento Android non verificati; errore permanente e recupero dopo morte del processo restano limiti. A45-05 aperto, nessuna Candidate.

### 4.5 — A45-20 integrazione contatori e ciclo di apertura

CI #1532 e audit #31 verdi; impedita riapparizione dei contatori dopo reset con callback tardivo, scheda server solo RAM, input null esclusi dalla FIFO, reset duplicato eliminato, retry apertura temporaneamente fallita senza riaprire durante backup. Tre test aggiunti. Nuova CI/Lint e comportamento Android non verificati; timeout close, I/O permanente e A45-05 ancora aperti. Nessuna Candidate.

### 4.5 — A45-21 regole notifiche

CI #1533 e audit #32 verdi; validazione regex prima della pubblicazione, scope prima della compilazione/match, copia indipendente delle liste, riuso scrittura atomica comune. Due test aggiunti; registro aggiornato per A45-20. Nuova CI/Lint e comportamento Android non verificati. A45-05 aperto, nessuna Candidate.

### 4.5 — A45-22 valutazione regole notifiche

CI #1534 e audit #33 verdi. Normalizzazione una volta per messaggio e match riusati per notifica/menzione/replay, precedenze e preferenze conservate. Tre test aggiunti, registro aggiornato per A45-21. Nuova CI/Lint e prestazioni Android non verificate. A45-05 aperto, nessuna Candidate.

### 4.5 — Coordinamento per moduli dopo A45-22

CI #1535 e audit #34 verdi; workflow #706 classificazione verde, doppia build saltata. Coda operativa [Q1–Q8](../audit/COORDINATION.md) e protocollo single-writer per coordinamento autonomo, senza duplicare la roadmap. Primo Q1, poi moduli indipendenti e riconciliazione completa; 4.6 solo dopo i criteri di copertura. Nessun task autonomo attivato o verificato. A45-05 aperto. Nessuna Candidate.

### 4.5 — Q1 / A45-23 persistenza regole notifiche

CI #1536 e audit #35 verdi. Riscontro Dot confermato: editor ignorava esito salvataggio; commit del draft prima di pubblicazione, lista con controllo snapshot e persist immediato per toggle/swipe/undo/fine drag, messaggio errore in nove lingue, vecchio canale non cancellato prima del commit. Due test aggiunti. Nuova CI/Lint, verifica Android e atomicità globale dei backup non verificate. Q1 aperto, nessuna Candidate.

### 4.5 — Q1 / A45-24 ciclo worker e receiver

CI #1537 e audit #36 verdi. Richiesta close abbandonata non lascia il DB in pausa, statement chiusi prima del backup, ripresa/retry espliciti, batch long, controllo self-wait e intent malformati. Tre test aggiunti, registro semantico aggiornato. Nuova CI/Lint, worker su dispositivo e recovery globale non verificati. Q1 aperto, nessuna Candidate.

### 4.5 — Q1 / A45-25 callback e notifiche attive

CI #1538 e audit #37 verdi. Accodamento contatori prima dei callback, dismiss riepilogo separato da rimozione connessione, serializzazione reset/retire, sessione listener distinta dopo pausa. Tre test aggiunti. Nuova CI/Lint e comportamento Android non verificati. Q1 aperto, nessuna Candidate.

### 4.5 — Q1 / A45-26 notifiche specializzate

CI #1539 e audit #38 verdi. DCC: guardia permessi, riepilogo aggiornato su membership, niente refresh periodico offerte pendenti, azioni obsolete respinte. MONITOR: tag/intent distinti, transizioni ritardate annullate a disconnessione. Tre test aggiunti, registro aggiornato. Nuova CI/Lint e Android non verificati; Q1 non ancora chiuso. Nessuna Candidate.

### 4.5 — Q1 / A45-27 editor e scope

CI #1540 e audit #39 verdi. Formato letterale/word match condiviso, validazione regex produttiva, scope server mancante conservato, tre test aggiunti e otto record semantici aggiornati. Dopo gate verde avanzare operativamente a Q2; Q1 mantiene residui UI, misure RAM e verifiche Android per riconciliazione Q7. Nessun limite eliminato senza prova; nuova CI/Lint non verificata. Nessuna Candidate.

### 4.5 — Q2 / A45-28 persistenza e staging del restore

CI #1541 e audit #40 verdi. Passaggio operativo Q2, residui Q1 da riconciliare in Q7. Restore notifiche/alias persistono prima di installare; contatori preflighted nello schema unico, duplicati conservano prima riga, input malformato respinto. Tre test. A45-05 globale aperto: distinguere recovery locale da backup portabile e preservare dati/consensi esclusi. Nuova CI/Lint e Android non verificati. Nessuna Candidate.

### 4.5 — Q2 / A45-29 blocco configurazioni, certificati, alias, backup e migrazione

CI #1542 e audit #41 verdi. Riordino server persist-before-publish e lineare, no scritture ordine per update; verifica rimozioni in restore; eccezioni TLS commit prima di pubblicare; stack alias locale, parser invalidato; confronto log a blocchi; copia backup con temp univoci e chiusura stream. Dieci test e aggiornamento registro. A45-05 non chiuso; recupero globale, Activity lifecycle, provider SAF e Android non verificati. Nessuna Candidate.

### 4.5 — Q2 / A45-30 storage e inventari

CI #1543 e audit #42 verdi. Risorse/ref lettura e subscription, snapshot date/ID, retry apertura; metadata canali schema atomico, recovery v2, worker drain e statement chiusi; fail closed inventari incompleti e path compression; default quota server corretto. Sei test, 19 aggiornamenti registro. Nessuna riduzione retention o scope. A45-05 globale e misure reali ancora aperti. Nuova CI/Lint e Android non verificati. Nessuna Candidate.

### A45-30 — correzione CI #1544

CI #1544 fallita in Standard e F-Droid: 838/839 test superati per variante, stesso test `SQLiteMiscStorageTest.closeDrainsQueuedWritesAndIsIdempotent`; audit #43 e workflow #715 verdi. Causa: ternario Long/null e long in ContentValues provoca unboxing implicito del null su inserimento topic senza timestamp. Sostituito con putNull esplicito, mantenuto test fallito e aggiunte verifiche SQL NULL per autore e timestamp dopo riapertura. Nessun test disattivato, nessuna modifica alle quote o agli altri percorsi. Nuova CI non verificata; A45-05 globale ancora aperto.

### 4.5 — Q2 / A45-31 restore incompleto

CI #1545 e audit #44 verdi. Marker persistente dopo preflight, esclusione manutenzione automatica durante restore, protezioni conservate fino alla fase finale, warning in nove lingue, retry soltanto esplicito. Tre test, otto record aggiornati. Non rollback globale: A45-05 resta aperto per recupero effettivo delle sezioni e dati locali. Nuova CI/Lint, interruzione reale e Android non verificati. Nessuna Candidate.

### 4.5 — Q2 / A45-32 staging Lua e registro preset

CI #1546/audit #45 verdi. Restore Lua prepara sorgenti/stato/AutoMod e indice senza consensi in directory no-backup, chiude database e sostituisce store solo dopo preparazione completa; recupero del precedente tra rename. Commit indice con sync e cache invalidata, esito registro preset controllato. Due test, otto record aggiornati. Resta A45-05 globale e recupero coordinato temi/background, staging orfano e crash fisico da verificare. Nessuna Candidate.

### 4.5 — Q2 / A45-33 recovery coordinato preset/sfondo

CI #1547 e audit #46 verdi. Staging locale no-backup con registry e tipo sfondo, recovery ripetibile e completamento prima di cleanup. Nuovo restore completa precedente operazione locale prima di nuove preferenze; non replay globale. Tre test, sei record aggiornati. A45-05 globale resta aperto: sezione appearance recuperabile non equivale a transazione di tutte le sezioni; UI concorrente, morte processo e durata reale non verificati. Nessuna Candidate.
