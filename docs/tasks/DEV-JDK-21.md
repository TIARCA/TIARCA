# DEV-JDK-21 — Migrazione e validazione della CI su JDK 21

## Stato

Incarico riacquisito sul branch `feature/identity-engine-complete` dopo la
correzione autorizzata del fixture IE-01. Gate CI completati PASS; la chiusura
lifecycle è registrata nel report finale sotto. La migrazione dei workflow è
rimasta invariata dal commit
`dc23a1440cf13b46adf0992efc19de3ae3306d08`.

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
compatibilità della build F-Droid GitHub accertata. I requisiti Java esterni
del metadata/build server F-Droid non sono stati accertati. Raccomandazione
Cloud aggiornata: la CI del repository usa JDK 21 e supporta una futura
rimozione, ma mantenere JDK 17 finché un incarico separato non inventaria anche
i consumatori esterni (incluso il server F-Droid) e gli altri task Cloud.
Nessuna rimozione è stata fatta.

## Verifica finale e chiusura (2026-12-30)

Commit sorgente verificato: `14086f712b29865aedd9eba5f2ec170c073a6592` sul
branch autorizzato; `main` resta `820a3451768e47ed4647acff700f1f7199cfd30d`.
Il test IE-01 corretto e i gate completi erano PASS su questo esatto SHA.
I report lifecycle/documentazione aggiunti successivamente non modificano
workflow, build input o codice applicativo.

| Criterio originale | Esito ed evidenza |
|---|---|
| `migration` | PASS. Nessuna differenza tra la configurazione Java/workflow del commit di migrazione `dc23a1440cf13b46adf0992efc19de3ae3306d08` e `14086f71`. setup-java, cache/preparazione Robolectric restano su JDK 21. App source/target resta Java 17; chatlib `options.release` resta 8. Gradle, AGP e dipendenze invariati. |
| `tests_builds` | PASS. [CI #1795](https://github.com/TIARCA/TIARCA/actions/runs/52725644449), 5m58s: `:chatlib:test`, `:app:testStandardDebugUnitTest`, `:app:testFdroidDebugUnitTest`, assemble Standard/F-Droid release, verifica APK, OSV e Native Lua/JNI PASS; sei framework Robolectric checksum-verificati. Test disabilitati: 0. I log/artifact non espongono i conteggi JUnit aggiornati app/F-Droid e skipped; limite esplicito, non sostituito da conteggi inventati. |
| `audits` | PASS. [Repository audit #286](https://github.com/TIARCA/TIARCA/actions/runs/52725644513), 3m38s: inventario immutabile e lint Standard/F-Droid PASS. CI #1795 OSV PASS. |
| `reproducible` | PASS, doppia build effettivamente eseguita sullo SHA esatto. [Run manuale #968](https://github.com/TIARCA/TIARCA/actions/runs/52725682199), 5m08s: build isolate A/B, confronto APK byte-per-byte e confronto cataloghi PASS. Il [run automatico #967](https://github.com/TIARCA/TIARCA/actions/runs/52725644396), 13s, ha invece riusato fingerprint/prove precedenti; non viene presentato come doppia build. |
| `baseline` | PASS sui dati disponibili; limiti espliciti. [CI #1789](https://github.com/TIARCA/TIARCA/actions/runs/52697805050), JDK 17: chatlib 85 test, 84 passati, 1 NPE preesistente alla riga 22. [CI #1795](https://github.com/TIARCA/TIARCA/actions/runs/52725644449), JDK 21: chatlib e suite complete PASS, nessun errore. I log correnti non pubblicano il numero test/skip, quindi il totale aggiornato e i conteggi Android/F-Droid restano NON VERIFICATI; suite e selezione dei task sono invariate. Nessuna regressione nuova osservata. |
| `ci_green` | PASS sullo SHA esatto `14086f71`: CI #1795 completa verde, Repository audit #286 PASS, riproducibilità doppia #968 PASS. |
| `lifecycle_report` | PASS. SHA, file, configurazioni prima/dopo, durate, link, F-Droid, limiti e raccomandazione JDK 17 sono documentati qui. Lifecycle acquisito e poi chiuso con evidenza per tutti gli acceptance ID; criteri originali invariati. |

Il requisito Java della build F-Droid GitHub è verificato su JDK 21. La versione
Java usata dal servizio/build server esterno F-Droid non è verificata dal
repository e resta esplicitamente fuori dall'evidenza. Il tentativo Gradle
locale JDK 21 precedente è stato bloccato prima dell'esecuzione dal DNS
temporaneamente non disponibile per `dl.google.com`; non è stata modificata la
policy di rete. I gate GitHub remoti sono PASS e nessun nuovo download locale è
stato necessario.

Dopo la riacquisizione lifecycle, il commit di supporto lifecycle/report
`d304e90cb28eb60055f096f8adc181be59796bd2` ha avuto a sua volta CI #1796 PASS
(5m43s) e repository audit #287 PASS (3m41s). Riproducibilità automatica #969
PASS tramite riuso del fingerprint; la doppia build fresca obbligatoria resta
quella #968 sul commit verificato `14086f71`. La modifica lifecycle è limitata a
una transizione esplicita e testata per risolvere impedimenti obsoleti su task
inattivi; la suite `tools/test_task_lifecycle.py` passa 16/16. Non modifica
workflow, JDK, app, AGP o input riproducibili.

### Checkpoint DEV-JDK-21 prima della riacquisizione

Il checkpoint seguente è stato copiato dal registro prima dell'acquisizione
lifecycle, che ne crea uno nuovo. Il contenuto storico è conservato integralmente:

```json
{
  "sequence": 3,
  "created_at": "2026-12-30T08:45:36Z",
  "head": "dc23a1440cf13b46adf0992efc19de3ae3306d08",
  "branch": "feature/identity-engine-complete",
  "summary": "Migrazione JDK 21 pubblicata su dc23a1440cf13b46adf0992efc19de3ae3306d08. CI #1790 usa JDK 21, Native Lua e F-Droid PASS; Standard riproduce solo il NPE preesistente PassiveIdentityObserverTest alla riga 22 (85 test, 1 failure). Repository audit #281, doppia riproducibilità #961 e benchmark #74/#52 PASS. Gate CI completa aperto.",
  "next_action": "Attendere una successiva correzione IE-01 autorizzata; quindi riacquisire DEV-JDK-21 secondo lifecycle, verificare gli esiti JDK21 senza modificare il test preesistente nell’ambito DEV e chiudere solo dopo CI completa verde.",
  "changed_paths": [
    {
      "path": "docs/tasks/DEV-JDK-21.md",
      "git_status": " M",
      "sha256": "6fd91c43e65bd5efa1f5a6efe8b157547e203fe694d02f8b39a255a0ab8345ac"
    }
  ]
}
```
