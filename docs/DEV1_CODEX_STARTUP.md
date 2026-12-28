# DEV-1 / DEV-1.1 — avvio Codex e ambiente Cloud

DEV-1.1 consolida DEV-1. Non è un incarico duplicato. Il commit iniziale recuperato è `62f2ee97870028f179c67fe6215489a8c344ef5b` sul branch `feature/identity-engine-complete`.

## Selezione e avvio del branch

La selezione spetta a Codex, prima di ogni modifica: istruzione esplicita dell'utente, poi branch autorizzato nel task; se discordanti, chiedere conferma. Se entrambi mancano, aggiornare i branch remoti e mostrare branch predefinito e branch delle PR aperte, poi chiedere. Non assumere `main`, il checkout iniziale o un branch precedente.

Se il checkout iniziale non contiene lo script, Codex seleziona prima il branch e usa Git per recuperarne e farne checkout esattamente quel ref, dopo aver verificato origine e worktree e senza sovrascrivere lavoro. Poi può usare:

```sh
git remote get-url origin
git status --porcelain=v1
git ls-remote --exit-code --heads origin "refs/heads/<branch-selezionato>"
git fetch --no-tags origin "refs/heads/<branch-selezionato>:refs/remotes/origin/<branch-selezionato>"
git switch --no-track -c "<branch-selezionato>" "refs/remotes/origin/<branch-selezionato>"
```

Se il branch locale esiste già, eseguire `git switch <branch-selezionato>` e `git merge --ff-only refs/remotes/origin/<branch-selezionato>` solo dopo aver verificato che il locale sia arretrato. Per locale avanti/divergente o worktree sporco fermarsi e preservare il lavoro.

```sh
python tools/codex_cloud_bootstrap.py checkout --branch <branch-selezionato>
python tools/codex_cloud_bootstrap.py check
```

Il checkout verifica `origin` contro `TIARCA/TIARCA`, esistenza remota, worktree pulito, branch locale e HEAD aggiornati alla SHA remota. Aggiorna un branch locale arretrato solo fast-forward. Rifiuta branch locale avanti/divergente, HEAD non integrabile, branch remoto inesistente e worktree sporco. `check` è leggero e non installa.

## Installazione persistente, indipendente dal branch

Install command previsto per l'ambiente:

```sh
python tools/codex_cloud_bootstrap.py setup
```

Non seleziona né cambia branch. Riusa la directory SDK `ANDROID_HOME`/`ANDROID_SDK_ROOT`, oppure usa `~/Android/Sdk`; installa i Command-line Tools Google revision `11076708`, API 36, NDK `28.2.13676358` e CMake `3.22.1` solo quando mancano. Verifica lo SHA-1 del pacchetto Linux pubblicato dal repository XML ufficiale Google (`d313adb7aedccf6cf0cfca51ec180f0059f5f8f8`). Riusa Gradle 9.9.0 e il checksum esistente del wrapper; la cache Robolectric resta opzionale e riusa l'helper TIARCA checksum-verificato.

Il setup non accetta licenze. Se `sdkmanager` le richiede, l'utente deve eseguire `sdkmanager --licenses` in modo interattivo e rilanciare setup. Python 3.9+ e JDK 17/21 sono prerequisiti host; il bootstrap non li sostituisce. Le verifiche CI correnti richiedono anche NDK/CMake indicati sopra; le versioni provengono dai file build e workflow TIARCA, non da una seconda configurazione.

## Verifiche

```sh
python tools/test_codex_cloud_bootstrap.py
python tools/codex_cloud_bootstrap.py check
```

I test del bootstrap sono sintetici e non dimostrano l'installazione in Cloud. CI verifica il codice sullo SHA eseguito, ma non dimostra l'avvio di un nuovo ambiente Codex Cloud. Il setup reale deve controllare Python, Java, SDK, spazio occupato, Gradle cache e compilazione/test TIARCA una volta nel Cloud configurato. Non ripetere benchmark applicativi.

## Stato della configurazione Cloud e blocco operativo

Lo stato Cloud osservato in questa sessione riporta una source config e una versione pubblicata, ma l'API disponibile espone solo lo stato dell'istanza e richieste di modifica dell'istanza corrente. Non espone elenco delle configurazioni/repository sorgente, campi dell'install command/startup instructions né un'azione per pubblicare la configurazione per nuovi task. Non è stato applicato alcun cambiamento alla configurazione persistente. L'interfaccia utente non è stata ispezionata: non sono verificati nomi di pannelli o controlli e non vanno inventati.

Per completare DEV-1/DEV-1.1 serve un amministratore dell'ambiente che inserisca questi contenuti nella configurazione persistente effettivamente selezionata per `TIARCA/TIARCA` e la pubblichi:

- install command: `python tools/codex_cloud_bootstrap.py setup`;
- environment variables persistenti: `ANDROID_HOME=$HOME/Android/Sdk` e `ANDROID_SDK_ROOT=$HOME/Android/Sdk`;
- se richiesto, consenso manuale nel terminale con `"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$ANDROID_HOME" --licenses`, poi rilanciare il setup;
- istruzione di avvio per ogni task: selezione branch secondo `AGENTS.md`, poi `python tools/codex_cloud_bootstrap.py checkout --branch <branch-selezionato>` e `python tools/codex_cloud_bootstrap.py check`;
- nessun branch di sviluppo fissato nella configurazione install/startup.

Dopo il salvataggio va avviato un task/ambiente nuovo e verificato che riceva la configurazione pubblicata, che install command e checkout dinamico funzionino e che la toolchain sia pronta. In questa sessione Python 3.12.14 e OpenJDK 21.0.12.1 sono già presenti. Il bootstrap ha scaricato e verificato i Command-line Tools Google (directory persistente 148 MiB; cache/install totale osservato 0,14 GiB; filesystem libero 7,26 GiB), senza scaricare ripetutamente il pacchetto. `sdkmanager` ha chiesto l'accettazione della licenza; il processo non l'ha accettata e i package API/NDK/CMake sono rimasti mancanti. Il download Gradle è inoltre fallito con `UnknownHostException: services.gradle.org`. Toolchain completa, compilazione/test e avvio nuovo non sono verificati. Non dichiarare DEV-1 DONE prima di queste prove.
