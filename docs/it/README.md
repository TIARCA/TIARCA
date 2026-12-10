# Guida completa a TIARCA 0.9.9

[← Indice lingue](../README.md)

TIARCA è un client IRC per Android pensato sia per l'uso quotidiano sia per chi vuole accedere alle funzioni IRC più avanzate senza rinunciare a un'interfaccia moderna.

Questa guida descrive la versione stabile 0.9.9 e le funzioni già presenti nei build di sviluppo successivi. Quando una funzione dipende dal server IRC, dalla sua implementazione o dai privilegi dell'utente, viene indicato esplicitamente.

## Guida integrata offline
Dal drawer sinistro, sotto **Impostazioni**, apri **Guida TIARCA**.
Il manuale è incluso nell'APK e non richiede una connessione Internet.
La ricerca trova funzioni dell'app e comandi IRC di base e avanzati, anche tramite
sintassi ed esempi. Puoi filtrare per categoria e aprire ogni argomento per leggere
dettagli, requisiti e riferimenti. Per i comandi disponibili è possibile copiare
la sintassi o inserirla nel campo della conversazione corrente: **non viene mai
eseguita automaticamente**. Se esiste già una bozza, TIARCA chiede conferma
prima di sostituirla. Alcuni comandi e mode richiedono privilegi o estensioni
del server e non sono universali.

## 1. Installazione e primo avvio

Scarica l'APK firmato dalla sezione Releases del repository e installalo su Android. Su una nuova installazione TIARCA apre una configurazione guidata in quattro passaggi: **Benvenuto**, **Identità**, **Aspetto** e **Rete**. Puoi impostare nickname/ident/real name, scegliere uno dei sei preset grafici o importarne uno, configurare la prima rete e l'eventuale SASL e selezionare i canali. Se lasci vuoto il nickname, prima di continuare TIARCA chiede conferma e può generare un nome nel formato `TIARCAxxxx`. La configurazione iniziale può essere rilanciata da **Impostazioni → Interfaccia → Configurazione iniziale** senza cancellare indiscriminatamente le reti già presenti.

![configurazione server](../images/12_configurazione_server.jpg)

## 2. Configurazione di server e autenticazione

Nella configurazione puoi impostare nome della rete/server, indirizzo, porta, nickname e parametri di connessione. Sono supportate connessioni TLS/SSL e autenticazione SASL. I canali da raggiungere dopo la connessione possono essere configurati e modificati. È inoltre possibile riordinare manualmente i server/network nell'interfaccia.

Le password e le credenziali sono dati sensibili: non condividerle negli screenshot o nei report di bug.

## 3. Interfaccia principale

Il drawer laterale raccoglie server, canali e conversazioni private. La barra superiore consente di passare rapidamente tra le conversazioni aperte. Le schede e il drawer indicano i messaggi non letti; PVT e menzioni hanno un'unica finestra di avviso interna. **Utenti monitorati** è disponibile nella parte superiore del drawer; **Impostazioni** rimane in fondo al menu `…`.

![drawer/menu](../images/01_drawer_menu.jpg)

## 4. Canali IRC

Una volta entrato in un canale puoi leggere e inviare messaggi, usare autocomplete per nickname/canali/comandi, formattazione e colori mIRC e consultare la cronologia conservata dall'app. Le normali operazioni IRC continuano a rispettare permessi e risposte del server.

![chat canale](../images/02_chat_canale.jpg)

### Swipe sul nickname e sul corpo del messaggio
In **Impostazioni → Interfaccia → Interazioni nella chat** puoi configurare separatamente
otto gesti: a destra e a sinistra sul nickname e sul corpo del messaggio,
sia nei canali sia nei PVT. Nelle nuove installazioni lo swipe a destra sul nickname
apre **Rispondi** quando il messaggio lo supporta; a sinistra apre il PVT nei canali
e WHOIS nei privati. Sul corpo del messaggio tutti e quattro i gesti sono disattivati
per impostazione predefinita, così puoi scorrere tra le schede.
Tra le alternative ci sono l'inserimento o la copia del nickname, le informazioni utente,
Ignora e Monitora (queste ultime aprono le rispettive finestre).
Il tocco breve e la pressione prolungata mantengono il comportamento già configurato.
Le vecchie preferenze esplicite vengono migrate; una risposta non disponibile non
esegue automaticamente un'altra azione.

La schermata delle reti indica separatamente il numero di canali e di PVT aperti.

## 5. Conversazioni private (PVT)

### Eventi di presenza nel privato

