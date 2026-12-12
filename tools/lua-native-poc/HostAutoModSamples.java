package io.mrarm.irc.lua;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Host JNI fixture: the same streaming reducer as Android, with an in-memory
 * row store instead of SQLite. The real database protocol is tested separately. */
final class HostAutoModSamples {
    private static final Map<String,List<LuaAutoModSamples.Row>> rows=new HashMap<>();
    static void clear(){rows.clear();}
    private static byte[] b(String s){return NativeLuaRuntime.utf8(s);}
    private static String s(byte[] v){return NativeLuaRuntime.decode(v);}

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
        byte[][] first=NativeLuaRuntime.dispatchWithMetadata(script,event,server,channel,nick,text,type,time,
                channels,counts,channelsTruncated,users,usersTruncated,canRead,storage,canStore,sender,
                revision,source,realnames,state);
        if(first==null||first.length!=4||!"OK".equals(s(first[0]))||!"store".equals(s(first[1]))||
                !LuaAutoModSamples.REQUEST.equals(s(first[2])))return first;
        try {
            String[] wire=s(sender[5]).split("\\|",-1);
            if(wire.length!=7||wire[3].isEmpty()||"0".equals(wire[4]))
                throw new AssertionError("Missing native sender for sample request");
            String epoch="1";
            for(int i=0;i<storage.length;i+=2)if("v4.cfg".equals(s(storage[i])))
                for(String line:s(storage[i+1]).split("\n")) {
                    String[] f=line.split("\\t",-1);
                    if(f.length>=10&&f[0].equals(s(server)))epoch=f[9];
                }
            String prefix=script+"/"+s(server)+"/"+wire[3]+"/"+epoch+"/";
            LuaAutoModSamples.Summary summary=new LuaAutoModSamples.Summary(
                    LuaAutoModSamples.Description.parse(s(first[3]),time),time,s(channel).toLowerCase(java.util.Locale.ROOT));
            for(String id:wire[6].split(",")) {
                List<LuaAutoModSamples.Row> history=rows.get(prefix+id);
                if(history!=null)for(LuaAutoModSamples.Row row:history)summary.accept(row);
            }
            byte[][] next=Arrays.copyOf(storage,storage.length+2);
            next[storage.length]=b(LuaAutoModSamples.RESULT);next[storage.length+1]=b(summary.finish());
            byte[][] second=NativeLuaRuntime.dispatchWithMetadata(script,event,server,channel,nick,text,type,time,
                    channels,counts,channelsTruncated,users,usersTruncated,canRead,next,canStore,sender,
                    0,source,realnames,state);
            if(second==null||!"OK".equals(s(second[0])))return second;
            List<byte[]> out=new ArrayList<>();out.add(second[0]);
            LuaAutoModSamples.Row row=null;
            for(int i=1;i<second.length;i+=3) {
                if("store".equals(s(second[i]))&&LuaAutoModSamples.DONE.equals(s(second[i+1]))) {
                    if(row!=null)throw new AssertionError("Duplicate sample completion");
                    row=summary.record(s(second[i+2]));
                } else {out.add(second[i]);out.add(second[i+1]);out.add(second[i+2]);}
            }
            if(row==null)throw new AssertionError("Missing sample completion");
            if(row.useful())rows.computeIfAbsent(prefix+wire[4],ignored->new ArrayList<>()).add(row);
            return out.toArray(new byte[0][]);
        } catch(java.io.IOException ex){throw new AssertionError(ex);}
    }
}
