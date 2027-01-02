# Harvester V1 — uso e formato

Harvester raccoglie passivamente eventi pubblici già osservati dal client. Non invia richieste IRC e non richiede permessi di invio o moderazione. Parte disattivato e senza canali selezionati. L'autorizzazione all'esecuzione dello script resta locale e va concessa di nuovo dopo un ripristino.

Usare da una scheda del server interessato:

- `/lua harvester on` e `/lua harvester off` attivano o sospendono la raccolta; `on` richiede almeno un canale configurato.
- `/lua harvester add #canale` e `/lua harvester drop #canale` modificano la lista. `drop` non cancella i dati già raccolti. Quote di storage o una configurazione non valida lasciano intatta la configurazione precedente.
- `/lua harvester list` mostra tutti i canali monitorati; se necessario, li invia in più righe senza paginazione.
- `/lua harvester status` unisce stato, conteggi della VM, contatori di scrittura/errori, coda Lua globale e spazio dei journal Harvester attivi e archiviati, su tutte le reti.
- `/lua harvester export` esporta una copia del journal attivo della rete corrente. `/lua harvester export X` esporta le ultime X ore (1–8760). L'esportazione non cancella né ruota dati.
- `/lua harvester purge confirm` chiede conferma Android e cancella i journal attivi e archiviati della rete corrente. `/lua harvester purge all confirm` applica la stessa cancellazione a tutte le reti di Harvester. La conferma indica perimetro e spazio stimato. Il purge si coordina con gli append in corso e conserva configurazione, canali monitorati, autorizzazioni e `h.epoch`.

Non esistono più comandi Harvester per snapshot, statistiche separate, paginazione dei canali, clear, archive o exportreset. L'attivazione e l'aggiunta di un canale non interrogano il server: gli eventi vengono registrati man mano che arrivano. Export e purge restano operazioni distinte; soltanto purge elimina i dati.

Raccogliere solo canali autorizzati e per lo scopo dichiarato. I journal possono contenere messaggi pubblici e identificativi IRC; non condividerli pubblicamente. Messaggi privati e credenziali non sono raccolti.

## Formato v1

Un oggetto JSON per riga, in un journal per script e rete. Gli ID numerici sono locali al journal, all'`epoch` e al `segment`; non vanno uniti tra journal indipendenti. La prima occorrenza scrive la definizione nel campo `defs` della stessa riga. Categorie: server (UUID configurazione), channel, nick, ident, host, account, realname, identity e source_session. `0` significa sconosciuto; stringa vuota e valore sconosciuto restano distinti; logout osservato è `*`.

I record includono `v,epoch,segment,id,ts,s,ch,type`. Il corpo di ogni messaggio osservato è conservato una volta e le occorrenze identiche non sono deduplicate. Le decisioni AutoMod riportano i campi realmente osservati; non si inferisce un nesso causale con KICK o MODE manuali.

I dizionari in RAM vengono azzerati dopo 2.048 voci o 192 KiB di chiavi; inizia un nuovo `segment`. Ogni riavvio prenota un nuovo `epoch` monotono in `h.epoch`, che è locale e non viene trasferito nei backup. Il journal e i suoi archivi sono dati operativi esclusi dal backup generale.

Append rifiutati, errori host e interruzioni sandbox possono creare lacune. I record successivi possono segnalare `local_gap`, `disk_gap` o `sandbox_gap`; i contatori globali della coda non sono una misura esatta delle perdite per rete. Export e status non garantiscono completezza. Decoder e analisi devono lasciare irrisolti i riferimenti mancanti, senza inventare identità.

## Raccolta e limiti

La raccolta passiva comprende messaggi pubblici e propri, MODE, TOPIC, KICK, JOIN/PART/QUIT/NICK, ACCOUNT/CHGHOST osservati ed eventi di connessione. Non esegue WHO/WHOIS automatici, classificazione testuale o query roster. Le chiavi dei canali e i valori di unset sono oscurati. Le API condivise di interrogazione roster restano disponibili ad altri script, ma Harvester non le usa.

Harvester usa una FIFO seriale separata per gli eventi e gli append del journal. La selezione della coda non concede permessi: rete, consenso, iscrizioni e generazione vengono verificati prima della consegna. L'interruzione del processo, reload, disconnessione o errori storage/IPC possono comunque causare lacune; non è una coda durevole.
