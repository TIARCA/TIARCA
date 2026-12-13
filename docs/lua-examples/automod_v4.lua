local api=tiarca
local TTL=86400
local pend,seq={},0
api.identity_v2()
local function words(s)
local t={}for v in s:gmatch("%S+")do t[#t+1]=v end return t
end
local function dict(s)
local d={}for v in s:gmatch("%S+")do d[v]=true end return d
end
local people=dict("f m mxm ragazza ragazze ragazzo ragazzi donna donne uomo uomini qualcuna qualcuno nessuna nessuno coetanea coetanee coetaneo coetanei tipa tipo tipe tipi femmina femmine maschio maschi")
local single=dict("mxm ragazza ragazze donna donne")
local chatTo=dict("f m mxm donna donne uomo uomini")
local search=dict("cerco cerca cercasi cerchiamo chi qualche qualke")
local chatWords=dict("chat chatta chattare chatto chiacchiera conoscenza conoscere compagnia amicizia amicizie parlare chattiamo chiacchiere messaggiare")
local contact=dict("pvt priv privato privata prvt scrivimi scrivetemi contattami contattatemi")
local meet=dict("reale incontro incontri ospito ospitare uscire")
local media=dict("cam call videochat whatsapp whatap whatsap telegram tg")
local places=dict("parma brescia bergamo avellino biella calabira enna viareggio bolzano trento potenza matera aquila chieti teramo isernia campobasso ancona ascoli pesaro macerata fermo perugia terni rimini ravenna cesena forli modena reggio piacenza ferrara padova vicenza treviso rovigo belluno udine trieste gorizia pordenone como lecco varese lodi cremona mantova sondrio monza pavia asti cuneo novara vercelli alessandria imperia savona spezia lucca pisa livorno arezzo siena grosseto prato pistoia massa carrara latina frosinone viterbo rieti benevento brindisi taranto barletta andria trani catanzaro cosenza crotone vibo siracusa ragusa trapani agrigento caltanissetta cagliari sassari nuoro oristano")
local geo={}
for line in("puglia pugliese pugliesi|roma romano romana romani romane|napoli napoletano napoletana napoletani napoletane|"..
"abruzzo abruzzese abruzzesi|sicilia siciliano siciliana siciliani siciliane|milano milanese milanesi|"..
"calabria calabrese calabresi|sardegna sardo sarda sardi sarde|toscana toscano toscana toscani toscane|"..
"veneto veneta veneti venete|piemonte piemontese piemontesi|lombardia lombardo lombarda lombardi lombarde|"..
"campania campano campana campani campane|liguria ligure liguri|marche marchigiano marchigiana marchigiani marchigiane|"..
"umbria umbro umbra umbri umbre|lazio laziale laziali|molise molisano molisana molisani molisane|"..
"friuli friulano friulana friulani friulane|trentino trentina trentini trentine|basilicata lucano lucana lucani lucane|"..
"aosta valdostano valdostana valdostani valdostane|bari barese baresi|palermo palermitano palermitana palermitani palermitane|"..
"torino torinese torinesi|genova genovese genovesi|bologna bolognese bolognesi|firenze fiorentino fiorentina fiorentini fiorentine|"..
"salerno salernitano salernitana salernitani salernitane|catania catanese catanesi|messina messinese messinesi|"..
"verona veronese veronesi|venezia veneziano veneziana veneziani veneziane|pescara pescarese pescaresi|"..
"caserta casertano casertana casertani casertane|lecce leccese leccesi|foggia foggiano foggiana foggiani foggiane"):gmatch("[^|]+")do
local city=line:match("^%S+")
for v in line:gmatch("%S+")do geo[v]=city;places[v]=true end
end
local greets={}
for s in("ciao|salve|sera|buongiorno|buonasera|buonanotte|buona sera|buon pomeriggio|buona serata|"..
"buona notte|a presto|a dopo|a domani|arrivederci|buon appetito|buone feste|ciao tutti|ciao a tutti|salve a tutti|sera a tutti|buonasera a tutti|buongiorno a tutti|buonanotte a tutti|un saluto a tutti|ciao chat|"..
"hi|hello|hey|hello my friend|hi my friend|hey my friend|hello everyone|hi everyone|hey everyone|hello all|hi all|"..
"good morning|good afternoon|good evening|good night|goodnight|good morning everyone|good evening everyone|"..
"goodbye|bye|bye bye|see you|see you later|see you tomorrow|take care|have a good day|have a nice day|"..
"bonjour|bonsoir|salut|coucou|bonjour mon ami|bonjour mon amie|salut mon ami|salut mon amie|"..
"bonjour a tous|bonjour a toutes|bonsoir a tous|bonsoir a toutes|bonjour tout le monde|bonsoir tout le monde|"..
"salut tout le monde|salut les amis|bonjour les amis|bonne journee|bon apres midi|bonne soiree|bonne soiree a tous|bonne nuit|au revoir|a demain|a bientot|a plus"):gmatch("[^|]+")do greets[s]=true end
local function norm(s)
s=(s or ""):lower():gsub("à","a"):gsub("è","e"):gsub("é","e")
s=s:gsub("ì","i"):gsub("ò","o"):gsub("ù","u")
s=s:gsub("\194\160"," "):gsub("\225\154\128"," "):gsub("\226\128[\128-\138\168\169\175]"," ")
s=s:gsub("\226\129\159"," "):gsub("\227\128\128"," ")
s=s:gsub("[%p%c]"," "):gsub("%s+"," ")
s=s:match("^%s*(.-)%s*$")or ""
return s:gsub("(%f[%a][mf])%s+(%d+)","%1%2")
end
local lex={}
for _,d in ipairs({people,single,chatTo,search,chatWords,contact,meet,media,places})do
for v in pairs(d)do lex[v]=true end
end
local equiv={pvt="privato",prvt="privato",priv="privato",privata="privato",x="per"}
local function normB(raw)
local w=words(norm(raw))
for i,v in ipairs(w)do
local t=v
while not lex[t]and #t>3 and t:byte(-1)==t:byte(-2)do t=t:sub(1,-2)end
if lex[t]then v=t end
w[i]=equiv[v]or v
end
return table.concat(w," ")
end
local function has(w,d)
for _,v in ipairs(w)do if d[v]then return true end end
return false
end
local function near(w,d1,d2,n)
for i,v in ipairs(w)do if d1[v]then
for j=math.max(1,i-n),math.min(#w,i+n)do
if j~=i and d2[w[j]]then return true end
end
end end
return false
end
local function code(w)
for _,v in ipairs(w)do if v:match("^[mf]%d%d?%d?%d?$")then return true end end
return false
end
local wish=dict("buon buona felice sereno serena splendido splendida ottimo ottima dolce bellissimo bellissima")
local periods=dict("giorno giornata mattina mattinata pomeriggio sera serata notte nottata weekend pranzo cena lavoro riposo appetito")
local greetPrefix={"grazie mille","grazie","ti auguro","vi auguro","auguro a tutti","auguro a tutte","auguro a te","auguro a voi","auguro"}
-- Longest reciprocal forms must precede their shorter suffixes.
local greetSuffix={"anche a chi modera","anche a tutti","anche a tutte","anche a te","anche a voi",
"a chi modera","a te","a voi","a tutti","a tutte","tutti","tutte","un abbraccio","tutto bene",
"come stai","come state","grazie mille","grazie","carissimo","carissima","caro","cara","amico mio","amica mia","ragazzi","ragazze"}
local notNick=dict("a te voi tutti tutte io tu mi ti vi un una il la che di da per con si no anche e o bene sesso sexy sex info numero numeri sono chiamo qualsiasi qualunque eta")
local function gCore(s)
if greets[s]then return true end
for _,p in ipairs(greetPrefix)do
if s:sub(1,#p+1)==p.." " then
s=s:sub(#p+2):gsub("^un ",""):gsub("^una ","");break
end
end
for i=1,2 do
for _,p in ipairs(greetSuffix)do
if s:sub(-#p-1)==" "..p then s=s:sub(1,-#p-2);break end
end
end
if greets[s]then return true end
local a,b=s:match("^(%S+) (.+)$")
return wish[a]and(periods[b]or b=="fine settimana")
end
local function reserved(n)
return notNick[n]or people[n]or search[n]or chatWords[n]or contact[n]
or meet[n]or media[n]or places[n]or greets[n]or wish[n]or periods[n]
end
local function gNick(n)
return n and n:match("^[a-z][%w]*$")and not reserved(n)and not code({n})
end
local function greet(raw)
local s=norm(raw:gsub("\240\159[\128-\191][\128-\191]"," ")
:gsub("\226[\152\153\157][\128-\191]"," ")
:gsub("\239\184\143",""):gsub("\226\128\141","")
:gsub("([%w])[_%-]+%f[%w]","%1")
:gsub("À","a"):gsub("É","e"):gsub("ô","o"):gsub("Ô","o"))
if gCore(s)then return true end
local n,tail=s:match("^(%S+) (.+)$")
if gNick(n)and gCore(tail)then return true end
local head,last=s:match("^(.+) (%S+)$")
if gNick(last)and gCore(head)then return true end
local first,middle,rest=s:match("^(%S+) (%S+) (.+)$")
if greets[first]and gNick(middle)and gCore(first.." "..rest)then
return true end
return false
end
-- Narrow whole-message recruitment patterns; do not infer age from a nick.
local ageTargets={ragazza="f",ragazze="f",donna="f",donne="f",
ragazzo="m",ragazzi="m",uomo="m",uomini="m"}
local function ageKey(s,raw)
if not s:find(" eta",1,true)and not s:find("%d%d")then return end
if not raw:find("?",1,true)and not s:match("^cerco ")and not s:match("^cercasi ")then return end
s=s:gsub(" per favore$",""):gsub(" per piacere$",""):gsub(" please$","")
for _,p in ipairs({"esiste ","ci sta ","c e ","ce ","cerco ","cercasi "})do
if s:sub(1,#p)==p then s=s:sub(#p+1);break end
end
for _,p in ipairs({"una ","un ","nessuna ","nessuno ","qualche "})do
if s:sub(1,#p)==p then s=s:sub(#p+1);break end
end
local noun,tail=s:match("^(%S+) (.+)$")
local sex=ageTargets[noun]
if not sex then return end
if tail=="della mia eta"then return "AGE:"..sex..":self" end
local age=tail:match("^di (%d%d)$")or tail:match("^di (%d%d) anni$")
if age then return "AGE:"..sex..":"..age end
end
-- Explicit numeric gender codes and one locality; order of codes is irrelevant.
local function codeGeoKey(s)
if not s:find("%d%d")then return end
local w=words(s)
if w[1]=="cerco"or w[1]=="cercasi"then table.remove(w,1)end
if w[#w]=="prov"or w[#w]=="provincia"then table.remove(w)end
if #w<3 or #w>5 then return end
local loc=table.remove(w)
if not places[loc]then return end
local prep=table.remove(w)
if prep~="di"and prep~="da"and prep~="a"and prep~="in"and prep~="zona"then return end
local sex,n=w[1]:match("^([mf])(%d%d%d?%d?)$")
if not sex then return end
local seen,nums={[n]=true},{n}
for i=2,#w do
local v=w[i]
if v:sub(1,1)==sex then v=v:sub(2)end
if not v:match("^%d%d%d?%d?$")then return end
if not seen[v]then seen[v]=true;nums[#nums+1]=v end
end
table.sort(nums)
return "MCODE:GEO:"..sex..":"..table.concat(nums,",")..":"..(geo[loc]or loc)
end
local function classify(raw,s,w)
if raw:match("^%s*!")then return "ignore","BOT" end
s=s or normB(raw)
if s=="" then return "ignore","EMPTY" end
if greets[s]then return "ignore","GREETING" end
w=w or words(s)
if not s:find("[^%d ]")then
if raw:match("^%s*0%d%d?%s*[/%-]%s*0%d%d?%s*%??%s*$")then return "ad","NUMERIC" end
return "short","NUMERIC"
end
if #w==1 and(single[w[1]]or code(w)or
((w[1]=="f" or w[1]=="m")and raw:find("?",1,true)))then return "ad","SINGLE" end
if #w<2 then return "short","SHORT" end
if(w[1]=="ciao" or w[1]=="salve" or w[1]=="buongiorno" or w[1]=="buonasera")and not raw:find("?",1,true)then
local tail=s:sub(#w[1]+2):gsub("^a tutt[ie] ",""):gsub("^ragazz[ie] ",""):gsub("^da[l]?[l]?[aeio]? ",""):gsub("^di ","")
if places[tail]then return "ignore","GREETING" end
end
if ageKey(s,raw)then return "ad","AGE" end
if codeGeoKey(s)then return "ad","MCODE" end
if s=="mxm reale" or near(w,{mxm=true},meet,3)then return "ad","MXM" end
if near(w,people,contact,7)then return "ad","CONTACT" end
if near(w,people,places,6)then return "ad","GEO" end
if near(w,people,meet,7)then return "ad","MEET" end
if near(w,people,media,6)then return "ad","MEDIA" end
if w[1]=="chi" and has(w,places)then return "ad","WHO_GEO" end
if has(w,{ospito=true,ospitare=true})and has(w,places)then return "ad","HOST" end
if has(w,people)and(s:find("qualsiasi eta",1,true)or
s:find("qualunque eta",1,true))then return "ad","AGE" end
if near(w,people,chatWords,5)then
local explicit=w[1]=="cerco" or w[1]=="cercasi" or w[1]=="cerchiamo"
if code(w)and(has(w,{io=true})or explicit or
(not code({w[1]})and has(w,{per=true})and has(w,people)))then return "ad","MCODE" end
if #w<=8 and(near(w,chatTo,chatWords,5)or
has(w,{conoscenza=true,conoscere=true}))and
not(#w==2 and chatWords[w[1]]and not raw:find("?",1,true))then
return "ad","CHAT" end
if explicit and near(w,search,people,5)then return "ad","SEARCH" end
return "normal","NORMAL" end
if near(w,search,people,5)then return "ad","SEARCH" end
if code(w)and(w[1]=="io" or has(w,search)or
has(w,contact)or has(w,people))then return "ad","MCODE" end
if greet(raw)or s:match("^ciao da [%w_]+$")then return "ignore","GREETING" end
if #w<=2 then return "short","SHORT" end
if not s:find("[a-z]")then return "ignore","SYMBOLS" end
if raw:match("^%s*https?://")and #w<=4 then return "ignore","URL" end
return "normal","NORMAL"
end
local function context(e,raw,kind,rule)
if not e.mentions or not next(e.mentions)or kind=="ignore" then return kind,rule end
-- A verified nickname can look like a numeric gender code (e.g. M99).
-- Strip it only for whole-message greeting recognition, not ordinary ad parsing.
local greeting=raw:gsub("%S+",function(t)
local n=t:gsub("[,:;.!?]+$","")
if e.mentions[n]then return " " end
end)
if greeting~=raw and greet(greeting)then return "ignore","GREETING" end
local w=words(norm(raw))
local ad=has(w,search)or has(w,contact)or has(w,media)or has(w,meet)
or has(w,{io=true,per=true})
local prev=""
local clean=raw:gsub("%S+",function(t)
local n=t:gsub("[,:;.!?]+$","")
local v=words(normB(n))
local keep=false
for _,x in ipairs(v)do if reserved(x)or x:match("^%d+$")then keep=true end end
if code(v)and(ad or prev=="sono" or prev=="chiamo" or not code({n:lower()}))then keep=true end
prev=v[#v]or ""
if e.mentions[n]and not keep then return " " end
end)
if clean==raw then return kind,rule end
local k,r=classify(clean)
if kind=="ad" or k=="ignore" then return k,r end
return kind,rule
end
local fem=dict("f ragazza ragazze donna donne tipa tipe femmina femmine nessuna qualcuna coetanea coetanee")
local masc=dict("m ragazzo ragazzi uomo uomini tipo tipi maschio maschi nessuno qualcuno coetaneo coetanei")
local function adKey(rule,s,raw,w)
if rule=="AGE"then return ageKey(s,raw)or s end
if rule=="MCODE"then return codeGeoKey(s)or s end
w=w or words(s)
local f,m=has(w,fem),has(w,masc)
local target=f and(m and "both" or "f")or(m and "m" or "")
local first=w[1]or ""
local explicit=search[first]or people[first]or
((first=="una" or first=="un")and people[w[2]])or
(raw:find("?",1,true)and(has(w,{per=true,["in"]=true,zona=true})or #w<=4))
if not explicit then return s end
if rule=="CONTACT" and target~="" then return "CONTACT:"..target end
if rule=="GEO" or rule=="WHO_GEO" then
if first=="chi" and w[2]and not places[w[2]]and
not({di=true,da=true,dal=true,dalla=true,a=true,["in"]=true,zona=true})[w[2]]then return s end
local loc
for _,v in ipairs(w)do if places[v]then
local city=geo[v]or v
if loc and loc~=city then return s end
loc=city
end end
if loc then return "GEO:"..target..":"..loc end
end
return s
end
-- Whole-message forms only.
local micro={}
for k,v in pairs({
["~3m"]="ragazzi|ragazzi liceali|ragazzi giovani|coetanei|coetanei m|giovani",
["~3f"]="ragazza annoiata|ragazze giovani|coetanee|coetanee f",
["~2chat"]="due chiacchiere|una chiacchierata|due chiacchiere nessuno|chi vuole chattare|facciamo conoscenza|facciamo amicizia|voglia di parlare|cerco compagnia|chiacchierata",
["~3chat"]="compagnia|amicizia|conoscenza|parliamo|chiacchieriamo"
})do for x in v:gmatch("[^|]+")do micro[x]=k end end
local function microKey(e,s,raw)
if e.mentions and next(e.mentions)then return end
s=s:gsub("^ciao ",""):gsub("^sera ",""):gsub("^buonasera ",""):gsub("^salve ",""):gsub("^buongiorno ",""):gsub("^2 chiacchiere","due chiacchiere"):gsub(" 2 chiacchiere"," due chiacchiere")
local q=raw:find("?",1,true)
local a,b=s:match("^(%S+) (%S+)$")
if places[s]then return(q and "~3geo:" or "~4geo:")..(geo[s]or s)end
if a and((search[a]and places[b])or(places[a]and(b=="maturo" or b=="matura")))then
local v=places[a]and a or b
return "~3geo:"..(geo[v]or v)
end
if micro[s]and(s:find(" ",1,true)or q)then return micro[s],s=="giovani" end
local first,tail=s:match("^(%S+) (.+)$")
if first and(search[first]or people[first])then
tail=tail:gsub("^per ",""):gsub(" in privato$","")
if(micro[tail]and micro[tail]:sub(3)=="chat")or tail=="parlare" then return "~2chat" end
end
end
local function adBase(k)return k:sub(1,1)=="~" and "~"..k:sub(3)or k end
local function valid(s)
if type(s)~="string" or #s<1 or #s>256 or s:find("[%s%c,;|]")then
return "" end
return s:lower()
end
-- Per-event scalar projection; channels and account exceptions stay in SQLite.
local function config(server)
local row=api.storage.get("v4.config")
if not row then return nil end
local f={}for v in(row.."\t"):gmatch("(.-)\t")do f[#f+1]=v end
if #f~=17 or f[1]~=server or f[11]~=""or
(f[3]~="monitor" and f[3]~="live")then return nil end
local c={on=f[2]=="1",mode=f[3],epoch=tonumber(f[10]),
c=f[14]~="0",cLive=f[14]=="2",b2=f[15]~="0",b2Live=f[15]=="2",
cSince=tonumber(f[16]),b2Since=tonumber(f[17])}
if not c.epoch or not c.cSince or not c.b2Since then return nil end
return c
end
local function saveCfg(server,c)
-- Retired A/B1 positions are retained only in the host migration wire.
return pcall(api.storage.set,"v4.config.write",table.concat({server,c.on and 1 or 0,c.mode,
0,0,75,15,2,3,c.epoch,"",30,3,c.cLive and 2 or c.c and 1 or 0,c.b2Live and 2 or c.b2 and 1 or 0,
c.cSince or 0,c.b2Since or 0},"\t"))
end
-- Identity is event-local; all history and diagnostic aliases belong to the host.
local native={revision={},ok=0,direct=0,missing=0,changes=0}
-- C forms are classified here; all historical counts are provided by the host.
local cForms,cNames={},{"YOUNG","MEN","WOMEN","PRIVATE"}
for i,forms in ipairs({
"ragazzi|ragazzi liceali|ragazzi giovani|giovani|liceali",
"m|uomini|maschi",
"f|ragazze|donne|femmine",
"chi in privato|qualcuno in privato|chi vuole parlare in privato|qualcuno per privato"
})do
local j=0
for v in forms:gmatch("[^|]+")do j=j+1;cForms[v]={i,j}end
end
-- Only the verified native event is needed to evaluate a sender.
function native.parse(e)
local raw=e.sender and e.sender.archive_identity
if not raw then return nil end
local gen,rev,instance,node,flags,ids=raw:match("^native|(%d+)|(%d+)|([%w%-]*)|(%d+)|(%d+)|([%d,]*)$")
if not gen or #instance~=36 or node=="0"or ids==""then return nil end
local direct=flags=="4"
if direct and ids~=node then return nil end
local count,set=0,{}
for id in ids:gmatch("%d+")do
if set[id]or count>=64 then return nil end
set[id]=true;count=count+1
end
if not set[node]then return nil end
return gen..":"..rev,direct
end
function native.observe(e)
local revision,direct=native.parse(e)
if not revision then native.missing=native.missing+1;return nil end
local previous=native.revision[e.server]
if previous and previous~=revision then native.changes=native.changes+1 end
native.revision[e.server]=revision
if direct then native.direct=native.direct+1 else native.ok=native.ok+1 end
return true
end
local function identify(e,g)
local u=e.sender
if not u or u.nick~=e.nick then return nil,"UNKNOWN" end
local prefix=u.prefix or ""
if prefix~="" and prefix~="+" then return nil,"PROTECTED" end
local account=valid(u.account)
if account~="" and account~="*" and account~="0" and
(account=="micaela" or api.storage.get("v4.whitelisted")=="1")then return nil,"WHITELIST" end
if not g then return nil,"NO_HOST" end
return g
end
-- Only the host can select and update the verified sender's infraction.
function native.history(now)
local raw=api.storage.get("v4.infraction")
local level,at
if raw then level,at=raw:match("^(%d+),(%d+)$")end
level,at=tonumber(level),tonumber(at)
if not level or level>5 or not at or at>now or
(level==0 and at~=0)or(level>0 and(now-at>=TTL or at==0))then return nil end
return level,at
end
function native.save(level)
return pcall(api.storage.set,"v4.infraction.record",tostring(level))
end
local function hasVoice(e)
return e.sender and e.sender.prefix=="+" or false
end
local function needsBan(e)
local account=valid(e.sender and e.sender.account)
return hasVoice(e)or(account~="" and account~="*" and account~="0")
end
local function action(e,level)
if level==1 then return "avviso" end
if level==5 or(level==4 and needsBan(e))then return "tbankick" end
return "tmute"
end
local function sanction(e,level,engine)
local problem=engine=="C"and "messaggi ripetuti" or "annunci ripetuti"
local ch,nick=e.channel,e.nick
if level==1 then
api.pm(nick,"Ciao "..nick..", su "..ch.." sono stati rilevati "..
problem..". Evita altre ripetizioni.")
return
end
local ban=action(e,level)=="tbankick"
local duration=({"","2m","15m","3h","24h"})[level]
local time=({"","2 minuti","15 minuti","3 ore","24 ore"})[level]
local msg="Su "..ch.." continuano "..problem..". E' stato richiesto un "..
(ban and "ban" or "mute").." di "..time.."."
if ban then msg=msg.." E' stata richiesta anche l'espulsione."
elseif hasVoice(e)then msg=msg.." Verra' rimosso anche il voice." end
if level==4 then msg=msg.." Alla prossima infrazione: ban di 24 ore."
elseif level==5 then msg=msg.." Per errori contatta un operatore." end
api.pm(nick,msg)
if ban then
api.tban(ch,nick,duration)
api.kick(ch,nick,"Messaggi ripetuti")
else
api.tmute(ch,nick,duration)
if hasVoice(e)then api.mode(ch,nick,"-v")end
end
end
-- One event-local statistic action, committed with the watchdog and infraction.
local function statRec(e,now,label,level)
local k=label=="monitor" and 7 or label=="avviso" and 1 or
label=="tmute" and level or label=="tbankick" and(level==4 and 5 or 6)
if k then api.storage.set("v4.stats.record",tostring(k))end
end
local function statShow()
local result=api.storage.get("v4.stats.result")
api.show("AutoMod V4",result or "Statistiche native non disponibili; aggiornare TIARCA")
end
local function detected(e,id,engine,rule,pct,now,c,score,lim,count,refs)
local level,bestAt=native.history(now)
if level==nil then api.log("V4: archivio identita/storico non leggibile; moderazione sospesa");return end
local nextLev=math.min(5,level+1)
local apply=c.mode=="live" and(level<5 or now-(bestAt or now)>=10)
if apply and not native.save(nextLev)then
api.log("V4: storico nativo non scrivibile; moderazione sospesa");return
end
local label=c.mode=="live" and(apply and action(e,nextLev)or "escalation")or "monitor"
local line=string.format("AutoModV4 %s/%s %s %.1f%% infrazione %d (%s) motore %s",
e.server:sub(1,8),e.channel,e.nick,pct,nextLev,label,engine)..
string.format(" rule %s score %d threshold %d count %d refs %s",rule,score,
lim,count,refs)
api.log(line)
api.log(string.format("WatchdogV4 %s %s/%s %s %s score=%d",
engine,e.server:sub(1,8),e.channel,e.nick,rule,score))
if apply then sanction(e,nextLev,engine)end
statRec(e,now,label,nextLev)
end
local function slowReport(e,id,now,engine,rule,hits,total,lim,pending)
if pending then
-- B2 is evaluated before C. One live decision per triggering message.
if not pending[1]then pending[1]={engine,rule,100*hits/total,hits,lim}end
return
end
local line=string.format("AutoModV4 %s/%s %s %.1f%% infrazione 0 (monitor) motore %s rule %s score %d threshold %d count %d refs -",
e.server:sub(1,8),e.channel,e.nick,100*hits/total,engine,rule,hits,lim,hits)
api.log(line)
end
-- B2/C share the common classification and native sample history.
local slowGeo={teramana="teramo",teramano="teramo",teramani="teramo",teramane="teramo"}
local slowGeoWords=dict("chi e di da dal dalla dalle del della dei degli delle in a zona qualcuna qualcuno qualche qualke nessuna nessuno f m donna donne uomo uomini ragazza ragazze ragazzo ragazzi provincia prov")
local slowSocial=dict("rieccomi eccomi tornato tornata ritornato ritornata caduto caduta rientrato rientrata oi ohi hey ehi we wee weee miao bau")
local function slowIgnored(raw,s)
if greet(raw)or greets[s]or slowSocial[s]or s=="hey la"or s=="ehi la"or s=="oi oi"or s=="buona domenica"or s=="buon sabato"then return true end
local tail=s:match("^ciao da (.+)$")or s:match("^salve da (.+)$")or s:match("^buonasera da (.+)$")or s:match("^buongiorno da (.+)$")
if tail and (places[tail]or slowGeo[tail])then return true end
if s:match("^buona domenica a t[ue]tt[ie]$")or s:match("^buon sabato a t[ue]tt[ie]$")then return true end
local z=s:gsub("\240\159[\128-\191][\128-\191]",""):gsub("\226[\152\153\157][\128-\191]",""):gsub("\239\184\143",""):gsub("%s+$","")
if slowSocial[z]then return true end
if #words(z)==1 and (z:match("^we+%s*$")or z:match("^oi+%s*$")or z:match("^cia+o+%s*$"))then return true end
return false
end
local function slowAd(e,s,raw,toks,kind,rule)
if has(toks,{domanda=true,informazione=true,informazioni=true,aiuto=true})then return nil end
local q=s:gsub("^ci sono ","")
local ww=words(q)
if #ww<=8 then
local loc,ok=nil,true
for _,v in ipairs(ww)do
local city=slowGeo[v]or(places[v]and(geo[v]or v))
if city then if loc and loc~=city then ok=false end;loc=city
elseif not slowGeoWords[v]then ok=false end
end
if ok and loc then return "GEO:"..loc end
end
local nums=s:gsub("^bro ",""):gsub("^coetanei ",""):gsub("^coetanee ","")
local n,m=nums:match("^(0%d%d?) (0%d%d?)$")
if n and m and raw:match("[/%-]")then return "NUM:"..n..":"..m end
if kind=="ad"then return "AD:"..adKey(rule,s,raw,toks)end
local mk=microKey(e,s,raw)
if mk then return "MICRO:"..adBase(mk)end
end
-- Additional whole-message B2 forms only; C classification is unchanged.
local b2Forms={
 ["chi fa 2 chiacchiere"]="MICRO:~chat",["chi fa due chiacchiere"]="MICRO:~chat",
 ["chi vuole fare una chiacchierata"]="MICRO:~chat",["chi per chattare"]="MICRO:~chat",
 ["una ragazza per due chiacchiere"]="B2_CHAT:f",["ragazze per parlare un po"]="B2_CHAT:f",
 ["qualcuna matura per amicizia"]="B2_FRIEND:f:adult",
 ["chi sposata o separata"]="B2_STATUS:f",["chi della mia zona"]="B2_ZONE:self"
}
local function b2Ad(e,s,key)
 if key then return key end
 if e.mentions and next(e.mentions)then return nil end
 return b2Forms[(s:gsub("chiacchere","chiacchiere"))]
end
local function fingerprint(s)
local h=0xcbf29ce484222325
for i=1,#s do h=(h ~ s:byte(i))*0x100000001b3 end
return h
end
local function bit(v)return v and 1 or 0 end
-- First pass: classify only. No detector state, logs or sanctions are mutated.
local function slowDescribe(e,now,raw,s,toks,kind,rule,c)
local slow=not slowIgnored(raw,s)
local key=slow and slowAd(e,s,raw,toks,kind,rule)
local bkey=slow and b2Ad(e,s,key)
local ordinary=slow and not key and kind=="normal"and #toks>=3
local bOrdinary=slow and not bkey and kind=="normal"and #toks>=3
local form=c.c and not(e.mentions and next(e.mentions))and cForms[s]
if form and #toks==1 and not raw:find("?",1,true)then form=nil end
local familyTalk=c.c and not form and kind=="normal"and #toks>=3 and not microKey(e,s,raw)
local talk=ordinary or familyTalk
if not slow and not form and not talk then return nil end
local description=table.concat({bit(slow),slow and fingerprint(s)or 0,
bkey and fingerprint(bkey)or 0,bit(ordinary)+2*bit(bOrdinary),bit(key),
form and form[1]or 0,form and form[2]or 0,bit(talk),
math.max(0,math.min(now,c.cSince or 0)),math.max(0,math.min(now,c.b2Since or 0)),
bit(c.c),bit(c.b2)},",")
return {wire=description,slow=slow,key=key,bkey=bkey,ordinary=ordinary,form=form}
end

-- Second pass: use the fixed-size sufficient statistics of all retained
-- samples. Thresholds, cooldowns and B2-before-C precedence stay in Lua.
local function slowDecide(e,id,now,c,d,raw,pending)
local v={}
for item in raw:gmatch("[^,]+")do v[#v+1]=tonumber(item)end
if #v~=30 then error("V4: statistiche campioni non valide")end
local bReport,cReport=false,false
if d.slow and v[13]==0 and c.b2 and d.bkey and (v[6]==0 or now-v[6]>=300)then
local hits,total,first,n=v[1],v[2],v[3],v[4]
local lim=(n==0 and 3 or n==1 and 4 or n<5 and 5 or 6)+v[5]
if hits>=lim and hits*4>=total*3 and now-first>=300 then
bReport=true
slowReport(e,id,now,"B2","B2_HOUR",hits,total,lim,c.b2Live and pending)
end
end
if d.slow and v[13]==0 and c.c and (d.key or d.ordinary)and
(v[11]==0 or now-v[11]>=300)then
local hits,total,first=v[7],v[8],v[9]
if v[10]==0 and hits>=4 and hits*5>=total*4 and now-first>=900 then
cReport=true
slowReport(e,id,now,"C","C_EXACT_SIX",hits,total,4,c.cLive and pending)
end
end
if c.c and d.form and v[14]==0 and not cReport and
(v[11]==0 or now-v[11]>=300)then
local windows={{300,"FAST"},{3600,"HOUR"},{21600,"SIX"},{TTL,"DAY"}}
for i,w in ipairs(windows)do
if v[12]==0 or now-v[12]>w[1]then
local j=15+(i-1)*4
local hits,total,first,diversity=v[j],v[j+1],v[j+2],v[j+3]
local threshold=diversity>=2 and 3 or 5
if hits>=threshold and hits*100>=80*total and
(diversity>=2 or now-first>900)then
cReport=true
slowReport(e,id,now,"C","C_"..cNames[d.form[1]].."_"..w[2],
hits,total,threshold,c.cLive and pending)
break
end
end
end
end
api.storage.set("v4.sample.done",bit(bReport)..","..bit(cReport))
end
api.on("message",function(e)
if e.message_type~="normal" or not e.channel or
not e.channel:match("^[#&+!]")or not e.nick then return end
local c=config(e.server)
if not c or not c.on or api.storage.get("v4.channel")~="1"or(not c.c and not c.b2)then return end
local now=tonumber(e.timestamp)or 0
if now<=0 then return end
local raw=e.text or ""
local text=normB(raw)
local toks=words(text)
local kind,rule=classify(raw,text,toks)
kind,rule=context(e,raw,kind,rule)
local sample
local result=api.storage.get("v4.sample.result")
if kind~="ignore"and native.parse(e)and identify(e,true)then
sample=slowDescribe(e,now,raw,text,toks,kind,rule,c)
if sample and not result then
api.storage.set("v4.sample.request",sample.wire)
return
end
end
local obs=native.observe(e)
if kind=="ignore"then return end
if not sample then
if result then error("V4: campione senza mittente verificato")end
return
end
local ci=identify(e,obs)
if not ci or not result then error("V4: campioni nativi non disponibili")end
local pending
if c.mode=="live"and(c.b2Live or c.cLive)then pending={}end
slowDecide(e,ci,now,c,sample,result,pending)
if pending and pending[1]then
local d=pending[1]
detected(e,ci,d[1],d[2],d[3],now,c,d[4],d[5],d[4],"-")
end
end)
api.on("timer",function(e)
if not config(e.server)then api.log("V4: config non leggibile");return end
local now=tonumber(e.timestamp)or 0
local p=pend[e.server]
if p and now-(tonumber(p.at)or 0)>60 then pend[e.server]=nil end
end)
local function show(s)api.show("AutoMod V4",s)end
local function slowMode(c,engine)
if not c[engine]then return "OFF" end
if not c[engine.."Live"]then return "MONITOR" end
return c.mode=="live" and "LIVE" or "MONITOR (modo globale; motore impostato su LIVE)"
end
local function help(topic)
if topic=="" or topic=="generale" then
show("/lua mod stato | on | off | modo monitor|live | canali add|drop #canale | canali list [pagina] | close | reset")
show("Guide: motori, whitelist, azioni, stats; /lua mod identita (motore nativo)")
show("/lua mod stats [oggi|ieri|1d|7d|30d|all] [#canale] [utc]")
elseif topic=="motori" then
show("motore b2|c live|monitor|off")
show("B2: annunci equivalenti, almeno 5 minuti, concentrazione 75%; C: ripetizioni esatte e famiglie comportamentali.")
elseif topic=="whitelist" then
show("/lua mod whitelist add NICK [#canale] | drop NICK | list [pagina]")
elseif topic=="azioni" then
show("Escalation 24h: avviso; mute 2m e 15m; 3h ban+kick per account o +v, altrimenti mute; ban+kick 24h.")
else show("Argomenti: motori, whitelist, azioni")end
end
api.on("command",function(e)
local raw=e.text or ""
local op,rest=raw:match("^%s*mod%s+(%S+)%s*(.-)%s*$")
if not op then if raw:match("^%s*mod%s*$")then help("")end;return end
if op=="help" then help(rest);return end
if op=="close" and rest=="" then api.close_pms();return end
if op=="stats" then statShow();return end
if op=="identita" and rest=="" then
show(string.format("Identity native: %s; complete %d; direct-only %d; missing %d; revision changes %d",native.revision[e.server]and "ON"or "ATTESA",native.ok,native.direct,native.missing,native.changes));return end
local c=config(e.server)
if not c then show("Archivio indisponibile; moderazione sospesa");return end
if op=="stato" then
local n=tonumber(api.storage.get("v4.channel.count"))or 0
show(string.format("%s; modo %s; canali %d",c.on and "ON" or "OFF",c.mode,n))
show("Motore B2: "..slowMode(c,"b2").."; campioni SQLite")
show("Motore C: "..slowMode(c,"c").."; campioni SQLite")
return
end
local old={}
for field,value in pairs(c)do old[field]=value end
local function finish()
if saveCfg(e.server,c)then show("Configurazione aggiornata")else
show("Modifica annullata: salvataggio fallito")end
end
if(op=="on" or op=="off")and rest=="" then
c.on=op=="on";finish()
elseif op=="modo" and(rest=="monitor" or rest=="live")then
c.mode=rest;finish()
elseif op=="motore" then
local group,value=rest:match("^(%S+)%s+(%S+)$")
if group=="antispam"then group="c" end
if group=="b2" or group=="c" then
if value~="live" and value~="monitor" and value~="off" and value~="on"then
show("Uso: /lua mod motore "..group.." live|monitor|off");return end
local live=group.."Live"
c[group]=value~="off"
c[live]=value=="live"
if c[group]~=old[group] or c[live]~=(old[live]or false)then
c[group.."Since"]=tonumber(e.timestamp)or 0
end
if not saveCfg(e.server,c)then show("Modifica annullata: salvataggio fallito");return end
show("Motore "..group:upper()..": "..slowMode(c,group))
return
end
show("Motori disponibili: b2 e c (live|monitor|off); A e B1 rimossi")
elseif op=="parametro" then
show("Parametri A/B1 rimossi; /lua mod help motori")
elseif op=="canali" then
if rest=="list"or rest:match("^list%s+%d+$")then
show(api.storage.get("v4.config.list")or "Elenco indisponibile");return
end
local action,ch=rest:match("^(%S+)%s+(%S+)$")
if(action~="add" and action~="drop")or not ch or
not ch:match("^[#&+!][^,%s:%c]+$")or #ch>64 then
show("Uso: /lua mod canali add|drop #canale");return end
if pcall(api.storage.set,"v4.channel."..action,ch:lower())then show("Configurazione aggiornata")
else show("Modifica annullata: salvataggio fallito")end
elseif op=="whitelist" then
if rest=="list"or rest:match("^list%s+%d+$")then
show(api.storage.get("v4.config.list")or "Elenco indisponibile");return
end
local task,nick,ch=rest:match("^(%S+)%s+(%S+)%s*(.-)$")
if(task~="add" and task~="drop")or not nick or #nick>64 or
(task=="drop" and ch~="")then
show("Uso: /lua mod whitelist add NICK [#canale] | drop NICK | list [pagina]");return
end
pend[e.server]=nil
if task=="drop" then
if api.storage.get("v4.whitelist.present")~="1"then show("Nickname non presente");return end
if not pcall(api.storage.set,"v4.whitelist.drop",nick:lower())then show("Errore salvataggio")
else show("Esclusione rimossa")end
return
end
local src=e.channel or ""
if ch=="" then
if src~="" then ch=src
else
ch=api.storage.get("v4.channel.only")or ""
if ch==""then show("Indicare #canale dopo il nick");return end
end
end
if api.storage.get("v4.channel")~="1"or(src~="" and src:lower()~=ch:lower())then
show("Indicare un canale monitorato");return end
seq=seq+1
local token="v4w"..seq
local ok=pcall(api.get_user,ch,nick,token)
if not ok then show("Ricerca identita indisponibile");return end
pend[e.server]={token=token,nick=nick,channel=ch:lower(),at=e.timestamp}
show("Ricerca account in corso")
elseif op=="reset" and rest=="" then
pend[e.server]=nil
c.epoch=c.epoch+1
if saveCfg(e.server,c)then
native.ok=0;native.direct=0;native.missing=0;native.changes=0
show("Cronologia ed escalation azzerate")
else c.epoch=old.epoch;show("Reset non riuscito")end
else show("Comando ignoto: /lua mod help")end
end)
api.on("identity",function(e)
local p=pend[e.server]
if not p or e.token~=p.token or e.query~="user" then return end
pend[e.server]=nil
if not config(e.server)or api.storage.get("v4.channel")~="1"then return end
local u=e.user
local account=u and u.account_known and valid(u.account)or ""
if e.status~="ok" or not u or u.nick:lower()~=p.nick:lower()or
e.channel:lower()~=p.channel or account=="" or account=="*" or account=="0" then
show("Account NickServ non verificato");return end
if not pcall(api.storage.set,"v4.whitelist.add",account.."\t"..p.nick:lower())then show("Errore salvataggio")
else show("Whitelist aggiornata: "..p.nick.." ("..account..")")end
end)
