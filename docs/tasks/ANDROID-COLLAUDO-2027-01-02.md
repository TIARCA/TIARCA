# Collaudo Android unico — anomalie del 2 gennaio 2027

Usare una sola Candidate firmata, Standard e F-Droid sullo stesso dispositivo
di prova, con la stessa chiave di firma prevista per l'upgrade. Non cancellare
i dati dell'installazione esistente. Per i casi di reinstallazione usare una
seconda installazione di prova e dati sintetici. Registrare SHA-256 APK,
versione Android, variante, azione, risultato e log sanitizzato; non allegare
backup personali, credenziali, chiavi o contenuti delle chat.

## 1. Avvio e catalogo IRC

1. Installare la Candidate sopra la build precedente e avviare l'app.
2. Aprire/configurare profili IRC catalogati e verificare la configurazione
   dell'identità. Ripetere per entrambi i flavor.
3. Atteso: nessun crash `Unable to load IRC network catalog`; le reti note
   conservano namespace distinti e un profilo non catalogato non viene
   associato automaticamente a un'altra rete. Nei log non compare
   `IrcNetworkCatalog$Catalog` come classe non istanziabile.

## 2. Backup e ripristino selettivo

Con dati sintetici annotare prima e dopo UUID server, UUID archivio IEv2,
conteggio/identificativi dei messaggi e owner PVT. Eseguire ogni caso come
ripristino su installazione esistente e su installazione di prova nuova.

| Selezione archivio | Esito previsto | Motivo |
| --- | --- | --- |
| Solo archivio identità | Consentita se l'import è valido e non lascia owner PVT locali senza identità | La categoria non dipende da server o cronologie; un conflitto di owner è rifiutato prima della pubblicazione |
| Solo cronologie private | Rifiutata/non selezionabile | PVT richiede Server IRC e Archivio identità per UUID server e owner IEv2 |
| Archivio identità + PVT, senza Server IRC | Rifiutata/non selezionabile | Manca la categoria padre Server IRC richiesta dalle cronologie |
| Server IRC + Archivio identità + PVT | Consentita con payload e UUID compatibili | Le dipendenze sono complete; ogni owner PVT deve appartenere all'archivio importato |
| Backup completo | Consentita | Tutte le categorie e dipendenze sono presenti |
| Archivio assente o categoria non selezionata | Non è una cancellazione | I dati locali fuori selezione devono restare invariati |

Per installazione esistente, ripristinare separatamente archivio soltanto,
combinazione completa PVT e backup completo: verificare merge previsto,
UUID invariati, owner validi, messaggi deduplicati e dati non selezionati
preservati. Ripetere lo stesso restore e verificare che non duplichi né perda
messaggi. Provare un archivio UUID/owner incompatibile con PVT locale non
selezionato: atteso rifiuto prima delle modifiche, senza rimappatura.

Su installazione nuova, ripristinare i casi validi: non devono apparire server
o owner fabbricati; gli UUID inclusi e gli owner importati devono corrispondere
alla sorgente. Verificare che un restore interrotto recuperi lo snapshot e che
un errore non venga presentato come successo.

## 3. Certificati client

1. Annotare prima del restore nome server, fingerprint del certificato
   configurato e se la chiave è importata o protetta. Non raccogliere o
   esportare la chiave privata.
2. Sulla stessa installazione, ripristinare profili con chiavi Keystore ancora
   presenti e certificati importati validi. Atteso: compare solo il messaggio
   di restore riuscito; nessun avviso certificati. Verificare che fingerprint,
   alias e configurazione non cambino. Verificare la presentazione TLS e, per
   SASL EXTERNAL, il numerico IRC `903` (autenticazione SASL completata); una
   semplice connessione IRC non prova l'esito EXTERNAL.
3. Su installazione nuova o altro dispositivo, ripristinare lo stesso backup.
   Atteso: i dati risultano ripristinati; l'avviso nomina soltanto ciascun
   server che usa una chiave protetta assente e riporta “chiave privata
   protetta non presente”. I certificati importati validi restano utilizzabili.
   Nessuna chiave protetta viene esportata o rigenerata.
4. Includere nel backup un profilo con certificato disabilitato e alias
   obsoleto e lasciare sul dispositivo un profilo locale estraneo al backup con
   chiave mancante. Atteso: nessun avviso per entrambi.
5. Usare fixture di test locali per certificato assente, certificato non
   leggibile, certificato scaduto, chiave importata malformata, chiave presente
   ma non corrispondente e Keystore non disponibile. Atteso: ogni server è
   nominato con la causa specifica; più profili possono produrre cause diverse.
   Questi casi non devono alterare credenziali o comportamento TLS/SASL.
6. Ripetere restore selettivo e completo. Atteso: si diagnosticano solo i
   profili server effettivamente inclusi in quel restore; un restore ripetuto
   conserva alias e fingerprint e non aggiunge o rimuove avvisi per profili
   esclusi.

## 4. Cartella DCC

1. Selezionare una cartella tramite il picker documenti Android e verificare
   i soli grant read/write/persistable restituiti dal picker.
2. Riavviare l'app e controllare che URI e scelta siano persistenti e che un
   download di prova scriva nella cartella scelta.
3. Revocare il grant o rendere indisponibile la cartella, quindi riavviare.
   Atteso: log `writable=false`, errore esplicito e nessun dato scritto in una
   destinazione diversa senza consenso. Riselezionare una cartella per
   ripristinare il flusso. Non concedere permessi Android più ampi.

## 5. Regressioni integrate

Con due reti di prova e peer sintetici verificare isolamento IEv2, ricerca
archivio, merge identità, owner/routing PVT, apertura schede, local echo e
assenza duplicati durante WHOIS concorrenti. Verificare backup/restore e
riavvio, AutoMod e Lua con consenso, e che le differenze Standard/F-Droid
restino quelle previste. Conservare output del gate CI e gli hash APK; la
riproducibilità va confrontata sullo SHA esatto del branch.

## Esiti della sessione

Commit correttivo `550a2dd3`; checkpoint lifecycle `99a40b10`. CI Standard e
F-Droid, audit sorgente/repository e riproducibilità sono PASS sul commit
`99a40b10148e2747279f1c808fa49193c52361e5` (run `53300012577`,
`53300012521`, `53300012561`, `53300012520`). La Candidate ufficiale
debuggable Standard/F-Droid è PASS (run `53301156264`, artifact `18466384172`).
Il report R8 locale prima del fix rimuoveva i modelli Gson; dopo il fix il
controllo passa per entrambi i flavor.

**In attesa di Android:** avvio IRC/catalogo in release, tutte le combinazioni
di restore su stessa installazione e nuova installazione, continuità owner e
UUID, warning certificati, grant URI DCC e regressioni PVT/AutoMod/Lua. Non
marcare IE-04, BACKUP-02, PVT-01 o PVT-02 come completati sulla base di questi
risultati automatici.
