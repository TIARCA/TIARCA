# Native operator sequences / Sequenze operatore

From an IRC channel, open a user's operator actions. Presets load a plan but do not send commands. Add each restriction independently, choose its acting extban, matching criterion, mask and duration (blank means permanent). RealMask uses the observed realname; the unauthenticated option nests U: with a: only on servers advertising the required InspIRCd syntax. Use the row menu to move, duplicate or delete actions. The preview updates automatically until manually edited; regenerate to return to the structured plan. Execute confirms the displayed order.

Kill uses the same plan builder as the Lua Kill command: two six-hour RealMask restrictions, optional devoice, kick, and permanent nickname/account bans when the account is observed. No global +N is set. Unsupported syntax or missing identity data fails closed. Historical WHOWAS bans load the exact selected mask. Custom presets store selectors, durations and reasons, not concrete masks or literal matching values. They are carried by the normal preferences backup; the saved-presets menu supports rename, reorder, delete and reset.

IRC does not provide transactional execution: the panel reports locally dispatched commands, not server acceptance. Reopen if the session, target or privileges change.

## Italiano

Dal canale aprire Azioni operatore sul nickname. I preset caricano una sequenza senza inviare comandi. Ogni azione ha extban acting e matching, maschera e durata indipendenti (vuoto = permanente). RealMask usa il realname osservato; l’opzione non autenticati concatena U: con a: solo se supportato. Dal menu della riga si può spostare, duplicare o eliminare l’azione. L’anteprima è automatica finché non viene modificata manualmente; Rigenera ripristina il piano strutturato. Esegui conferma l’ordine visibile.

Kill usa il medesimo generatore dello script Lua: due restrizioni RealMask da sei ore, eventuale devoice, kick e ban permanenti per nick/account osservato. Non imposta il +N globale. Dati mancanti o sintassi non supportata bloccano il piano. I ban WHOWAS partono dalla maschera storica selezionata. I preset personalizzati conservano criteri, durate e motivazioni, non maschere concrete o valori matching letterali. Sono inclusi nel backup delle preferenze e possono essere rinominati, riordinati, eliminati o azzerati.

IRC non garantisce esecuzione transazionale: il contatore indica i comandi inoltrati localmente, non l’accettazione da parte del server. Se cambiano sessione, utente o privilegi, riaprire il pannello.
