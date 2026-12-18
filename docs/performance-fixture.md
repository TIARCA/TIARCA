# Ripetere una prova CPU con traffico IRC sintetico

Per il confronto AutoMod ON/OFF sui picchi di messaggi e la latenza delle
decisioni, vedere [benchmark AutoMod v2](automod-benchmark-v2.md).

Il server `tools/perf_irc_fixture.py` usa solo Python standard e ascolta su
127.0.0.1. Non è un server IRC completo, non contatta reti esterne, non salva
credenziali e non applica sanzioni. Nessun nickname, host, IP o messaggio dei
journal è presente nel generatore.

## Calibrazione (17 dicembre 2026)

Riferimento: aggregati dei tre archivi Harvester Simosnap esportati il 5, 11 e
16 dicembre 2026; due export TIARCA erano prefissi duplicati dell'archivio
dell'11 dicembre e non sono sommati. Il conteggio completo originario era
1.377.709 eventi #amicizia su 3.109.046 righe complessive. La stima di 373,3 ore
esclude intervalli senza eventi >60 s; non prova una connessione continua.
La rilettura parziale successiva (archivio dell'11 dicembre troncato nella copia)
ha confermato 1.172.779 eventi #amicizia su 2.652.946 righe in 321,32 ore stimate
(1,014 eventi/s); i picchi seguenti sono verificati anche su quella copia.
Il journal registra eventi per canale, non necessariamente righe IRC distinte.
I log derivati di moderazione non diventano messaggi IRC.

| Finestra scorrevole | Massimo #amicizia | Triplo |
|---|---:|---:|
| 1 s (29 novembre, QUIT) | 147 | 441 |
| 5 s | 150 | 450 |
| 10 s | 158 | 474 |
| 30 s | 192 | 576 |
| 60 s | 257 | 771 |
| 300 s | 686 | 2058 |

L'obiettivo è almeno tre volte il carico medio di un canale come #amicizia,
senza mostrare tre chat contemporaneamente. I profili sono sintetici, non il
replay dei dati utente. Il mix per 100 eventi ordinari è 32 JOIN, 29 QUIT,
2 PART, 1 KICK, 26 messaggi (inclusi NOTICE/ACTION), 8 MODE, 2 NICK.
La distribuzione delle finestre brevi può variare in modo deterministico.
ACCOUNT/CHGHOST e log derivati non vengono riprodotti; la piccola quota
corrispondente è assorbita negli altri tipi. Il roster iniziale ha 150 utenti
condivisi, otto interlocutori locali per canale e il client; non è una stima
degli utenti effettivamente connessi a #amicizia. Il gruppo condiviso consente
di testare la propagazione QUIT senza inviare tre copie illegittime del comando.

| Profilo/fase | Eventi di canale/s | Durata | Eventi di canale | Righe IRC |
|---|---:|---:|---:|---:|
| normal | 4 | 30 s | 120 | 120 |
| peaks/intense | 7 | 60 s | 420 | 420 |
| peaks/sustained | 13 | 60 s | 780 | 780 |
| peaks/short-burst | 50 | 10 s | 500 | 500 |
| peaks/mass-quit | 450 | 1 s | 450 | 150 |

Il picco QUIT è 150 persone condivise che lasciano contemporaneamente tre
canali, non 450 utenti distinti né una perdita della connessione del client.
La parte peaks dura 131 s e produce 1850 righe IRC / 2150 eventi di canale.
Non si sostiene artificialmente un carico di 450/s per minuti o ore. Le
finestre dei picchi sono separate nel report; dopo il carico si misurano
anche 10 s di recupero.

## Avvio dal PC

```powershell
python tools/perf_irc_fixture.py --self-test
adb reverse tcp:16667 tcp:16667
python tools/perf_irc_fixture.py --profile normal --start-delay 15
```

Aggiungere in TIARCA una connessione di test separata: host 127.0.0.1,
porta 16667, TLS disattivato (solo tunnel ADB locale), nick testclient,
nessuna autenticazione. Non modificare la configurazione delle reti reali.
Sospendere/disconnettere le altre reti per isolare il carico. Configurare
l'autojoin di #bench, #bench2 e #bench3; il server aspetta tutti e tre i JOIN
prima di avviare il ritardo. Lasciare aperto solo #bench, o premere Home per
la prova in background. Harvester spento sempre; AutoMod spento oppure
attivo esclusivamente su #bench. Ripetere la prova a parità di script,
dispositivo, versione, condizioni termiche, dati e preferenze. Non cancellare
cronologie reali. START/PHASE/COMPLETE segnano le finestre effettive.
Per una prova più lunga a identico tasso, usare `--rate 4 --events 240`
(60 s, profilo custom); per i picchi, `--profile peaks`.

Per Perfetto allineare la durata della cattura al carico (30 s normale,
131 s picchi), o usare una cattura più lunga che includa esplicitamente
il recupero, senza attribuire tutto il tempo al carico. Non eseguire /perf
durante la misura; ripetere una cattura diagnostica separata se necessario.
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

Esegue quattro scenari normal (foreground/background × AutoMod OFF/solo
#bench) e due peaks (foreground/background, AutoMod solo #bench). Harvester
non è importato né impacchettato nell'APK di test. Lo scope AutoMod è verificato
attraverso il registro nativo; con script disattivi il registro è vuoto.
Il runner azzera i dati dell'app **solo sull'emulatore usa e getta**,
crea una rete con tre canali, usa una porta host effimera raggiungibile
tramite 10.0.2.2 e aspetta roster, script e visibilità verificati prima del
carico. In foreground rimane visibile solo #bench; eventi JOIN/PART nascosti
come nel precedente benchmark. Le altre due chat sono comunque elaborate e
persistite. NAMES/WHO sono coerenti col roster sintetico; l'instrumentation
verifica sia il roster iniziale che il risultato finale dei tre canali.
Per ogni messaggio numerato controlla destinazione, consegna live, persistenza
e duplicati. Controlla completamento fixture, connessione, visibilità,
attività ed errori Lua; non prova che ogni evento non-messaggio intermedio
sia stato persistito individualmente né la correttezza di tutte le sanzioni.
La fixture non applica le sanzioni e non copre PVT, TLS, SASL o tutti gli
eventi IRCv3. Gli avvii di roster/script sono esclusi dal carico misurato.

Il runner registra CPU principale e sandbox via contatori kernel, 100%=un
core, media della finestra di carico, picco degli intervalli campionati circa
ogni 2 s, stime per gruppi di thread e PSS iniziale/finale/massimo campionato
ogni 15 s. I thread non presenti ai due estremi non sono attribuiti; il residuo
va interpretato come tale. La PSS è in KiB e il suo campionamento può perturbare
lievemente la misura. Il polling di visibilità dell'instrumentation durante
la misura è ridotto a 1 s. Il JSON riporta distribuzione per canale,
hash della sequenza sintetica, timestamp monotoni di ogni fase, CPU media
dei campioni interamente contenuti nella fase e massimo dei campioni che la
intersecano. Per il QUIT di 1 s il picco è quindi indicativo, non CPU
istantanea esatta; si misura separatamente il recupero. Il report app include
delta Lua/cronologie/identità dopo il recupero; le latenze Lua sono
diagnostica di processo inclusiva del setup, non latenze IRC end-to-end.
Nessuna soglia CPU fissa finché non esiste una baseline ripetuta; le verifiche
di correttezza falliscono il job.

Gli artifact contengono risultati JSON, aspettative sintetiche, campioni
grezzi, log e instrumentazione anche in caso di fallimento; conservazione
30 giorni. Confrontare solo stessa variante, immagine emulator, vCPU,
hash workload, hash script, scenario e durata; il carico precedente
(un canale, 8 utenti, 480 eventi in 120 s, AutoMod+Harvester) non è
direttamente confrontabile. Ripetere le misure prima di dichiarare una
regressione; i runner condivisi introducono variabilità. Le metriche UI
sono stime per thread. `--suite normal` e `--suite peaks` consentono
di selezionare un gruppo di prove; `--rate N --events M` seleziona
solo i quattro scenari custom. Non usare il runner Android sul telefono.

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


### Correzione del primo benchmark calibrato (17 dicembre 2026)

Run 49955183817 su 6ddb29d: 5/6 scenari riusciti; il solo picco in
background con AutoMod ha emesso tutte le 1850 righe IRC ma non ha visto tutti
i 444 messaggi numerati entro il termine (10 s di recupero + 30 s di attesa).
I quattro scenari normali hanno visto/persistito 35/35 messaggi ciascuno.
In background lo storico registrava 120 transazioni per 120 righe e 119
attese artificiali, nessun batch. Anche il picco foreground ha contato
2150 transazioni per 2150 righe e 1723 attese: il timer non raggruppava
le scritture sincrone del lettore IRC. L'attesa fino a 275 ms in background
poteva limitare il consumo a circa 3,6 eventi/s, accumulando arretrato.
Rimossa la finestra temporizzata; il writer raggruppa solo scritture già
in coda (max 64 per gruppo), mantiene l'ordine FIFO, le barriere e la
conclusione della scrittura prima del ritorno a ChannelData. Il campo
storico waits resta nel formato diagnostico, ora zero. Nessuna modifica
a timeout, profili, script, criteri di correttezza o schema dati.
In caso di mancato drenaggio il prossimo artifact include contatori e
identificativi numerici sintetici mancanti al termine. CPU del picco
background fallito non costituisce una baseline valida.
