# Roadmap CPU Lua e AutoMod

Decisione del 21 dicembre 2026: privilegiare la riduzione della CPU anche a costo di una moderazione meno reattiva. Nel profilo Burst 30 un ritardo fino a circa 25 secondi è accettabile; è un obiettivo di prova, non una garanzia.

## Ordine di lavoro

1. Batch di più eventi dello stesso script, mantenendo sequenziali decisioni e continuazioni: **da implementare**.
2. Ridurre le continuazioni fra Java e Lua.
3. Accorpare le conferme FIFO.
4. Valutare finestre di accumulo più ampie, mantenendo reattivi i comandi manuali.
5. Valutare un differimento dei campioni oltre i 30 secondi attuali.

L'autorizzazione attuale riguarda il punto 1. I punti successivi restano da valutare.

## Vincoli del punto 1

- Preservare ordine FIFO per script anche fra reti e applicare ogni decisione allo stato aggiornato dagli eventi precedenti.
- Completare la continuazione AutoMod prima della decisione successiva; preservare identità, consensi, sessioni e autorizzazioni.
- Rendere persistenti le sanzioni prima degli effetti IRC; conservare recupero della coda e isolamento tra script.
- Verificare revoche, arresti, risposte obsolete e comandi manuali.
- Confrontare CPU, memoria, I/O, ritardi e completezza su carichi equivalenti: un workflow verde non dimostra da solo un risparmio CPU.

## Stato iniziale

Base `0cd9de18`: il dispatcher riserva un solo ticket per script e il batch IPC esistente raggruppa richieste di script diversi. Lo storage AutoMod conserva una sola proiezione pendente per script. L'invio contemporaneo di richieste dello stesso script richiede dunque un coordinamento delle continuazioni e delle revisioni. I campioni ordinari sono già salvati con finestra di 30 secondi.

Questa roadmap non descrive modifiche già implementate né risultati prestazionali misurati.
