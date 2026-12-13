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
| 6 | Compattazione AutoMod/inbox; riesame limiti generali, proiezione identità e stato watchdog dopo merge/split | Compattazione/watchdog verificati (CI #1483, riproducibilità #654); riesame e correzioni finali implementati, verifiche in corso |
| 7 | Candidate firmata, prove Android e misurazione RAM/database, prima del merge | Da fare |

Preservare scope, permessi, verifica del destinatario, anti-flood, budget di sicurezza della sandbox, retention funzionali e riproducibilità. Non confondere limiti di proiezione/batch con perdita di dati. Nessuna rimozione della migrazione necessaria dalla release pubblica. Nessun tetto numerico arbitrario per cronologia o code valide.

Ogni fase richiede controllo live, test automatici pertinenti, CI e riproducibilità. Non dichiarare verificato su Android un risultato solo host/CI. Aggiornare stato dopo i controlli; usare la Candidate solo alla fine.

## Riesame limiti della fase 6

- La proiezione di 64 nodi verso Lua non è un limite dello storico: `LuaAutoModStorage.snapshot` espande le componenti verificabili sul coordinatore anche per A/B1, B2/C e infrazioni. Test di regressione watchdog su componente reale di 70 nodi e separazione. Se l’espansione non è verificabile resta il percorso del singolo nodo osservato; nessun trasferimento di evidenza incerta.
- Rimosso il limite di 32 canali configurabili Harvester; restano i budget effettivi dello storage. Corretto il massimo JSON derivandolo dal worst case di escaping del budget grezzo di 128 KiB; lettura file locale e backup limitati, quote grezze invariate. Menzioni: scansione del testo dell’evento senza soglia fissa di 64 parole/32 risultati; capacità IPC di 128 righe, troncamento esplicito.
- Conservati: 8 script, 16 reti per script (136 slot VM), sorgente 128 KiB, 2 MiB VM/32 MiB globali, 200000 istruzioni, 32 azioni e quote storage; sono confini del sandbox/IPC, da ridimensionare solo con test e redesign di risorse. Le quote ordinarie restano distinte dalle code AutoMod/Harvester. Le pagine roster sono limitate a 256 callback per comando e 65536 membri per scansione, per evitare query ricorsive illimitate; Harvester mantiene snapshot non atomici e timeout. Dizionari Harvester 2048 voci/192 KiB sono segmentazione RAM, non perdita di eventi. Le finestre temporali funzionali non cambiano.
- Limiti ancora da misurare su Candidate: RAM sotto backlog, scansione di grandi componenti, snapshot roster lunghi, coda azioni in RAM, effettiva dimensione SQLite e comportamento a fine processo. Nessuna garanzia di continuità in caso di arresto completo del processo o conferma server IRC.
