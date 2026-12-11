local api=tiarca
local TTL,SHARDS=86400,20
local RAPID,MAX_B,MAX_A=30,6,5
local ranges={similarity={50,100},minutes={1,120},credit={0,3},minwords={3,12},rapid={0,120},occ={2,6}}
local params={somiglianza="similarity",soglia="similarity",finestra="minutes",
minuti="minutes",credito="credit",minparole="minwords",raffica="rapid",occorrenze="occ"}
local cfgs,allow,unres,cursor={},{},{},{}
local loaded,failed=false,false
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
local function similar(a,b)
local wa,wb=words(a),words(b)
if #wa==0 or #wb==0 then return 0 end
local cnt,shared={},0
for _,v in ipairs(wa)do cnt[v]=(cnt[v]or 0)+1 end
for _,v in ipairs(wb)do if(cnt[v]or 0)>0 then
cnt[v]=cnt[v]-1;shared=shared+1 end end
return 200*shared/(#wa+#wb)
end
local function adLimit(rule,toks)
if rule=="WHO_GEO" or(rule=="SINGLE" and not code(toks))or
(rule=="CHAT" and not has(toks,chatTo))then return 3 end
return 2
end
local function config(server)
local c=cfgs[server]
if not c then c={on=true,a=true,b=true,c=true,b2=true,mode="monitor",channels={},
similarity=75,minutes=15,credit=2,minwords=3,epoch=1,rapid=RAPID,occ=3}
cfgs[server]=c end
return c
end
local function valid(s)
if type(s)~="string" or #s<1 or #s>256 or s:find("[%s%c,;|]")then
return "" end
return s:lower()
end
local function shard(key)
local n=0 for i=1,#key do n=(n*33+key:byte(i))%SHARDS end
return n
end
local function shardKey(n)return string.format("v4.s%02d",n)end
local function eachline(s)
local out={}for line in(s or ""):gmatch("[^\n]+")do out[#out+1]=line end
return out
end
local function savePart(n,hist)
local rows={}
for key,r in pairs(hist)do
rows[#rows+1]=key.."\t"..r.level.."\t"..r.at.."\t"..r.epoch
end
table.sort(rows)
local raw=table.concat(rows,"\n")
if #raw>8192 then return false,"shard pieno (8192 byte)" end
if raw=="" then return pcall(api.storage.delete,shardKey(n))end
return pcall(api.storage.set,shardKey(n),raw)
end
local function saveCfg()
local rows={}
for server,c in pairs(cfgs)do
local channels={}for ch in pairs(c.channels)do channels[#channels+1]=ch end
table.sort(channels)
local row=table.concat({server,c.on and 1 or 0,c.mode,
c.a and 1 or 0,c.b and 1 or 0,c.similarity,c.minutes,
c.credit,c.minwords,c.epoch,table.concat(channels,",")},"\t")
rows[#rows+1]=row.."\t"..c.rapid.."\t"..c.occ.."\t"..(c.cLive and 2 or c.c and 1 or 0).."\t"..(c.b2Live and 2 or c.b2 and 1 or 0)
end
table.sort(rows)
local raw=table.concat(rows,"\n")
if #raw>8192 or raw=="" then return false end
return pcall(api.storage.set,"v4.cfg",raw)
end
local function saveWL()
local rows={}for key,nick in pairs(allow)do rows[#rows+1]=key.."\t"..nick end
table.sort(rows)
local raw=table.concat(rows,"\n")
if #raw>8192 then return false end
if raw=="" then return pcall(api.storage.delete,"v4.allow")end
return pcall(api.storage.set,"v4.allow",raw)
end
local function load()
if loaded then return true end
if failed then return false end
cfgs,allow={},{}
local ok,cfg=pcall(api.storage.get,"v4.cfg")
if not ok then failed=true;return false end
for _,line in ipairs(eachline(cfg))do
local f={}for v in(line.."\t"):gmatch("(.-)\t")do f[#f+1]=v end
if(#f<11 or #f>15)or(f[3]~="monitor" and f[3]~="live")then
failed=true;return false end
local c=config(f[1])
c.on=f[2]=="1";c.mode=f[3];c.a=f[4]=="1";c.b=f[5]=="1"
c.similarity=tonumber(f[6]);c.minutes=tonumber(f[7])
c.credit=tonumber(f[8]);c.minwords=tonumber(f[9])
c.epoch=tonumber(f[10])
if f[12]then c.rapid=tonumber(f[12])end
if f[13]then c.occ=tonumber(f[13])end
if f[14]then
if f[14]~="0" and f[14]~="1" and f[14]~="2" then failed=true;return false end
c.c=f[14]~="0"
c.cLive=f[14]=="2"
end
if f[15]then
if f[15]~="0" and f[15]~="1" and f[15]~="2" then failed=true;return false end
c.b2=f[15]~="0"
c.b2Live=f[15]=="2"
end
for field,limits in pairs(ranges)do
local n=c[field]
if not n or n<limits[1]or n>limits[2]then failed=true;return false end
end
if not c.epoch then failed=true;return false end
for ch in f[11]:gmatch("[^,]+")do c.channels[ch]=true end
end
local good,raw=pcall(api.storage.get,"v4.allow")
if not good then failed=true;return false end
for _,line in ipairs(eachline(raw))do
local key,nick=line:match("^([^\t]+)\t([^\t]+)$")
if not key then failed=true;return false end
allow[key]=nick
end
loaded=true;return true
end
local function readShard(i,filter)
local hist={}
local seen=filter and{}or hist
local yes,part=pcall(api.storage.get,shardKey(i))
if yes then
for line in(part or ""):gmatch("[^\n]+")do
local key,lev,at,epoch=line:match("^([^\t]+)\t(%d+)\t(%d+)\t(%d+)$")
lev=tonumber(lev)
if not key or seen[key]or shard(key)~=i or lev<1 or lev>5 then
yes=false;break end
seen[key]=true
if not filter or filter[key]then hist[key]={level=lev,at=tonumber(at),epoch=tonumber(epoch)}end
end
end
if yes then return hist end
api.log("V4: archivio non leggibile; moderazione sospesa per blocco "..i)
end
local genIdent=dict("guest webirc android user ident unknown anonymous irccloud mibbit")
local genHost=dict("localhost services.simosnap.com bot.simosnap.com * 0 unknown 0.0.0.0 127.0.0.1 ::1")
local MAX_G,MAX_K,MAX_N,LINK_N=1024,24,8,6
local graph,nets={},{}
local graphN=0
local native={mode={},revision={},ok=0,missing=0,restarts=0,migrated=0}
-- Separate sparse samples avoid expanding every identity array from 8 to 16 slots.
local slowN,slowSamples,slowSkipped=0,{},{}
local slowPaused,slowGap=false,0
-- Independent B2 conversation timestamp, bounded by the identity graph.
local b2Talk={}
local function slowForget(g)
if slowSamples[g]then slowSamples[g]=nil;slowN=slowN-1 end
slowSkipped[g]=nil
end
local function slowReady(now)
-- Older APKs lack the read-only heap counter. Do not risk their watchdog.
if not api.heap_bytes then slowPaused=true;slowGap=now;return false end
local used=api.heap_bytes()
if used>=1400*1024 then
if not slowPaused then
slowSamples,slowSkipped,slowN={},{},0
slowPaused=true
end
end
if slowPaused then
if used<=1200*1024 then slowPaused=false
else slowGap=math.max(slowGap,now);return false end
end
return true
end
local GI,GN,GL,GK,GA,GW=1,2,3,4,5,6
local HS,HL,HR,HA=1,2,3,4
local function distinct(i)
return #i>=5 and not genIdent[i]
end
local function provider(h)
if not h:match("^simosnap%-")or h:match("%.ip$")then return nil end
local suffix=h:match("^[^.]+%.(.+)$")
if not suffix or not suffix:find("%.")then return nil end
return suffix:match("([^.]+%.co%.uk)$")or suffix:match("([^.]+%.com%.au)$")or
suffix:match("([^.]+%.[^.]+)$")
end
local function okNick(n)
return n~="" and not n:match("^guest[%d_%-]*$")and
not n:match("^utente[%d_%-]*$")and not n:match("^user[%d_%-]*$")and
not n:match("^ospite[%d_%-]*$")
end
local function network(server)
local n=nets[server]
if not n then n={server=server,index={},active={}};nets[server]=n end
return n
end
local function ni(g,k)
local a=g[GA]
for i=1,#a,3 do if a[i]:lower()==k then return i end end
end
local function forget(g)
if not graph[g]then return end
local n=g[GN]
for i=1,#g[GK],2 do local k=g[GK][i];if n.index[k]==g then n.index[k]=nil end end
for i=1,#g[GA],3 do
local k=g[GA][i]:lower()
if n.active[k]==g then n.active[k]=nil end
end
slowForget(g);b2Talk[g]=nil
graph[g]=nil;graphN=graphN-1
g[GK]=nil;g[GA]=nil;g[GW]=nil;g[7]=nil;g[8]=nil;g[9]=nil
end
local function addName(g,n,at)
local k=valid(n)
if k=="" or #n>64 or n:find("[/:]")then return end
local a=g[GA]
local i=ni(g,k)
if i then
if at>a[i+1]then a[i],a[i+1]=n,at end
return i
end
i=#a+1
if #a>=MAX_N*3 then
i=1
for j=4,#a,3 do if a[j+1]<a[i+1]then i=j end end
if a[i+1]>at then return end
local old=a[i]:lower()
if g[GN].active[old]==g then g[GN].active[old]=nil end
end
a[i],a[i+1],a[i+2]=n,at,false
return i
end
local function attach(g,k,at)
local index,a=g[GN].index,g[GK]
local eld
for i=1,#a,2 do
if a[i]==k then a[i+1]=math.max(a[i+1],at);index[k]=g;return end
if a[i]~=g[GI]and(not eld or a[i+1]<a[eld+1])then eld=i end
end
local i=#a+1
if #a>=MAX_K*2 and eld then
if a[eld+1]>at then return end
if index[a[eld]]==g then index[a[eld]]=nil end
i=eld
end
a[i],a[i+1]=k,at;index[k]=g
end
local K,T,N,S,P,F=1,2,3,4,5,6
local sess,sessId={},{}
local function ref(s)
if not s or s=="" then return false end
local p,n=s:match("^([%w%-]+):(%d+)$")
if p then
local i=sessId[p]
if not i and #sess<32 then i=#sess+1;sess[i]=p;sessId[p]=i end
if i then return string.char(i)..n end
end
return "\0"..s
end
local function unref(s)
if not s then return "-" end
local i=s:byte(1)
if i==0 then return s:sub(2)end
return sess[i]..":"..s:sub(2)
end
local fmt="<I8I8I8s2s2s2"
local function pack(g,ad)
return string.pack(fmt,g[T],g[N],ad and g[F]or(g[F]and 1 or 0),g[K],g[S]or "",g[P]or "")
end
local function unpackR(v,ad)
local t,n,f,k,r,p=string.unpack(fmt,v)
return{k,t,n,r~="" and r or false,p~="" and p or false,ad and f or f==1}
end
local function unlist(s)
local a,i={},1
while s and i<=#s do
local v;v,i=string.unpack("<s2",s,i);a[#a+1]=v
end
return a
end
local function plist(a)
for i,v in ipairs(a)do a[i]=string.pack("<s2",v)end
return table.concat(a)
end
local function mergeRefs(a,b,now,win,cap,ads)
local all,by={},{}
for _,list in ipairs({unlist(a),unlist(b)})do
for _,v in ipairs(list)do
local g=unpackR(v,ads)
if now>=g[T]and now-(ads and g[F]or g[T])<=win then
local key=ads and adBase(g[K])or g[K]
local p=by[key]
if not p then by[key]=g;all[#all+1]=g
else
if ads and g[K]<p[K]then p[K]=g[K]end
local latest,older=g,p
if p[T]>g[T]then latest,older=p,g end
local same=latest[S]and latest[S]==older[S]
local count=same and math.max(p[N],g[N])or p[N]+g[N]
local prev=latest[P]or(not same and older[S])or false
local first=ads and math.min(p[F],g[F])or latest[F]
p[N],p[P],p[S],p[T],p[F]=count,prev,latest[S],latest[T],first
end
end
end
end
table.sort(all,function(x,y)return x[T]>y[T]end)
while #all>cap do table.remove(all)end
for i,g in ipairs(all)do all[i]=pack(g,ads)end
return plist(all)
end
-- C stores at most sixteen compact timestamp/family/form observations per identity.
-- Conversation and report cooldown are separate from A/B watchdogs.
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
local C_FMT,C_LEN,C_MAX="<I8BB",10,16
local function cRows(raw,now,out)
for at=1,#(raw or ""),C_LEN do
local t,f,v=string.unpack(C_FMT,raw,at)
if t<=now and now-t<=TTL then out[#out+1]={t,f,v}end
end
end
local function cPack(rows)
table.sort(rows,function(a,b)
if a[1]~=b[1]then return a[1]<b[1]end
if a[2]~=b[2]then return a[2]<b[2]end
return a[3]<b[3]end)
local out,last={},nil
for _,r in ipairs(rows)do
local p=string.pack(C_FMT,r[1],r[2],r[3])
if p~=last then
out[#out+1]=p;last=p
if #out>C_MAX then table.remove(out,1)end
end
end
return #out>0 and table.concat(out)or nil
end
local function cMerge(a,b,now)
if b[7]then
local rows={}
cRows(a[7],now,rows);cRows(b[7],now,rows)
a[7]=cPack(rows)
end
a[8]=math.max(a[8]or 0,b[8]or 0)
a[9]=math.max(a[9]or 0,b[9]or 0)
end
local function merge(a,b,now,win)
if a==b then return a end
if a[GL]<b[GL]then a,b=b,a end
cMerge(a,b,now)
b2Talk[a]=math.max(b2Talk[a]or 0,b2Talk[b]or 0)
-- An identity merge can duplicate or omit observations. Abstain until the window is complete.
if slowSamples[a]or slowSamples[b]or slowSkipped[a]or slowSkipped[b]then
slowForget(a);slowForget(b)
if not slowPaused then slowSkipped[a]=now end
end
if b[GW]then
for ch,h in pairs(b[GW])do
if now>=h[HL]and now-h[HL]<=win then
if not a[GW]then a[GW]={}end
local x=a[GW][ch]
if not x or now<x[HL]or now-x[HL]>win then a[GW][ch]=h
else
x[HS]=math.max(x[HS],h[HS])
x[HL]=math.max(x[HL],h[HL])
x[5]=math.max(x[5]or 0,h[5]or 0)
x[6]=x[6]or h[6]
x[HR]=mergeRefs(x[HR],h[HR],now,win,MAX_A,false)
x[HA]=mergeRefs(x[HA],h[HA],now,win,MAX_B,true)
end
end
end
end
local index,active=a[GN].index,a[GN].active
for i=1,#b[GK],2 do
local k,t=b[GK][i],b[GK][i+1]
if index[k]==b then index[k]=nil end
attach(a,k,t)
end
for i=1,#b[GA],3 do
local k=b[GA][i]:lower()
local live=active[k]==b
if live then active[k]=nil end
local dst=addName(a,b[GA][i],b[GA][i+1])
if live and dst then a[GA][dst+2]=b[GA][i+2];active[k]=a end
end
forget(b)
a[GL]=math.max(a[GL],b[GL])
return a
end
-- Native recognition never writes or follows the old Lua identity index.
-- A watchdog group is volatile detector state, not a persistent identity.
function native.clear(server)
for g in pairs(graph)do if g[GN].server==server then forget(g)end end
nets[server]=nil
end
function native.observe(e,now)
local raw=e.sender and e.sender.archive_identity
if not e.sender then return native.mode[e.server]or false,nil end
if not raw or raw:sub(1,7)~="native|"then
if native.mode[e.server]then native.clear(e.server);native.mode[e.server]=nil;native.revision[e.server]=nil end
return false
end
local gen,rev,instance,node,flags,ids=raw:match("^native|(%d+)|(%d+)|([%w%-]*)|(%d+)|(%d+)|([%d,]*)$")
local revision=(gen or "")..":"..(rev or "")
if not native.mode[e.server]or native.revision[e.server]~=revision then
native.clear(e.server);native.mode[e.server]=true;native.revision[e.server]=revision
end
if not gen or #instance~=36 or node=="0"or ids==""then native.missing=native.missing+1;return true,nil end
local net=network(e.server)
local prefix="n:"..instance..":"
local keys,set,old={},{},{}
for id in ids:gmatch("%d+")do
local key=prefix..id
if set[key]or #keys>=64 then native.missing=native.missing+1;return true,nil end
keys[#keys+1]=key;set[key]=true
local g=net.index[key]
if g then old[g]=true end
end
local primary=prefix..node
if not set[primary]then native.missing=native.missing+1;return true,nil end
local keep,conflict
for g in pairs(old)do
local complete=now>=g[GL]and now-g[GL]<=TTL
for i=1,#g[GK],2 do if not set[g[GK][i]]then complete=false;break end end
if not complete or keep then conflict=true end
keep=g
end
-- Growth of one component preserves detector samples; any split or joining
-- multiple sampled groups drops the contaminated volatile state, not history.
if conflict then
for g in pairs(old)do forget(g)end
keep=nil;native.restarts=native.restarts+1
end
local g=keep
if not g then
if graphN>=MAX_G then
local eldest,quiet
for p in pairs(graph)do
if not eldest or p[GL]<eldest[GL]then eldest=p end
if not p[GW]and(not quiet or p[GL]<quiet[GL])then quiet=p end
end
if eldest then forget(quiet or eldest)end
end
g={primary,net,now,{},{},false}
graph[g]=true;graphN=graphN+1
end
g[GI]=primary;g[GL]=now;g[GK]={}
for _,key in ipairs(keys)do
local a=g[GK];a[#a+1]=key;a[#a+1]=now;net.index[key]=g
end
addName(g,e.nick,now)
native.ok=native.ok+1
return true,g,tonumber(flags)
end
local roots
local function observe(e,now,win,event)
local u=e.sender
local onick=valid(e.nick)
local nn=event=="nick" and valid(e.text)or onick
local net=network(e.server)
local index,active=net.index,net.active
local session=active[onick]
local pos=session and ni(session,onick)
local oldDom=pos and session[GA][pos+2]
local g
if event=="nick" or event=="account" or event=="chghost" then
g=session
if g and(not graph[g]or now<g[GL]or now-g[GL]>TTL)then g=nil end
end
local keys,prim,domain={}
local function key(k)keys[#keys+1]=k;return k end
if u and(u.nick==e.nick or(event=="nick" and valid(u.nick)==nn))then
local account,host,ident=valid(u.account),valid(u.host),valid(u.ident)
if account=="*" or account=="0" then account="" end
if account~="" then prim=key("a:"..account)end
if distinct(ident)then
if okNick(onick)then key("ni:"..#onick..":"..onick..ident)end
if nn~=onick and okNick(nn)then key("ni:"..#nn..":"..nn..ident)end
end
if host~="" and not genHost[host]then
local exact=key("h:"..host)
if distinct(ident)then exact=key("h:"..host.."/i:"..ident)end
prim=prim or exact
domain=provider(host)
if domain then
if okNick(onick)then key("n:"..onick.."@"..domain)end
if nn~=onick and okNick(nn)then key("n:"..nn.."@"..domain)end
if distinct(ident)then key("i:"..ident.."@"..domain)end
end
end
elseif g and event=="nick" and oldDom then
domain=oldDom
if okNick(nn)then key("n:"..nn.."@"..domain)end
end
if prim then
roots(keys,now,config(e.server),net)
end
for _,k in ipairs(keys)do
local p=index[k]
if p and graph[p]and now>=p[GL]and now-p[GL]<=TTL then
g=g and merge(g,p,now,win)or p
end
end
if not g and prim then
if graphN>=MAX_G then
local eld,quiet
for p in pairs(graph)do
if not eld or p[GL]<eld[GL]then eld=p end
if not p[GW]and(not quiet or p[GL]<quiet[GL])then quiet=p end
end
if eld then forget(quiet or eld)end
end
g={prim,net,now,{},{},false}
graph[g]=true;graphN=graphN+1
end
if not g then return nil end
for _,k in ipairs(keys)do attach(g,k,now)end
g[GL]=math.max(g[GL],now)
local row=addName(g,e.nick,now)
if event=="nick" and nn~="" then
row=addName(g,e.text,now);active[onick]=nil
end
if row and nn~="" then
g[GA][row+2]=domain or(event=="nick" and oldDom)or false
active[nn]=g
end
return g
end
local function identify(e,g)
local u=e.sender
if not u or u.nick~=e.nick then return nil,"UNKNOWN" end
local prefix=u.prefix or ""
if prefix~="" and prefix~="+" then return nil,"PROTECTED" end
local account=valid(u.account)
if account~="" and account~="*" and account~="0" and
(account=="micaela" or allow[e.server.."|"..account])then return nil,"WHITELIST" end
if not g then return nil,"NO_HOST" end
return g
end
local function getWatch(g,channel,now,win)
if not g[GW]then g[GW]={}end
local key=channel:lower()
local h=g[GW][key]
if not h or now<h[HL]or now-h[HL]>win then
h={0,now,false,false};g[GW][key]=h
end
return h
end
local function linkStore(n)return "v4.g"..n end
-- V3 groups exact signatures by root/time.
-- Legacy rows and escalation shards compatible.
local function linkRows(raw,fn)
local compact=raw=="!3" or raw:sub(1,3)=="!3\n"
for line in(compact and raw:sub(4)or raw):gmatch("[^\n]+")do
local root,at,epoch,names,keys
if compact then
root,at,epoch,names,keys=line:match("^([^\t]+)\t(%d+)\t(%d+)\t([^\t]*)\t(.+\t)$")
else
local k,r,t,e,ns=line:match("^([^\t]+)\t([^\t]+)\t(%d+)\t(%d+)\t(.*)$")
local server,key
if k then server,key=k:match("^([^/]+)/(.*)$")end
if server then root,at,epoch,names,keys=server.."/"..r,t,e,ns,key.."\t" end
end
if not root or not root:match("^[^/]+/[ah]:")then return false end
if fn(root,tonumber(at),tonumber(epoch),names,keys)==false then return false end
end
return true
end
local function linkRaw(parts,n)
if parts[n]==nil then
local ok,v=pcall(api.storage.get,linkStore(n))
if not ok then return nil end
parts[n]=v or ""
end
return parts[n]
end
local function findLink(parts,k,now)
local server,key=k:match("^([^/]+)/(.*)$")
local row
for n=0,LINK_N-1 do
local raw=linkRaw(parts,n)
if not raw then return nil,false end
local compact=raw=="!3" or raw:sub(1,3)=="!3\n"
if raw:find(compact and "\t"..key.."\t" or k.."\t",1,true)then
local ok=linkRows(raw,function(r,t,e,names,ks)
if r:sub(1,#server+1)==server.."/" and("\t"..ks):find("\t"..key.."\t",1,true)and(now<t or now-t<TTL)then
if row then return false end
row={r,t,e,k==r and names or ""}
end
end)
if not ok then return nil,false end
end
end
return row,true
end
local function fresh(row,now,c)
return row and row.epoch==c.epoch and now>=row.at and now-row.at<TTL
end
local function lfresh(row,now,c)
return row and row[3]==c.epoch and now>=row[2]and now-row[2]<TTL
end
roots=function(keys,now,c,net)
local parts={}
local prefix=net.server.."/"
for j=1,#keys do
local key=keys[j]
if not net.index[key]then
local k,seen=prefix..key,{}
for i=1,MAX_K do
if seen[k]then break end
seen[k]=true
local row,ok=findLink(parts,k,now)
if not ok then break end
if not lfresh(row,now,c)then
if k~=prefix..key then keys[#keys+1]=k:sub(#prefix+1)end
break
end
if row[1]==k then keys[#keys+1]=k:sub(#prefix+1);break end
k=row[1]
end
end
end
end
local function nameText(g,now)
local out,a={},g[GA]
for i=1,#a,3 do
if now>=a[i+1]and now-a[i+1]<TTL then out[#out+1]=a[i]..":"..a[i+1]end
end
table.sort(out)
return table.concat(out,",")
end
local function loadNames(g,row,now)
for n,t in(row[4]or ""):gmatch("([^,:]+):(%d+)")do
t=tonumber(t)
if now>=t and now-t<TTL then addName(g,n,t)end
end
end
local function histFor(g,now,c)
local links,keys,cands,done={},{},{},{}
local prefix=g[GN].server.."/"
for i=1,#g[GK],2 do keys[prefix..g[GK][i]]=true end
local id=prefix..g[GI]
keys[id]=true
local function getLink(k)
return findLink(links,k,now)
end
local function follow(k)
local seen={}
for i=1,MAX_K do
if seen[k]then return nil end
seen[k]=true
local row,ok=getLink(k)
if not ok then return nil end
if not lfresh(row,now,c)then return k end
if row[4]~="" and not done[k]then loadNames(g,row,now);done[k]=true end
if row[1]==k then return k end
k=row[1]
end
end
local prim=follow(id)
if not prim then return nil end
for k in pairs(keys)do
local r=follow(k)
if not r then return nil end
if r:match("^[^/]+/[ah]:")then cands[r]=true end
end
cands[prim]=true
local pick,level,bestAt=prim,0,0
local shards={}
for r in pairs(cands)do shards[shard(r)]=true;keys[r]=true end
for n in pairs(shards)do
local rows=readShard(n,cands)
if not rows then return nil end
for r,row in pairs(rows)do
if fresh(row,now,c)and(row.level>level or
(row.level==level and(row.at>bestAt or(row.at==bestAt and r<pick))))then
pick,level,bestAt=r,row.level,row.at
end
end
end
local hist
if c.mode=="live" then
hist=readShard(shard(pick))
if not hist then return nil end
end
return pick,level,hist,links,keys
end
-- Legacy history rows are preserved until their original expiry. Adopt only
-- an exact currently observed primary, never a host-only or transitive alias.
function native.legacy(e,now,c,flags)
local u=e.sender
local account,host,ident=valid(u.account),valid(u.host),valid(u.ident)
local direct={}
if flags%2==1 and account:match("^[%w._%-]+$")and account~="0"then direct["a:"..account]=true end
if flags>=2 and distinct(ident)and not genHost[host]and host:match("^[%w._%-]+$")and ident:match("^[%w._~%-]+$")then
direct["h:"..host.."/i:"..ident]=true end
local chosen={}
local prefix=e.server.."/"
for key in pairs(direct)do
local full=prefix..key
local rows=readShard(shard(full),{[full]=true})
if not rows then return nil end
if fresh(rows[full],now,c)then
local safe=true
for n=0,LINK_N-1 do
local raw=linkRaw(chosen,n)
if not raw then return nil end
local ok=linkRows(raw,function(root,at,epoch,names,keys)
if root:sub(1,#prefix)==prefix and epoch==c.epoch and now>=at and now-at<TTL then
local contains=false
for k in keys:gmatch("[^\t]+")do if k==key then contains=true end end
if contains and root~=full then safe=false end
if root==full then
for k in keys:gmatch("[^\t]+")do
if k:match("^[ah]:")and not direct[k]then safe=false end
end
end
end
end)
if not ok then return nil end
end
if safe then chosen[full]=rows[full]end
end
end
-- Remove scratch shard strings; only approved rows survive.
for n=0,LINK_N-1 do chosen[n]=nil end
return chosen
end
function native.history(e,g,now,c,flags)
local prefix=e.server.."/"
local candidates,shards={},{}
for i=1,#g[GK],2 do
local k=prefix..g[GK][i];candidates[k]=true;shards[shard(k)]=true
end
local pick=prefix..g[GI]
local bestLevel,bestAt=0,0
local function consider(row)
if fresh(row,now,c)and(row.level>bestLevel or(row.level==bestLevel and row.at>bestAt))then
bestLevel,bestAt=row.level,row.at
end
end
for n in pairs(shards)do
local rows=readShard(n,candidates)
if not rows then return nil end
for _,row in pairs(rows)do consider(row)end
end
local legacy=native.legacy(e,now,c,flags or 0)
if not legacy then return nil end
for _,row in pairs(legacy)do consider(row)end
return pick,bestLevel,bestAt,legacy
end
function native.save(pick,legacy,now,c,level)
local changed={}
local function part(n)
if not changed[n]then changed[n]=readShard(n)end
return changed[n]
end
local dest=part(shard(pick))
if not dest then return false end
dest[pick]={level=level,at=now,epoch=c.epoch}
local migrated=0
for key in pairs(legacy)do
local rows=part(shard(key));if not rows then return false end
rows[key]=nil;migrated=migrated+1
end
local writes={}
for n,rows in pairs(changed)do
local lines={}
for key,r in pairs(rows)do lines[#lines+1]=key.."\t"..r.level.."\t"..r.at.."\t"..r.epoch end
table.sort(lines);local raw=table.concat(lines,"\n")
if #raw>8192 then return false end
writes[n]=raw
end
-- Uncaught native callback errors discard all queued actions. The Java
-- coordinator commits all shard actions together before sending sanctions.
for n,raw in pairs(writes)do
if raw==""then api.storage.delete(shardKey(n))else api.storage.set(shardKey(n),raw)end
end
native.migrated=native.migrated+migrated
return true
end
local function saveLinks(pick,links,keys,g,now,c)
local groups={}
local function add(root,at,epoch,names,key)
local h=root.."\t"..at.."\t"..epoch
local v=groups[h]
if not v then v={""};groups[h]=v end
if root==root:match("^[^/]+/")..key then v[1]=names end
v[#v+1]=key
end
local seen={}
for n=0,LINK_N-1 do
local raw=linkRaw(links,n)
if not raw then return nil,"archivio identita non leggibile" end
local ok=linkRows(raw,function(r,t,e,names,ks)
local prefix=r:match("^[^/]+/")
if now<t or now-t<TTL then
if prefix~=g[GN].server.."/" or e==c.epoch then
for k in ks:gmatch("[^\t]+")do
local full=prefix..k
if seen[full]then return false end
seen[full]=true
if not keys[full]then add(r,t,e,names,k)end
end
end
end
end)
if not ok then return nil,"archivio identita non leggibile" end
end
local names=nameText(g,now)
for k in pairs(keys)do add(pick,now,c.epoch,names,k:match("^[^/]+/(.*)$"))end
local records={}
for h,v in pairs(groups)do
local names=table.remove(v,1);table.sort(v)
records[#records+1]=h.."\t"..names.."\t"..table.concat(v,"\t").."\t"
end
table.sort(records,function(a,b)if #a==#b then return a<b end return #a>#b end)
local pages,sizes={},{}
for n=0,LINK_N-1 do pages[n]={"!3"};sizes[n]=2 end
for _,r in ipairs(records)do
local n=0
for i=1,LINK_N-1 do if sizes[i]<sizes[n]then n=i end end
if sizes[n]+#r+1>8192 then return nil,"archivio identita pieno" end
pages[n][#pages[n]+1]=r;sizes[n]=sizes[n]+#r+1
end
local writes={}
for n=0,LINK_N-1 do
local raw=table.concat(pages[n],"\n")
if raw~=links[n]then writes[n]=raw end
end
return writes
end
local function aliases(g,e,now,room)
local out={}
local a=g[GA]
for i=1,#a,3 do
if a[i]:lower()~=e.nick:lower()and now>=a[i+1]and now-a[i+1]<TTL then out[#out+1]={a[i],a[i+1]}end
end
table.sort(out,function(a,b)
if a[2]==b[2]then return a[1]<b[1]end
return a[2]>b[2]
end)
local s=""
for _,v in ipairs(out)do
local part=(s=="" and " aliases " or "/")..v[1]
if #s+#part<=room then s=s..part end
end
return s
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
local problem=(engine=="A" or engine=="C")and "messaggi ripetuti" or "annunci ripetuti"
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
-- Bounded stats, separate archive.
-- Stats: 10 hex time digits + category.
-- Cutoff marks partial periods.
local statQ,statLost={},0
local statP={oggi=true,ieri=true,["1d"]=true,["7d"]=true,["30d"]=true,all=true}
local function statKey(server,ch)
return "v4.stat"..(shard(server.."/"..ch)%3)
end
local function statRows(raw)
local rows={}
for line in(raw or ""):gmatch("[^\n]+")do
local server,ch,start,cut,tot,events=line:match("^([^\t]+)\t([^\t]+)\t(%d+)\t(%d+)\t([%d,]+)\t([%da-f]*)$")
if not server or #events%11~=0 then error("statistiche non leggibili")end
local cnt={}
for v in tot:gmatch("%d+")do cnt[#cnt+1]=tonumber(v)end
if #cnt~=7 then error("statistiche non leggibili")end
rows[#rows+1]={server,ch,tonumber(start),tonumber(cut),cnt,events}
end
return rows
end
local function statEnc(rows)
local out={}
for i,r in ipairs(rows)do
out[i]=table.concat({r[1],r[2],r[3],r[4],table.concat(r[5],","),r[6]},"\t")
end
return table.concat(out,"\n")
end
local function statWrite(q)
local key=statKey(q[1],q[2])
local rows=statRows(api.storage.get(key))
local function trim(v)
local t=tonumber(v[6]:sub(1,10),16)
v[4]=math.max(v[4],t);v[6]=v[6]:sub(12)
end
local count=0
for _,q in ipairs(statQ)do
if statKey(q[1],q[2])~=key then break end
count=count+1
local r
for _,v in ipairs(rows)do
if v[1]==q[1]and v[2]==q[2]then r=v;break end
end
if not r then
r={q[1],q[2],q[3],0,{0,0,0,0,0,0,0},""}
rows[#rows+1]=r
end
r[3]=math.min(r[3],q[3])
r[5][q[4]]=r[5][q[4]]+1
r[6]=r[6]..string.format("%010x%d",q[3],q[4])
while #r[6]>0 and tonumber(r[6]:sub(1,10),16)<q[3]-30*86400 do trim(r)end
end
local raw=statEnc(rows)
while #raw>4096 do
local eld
for _,v in ipairs(rows)do
if #v[6]>0 and(not eld or v[6]:sub(1,10)<eld[6]:sub(1,10))then eld=v end
end
if not eld then error("statistiche piene")end
trim(eld);raw=statEnc(rows)
end
api.storage.set(key,raw)
return count
end
local function flushStats()
if #statQ==0 then return end
local ok,n=pcall(statWrite,statQ[1])
if ok then for i=1,n do table.remove(statQ,1)end end
end
local function statRec(e,now,label,level)
local k=label=="monitor" and 7 or label=="avviso" and 1 or
label=="tmute" and level or label=="tbankick" and(level==4 and 5 or 6)
if not k then return end
if #statQ>=32 then statLost=statLost+1;return end
statQ[#statQ+1]={e.server,e.channel:lower(),now,k}
-- Stats follow sanctions to avoid cancelling actions.
flushStats()
end
-- Rome midnight (EU DST) or UTC.
local function statOff(t)
local day=t//86400
local year,jan=1970,0
local function leap(y)return y%4==0 and(y%100~=0 or y%400==0)end
while day>=jan+(leap(year)and 366 or 365)do
jan=jan+(leap(year)and 366 or 365);year=year+1
end
local march=jan+(leap(year)and 90 or 89)
local oct=jan+(leap(year)and 304 or 303)
local function sunday(d)return d-(d+4)%7 end
return t>=sunday(march)*86400+3600 and t<sunday(oct)*86400+3600 and 7200 or 3600
end
local function statShow(e,rest)
local period,ch,utc
for v in rest:lower():gmatch("%S+")do
if statP[v]and not period then period=v
elseif v=="utc" and not utc then utc=true
elseif v:match("^[#&+!][^,%s:%c]+$")and #v<=64 and not ch then ch=v
else api.show("AutoMod V4","Uso: /lua mod stats [oggi|ieri|1d|7d|30d|all] [#canale] [utc]");return end
end
period=period or "oggi"
local now=tonumber(e.timestamp)or 0
if now<=0 then api.show("AutoMod V4","Orario non disponibile");return end
local from,to=0,now+1
if period=="oggi" or period=="ieri" then
local day=(now+(utc and 0 or statOff(now)))//86400*86400
local function midnight(d)return d-(utc and 0 or statOff(d))end
if period=="ieri" then from,to=midnight(day-86400),midnight(day)
else from=midnight(day)end
elseif period~="all" then from=now-tonumber(period:sub(1,-2))*86400 end
local sums={0,0,0,0,0,0,0}
local partial,first=false,nil
for i=0,2 do
local ok,rows=pcall(function()return statRows(api.storage.get("v4.stat"..i))end)
if not ok then partial=true else
for _,r in ipairs(rows)do
if r[1]==e.server and(not ch or r[2]==ch)then
first=math.min(first or r[3],r[3])
if period=="all" then
for j=1,7 do sums[j]=sums[j]+r[5][j]end
else
if r[4]>=from then partial=true end
for stamp,kind in r[6]:gmatch("(%x%x%x%x%x%x%x%x%x%x)([1-7])")do
local t=tonumber(stamp,16)
if t>=from and t<to then local k=tonumber(kind);sums[k]=sums[k]+1 end
end
end
end
end
end
end
local pend=0
for _,q in ipairs(statQ)do if q[1]==e.server and(not ch or q[2]==ch)then pend=pend+1 end end
local note=partial and "\nATTENZIONE: periodo parziale (archivio limitato/non leggibile)." or ""
if pend>0 or statLost>0 then note=note..string.format("\nIn attesa: %d; non registrati nella sessione: %d.",pend,statLost)end
if not first or(period~="all" and first>from)then note=note.."\nRaccolta dal primo evento utile; nessun dato retroattivo." end
api.show("AutoMod V4",string.format("%s | %s%s\nAvvisi: %d\nMute 2m: %d\nMute 15m: %d\nMute 3h: %d\nBan+kick 3h: %d\nBan+kick 24h: %d\nTotale sanzioni richieste: %d\nMonitor: %d",
period,ch or "tutti i canali",(period=="oggi" or period=="ieri")and(utc and " (UTC)" or " (Europe/Rome)")or "",
sums[1],sums[2],sums[3],sums[4],sums[5],sums[6],sums[2]+sums[3]+sums[4]+sums[5]+sums[6],sums[7])..note)
end
local function detected(e,id,engine,rule,pct,now,c,score,lim,count,refs)
local pick,level,hist,links,keys,bestAt,legacy
local isNative=native.mode[e.server]
if isNative then
local flags=tonumber((e.sender.archive_identity or ""):match("^native|%d+|%d+|[%w%-]+|%d+|(%d+)|"))
pick,level,bestAt,legacy=native.history(e,id,now,c,flags)
else
pick,level,hist,links,keys=histFor(id,now,c)
if hist and pick and hist[pick]then bestAt=hist[pick].at end
end
if not pick then api.log("V4: archivio identita/storico non leggibile; moderazione sospesa");return end
local nextLev=math.min(5,level+1)
local apply=c.mode=="live" and(level<5 or now-(bestAt or now)>=10)
if apply then
if isNative then
if not native.save(pick,legacy,now,c,nextLev)then api.log("V4: storico nativo non scrivibile; moderazione sospesa");return end
else
local writes,why=saveLinks(pick,links,keys,id,now,c)
if not writes then api.log("V4: "..why);return end
hist[pick]={level=nextLev,at=now,epoch=c.epoch}
local ok,err=savePart(shard(pick),hist)
if not ok then
api.log("V4: archivio non scrivibile; moderazione sospesa: "..tostring(err));return end
for n,raw in pairs(writes)do api.storage.set(linkStore(n),raw)end
end
end
local label=c.mode=="live" and(apply and action(e,nextLev)or "escalation")or "monitor"
local line=string.format("AutoModV4 %s/%s %s %.1f%% infrazione %d (%s) motore %s",
e.server:sub(1,8),e.channel,e.nick,pct,nextLev,label,engine)..
string.format(" rule %s score %d threshold %d count %d refs %s",rule,score,
lim,count,refs)
api.log(line..aliases(id,e,now,512-#line))
api.log(string.format("WatchdogV4 %s %s/%s %s %s score=%d",
engine,e.server:sub(1,8),e.channel,e.nick,rule,score))
if apply then sanction(e,nextLev,engine)end
statRec(e,now,label,nextLev)
end
local function fastReport(e,id,engine,rule,pct,h,now,c,g,lim)
local refs=((engine=="A" or lim==3)and(unref(g[P])..",")or "")..unref(g[S])
detected(e,id,engine,rule,pct,now,c,h[HS],lim or c.similarity,g[N],refs)
end
local function slowReport(e,id,now,engine,rule,hits,total,lim,pending)
if pending then
-- B2 is evaluated before C. One live decision per triggering message.
if not pending[1]then pending[1]={engine,rule,100*hits/total,hits,lim}end
return
end
local line=string.format("AutoModV4 %s/%s %s %.1f%% infrazione 0 (monitor) motore %s rule %s score %d threshold %d count %d refs -",
e.server:sub(1,8),e.channel,e.nick,100*hits/total,engine,rule,hits,lim,hits)
api.log(line..aliases(id,e,now,512-#line))
end
local function cObserve(e,id,now,raw,text,toks,kind,pending)
if kind=="ignore"then return end
local addressed=e.mentions and next(e.mentions)
local form=not addressed and cForms[text]
if form and #toks==1 and not raw:find("?",1,true)then form=nil end
if not form then
-- A plausible ordinary message is a conservative veto, not proof of humanity.
-- Other microads, short messages and greetings do not count as conversation.
if kind=="normal" and #toks>=3 and not microKey(e,text,raw)then id[8]=now end
return
end
local rows={}
cRows(id[7],now,rows)
for _,r in ipairs(rows)do
if r[2]==form[1]and r[3]==form[2]and now-r[1]<=2 then return end
end
rows[#rows+1]={now,form[1],form[2]}
id[7]=cPack(rows)
if id[9]and id[9]>0 and now-id[9]<300 then return end
local windows={{300,"FAST"},{3600,"HOUR"},{21600,"SIX"},{TTL,"DAY"}}
for _,w in ipairs(windows)do
if not id[8]or id[8]==0 or now-id[8]>w[1]then
local hits,total,first,variants=0,0,now,{}
for _,r in ipairs(rows)do
if now-r[1]<=w[1]then
total=total+1
if r[2]==form[1]then
hits=hits+1;first=math.min(first,r[1]);variants[r[3]]=true
end
end
end
local diversity=0 for _ in pairs(variants)do diversity=diversity+1 end
local threshold=diversity>=2 and 3 or 5
-- Exact-only repetition is a slow-spam hypothesis; require a span >15 min.
if hits>=threshold and hits*100>=80*total and
(diversity>=2 or now-first>900)then
id[9]=now
slowReport(e,id,now,"C","C_"..cNames[form[1]].."_"..w[2],hits,total,threshold,pending)
return
end
end
end
end
-- B2/C keep separate, bounded observations from the A/B1 watchdog.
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
-- Additional whole-message B2 forms only. Do not change A/B1/C classification.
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
local SLOW_FMT,SLOW_LEN,SLOW_MAX="<I8i8i8B",25,16
local function slowObserve(e,id,now,raw,s,toks,kind,rule,c,b2Pending,cPending)
if slowIgnored(raw,s)then return end
local key=slowAd(e,s,raw,toks,kind,rule)
local exact=fingerprint(s)
local bkey=b2Ad(e,s,key)
local ad=bkey and fingerprint(bkey)or 0
local ordinary=not key and kind=="normal"and #toks>=3
local b2Ordinary=not bkey and kind=="normal"and #toks>=3
local previousOrdinary=id[8]or 0
local previousB2=b2Talk[id]or 0
if ordinary then id[8]=now end
if b2Ordinary then b2Talk[id]=now end
local ch=e.channel:lower()
local st=slowSamples[id]
if st and st[1]~=ch then slowForget(id);st=nil;slowSkipped[id]=now end
if not st then
if not key and not(c.c and ordinary)and not(c.b2 and bkey)then slowSkipped[id]=now;return end
if slowN>=128 then slowSkipped[id]=now;return end
st={ch,"",now,math.max(slowSkipped[id]or 0,previousOrdinary),0,
 math.max(slowSkipped[id]or 0,previousB2)}
slowSamples[id]=st;slowSkipped[id]=nil;slowN=slowN+1
end
local rawRows=st[2]
local rows={}
local lastT,lastX,lastA
for i=1,#rawRows,SLOW_LEN do
local at,x,k,fl=string.unpack(SLOW_FMT,rawRows,i)
if at<=now and now-at<=21600 then rows[#rows+1]={at,x,k,fl};lastT,lastX,lastA=at,x,k end
end
if lastT==now and lastX==exact and lastA==ad then return end
-- Keep the existing 25-byte record. Bit 0 is C conversation; bit 1 is B2.
rows[#rows+1]={now,exact,ad,(ordinary and 1 or 0)+(b2Ordinary and 2 or 0)}
if #rows>SLOW_MAX then
 st[4]=math.max(st[4],rows[1][1]);st[6]=math.max(st[6],rows[1][1]);table.remove(rows,1)
end
local packed={}
for _,r in ipairs(rows)do packed[#packed+1]=string.pack(SLOW_FMT,r[1],r[2],r[3],r[4])end
st[2],st[3]=table.concat(packed),now
local missing=math.max(st[4],slowGap,slowSkipped[id]or 0)
local bfrom=math.max(now-3600,c.b2Since or 0)
local bmissing=math.max(st[6],slowGap,slowSkipped[id]or 0)
-- Abstain for known gaps in the active sample, but do not assume unseen conversation.
if c.b2 and bkey and bmissing<bfrom and (st[5]==0 or now-st[5]>=300)then
local hits,total,first,n=0,0,now,0
local distinct={}
local older=previousB2>=now-21600 and previousB2<now-3600
for _,r in ipairs(rows)do
 if r[1]>=bfrom then
  total=total+1
  if r[3]==ad then hits=hits+1;first=math.min(first,r[1])end
  if (r[4]&2)~=0 and not distinct[r[2]]then distinct[r[2]]=true;n=n+1 end
 elseif r[1]<now-3600 and (r[4]&2)~=0 then older=true end
end
local lim=(n==0 and 3 or n==1 and 4 or n<5 and 5 or 6)+(older and 1 or 0)
if hits>=lim and hits*4>=total*3 and now-first>=300 then
st[5]=now;slowReport(e,id,now,"B2","B2_HOUR",hits,total,lim,b2Pending)
end
end
local cfrom=math.max(now-21600,c.cSince or 0)
if c.c and (key or ordinary)and missing<cfrom and (not id[9]or id[9]==0 or now-id[9]>=300)then
local hits,total,first,other=0,0,now,false
for _,r in ipairs(rows)do
if r[1]>=cfrom then
total=total+1
if r[2]==exact then hits=hits+1;first=math.min(first,r[1])
elseif (r[4]&1)~=0 then other=true end
end
end
if key and (id[8]or 0)>=cfrom then other=true end
if not other and hits>=4 and hits*5>=total*4 and now-first>=900 then
id[9]=now;slowReport(e,id,now,"C","C_EXACT_SIX",hits,total,4,cPending)
end
end
end
local function creditFloor(h,c)
if h[6]and c.credit>0 then return -math.min(3,c.credit+1)end
return -c.credit
end
local function fiveDistinct(reps,pct)
if #reps<5 then return false end
local unique={}
for _,v in ipairs(reps)do
local r=unpackR(v,false)
if r[N]~=1 then return false end
for _,s in ipairs(unique)do
if similar(s,r[K])>=pct then return false end
end
unique[#unique+1]=r[K]
end
return true
end
local function fastObserve(e,obs,now,win,raw,text,toks,kind,rule,c)
if not c.a and not c.b then return end
local mk,needG
if c.b and(kind=="normal" or kind=="short")then
mk,needG=microKey(e,text,raw)
if mk then kind,rule="ad","MICRO" end
end
if kind=="ignore" or kind=="short" then return end
local id,why=identify(e,obs)
if not id then
if why~="WHITELIST" and why~="PROTECTED" then
local k=e.server.."/"..e.channel:lower().."/"..e.nick:lower()
if not unres[k]or now-unres[k]>win then
api.log("V4: identita incerta per "..e.nick..
" in "..e.channel.." ("..tostring(why).."); controllo sospeso")
unres[k]=now
end
end
return
end
local h=getWatch(id,e.channel,now,win)
h[HL]=now
if kind=="normal" then h[5]=now end
local src=ref(e.source_id)
local hit=false
if kind=="ad" and c.b then
local lim=adLimit(rule,toks)
local key=mk or adKey(rule,text,raw,toks)
local ads=unlist(h[HA])
local g
for i=#ads,1,-1 do
local a=unpackR(ads[i],true)
if now<a[F]or now-a[F]>win then table.remove(ads,i)
elseif adBase(a[K])==adBase(key)then g=a;table.remove(ads,i)end
end
if g and src and src==g[S]then table.insert(ads,1,pack(g,true));h[HA]=plist(ads);return end
if needG and not g then return end
if not mk then h[HS]=h[HS]+1 end
if not g then
g={key,now,1,src,false,now}
table.insert(ads,1,pack(g,true))
if #ads>MAX_B then table.remove(ads)end
h[HA]=plist(ads);return
end
g[N]=g[N]+1
if mk then
if key<g[K]then g[K]=key end
lim=tonumber(g[K]:sub(2,2))
end
local rapid=not mk and c.rapid>0 and now-g[T]<=c.rapid
lim=math.max(lim,c.occ)
if rapid or(g[N]>=lim and
((mk and now-g[F]>=60 and(not h[5]or now-h[5]>win))or(not mk and h[HS]>=lim)))then
fastReport(e,id,"B",rapid and "RAPID_"..rule or rule,100,h,now,c,g,rapid and 2 or lim)
hit=true
end
g[P],g[S]=g[S],src
g[T]=now
table.insert(ads,1,pack(g,true));h[HA]=plist(ads)
elseif kind=="normal" and c.a then
local s=norm(raw)
if #words(s)<c.minwords then h[HS]=math.max(creditFloor(h,c),h[HS]-1);return end
local reps=unlist(h[HR])
for i=#reps,1,-1 do
local at=string.unpack("<I8",reps[i])
if now<at or now-at>win then table.remove(reps,i)end
end
local index,pct,g
if reps[1]then
local a=unpackR(reps[1],false)
pct=a[K]==s and 100 or similar(a[K],s)
if pct>=c.similarity then index=1;g=a end
end
if not index then
for i=2,#reps do
local a=unpackR(reps[i],false)
if a[K]==s then index=i;pct=100;g=a;break end
end
end
if index then
table.remove(reps,index)
if src and src==g[S]then table.insert(reps,1,pack(g,false));h[HR]=plist(reps);return end
if g[N]==1 then h[HS]=h[HS]+(g[F]and 1 or 0)+2
else h[HS]=h[HS]+1 end
local rapid=c.rapid>0 and now-g[T]<=c.rapid and pct>=90
if rapid then h[HS]=h[HS]+1 end
g[N]=g[N]+1;g[K]=s;g[T]=now;g[F]=false
if g[N]>=3 and h[HS]>=3 then
fastReport(e,id,"A",rapid and "RAPID_SIMILAR" or "SIMILAR",pct,h,now,c,g)
hit=true
end
g[P],g[S]=g[S],src
table.insert(reps,1,pack(g,false))
else
table.insert(reps,1,pack({s,now,1,src,false,h[HS]>creditFloor(h,c)},false))
if #reps>MAX_A then table.remove(reps)end
local extra=0
if c.b and not h[6]and c.credit>0 and c.credit<3 and fiveDistinct(reps,c.similarity)then
h[6]=true;extra=1
end
h[HS]=math.max(creditFloor(h,c),h[HS]-1-extra)
end
h[HR]=plist(reps)
elseif kind=="normal" then
h[HS]=math.max(creditFloor(h,c),h[HS]-1)
end
return hit
end
-- Phase 6 shadow: compare bounded, read-only native evidence with the legacy
-- graph. No native observation is used to transfer history or trigger actions.
local shadow={rows={},generation="",ok=0,missing=0,incomplete=0,same=0,split=0,join=0,unresolved=0}
function shadow.observe(e,g)
local raw=e.sender and e.sender.archive_identity
if not raw then return end
local status,gen,node,account,ids=raw:match("^(%a+)|(%d+)|(%d+)|(%d+)|([%d,]*)$")
if not status then return end
if shadow.generation~=gen then
shadow.rows={};shadow.generation=gen
end
if status=="missing" then shadow.missing=shadow.missing+1;return end
if status~="ok" then shadow.incomplete=shadow.incomplete+1;return end
shadow.ok=shadow.ok+1
if not g then shadow.unresolved=shadow.unresolved+1;return end
local members={}
for id in ids:gmatch("%d+")do members[id]=true end
local root=g[GI]
local same,split,join=false,false,false
for _,p in ipairs(shadow.rows)do
if p[1]==e.server then
if p[2]==root then
if members[p[3]]then same=true else split=true end
elseif members[p[3]]then join=true end
end
end
if same then shadow.same=shadow.same+1 end
if split then shadow.split=shadow.split+1 end
if join then shadow.join=shadow.join+1 end
if #shadow.rows>=64 then table.remove(shadow.rows,1)end
shadow.rows[#shadow.rows+1]={e.server,root,node}
end
api.on("message",function(e)
if e.message_type~="normal" or not e.channel or
not e.channel:match("^[#&+!]")or not e.nick or not load()then return end
local c=config(e.server)
if not c.on or not c.channels[e.channel:lower()]or(not c.a and not c.b and not c.c and not c.b2)then return end
local now=tonumber(e.timestamp)or 0
if now<=0 then return end
local ready=slowReady(now)
local win=c.minutes*60
local enabled,obs=native.observe(e,now)
if not enabled then obs=observe(e,now,win,"message");shadow.observe(e,obs)end
local raw=e.text or ""
local text=normB(raw)
local toks=words(text)
local kind,rule=classify(raw,text,toks)
kind,rule=context(e,raw,kind,rule)
if kind=="ignore"then return end
local pending,ci
if c.c or c.b2 then
ci=identify(e,obs)
if ci then
if c.mode=="live" and(c.b2Live or c.cLive)then pending={}end
if ready and slowReady(now)then
slowObserve(e,ci,now,raw,text,toks,kind,rule,c,c.b2Live and pending,c.cLive and pending)
end
if c.c then cObserve(e,ci,now,raw,text,toks,kind,c.cLive and pending)end
end
end
local hit=fastObserve(e,obs,now,win,raw,text,toks,kind,rule,c)
if not hit and pending and pending[1]then
local d=pending[1]
detected(e,ci,d[1],d[2],d[3],now,c,d[4],d[5],d[4],"-")
end
end)
for _,name in ipairs({"join","nick","account","chghost"})do
local event=name
api.on(event,function(e)
if not e.nick or not load()then return end
local c=config(e.server)
if not c.on or not next(c.channels)or(e.channel and e.channel~="" and
not c.channels[e.channel:lower()])then return end
local now=tonumber(e.timestamp)or 0
if now>0 and not native.mode[e.server]then slowReady(now);observe(e,now,c.minutes*60,event)end
end)
end
for _,name in ipairs({"quit","part"})do
api.on(name,function(e)
local n=nets[e.server]
if n and e.nick then n.active[e.nick:lower()]=nil end
end)
end
api.on("disconnected",function(e)
local n=nets[e.server]
if n then n.active={}end
end)
local function life(server)
local c=cfgs[server]
return 60*(c and c.minutes or 15)
end
api.on("timer",function(e)
flushStats()
failed=false
if not load()then api.log("V4: config non leggibile");return end
local now=tonumber(e.timestamp)or 0
slowReady(now)
for g in pairs(graph)do
if now>=g[GL]and now-g[GL]>=TTL then forget(g)
else
local st=slowSamples[g]
if st and now-st[3]>21600 then slowForget(g)end
if slowSkipped[g]and now-slowSkipped[g]>21600 then slowSkipped[g]=nil end
if g[7]then local rows={};cRows(g[7],now,rows);g[7]=cPack(rows)end
if g[8]and now-g[8]>TTL then g[8]=nil end
if b2Talk[g]and now-b2Talk[g]>21600 then b2Talk[g]=nil end
if g[9]and now-g[9]>TTL then g[9]=nil end
if g[GW]then
for ch,h in pairs(g[GW])do
if now-h[HL]>life(g[GN].server)then g[GW][ch]=nil end
end
if not next(g[GW])then g[GW]=nil end
end
end
end
for _,n in pairs(nets)do
for k,g in pairs(n.active)do
local i=ni(g,k)
if not i or now-g[GA][i+1]>=TTL then n.active[k]=nil end
end
end
for key,at in pairs(unres)do
local server=key:match("^(.-)/")
if now-at>life(server)then unres[key]=nil end
end
local p=pend[e.server]
if p and now-(tonumber(p.at)or 0)>60 then pend[e.server]=nil end
local n=cursor[e.server]or 0
cursor[e.server]=(n+1)%SHARDS
local hist=readShard(n)
if not hist then return end
local touched=false
for id,r in pairs(hist)do
if id:sub(1,#e.server+1)==e.server.."/" and
(now-r.at>=TTL or(cfgs[e.server]and r.epoch~=cfgs[e.server].epoch))then
hist[id]=nil;touched=true
end
end
if touched and not savePart(n,hist)then
api.log("V4: pulizia fallita: "..n)
end
end)
local function show(s)api.show("AutoMod V4",s)end
local function slowMode(c,engine)
if not c[engine]then return "OFF" end
if not c[engine.."Live"]then return "MONITOR" end
return c.mode=="live" and "LIVE" or "MONITOR (modo globale; motore impostato su LIVE)"
end
local function help(topic)
if topic=="" or topic=="generale" then
show("/lua mod stato | on | off | modo monitor|live | canali add|drop #canale | canali list | close | reset")
show("Guide: watchdog, whitelist, azioni, stats; /lua mod identita (confronto nativo)")
show("/lua mod stats [oggi|ieri|1d|7d|30d|all] [#canale] [utc]")
elseif topic=="watchdog" or topic=="parametri" then
show("motore ripetizioni|annunci|b1 on|off; motore b2|c live|monitor|off; parametro somiglianza|finestra|credito|minparole|raffica|occorrenze N")
show("Annunci: minimo 3 (2-6); raffica 30s, 2 occorrenze; 0 disattiva raffica.")
show("Credito: +1 beneficio dopo 5 messaggi normali distinti, massimo -3; entrambi i motori attivi.")
elseif topic=="whitelist" then
show("/lua mod whitelist add NICK [#canale] | drop NICK | list")
elseif topic=="azioni" then
show("Escalation 24h: avviso; mute 2m e 15m; 3h ban+kick per account o +v, altrimenti mute; ban+kick 24h.")
else show("Argomenti: watchdog, parametri, whitelist, azioni")end
end
api.on("command",function(e)
local raw=e.text or ""
local op,rest=raw:match("^%s*mod%s+(%S+)%s*(.-)%s*$")
if not op then if raw:match("^%s*mod%s*$")then help("")end;return end
if op=="help" then help(rest);return end
if op=="close" and rest=="" then api.close_pms();return end
if op=="stats" then flushStats();statShow(e,rest);return end
if op=="identita" and rest=="" then
show(string.format("Identity native: %s; complete %d; missing/incomplete %d; volatile resets %d; legacy rows adopted %d",native.mode[e.server]and "ON"or "OFF",native.ok,native.missing,native.restarts,native.migrated))
show(string.format("Identity shadow: complete %d; missing %d; incomplete %d; legacy unresolved %d; same %d; possible split %d; possible join %d",shadow.ok,shadow.missing,shadow.incomplete,shadow.unresolved,shadow.same,shadow.split,shadow.join));return end
failed=false
if not load()then show("Archivio indisponibile; moderazione sospesa");return end
local c=config(e.server)
if op=="stato" then
local n=0 for _ in pairs(c.channels)do n=n+1 end
show(string.format("%s; modo %s; ripetizioni %s; annunci %s; canali %d; somiglianza %d%%; finestra %dm; credito -%d; minparole %d; raffica %ds; occorrenze %d",
c.on and "ON" or "OFF",c.mode,c.a and "ON" or "OFF",
c.b and "ON" or "OFF",n,c.similarity,c.minutes,c.credit,c.minwords,c.rapid,c.occ))
show("Motore B2: "..slowMode(c,"b2")..(slowPaused and "; campionamento sospeso (heap/API)"or ""))
show("Motore C: "..slowMode(c,"c").."; campioni lunghi "..slowN.."/128")
return
end
local old={}
for field,value in pairs(c)do old[field]=value end
old.channels={}
for ch in pairs(c.channels)do old.channels[ch]=true end
local function finish()
if saveCfg()then show("Configurazione aggiornata")else
cfgs[e.server]=old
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
if not saveCfg()then cfgs[e.server]=old;show("Modifica annullata: salvataggio fallito");return end
if c[group]~=old[group] or c[live]~=(old[live]or false)then
c[group.."Since"]=tonumber(e.timestamp)or 0
if group=="c"then
for g in pairs(graph)do
if g[GN].server==e.server then g[7],g[8],g[9]=nil,nil,nil end end
end
end
show("Motore "..group:upper()..": "..slowMode(c,group))
return
end
if value~="on" and value~="off" then
show("Uso: /lua mod motore ripetizioni|annunci on|off; motore b2|c live|monitor|off");return end
if group=="a" or group=="ripetizioni" then c.a=value=="on"
elseif group=="b" or group=="b1" or group=="annunci" then c.b=value=="on"
else show("Motori: ripetizioni, annunci (B1), b2 e c (live|monitor|off)");return end
finish()
elseif op=="parametro" then
local name,value=rest:match("^(%S+)%s+(%d+)$")
local n=tonumber(value)
local field=params[name]
if not n or not field then help("parametri");return end
local limits=ranges[field]
if n<limits[1]or n>limits[2]then
show(name..": "..limits[1]..".."..limits[2]);return end
c[field]=n
finish()
elseif op=="canali" then
if rest=="list" then
local list={}for ch in pairs(c.channels)do list[#list+1]=ch end
table.sort(list);show(#list>0 and table.concat(list,", ")or "Nessun canale")
return
end
local action,ch=rest:match("^(%S+)%s+(%S+)$")
if(action~="add" and action~="drop")or not ch or
not ch:match("^[#&+!][^,%s:%c]+$")or #ch>64 then
show("Uso: /lua mod canali add|drop #canale");return end
c.channels[ch:lower()]=action=="add" and true or nil;finish()
elseif op=="whitelist" then
if rest=="list" then
local names={}for key,nick in pairs(allow)do
names[#names+1]=nick.." ("..key..")" end
table.sort(names)
show(#names>0 and table.concat(names,", "):sub(1,480)or "Whitelist vuota")
return
end
local task,nick,ch=rest:match("^(%S+)%s+(%S+)%s*(.-)$")
if(task~="add" and task~="drop")or not nick or #nick>64 or
(task=="drop" and ch~="")then
show("Uso: /lua mod whitelist add NICK [#canale] | drop NICK | list");return
end
pend[e.server]=nil
if task=="drop" then
local previous={}
for key,v in pairs(allow)do if v==nick:lower()then
previous[key]=v;allow[key]=nil end end
if not next(previous)then show("Nickname non presente");return end
if not saveWL()then for key,v in pairs(previous)do allow[key]=v end
show("Errore salvataggio")
else show("Esclusione rimossa")end
return
end
local src=e.channel or ""
if ch=="" then
if src~="" then ch=src
else
for name in pairs(c.channels)do
if ch~="" then show("Indicare #canale dopo il nick");return end
ch=name
end
end
end
if not c.channels[ch:lower()]or(src~="" and src:lower()~=ch:lower())then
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
if saveCfg()then
for g in pairs(graph)do if g[GN].server==e.server then forget(g)end end
nets[e.server]=nil
native.ok=0;native.missing=0;native.restarts=0;native.migrated=0
shadow.rows={};shadow.ok=0;shadow.missing=0;shadow.incomplete=0;shadow.same=0;shadow.split=0;shadow.join=0;shadow.unresolved=0
show("Cronologia ed escalation azzerate")
else c.epoch=old.epoch;show("Reset non riuscito")end
else show("Comando ignoto: /lua mod help")end
end)
api.on("identity",function(e)
local p=pend[e.server]
if not p or e.token~=p.token or e.query~="user" then return end
pend[e.server]=nil
if not load()or not config(e.server).channels[p.channel]then return end
local u=e.user
local account=u and u.account_known and valid(u.account)or ""
if e.status~="ok" or not u or u.nick:lower()~=p.nick:lower()or
e.channel:lower()~=p.channel or account=="" or account=="*" or account=="0" then
show("Account NickServ non verificato");return end
local key=e.server.."|"..account
local previous=allow[key];allow[key]=p.nick:lower()
if not saveWL()then allow[key]=previous;show("Errore salvataggio")
else show("Whitelist aggiornata: "..p.nick.." ("..account..")")end
end)
