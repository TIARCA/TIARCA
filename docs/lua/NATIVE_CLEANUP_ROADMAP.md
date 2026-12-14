# Roadmap unica — TIARCA leggera

Decisione dell'utente, 14 dicembre 2026. **Sostituisce integralmente il terzo consolidamento e le fasi 4.5/4.6 come piano operativo.** Il vecchio piano e le evidenze rimangono nella storia Git e nel [registro storico](../audit/README.md). Non riprendere la coda Q1–Q8 né inseguire la copertura semantica individuale del 100% come condizione di completamento. I difetti gravi già confermati non sono automaticamente chiusi.

Branch unico: `feature/identity-engine-complete`, [PR #346](https://github.com/TIARCA/TIARCA/pull/346), ancora draft. Snapshot di arresto: `a7153b612d699c2b71de8b8a5d7b05358c09d940`, CI #1548, audit #47 e workflow #719 conclusi con successo (esecuzione effettiva della doppia build non implicita). Main `820a3451768e47ed4647acff700f1f7199cfd30d`, release v0.9.10, versionCode 91000. Verificare sempre live prima di intervenire.

## Requisiti vincolanti

- **Massimo 3.700.000 byte complessivi di sorgenti Java di produzione** di app e chatlib. Includere eventuali nuovi source set di produzione o moduli, senza doppio conteggio. Riportare separatamente il perimetro storico (incluso il manifest di 84 byte), i sorgenti di produzione complessivi per linguaggio e le dipendenze: il tetto riguarda Java, non gli altri linguaggi. Kotlin, C/C++, Lua, SQL o altre soluzioni sono ammesse se riducono la complessità complessiva senza sacrificare funzionalità, spazio, risorse, manutenibilità, sicurezza, compatibilità Android/F-Droid e riproducibilità. Vietato il mero trasferimento contabile del codice; dimostrare i vantaggi e il costo totale prima di accettare la migrazione.
- Leggerezza reale: minimizzare APK, installazione, dati/cache persistenti, RAM, CPU, batteria, I/O e latenza. Nessun peggioramento significativo a parità di carico e funzionalità rispetto ai riferimenti, senza decisione esplicita dell'utente. Il tetto sui sorgenti è necessario ma non sufficiente.
- Nessuna architettura è intoccabile, incluso Identity Engine, Lua/AutoMod e storage. Preferire eliminazione, riuso, algoritmi semplici e primitive Android/SQLite a nuovi strati. Sono ammesse riprogettazioni coerenti anche ampie. Non introdurre nuove funzioni durante questa revisione. Cambiamenti funzionali, perdita di dati, riduzione di retention o rimozione di funzionalità concordate richiedono decisione esplicita dell'utente; non sacrificare sicurezza, scope, consensi, stabilità, leggibilità o compatibilità necessaria. Non comprimere artificiosamente la formattazione o rimuovere commenti utili per ottenere il numero.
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

## Sei blocchi conclusivi

| Fase | Obiettivo | Condizione di uscita |
| --- | --- | --- |
| R1 | Backup, restore, configurazioni e temi: confrontare alternative di architettura, unificare staging/recovery dove utile; eliminare meccanismi sovrapposti | Riduzione misurata o motivazione del saldo; preservati dati, consensi, failure handling e backup portabile |
| R2 | Notifiche: coda, database, callback, regole, ciclo di vita, batching e retry; evitare crescita incontrollata di RAM e lavoro inutile | Modello semplice, test delle regressioni e saldo misurato |
| R3 | Storage, cronologia e migrazioni: inventari, query, retention, quote, scansioni, indici, formati e operazioni disco | Stesso carico e dati conservati; costi misurati o non verificati esplicitamente; niente limiti cosmetici |
| R4 | Identity Engine, Lua, AutoMod, journal e moderazione: riesaminare modello dati, duplicazioni, riconoscimento, cache e percorso caldo; valutare redesign anche radicali | Funzioni e confini di sicurezza preservati, rapporto utilità/costo verificabile |
| R5 | Resto dell'app e nuovo codice: UI, rete, DCC, chatlib, risorse, dipendenze, residui legacy, classi/metodi e astrazioni superflui; analisi per moduli ampi. Confrontare APK dello stesso commit/flavor con tutte le lingue e con italiano/inglese, senza rimuovere traduzioni dal prodotto né introdurre download a runtime senza decisione esplicita | Tetto rispettato, nessun difetto critico confermato senza soluzione o decisione esplicita |
| R6 | Verifica comparativa complessiva: CI, Lint, sicurezza, F-Droid, build riproducibili, dimensioni e prestazioni Android | Tutti i criteri di accettazione soddisfatti, rapporto finale; Candidate solo con autorizzazione esplicita |

Stato: **R1–R3 interventi programmati conclusi, R4 in corso**, R5–R6 aperti; verifiche Android rinviate a R6. Riferimenti utili, non vincoli architetturali: A45-04 (misure Identity Engine), A45-05 (ripristino non globale), rischi di coda notifiche e duplicazioni inventari. Per i risultati già acquisiti consultare il registro storico. Non è obbligatorio ottenere un rollback globale automatico se una soluzione più semplice protegge adeguatamente i dati; esplicitare il comportamento in caso di interruzione e verificare i casi significativi.

## Metodo di lavoro e arresto

1. Prima di ogni blocco, leggere HEAD, PR, workflow e implementazione corrente; misurare il punto di partenza e individuare i maggiori costi/duplicazioni. Proporre la soluzione più semplice coerente, non trasformare ogni warning o candidato statico in una modifica.
2. Lavorare per sottosistemi interi, analizzando in lettura gruppi ampi anche in parallelo se realmente disponibile. Un writer sul branch esistente; nessun commit per ogni 5–6 file come metodo ordinario. Raggruppare modifiche compatibili; separare solo rischi reali, non per produrre altri run.
3. Per ogni blocco riportare byte prima/dopo, saldo, confronto col tetto e coi riferimenti, cosa è stato eliminato o semplificato, test reali e rischi residui. Se il codice cresce, giustificare la necessità e indicare come compensare senza trucchi. Misurare i sorgenti modificati e l'intero perimetro, inclusi gli altri linguaggi e le dipendenze se cambiano. Non inventare risparmi o prestazioni.
4. Riutilizzare i test e gli strumenti di audit già presenti; analisi mirata ai rischi e al codice modificato. Non richiedere nuove attestazioni per ogni singolo file né riscrivere il registro semantico solo per avanzare un contatore. Conservare i test utili; non indebolire CI, sicurezza, riproducibilità o F-Droid. Non interrompere workflow, non creare branch ulteriori, non modificare main, versioni, tag o release. Verificare CI prima del successivo blocco di scrittura.
5. Concludere ogni blocco con decisione esplicita sui riscontri concreti, non con una nuova roadmap. Deferred non significa risolto. Se il tetto è irraggiungibile senza compromessi, o se una modifica non produce un beneficio dimostrabile, fermarsi e riesaminare l'approccio. Nessuna caccia infinita a problemi teorici o perfezionamenti marginali.
6. R6 deve confrontare build dello stesso flavor e tipo, stesso dispositivo Android, dati iniziali/retention, server, traffico e durata comparabili. Misurare APK in byte, spazio installato e dati/cache separati, crescita DB, RAM (PSS a riposo e sotto carico), CPU, I/O, batteria, avvio e fluidità; ripetere ove possibile e riportare variabilità, strumenti e condizioni. Confrontare con main/release 0.9.10, `42a377a7` e `a7153b6`, distinguendo carico comune da costo delle nuove funzioni. Usare dati sintetici o anonimizzati. Se mancano dispositivi o build comparabili, dichiarare non verificato; non simulare un risultato. Per test reali richiedere autorizzazione Candidate; nessun merge o rilascio senza esiti e via esplicito.

La fine è definita da R1–R6, dal tetto e dalle verifiche concordate, non dal numero di file, commit o CI verdi. Non riprendere 4.5/4.6 salvo nuova decisione dell'utente.

### R1 — avvio: primitive di persistenza condivise

Unificati scrittura atomica con verifica streaming, scrittura sincronizzata di file in staging e copia con limite tra backup, preset/sfondi e Lua. Mantenuti controlli, errori dimensionali, buffer di copia preesistenti e recovery specifici; nessun cambiamento di formato. Eliminata la seconda copia completa del contenuto nella verifica delle scritture, con scratch massimo di 8192 byte. Sorgenti coinvolti: 117910 → 117515 byte (saldo -395); conteggio complessivo da verificare sul tree remoto. Aggiunti test di sostituzione, limite e fallimento. R1 non concluso: restano strategia di recovery, duplicazioni architetturali e misure Android. CI non verificata al momento della scrittura.

### R1 — staging Lua in un solo passaggio

Staging completo prima delle modifiche live: un solo passaggio sulle sezioni binarie AutoMod, nessuna mappa di sorgenti/stati di tutti gli script mantenuta in RAM, cache del solo staging svuotata per script. Condivisione scrittura atomica stato Lua e cleanup directory, senza seguire link simbolici. Consensi esclusi; mantenuti formato, validazione, recupero della directory precedente e test di fallimento staging/pubblicazione. Saldo Java -1798 byte; verifica Android e CI ancora non eseguite al momento della scrittura. R1 resta aperto.

### R1 — preset e persistenza configurazioni

Preparazione dei preset uno alla volta, senza mantenere in RAM tutti gli oggetti ThemeInfo. Conservati nomi, asset, controlli di duplicazione, limiti e protocollo di recovery. Condivisa copia streaming anche per SAF e migrazione log, mantenendo flush, gestione letture a zero e confronto dei log prima della cancellazione. Unificata serializzazione JSON per server, ordine, alias, notifiche e autoconnect. Test multi-preset e test esistenti conservati. Saldo Java -1202 byte. Il recovery globale resta non atomico: non introdurre un secondo journal globale solo per chiudere A45-05; verificare i casi di guasto reali in R6. La fase R1 può passare alla revisione notifiche R2 dopo CI verde, con questi rischi registrati; nessuna attestazione di verifica Android.

### R2 — primo intervento notifiche

R1: CI #1552, audit #51 e riproducibilità #723 verdi sul commit `1f14df8`; saldo complessivo R1 -3395 byte. R2: contatore e primo ID letti insieme con una query anziché due, rimosse tre istruzioni SQLite mantenute aperte, callback già raccolte dal GC non interrogano il DB. Le regex dinamiche sono risolte solo quando cambia nickname o revisione della regola; il cache hit non ricrea stringhe né regex. Conservati ordinamento, backup pause, transazioni, retry e aggiornamento al cambio nick/flags. Saldo Java -1777 byte. Test di lettura dopo pausa e cambio flag aggiornati; CI e confronto del costo effettivo del CursorWindow su Android non verificati al momento della scrittura. La coda durante guasti persistenti resta da valutare senza scartare aggiornamenti validi.

Traduzioni: inventario `1f14df8`: 893345 byte XML in 266 file per sette lingue oltre italiano/inglese; nessuna stima verificata del risparmio APK. Confronto di build in R5; tetto Java invariato a 3700000 byte.

### R2 — contatori e marker unificati

CI #1553, audit #52 e riproducibilità #724 verdi sul commit `75916fc`. Aggiornamento del contatore e primo ID non letto tramite lo stesso SQL, anche su Android 9 (UPDATE + INSERT OR IGNORE, senza UPSERT recente). Un solo messaggio al worker quando arriva il primo ID; conservato il flush immediato in quel caso e il batching degli incrementi ordinari. Statement limitati alla transazione, senza tre riferimenti permanenti al DB e relativa gestione di chiusura. Test aggiornati per marker, incrementi, pause e ordine. Saldo Java -2137 byte. Nessun nuovo limite di coda; durante un guasto persistente i reset e le richieste di lettura possono ancora accumularsi. Non verificati costo delle compilazioni e comportamento Android; R2 in corso.

### R2/R3 — blocco congiunto di persistenza e cronologie

CI #1554, audit #53 e riproducibilità #725 verdi su `a5ad78c`. R2: niente retry anticipato su richieste successive a un errore, niente accodamento di letture con callback già raccolta. Non imposto un limite arbitrario né scarto scritture: la crescita delle richieste durante guasti persistenti resta un rischio, da verificare in R6. R3: inventario comune con merge diretto senza snapshot per le normali letture; cancellazione di canali e proprietari privati nello stesso DB giornaliero con un'unica transazione e un solo tentativo di compattazione per la cancellazione; mantenuti namespace separati, high-water ID, secure_delete, verifica della migrazione e protezioni. Eliminata duplicazione delle preferenze di retention e protezione senza alterare chiavi/default. Saldo Java -1168 byte. Test esistenti di manutenzione combinata, quote, high-water ID e protezioni da rieseguire. CI e prestazioni non verificate per il nuovo commit. R3 resta aperta; non estendere il lavoro a micro-interventi cosmetici: dare priorità ai maggiori incrementi dimensionali, in particolare storage e Lua/Identity Engine.

### R3 — scansioni e serializzazione delle cronologie

CI #1555, audit #54 e riproducibilità #726 verdi su `47f6153`. Un solo albero delle date con vista inversa, anziché due alberi indipendenti; le scansioni amministrative rilasciano immediatamente i DB senza riferimenti attivi, anziché tenerli tutti aperti per 60 secondi. Deserializzazione comune per lettura e ricerca delle risposte; binding comune per inserimento e aggiornamento, stessi campi/schema e filtri. La creazione della tabella dei peer avviene all'inizializzazione dello statement privato, non per ogni messaggio; rimosso un metodo di creazione vuoto e una copia ridondante degli alias. Accorpati inventario UI e manutenzione delle due tipologie senza cambiare retention, chiavi o autorizzazioni. Saldo Java -4220 byte. Test aggiunto per rilascio degli handle; costo di riapertura durante manutenzione e prestazioni su Android non verificati. R3: interventi di consolidamento programmati conclusi subordinatamente alla CI, restano misure R6; il prossimo blocco deve riguardare Lua/Identity Engine, non ulteriori limature marginali.

### R4 — percorso IPC e scritture AutoMod comuni

CI #1556, audit #55 e riproducibilità #727 verdi su `109008f`. Accorpata preparazione degli envelope di caricamento e degli eventi Lua ordinari/ripresi dall'inbox, mantenendo gli stessi extra, autorizzazioni, risoluzione e controlli alla consegna. AutoMod: scritture SQL dirette per configurazioni generiche, infrazioni e statistiche legacy invalide, senza ContentValues intermedie; inserimento del campione con risoluzione del proprietario direttamente in SQL, senza query Cursor separata; cancellazione di stato per script/globale comune. Formati di backup e schema invariati. Saldo Java -1920 byte. Test esistenti di campioni, rollback, autorizzazione, inbox, migrazione e rimozione da rieseguire. R4 non conclusa; necessaria revisione delle implementazioni più grandi, non soltanto accorpamenti. CI e prestazioni del nuovo commit non verificate.

### R4 — rappresentazione identità e coda di raccolta

CI #1557, audit #56 e riproducibilità #728 verdi su `686b288`. La PK observed_nodes.identity_id garantisce al massimo una maschera corrente per nodo: rimossa la paginazione interna obsoleta delle snapshot e la seconda query per leggerle, conservando lista/API, cache, alias e storico. Chiavi generate al bisogno, senza calcolarle per i campioni duplicati scartati; tuple non trattenute inutilmente. La coda del collector ha una sola generazione per costruzione: rimosso l'oggetto Pending per evento, mantenuti reset e retry in ordine. Test aggiunti per lettura maschera e cambio generazione durante un fallimento. Saldo Java -889 byte. Scartata la prima proposta di riscrittura delle lookup (+695 byte); nessuna modifica a riconoscimento, retention, privacy o schema. R4 aperta; CI e risparmio RAM/CPU non verificati sul nuovo commit.
