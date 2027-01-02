# BACKUP-01 — collaudo Android

BACKUP-01 resta `IN_PROGRESS` fino al completamento delle prove che richiedono un dispositivo reale. IE-04 resta sospeso. Eseguire il collaudo su una Candidate autorizzata, senza usare dati personali negli allegati e senza considerare le prove automatiche una sostituzione delle verifiche manuali.

## Restore e continuità PVT

1. Su un'installazione di prova già configurata, verificare due nickname della stessa identità IEv2. Scambiare un messaggio PVT attraverso ciascun nickname e annotare UUID server, UUID archivio e identificativi dei messaggi.
2. Creare un backup selezionando **Server IRC**, **Archivio identità** e **Conversazioni PVT**. Verificare che il manifest dichiari tutte e tre le categorie e i rispettivi payload.
3. Ripristinare il backup su un'installazione pulita. Controllare che server, UUID, identità, chiavi e owner PVT coincidano con l'origine. Aprire la conversazione da entrambi i nickname e verificare che entrambi i messaggi siano visibili attraverso la UI.
4. Reimportare lo stesso backup. Verificare che i messaggi restino due, senza duplicazioni, e che UUID e owner non cambino.
5. Creare e ripristinare un backup con sole **Impostazioni generali**. Verificare che UUID/identità IEv2, chiavi, owner e cronologie PVT restino invariati e che i due messaggi siano ancora raggiungibili dai nickname.
6. Provare separatamente un backup IEv2 con UUID/owner incompatibile rispetto a cronologie locali non selezionate: il restore deve essere bloccato prima delle modifiche e non deve rimappare gli owner.

## Categorie, omissioni e server locali

1. Verificare le sette checkbox: Interfaccia, Server IRC, Archivio identità, Conversazioni PVT, Chat pubbliche, Automazioni e script, Impostazioni generali e servizi.
2. Provare le dipendenze: PVT richiede Server IRC e Archivio identità; Chat pubbliche e Automazioni e script richiedono Server IRC. Deselezionare ogni categoria madre e verificare la deselezione dei dipendenti.
3. Ripristinare una categoria per volta. Ogni categoria non selezionata o assente dal backup deve rimanere invariata. Un server locale assente dal backup deve rimanere presente con i propri dati.
4. Ripetere una prova con una categoria presente ma vuota e una assente. Verificare che il manifest distingua i due casi.
5. Riprovare un backup legacy e un backup cifrato/non cifrato. Controllare che le sezioni assenti nei backup legacy non causino cancellazioni.

## Harvester e script

1. Dopo il restore, verificare che le configurazioni e le associazioni Harvester/Lua/AutoMod compatibili siano presenti, ma che l'esecuzione Lua richieda un nuovo consenso esplicito.
2. Verificare il set: `/lua harvester on`, `off`, `add #canale`, `drop #canale`, `list`, `status`, `export`, `export X`, `purge confirm`, `purge all confirm`.
3. `list` deve mostrare tutti i canali monitorati senza paginazione. `status` deve includere stato, contatori, journal attivo e spazio complessivo dei journal attivi e archiviati di tutte le reti.
4. Verificare che `on` e `add` non avviino richieste roster/snapshot e che gli eventi siano raccolti passivamente. `drop` rimuove il canale dalla configurazione senza cancellarne i dati già raccolti.
5. Verificare `export` e `export X` sul solo journal attivo e controllare che nessuna esportazione cancelli o ruoti dati.
6. Eseguire `purge confirm` da una rete con dati attivi e archiviati: controllare il prompt, l'ambito, la stima dello spazio e la conferma nativa. Verificare che siano eliminati solo i journal della rete corrente. Ripetere `purge all confirm` e verificare l'ambito globale.
7. Dopo ogni purge, verificare che configurazioni, consenso/associazioni, canali monitorati, `h.epoch`, statistiche AutoMod e Identity Engine siano invariati e che Harvester riprenda a raccogliere nuovi eventi. Non devono essere disponibili i vecchi comandi `snapshot`, `stats`, `channels`, `clear`, `archive` o `exportreset`.

## Restore e controlli finali

1. Verificare server IRC, credenziali, SASL e certificati portabili; annotare se Android richiede nuovamente autorizzazioni SAF o se una chiave Keystore non è trasferibile.
2. Controllare temi, preset, sfondi e personalizzazioni dell'interfaccia.
3. Verificare chat pubbliche, topic e metadata; Lua, AutoMod e Harvester dopo il consenso; PVT su cambi nickname/account e riconnessioni.
4. Riavviare l'app e ripetere una lettura dei dati. Nessun reset o cancellazione deve essere ripetuto all'avvio.
5. Esportare e reimportare il backup generale, quindi verificare integrità ZIP/manifest e che un restore generale senza Archivio identità/PVT lasci tali dati invariati.
6. Registrare modello/dispositivo, versione Android, SHA Candidate, categorie selezionate, passaggi eseguiti ed esito per ogni prova. Allegare solo un archivio sintetico o redatto; non pubblicare credenziali, chiavi API, messaggi o identificativi reali.
