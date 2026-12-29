# PVT-01 — Visibilità e apertura delle conversazioni private

## Stato e perimetro

Incarico riattivato con autorizzazione esplicita sul branch
`feature/identity-engine-complete`. La causa nel percorso del codice è stata
individuata e la correzione è implementata. La segnalazione del 27 dicembre non
contiene nel registro i passaggi completi di riproduzione; non è stata quindi
riprodotta su un dispositivo Android. Il test locale e la build dipendono da
artefatti JitPack che in Snapshot Lab hanno risposto HTTP 403. La verifica
manuale e il gate CI sul commit finale restano necessari.

## Analisi del percorso

- **Apertura da UI o link/intent:** `MainActivity.handleIntent` aggiunge una
  conversazione privata locale prima di aprirla. Le azioni che usano
  `registerPrivateConversation` eseguono WHOIS quando serve, quindi registrano
  il target tramite `joinChannels`; la UI seleziona la scheda dal callback
  dell’elenco.
- **Conversazione già aperta e cambio scheda:** `ChatPagerAdapter` ricava le
  pagine dall’elenco di `ServerConnectionInfo`. `ChatFragment` seleziona il
  nome esatto, conserva gli ID delle pagine esistenti e riallinea il composer
  alla pagina effettivamente centrata. La riconciliazione usa alias espliciti
  verificati, non una differenza arbitraria tra elenchi.
- **Invio con `/msg`:** l’alias genera un `PRIVMSG` verso il destinatario.
  `IRCConnection` produce prima il local echo; il relativo handler scrive il
  messaggio nella `ChannelData` privata. Prima della correzione quel percorso
  non aggiungeva il nuovo destinatario all’elenco delle schede.
- **Messaggio privato ricevuto:** `ServiceMessageCommandHandler` delega il
  `PRIVMSG` alla pipeline chat/storage e prova l’apertura identitaria se ci sono
  candidati storici. Anche quando il messaggio veniva memorizzato correttamente,
  un destinatario nuovo non veniva aggiunto all’elenco delle schede.
- **Riconciliazione e privacy:** `1071f637` ha aggiunto apertura differita e
  confronto fra scope privati verificati. `bdcc3276` ha esteso il controllo ai
  local echo e ai duplicati, con conferma WHOIS dello stato online/offline.
  Questi controlli richiedono identità archiviate compatibili; nickname uguale
  da solo non autorizza fusioni. Il percorso corrente conserva gli ID dello
  storico mentre cambia solo il target visibile.
- **Offline e riconnessione:** le schede archiviate vengono mantenute nel
  modello di connessione; dopo la riconnessione WHOIS e router aggiornano gli
  scope e riaprono le viste offline. Non è stato eseguito un ciclo IRC reale
  offline/online in questa sessione.

## Causa e correzione

**Causa individuata nel codice:** la scrittura di un PVT in `ChannelData` e la
pubblicazione del destinatario nell’elenco delle conversazioni sono operazioni
distinte. Il local echo e il messaggio ricevuto completavano la prima, ma per un
nuovo destinatario non eseguivano la seconda. Il difetto è quindi nel passaggio
fra storage/routing e stato visibile delle schede; non è stato attribuito a
Identity Engine.

`ServerConnectionInfo.ensurePrivateConversationVisible` aggiunge il PVT
all’elenco. Quando è già pendente un controllo di identità, accoda l’aggiunta
alla sua conclusione: se il controllo consolida una scheda verificata, il
target risultante resta quello riconciliato; altrimenti viene resa accessibile
la conversazione appena ricevuta o inviata. `ServiceMessageCommandHandler` usa
il percorso per i PVT ricevuti e il listener del local echo lo usa per `/msg`.
La funzione resta idempotente tramite `addStoredConversation` e non cambia
l’associazione dello storico.

## Verifiche

- Test di regressione aggiunto: `PrivateConversationVisibilityTest`, che
  verifica che un PVT instradato diventi una scheda apribile.
- Test esistenti pertinenti individuati: `PrivateConversationMergeTest`,
  `PrivateOpenCheckTest`, `PrivateOpenIdentityTest`,
  `PrivateHistoryRouterTest`, `PrivateQueryListUpdateTest` e
  `PrivateConversationLocalEchoTest`.
- Il test locale prima della correzione non è arrivato alla compilazione:
  JUnit/Robolectric mancavano dalla cache e il processo Java usava un proxy
  irraggiungibile. Dopo aver individuato `proxy:8080` e il truststore di sistema,
  la risoluzione è proseguita ma JitPack ha restituito HTTP 403 per le
  dipendenze `chatlib-android-core`, `arscwriter` e `thememonkey`. **Test e
  compilazione locali: NON VERIFICATI.**