Nelle conversazioni PVT già aperte, TIARCA registra il `QUIT` dell'interlocutore e
mostra anche l'eventuale motivo restituito dal server (per esempio
`nickname è uscito (Ping timeout)`). Quando la rete supporta `MONITOR`, TIARCA
può registrare un avviso generico di uscita anche senza un canale condiviso,
**solo se sono rimasti slot liberi** dopo il monitoraggio degli utenti configurati
manualmente. Se il limite è pieno, non modifica né sostituisce gli utenti monitorati.
Non vengono creati PVT automatici né avvisi di uscita dovuti alla disconnessione
del nostro client. Un `QUIT` con motivo prevale sull'evento MONITOR generico.

La preferenza **Impostazioni → Interfaccia → Mostra uscite degli interlocutori nei PVT**
è attiva per impostazione predefinita ed è indipendente da **Nascondi JOIN/PART**
nei canali. Il cambio preferenza si applica alla cronologia visualizzata nel PVT
e viene conservato insieme alle altre preferenze nel backup.

I PVT sono conversazioni dirette con un nickname. La toolbar espone le azioni rapide **Invia**, **ACCEPT +/-** quando il proprio `+g` è attivo, **Ignora** e **Chiudi conversazione**, oltre al menu `…`; le icone restano ad alto contrasto anche con aspetto chiaro. Quando sei in caller-ID mode `+g` e apri volontariamente un PVT, TIARCA gestisce automaticamente `ACCEPT +nickname`, permettendo all'interlocutore di rispondere senza un passaggio manuale aggiuntivo.

![PVT](../images/03_chat_privata_pvt.jpg)

## 6. WHOIS e WHOWAS

WHOIS mostra le informazioni fornite dal server su un utente e offre azioni dirette. TIARCA presenta inoltre WHOWAS in forma strutturata invece di lasciare le informazioni soltanto nel log grezzo del server. I dati disponibili dipendono dal demone IRC e dai servizi della rete.

![WHOIS](../images/04_whois.jpg)

## 7. Modalità utente

TIARCA dispone di un editor delle modalità utente. I mode vengono interpretati in base alle capacità e alla famiglia del server quando possibile; l'app conosce profili per implementazioni IRC diffuse e protegge le modalità che devono essere gestite dal server o dai services. Tra i mode supportati dall'interfaccia rientra caller-ID `+g` quando disponibile sulla rete.

![modalità utente](../images/06_modalita_utente.jpg)

## 8. Modalità canale

L'editor dei channel mode mostra stato e descrizione delle modalità disponibili. TIARCA evita di trattare tutti i server come identici: parametri e semantica possono variare tra implementazioni IRC. L'effettiva possibilità di modificare un mode dipende comunque dai privilegi concessi dal server nel canale.

![modalità canale](../images/07_modalita_canale.jpg)

## 9. Ban ed eccezioni

La moderazione include una gestione unificata delle liste di ban e delle eccezioni di canale. Puoi consultare le maschere restituite dal server e, quando disponi dei privilegi necessari, modificarle dall'interfaccia. Le regole effettive restano quelle della rete IRC a cui sei connesso.

![ban/eccezioni](../images/08_ban_eccezioni.jpg)

## 10. MONITOR e utenti monitorati

TIARCA supporta il comando IRC `MONITOR` sulle reti che lo implementano. La schermata **Utenti monitorati** permette di gestire l'elenco e visualizzare lo stato conosciuto dei nickname monitorati. Lo stato viene mantenuto in modo persistente dall'app dove previsto.

![utenti monitorati](../images/05_utenti_monitorati.jpg)

## 11. Caller-ID +g e ACCEPT

Sulle reti compatibili, `+g` limita chi può inviarti messaggi privati. TIARCA gestisce il numeric 718 e offre l'azione ACCEPT per autorizzare un utente. Dalla 0.9.2, se sei effettivamente in `+g` e sei tu ad avviare il PVT, l'utente viene aggiunto automaticamente alla accept list. Se `+g` non è attivo, l'apertura del PVT non aggiunge inutilmente il nickname alla lista.

Le richieste +g possono apparire anche nella coda dei banner in-app per i PVT: **ACCETTA** invia il comando e la risposta del server resta nella scheda SERVER. Chiudere il banner non accetta la richiesta.

La sintassi manuale prevista è normalmente `/accept +nickname` per aggiungere e `/accept -nickname` per rimuovere; la disponibilità concreta dipende dall'IRCd.

## 12. Ricerca, cronologia e menzioni

