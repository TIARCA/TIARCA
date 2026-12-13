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
| 6 | Compattazione AutoMod/inbox; riesame limiti generali, proiezione identità e stato watchdog dopo merge/split | Compattazione e watchdog implementati; verifiche e riesame limiti residui in corso |
| 7 | Candidate firmata, prove Android e misurazione RAM/database, prima del merge | Da fare |

Preservare scope, permessi, verifica del destinatario, anti-flood, budget di sicurezza della sandbox, retention funzionali e riproducibilità. Non confondere limiti di proiezione/batch con perdita di dati. Nessuna rimozione della migrazione necessaria dalla release pubblica. Nessun tetto numerico arbitrario per cronologia o code valide.

Ogni fase richiede controllo live, test automatici pertinenti, CI e riproducibilità. Non dichiarare verificato su Android un risultato solo host/CI. Aggiornare stato dopo i controlli; usare la Candidate solo alla fine.
