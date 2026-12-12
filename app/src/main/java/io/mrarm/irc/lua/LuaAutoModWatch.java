package io.mrarm.irc.lua;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Event-local A/B1 watchdog state. The five A references and six B groups
 * are existing rule semantics, not an archive capacity or user-count limit. */
final class LuaAutoModWatch {
    static final String META="v4.watch.meta";
    static final int MAX_AGE=7200;
    private LuaAutoModWatch() {}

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
