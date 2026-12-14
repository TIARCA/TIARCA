# Coordinamento audit TIARCA — passaggio di consegne

Questo documento è la coda operativa della roadmap esistente, non una nuova roadmap e non un'automazione attivata. Aggiornare le informazioni live prima di ogni incarico. Il coordinatore può essere Dot, Work oppure l'utente; il codice può essere revisionato da Codex o da un agente autorizzato con accesso effettivo a GitHub.

## Stato iniziale verificato — 14 dicembre 2026

- Repository TIARCA/TIARCA; branch unico di sviluppo feature/identity-engine-complete; PR #346 aperta.
- Ultimo commit funzionale verificato: be77f974b44ee4f6b9ce42b3470da1d862d1e738, A45-22.
- CI #1535 e repository audit #34 verdi. Workflow reproducible #706 verde: classificazione eseguita, doppia compilazione saltata perché non richiesta; non equivale a verifica byte-per-byte.
- main: 820a3451768e47ed4647acff700f1f7199cfd30d; release pubblica v0.9.10 (91000). Non sono vincoli da usare al posto dello stato live.
- Inventario audit #34: 1539 file, 841 candidati, 145 gruppi clone, 8 gruppi blob identici; 5 reviewed, 2 reviewed-open, 7 partial, 1525 pending. I candidati non sono difetti confermati. I conteggi cambiano con il tree.
- Fase 4.5 aperta. A45-05 ripristino globale e A45-04 misure reali restano aperti. Candidate, merge e release non autorizzati.
- Stato coordinamento iniziale: **pronto per presa in carico, nessun worker autonomo attivato o verificato**. Primo blocco Q1. Il coordinatore deve accertare la disponibilità effettiva di delega e accesso, non presumere che questa chat possa ricevere incarichi automaticamente.

## Fonti autorevoli

