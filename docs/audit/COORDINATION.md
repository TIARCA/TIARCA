# Coordinamento operativo — revisione di leggerezza

Dal 14 dicembre 2026 la [roadmap unica](../lua/NATIVE_CLEANUP_ROADMAP.md) sostituisce la coda Q1–Q8 e i criteri di audit 4.5/4.6. Questo documento non è una seconda roadmap.

- Stato: R1 conclusa per gli interventi programmati, R2 interventi programmati conclusi, R3 interventi programmati conclusi, R4 in corso; verifiche Android aperte. Snapshot `a7153b612d699c2b71de8b8a5d7b05358c09d940`. R2–R6 secondo la roadmap. Tetto vincolante 3.700.000 byte di Java di produzione; perimetro storico 4.027.378 byte al punto di arresto.
- Branch unico `feature/identity-engine-complete`, PR #346 draft. Un writer autorizzato; eventuali revisori in parallelo solo in lettura su snapshot immutabili. Nessuna automazione o delega attiva verificata.
- Verificare live HEAD, versione, release, issue/PR, workflow e gate; non interrompere job. Leggere il codice effettivo e raggruppare per sottosistema. Confrontare l'HEAD atteso prima di pubblicare fast-forward. Se cambia, riconciliare prima di scrivere.
- Rapporto per blocco: SHA iniziale/finale, perimetro, byte Java, perimetro storico e sorgenti per linguaggio prima/dopo, scostamento dal tetto, soluzione scelta e alternative, test/CI effettivi, misure risorse e rischi non verificati. Non dichiarare completato per semplice scansione o CI verde.
- Conservare storico audit e test. Non aggiornare attestazioni individuali come requisito ordinario. Non introdurre funzioni o ulteriori fasi; niente Candidate, merge, main, versioni, tag o release senza via esplicito.
- I riscontri A45 restano consultabili nel [registro storico](README.md) e nella versione precedente di questo documento al commit `a7153b612d699c2b71de8b8a5d7b05358c09d940`. Non risultano automaticamente risolti.
