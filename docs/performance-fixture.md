# Ripetere una prova CPU con traffico IRC sintetico

Il server di prova `tools/perf_irc_fixture.py` usa solo Python standard e ascolta su
127.0.0.1. Non è un server IRC completo, non contatta reti esterne, non salva
credenziali e non applica sanzioni. Emette la stessa sequenza di messaggi,
NOTICE, ACTION, PART e JOIN per ogni esecuzione. Otto utenti fittizi, nessun dato
reale. Le risposte WHO/WHOIS sono limitate al roster sintetico.

## Avvio dal PC

```powershell
python tools/perf_irc_fixture.py --self-test
adb reverse tcp:16667 tcp:16667
python tools/perf_irc_fixture.py --rate 4 --events 480 --start-delay 15
```

Aggiungere in TIARCA una connessione di test separata: host 127.0.0.1,
porta 16667, TLS disattivato (solo tunnel ADB locale), nick testclient,
nessuna autenticazione. Non modificare la configurazione delle reti reali.
Sospendere/disconnettere le altre reti per isolare il carico. Entrare in #bench.
Il terminale mostra il conto alla rovescia di 15 secondi e START, poi COMPLETE
con il numero di eventi emessi. Il socket rimane aperto fino alla disconnessione.

Avviare una traccia Perfetto di 60 s al messaggio START. Per il background,
premere Home prima dello START; per il foreground, lasciare #bench aperto senza
interazioni. Ripetere il server per ogni cattura e mantenere lo stesso tasso,
numero di eventi, telefono, condizioni termiche, configurazione e stato iniziale
delle cronologie/archivio. Usare un profilo di test separato quando possibile;
non cancellare le cronologie reali. Confrontare anche il numero di eventi
effettivamente elaborati, non solo il totale CPU. Non eseguire /perf durante la
traccia; se necessario ripetere una terza sessione a carico uguale con /perf.

Per verificare Lua, abilitare i medesimi script e configurare #bench nello
scope del profilo di test in entrambe le versioni. Il fixture non applica le
sanzioni richieste dal client, quindi non misura le conseguenze sul server reale.
La sequenza base non copre PVT, TLS, SASL, CTCP arbitrari o tutti gli eventi IRCv3.
La compatibilità end-to-end con TIARCA va ancora verificata sul dispositivo.

Al termine scollegare il profilo di test ed eseguire:

```powershell
adb reverse --remove tcp:16667
```
