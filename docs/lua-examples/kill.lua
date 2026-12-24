-- TIARCA: espulsione e multi-ban per operatori SimosNap (InspIRCd).
-- Importa come script autonomo; autorizza "Membri e identità" e "Moderazione".
-- Da un canale: /lua kill nickname
-- Dalla scheda server: /lua kill #canale nickname
-- I due extban host N: (no nick change) e m:U: (mute utenti non
-- autenticati) sono TBAN da 6h. Non imposta +N sull'intero canale.
-- I ban nickname e account restano senza scadenza.
-- RealMask usa host ridotto quando possibile, altrimenti host intero + realname osservato.
-- Cloak .IP: conserva tutti i segmenti dopo il primo (es. *.37.IP o *.100.37.IP).
-- Nessun fallback automatico: usare Espelli manualmente se necessario.
-- Un vecchio +N già impostato sul canale NON viene rimosso automaticamente.
-- La funzionalità tiarca.eject_real richiede una build TIARCA che la includa.
-- Il client aggiornato richiede automaticamente WHOIS se host o realname mancano.

-- Command-only tool: no automatic channel/roster snapshots needed.
tiarca.identity_v2()
tiarca.on("command", function(event)
  local verb, args = (event.text or ""):match("^%s*(%S+)%s*(.-)%s*$")
  if not verb or verb:lower() ~= "kill" then return end

  if args == "" or args:lower() == "help" then
    tiarca.show("Kill / multi-ban",
      "Nel canale: /lua kill nick\n" ..
      "Scheda server: /lua kill #canale nick\n" ..
       "Esegue TBAN 6h N:a: e m:U:a: su host ridotto + realname, " ..
      "eventuale -v, KICK e ban nickname/account. " ..
      "Non modifica il +N globale del canale.")
    return
  end

  local channel, nick = args:match("^([#&+!][^%s]+)%s+(%S+)$")
  if not channel then
    channel = event.channel or ""
    nick = args
  end
  local active = event.channel or ""
  if not channel:match("^[#&+!][^%s,%c:]+$") or
      (active ~= "" and active:lower() ~= channel:lower()) then
    tiarca.show("Kill", "Apri il canale oppure usa la scheda server e indica #canale.")
    return
  end
  if not nick or #nick > 64 or
      nick:find("[%s%c!@*,?:]") or nick:match("^[#&+!]") then
    tiarca.show("Kill", "Nickname non valido. Uso: /lua kill [#canale] nickname.")
    return
  end
  -- Un'unica azione: il client verifica OP, membro, host e account
  -- e mostra un'anteprima modificabile prima di inviare i comandi IRC selezionati.
  if type(tiarca.eject_real) ~= "function" then
    tiarca.show("Kill", "Serve una build TIARCA con RealMask; nessun comando inviato.")
    return
  end
  tiarca.eject_real(channel, nick, "utente non gradito")
end)
