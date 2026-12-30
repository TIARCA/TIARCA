# Lifecycle degli incarichi TIARCA

`registry.json` è la fonte autorevole per contratto, stato, autorizzazione, checkpoint, evidenze, dipendenze e impedimenti. La roadmap agentica descrive le fasi DEV; `SUSPENDED_WORK_REGISTER.md` conserva le evidenze e lo stato sorgente degli interventi funzionali. I task funzionali restano `SUSPENDED` finché non vengono riattivati con autorizzazione esplicita.

Il tool usa solo Python standard library. Ogni mutazione richiede la revisione attesa, un lock esclusivo non bloccante e sostituzione atomica del JSON. In caso di conflitto il comando fallisce senza sovrascrivere. Il registro conserva un log sequenziale delle transizioni. Il tool non cambia branch, non committa e non pubblica.

## Flusso operativo sintetico

1. Leggere `AGENTS.md`, il task nel registro e gli eventuali vincoli della sua area. L'utente deve indicare il branch autorizzato; se manca, Codex mostra `python tools/task_lifecycle.py branches` e chiede la scelta. Non scegliere `main` o il branch corrente per deduzione.
2. Eseguire `python tools/codex_cloud_bootstrap.py checkout --branch <branch>` e `python tools/codex_cloud_bootstrap.py check`. Fermarsi se branch remoto, HEAD o worktree non sono allineati; non riparare o installare toolchain senza autorizzazione e necessità concrete. Le cache già verificate si riusano.
3. Eseguire `validate`, `status`, poi `ready` e `acquire` con revisione attesa, riferimento all'autorizzazione utente e lo stesso branch selezionato. Per un incarico acquisito, riprendere con `resume`; se checkpoint, HEAD o impronta differiscono, investigare e registrare il nuovo checkpoint prima di agire.
4. Generare il context pack per area/simbolo e controllare fallback, riferimenti obsoleti o troncamenti. Eseguire il preflight dopo aver definito il perimetro; riusare una prova solo con SHA, fingerprint e risultato verificati. Il preflight seleziona i gate, ma non li esegue né li salta.
5. Se un gate fallisce, analizzare il log/artifact esistente con `tools/diagnose_failure.py`, conservare il riferimento originale e rilanciare solo il controllo mirato quando serve. Log incompleti o ambigui non sono PASS.
6. Fermarsi e chiedere autorizzazione quando branch, requisiti, impatto, evidenze o gate sono ambigui; anche un task finito non autorizza il successivo. Prima della chiusura verificare diff, test selezionati, integrità del registro e SHA remoto atteso. Chiudere con evidenza per ogni criterio; fare commit e fast-forward solo sul branch autorizzato, senza sovrascrivere un parent cambiato.

I comandi dettagliati e i limiti di context pack, preflight, lifecycle e diagnostica restano nelle sezioni sottostanti; questo flusso non introduce una seconda fonte di stato o autorizzazione.

## Preflight e inventario delle verifiche

`test_inventory.json` associa percorsi e rischi alle invarianti e ai controlli già presenti nei workflow. Dopo aver scelto il branch e prima di lanciare test costosi, confrontare il commit base con il checkout:

```sh
python3 tools/preflight.py --base origin/main --head HEAD
python3 tools/preflight.py --base origin/main --head HEAD --json
```

Il preflight legge i diff Git e lo stato locale, seleziona i controlli pertinenti e stampa un fingerprint ripetibile. Un percorso non classificato o una base non risolvibile richiede il gate CI completo. Le modifiche documentali senza test automatici mappati generano una richiesta di revisione manuale. Le modifiche al solo registro selezionano i test lifecycle, senza attivare test Android.

Per proporre il riuso di una prova, passare un JSON `schema_version: 1` con voci `command_id`, `head_sha`, `input_fingerprint`, `result: "PASS"` e `ref`:

```sh
python3 tools/preflight.py --base origin/main --head HEAD --evidence-file evidence.json
```

La prova è riutilizzabile solo con SHA, fingerprint esatto e riferimento presenti. Lo strumento non esegue né salta test; verificare che il riferimento mostri davvero il successo del controllo indicato. L'inventario va confrontato con i workflow live e aggiornato quando cambiano comandi o copertura.

## Comandi

Validare e individuare revisione/incarico attivo:

```sh
python tools/task_lifecycle.py validate
python tools/task_lifecycle.py status
python tools/task_lifecycle.py branches
```

Predisporre un task nel registro rispettando il contratto JSON (ID univoco, obiettivo, contesto, dipendenze, branch opzionale, perimetro, divieti, criteri, verifiche, stato, checkpoint, evidenze e impedimenti). La modifica del registro è una mutazione concorrente: acquisire prima la revisione con `status`, aggiornare il registro in un'unica operazione e validarlo. Una nuova voce deve avere evento `SEED` nella sequenza eventi. Per gli incarichi ordinari usare `QUEUED` e autorizzazione `NOT_AUTHORIZED`.

Dopo autorizzazione esplicita dell'utente, promuovere soltanto il task scelto a `READY_FOR_CODEX` (dipendenze concluse e nessun impedimento):

```sh
python tools/task_lifecycle.py ready DEV-N --expected-revision REV --actor "user"
```

L'autorizzazione alla singola esecuzione è un atto distinto. Acquisire solo dopo aver verificato la richiesta dell'utente. Se il task non ha `authorized_branch`, mostrare `branches` e chiedere quale branch usare; non inferirlo. Se è specificato, deve coincidere con il branch corrente:

```sh
python tools/task_lifecycle.py acquire DEV-N --expected-revision REV --authorized-by "user" --authorization-ref "riferimento alla richiesta" --branch "branch-scelto"
```

