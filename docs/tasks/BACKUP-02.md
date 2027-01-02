# BACKUP-02 — Prestazioni backup e ripristino

## Stato e perimetro

Incarico autorizzato sul branch `feature/identity-engine-complete`, PR #346. IE-05 viene sospeso conservandone checkpoint ed evidenze. BACKUP-02 non autorizza reset degli archivi, modifica del formato backup, Candidate, merge su `main`, versioni, tag o release. Dati personali del backup reale non devono entrare nel repository o negli artifact CI.

Analizzare e misurare il percorso completo di export/restore, dando priorità al restore. Il backup di riferimento comunicato dall’utente è 14,33 MB cifrato / 54,51 MB estratto; cronologie pubbliche 53,33 MB; IEv2 479 kB; PVT 287 kB; script 144 kB; 10 profili. Durata e causa reali non sono ancora verificate. In mancanza del backup privato, usare fixture sintetiche equivalenti.

## Baseline e diagnosi

Prima di modificare il codice preparare fixture riproducibili di 5, 50, 250 e 500 MB complessivi estratti, registrando messaggi, database e profili. Per scenari significativi eseguire almeno tre repliche confrontabili, coprendo installazione pulita, installazione con dati, sovrapposizione parziale, restore ripetuto, archivio cifrato/non cifrato e cronologie pubbliche selettive.

Misurare separatamente tutte le fasi dichiarate nell’incarico utente: apertura/cifratura/decompressione, validazione, staging, categorie, storici pubblici/PVT, deduplica, owner, transazioni/indici, pruning/manutenzione e riattivazione servizi. Contare query, transazioni, righe e messaggi (nuovi/duplicati), scritture, tempo, throughput, memoria e spazio temporaneo. Distinguere host/Robolectric da dispositivo Android.

## Stato operativo e risultati host

La baseline pre-modifica e il confronto post-modifica sono conservati in
[`backup02-benchmark/README.md`](backup02-benchmark/README.md) e nei TSV della
stessa cartella. Il test usa dieci profili/server e dieci database di chat; le
scale effettive sono 5.70, 52.40, 260.06 e 519.59 MB estratti.

La causa dimostrata nel restore diretto era una seconda validazione completa
dello stesso ZIP già aperto e validato dal chiamante. Il percorso UI aggiungeva
inoltre una validazione anticipata per gli archivi non cifrati, poi ripetuta
prima della scelta delle categorie. La UI ora determina la richiesta password
leggendo solo gli header; `availableCategories` continua a validare l'intero
archivio prima di mostrare le opzioni, e `restoreBackup` valida prima di
staging/applicazione. `restoreArchive` non ripete la scansione sullo stesso
handle. `verifyBackupFile` mantiene la propria validazione completa per gli
altri chiamanti.

Il recovery snapshot è ancora parte obbligatoria dell'atomicità e nelle prove
di restore ripetuto a 250 MiB ha richiesto circa 5.4–6.4 s sul runner host. Non
è stato bypassato né ridotto. La guardia di spazio ha rifiutato il partial
overlap a 500 MiB nel primo tentativo perché staging + dati locali + snapshot
non avevano il margine richiesto; il rifiuto avveniva prima dell'applicazione.
Le repliche 500 MiB di installazione pulita passano in entrambi i formati.

L'interfaccia resta su `AppExecutors.IO` e mostra le fasi reali di verifica,
staging, recovery e applicazione, inclusi Archivio identità, PVT e chat
pubbliche quando presenti. Non mostra percentuali simulate. Il merge SQLite
rimane atomico; non è stato aggiunto annullamento durante l'applicazione.

Queste misure sono esclusivamente Robolectric/JVM host. Il dataset enfatizza
chat pubbliche, coerente con il 97.8% del backup di riferimento, e non misura
connessioni IRC attive, PSS/nativa Android o l'intero payload IEv2/PVT/Lua.
BACKUP-01 continua a coprire i relativi criteri funzionali. Il benchmark Android
con il backup personale dell'utente resta obbligatorio per chiudere l'incarico.

## Gate locali e verifiche residue

Sul worktree di BACKUP-02 sono passati `:chatlib:test`, le suite complete
`testStandardDebugUnitTest` e `testFdroidDebugUnitTest`, e le build
`assembleStandardRelease` e `assembleFdroidRelease`: 2.294 test riportati,
zero failure/error e due skip del benchmark opt-in quando non è configurato.
Entrambi gli APK release sono stati verificati con `debuggable=false`. Sono
passati anche lint Standard/F-Droid, catalogo persistenza (208 elementi),
validazione lifecycle, test dei tool Python e audit delle traduzioni in tutte
le lingue supportate.

