package io.mrarm.irc.lua;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Event-local A/B1 metadata and streaming reference selection. */
final class LuaAutoModWatch {
    static final String META="v4.watch.meta";
    static final int MAX_AGE=7200;
    static final String RESULT="v4.watch.result", MATCH="v4.watch.match", DONE="v4.watch.done";
    private LuaAutoModWatch() {}

    static boolean protocol(String key) {
        return RESULT.equals(key)||MATCH.equals(key)||DONE.equals(key)||
                (key!=null&&key.matches("v4\\.watch\\.recent[1-4]"));
    }

    static boolean combined(String wire) {return wire!=null&&wire.startsWith("W1\n");}
    static String slowDescription(String wire) throws IOException {
        if(!combined(wire))return wire;
        String[] parts=wire.split("\n",-1);
        if(parts.length!=3)throw new IOException("Invalid combined watchdog request");
        return parts[2].isEmpty()?null:parts[2];
    }

    static final class Query {
        final String kind,key;
        final int window;
        final double similarity;
        Query(String kind,String key,int window,double similarity) {
            this.kind=kind;this.key=key;this.window=window;this.similarity=similarity;
        }
        static Query parse(String wire) throws IOException {
            try {
                String[] parts=wire.split("\n",-1);
                if(parts.length!=3||!"W1".equals(parts[0]))throw new IllegalArgumentException();
                String[] f=parts[1].split(",",-1);
                if(f.length!=4||!f[0].matches("[abn]"))throw new IllegalArgumentException();
                double seconds=Double.parseDouble(f[1]),pct=Double.parseDouble(f[2]);
                if(!Double.isFinite(seconds)||!Double.isFinite(pct)||
                        seconds<60||seconds>MAX_AGE||pct<50||pct>100)throw new IllegalArgumentException();
                int window=(int)Math.floor(seconds);
                String key=decodeKey(f[3]);
                if("n".equals(f[0])!=key.isEmpty())throw new IllegalArgumentException();
                return new Query(f[0],key,window,pct);
            } catch(IllegalArgumentException ex){throw new IOException("Invalid watchdog query",ex);}
        }
        String diskKey() {
            return hex(("b".equals(kind)?base(key):key).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        }
    }

    private static byte[] unhex(String hex) {
        if(hex==null||(hex.length()&1)!=0||hex.length()>8192)throw new IllegalArgumentException();
        byte[] raw=new byte[hex.length()/2];
        for(int i=0;i<raw.length;i++){
            int hi=Character.digit(hex.charAt(2*i),16),lo=Character.digit(hex.charAt(2*i+1),16);
            if(hi<0||lo<0||hex.charAt(2*i)>127||hex.charAt(2*i+1)>127)throw new IllegalArgumentException();
            raw[i]=(byte)((hi<<4)|lo);
        }
        return raw;
    }
    private static String hex(byte[] bytes) {
        char[] result=new char[bytes.length*2];
        String digits="0123456789abcdef";
        for(int i=0;i<bytes.length;i++){int b=bytes[i]&255;result[2*i]=digits.charAt(b>>>4);result[2*i+1]=digits.charAt(b&15);}
        return new String(result);
    }
    private static String decodeKey(String value) {
        return new String(unhex(value),java.nio.charset.StandardCharsets.ISO_8859_1);
    }
    private static String base(String key) {
        return key.startsWith("~")&&key.length()>=2?"~"+key.substring(2):key;
    }

    static final class Ref {
        final long id,at,count,first;
        final String kind,key,source,hex;
        Ref(long id,String kind,String hex) throws IOException {
            this.id=id;this.kind=kind;this.hex=hex;
            try {
                java.nio.ByteBuffer b=java.nio.ByteBuffer.wrap(unhex(hex)).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                at=b.getLong();count=b.getLong();first=b.getLong();
                key=field(b);source=field(b);field(b);
                if(b.hasRemaining()||key.isEmpty()||at<=0||count<=0||first<0||
                        (!"a".equals(kind)&&!"b".equals(kind))||
                        ("a".equals(kind)?first>1:first==0||first>at))throw new IllegalArgumentException();
            } catch(RuntimeException invalid){throw new IOException("Invalid watchdog reference",invalid);}
        }
        String groupKey(){return "b".equals(kind)?base(key):key;}
        String diskKey(){return hex(groupKey().getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));}
        long expiryAnchor(){return "b".equals(kind)?first:at;}
        private static String field(java.nio.ByteBuffer b) {
            byte[] v=new byte[Short.toUnsignedInt(b.getShort())];b.get(v);
            return new String(v,java.nio.charset.StandardCharsets.ISO_8859_1);
        }
    }

    private static String[] words(String s) {
        return s.isEmpty()?new String[0]:s.split("[ \\t\\n\\r\\f\\x0B]+");
    }

    /** Same multiset Dice coefficient as Lua similar(). */
    private static double similarity(String[] input,Map<String,Integer> frequencies,String key) {
        String[] other=words(key);
        if(input.length==0||other.length==0)return 0;
        Map<String,Integer> remaining=new java.util.HashMap<>(frequencies);
        int shared=0;
        for(String word:other){
            int n=remaining.getOrDefault(word,0);
            if(n>0){shared++;remaining.put(word,n-1);}
        }
        return 200.0*shared/(input.length+other.length);
    }

