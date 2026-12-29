# PVT-02 — Prevenzione dei PVT duplicati per identità verificata

## Stato e conclusione tecnica

PVT-02 è stato riattivato in modo esclusivo sul branch
`feature/identity-engine-complete`. PVT-01 resta `BLOCKED` in attesa della
verifica Android congiunta. L’analisi ha individuato un caso nel percorso
WHOIS positivo: una prova storica comune non bastava a riusare la scheda se il
candidato risultava ancora online. È stata aggiunta una verifica dello scope
live del candidato prima della pubblicazione, con ricontrollo del token di
sessione.

`PrivateOpenCheck` conserva soltanto la chiave di un tentativo e lo rende
obsoleto al cambiare di sessione, osservazione, generazione, revisione o
candidati. `ServerConnectionInfo.beginPrivateOpen` trattiene dal modello delle
schede il target nuovo mentre la riconciliazione è pendente. Il difetto
concreto era nel risultato positivo del WHOIS del candidato: veniva trattato
solo come «ancora online», senza controllare se le prove fresche lo
identificassero come lo stesso owner del target. Per account condivisi fra più
sessioni, il target poteva quindi essere pubblicato come seconda scheda pur
avendo uno scope storico reciprocamente autorizzato. Ora il WHOIS positivo
cattura e ricontrolla lo scope del candidato sul worker; il merge è consentito
solo se l’owner coincide e il token della sessione resta quello osservato.
Nickname riutilizzati con identità diversa, timeout, scope incompleti o token
cambiati restano separati. L’alias verificato per un candidato online resta
attivo sui messaggi successivi della stessa sessione e viene rimosso quando la
sessione del nickname cambia. Messaggi e local echo diretti a quell’alias
riusano la scheda canonica senza avviare un nuovo tentativo o aggiungere una
scheda transitoria. L’apertura da
menu/`/msg`, PVT ricevuti e local echo entrano nel medesimo percorso di
riconciliazione e le callback di visibilità attendono la conclusione. La
riconciliazione confronta gli scope storici reciprocamente autorizzati e manda
WHOIS sui nickname candidati; un errore o un risultato tardivo non basta da
solo a fondere conversazioni. Il controllo è protetto da epoch del trasporto,
generazione/revisione dell’archivio e token della sessione osservata.

La riapertura di una conversazione archiviata offline conserva la proiezione
dello storico senza inventare una nuova osservazione. Il cambio nickname della
stessa sessione mantiene l’alias visibile; un nickname riutilizzato riceve una
nuova osservazione e non eredita automaticamente il precedente alias. Gli
scope account e identità possono avere owner diversi: l’equivalenza è ammessa
solo quando gli owner sono reciprocamente visibili nell’archivio. Scope
`session/`, assenti o non concordi restano separati.

I commit `bdcc3276` e `7f3a701e` introducono rispettivamente la riconciliazione
per local echo/duplicati e il nuovo tentativo quando cambiano le prove. Il
commit `6b60a0fd` aggiunge la pubblicazione visibile dopo il routing, mantenuta
qui come requisito PVT-01. Nessuna modifica di PVT-02 rimuove o altera tale
percorso.

## Verifiche automatiche

- `PrivateOpenCheckTest`: una verifica riusata è valida solo finché sessione,
  osservazione, generazione, revisione e candidati restano identici.
- `PrivateOpenIdentityTest`: autorizzazione reciproca per owner storici,
  rifiuto di owner non correlati o temporanei, e owner account/identità non
  coincidenti accettati solo con collegamento reciproco nell’archivio.
- `PrivateConversationMergeTest`: un alias online verificato resta valido solo
  per lo stesso token di sessione; un token diverso o assente non mantiene
  l’alias.
- Il controllo positivo WHOIS confronta lo scope verificato corrente del
  candidato con quello del target e ricontrolla il token della sessione prima
  di rinominare la scheda; account e nickname da soli non autorizzano il merge.
- Test PVT-01 pertinenti: `PrivateConversationVisibilityTest`,
  `PrivateConversationLocalEchoTest`, `PrivateHistoryRouterTest` e
  `PrivateConversationReconnectReconcilerTest`.

I test Android e la compilazione locale non hanno raggiunto la compilazione:
il resolver non ha potuto raggiungere `dl.google.com` per JUnit, Robolectric,
AndroidX Test e dipendenze AndroidX. `tools/diagnose_failure.py` ha classificato
il log come blocco Java/Gradle con errore di risoluzione DNS; il tool indica
certezza non determinabile sulla causa di rete. Non è stato ripetuto
provisioning. Sul commit applicativo `1ff81eed68ae1356f9f27a502994282865453d4e`
sono PASS la CI Standard/F-Droid (`52630720936`), il repository audit
(`52630720675`) e il controllo riproducibilità (`52630720655`). La CI ha
compilato, eseguito i test unitari e costruito/verificato gli APK release per
entrambi i flavor, includendo i test PVT-01 e PVT-02. I test automatici non
sostituiscono WHOIS concorrenti e visibilità transitoria osservati su Android;
il gate va ripetuto sul commit finale che aggiorna il registro.

## Collaudo manuale congiunto PVT-01/PVT-02

Eseguire tutti i punti una sola volta con una Candidate firmata futura,
costruita dallo SHA finale pubblicato. La Candidate non è stata avviata.
Usare una rete/server di test controllato e account di prova separati; non
registrare contenuto di conversazioni personali.

1. Collegarsi, aprire un canale e creare un PVT nuovo dal menu contestuale.
   Ripetere l’apertura dello stesso nickname e poi usare `/msg` verso lo stesso
   target. Deve esserci una sola scheda; invio, local echo, ricezione e storico
   devono restare nella stessa conversazione. Questo copre PVT-01.
2. Con un’identità IRC di prova verificata, cambiare nickname e aprire il PVT
   dal menu e con `/msg`. Verificare che lo storico e gli identificativi dei
   messaggi restino gli stessi e che il nuovo nickname riusi la scheda prima
   di diventare visibile. Osservare la lista durante WHOIS, non solo al termine.
3. Tenere un WHOIS in corso e inviare/ricevere messaggi, compreso un `/msg` con
   local echo. Verificare che la scheda candidata non compaia temporaneamente
   come duplicato e che il messaggio venga mostrato una sola volta nella scheda
   canonica dopo la riconciliazione.
4. Avviare due aperture quasi simultanee della medesima conversazione, una dal
   menu contestuale e una con `/msg`; ripetere con risposte WHOIS ritardate e
   nickname precedenti disponibili come candidati. Verificare durante e dopo
   la corsa il numero di schede, l’associazione dei messaggi e la selezione.
5. Disconnettere, riaprire conversazioni archiviate offline e verificare lo
   storico. Riconnettere e ripetere apertura/ricezione; controllare che le
   schede visibili siano coerenti prima e dopo la riconciliazione.
6. Riutilizzare un nickname con un’identità IRC distinta. Provare anche un
   account registrato diverso dall’identità archivistica. Le identità distinte
   devono restare separate. Con prove assenti, ambigue, obsolete o
   contraddittorie, non deve avvenire alcuna fusione.

Annotare SHA e versione dell’APK, dispositivo/API, configurazione del server,
passaggi, numero di schede prima/durante/dopo e risultato per ogni punto. La
chiusura PVT-02 richiede questa osservazione Android congiunta; fino ad allora
il lifecycle registra il task come `BLOCKED` e PVT-01 resta `BLOCKED`.