Il tool registra HEAD, branch, modifiche e passo successivo nel checkpoint iniziale. Usare `checkpoint` prima di interrompere o dopo un avanzamento significativo, indicando un riepilogo concreto e il prossimo comando/azione:

```sh
python tools/task_lifecycle.py checkpoint DEV-N --expected-revision REV --summary "..." --next-action "..."
```

Per cancellare impedimenti diventati obsoleti, solo su task inattivi e con una
motivazione registrata nel log eventi:

```sh
python tools/task_lifecycle.py resolve-impediments DEV-N --expected-revision REV \
  --reason "Riferimento verificabile che risolve il blocco"
```

Per riprendere, eseguire `resume`: branch, HEAD e impronta delle modifiche devono corrispondere al checkpoint; in caso contrario ricostruire e registrare un checkpoint dopo aver esaminato la divergenza.

```sh
python tools/task_lifecycle.py resume DEV-N
```

Per un impedimento usare `transition ... --to BLOCKED --reason "..."`. Per risolverlo, passare a `QUEUED` con una motivazione, poi ripetere `ready` dopo il controllo delle dipendenze. `SUSPENDED` e `CANCELLED` richiedono una motivazione. Solo il task corrente può passare a `DONE`; indicare un riferimento verificabile per ogni criterio:

```sh
python tools/task_lifecycle.py transition DEV-N --expected-revision REV --to DONE \
  --evidence criterio-a=path-o-run --evidence criterio-b=path-o-run
```

La chiusura non autorizza il task successivo. `DONE` e `CANCELLED` sono terminali. Se branch non specificato, richiesta di branch all'utente prima dell'acquisizione. Nessun comando avvia automaticamente un task `QUEUED` o `SUSPENDED`.

## Ripresa dopo interruzione

Leggere `status`, validare il registro e poi `resume` sul task corrente. Il checkpoint include SHA HEAD, branch, percorsi modificati con stato Git e hash dei file leggibili, riepilogo e azione successiva. Commit che toccano solo il registro possono essere ignorati nel confronto HEAD; cambiamenti al codice o al worktree bloccano la ripresa fino a revisione esplicita. Il tool non risolve conflitti né ripristina file.

## Context pack

`tools/context_pack.py` costruisce riferimenti a file e righe per i pacchetti
TIARCA `identity`, `automod` e `preset`, oltre alle aree Java/C/Lua/XML/Gradle,
alla documentazione e a un percorso Git-tracked esplicito. È un navigatore
deterministico basato su riferimenti revisionati nel sorgente: non introduce
servizi, embedding o copie di strumenti esistenti. Esempi:

```sh
python tools/context_pack.py --area identity
python tools/context_pack.py --area automod --symbol NativeLuaRuntime --json
python tools/context_pack.py --path app/src/main/java/io/mrarm/irc/MainActivity.java
python tools/measure_context_pack.py
python tools/test_context_pack.py
```

Ogni riferimento comprende percorso, riga, tipo e byte letti. Simboli assenti,
percorsi non tracciati, riferimenti stantii e risultati troncati sono espliciti;
allargare il contesto o usare i gate CI completi quando l'impatto è condiviso o
incerto. I byte descrivono letture locali del processo, non consumo di quota.
Le misure sono confronti d'orientamento su questo checkout e non attestano una
riduzione di quota.

## Diagnostica compatta dei log CI

`tools/diagnose_failure.py` classifica log testuali già prodotti e restituisce
una sintesi leggibile oppure JSON stabile (`schema_version: 1`). Non rilancia
job e non modifica sorgenti. I parser e gli auditor specifici restano la fonte
di dettaglio per Gradle, Lua stress, riproducibilità, repository audit e
benchmark; il diagnostico li correla e propone il prossimo comando mirato.

```sh
python3 tools/diagnose_failure.py build/ci.log --workflow CI --run 123 \
  --job 'Android (Standard)' --step 'Run unit tests' --sha <full-sha> \
  --command './gradlew :app:testStandardDebugUnitTest' --exit-code 1 \
  --artifact 'repository-audit-lint-Standard'
python3 tools/diagnose_failure.py build/ci.log --format json
python3 tools/diagnose_failure.py build/ci.log --format json --measure
cat build/ci.log | python3 tools/diagnose_failure.py - --format json
python3 tools/test_diagnose_failure.py
```

I log originali e gli artifact restano i riferimenti di prova. Il tool redige
token e credenziali riconoscibili, segnala log vuoti/incompleti, ambiguità,
timeout, cancellazioni e infrastruttura e non promuove assenza di errori a
PASS. Le impronte sono SHA-256 troncate su categoria, stato e firma normalizzata;
non sostituiscono SHA, workflow o riferimenti originali.
Il risultato predefinito è deterministico; `--measure` aggiunge il tempo
osservazionale, che varia fra esecuzioni.
Gli artifact possono essere dichiarati con `file:<path>` (esistenza verificata),
`missing:<riferimento>` o `unavailable:<riferimento>`; un URL viene solo
conservato e non scaricato.

Una revisione autorizzata dei criteri su task inattivo `BLOCKED` o `QUEUED` si
registra con `review` e un file JSON con gli stessi ID criterio. Una correzione
alle sole istruzioni di verifica può essere registrata anche su un task
completato: usare `--verification-json` con una lista non vuota di stringhe.
Le restrizioni si possono allineare nello stesso evento tramite
`--prohibited-json` con una lista non vuota di stringhe.
Entrambe le forme richiedono revisione attesa, motivo e lock, aggiungono un
evento `CRITERIA_REVIEW` o `CONTRACT_REVIEW` e non cambiano stato,
autorizzazione, storico delle transizioni o prove già registrate.