- La diagnostica compatta è stata eseguita sul log locale del gate; ha restituito
  `no-error-detected` e nessuna causa, anche se il log originale mostra tre
  HTTP 403 JitPack. Questo è un limite osservato del classificatore per questo
  errore Gradle. La causa del blocco è stata classificata dal log originale,
  non dall’esito sintetico.
- Sul commit applicativo `6b60a0fd7ee771c957f92b85606c4ed3bdc7873a`, CI run
  [52623926043](https://github.com/TIARCA/TIARCA/actions/runs/52623926043) ha
  superato unit test e build release Standard/F-Droid, verifica degli APK e
  advisory; include `PrivateConversationVisibilityTest`. La CI esatta è PASS.
  Repository audit [52623925818](https://github.com/TIARCA/TIARCA/actions/runs/52623925818)
  e classificazione riproducibilità
  [52623925852](https://github.com/TIARCA/TIARCA/actions/runs/52623925852)
  sono PASS. L’audit riporta soltanto deprecazioni `Locale` già presenti in
  `ChatUIDataLocaleTest`.
- Workflow benchmark separato `TIARCA AutoMod benchmark v2`, run 52623916800:
  il job `benchmark (minute)` è FALLITO allo step “Boot disposable emulator and
  run six scenarios”; altri job erano ancora in corso al controllo. Il log
  remoto non era scaricabile (HTTP 403), quindi causa e rilevanza per PVT sono
  **NON VERIFICATE**. Non è stato usato come gate funzionale PVT.
- La PR preesistente #346 era verde su `01f5ad43`, che non includeva questa
  correzione; solo i run sopra sono prove successive al commit PVT-01.
- **Verifica manuale Android: NON VERIFICATA.**

## Procedura manuale Android

Per il collaudo congiunto di PVT-01 e PVT-02 su una sola Candidate firmata
futura, seguire la procedura consolidata in
[`PVT-02.md`](PVT-02.md). I passi qui sotto documentano l’origine del
controllo PVT-01 e non costituiscono una seconda Candidate o un gate separato.

Usare una build Standard del commit finale e un server di prova controllato,
con due account distinti. Annotare i nickname di prova, senza condividere
contenuto di chat reale.

1. Collegarsi e aprire prima un canale, poi avviare un PVT nuovo dal menu
   contestuale dell’utente. Verificare che compaia una sola scheda col nickname,
   che venga selezionata e che invio/ricezione appaiano nella stessa chat.
2. Tornare al canale e inviare `/msg <nick-di-prova> pvt01-locale-1`. Verificare
   che il local echo sia visibile subito, che la scheda privata compaia e che
   selezionandola mostri lo stesso messaggio e lo storico precedente.
3. Lasciare aperto un PVT esistente, ricevere un messaggio da un altro nickname
   di prova e controllare che la nuova conversazione sia visibile. Passare fra
   canale e PVT, poi riaprire ciascuna scheda: destinatario, selezione, composer
   e storico devono restare coerenti.
4. Chiudere e riaprire l’app mantenendo il server configurato. Verificare che i
   PVT archiviati siano accessibili offline e che lo storico sia leggibile.
   Riconnettersi, ricevere un altro messaggio e ricontrollare la scheda e lo
   storico dopo la riconciliazione.
5. Se disponibile un secondo account di prova, scambiare messaggi con due
   identità distinte e verificare che rimangano conversazioni separate anche
   con un nickname riutilizzato. Non usare il solo nickname come prova di
   identità comune.

Registrare versione APK, dispositivo/API, server, passi completati e risultato
per ciascun punto. La procedura non sostituisce la riproduzione del report
originale: se il difetto descritto il 27 dicembre segue altri passi, servono
quei passi per verificarne lo stesso scenario.

## Workflow e toolchain

Il context pack `identity` è stato consultato (23 file, 362.779 byte, zero
omissioni). Il preflight ha selezionato un diff esteso perché il branch
autorizzato include già il lavoro DEV-0–DEV-6 rispetto a `main`; il preflight
successivo alla modifica va letto sul diff locale effettivo. Il bootstrap
`checkout` e `check` è passato riusando `/workspace/tiarca-lab/activate 17`,
SDK, Gradle e cache già presenti. Provisioning non ripetuto e DEV-3.1 non
riaperto. L’unico problema concreto emerso è la configurazione Java del proxy
e il diniego JitPack; non è stata inferita alcuna quota risparmiata.
