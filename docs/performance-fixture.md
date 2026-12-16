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

## Benchmark Android su GitHub Actions

Il workflow `.github/workflows/performance-benchmark.yml` usa un emulatore
disponibile esclusivamente nel runner, API 35 x86_64, due vCPU e 3072 MiB,
APK FdroidDebug e APK instrumentation. Non usa segreti di firma e non crea
Candidate, tag o release. L'APK F-Droid disattiva l'updater GitHub; debug ed
emulatore non sono equivalenti alla Candidate firmata sul telefono.

Esegue quattro scenari, con dati dell'app azzerati **solo sull'emulatore
usa e getta**: senza script/con AutoMod V4 e Harvester, in foreground/background.
L'instrumentation crea la rete sintetica tramite ServerConfigManager e importa
le copie delle sorgenti Lua incluse solo nell'APK di test. Ogni scenario usa
una porta host effimera raggiungibile dall'emulatore tramite l'alias 10.0.2.2
(la fixture resta in ascolto esclusivamente sul loopback host). I log di
diagnostica sono attivi solo durante il setup e vengono conservati negli artifact.
La fixture aspetta che canale, configurazione degli script e visibilità siano
verificati. Ogni scenario invia 480 eventi a 4/s (420 messaggi numerati più
60 JOIN/PART). L'instrumentation confronta identificativi ricevuti e persistiti,
rileva duplicati e verifica attivazione, lavoro ed errori Lua. La fixture deve
completare tutti gli eventi; non simula l'applicazione delle sanzioni.

Il runner registra CPU principale e sandbox via contatori kernel, 100%=un core,
media della finestra di carico, picco degli intervalli campionati circa ogni 2 s,
stime per gruppi di thread e PSS iniziale/finale/massimo campionato ogni 15 s.
I thread non presenti ai due estremi non sono attribuiti; il residuo va
interpretato come tale. La PSS è in KiB e il suo campionamento può perturbare
lievemente la misura. Il report app include delta di contatori Lua, cronologie e
identità dopo 10 s di drenaggio; le latenze Lua sono diagnostica di processo
inclusiva del setup, non latenze IRC end-to-end. Nessuna soglia CPU fissa finché
non esiste una baseline ripetuta; le verifiche di correttezza falliscono il job.

Gli artifact contengono risultati JSON, campioni grezzi, log sintetici e
strumentazione anche in caso di fallimento; conservazione 30 giorni. Confrontare
solo stessa variante, immagine emulator, vCPU, sequenza, rate, hash degli script
e scenario. Ripetere le misure prima di dichiarare una regressione; i runner
condivisi introducono variabilità. Le metriche UI sono stime per thread.
Il workflow si avvia al push di modifiche al benchmark sui branch indicati;
la scheda Run workflow è disponibile quando il workflow è sul branch
predefinito. Nessun aggiornamento automatico di main per abilitarla.

### Tranche di ottimizzazione Lua host

Finestre fisse non scorrevoli: ammissione delle osservazioni asincrone 300 ms
(prima 80), pump IPC e ritiro ricevute 24 ms (prima 8/12), sincronizzazione
journal 1000 ms (prima 250). Le osservazioni non sono ancora durevoli fino al
commit dell'inbox; la finestra di ammissione aumenta di 220 ms. I comandi a
coda vuota rimangono immediati e l'ordine FIFO resta invariato. Le decisioni
solo storage non attraversano il thread UI dopo il commit atomico; i loro
ritiri sono aggregati. Nessuna modifica alle autorizzazioni, alle revisioni
decisionali o ai sorgenti Lua. Le scritture journal restano recuperabili dalle
ricevute persistenti, con verifica del prefisso durante il replay.

Confrontare con 98721e8/00c13bd a parità di scenario e hash: INBOX_BATCH,
IPC_REQUEST_TRANSACTIONS, IPC_REQUEST_BATCHES, JOURNAL_SYNC, STORAGE_TRANSACTION,
COMPLETED, errori, latenza di coda e CPU host. Il maggior ritardo di accodamento
è un compromesso da misurare, non una riduzione CPU già dimostrata.
