# AutoMod V4 — B2 e C

Questa guida descrive il consolidamento C3 della PR #346 (13 dicembre 2026), non la release pubblicata v0.9.10. La Candidate e i test Android sono ancora da completare. Le [note storiche A/B1](https://github.com/TIARCA/TIARCA/blob/3148bc19f9a3533332db483010113eff0b2c4189/docs/lua-examples/AUTOMOD_V4.md) restano in Git.

## Aggiornamento e configurazione

Aggiornare l'APK e poi usare **Aggiorna script** sullo script AutoMod V4 già installato, mantenendo lo stesso ID e i consensi. Non cancellarlo o reimportarlo: le impostazioni, le infrazioni e i campioni appartengono all'ID dello script.

A e B1 sono stati rimossi, insieme ai loro parametri e al watchdog. Non esiste più la modalità MONITOR. Le configurazioni già effettivamente LIVE rimangono tali. Un motore precedentemente MONITOR o OFF rimane non operativo; se il modo globale era MONITOR, entrambi sono OFF dopo la migrazione. I nuovi profili iniziano con AutoMod ON e B2/C LIVE, senza canali selezionati: la moderazione richiede ancora l'aggiunta esplicita del canale. L'account `micaela` è inserito una sola volta nella whitelist della rete ed è rimovibile con `/lua mod whitelist drop micaela`. L'aggiornamento converte la precedente eccezione implicita in una voce persistente senza cambiare lo stato effettivo dei motori già configurati. Il comando globale OFF resta indipendente dai due motori.

| Comando | Funzione |
| --- | --- |
| `/lua mod stato` | Stato globale, numero di canali, stato LIVE/OFF di B2 e C |
| `/lua mod on` / `off` | Interruttore globale |
| `/lua mod motore b2 live` / `off` | Attiva/disattiva B2 |
| `/lua mod motore c live` / `off` | Attiva/disattiva C |
| `/lua mod canali add #canale` / `drop #canale` | Canali selezionati per rete |
| `/lua mod canali list [pagina]` | Elenco paginato |
| `/lua mod whitelist add NICK [#canale]` | Ricerca puntuale e account verificato |
| `/lua mod whitelist drop NICK` | Rimozione esclusione per nickname |
| `/lua mod whitelist list [pagina]` | Elenco paginato |
| `/lua mod identita` | Contatori della proiezione nativa |
| `/lua mod stats [oggi\|ieri\|1d\|7d\|30d\|all] [#canale] [utc]` | Statistiche locali |
| `/lua mod reset` | Nuovo epoch per campioni e infrazioni; statistiche e configurazione conservate |
| `/lua mod close` | Chiude le conversazioni private aperte dallo script |
| `/lua mod help [motori\|whitelist\|azioni]` | Guida |

## Rilevatori

- B2: equivalenza prudente degli annunci, finestra di un'ora, almeno cinque minuti fra il primo e l'ultimo campione, concentrazione almeno 75%. Soglia graduata 3/4/5/6 in base ai messaggi ordinari distinti; possibile aggravio di un'unità per conversazione precedente fra una e sei ore. Cooldown 300 s per canale.
- C: ripetizioni esatte di annunci o messaggi ordinari, finestra sei ore, almeno quattro occorrenze, concentrazione 80%, almeno 900 s, veto di altri messaggi ordinari secondo il contesto. Famiglie comportamentali (giovani, uomini, donne, privato), finestre 5 minuti, 1 ora, 6 ore, 24 ore; soglia tre con almeno due varianti, altrimenti cinque e durata superiore a 900 s; concentrazione 80% e protezione conversazionale. Cooldown 300 s.
- Saluti e conversazioni riconosciute, menzioni verificate, prefissi privilegiati e whitelist sono trattati secondo le regole del sorgente. B2 precede C se entrambi rilevano lo stesso evento: una sola decisione.
- B2/C non sostituiscono le rilevazioni rapide A/B1. Le loro soglie non sono state modificate nel consolidamento.

## Identità, sanzioni e persistenza

L'Identity Engine nativo è l'unico riconoscitore. L'assenza del mittente verificato sospende la moderazione. Le componenti oltre il limite IPC sono consultate dal coordinatore quando verificabili; nessuna fusione irreversibile delle infrazioni. I campioni B2/C sono conservati per 24 ore in SQLite e ridotti dal coordinatore a 30 valori numerici per decisione. Nessuna tabella watchdog A/B1 rimane nello schema 8. Lo scope del campione coincide con il canale dell'evento.

| Livello | Azione richiesta |
| --- | --- |
| 1 | Avviso privato |
| 2 | Mute 2 minuti |
| 3 | Mute 15 minuti |
| 4 | Mute 3 ore, oppure ban + kick 3 ore per account/voice |
| 5 | Ban + kick 24 ore |

Escalation condivisa tra B2/C; scadenza dopo 24 ore. Al livello 5 il cooldown di 10 s impedisce duplicati ravvicinati. Il coordinatore verifica di nuovo autorizzazioni, mittente, operatore e connessione al momento dell'invio. I log indicano decisioni/richieste, non conferme del server IRC.

Configurazione (sette campi scalari), canali, whitelist, campioni, infrazioni, ricevute inbox e statistiche sono in SQLite. L'aggiornamento schema 7→8 elimina solo lo stato A/B1 e converte le preferenze; lo schema 11 e i vecchi backup materializzano l'eccezione implicita di micaela. I nuovi backup conservano anche la rimozione della voce. Il backup portabile mantiene impostazioni e statistiche, non riferimenti ai nodi locali o campioni di moderazione. I contatori MONITOR storici rimangono leggibili: non indicano una modalità ancora operativa.

## Carico e diagnostica

Il coordinatore filtra le osservazioni delle versioni ufficiali riconosciute tramite hash, secondo le configurazioni persistenti, senza scavalcare comandi già accodati. Le callback senza azioni non scrivono ricevute superflue; le mutazioni e i piani journal rimangono recuperabili. `/lua perf` misura su richiesta la CPU dei processi e dei worker (100% = tutti i core disponibili), con intervallo effettivo, media e picco campionato. Il primo intervallo può partire dall'avvio; dopo un riavvio del sandbox riparte la sua misura. I contatori di filtro sono per consegna, non per evento IRC.

## Validazione

CI copre il protocollo B2/C, migrazione, configurazioni e restore, scope del canale, infrazioni, whitelist e workload sintetico LIVE; nessuna azione dei test host raggiunge un server IRC. Dopo la CI occorre la Candidate firmata con test manuali della migrazione, dell'effettivo stato dei motori, delle azioni e dell'occupazione RAM/database.

### Batch degli ingressi

Il writer ammette fino a 32 eventi già disponibili in una transazione SQLite per spool, senza introdurre attese artificiali per riempire il batch. I permessi della coda vengono restituiti dopo il commit; un fallimento riprova il prefisso FIFO. Un comando AutoMod o una decisione che modifica le statistiche, i campioni o le infrazioni conserva il commit individuale prima degli effetti IRC. I piani journal-only usano la FIFO come ricevuta durevole; i comandi e gli altri effetti mantengono il percorso preesistente.