    static final class Selection {
        final Query query;
        final long now;
        final String[] input;
        final Map<String,Integer> frequencies=new java.util.HashMap<>();
        final List<Ref> recent=new ArrayList<>(4);
        Ref match;
        double best=-1;
        Selection(Query query,long now) {
            this.query=query;this.now=now;
            input="a".equals(query.kind)?words(query.key):new String[0];
            for(String word:input)frequencies.merge(word,1,Integer::sum);
        }
        void accept(Ref r) {
            if(!query.kind.equals(r.kind)||r.at>now||now-r.expiryAnchor()>query.window)return;
            if("b".equals(r.kind)) {
                if(r.groupKey().equals(base(query.key))&&(match==null||r.id>match.id))match=r;
                return;
            }
            if(!"a".equals(r.kind))return;
            double pct=r.key.equals(query.key)?100:similarity(input,frequencies,r.key);
            // Exact matches win over similar ones; ties choose the latest update.
            double rank=r.key.equals(query.key)?101:pct;
            if(pct>=query.similarity&&(rank>best||(rank==best&&(match==null||r.id>match.id)))) {
                best=rank;match=r;
            }
            int i=0;while(i<recent.size()&&recent.get(i).id>r.id)i++;
            if(i<4){recent.add(i,r);if(recent.size()>4)recent.remove(4);}
        }
        Map<String,String> values() {
            Map<String,String> result=new LinkedHashMap<>();
            result.put(RESULT,"1");
            if(match!=null)result.put(MATCH,match.hex);
            else for(int i=0;i<recent.size();i++)result.put("v4.watch.recent"+(i+1),recent.get(i).hex);
            return result;
        }
        Ref update(String value) throws IOException {
            if("-".equals(value))return null;
            Ref r=new Ref(0,query.kind,value);
            if("n".equals(query.kind)||r.at!=now||
                    !r.groupKey().equals("b".equals(query.kind)?base(query.key):query.key)||
                    (match==null?(r.count!=1||("b".equals(r.kind)&&r.first!=now)):
                            (r.count!=match.count+1||("b".equals(r.kind)&&r.first!=match.first))))
                throw new IOException("Watchdog update does not match prepared reference");
            return r;
        }
    }

    static boolean key(String key) {
        return META.equals(key)||(key!=null&&key.matches("v4\\.watch\\.(?:a[1-5]|b[1-6])"));
    }

    static final class State {
        final long id,at;
        final String revision;
        final Set<Long> members;
        final Map<String,String> values;
        State(long id,long at,String revision,Set<Long> members,Map<String,String> values) {
            this.id=id;this.at=at;this.revision=revision;this.members=members;this.values=values;
        }
    }

    static final class Projection {
        final String channel,revision;
        final Set<Long> members;
        final List<Long> oldIds=new ArrayList<>();
        private State chosen;
        Selection selection;
        boolean reset;
        private boolean conflict;
        Projection(String channel,String revision,List<Long> members) {
            this.channel=channel;this.revision=revision;this.members=new HashSet<>(members);
        }
        void accept(State state,long now) {
            oldIds.add(state.id);
            if(now<state.at||now-state.at>MAX_AGE||!revision.equals(state.revision))return;
            // Do not reuse a state containing samples from a separated node.
            if(!members.containsAll(state.members)) {conflict=true;return;}
            if(chosen!=null){conflict=true;return;}
            chosen=state;
        }
        Map<String,String> values() {
            return conflict||chosen==null?new LinkedHashMap<>():new LinkedHashMap<>(chosen.values);
        }
        long owner() {return conflict||chosen==null?0:chosen.id;}
        Selection prepare(Query query,long now) {
            reset=owner()==0||now-chosen.at>query.window;
            selection=new Selection(query,now);
            return selection;
        }
    }

    static void validate(Map<String,String> values,long now,boolean updated) throws IOException {
        String meta=values.get(META);
        if(meta==null) {
            if(!values.isEmpty()||updated)throw new IOException("Missing watchdog metadata");
            return;
        }
        try {
            String[] f=meta.split(",",-1);
            if(f.length!=4)throw new IllegalArgumentException();
            Long.parseLong(f[0]);long at=Long.parseLong(f[1]),talk=Long.parseLong(f[2]);
            LuaAutoModSamples.bit(f[3]);
            if(at<=0||at>now||(updated&&at!=now)||talk<0||talk>at)throw new IllegalArgumentException();
            for(Map.Entry<String,String> e:values.entrySet()) {
                if(META.equals(e.getKey()))continue;
                String hex=e.getValue();
                if(!key(e.getKey())||hex==null||hex.isEmpty()||hex.length()%2!=0||hex.length()>8192)
                    throw new IllegalArgumentException();
                byte[] raw=new byte[hex.length()/2];
                for(int i=0;i<raw.length;i++) {
                    int hi=Character.digit(hex.charAt(2*i),16),lo=Character.digit(hex.charAt(2*i+1),16);
                    if(hi<0||lo<0||hex.charAt(2*i)>127||hex.charAt(2*i+1)>127)
                        throw new IllegalArgumentException();
                    raw[i]=(byte)((hi<<4)|lo);
                }
                java.nio.ByteBuffer b=java.nio.ByteBuffer.wrap(raw).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                long t=b.getLong(),count=b.getLong(),first=b.getLong();
                boolean ad=e.getKey().startsWith("v4.watch.b");
                if(t<=0||t>at||count<=0||first<0||(ad?(first==0||first>t):first>1))
                    throw new IllegalArgumentException();
                for(int i=0;i<3;i++){int len=Short.toUnsignedInt(b.getShort());if(i==0&&len==0)throw new IllegalArgumentException();b.position(b.position()+len);}
                if(b.hasRemaining())throw new IllegalArgumentException();
            }
            for(String prefix:new String[]{"v4.watch.a","v4.watch.b"}) {
                boolean gap=false;int count=prefix.endsWith("a")?5:6;
                for(int i=1;i<=count;i++) {
                    if(!values.containsKey(prefix+i))gap=true;
                    else if(gap)throw new IllegalArgumentException();
                }
            }
        } catch(RuntimeException invalid){throw new IOException("Invalid A/B1 watchdog state",invalid);}
    }
}