La ricerca individua messaggi nella cronologia e consente di raggiungere il risultato nel suo contesto temporale. Attiva **Cerca anche negli eventi IRC** per includere mode (anche i destinatari di voice e ban), JOIN, PART, QUIT, KICK, cambi di nickname e topic, se salvati. Il limite di 5000 elementi vale per l'insieme selezionato; gli eventi di presenza normalmente nascosti sono visibili temporaneamente nel contesto del risultato, fino al ritorno ai messaggi più recenti. Nei canali, **Menzioni** apre la ricerca con il nickname corrente già compilato. PVT e menzioni provenienti dalle altre conversazioni compaiono in una finestra compatta: tocca **Apri** o il testo per raggiungere il messaggio e farlo lampeggiare; chiudi con **X** o con uno swipe a sinistra/destra. Le schede e il drawer continuano a mostrare i messaggi non letti.

In **Impostazioni → Notifiche** è possibile scegliere separatamente gli avvisi in-app per **messaggi privati (PVT)** e **menzioni nei canali**. Entrambi sono attivi per impostazione predefinita, anche ripristinando un backup precedente. È possibile disattivarne uno o entrambi; le notifiche Android in background conservano le proprie regole.

![ricerca messaggi](../images/09_ricerca_messaggi.jpg)

## 13. Ignore

La lista Ignore consente di filtrare utenti indesiderati. Nei PVT l'azione **Ignora** è direttamente accessibile dalla toolbar; le stesse funzioni sono integrate anche nelle informazioni utente dove appropriato.

## 14. File, immagini, audio e video

TIARCA può condividere contenuti multimediali e file tramite link temporanei. Nei PVT l'azione **Invia** è disponibile direttamente nella barra superiore. Prima di condividere materiale, considera che il link risultante viene inviato attraverso IRC e può quindi essere visto dai destinatari della conversazione.

## 15. Comandi IRC e comandi rapidi

Oltre all'invio di comandi IRC standard, TIARCA gestisce direttamente numerosi comandi nativi: `/whowas`, `/accept`, `/invite`, `/ison`, `/userhost`, `/motd`, `/version`, `/time`, `/admin`, `/info`, `/lusers`, `/links`, `/stats`, `/knock`, `/list`, `/names` e `/who`.

I **Comandi rapidi** sono scorciatoie configurabili che trasformano parole di attivazione in azioni/ricerche. La configurazione include comandi come `!yt`, `!wiki`, `!calc`, `!movie`, `!ora` e `!dizionario`; possono essere personalizzati nelle impostazioni.

Nelle build di sviluppo, `!dice` lancia un dado da 6 lati, `!dice 20` un dado da 20 lati (da 2 a 2147483647 lati), e `!moneta` lancia una moneta. I risultati sono azioni IRC locali, inviate alla conversazione corrente a nome del proprio nickname. I comandi si possono disattivare individualmente.

![comandi rapidi](../images/14_comandi_rapidi.jpg)

## 16. Aspetto, temi, preset e formato dei messaggi

TIARCA distingue il **Tema**, che fornisce la base chiara/scura e le risorse cromatiche, dal **Preset grafico**, che applica una configurazione completa dell'aspetto della chat. I preset integrati sono **Grafico chiaro**, **Grafico scuro**, **IRC chiaro**, **IRC scuro**, **Terminale** e **Daltonismo**; quando modifichi manualmente una preferenza gestita dal preset, lo stato diventa **Personalizzato**.

In **Impostazioni → Interfaccia** puoi personalizzare colori, font e dimensione del testo, scegliere se usare lo stesso font in tutta l'app, avatar, timestamp, monocromia di bot/eventi, autocorrezione, campo di scrittura, barra superiore e formato dei messaggi. La **lingua dell'app resta separata** e non viene inclusa nei preset. La posizione dell’orario a sinistra o a destra si applica anche alla scheda Server.

**Formato del messaggio** usa un'anteprima WYSIWYG e un editor avanzato a chip: **Tempo**, **Rientro**, **Mittente**, **Messaggio** e **Prefisso** possono essere selezionati e formattati direttamente. Il Rientro resta il punto di ancoraggio del testo quando una riga va a capo. Il timestamp può stare a sinistra o a destra; a sinistra la larghezza viene gestita automaticamente e non esiste più un'opzione utente separata “Larghezza fissa”.

Il comando **Salva preset** crea un file `.ircpreset` portabile. Il formato corrente è versionato (schema v5) e può includere tema/palette, font anche incorporati, dimensioni, avatar, monocromia, formati messaggio, timestamp, preferenze dell'interfaccia e asset aggiuntivi. Restano importabili anche i precedenti `.irctheme` e i preset delle versioni precedenti vengono migrati in modo deterministico.