Gli inventari Maven Standard/F-Droid sono stati generati. L'interrogazione OSV
locale non è verificata perché il proxy ha rifiutato il tunnel HTTPS verso
`api.osv.dev` con 403; non è riportata come PASS. Gli audit sorgente/repository
sono stati eseguiti senza un archivio upstream Lua disponibile, quindi la
provenienza byte-per-byte del Lua vendorizzato resta NON VERIFICATA. La CI PR
sul commit pubblicato è ancora necessaria per chiudere questi gate remoti.

La procedura per il collaudo Android usa il backup reale privato, misura le
fasi riportate nel log `BACKUP`, verifica che l'interfaccia resti interattiva,
confronta messaggi/owner e ripete il restore. Il dispositivo reale, il file
personale e il relativo tempo non sono stati disponibili in questa sessione.
BACKUP-02 rimane IN_PROGRESS fino alla conferma del collaudo Android.

## Intervento correlato — FDROID-02

Sul branch `feature/identity-engine-complete` è stata corretta la conferma
SimosNap che mostrava `null` al posto del destinatario. Conferma e invio
condividono ora il destinatario normalizzato; i test di regressione coprono
PVT, canale e destinatario assente. Esiti e SHA sono registrati in
[`FDROID-02-simosnap-confirmation.md`](../maintenance/FDROID-02-simosnap-confirmation.md).
Questo è un intervento correlato, non l’acquisizione di FDROID-02 sul branch
feature: il registro lifecycle feature e lo stato `BACKUP-02 IN_PROGRESS`
restano invariati. L’estensione dei consensi F-Droid a feature è rinviata a un
intervento separato, come richiesto.

L’utente ha poi confermato 6/6 PASS del collaudo Android sulla Candidate
maintenance `0e063890ef389b3c95e53ff811c8955924fd8809` (run 53269594384),
inclusi destinatari e invii PVT/canale, blocco con consenso revocato e
ripristino con consenso riattivato. Questa evidenza chiude FDROID-02 soltanto
sul lifecycle maintenance e non modifica il lifecycle feature.

## Correzioni e garanzie

Ottimizzare soltanto colli di bottiglia misurati. Mantenere sicurezza SQLite, validazione, formato, cifratura, sette categorie, dipendenze, semantica di restore non distruttivo, server locali assenti, UUID e owner PVT, deduplica, compatibilità, AutoMod e Harvester. Non cambiare Identity Engine. Il restore non deve caricare interi archivi grandi in RAM.

Interfaccia fuori dal main thread, con fase/categoria e avanzamento reale. Cancellazione solo se consistente e sicura. Verificare semantica dei dati prima/dopo oltre ai conteggi.

## Criteri di accettazione

- Causa del rallentamento dimostrata con baseline e tempi per fase.
- Benchmark prima/dopo con risultati ripetibili alle quattro scale, confronto cifrato/non cifrato e scenari richiesti.
- Miglioramento misurabile, nessuna regressione significativa sugli archivi piccoli e scalabilità dei casi grandi.
- Restore ripetuto senza duplicazioni o perdita; semantica, UUID, owner, categorie omesse e dati locali invariati.
- Errori/interruzioni sicuri; UI responsiva con progresso effettivo.
- Test mirati, Standard/F-Droid, lint, audit e riproducibilità pertinenti PASS.
- Procedura Android reale predisposta e risultati automatici/host distinti; il task resta aperto fino al collaudo Android reale.

## Sessione correttiva Android — 2027-01-02

La richiesta del 2027-01-02 autorizza la correzione sul branch
`feature/identity-engine-complete`, la pubblicazione sul branch e l'avvio del
workflow ufficiale Candidate dopo i gate. Non autorizza modifiche a `main`,
versioni, tag/release, FDROID-04 o GitLab MR !48466.

Confronto con il build segnalato `0.9.10` /
`75ec68ea0064da3d3b094090ac5d4f4f4cffb76e`: a HEAD le sole differenze
applicative anteriori a questa sessione riguardavano Simosnap; il modello
Gson del catalogo identità non aveva regole R8 dedicate. La prima release
Standard ha confermato nel report R8 che shrinker rimuoveva costruttori e
campi di `IrcNetworkCatalog$Catalog` e `$Entry`, usati solo per riflessione
Gson. Il controllo `tools/verify_irc_network_catalog_release.py` rileva
questa condizione direttamente dai report R8 Standard/F-Droid.

