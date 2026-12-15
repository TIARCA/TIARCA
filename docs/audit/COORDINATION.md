# Coordinamento operativo — revisione di leggerezza

Dal 14 dicembre 2026 la [roadmap unica](../lua/NATIVE_CLEANUP_ROADMAP.md) sostituisce anche le fasi R1–R6, oltre alla coda Q1–Q8 e ai criteri di audit 4.5/4.6. Questo documento non è una seconda roadmap.

- Stato: blocchi 1–11 verificati automaticamente sul branch a `2afa4ef`; blocco 12 in validazione. Sul commit `b0eb73b` CI #1621, audit #120 e riproducibilità #792 (doppia build effettiva) superati; Candidate #228 generata. Correzione warning IME in verifica; prove Android aperte. R1–R6 e S1–S5 restano storico; ordine operativo nella roadmap unica. Riferimento architetturale `42a377a7`; nessun rollback indiscriminato. 3.700.000 byte come riferimento di disciplina, guardia CI sul saldo complessivo; misure Android aperte.
- Branch unico `feature/identity-engine-complete`, PR #346 draft. Un writer autorizzato; eventuali revisori in parallelo solo in lettura su snapshot immutabili. Nessuna automazione o delega attiva verificata.
- Verificare live HEAD, versione, release, issue/PR, workflow e gate; non interrompere job. Leggere il codice effettivo e raggruppare per sottosistema. Confrontare l'HEAD atteso prima di pubblicare fast-forward. Se cambia, riconciliare prima di scrivere.
- Rapporto per blocco: SHA iniziale/finale, perimetro, byte Java, perimetro storico e sorgenti per linguaggio prima/dopo, scostamento dal tetto, soluzione scelta e alternative, test/CI effettivi, misure risorse e rischi non verificati. Non dichiarare completato per semplice scansione o CI verde.
- Conservare storico audit e test. Non aggiornare attestazioni individuali come requisito ordinario. Non introdurre funzioni estranee al piano; niente Candidate, merge, main, versioni, tag o release senza via esplicito.
- I riscontri A45 restano consultabili nel [registro storico](README.md) e nella versione precedente di questo documento al commit `a7153b612d699c2b71de8b8a5d7b05358c09d940`. Non risultano automaticamente risolti.

- 15 dicembre: Candidate #229 non accettata (lag/crash). Blocchi 5–8, 11–12 riaperti per correzione e validazione reale; v0.9.10 invariata. Dettagli e limiti in NATIVE_CLEANUP_ROADMAP.md.
