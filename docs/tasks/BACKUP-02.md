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

## Prossimi passi

1. Pubblicare sul branch autorizzato e verificare CI e riproducibilità sullo SHA esatto.
2. Far collaudare su Android il backup reale di 14.33 MB cifrato, registrando le fasi senza contenuti o segreti.
3. Tenere BACKUP-02 aperto fino alla conferma Android e riportare separatamente i risultati dispositivo da quelli host/Robolectric.