La correzione aggiunge keep mirati ai due modelli e il controllo nel job CI
che assembla le due release. R8 resta attivo; non è stata cambiata la
configurazione globale `-dontoptimize` già presente prima della segnalazione.
Build e verifica statica dei report passano localmente per entrambi i flavor;
`verify_distribution_apk.py` passa con `debuggable=false`. La riproduzione
runtime su Android resta da eseguire sulla Candidate.

Sul commit `99a40b10148e2747279f1c808fa49193c52361e5` sono passati CI
`53300012577`, repository source audit `53300012521` e `53300012561`, e
riproducibilità `53300012520`. Il workflow Candidate `53301156264` è passato
con APK firmati Standard/F-Droid debuggable, verifier distribution PASS e
artifact `18466384172` caricato. Il download diretto dell'archivio artifact
dal runtime Cloud ha restituito HTTP 403; l'artifact resta disponibile dal
run GitHub Actions. Non è stato eseguito il collaudo Android reale.

La procedura unica per catalogo, restore selettivo, certificati, URI DCC,
IEv2/PVT, AutoMod/Lua e differenze Standard/F-Droid è
[`ANDROID-COLLAUDO-2027-01-02.md`](ANDROID-COLLAUDO-2027-01-02.md). L'analisi
del restore conferma dipendenza PVT da Server IRC e Archivio identità,
validazione preventiva di UUID/owner e recovery atomico; non sono rimosse
protezioni né rimappati owner. Le chiavi importate portabili restano nel
backup cifrato; le chiavi Android Keystore restano legate al dispositivo e
non vengono esportate. `writable=false` DCC misura `DocumentFile.canWrite()`
per l'URI persistita; senza grant picker e test dispositivo non distingue
revoca da provider/cartella non scrivibile. Non è stato aggiunto un permesso
più ampio.

IE-04 resta nello stato storico presente nel registry; PVT-01 e PVT-02
restano `BLOCKED` in attesa dell'osservazione Android. BACKUP-02 resta
`BLOCKED` finché non viene eseguito il collaudo Android unico; nessuna
verifica manuale richiesta dal collaudo è dichiarata completata in base ai
soli test host.

## Diagnostica certificati client — sessione correttiva

La causa del falso avviso era nel completamento UI: dopo ogni restore completo
venivano esaminati tutti i profili locali e bastava un alias Android Keystore
con chiave non caricabile. Il controllo non verificava se il profilo fosse
presente nel backup, se TLS e presentazione del certificato fossero abilitati,
se esistesse il certificato o se la chiave potesse firmare per quel certificato.
Perciò poteva avvisare per server locali estranei, impostazioni disabilitate e
alias obsoleti; al contrario, una chiave presente ma non corrispondente poteva
non produrre alcun avviso.

Il restore restituisce ora il solo insieme di profili deserializzati dal
payload selezionato. La diagnostica legge quei dati senza salvarli o mutarli,
ignora profili senza TLS o senza presentazione client attiva, verifica
certificato, validità temporale e corrispondenza con una firma locale di prova.
Per chiavi Keystore usa l'oggetto `PrivateKey` direttamente tramite JCA; non
chiama `getEncoded`, non esporta chiavi e non fa richieste di rete. I motivi
sono distinti per certificato assente/non valido/scaduto/non ancora valido,
chiave importata assente/non valida, alias protetto assente, Keystore
inaccessibile, chiave non corrispondente o non utilizzabile. SASL e TLS non
sono stati modificati.

La schermata mantiene il messaggio di restore riuscito da solo quando non ci
sono problemi. In presenza di problemi dichiara prima che i dati sono stati
ripristinati e poi nomina ogni server con la sua causa, senza raccomandare
automaticamente la rigenerazione. Le risorse sono tradotte in tutte le lingue
supportate. Le prove host includono stesso alias disponibile, alias assente,
configurazione disabilitata, profilo locale escluso, chiave portabile,
certificato assente, mismatch, Keystore non disponibile, risultati misti,
restore ripetuto e scope selettivo/completo.

Il collaudo Android resta obbligatorio per verificare i casi reali di chiavi
non esportabili e la presentazione del certificato originale in TLS; per
SASL EXTERNAL va osservato il numerico IRC `903`, non basta che la connessione
al server si apra. Non è stato lanciato un workflow Candidate.

## Prossimi passi

1. Pubblicare sul branch autorizzato e verificare CI e riproducibilità sullo SHA esatto.
2. Far collaudare su Android il backup reale di 14.33 MB cifrato, registrando le fasi senza contenuti o segreti.
3. Tenere BACKUP-02 aperto fino alla conferma Android e riportare separatamente i risultati dispositivo da quelli host/Robolectric.
