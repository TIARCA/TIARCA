# Ricognizione DEV-INFRA-MAIN

Ricognizione live del 30 dicembre 2026 per separare l’infrastruttura generale di `feature/identity-engine-complete` dal codice e dallo stato operativo funzionale.

## Riferimenti osservati

- `main` / `origin/main`: `820a3451768e47ed4647acff700f1f7199cfd30d`.
- `feature/identity-engine-complete`: `16393c9a7a09adae90e719cea0ff4f98f5c35fa6`.
- Merge base: `820a3451768e47ed4647acff700f1f7199cfd30d`.
- Divergenza: `main` 0 commit avanti, branch feature 431 commit avanti (430 commit non-merge e un merge commit).
- PR funzionale esistente: [#346](https://github.com/TIARCA/TIARCA/pull/346), draft aperta, target `main`; mantenuta senza modifica.
- Check del branch feature sullo SHA osservato: CI Standard/F-Droid, Native Lua, repository audit e classificazione riproducibilità tutti verdi; la classificazione PR non sostituisce una nuova prova doppia sul branch infra.
- `app/build.gradle` in entrambi i branch: `versionName 0.9.10`, `versionCode 91000`, Java source/target 17.
- Ultimo tag e release osservati: `v0.9.10` del 1 novembre 2026. Non sono state modificate versioni, tag o release.

## Classificazione completa

Il delta contiene 769 record di differenza: 689 applicativi/funzionali, 24 infrastrutturali generali, 26 misti, 14 specifici di registro/documentazione incarichi, 14 altri documenti e 4 misti/applicativi. Il TSV allegato elenca ogni file, tutti i commit non-merge che lo hanno toccato, dipendenze e motivazione di inclusione/esclusione. Il rename `activity_monitored_servers.xml` → `activity_server_list_items.xml` è registrato insieme ai due percorsi.

- **Inclusi come infrastruttura generale:** lifecycle e test; bootstrap, attivatore, install/provisioning e proxy JVM; preflight; diagnostica CI; wrapper Gradle con retry limitato a errori di risoluzione/transporto Maven; classificatore di riproducibilità e test; audit repository e test; documentazione generica del lifecycle e inventario dei gate.
- **Inclusi con adattamento:** `context_pack.py` e il suo test. Il motore resta generico e bounded; i cataloghi di area possono riportare omissioni esplicite quando un simbolo del branch feature non esiste nel checkout `main`.
- **Workflow inclusi selettivamente:** CI porta JDK 21, verifica helper/lifecycle, usa il wrapper Gradle e mantiene i gate Standard/F-Droid e Native Lua esistenti. La pipeline di riproducibilità usa due build isolate sullo stesso SHA. Il repository audit ha un baseline generato dal tree `main` precedente all’intervento.
- **Esclusi:** sorgenti, risorse, test e documenti Identity Engine, PVT, AutoMod e altre funzionalità; benchmark app-specifici; misurazioni e report funzionali; checkpoint e stato DEV/IE specifici del branch. I workflow di Candidate/release presenti in entrambi i branch non richiedevano una migrazione JDK ulteriore: `main` era già a JDK 21 nei relativi passaggi osservati. `ci_lua_stress.py` e il profiler/riordino dei report Gradle del branch non sono stati copiati perché il CI di `main` ha già il proprio selettore stress e l’ottimizzazione di report non era necessaria per i gate richiesti.

Il registro in `main` contiene solo `DEV-INFRA-MAIN`; non importa task funzionali o i loro checkpoint. Lo stato sorgente osservato restava `IE-01=SUSPENDED`, `IE-02=SUSPENDED`, `DEV-3.2=BLOCKED`. L’acquisizione non modifica questi record nel branch feature.

## Gate e limiti osservati

- Preflight Cloud JDK 21 e Robolectric: PASS nel runtime corrente.
- Lifecycle, bootstrap, context pack, diagnostica, preflight, parser audit, classifier riproducibilità e policy Gradle: test locali PASS.
- Native Lua/JNI host e stress a 5/10/25/50 messaggi/s: PASS; zero messaggi persi nei quattro carichi.
- Test e build Android Standard/F-Droid locali: BLOCKED prima dell’avvio dei test, perché il runtime non risolve `dl.google.com` (DNS). Non classificato come errore di sorgente; serve CI GitHub sul branch PR.
- Il repository audit locale verifica baseline e tree. Senza archivio upstream Lua accessibile registra il controllo dei byte vendorizzati come `not verified`; l’esecuzione CI determina se il controllo upstream sarà PASS.
- Durate e SHA dei gate remoti saranno registrati dopo la PR. Non dichiarare DEV-INFRA-MAIN DONE prima che i gate obbligatori, la sincronizzazione e la verifica finale del branch feature risultino PASS.

Vedi l’inventario completo in [DEV_INFRA_MAIN_inventory.tsv](DEV_INFRA_MAIN_inventory.tsv).
