package io.mrarm.irc.lua;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Host JNI fixture: the same reducers as Android, with an in-memory
 * row store instead of SQLite. The real database protocol is tested separately. */
final class HostAutoModSamples {
    private static final Map<String,List<LuaAutoModSamples.Row>> rows=new HashMap<>();
    private static final Map<String,Map<Long,LuaAutoModWatch.State>> watches=new HashMap<>();
    private static final Map<String,List<LuaAutoModStats.Bucket>> stats=new HashMap<>();
    private static final Map<Long,List<LuaAutoModWatch.Ref>> references=new HashMap<>();
    private static final Map<String,String> infractions=new HashMap<>();
    private static final Map<String,Settings> settings=new HashMap<>();
    private static final class Settings implements LuaAutoModConfig.Rows {
        final Map<String,String> configs=new HashMap<>();
        final Map<String,java.util.TreeSet<String>> channels=new HashMap<>();
        final Map<String,Map<String,String>> whitelist=new HashMap<>();
        boolean invalid;
        java.util.TreeSet<String> channels(String server){return channels.computeIfAbsent(server,k->new java.util.TreeSet<>());}
        Map<String,String> whitelist(String server){return whitelist.computeIfAbsent(server,k->new HashMap<>());}
        public String config(String server){return configs.get(server);}
        public void config(String server,String wire){configs.put(server,wire);}
        public boolean channel(String server,String channel){return channels(server).contains(channel);}
        public long count(String server){return channels(server).size();}
        public String only(String server){return count(server)==1?channels(server).first():null;}
        public void channel(String server,String channel,boolean add){if(add)channels(server).add(channel);else channels(server).remove(channel);}
        public boolean allowed(String server,String account){return whitelist(server).containsKey(account);}
        public void allow(String server,String account,String nick){whitelist(server).put(account,nick);}
        public boolean hasNick(String nick){return whitelist.values().stream().anyMatch(map->map.containsValue(nick));}
        public void dropNick(String nick){whitelist.values().forEach(map->map.values().removeIf(nick::equals));}
        public String list(String server,boolean wl,long page) {
            java.util.TreeSet<String> sorted=new java.util.TreeSet<>();
            if(wl)whitelist.forEach((net,map)->map.forEach((acct,nick)->sorted.add(nick+" ("+net+"|"+acct+")")));
            else sorted.addAll(channels(server));
            LuaAutoModConfig.Page p=new LuaAutoModConfig.Page(page);
            for(String line:sorted)if(!p.accept(line))break;
            return p.result(wl);
        }
    }
    private static Settings settings(String script){return settings.computeIfAbsent(script,k->new Settings());}
    static boolean configuredChannel(String script,String server,String channel){return settings(script).channel(server,channel);}
    static boolean allowed(String script,String server,String account){return settings(script).allowed(server,account);}
    static void invalidConfig(String script,boolean invalid){settings(script).invalid=invalid;}
    private static long next;
    static void clear(){rows.clear();watches.clear();stats.clear();references.clear();infractions.clear();settings.clear();next=0;}
    static void seedInfraction(String script,String server,String instance,String epoch,long node,int level,long at) {
        infractions.put(script+"/"+server+"/"+instance+"/"+epoch+"/"+node,level+","+at);
    }
    static String infraction(String script,String server,String instance,String epoch,long node) {
        return infractions.get(script+"/"+server+"/"+instance+"/"+epoch+"/"+node);
    }
    static Map<String,String> infractionSnapshot(){return new HashMap<>(infractions);}
    private static String strongest(String prefix,List<Long> nodes,long now) {
        int level=0;long at=0;
        for(Long id:nodes) {
            String row=infractions.get(prefix+id);
            if(row==null)continue;
            String[] f=row.split(",",-1);
            int l=Integer.parseInt(f[0]);long t=Long.parseLong(f[1]);
            if(t<=now&&now-t<86400&&(l>level||l==level&&t>at)){level=l;at=t;}
        }
        return level+","+at;
    }
    private static byte[] b(String s){return NativeLuaRuntime.utf8(s);}
    private static String s(byte[] v){return NativeLuaRuntime.decode(v);}

    private static byte[][] append(byte[][] storage,Map<String,String> values) {
        byte[][] out=Arrays.copyOf(storage,storage.length+2*values.size());
        int i=storage.length;
        for(Map.Entry<String,String> e:values.entrySet()){out[i++]=b(e.getKey());out[i++]=b(e.getValue());}
        return out;
    }
    static byte[][] dispatchWithIdentity(String script,String event,byte[] server,byte[] channel,
            byte[] nick,byte[] text,byte[] type,long time,byte[][] channels,int[] counts,
            boolean channelsTruncated,byte[][] users,boolean usersTruncated,boolean canRead,
            byte[][] storage,boolean canStore,byte[][] sender) {
        return dispatchWithMetadata(script,event,server,channel,nick,text,type,time,channels,counts,
                channelsTruncated,users,usersTruncated,canRead,storage,canStore,sender,0,
                new byte[0],new byte[0][],null);
    }

