# /perf — diagnostica generale

Comando locale, non inviato alla rete IRC. I risultati appaiono nella scheda server. Non avvia un monitor permanente: campiona subito, poi a circa 10 e 60 secondi, mostrando gli intervalli effettivi. Una nuova richiesta sostituisce la precedente; arrestare il motore annulla i campioni pendenti.

CPU: 100% = un core completamente occupato. La CPU del processo principale è misurata con Process.getElapsedCpuTime; la sandbox restituisce il proprio contatore tramite IPC. Il totale usa la stessa finestra temporale del processo principale. Se la sandbox cambia processo o il campione non è sufficientemente allineato, il relativo valore e il totale risultano n/d. La media dall'avvio comprende solo il processo principale e l'eventuale sandbox corrente, non le sandbox già terminate.

La ripartizione è una stima per thread, non una profilazione esclusiva dei metodi: IRC e parser/eventi condividono il thread di lettura; i worker di identità e persistenza possono svolgere anche compiti comuni, il main include UI e altre operazioni. I thread non riconosciuti, nati o terminati nell'intervallo confluiscono nel residuo non attribuito. La lettura avviene da /proc/self/task dei soli thread del processo principale; se Android nega la lettura, la ripartizione è n/d. Non sommare la riga Principale alle sue componenti. Il PSS iniziale riporta principale, sandbox e somma quando disponibili, in KiB. Non è memoria esclusiva delle singole funzionalità.

Il comando /lua perf riutilizza lo stesso campionamento CPU/PSS e conserva i contatori, le latenze, le code, il journal e le misure di heap e disco Lua.
