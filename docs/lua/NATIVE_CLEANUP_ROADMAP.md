# Roadmap unica — terzo consolidamento TIARCA

Concordata il 13 dicembre 2026. Sostituisce integralmente le roadmap precedenti, conservate nella storia Git. Baseline: `a6df713` (CI #1489 e riproducibilità #660 verdi); PR #346, branch `feature/identity-engine-complete`. Versione pubblica invariata 0.9.10 (91000). Le fasi già verificate restano acquisite, ma la Candidate è sospesa.

| Fase | Obiettivo | Stato |
| --- | --- | --- |
| 3.1 | Storage e cronologia: ricerca su tutto l'archivio, eliminazione scansioni ripetute e migrazioni inutilmente ripetute, inventari efficienti | In corso: ricerca paginata, inventari congiunti, quote e migrazione per sessione implementati; verifiche in corso |
| 3.2 | Gestione RAM: finestra mobile chat, cache e richieste avatar | Da fare |
| 3.3 | AutoMod e Identity Engine: ridurre operazioni per evento, proiezioni numeriche e riuso cache senza alterare evidenze | Da fare |
| 3.4 | Rimozione del legacy: chiamanti reali, API, strutture duplicate e overload, temi e importazione | Da fare |
| 3.5 | Affidabilità: quote metadati coerenti, salvataggi, migrazioni e backup | Da fare |
| 3.6 | Nuovo audit generale: codice morto, duplicazioni, risorse, dipendenze, notifiche, DCC, limiti residui | Da fare |

## Criterio di avanzamento

Prima di ogni modifica verificare lo stato live e il codice reale. Ogni fase richiede test pertinenti e CI verde; non interrompere workflow già in esecuzione. Restare nella stessa PR e branch. Nessuna modifica automatica di versione, tag, release o main. La Candidate è consentita soltanto dopo una nuova revisione che non individui ulteriori interventi concreti e giustificati, e dopo il via dell'utente. Le verifiche Android e le misurazioni reali restano indispensabili. Non rimuovere migrazioni ancora necessarie dalla release pubblica, protezioni della sandbox, scope PVT, autorizzazioni IRC o limiti motivati dalle risorse. Non dichiarare un audit esaustivo senza averne coperto il perimetro.

## 3.1 — primo intervento

Ricerca manuale e ricerca storica Lua usano lo stesso scanner SQLite: 128 righe per batch (non un limite totale), coda storage esistente, uscita anticipata per il primo risultato Lua, cancellazione e debounce nella UI, verifica della vista PVT fra batch. La ricerca manuale conserva solo le corrispondenze e mantiene ricerca letterale, parole intere, eventi e navigazione; un termine molto frequente può ancora produrre molte corrispondenze in RAM (da migliorare nella 3.2). La ricerca Lua mantiene permessi, scope pubblico, cutoff temporale e budget testo IPC. Gli inventari congiunti canali/PVT dopo cancellazione percorrono una sola volta la lista dei DB giornalieri; rimossi inventari canali ripetuti in manutenzione. Non viene introdotto un secondo archivio. La migrazione viene verificata una volta per istanza aperta e ripetuta dopo riapertura, scoperta di nuovi file o errore; nessun marker persistente che possa saltare un ripristino. Le quote aggregano i PVT e raccolgono le porzioni giornaliere nella stessa scansione, mantenendo la ricontrollo delle protezioni prima della cancellazione. Test su 5.202 righe, scope PVT, quote e riapertura. Restano da riesaminare nella 3.1 gli inventari incrementali per giorno e le scansioni ancora ripetute fra manutenzioni separate, con misure prima/dopo. Misure Android non verificate.