    static byte[][] dispatchWithMetadata(String script,String event,byte[] server,byte[] channel,
            byte[] nick,byte[] text,byte[] type,long time,byte[][] channels,int[] counts,
            boolean channelsTruncated,byte[][] users,boolean usersTruncated,boolean canRead,
            byte[][] storage,boolean canStore,byte[][] sender,long revision,byte[] source,
            byte[][] realnames,byte[][] state) {
        try {
            String[] wire=sender!=null&&sender.length>5?s(sender[5]).split("\\|",-1):new String[0];
            List<Long> nodes=new ArrayList<>();
            long node=0;
            if(wire.length==7&&"native".equals(wire[0])&&wire[3].length()==36&&!"0".equals(wire[4])&&
                    (!"4".equals(wire[5])||wire[4].equals(wire[6]))&&"message".equals(event)&&
                    "normal".equals(s(type))&&canStore&&canRead) {
                try {
                    node=Long.parseLong(wire[4]);
                    for(String id:wire[6].split(","))nodes.add(Long.parseLong(id));
                    if(!nodes.contains(node)||nodes.size()!=new java.util.HashSet<>(nodes).size())node=0;
                }catch(NumberFormatException invalid){node=0;}
            }
            Settings preferences=settings(script);
            Map<String,String> configProjection=new HashMap<>();
            String epoch="1";
            if(canStore) {
                epoch=Long.toString(LuaAutoModConfig.project(preferences,configProjection,s(server),s(channel),
                        canRead&&sender!=null&&sender.length>=5?s(sender[3]):null,
                        "command".equals(event)?s(text):null));
                if(preferences.invalid)configProjection.put(LuaAutoModConfig.CONFIG,"invalid-row");
            }
            String prefix=node>0?script+"/"+s(server)+"/"+wire[3]+"/"+epoch+"/":"";
            String ch=s(channel).toLowerCase(java.util.Locale.ROOT);
            LuaAutoModWatch.Projection watch=null;
            Map<Long,LuaAutoModWatch.State> scoped=null;
            Map<String,String> watchState=null;
            byte[][] projected=append(storage,configProjection);
            if("timer".equals(event))infractions.entrySet().removeIf(e ->
                    e.getKey().startsWith(script+"/")&&time-Long.parseLong(e.getValue().split(",")[1])>=86400);
            LuaAutoModStats.Request query="command".equals(event)?LuaAutoModStats.request(s(text),time):null;
            String statsPrefix=script+"/"+s(server)+"/";
            if(query!=null) {
                LuaAutoModStats.Summary aggregate=new LuaAutoModStats.Summary(query);
                for(Map.Entry<String,List<LuaAutoModStats.Bucket>> e:stats.entrySet()) {
                    if(!e.getKey().startsWith(statsPrefix)||
                            (query.channel!=null&&!e.getKey().equals(statsPrefix+query.channel)))continue;
                    for(LuaAutoModStats.Bucket bucket:e.getValue()) {
                        aggregate.coverage(bucket.at,0);
                        if(query.all()||(bucket.at>=query.from&&bucket.at<query.to))aggregate.add(bucket.kind,bucket.count);
                    }
                }
                projected=append(projected,java.util.Collections.singletonMap(LuaAutoModStats.RESULT,aggregate.render()));
            }
            if(node>0) {
                watch=new LuaAutoModWatch.Projection(ch,wire[1]+":"+wire[2],nodes);
                scoped=watches.get(prefix+ch);
                if(scoped!=null)for(Long member:nodes) {
                    LuaAutoModWatch.State previous=scoped.get(member);
                    if(previous!=null)watch.accept(previous,time);
                }
                watchState=watch.values();
                projected=append(projected,watchState);
                projected=append(projected,java.util.Collections.singletonMap("v4.infraction",strongest(prefix,nodes,time)));
            }
            byte[][] reply=NativeLuaRuntime.dispatchWithMetadata(script,event,server,channel,nick,text,type,time,
                    channels,counts,channelsTruncated,users,usersTruncated,canRead,projected,canStore,sender,
                    canStore?0:revision,source,realnames,state);
            if(reply==null||!"OK".equals(s(reply[0])))return reply;
            LuaAutoModSamples.Summary summary=null;
            if(reply.length==4&&"store".equals(s(reply[1]))&&LuaAutoModSamples.REQUEST.equals(s(reply[2]))) {
                if(node<=0)throw new AssertionError("Missing native sender for sample request");
                String description=s(reply[3]);
                String slow=LuaAutoModWatch.slowDescription(description);
                Map<String,String> extra=new HashMap<>();
                if(slow!=null) {
                    summary=new LuaAutoModSamples.Summary(LuaAutoModSamples.Description.parse(slow,time),time,ch);
                    for(Long id:nodes) {
                        List<LuaAutoModSamples.Row> history=rows.get(prefix+id);
                        if(history!=null)for(LuaAutoModSamples.Row row:history)summary.accept(row);
                    }
                    extra.put(LuaAutoModSamples.RESULT,summary.finish());
                }
                if(LuaAutoModWatch.combined(description)) {
                    LuaAutoModWatch.Selection selection=watch.prepare(LuaAutoModWatch.Query.parse(description),time);
                    if(!watch.reset)
                        for(LuaAutoModWatch.Ref r:references.getOrDefault(watch.owner(),java.util.Collections.emptyList()))
                            selection.accept(r);
                    extra.putAll(selection.values());
                }
                reply=NativeLuaRuntime.dispatchWithMetadata(script,event,server,channel,nick,text,type,time,
                        channels,counts,channelsTruncated,users,usersTruncated,canRead,append(projected,extra),
                        canStore,sender,0,source,realnames,state);
                if(reply==null||!"OK".equals(s(reply[0])))return reply;
            }
            List<byte[]> out=new ArrayList<>();out.add(reply[0]);
            LuaAutoModSamples.Row row=null;
            boolean changed=false,watchDone=false;
            LuaAutoModWatch.Ref update=null;
            int stat=0,infraction=0;
            for(int i=1;i<reply.length;i+=3) {
                String kind=s(reply[i]),key=s(reply[i+1]),value=s(reply[i+2]);
                if(("store".equals(kind)||"erase".equals(kind))&&LuaAutoModConfig.reserved(key)) {
                    if(node>0)throw new AssertionError("Configuration update during moderation");
                    LuaAutoModConfig.apply(preferences,s(server),kind,key,value);
                } else if("store".equals(kind)&&"v4.infraction.record".equals(key)) {
                    if(node<=0||infraction!=0||!value.matches("[1-5]"))
                        throw new AssertionError("Invalid native infraction");
                    infraction=Integer.parseInt(value);
                } else if("v4.infraction".equals(key)) {
                    throw new AssertionError("Read-only native infraction");
                } else if("store".equals(kind)&&LuaAutoModStats.RECORD.equals(key)) {
                    if(node<=0||stat!=0)throw new AssertionError("Invalid statistic scope");
                    stat=LuaAutoModStats.category(value);
                } else if("store".equals(kind)&&LuaAutoModSamples.DONE.equals(key)) {
                    if(summary==null||row!=null)throw new AssertionError("Invalid sample completion");
                    row=summary.record(value);
                } else if("store".equals(kind)&&LuaAutoModWatch.DONE.equals(key)) {
                    if(watch==null||watch.selection==null||watchDone)throw new AssertionError("Invalid watchdog completion");
                    update=watch.selection.update(value);watchDone=true;
                } else if(("store".equals(kind)||"erase".equals(kind))&&LuaAutoModWatch.key(key)) {
                    if(watchState==null)throw new AssertionError("Missing watchdog scope");
                    if("store".equals(kind))watchState.put(key,value);else watchState.remove(key);
                    changed=true;
                } else {out.add(reply[i]);out.add(reply[i+1]);out.add(reply[i+2]);}
            }
            if(summary!=null&&row==null)throw new AssertionError("Missing sample completion");
            if(watch!=null&&watch.selection!=null&&!watchDone)throw new AssertionError("Missing watchdog completion");
            if(changed||update!=null) {
                LuaAutoModWatch.validate(watchState,time,true);
                Map<Long,LuaAutoModWatch.State> target=watches.computeIfAbsent(prefix+ch,ignored->new HashMap<>());
                long owner=watch.owner();
                if(owner==0)owner=++next;
                for(Long member:nodes) {
                    LuaAutoModWatch.State old=target.remove(member);
                    if(old!=null&&old.id!=owner)references.remove(old.id);
                }
                List<LuaAutoModWatch.Ref> groups=references.computeIfAbsent(owner,ignored->new ArrayList<>());
                if(watch.reset)groups.clear();
                groups.removeIf(r -> time-r.expiryAnchor()>LuaAutoModWatch.MAX_AGE);
                if(update!=null) {
                    final LuaAutoModWatch.Ref value=update;
                    final long matched=watch.selection.match==null?0:watch.selection.match.id;
                    groups.removeIf(r -> r.id==matched||(r.kind.equals(value.kind)&&r.groupKey().equals(value.groupKey())));
                    groups.add(new LuaAutoModWatch.Ref(++next,value.kind,value.hex));
                }
                target.put(node,new LuaAutoModWatch.State(owner,time,watch.revision,watch.members,watchState));
            }
            if(infraction!=0)infractions.put(prefix+node,infraction+","+time);
            if(row!=null&&row.useful())rows.computeIfAbsent(prefix+node,ignored->new ArrayList<>()).add(row);
            if(stat!=0)stats.computeIfAbsent(statsPrefix+ch,ignored->new ArrayList<>()).add(new LuaAutoModStats.Bucket(time,stat,1));
            return out.toArray(new byte[0][]);
        } catch(java.io.IOException ex){throw new AssertionError(ex);}
    }
}
