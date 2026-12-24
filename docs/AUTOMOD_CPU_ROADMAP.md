# Roadmap CPU Lua e AutoMod

Decisione del 21 dicembre 2026: privilegiare la riduzione della CPU anche a costo di una moderazione meno reattiva. Nel profilo Burst 30 un ritardo fino a circa 25 secondi è accettabile; è un obiettivo di prova, non una garanzia.

## Ordine di lavoro

1. Gruppi di eventi dello stesso script, mantenendo sequenziali decisioni e continuazioni: **implementazione in verifica**.
2. Ridurre le continuazioni fra Java e Lua.
3. Accorpare le conferme FIFO.
4. Valutare finestre di accumulo più ampie, mantenendo reattivi i comandi manuali.
5. Valutare un differimento dei campioni oltre i 30 secondi attuali.

Il punto 2A è autorizzato: sperimentare la riduzione delle continuazioni per osservazioni che non possono generare segnalazioni. I risultati prestazionali restano da misurare.

## Vincoli del punto 1

- Preservare ordine FIFO per script anche fra reti e applicare ogni decisione allo stato aggiornato dagli eventi precedenti.
- Completare la continuazione AutoMod prima della decisione successiva; preservare identità, consensi, sessioni e autorizzazioni.
- Rendere persistenti le sanzioni prima degli effetti IRC; conservare recupero della coda e isolamento tra script.
- Verificare revoche, arresti, risposte obsolete e comandi manuali.
- Confrontare CPU, memoria, I/O, ritardi e completezza su carichi equivalenti: un workflow verde non dimostra da solo un risparmio CPU.

## Stato iniziale

Base `0cd9de18`: il dispatcher riserva un solo ticket per script e il batch IPC esistente raggruppa richieste di script diversi. Lo storage AutoMod conserva una sola proiezione pendente per script. L'invio contemporaneo di richieste dello stesso script richiede dunque un coordinamento delle continuazioni e delle revisioni. I campioni ordinari sono già salvati con finestra di 30 secondi.

## Avanzamento punto 1

La coda riutilizza prefissi FIFO di massimo otto eventi anche quando il backlog è maggiore. Il dispatcher può elaborare fino a otto eventi consecutivi dello stesso script, verificando ogni evento e attendendo la conferma e la rimozione della ricevuta precedente. Le continuazioni mantengono il ticket dell'evento attivo. Il servizio Lua riceve ancora un evento per volta: non è stato implementato un batch IPC dello stesso script.

CI, correttezza nei casi di revoca e recovery su dispositivo e impatto su CPU, memoria, I/O e ritardi devono essere verificati sul commit definitivo prima di considerare concluso il punto.

## Punto 2A — osservazioni senza decisione

AutoMod può indicare che un campione non può attivare B2 né C; il dispatcher verifica la descrizione e completa il campione con esito neutro senza un secondo callback Lua. I messaggi che possono attivare un motore seguono il percorso originale. Lo script aggiornato richiede l'host aggiornato. Correttezza su dispositivo, frequenza dei casi e impatto su CPU restano da verificare con test comparabili.

## Punto 2B — statistiche selettive

Per le richieste che adottano il protocollo selettivo, Java calcola solo le statistiche necessarie ai motori che possono decidere sul campione. Restano invariati controllo duplicati e campione registrato; gli script precedenti conservano la proiezione completa. Un test differenziale confronta i campi usati e i campioni registrati con il calcolo completo. Risparmio CPU e frequenza dei casi restano da misurare su carichi comparabili.

## Punto 2C — riuso incrementale dei conteggi

La cache delle componenti mantiene fino a otto riepiloghi per combinazione di canale e descrizione. Per una descrizione già vista, se nessun limite temporale è stato attraversato e l'orologio non è tornato indietro, aggiunge solo i nuovi campioni. Altrimenti ricostruisce il riepilogo completo. I riepiloghi scompaiono con la cache della componente; restano i limiti esistenti, l'identità verificata e la visibilità dei campioni non ancora scritti. Il beneficio dipende dalla frequenza di riuso e deve essere misurato.


## Punto 3A — ricevute multiple

Lo storage distingue più ricevute per lo stesso script e migra quelle esistenti. Dopo la rimozione della riga FIFO, la pulizia delle ricevute viene accumulata con il flush dei campioni; le ricevute orfane dopo un arresto vengono eliminate soltanto quando entrambe le code risultano vuote e non ci sono callback attivi. Il dispatcher continua ad aspettare la rimozione fisica prima di passare all'evento successivo: avanzamento logico e cancellazione FIFO in gruppo restano ai punti successivi. Correttezza dopo arresto su dispositivo e impatto su CPU e I/O restano da verificare.


## Punto 3B.1 — cancellazioni pendenti

Il dispatcher conserva le cancellazioni pendenti indipendentemente dal ticket e blocca una nuova elaborazione dello script finché la cancellazione non è conclusa. La voce rimane in coda finché anche la pulizia della ricevuta e la gestione del ticket non sono completate. In caso di errore il nuovo tentativo usa intervalli crescenti fino a 30 secondi; un esito riuscito ripristina l'intervallo iniziale. La FIFO continua ad avanzare solo dopo la cancellazione fisica. Recupero completo dopo arresto e impatto su CPU restano da verificare su dispositivo.


## Punto 3B.2 — avanzamento logico

Un evento con ricevuta riconosciuta può cedere il ticket al successivo prima della cancellazione fisica. La selezione conserva l'ordine tra le code primaria e di recupero; i callback senza ricevuta mantengono il percorso precedente. Se la cancellazione precedente fallisce, la risposta del successivo attende il suo completamento. Le decisioni rimangono seriali e gli effetti esterni mantengono il proprio percorso. La cancellazione viene ancora richiesta subito: l'accorpamento per lo stesso script resta al 3C. I campioni passivi possono avere ricevuta solo in memoria; il recupero su dispositivo, i rischi di arresto e i benefici su CPU e I/O restano da verificare.


## Punto 3C — cancellazioni FIFO accorpate

Il dispatcher può trattenere le righe già confermate durante una sequenza limitata a otto eventi, usando la cancellazione multipla esistente. Solo il protocollo di campionamento passivo AutoMod può oltrepassare la cancellazione pendente; le altre risposte attendono la cancellazione prima di procedere. Quando la sequenza termina o non può proseguire si cancella subito; una scadenza di 250 ms dall'inizio evita attese indefinite. In caso di errore rimangono la barriera e i tentativi con backoff. Le ricevute possono essere solo in memoria per i campioni passivi; le sanzioni conservano il percorso persistente precedente.

Aggiunti contatori delle chiamate di cancellazione raggruppata e delle righe richieste: sono tentativi, non istruzioni SQL o righe cancellate; eventuali retry sono inclusi. Test automatici e misura dell'effettivo numero di DELETE, CPU e latenza sono da verificare sul commit; rimangono aperte le prove di arresto e ripresa del dispatcher completo su Android. Non si presume alcun risparmio CPU.


## Punto 3C.1 — consolidamento

La scadenza delle cancellazioni ha una costante indipendente dal pump, inizialmente invariata a 250 ms. Le metriche distinguono tentativi, chiamate a removeIds riuscite, righe richieste e righe effettivamente rimosse; riportano media e massimo delle richieste riuscite dall'avvio. Non sono un conteggio di transazioni SQLite: una chiamata può operare su due database, e un retry dopo esito parziale può includere righe già cancellate. I test coprono anche una sequenza FIFO di otto righe con errore di cancellazione e successivo recupero. Test del dispatcher completo, arresto improvviso su dispositivo e impatto su CPU restano da verificare.
