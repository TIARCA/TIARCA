# Sviluppare script Lua per TIARCA

[Indice bilingue](../README.md) · [API](API_REFERENCE.md) · [Eventi](EVENTS.md) · [Permessi](PERMISSIONS.md) · [Esempi](EXAMPLES.md) · [AutoMod B](AUTOMOD_B.md)


> **Disponibilità:** funzione sperimentale; guida del redesign non ancora integrato della PR #303, **non presente nell'APK stabile v0.9.10**.

## Il primo script

Crea un file di testo UTF-8 chiamato `saluto.lua`:

```lua
tiarca.on("connected", function(event)
  tiarca.log("Connesso alla rete " .. event.server)
end)
```

In una build che include Lua: **Impostazioni → Script Lua (sperimentale)** → importa il file tramite selettore documenti Android → abilitalo → scegli esplicitamente le reti IRC. Lo script è inizialmente disabilitato. Per questo esempio non occorrono autorizzazioni aggiuntive. Il messaggio va nel log locale dello script, **non** in un canale.

## Aggiornare uno script

In una build che include la funzione, usa **Aggiorna script** nella scheda dello script già importato, seleziona il nuovo file Lua e conferma. Il nome, l'identificativo, le reti, le autorizzazioni e lo storage persistente restano invariati; i dati in memoria vengono reinizializzati. Verifica che il nuovo codice sia affidabile e compatibile con il formato dei dati salvati. Eliminare e reimportare uno script, invece, cancella lo storage associato.

## Il modello di esecuzione

- Registra callback con `tiarca.on(nome_evento, funzione)`. Gli eventi sono normalizzati, non messaggi IRC RAW.
- Ogni script opera solo sulle reti selezionate dall'utente; alcune operazioni richiedono permessi separati.
- `/lua <testo>` genera un evento locale `command`, non invia comandi al server. Per esempio, `/lua ping`.
- Le variabili Lua ordinarie sopravvivono agli eventi della stessa VM ma **non** ai riavvii della VM; per conservare dati usa `tiarca.storage` con consenso.
- L'API non consente accesso diretto ad Android, file, socket o comandi IRC arbitrari.

## Percorso consigliato

Leggi [Eventi](EVENTS.md), poi [Riferimento API](API_REFERENCE.md) e [Autorizzazioni](PERMISSIONS.md). Parti dagli [esempi importabili](EXAMPLES.md). Per limiti e dettagli storici consulta [la documentazione tecnica](../../LUA_SCRIPTING_MVP.md).

Per segnalare un'API mancante o un esempio non funzionante, apri una issue indicando commit/build, rete IRC e log privo di dati sensibili.

## Redesign e compatibilità

[Guida migrazione identity v2](MIGRATION.md): API asincrone, legacy, storage, `/lua perf`. Comandi client riservati: help, list, status, log, stop, start, restart, perf; non arrivano agli script.

### Diagnostica avatar

`/avatar perf` (anche `/lua avatar perf`) mostra, nella scheda server, contatori cumulativi di cache RAM/disco, download, errori, richieste annullate e ricerche storiche. La cache immagini SimosNap resta limitata a 16 MiB per miniature e 8 MiB per immagini grandi in RAM, più 32/16 MiB nella cache privata Android. Validità 24 ore dall'acquisizione, non dall'ultimo accesso; la cache disco è eliminabile e non fa parte dei backup. Risoluzioni storiche temporanee sono legate a rete, maschera, istante e revisione dell'archivio. I download sono limitati a 1 MiB per miniature e 8 MiB per immagini grandi. Nessun timer dedicato alla diagnostica.

### Diagnostica del motore (Candidate)

`/perf` include campioni a circa 5 e 60 secondi: CPU dei thread, conteggi incrementali di eventi Lua, transazioni Binder (distinte dalle callback logiche), scritture, accorpamenti e tempi cumulativi delle transazioni passive Identity Engine. I tempi delle transazioni sono tempi trascorsi, non CPU. Confrontare prove con lo stesso traffico, gli stessi script e lo stesso stato foreground/background. Le osservazioni passive sono accorpate in finestre di 2 secondi (un arresto improvviso può perdere le osservazioni non ancora salvate); i backlog pieni vengono drenati senza ulteriori attese. L'ingresso Lua usa una finestra di 80 ms per i produttori in background. Le richieste Binder piccole di script diversi nello stesso passaggio possono condividere una transazione, senza unire callback, ricevute o watchdog. Non si tratta di una modifica ai criteri di riconoscimento o ai permessi degli script.

Il blocco CPU-first aggiunge cache negative delle code FIFO (invalidate prima delle ammissioni e sui cambi di sessione/piano), aggregazione delle rimozioni delle ricevute tra script indipendenti e una finestra di 24 ms per le scritture pubbliche delle cronologie, fino a 64 richieste consecutive. Letture, aggiornamenti e transizioni conservano l'ordine; i PVT restano scritti individualmente. `/perf` distingue interrogazioni SQL effettive e cache negative, righe e commit delle cronologie, CPU delle operazioni Identity campionate senza doppio conteggio annidato, stima delle sole snapshot e numero di elementi nelle cache. Non attribuisce tutta la PSS o memoria nativa SQLite all'Identity Engine. Le misure CPU specifiche sono attive solo durante una finestra diagnostica.

CPU-first, seconda misurazione: la cache FIFO conserva fino a otto righe per script solo quando la proiezione completa e commessa e nota; SQLite rimane autorevole, con fallback su overflow, piani e recupero. `/perf` distingue righe servite dalla cache, barriere delle cronologie, attese e CPU delle fasi host Lua (ingresso, preparazione, invio, risposta), senza doppio conteggio annidato. Le scritture sparse non introducono attese di batching; le query ID riutilizzano statement preparati. Le cache tecniche Identity non memorizzano decisioni di riconoscimento.
