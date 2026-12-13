# Roadmap consolidamento nativo — PR #346

Concordata il 13 dicembre 2026 sul commit d225639 (CI #1475, riproducibilità #646).
Un solo branch di sviluppo: `feature/identity-engine-complete`. Nessun merge in main, avanzamento versione o release prima dei test Android.

| Fase | Obiettivo | Stato |
| --- | --- | --- |
| 1 | Protocollo infrazioni diretto SQLite; rimozione shard e pulizie Lua legacy; validazione watchdog solo nativa fuori dalla migrazione | Verificata (CI #1476, riproducibilità #647) |
| 2 | Eliminare scadenza fissa dei messaggi in coda, separare storia e autorizzazione live; lettura progressiva inbox e riduzione riferimenti RAM | Verificata (CI #1479, riproducibilità #650) |
| 3 | Separare avvisi e sanzioni senza violare ordine per infrazione; unificare pacing; distinguere elaborato, inviato, rifiutato, confermato; invalidazione mirata | Verificata (CI #1480, riproducibilità #651); conferma IRC non disponibile |
| 4 | Eliminare perdite da quota ordinaria Harvester | Verificata (CI #1481, riproducibilità #652) |
| 5 | Configurazioni e whitelist SQLite, migrazione e backup | Verificata (CI #1482, riproducibilità #653) |
| 6 | Compattazione AutoMod/inbox; riesame limiti generali, proiezione identità e stato watchdog dopo merge/split | Verificata (CI #1484, riproducibilità #655) |
| 7 | Candidate firmata, prove Android e misurazione RAM/database, prima del merge | Rinviata al termine del nuovo consolidamento |

Preservare scope, permessi, verifica del destinatario, anti-flood, budget di sicurezza della sandbox, retention funzionali e riproducibilità. Non confondere limiti di proiezione/batch con perdita di dati. Nessuna rimozione della migrazione necessaria dalla release pubblica. Nessun tetto numerico arbitrario per cronologia o code valide.

Ogni fase richiede controllo live, test automatici pertinenti, CI e riproducibilità. Non dichiarare verificato su Android un risultato solo host/CI. Aggiornare stato dopo i controlli; usare la Candidate solo alla fine.

## Riesame limiti della fase 6

- La proiezione di 64 nodi verso Lua non è un limite dello storico: `LuaAutoModStorage.snapshot` espande le componenti verificabili sul coordinatore anche per A/B1, B2/C e infrazioni. Test di regressione watchdog su componente reale di 70 nodi e separazione. Se l’espansione non è verificabile resta il percorso del singolo nodo osservato; nessun trasferimento di evidenza incerta.
- Rimosso il limite di 32 canali configurabili Harvester; restano i budget effettivi dello storage. Corretto il massimo JSON derivandolo dal worst case di escaping del budget grezzo di 128 KiB; lettura file locale e backup limitati, quote grezze invariate. Menzioni: scansione del testo dell’evento senza soglia fissa di 64 parole/32 risultati; capacità IPC di 128 righe, troncamento esplicito.
- Conservati: 8 script, 16 reti per script (136 slot VM), sorgente 128 KiB, 2 MiB VM/32 MiB globali, 200000 istruzioni, 32 azioni e quote storage; sono confini del sandbox/IPC, da ridimensionare solo con test e redesign di risorse. Le quote ordinarie restano distinte dalle code AutoMod/Harvester. Le pagine roster sono limitate a 256 callback per comando e 65536 membri per scansione, per evitare query ricorsive illimitate; Harvester mantiene snapshot non atomici e timeout. Dizionari Harvester 2048 voci/192 KiB sono segmentazione RAM, non perdita di eventi. Le finestre temporali funzionali non cambiano.
- Limiti ancora da misurare su Candidate: RAM sotto backlog, scansione di grandi componenti, snapshot roster lunghi, coda azioni in RAM, effettiva dimensione SQLite e comportamento a fine processo. Nessuna garanzia di continuità in caso di arresto completo del processo o conferma server IRC.

## Secondo consolidamento — concordato il 13 dicembre 2026

Baseline verificata `4bdb63d` (CI #1484, riproducibilità #655). Stessa PR #346, stesso branch, nessuna nuova versione. Le fasi precedenti restano valide; si rinvia la Candidate alla fine di questa roadmap.

| Fase | Obiettivo | Stato |
| --- | --- | --- |
| C1 | Identity Engine: normalizzare maschere/alias e transizioni, diminuire scritture ridondanti, preservare ID, evidenze, date, pin e proprietà PVT | Verificata (CI #1485, riproducibilità #656) |
| C2 | Prestazioni: riutilizzare componenti del grafo con invalidazione/scadenza corretta; roster filtrato una volta e paginato progressivamente; evitare limiti arbitrari senza rimuovere sicurezza | Verificata (CI #1486, riproducibilità #657) |
| C3 | AutoMod: verificare copertura e dipendenze A/B1, eliminare motori/meccanismi effettivamente superati; mantenere regole B2/C e sicurezza delle sanzioni; riesame modalità monitor | C3a verificata (CI #1487, riproducibilità #658); C3b implementata, verifiche in corso |
| C4 | Pulizia generale: API Lua obsolete dopo controllo dei chiamanti, coda e limiti residui, documentazione corrente; nessuna rimozione indiscriminata delle migrazioni necessarie | Da fare |
| C5 | Candidate firmata, test Android, migrazione/backup, misure comparabili RAM e database, merge solo dopo validazione | Da fare |

C1 schema 18: `technical_masks` conserva una sola combinazione di rete, CASEMAPPING, ident esatto e host canonico; `identity_aliases` conserva il nickname osservato/canonico, proprietario account, ID nodo e date. Il riferimento condiviso non unisce nodi o account. Gli eventi NICK/ACCOUNT usano atomi anziché stringhe duplicate; il percorso di scrittura aggiorna prima righe esistenti, inserisce solo quando assenti, e riusa gli atomi nel batch. Migrazione transazionale delle righe v17, GC di maschere e atomi non referenziati, nessun cambio delle regole o della retention. Restano il nodo corrente, gli indici di riconoscimento separati e i metadati rete già utilizzati dai consumatori. Il risparmio netto dipende dalla distribuzione reale di host/nickname, non è ancora misurato su Android.

C2: cache condivisa dei soli ID delle componenti per moderazione (budget 4096 nodi in cache, non limite di riconoscimento); invalidazione conservativa per inserimento/riattivazione di chiavi e link, pin, revisioni, generazione, retention e manutenzione; scadenza derivata dalle evidenze originali. Le componenti sopra il budget vengono ricalcolate integralmente quando il coordinatore ne ha bisogno; a cache fredda la prima proiezione resta limitata all'IPC, evitando due scansioni complete. Roster: una scansione/ordinamento per richiesta locale; snapshot congelato, riferimenti rilasciati pagina per pagina, continuazione non ramificabile e vincolata alla connessione/canale originale. Rimossi 256 callback come limite della catena; rimane il budget MAX_SCAN=65536 utenti e 128 per IPC. Harvester mantiene 8 per pagina, timeout 180s per inattività anziché durata complessiva; la memoria temporanea dello snapshot resta da misurare su Android. Nessuna modifica alle regole AutoMod.

C3a: AutoMod V4 corrente contiene esclusivamente i rilevatori B2/C, nessun watchdog Lua né parametri/attivazione A/B1. B2/C non sono equivalenti ai motori rapidi: si rinuncia intenzionalmente alla rilevazione rapida A/B1 (B2 richiede almeno 5 min; C generico 15 min). Soglie e protezioni B2/C invariate. Nessuna conversione automatica di MONITOR/OFF a LIVE. Il protocollo host watchdog e il vecchio wire configurazione sono ancora presenti fino a C3b, con regressioni host del vecchio protocollo su sorgente storico Git fissato (non in catalogo); la prova stress usa invece il nuovo script B2/C. C3b deve rimuovere il protocollo, tabelle, campi e regressioni obsolete senza perdere infrazioni, campioni B2/C, whitelist e statistiche, e definire la migrazione monitor senza abilitare azioni non autorizzate.

C3b: schema AutoMod 8; rimosso `LuaAutoModWatch`, query, riferimenti, proiezioni, test transitori e tabelle `watchdogs` / `watch_refs`. Resta solo il protocollo campioni B2/C; statistiche vincolate al canale dell'evento, campioni e infrazioni restano transazionali. Wire preferenze da 17 a 7 campi: rete, interruttore globale, epoch, C, B2, timestamp di attivazione C/B2. MONITOR rimosso: durante migrazione e restore diventano OFF solo i motori che non erano effettivamente LIVE; nessuna attivazione automatica; nuovi profili B2/C OFF fino all'abilitazione esplicita. Lo storico statistico monitor pregresso e i formati di log storici non sono cancellati. Conservati campioni B2/C, infrazioni, ricevute inbox, whitelist e statistiche. Test schema 7/8, restore, canale estraneo, escalation, whitelist, alias e stress su workload B2/C LIVE sintetico. Aggiornare lo script in-place, non cancellarlo. Verifiche automatiche e Android ancora necessarie.