1. [AGENTS.md](../../AGENTS.md): vincoli per gli agenti.
2. [Roadmap unica](../lua/NATIVE_CLEANUP_ROADMAP.md): obiettivi e criteri di completamento.
3. [Registro storico audit](README.md) e [registro semantico](semantic-review.json): riscontri e attestazioni per path/SHA.
4. [Manifest baseline](4.5-baseline.tsv), tree live e artifact repository-audit-4.5 (baseline e current/): denominatori, candidati e copertura. L'artifact repository-audit-source contiene snapshot verificati.
5. [PR #346](https://github.com/TIARCA/TIARCA/pull/346), [Actions](https://github.com/TIARCA/TIARCA/actions) e workflow effettivi: stato e risultati.

## Coda per moduli

I gruppi sono perimetri di lavoro, non attestazioni. Derivare l'elenco esatto dei file dal tree corrente e dai report modules.json/coverage.tsv, includere i chiamanti e test pertinenti. Distribuire i file rimanenti una sola volta nel piano di copertura; i confini condivisi possono essere letti più volte. Ogni blocco di correzioni coerenti dovrebbe comprendere decine di file effettivamente esaminati quando le dimensioni lo consentono, senza imporre un numero minimo artificiale.

| ID | Perimetro e priorità | Stato iniziale |
| --- | --- | --- |
| Q1 | Notifiche: editor, adapter, errori salvataggio, contatori, timeout close, ciclo worker/backup, alert in-app e receiver; relativi test/risorse | In parte revisionato; proseguire da A45-22 |
| Q2 | Configurazione, persistenza, DB, cronologia, import/export e recovery globale A45-05; test interruzione, failure injection, scope e consensi | Aperto, priorità alta |
| Q3 | Identity Engine, Lua, AutoMod, journal, storage e moderazione: duplicazioni, limiti motivati, cache e workload A45-04, permessi e scope | Aperto |
| Q4 | IRC, connessioni, chatlib, rete, DCC, TLS, reconnect e ciclo di vita | Aperto |
| Q5 | UI, chat, adapter, accessibilità, temi/preset, risorse e localizzazioni; verificare riferimenti dinamici prima di rimuovere | Aperto |
| Q6 | Build, dipendenze, vendor, sicurezza Android, F-Droid, workflow, strumenti e documentazione; test e licenze | Aperto |
| Q7 | Riconciliare tutto il tree e il baseline: file residui, test non assegnati, risorse/binari, file aggiunti/rimossi/stale; verificare che ogni finding confermato abbia una decisione | Aperto |
| Q8 | Fase 4.6: nuova scansione e revisione dei delta, verifica dei gate e rapporto finale; richiedere autorizzazione Candidate | Bloccato da Q1–Q7 |

Q1–Q6 possono avere revisori in parallelo su snapshot immutabili, senza scritture concorrenti. Q7/Q8 richiedono copertura effettiva, non semplicemente tutte le righe della coda segnate complete. I file baseline non più presenti devono avere motivazione documentata, quelli modificati una nuova verifica o esito stale.

## Protocollo per ogni iterazione

1. Leggere HEAD, PR, versioni, tag/release e workflow live; identificare gli ultimi run per lo SHA corretto, non per il semplice numero di workflow. Se è in corso un controllo richiesto sullo stesso HEAD, non iniziare un'altra scrittura. Non interrompere i job.
2. Se un controllo fallisce, leggere il job e i log, distinguere regressione da infrastruttura. Correggere la causa o ritentare soltanto se giustificato. Non indebolire i controlli; dopo due tentativi senza progresso sul medesimo blocco fermarsi e segnalare il blocker al coordinatore.
3. Se i gate richiesti sono verdi, scegliere il primo blocco prioritario non concluso. Il coordinatore assegna perimetro, SHA di partenza e singolo writer. Gli altri agenti sono read-only. Prima della scrittura verificare di nuovo HEAD e proprietà dell'incarico; se cambiati, riconciliare il diff e non sovrascrivere. Questo protocollo organizzativo non è un lock distribuito automatico.
4. Leggere integralmente i file del gruppo, chiamanti, test, risorse e finding pertinenti. Documentare riscontri, ragione dei limiti e falsi positivi, impatto e prove. Rimuovere solo elementi realmente inutili; nessun refactoring fine a se stesso.
5. Raggruppare le correzioni indipendenti ma compatibili in un commit coerente sul branch esistente. Test mirati, controlli locali disponibili e verifica diff. Non cambiare main, release, tag, versioni o Candidate. Non rimuovere protezioni e migrazioni ancora necessarie.
6. Aggiornare insieme il registro semantico per path e blob SHA verificato, le note del registro storico e lo stato dell'incarico. Pending/partial/reviewed/reviewed-open/stale mantengono il significato definito dall'audit. I file modificati vanno attestati solo dopo lettura effettiva del nuovo contenuto; distinguere revisione dal risultato dei test. Non auto-marcare reviewed in base alla categoria, ai pattern, alla CI o al nome del file.
7. Pubblicare con avanzamento fast-forward e confronto dell'HEAD atteso. Verificare SHA remoto. Registrare commit e run nel rapporto di consegna o stato del coordinatore; verificare gli esiti prima del successivo commit. La conclusione success di un workflow condizionale non prova l'esecuzione di ogni job.
8. Il coordinatore riprende il ciclo alla successiva esecuzione disponibile. Notificare l'utente solo per blocchi che richiedono intervento, risultati significativi o conclusione. Non avviare un nuovo ciclo se l'incarico precedente è ancora attivo. Se l'ambiente non consente delega, monitoraggio o pubblicazione, dichiararlo; non chiedere all'utente di fare da inoltro ad ogni CI fingendo che il processo sia autonomo.

### Formato di consegna di un blocco

- ID gruppo, agente incaricato, stato (in corso / attesa CI / bloccato / concluso), HEAD iniziale e SHA pubblicato se presente.
- File esaminati integralmente / parzialmente / rimanenti, evidenza e finding confermati; problemi aperti con motivazione.
- Modifiche, test effettivamente eseguiti, run e singoli esiti. Separare esplicitamente le verifiche Android non eseguite.
- Prossimo gruppo oppure blocker. Non presentare numeri stimati come conteggi effettivi.

## Attivazione e risparmio di quota

Il coordinatore deve prima dimostrare un ciclo reale: lettura GitHub -> incarico Q1 -> commit/test -> riconoscimento del risultato CI -> incarico successivo. Non assumere che la presenza del connettore in un'altra conversazione conferisca accesso a Dot. Evitare interrogazioni ripetute mentre un job è in corso, riutilizzare i report e delegare per moduli, non per singolo finding. Non avviare agenti duplicati o task concorrenti con scrittura. Nessun trigger, servizio esterno, segreto o costo API aggiunto da questo documento. Disponibilità di trigger GitHub, cadenza, delega Codex e consumo di quota devono essere verificati nell'ambiente che esegue il lavoro.

### Consegna Q1 — A45-23

HEAD iniziale `62698988ebbed7e647a581e78cdd53fd0b5a30ad`; writer Chat, Dot sola lettura (nessun Work/Codex). Confermato falso salvataggio editor, mutazione e cancellazione canale anticipate, salvataggio lista differito e non controllato. Correzioni in NotificationRuleManager, EditNotificationSettingsActivity, NotificationRulesAdapter, NotificationSettingsFragment e ChannelNotificationManager; due test e nove localizzazioni. Stato: attesa CI sul commit che contiene questa consegna. Q1 aperto: lifecycle worker, timeout close, alert/receiver e verifiche effettive Android.

### Consegna Q1 — A45-24

HEAD iniziale `14f003b513f1c790eb3ac89e8ab70aaeb35cc70d`; writer Chat, Dot sola lettura. A45-23 verificato CI #1537/audit #36/#708. Corretto close tardivo, rilascio risorse e receiver; 3 test aggiunti, registro aggiornato. Stato attesa CI. Q1 aperto per verifica alert/lifecycle e Android; A45-05 resta Q2. Nessun Work/Codex.

### Consegna Q1 — A45-25

HEAD iniziale `dc139786b18f68d237bc9147c9b3719fdcca71f0`; writer Chat, Dot sola lettura. A45-24 verde CI #1538/audit #37/#709. Corrette callback rientranti, dismiss riepilogo e sessione alert; tre test. Stato attesa CI. Q1 ancora aperto: review notifiche specializzate, misure RAM e verifica Android. Nessun Work/Codex.

### Consegna Q1 — A45-26

HEAD iniziale `ab742923d4cf7ba2483e9b19acf193f3af93be4d`; writer Chat, Dot sola lettura. A45-25 verde CI #1539/audit #38/#710. DCC e MONITOR corretti, LuaFailureNotifications letto integralmente; tre test. Stato attesa CI. Q1: residui editor/limiti preview/queue da verificare, poi passare Q2 senza dichiarare verifiche Android ineseguite. Nessun Work/Codex.

### Consegna Q1 — A45-27

HEAD iniziale `9d30d7f2945e42e6a9c27b8774e61427df067707`; writer Chat, Dot sola lettura. A45-26 verde CI #1540/audit #39/#711. Corretti riconoscimento letterale e scope server mancante; tre test. Stato attesa CI. Dopo gate verde passare operativamente a Q2 (storage/backup A45-05). Q1 rimane aperto per misurazione limiti, lifecycle UI e verifiche Android; nessuna falsa attestazione di chiusura, riconciliare in Q7. Nessun Work/Codex.

### Consegna Q2 — A45-28

HEAD iniziale `4346474656b1ddb0668f2988d3fbe9d98eda01f7`; writer Chat, Dot sola lettura. A45-27 verde CI #1541/audit #40/#712. Avvio Q2: restore regole/alias persist-before-publish, normalizzazione e validazione contatori nello staging, tre test. Stato attesa CI. A45-05 globale ancora aperto; prossimi: fallimenti dopo preflight, salvaguardia dati locali e cleanup differito. Q1 residuo riportato in Q7. Nessun Work/Codex.

### Consegna Q2 — A45-29

HEAD iniziale `ceb26d0f62c7e6edc239c2032e7c8a0cd3631e4b`; writer Chat, Dot sola lettura. A45-28 verde CI #1542/audit #41/#713. Blocco combinato configurazione, certificati, alias, migrazione e copia backup: dieci test, registro aggiornato. Stato attesa CI. A45-05 globale ancora aperto; prossimi: recupero locale e protezione cleanup, storage e inventari. Nessun Work/Codex.

### Consegna Q2 — A45-30

HEAD iniziale `fd40756ad7365c03520c0ce620498b320dd466ce`; writer Chat, Dot sola lettura. A45-29 verde CI #1543/audit #42/#714. Storage, metadati, inventari/protezioni e quota server: sei test, 19 attestazioni aggiornate. Stato attesa CI. A45-05 resta aperto; revisione globale del restore e lifecycle restante. Nessun Work/Codex.

### A45-30 — correzione CI #1544

CI #1544 fallita in Standard e F-Droid: 838/839 test superati per variante, stesso test `SQLiteMiscStorageTest.closeDrainsQueuedWritesAndIsIdempotent`; audit #43 e workflow #715 verdi. Causa: ternario Long/null e long in ContentValues provoca unboxing implicito del null su inserimento topic senza timestamp. Sostituito con putNull esplicito, mantenuto test fallito e aggiunte verifiche SQL NULL per autore e timestamp dopo riapertura. Nessun test disattivato, nessuna modifica alle quote o agli altri percorsi. Nuova CI non verificata; A45-05 globale ancora aperto.

### Consegna Q2 — A45-31

HEAD iniziale `ba48310e2d797e189891be0cdc18cffe2c122d69`; writer Chat, Dot sola lettura. A45-30 verde CI #1545/audit #44/#716. Marker restore incompleto, gate manutenzione, protezioni differite e warning localizzato, tre test. Stato attesa CI. A45-05 globale ancora aperto: nessun rollback dichiarato, analizzare Lua e temi e recupero locale. Nessun Work/Codex.

### Consegna Q2 — A45-32

HEAD iniziale `0fba493477407fe7b193a2b9522d6b50c6941634`; writer Chat, Dot sola lettura. A45-31 verde CI #1546/audit #45/#717. Restore Lua staged e recupero directory precedente, registro preset commit esplicito; due test. Stato attesa CI. Q2 aperto per A45-05: restore globale e swap tema/background. Nessun Work/Codex.

### Consegna Q2 — A45-33

HEAD iniziale `bc5052b0e7f6b7dd98f2c7618d9c66b0f26b8609`; writer Chat, Dot sola lettura. A45-32 verde CI #1547/audit #46/#718. Recovery locale preset/background/registry, tre test. Stato attesa CI. A45-05 globale ancora aperto: prossimi commit valutare confine commit/cleanup delle sezioni e recupero non distruttivo, senza dichiarare rollback. Nessun Work/Codex.
