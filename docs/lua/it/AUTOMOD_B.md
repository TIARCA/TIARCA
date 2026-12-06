# AutoMod B — annunci ripetitivi

Lo script indipendente AutoMod B è stato ritirato; usare solo [AutoMod V4](../../lua-examples/automod_v4.lua), aggiornando lo script esistente senza cambiarne ID o consensi. Non installare o attivare contemporaneamente i vecchi AutoMod.

- B1: motore annunci ordinario (comando storico `/lua mod motore b on|off`, alias `b1`).
- B2: nuova osservazione su 60 minuti, 3 occorrenze, 75%, almeno 5 minuti tra prima e ultima; veto conversazionale su 6 ore. Default monitor, `/lua mod motore b2 live|monitor|off`.
- C: osservazione comportamentale indipendente, `/lua mod motore c live|monitor|off`.

Consultare la [guida AutoMod V4](../../lua-examples/AUTOMOD_V4.md) per parametri, migrazione e limiti. I vecchi sorgenti rimangono nella cronologia Git e come fixture di regressione, non sono più esempi da importare.
