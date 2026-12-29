# Lifecycle degli incarichi TIARCA

`registry.json` è la fonte autorevole per contratto, stato, autorizzazione, checkpoint, evidenze, dipendenze e impedimenti. La roadmap agentica descrive le fasi DEV; `SUSPENDED_WORK_REGISTER.md` conserva le evidenze e lo stato sorgente degli interventi funzionali. I task funzionali restano `SUSPENDED` finché non vengono riattivati con autorizzazione esplicita.

Il tool usa solo Python standard library. Ogni mutazione richiede la revisione attesa, un lock esclusivo non bloccante e sostituzione atomica del JSON. In caso di conflitto il comando fallisce senza sovrascrivere. Il registro conserva un log sequenziale delle transizioni. Il tool non cambia branch, non committa e non pubblica.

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
