# DEV-JDK-21 — Migrazione e validazione della CI su JDK 21

## Stato

Incarico acquisito sul branch `feature/identity-engine-complete`. La migrazione
locale è preparata; pubblicazione e gate CI completa sono ancora aperti. Non
dichiarare DONE finché Standard e tutti i gate obbligatori non risultano verdi
sullo SHA pubblicato.

## Baseline verificata

- SHA branch: `f47fe6f69dbb5c9d41c1b3b5a91a42580f680469`.
- CI #1789, evento `pull_request`, eseguita con JDK 17:
  [workflow](https://github.com/TIARCA/TIARCA/actions/runs/52697805050).
- F-Droid: PASS; test e build release completati. Il job non pubblica report
  JUnit e non espone il conteggio dei test nel log.
- Standard: FAIL in `:chatlib:test`, 85 test completati, 1 fallito:
  `PassiveIdentityObserverTest.realNameFlowsOnlyFromObservedJoinWhoWhoxAndWhoisFields`,
  `NullPointerException` alla riga 22. Il test è preesistente su JDK 17 e non
  va corretto, disabilitato o modificato in questo incarico. Il task Android
  Standard non è stato raggiunto in quel job.
- Native Lua: PASS, inclusi host JNI e stress a 5, 10, 25 e 50 messaggi/s.
- Repository audit #280: PASS:
  [workflow](https://github.com/TIARCA/TIARCA/actions/runs/52697805163).
- Verify TIARCA reproducible APKs #960:
  [workflow](https://github.com/TIARCA/TIARCA/actions/runs/52697805256).
  Il classificatore è PASS ma il job `audit` è SKIPPED: il run non ha eseguito
  una doppia build riproducibile, quindi questa prova non attesta quel gate.
- Gli artifact CI #1789 sono inventari dipendenze; i report dei test Android
  non sono disponibili. I conteggi Standard/F-Droid Android della baseline
  restano NON VERIFICATI.

## Modifiche preparate

- `.github/workflows/ci.yml`: entrambe le configurazioni `setup-java` a 21;
  cache Robolectric separata con chiave `java21`; preparazione JAR con major
  21. Checksum invariati.
- `.github/workflows/repository-audit.yml`: `setup-java` e preparazione
  Robolectric a 21.
- `.github/workflows/automod-benchmark-v2.yml` e
  `.github/workflows/performance-benchmark.yml`: `setup-java` a 21, così ogni
  workflow del repository che configura Java usa la stessa major.
- `tools/task_lifecycle.py`: pattern ID esteso per accettare segmenti multipli
  separati da trattini, necessario per registrare il task richiesto
  `DEV-JDK-21` senza aggirare il validatore.
- `docs/tasks/registry.json`: IE-01 sospeso temporaneamente con transizione
  autorizzata; DEV-JDK-21 registrato, reso corrente e acquisito. I campi
  checkpoint, commit, criteri, evidenze e impedimenti di IE-01 sono conservati.

Candidate, Release e `reproducible-builds.yml` usavano già JDK 21. Il codice
app mantiene `sourceCompatibility`/`targetCompatibility` Java 17; chatlib
mantiene `options.release=8`. Gradle, AGP e dipendenze non sono stati cambiati.
`tools/prepare_robolectric_jars.sh` supporta già Java 21 con checksum per API
36 e 37, quindi lo script non ha richiesto modifiche.

## Validazione GitHub Actions sullo SHA pubblicato

Commit pubblicato: `dc23a1440cf13b46adf0992efc19de3ae3306d08`. L’HEAD remoto del
branch è stato verificato prima del push a `f47fe6f69dbb5c9d41c1b3b5a91a42580f680469`;
push fast-forward. `main` resta `820a3451768e47ed4647acff700f1f7199cfd30d`.

- CI #1790 [FAIL](https://github.com/TIARCA/TIARCA/actions/runs/52709975535),
  durata 4m37s. Log conferma JDK 21. Standard: 85 test chatlib completati, 84
  superati e 1 fallito; il solo fallimento è lo stesso NPE alla riga 22 di
  `PassiveIdentityObserverTest.realNameFlowsOnlyFromObservedJoinWhoWhoxAndWhoisFields`
  presente nella baseline JDK 17. Nessun errore nuovo attribuibile alla
  migrazione. F-Droid test/build PASS; `:app:testFdroidDebugUnitTest` completa
  anche i test Robolectric. La suite app Standard (`:app:testStandardDebugUnitTest`,
  inclusi i relativi test Robolectric) non è stata raggiunta perché
  `:chatlib:test` fallisce prima. Native Lua/JNI/stress PASS. Il conteggio dei
  test Android F-Droid e dei test saltati non è esposto dai log/artifact.
- Repository audit #281 [PASS](https://github.com/TIARCA/TIARCA/actions/runs/52709975538),
  durata 3m56s: inventario immutabile, Android lint Standard e F-Droid PASS;
  controllo Maven OSV nella CI F-Droid ha 0 pacchetti affetti.
- Riproducibilità #961 [PASS](https://github.com/TIARCA/TIARCA/actions/runs/52709975642),
  durata 6m53s: build indipendenti `a` e `b` completate, confronto APK e
  confronto dei cataloghi PASS. È una doppia build effettivamente eseguita.
- Benchmark Android #74 [PASS](https://github.com/TIARCA/TIARCA/actions/runs/52709965241),
  durata 18m.
- AutoMod benchmark v2 #52 [PASS](https://github.com/TIARCA/TIARCA/actions/runs/52709965296),
  durata 29m; tutti gli otto scenari PASS.

Il criterio “CI completa PASS” è FAIL, nonostante i workflow separati audit e
riproducibilità siano PASS. Migrazione e test non sono stati modificati per
aggirare il fallimento. Nessun test è stato disabilitato; nessun file applicativo
è stato modificato. La migrazione è implementata, ma il gate di accettazione
resta aperto e DEV-JDK-21 viene sospeso finché una correzione IE-01 autorizzata
non consenta una successiva CI completa verde. La correzione IE-01 non è
compresa né avviata da questo incarico.

## Verifiche svolte in locale

- Temurin `21.0.13.1+2`, Gradle `9.9.0`: PASS; daemon Gradle usa JDK 21.
- Preflight toolchain con SDK 36, Build Tools 36.0.0, NDK 28.2.13676358 e
  CMake 3.22.1: PASS usando installazioni esistenti.
- Sei framework Robolectric JDK 21 già in cache: PASS, checksum verificati;
  nessun download effettuato.
- Test lifecycle: 14 test PASS; classificatore stress Lua: 2 test PASS.
- Build JNI/Lua, `HostLuaRuntimeTest` e stress host a 5/10/25/50 msg/s: PASS.
- Test Gradle completi JDK 17 e JDK 21, build Android, audit e sicurezza locali:
  NON VERIFICATI. La suite locale JDK 17 si è fermata prima dell’esecuzione
  perché la risoluzione di `junit:junit:4.13.2` ha ricevuto errore DNS temporaneo
  da `dl.google.com`. Non è stata modificata la policy di rete.

## Prossimi gate

1. Verificare diff, configurazioni e lifecycle; checkpointare prima del commit.
2. Pubblicare in fast-forward solo dopo verifica che l’HEAD remoto sia ancora
   `f47fe6f69dbb5c9d41c1b3b5a91a42580f680469`.
3. Attendere e ispezionare CI, Repository audit, riproducibilità e gli altri
   workflow pertinenti sullo SHA esatto pubblicato.
4. Confrontare i conteggi test disponibili. Se il solo fallimento Standard è
   lo stesso NPE preesistente, registrare la migrazione implementata ma lasciare
   aperto il gate CI completa e non dichiarare DONE.
5. Se opportuno, checkpointare e sospendere DEV-JDK-21 per consentire una
   successiva correzione di IE-01. Non avviare IE-01 automaticamente e non
   rimuovere JDK 17 dal Cloud.

## Compatibilità F-Droid

Il job F-Droid passa su JDK 17 nella baseline e su JDK 21 nel workflow migrato;
compatibilità della build F-Droid accertata. I requisiti Java esterni del
metadata F-Droid non sono stati accertati. Raccomandazione Cloud: mantenere
JDK 17 finché la CI completa non sarà verde e il gate DEV-JDK-21 non potrà essere
chiuso; nessuna rimozione è stata fatta.
