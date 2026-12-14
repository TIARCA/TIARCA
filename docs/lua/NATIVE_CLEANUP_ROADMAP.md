# Roadmap unica — TIARCA leggera

Decisione dell'utente, 14 dicembre 2026. **Ricostruzione selettiva autorizzata il 14 dicembre 2026: sostituisce le fasi R1–R6, il terzo consolidamento e le fasi 4.5/4.6 come piano operativo.** Il vecchio piano e le evidenze rimangono nella storia Git e nel [registro storico](../audit/README.md). Non riprendere la coda Q1–Q8 né inseguire la copertura semantica individuale del 100% come condizione di completamento. I difetti gravi già confermati non sono automaticamente chiusi.

Branch unico: `feature/identity-engine-complete`, [PR #346](https://github.com/TIARCA/TIARCA/pull/346), ancora draft. Snapshot di arresto: `a7153b612d699c2b71de8b8a5d7b05358c09d940`, CI #1548, audit #47 e workflow #719 conclusi con successo (esecuzione effettiva della doppia build non implicita). Main `820a3451768e47ed4647acff700f1f7199cfd30d`, release v0.9.10, versionCode 91000. Verificare sempre live prima di intervenire.

## Mandato di riprogettazione strutturale — 14 dicembre 2026

L'utente autorizza la sostituzione anche integrale delle implementazioni e la rinuncia alle vecchie compatibilità quando il vantaggio è concreto in termini di stabilità, risorse o semplicità. Questa decisione prevale sulle precedenti cautele relative alla sola retrocompatibilità legacy. Non conservare più un'architettura solo perché già implementata; preservare le capacità utili della TIARCA attuale.

- Progettare per il modello futuro, con una sola fonte autorevole per ogni dato e un solo percorso ordinario per ciascuna responsabilità. Eliminare adattatori, doppie rappresentazioni, cache e protocolli paralleli quando realmente superflui.
- Formati interni, protocolli Lua legacy, schemi non pubblicati e percorsi compatibili con vecchie Candidate possono essere ritirati; prima identificare i consumatori reali e aggiornare gli script integrati, la documentazione e i test interessati.
- Preferire migrazioni una tantum, atomiche, verificabili e idempotenti dal formato della release pubblica v0.9.10; supportare formati più antichi solo se il costo è giustificato. Distinguere dati derivati ricostruibili da configurazioni, cronologie e stato utente non ricostruibile. Se non è ragionevole migrare un formato, esplicitare esattamente il dato/compatibilità interessato, il vantaggio e l'eventuale possibilità di esportazione o recupero. Nessuna cancellazione silenziosa dei dati.
- Non interpretare il mandato come autorizzazione a ridurre sicurezza, consensi, isolamento Lua, funzionalità attuali, separazione PVT, compatibilità F-Droid, riproducibilità o supporto Android dichiarato. Perdita irreversibile di dati utente non ricostruibili o rimozione di funzionalità attuali: documentare il compromesso prima di accettarlo.
- Il tetto di 3.700.000 byte Java rimane vincolante; la qualità e le misure effettive di utilizzo risorse restano necessarie. Non spostare semplicemente codice in un altro linguaggio.

## Requisiti vincolanti

- **Massimo 3.700.000 byte complessivi di sorgenti Java di produzione** di app e chatlib. Includere eventuali nuovi source set di produzione o moduli, senza doppio conteggio. Riportare separatamente il perimetro storico (incluso il manifest di 84 byte), i sorgenti di produzione complessivi per linguaggio e le dipendenze: il tetto riguarda Java, non gli altri linguaggi. Kotlin, C/C++, Lua, SQL o altre soluzioni sono ammesse se riducono la complessità complessiva senza sacrificare funzionalità, spazio, risorse, manutenibilità, sicurezza, compatibilità Android/F-Droid e riproducibilità. Vietato il mero trasferimento contabile del codice; dimostrare i vantaggi e il costo totale prima di accettare la migrazione.
- Leggerezza reale: minimizzare APK, installazione, dati/cache persistenti, RAM, CPU, batteria, I/O e latenza. Nessun peggioramento significativo a parità di carico e funzionalità rispetto ai riferimenti, senza decisione esplicita dell'utente. Il tetto sui sorgenti è necessario ma non sufficiente.
- Nessuna architettura è intoccabile, incluso Identity Engine, Lua/AutoMod e storage. Preferire eliminazione, riuso, algoritmi semplici e primitive Android/SQLite a nuovi strati. Sono ammesse riprogettazioni coerenti anche ampie. Non introdurre nuove funzioni durante questa revisione. Cambiamenti funzionali, perdita irreversibile di dati utente non ricostruibili, riduzione di retention o rimozione di funzionalità concordate richiedono decisione esplicita; il ritiro della retrocompatibilità legacy è autorizzato alle condizioni del mandato sopra. Non sacrificare sicurezza, scope, consensi, stabilità, leggibilità o compatibilità necessaria. Non comprimere artificiosamente la formattazione o rimuovere commenti utili per ottenere il numero.
- Se i requisiti non risultano raggiungibili insieme, fermarsi e presentare alternative e compromessi misurati; non modificare il tetto e non accettare unilateralmente una regressione.

## Baseline misurate

| Riferimento | Java .java (byte) | Perimetro storico (byte) |
| --- | ---: | ---: |
| main `820a345` | 3394555 | 3394639 |
| 12 dicembre `42a377a7b28f8009ef5e91a27a77d28ad0b5b261` | 3620130 | 3620214 |
| Arresto audit `a7153b6` | 4027294 | 4027378 |
| Tetto Java | 3700000 | indicatore comparativo |

Fonte: inventari Git ricorsivi completi dei tre commit, dimensione dei blob versionati (non diff, non APK, non stima delle righe). Riduzione minima Java dal punto di arresto: 327294 byte (327378 nel perimetro storico). Nessuna misura Android dedotta da questi valori.

Misurazione ripetibile sul checkout Git, con Python 3 e Git, per il perimetro attuale. Verificare anche i source set Gradle e gli eventuali nuovi moduli prima di accettare i risultati. Non usare il conteggio delle righe come sostituto dei byte.

```bash
git ls-tree -r -l HEAD -- app/src/main/java app/src/main/kotlin chatlib/src/main/java chatlib/src/main/kotlin
```

```python
import subprocess
import sys

ref = sys.argv[1] if len(sys.argv) > 1 else "HEAD"
raw = subprocess.check_output(["git", "ls-tree", "-r", "-l", "-z", ref])
java = historical = 0
for record in raw.split(b"\0"):
    if not record:
        continue
    meta, path = record.split(b"\t", 1)
    mode, kind, oid, size = meta.split()
    if kind != b"blob":
        continue
    if path.startswith((b"app/src/main/java/", b"app/src/main/kotlin/",
                        b"chatlib/src/main/java/", b"chatlib/src/main/kotlin/")):
        historical += int(size)
    if path.startswith((b"app/src/main/", b"chatlib/src/main/")) and path.endswith(b".java"):
        java += int(size)
print(ref, "Java:", java, "perimetro storico:", historical,
      "eccedenza:", max(0, java-3700000))
```

## Ricostruzione selettiva — blocchi per sottosistema

Baseline di progetto: `42a377a7` (3.620.130 byte). Punto di ripartenza: `553c343` (4.011.788 byte; CI #1558, audit #57, riproducibilità #729 verdi). Confronto inventari completi: +391.658 byte. Le funzionalità e i test attuali sono la specifica; il commit storico è riferimento, non un rollback automatico. Riduzione da ottenere a questo punto: 311.788 byte.

| Blocco | Crescita dal riferimento | Strategia |
| --- | ---: | --- |
| S1 Lua/AutoMod | +181488 | Ridurre orchestrazione, protocollo di persistenza, code e sovrapposizioni; conservare isolamento VM, consensi, ordine, decisioni e storico |
| S2 Identity Engine e cronologie | +66429 identity; +47929 chatlib | Riprogettare proiezioni e modello storage; conservare identità, separazione PVT, quote, retention e migrazioni necessarie |
| S3 Backup/configurazioni | +48376 config; parte util/dialog | Preparazione e pubblicazione comuni; preservare dati, backup automatico e portabile, consensi, temi e failure handling |
| S4 Resto | residuo | Rimuovere implementazioni ridondanti, codice legacy e dipendenze; confrontare APK multilingua e italiano/inglese senza rimuovere traduzioni senza autorizzazione |
| S5 Verifica | tetto 3700000 | CI, Lint, sicurezza, F-Droid, riproducibilità e misure comparabili su Android. Candidate solo previa autorizzazione |

Le crescite sono misure di perimetri directory, non stime di risparmio. Non imporre budget arbitrari ai singoli moduli e non cancellare funzionalità per rispettarli. R1–R6 e le relative evidenze restano consultabili al commit `553c343`; non continuare la precedente sequenza di micro-interventi. S1 in corso; se l'architettura alternativa non raggiunge l'obiettivo, esplicitare il divario e le alternative prima di accettare qualunque compromesso.

## Metodo per macro-interventi

Il punto di partenza verificato è `023e89b`: CI #1562, audit #61 e riproducibilità #733 conclusi con successo; 3.998.137 byte Java in 542 file, eccedenza 298.137. L'esecuzione effettiva di ogni singola prova condizionale non si deduce dal risultato verde del workflow.

Procedere per sottosistemi completi: analisi dei percorsi end-to-end e delle dipendenze, confronto con il riferimento, definizione dell'architettura sostitutiva e dei contratti da mantenere, implementazione coordinata, test di comportamento e migrazione, misura dei byte e delle risorse disponibili, rimozione dei percorsi sostituiti. Preferire macro-interventi nell'ordine delle decine di KB, senza imporre quote arbitrarie che incentivino tagli o perdita di qualità. Obiettivo operativo indicativo: 5–10 macro-interventi, non un impegno sul numero né una stima verificata di risparmio.

S1: riprogettare insieme host, IPC, storage e protocollo AutoMod, distinguendo gli script integrati da quelli legacy. S2: riprogettare insieme archivio identità, indici, proiezioni e cronologie, mantenendo separazione PVT e storico. S3: formato e percorso comuni per backup/configurazioni, con migrazioni una tantum. S4: rimozione del codice sostituito e ridondante residuo, valutazione delle risorse e delle dipendenze. S5: verifica finale completa. Non tornare alla coda di piccoli accorpamenti per singolo metodo.

## Metodo

Un writer, branch/PR esistenti, verifiche live e fast-forward con confronto HEAD. Raggruppare modifiche compatibili; una CI per blocco coerente. Conservare tutti i controlli e i test utili; niente Candidate, merge, main, versioni, tag/release senza autorizzazione. Misurare i byte prima di pubblicare: non accettare aumenti non motivati. Il limite finale non può essere alzato. Misurare APK, spazio installato, dati/cache, RAM/PSS, CPU, I/O, batteria e reattività su stesso dispositivo, versione, flavor e carico; distinguere costo di nuove funzioni. Non dichiarare una prestazione verificata da semplice CI verde.

## S1 — primo intervento

La fusione fisica dei database non è stata adottata: `automod-inbox.sqlite` è in noBackupFilesDir, mentre `lua_scripts/automod.sqlite` è incluso nel backup automatico Android. Unirli nella directory attuale esporrebbe il testo dei messaggi al backup; escluderli perderebbe il backup dello stato. Mantenere la separazione. Sostituito il protocollo di ricevute multiple con un'unica ricevuta esatta per script, salvata atomicamente alla decisione: ogni script ha una sola riga attiva e non avanza prima della rimozione; il riavvio del sandbox riparte dalla più vecchia riga rimasta. Nessuna inferenza da un high-water mark, nessun replay di sessioni host precedenti. Migrazione schema 9 conserva lo stato e ritira le ricevute delle sessioni precedenti. Tolta la cancellazione della ricevuta dopo ogni messaggio, la query separata dei metadati e la duplicazione della continuazione iniziale/successiva. Rimangono controllo di membership, policy, rete, ordine tra comandi e messaggi, recovery e transazioni. Saldo Java -2483 byte. Test di recovery, FIFO e range aggiornati; CI e risorse Android non verificate. S1 non concluso e riduzione complessiva ancora largamente insufficiente.

**Guardia dimensionale:** la CI misura i blob Java di produzione con `tools/check_java_budget.py`, tetto transitorio 4.002.710 byte, da abbassare con ogni riduzione accettata. Il tetto definitivo resta 3.700.000; `python tools/check_java_budget.py --final` lo verifica. Nuovi moduli/source root vanno inclusi esplicitamente; il controllo non misura APK o RAM e non sostituisce le verifiche di comportamento. Nessun aumento del tetto transitorio senza autorizzazione. Prima di chiudere S5 portare anche il limite CI a 3.700.000.

### S1 — admission, restrizioni e statistiche SQL

CI #1559, audit #58 e riproducibilità #730 verdi su `2f130ecc`. Rimossi set ridondanti conservati dai Runnable di ingresso: la mappa degli script effettivamente ammessi già esclude i destinatari durabili e quelli non pronti. Unificato il preflight ban/mute permanente/temporaneo e composto: stessi host/account, dialetti, ordine KICK e BAN, privilegi, controlli al momento dell'invio. Compattazione statistiche con tre operazioni SQL set-based anziché lettura e riscrittura per gruppo; preservati aggregati cumulativi, dettaglio, cutoff e separazione per script/rete/canale. Scrittura bucket in un solo statement, preparazione comune delle query sui nodi. Test regressione aggiunti per compattazione ripetuta e sintassi delle restrizioni; nuovi test Android non ancora eseguiti. Saldo Java -3356 byte, nuovo tetto transitorio 4005949. Tetto definitivo invariato. S1 resta aperto: il divario richiede riprogettazioni maggiori; non considerare il saldo una dimostrazione di prestazioni.

### S1 — invio eventi, journal e storage condivisi

CI #1560, audit #59 e riproducibilità #731 verdi su `8db2265`. Un solo percorso IPC per primo callback e replay dei campioni, con la stessa contabilità, recovery e aggiornamento mirror; lookup della connessione condivisa. Accorpati export, rotate e archive del journal senza cambiare filtri di comando, conferma nativa o protezione degli archivi. Unico editor delle quote per storage ordinario e generico AutoMod: conto UTF-8 incrementale, validazione intermedia dopo ogni mutazione e transazione invariati; nessuna ripetuta scansione integrale delle preferenze AutoMod. Scrittura backup JSON condivisa. Saldo Java -3239 byte, tetto transitorio 4002710. Test aggiunti per editor e rollback/no-op AutoMod; CI e prestazioni del nuovo commit non verificate. S1 resta aperta: la riduzione è ancora insufficiente rispetto al tetto e non giustifica proseguire indefinitamente con accorpamenti locali.

### S1 — validazione IPC e codifica degli eventi

Unica tabella dei tipi evento Java per maschera nativa e validazione del servizio isolato. Validazione a ritorno anticipato per sezioni IPC, stessi limiti e consensi, codifica UTF-8 riutilizzata per canale, nickname, testo e campi del roster; validazione condivisa dei campi identità e mode. Costruttore Pending e rilascio contatori di ingress unificati senza cambiare FIFO, quote o recovery. Test dell'ordine dei tipi evento e del rifiuto di tipi sconosciuti; mantenuto controllo sorgente del routing /lua. Saldo Java -4573 byte, nuovo tetto transitorio 3998137. Resta un divario di 298137 byte: non basta proseguire solo con accorpamenti locali. CI e misure Android del nuovo commit non ancora verificate.

### S1 — ritiro completo degli snapshot sincroni pre-release

La v0.9.10 pubblica non include Lua (vedi docs/lua/AGENTS.md). Tutti e cinque gli esempi attuali usano già Identity v2. Eliminato l'intero percorso automatico legacy: cattura roster/canali in Java, doppia serializzazione, scelta per VM e chiamate sincrone native. Unico percorso asincrono per liste e lookup, sender osservato e menzioni per AutoMod. Il marcatore identity_v2 rimane facoltativo e valido all'inizializzazione per gli script attuali. Le chiamate sincrone senza token/opzioni falliscono esplicitamente; istruzioni di migrazione bilingui. I fixture storici A/B del test host sono adattati al sender/menzioni senza rimuovere i test algoritmici; test di rifiuto legacy e autorizzazioni aggiornati. Nessun formato dati o cronologia cancellato. Saldo Java -5954 byte, nuovo tetto 3992183. Saldo C -997 byte. CI e misure Android non ancora verificate; il divario resta 292183 byte, pertanto questo ritiro è solo una parte del macro-intervento S1.

#### Correzione controlli S1

CI #1564: regressioni native di moderazione superate; stress bloccato dall'asserzione del vecchio flag opt-in; compilazione dei test Standard/F-Droid bloccata dai riferimenti agli snapshot eliminati in LuaNetworkIsolationTest (anche audit #63). Migrato il test di isolamento alle query effettive, con rifiuto esplicito dei canali non condivisi, e verificati nello stress i quattro callback richiesti invece del flag ritirato. Nessuna modifica al codice di produzione o alle soglie di stress. Nuova CI non ancora verificata.

### S1 — migrazione unica delle statistiche e pubblicazione dei backup

CI #1565, audit #64 e riproducibilità #736 verdi su `5fa66bf`. Schema AutoMod 10: i vecchi shard v4.stat0–2 vengono importati nel solo formato SQLite durante l'upgrade transazionale (o durante l'import iniziale di un file di stato), non più alla normale elaborazione degli eventi. Conservati totali, dettaglio disponibile e shard danneggiati per la segnalazione di copertura parziale. Le scritture dei protocolli ritirati sono respinte atomicamente. La migrazione di un file legacy ora importa direttamente configurazione e statistiche, senza passaggio intermedio in settings. Il ripristino portabile completa la migrazione nella directory di staging, anche senza file binari; un solo percorso per i due export binari, formato invariato. Test di upgrade schema 9, file storico, idempotenza, rifiuto delle scritture e round trip. Nessuna cancellazione dello storico recuperabile. Saldo Java -373 byte; tetto transitorio 3991810, residuo 291810. Il guadagno è architetturale (un solo formato attivo, meno lavoro a runtime) e non un significativo recupero dimensionale. CI e prestazioni del nuovo commit non ancora verificate.

### S1 — persistenza locale Lua unificata

CI #1566, audit #65 e riproducibilità #737 verdi su `19fa0ce`. Lo storage ordinario non riscrive più file JSON: usa la tabella settings dello stesso database SQLite già impiegato da AutoMod. Unico percorso di importazione transazionale con marker durevole, distinzione esplicita fra chiavi ordinarie (anche se somigliano a chiavi AutoMod) e protocolli AutoMod. JSON mantenuto per backup e migrazione, non per scritture runtime. Conservate quote, revisioni stabili a contenuto invariato, commit atomico prima degli effetti, separazione UUID e consensi. Le due modalità usano lo stesso writer differenziale; nessuna modifica al database inbox separato. Ripristino portabile direttamente nello staging SQLite, senza riscrivere il file legacy; diagnostica disco aggiornata. Le Candidate precedenti non leggono più lo stato ordinario migrato: eventuale downgrade richiede un backup portabile. Test di migrazione, isolamento delle chiavi, riapertura, revisioni e backup aggiornati. Saldo Java -417 byte, tetto transitorio 3991393, residuo 291393. Il beneficio atteso è minore riscrittura dello storage, non un recupero dimensionale importante. Misure Android e CI del nuovo commit non ancora verificate.

### S2 — motore comune delle proiezioni Identity Engine e lookup a batch

CI #1567, audit #66 e riproducibilità #738 verdi su `cfb45ed`. Un solo attraversamento ipergrafo sostituisce le implementazioni separate per archivio/AutoMod e PVT; la politica PVT filtra durante l'espansione (solo account/host-ident e transizioni forti, compatibilità account e rete), non dopo aver calcolato il componente generale. Le proiezioni complete di appartenenza leggono chiavi e transizioni in gruppi fino a 128 nodi; il batch non limita la dimensione del risultato. Le proiezioni UI e quelle limitate conservano l'ordine per nodo e i limiti precedenti; evidenza, blocchi, scadenze, pin e invalidazione cache invariati. Il lookup degli atomi in sola lettura usa un cursore anziché tre; il percorso AutoMod riutilizza la maschera esatta e verifica in una query freschezza alias/account senza generare chiavi. Nessuna modifica di schema o cancellazione di dati. Test estesi a 520 membri con proiezione moderazione, soppressione e parità con UI; test PVT oltre un batch, con transizione e account estraneo che non può fungere da ponte. Saldo Java -256 byte, tetto transitorio 3991137, residuo 291137. La riduzione delle chiamate SQL sulle componenti grandi è un beneficio strutturale, non una misura dei tempi Android. CI e prestazioni del nuovo commit non ancora verificate.

### S2 — scrittura set-based delle evidenze e accesso agli account

CI #1568, audit #67 e riproducibilità #739 verdi su `f6c20a1`. Le chiavi di una singola osservazione vengono aggiornate insieme: una query per chiavi esistenti attive e un inserimento multi-riga per un nodo nuovo; fallback transazionale su chiavi scadute/mancanti, senza sostituire le righe bloccate. Eliminati i lookup e gli update ridondanti su nodi appena creati. Codice/arity dei criteri persistenti definiti una sola volta nell'enum, mantenendo tutti i valori SQL precedenti. L'account PVT viene verificato e letto in un'unica query, con identici vincoli di rete, evidenza attiva, soppressione e mapping. Protezioni delle cronologie unificate e lette una volta per inventario di rete. La cancellazione delle cronologie resta invariata: un eventuale accorpamento deve conservare anche la rimozione dei metadati peer residui. Test aggiunti per chiavi nuove/esistenti, date fuori ordine, blocchi, account e codici persistenti. Nessuna modifica di schema o cancellazione di dati. Saldo Java -635 byte, tetto transitorio 3990502, residuo 290502. SQL verificato localmente; CI e benefici effettivi su Android non verificati.

### S2 — unica esecuzione delle cancellazioni di cronologie

CI #1569, audit #68 e riproducibilità #740 verdi su `f8c08b3`. Cancellazione esplicita, scadenza, quota e manutenzione condividono inventario e mutazione giornaliera sulla stessa coda delle scritture. Le giornate non interessate non vengono riaperte per cancellare o compattare; la manutenzione ordinaria continua a controllarle tutte. Il risultato viene riconciliato dall'inventario aggiornato dopo la transazione, senza rileggere i messaggi delle giornate modificate. I metadati peer sono inclusi nella selezione fisica, non nell'elenco delle conversazioni: vengono rimossi anche quando non hanno righe messaggio. Cancellazione privata a gruppi di 250 owner con secure_delete e high-water marker conservati. La cancellazione a livello di singolo messaggio resta invariata. Test di acquisizioni su 8 giorni (2 coinvolti), metadati orfani, protezioni, isolamento e ID monotoni oltre un batch. Il costo di un comando senza corrispondenze può aumentare perché l'inventario comprende entrambi i tipi di storia; nessun indice persistente nuovo. Saldo Java -244 byte; tetto transitorio 3990258, residuo 290258. CI, conteggi dei nuovi test e prestazioni Android non verificati.

### S3 — inventario unico dei server e persistenza delle configurazioni

CI #1570, audit #69 e riproducibilità #741 verdi su `2fd34a4`. L'inventario dei server usa una sola mappa ordinata per UUID: aggiornamento, rimozione, riordino e lookup non devono più sincronizzare lista e mappa separate. Il ripristino salva e rimuove i server senza riscrivere ogni volta l'ordine intermedio; l'ordine finale rimane pubblicato atomicamente dopo il completamento delle sostituzioni. Anche la cancellazione di tutti i server evita ordini intermedi. Il restore resta una sequenza di commit atomici di singole sezioni, non una transazione globale; non viene cambiato il protocollo di recupero. Lettura AtomicFile e persistenza JSON per alias e notifiche condivise, export usa lo stesso serializzatore sotto il lock del manager invece della copia StringWriter. Formati su disco e ZIP invariati, preservate validazioni specifiche, sidecar e regole di pubblicazione dopo scrittura. Test di ripristino con percorso .new bloccato, sostituzione UUID, rimozione e ordine finale dopo riapertura. Saldo Java -1070 byte, tetto transitorio 3989188, residuo 289188. CI e benefici effettivi non verificati sul nuovo commit. La riduzione rimane insufficiente rispetto al tetto finale.

### S3 — registro unico dei campi portabili e pubblicazione degli asset

CI #1571, audit #70 e riproducibilità #742 verdi su `09b7112`. Un registro tipizzato collega undici preferenze di chat ai campi del preset, ai default di migrazione congelati, alla cattura/applicazione e al rilevamento delle modifiche visuali. Analogo registro per i sei formati dei messaggi e i relativi costruttori di default; rimangono separati i campi con semantica speciale (font personalizzato, sfondo, orologio, prefissi, preset corrente). Il formato JSON/ZIP resta v5 e conserva le chiavi esistenti, i default storici, la distinzione tra tema/preset e le eccezioni alle modifiche non visuali. Font, asset dei preset e immagini attive/candidate usano un solo writer a flusso limitato con fsync e rename atomico, mantenendo i limiti precedenti; eliminata la cancellazione ricorsiva duplicata, adottata quella che non segue link simbolici. Test di round trip JSON con sei formati distinti, opzioni degli eventi e rifiuto di un'immagine oltre limite senza modificare immagine attiva o revisione. Corretto inoltre il percorso degli avatar: saveFormats riscrive anche i flag del MessageBuilder, che ora vengono sincronizzati con le preferenze appena applicate, evitando di ripristinare quelli del preset precedente. Saldo Java -2493 byte, tetto transitorio 3986695, residuo 286695. Nuovi test e prestazioni Android non verificati; nessuna modifica dei formati, della versione o delle dipendenze. La riduzione resta inferiore all'obiettivo del macro-intervento.

### S4 — anteprima dei temi con widget standard e binding legati al lifecycle

CI #1572, audit #71 e riproducibilità #743 verdi su `e91102b`. L'editor mantiene l'aggiornamento live dei colori, ma non crea più sottoclassi di widget solo per registrare lo stesso binding. Factory unica con widget AndroidX/Material ordinari e gli stessi adattatori di attributi; mantenuto il caso particolare della toolbar per i figli dinamici. Eliminati i percorsi irraggiungibili per Android Support e sette classi Java, inclusa la vecchia utility di crescita degli array del parser dei selector. Binding dei widget e del pulsante palette registrati all'attach e rimossi al detach, per non accumulare callback di righe RecyclerView già rimosse; nuove istanze ricevono il colore corrente. Parser dei selector conserva ordine, riferimenti colore, stati e alpha; array ridimensionati con Arrays.copyOf e snapshot dei colori isolati. Chiusi i parser XML, corrette gestione di tint monocolore, drawable null e fallback colore prima dell'inizializzazione. Evitata la nidificazione di ColorFilterWorkaroundDrawable a ogni variazione; resta il workaround singolo. Su API 28 conservato il fallback del cursore, rimossa la riflessione dei selection handle che caricava drawable senza installarli. Nessun aumento minSdk, nessuna modifica al formato del preset o al motore di risorse della UI ordinaria. Test aggiunti di attach/detach e registrazione senza duplicazione, normalizzazione alias colore e snapshot del selector. Saldo Java -16361 byte, 535 file, tetto transitorio 3970334, residuo 270334. CI del nuovo commit, rendering reale, API 28 e risorse effettive non verificati.

### S4 — unico client SOAP per le operazioni WAN di UPnP

CI #1574, audit #73 e riproducibilità #745 verdi su `cd6e8d7`. Le quattro operazioni WAN condividono un solo costruttore XML, trasporto e parser SOAP; eliminate sette classi RPC e i relativi oggetti intermedi. Conservati ordine e valori dei parametri, lease, fallback AddPortMapping e retry, gestione fault e controllo endpoint locale del trasporto. Eliminato il logging integrale dei payload XML; restano azione, status e diagnostica PortMapper. Il parser rifiuta esplicitamente un Body mancante. Test di struttura argomenti, risposta e fault. Nessuna modifica a discovery, descrizioni gateway, protocollo DCC, configurazione o dipendenze. Saldo Java -8277 byte; 528 file, tetto transitorio 3962057, residuo 262057; perimetro storico 3970418 → 3962141. Nessun trasferimento in altri linguaggi. CI del nuovo commit, test su router reale e risorse Android non verificati.

### S4 — descrizioni UPnP in streaming e selezione diretta del gateway

CI #1575, audit #74 e riproducibilità #746 verdi su `d4525e9`. Un solo parser SAX namespace-aware per descrizioni dispositivo e azioni SCPD; niente albero permanente di device/service/action, selezione durante la scansione con ordine e priorità WAN precedenti (v2, poi v1; IP2, PPP, IP1). DTD ed entità esterne rifiutate/disabilitate, nessuna modifica al trasporto HTTP o alle operazioni SOAP. Mantenuto fallback AddPortMapping per SCPD assente/non valido; endpoint di controllo mancante respinto. Test di selezione, priorità, nomi diretti delle azioni, XML malformato e DTD. Saldo Java -6371 byte, 527 file, tetto transitorio 3955686, residuo 255686; perimetro storico 3962141 → 3955770. Nessun trasferimento in altri linguaggi. CI del nuovo commit e compatibilità SAX su dispositivo/router reale non ancora verificate; benefici di memoria non misurati.

### S4 — inventario notifiche DCC e pubblicazione upload

CI #1576, audit #75 e riproducibilità #747 verdi su `43d633e`. Un solo registro degli ID delle notifiche attive, con chiavi di tipo distinto per server, sessione e download; mantenuti separati gli ID effettivamente pubblicati per rifiutare intent obsoleti. Builder comune per trasferimenti e rendering condiviso del progresso; mantenuti azioni di conferma/rifiuto/annullamento, riepilogo, aggiornamenti periodici e notifiche di attesa. Pubblicazione upload normale/reverse condivisa; eliminato il set ridondante degli ID reverse, verificati nell'inventario già esistente. Rimozione condizionata all'identità della entry, per non cancellare upload diversi con chiave coincidente. Nessuna modifica alle sessioni TCP, storia, formato o dipendenze. Saldo Java -1752 byte, 527 file, tetto transitorio 3953934, residuo 253934; perimetro storico 3955770 → 3954018. Nessun trasferimento in altri linguaggi. CI, regressioni delle notifiche Android e risorse non verificate.

### S2 — continuità PVT indipendente dall'archivio passivo

CI #1577, audit #76 e riproducibilità #748 verdi su `e4f0644`. Caso segnalato: durante un PVT, NICK resilienza → resilienza_out fa scomparire la cronologia visualizzata; causa esatta sul dispositivo non ancora riprodotta. Il routing usa un token di sessione PVT separato dal token di autorizzazione WHOIS, che continua a essere invalidato anche al NICK. Il token PVT segue il cambio osservato e non passa al nuovo occupante del vecchio nick; cambi incompatibili di account/mask invalidano il token. Il parser pubblica la transizione live dopo aver aggiornato cache e osservatore, prima di rinominare la UI; riconoscimento esplicito inserito nella coda dello storage anche con raccolta passiva attiva. Le catture già accodate conservano la sessione provvisoria, che può essere collegata solo mediante risoluzione verificata. Unica normalizzazione della lista conversazioni con mappa alias piatta. Nessun cambio schema o perdita di storico prevista; non è ancora la sostituzione integrale del modello fisico delle cronologie. Test di NICK multiplo, riuso, token WHOIS separato, ordinamento callback e lettura delle righe SQLite. Saldo Java -146 byte, 527 file, tetto transitorio 3953788, residuo 253788; perimetro storico 3954018 → 3953872. Nessun trasferimento in altri linguaggi. CI del nuovo commit e riproduzione Android non verificate.

### S2 — modello relazionale unico per i messaggi

CI #1578, audit #77 e riproducibilità #749 verdi su `5ab1972`. Sostituzione delle tabelle per canale e della tabella messaggi PVT con un'unica tabella indicizzata WITHOUT ROWID per file giornaliero: stream pubblico (collazione ASCII come i precedenti nomi di tabella) oppure namespace PVT condiviso, ID logico invariato e owner privato separato. Inserimento, paginazione, reply, aggiornamento, inventario e cancellazione condividono schema e percorso SQL; un solo statement di inserimento invece di uno per canale. Migrazione v3 atomica in-place conserva righe, ID, date, marker e metadati peer; politica pre-v3 preesistente invariata, non modifica tabelle sconosciute. Test con fixture reale v3 e v2, case-insensitivity, isolamento, ID e high-water; aggiornato fixture del test di scansione 5200 righe, invariati test funzionali. Nessun cambio alla distribuzione fisica giornaliera in questa fase: quota, retention e formato ID restano compatibili. Il nuovo schema è prerequisito per eliminare i file giornalieri; non si tratta ancora della migrazione a un solo file per rete. Saldo Java -2741 byte, 527 file, tetto transitorio 3951047, residuo 251047; perimetro storico 3953872 → 3951131; nessun trasferimento in altri linguaggi. CI, spazio temporaneo di migrazione, latenza e dimensione effettiva non verificati su Android.