I preset importati vengono conservati come preset utente, applicati immediatamente e possono essere rinominati o eliminati. Un file `.ircpreset` può inoltre essere aperto direttamente dal file manager Android scegliendo TIARCA.

La sezione **Sfondo** consente di usare un colore oppure un'immagine. Per le immagini è disponibile un editor WYSIWYG con trascinamento, pinch-to-zoom e opacità 0–100%; l'immagine viene copiata nello storage privato dell'app e, quando salvi un preset, può essere incorporata come asset così da rendere lo sfondo realmente portabile.

![impostazioni interfaccia](../images/10_impostazioni_interfaccia.jpg)
![personalizzazione colori](../images/13_personalizzazione_colori.jpg)
![formato messaggi](../images/11_formato_messaggi.jpg)

## 17. Aggiornamenti

Il controllo aggiornamenti integrato è opt-in e può verificare periodicamente la presenza di nuove release ufficiali. Nella schermata **Informazioni su TIARCA** puoi avviare manualmente **Cerca aggiornamenti**, abilitare o disabilitare il controllo automatico e vedere data e ora dell'ultimo controllo riuscito.

L'installazione è assistita, mentre gli APK ufficiali restano pubblicati su GitHub Releases. Verifica sempre che il download provenga dal repository TIARCA.

## 18. Backup e trasferimento dispositivo

TIARCA supporta il backup Android cifrato/trasferimento dispositivo mantenendolo distinto dal backup manuale dell'app. La disponibilità concreta delle funzioni Android può dipendere dalla versione del sistema e dalla configurazione del dispositivo.

## 19. Compatibilità IRC

IRC non è un unico server software: network differenti possono usare InspIRCd, UnrealIRCd, Solanum, Ergo, IRCnet o altre implementazioni. TIARCA cerca di interpretare modalità e numerics in modo compatibile e strutturato, ma una funzione server-side può essere disponibile soltanto se la rete la implementa.

## 20. Risoluzione dei problemi

**Non riesco a connettermi:** controlla host, porta, TLS, nickname e credenziali SASL.  
**Un mode non può essere modificato:** potresti non avere i privilegi necessari oppure il mode può essere gestito dal server/services.  
**MONITOR non funziona:** verifica che il network supporti IRC MONITOR.  
**Un comando restituisce errore:** disponibilità e sintassi possono variare in base al server.  
**Non ricevo aggiornamenti:** controlla che il controllo aggiornamenti sia abilitato e che il dispositivo possa raggiungere GitHub.  
**Devo segnalare un bug:** indica versione TIARCA, versione Android, server IRC/implementazione se nota e i passaggi per riprodurlo; rimuovi password, token, IP/host personali e altri dati sensibili.

### Diagnostica avanzata

Per i report difficili da riprodurre esiste una modalità diagnostica nascosta: tocca sette volte **Informazioni su TIARCA** per mostrare i controlli di debug. Il log è separato da Logcat, è disattivato finché non viene abilitato e applica sanitizzazione/pseudonimizzazione prima della condivisione. Usa comunque sempre prudenza e controlla il file prima di pubblicarlo in una issue.

Da Android 11, mentre il log diagnostico è abilitato, TIARCA recupera anche le terminazioni recenti conservate dal sistema (processo principale e sandbox Lua), con orario, causa, segnale/stato, importanza e ultimo campione di memoria. Lo storico Android può essere incompleto e un SIGKILL non identifica necessariamente chi lo ha inviato. Non vengono inclusi trace o descrizioni libere del produttore. Nelle impostazioni di riconnessione trovi inoltre lo stato dell’esenzione dalle ottimizzazioni batteria e un collegamento alle impostazioni Android; l’esenzione non garantisce il riavvio su tutti i dispositivi.

## 21. Privacy e sicurezza

IRC non va considerato automaticamente privato o cifrato end-to-end. TLS protegge il collegamento tra client e server quando utilizzato, ma non trasforma IRC in un sistema E2EE. Non pubblicare password, token SASL o informazioni personali nei canali, negli screenshot o nelle issue GitHub.

## 22. Licenza e progetto originale

TIARCA deriva da Revolution IRC di MrARM/MCMrARM e ne continua lo sviluppo come progetto indipendente. Il codice è distribuito secondo GNU GPLv3 e conserva le attribuzioni applicabili al progetto originale e alle dipendenze.
