# /perf — diagnostica generale

Comando locale, non inviato alla rete IRC. I risultati appaiono nella scheda server. Non avvia un monitor permanente: campiona subito, poi a circa 5 e 60 secondi, mostrando gli intervalli effettivi. Una nuova richiesta sostituisce la precedente; arrestare il motore annulla i campioni pendenti.

CPU: 100% = un core completamente occupato. La CPU del processo principale è misurata con Process.getElapsedCpuTime; la sandbox restituisce il proprio contatore tramite IPC. Il totale usa la stessa finestra temporale del processo principale. Se la sandbox cambia processo o il campione non è sufficientemente allineato, il relativo valore e il totale risultano n/d. La media dall'avvio comprende solo il processo principale e l'eventuale sandbox corrente, non le sandbox già terminate.

La ripartizione è una stima per thread, non una profilazione esclusiva dei metodi: IRC e parser/eventi condividono il thread di lettura; i worker di identità e persistenza possono svolgere anche compiti comuni, il main include UI e altre operazioni. RenderThread, GC/ART e JIT sono classificati separatamente. Tutti i thread osservati sono raggruppati per nome e ordinati per CPU consumata; i nomi del kernel sono troncati a 15 caratteri. Il residuo misura la differenza dal contatore del processo: thread nati o terminati tra i campioni e sfasamento dei contatori possono contribuire. Il main non equivale alla sola UI: per attribuire il suo tempo a singoli metodi occorre una traccia CPU (ad es. Perfetto/Android Studio). La lettura avviene da /proc/self/task dei soli thread del processo principale; se Android nega la lettura, la ripartizione è n/d. Non sommare la riga Principale alle sue componenti. Il PSS iniziale riporta principale, sandbox e somma quando disponibili, in KiB. Non è memoria esclusiva delle singole funzionalità.

Il comando /lua perf riutilizza lo stesso campionamento CPU/PSS e conserva i contatori, le latenze, le code, il journal e le misure di heap e disco Lua.

## Profilazione del main thread
I marcatori TIARCA.bind, TIARCA.avatar e TIARCA.composer delimitano il binding delle righe, la preparazione degli avatar e la sincronizzazione dell'editor nella traccia Android. Per evitare misure artificiali, il comando /perf non avvia automaticamente una traccia. Con una Candidate debuggable, collegare ADB e acquisire una traccia di 60 secondi mantenendo la schermata in esame:

```powershell
adb shell perfetto --out /data/misc/perfetto-traces/tiarca.pftrace --time 60s --buffer 64mb --app io.tiarca.irc sched freq gfx view dalvik binder_driver
adb pull /data/misc/perfetto-traces/tiarca.pftrace .
```

Aprire il file in https://ui.perfetto.dev/; incrociare gli intervalli dei marcatori con gli intervalli di esecuzione CPU del main thread. I tempi delle slice sono durate wall-clock, non CPU esclusiva; i marcatori annidati non vanno sommati. La traccia può contenere metadati di altre app e del dispositivo: esaminare prima di condividerla. Riferimento: https://perfetto.dev/docs/reference/perfetto-cli.

## Intervento UI dopo confronto foreground/background
Il badge dei tab e il menu di lettura reagiscono al passaggio zero/nonzero; il menu è invalidato per la conversazione corrente. L'editor accorpa richieste di sincronizzazione concorrenti senza disabilitare il pulsante quando la pagina è già stabile; il guard di invio resta invariato. Le liste messaggi disabilitano le animazioni automatiche degli item, conservando scroll, selezione e indicatori espliciti. La notifica della riga del primo non letto viene evitata se l'ID non cambia. Le richieste di aggiornamento del pannello membri sono accorpate usando lo stato più recente, non gli eventi IRC. Le richieste di scroll verso la stessa posizione già pendente vengono evitate. Il drawer non notifica righe di canali non presenti perché il server è collassato; se il drawer è chiuso, il conteggio viene aggiornato alla prima apertura, leggendo i valori autorevoli correnti. Nessun messaggio viene filtrato per ridurre il rendering. Verificare su dispositivo e ripetere le tracce a traffico comparabile.
