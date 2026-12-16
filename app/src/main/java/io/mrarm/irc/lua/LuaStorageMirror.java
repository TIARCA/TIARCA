package io.mrarm.irc.lua;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Worker-confined committed storage; a delta requires the exact known base. */
final class LuaStorageMirror {
    private static final byte[][] EMPTY = new byte[0][];
    private static final class Revision {
        final long version;
        final Map<String,byte[]> values;
        final byte[][] pairs;
        Revision(long version,Map<String,byte[]> values,byte[][] pairs) {
            this.version=version;this.values=values;this.pairs=pairs;
        }
    }
    private final Map<String, Revision> entries = new LinkedHashMap<String, Revision>(8, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Revision> eldest) {
            return size() > LuaScriptStore.MAX_SCRIPTS;
        }
    };

    void clear() { entries.clear(); }

    byte[][] resolve(String script,long version,boolean allowed,List<String> pairs) {
        return resolve(script,version,allowed,pairs,0);
    }

    byte[][] resolve(String script,long version,boolean allowed,List<String> pairs,long base) {
        if(!allowed){
            entries.remove(script);
            return base==0&&pairs!=null&&pairs.isEmpty()?EMPTY:null;
        }
        if(!LuaScriptStorage.validId(script)||version<=0||base<0)return null;
        Revision current=entries.get(script);
        if(base>0&&(current==null||current.version!=base||version<=base||pairs==null||pairs.isEmpty()))
            return null;
        if(pairs==null)return current!=null&&current.version==version?current.pairs:null;
        if(current!=null&&version<current.version)return null;
        if(pairs.size()>LuaScriptStorage.MAX_KEYS*2||pairs.size()%2!=0)return null;
        Map<String,byte[]> values=base==0?new LinkedHashMap<>():new LinkedHashMap<>(current.values);
        Set<String> keys=new HashSet<>();
        for(int i=0;i<pairs.size();i+=2){
            String key=pairs.get(i),value=pairs.get(i+1);
            if(!LuaStorageQuota.validKey(key)||!keys.add(key))return null;
            if(value==null){
                if(base==0||values.remove(key)==null)return null;
            }else{
                byte[] encoded=LuaStorageQuota.encodeValue(value);
                if(encoded==null)return null;
                values.put(key,encoded);
            }
        }
        if(values.size()>LuaScriptStorage.MAX_KEYS)return null;
        byte[][] encoded=new byte[values.size()*2][];
        int total=0,i=0;
        for(Map.Entry<String,byte[]> entry:values.entrySet()){
            byte[] key=entry.getKey().getBytes(StandardCharsets.UTF_8),value=entry.getValue();
            total+=key.length+value.length;
            if(total>LuaScriptStorage.MAX_TOTAL_BYTES)return null;
            encoded[i++]=key;encoded[i++]=value;
        }
        // Reject inconsistent reuse without changing the last valid mirror.
        if(current!=null&&version==current.version&&!java.util.Arrays.deepEquals(current.pairs,encoded))
            return null;
        entries.put(script,new Revision(version,values,encoded));
        return encoded;
    }
}
