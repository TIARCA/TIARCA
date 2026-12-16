package io.mrarm.irc.lua;

import android.os.Bundle;
import java.util.ArrayList;
import java.util.List;

/** Conservative small-envelope budget; never serialize twice merely to measure a Parcel.
 * The bound is intentionally far below Binder's shared transaction buffer. */
final class LuaIpcBatch {
    static final int MAX_EVENTS=8;
    private static final long MAX_BYTES=64*1024L;
    private LuaIpcBatch(){}
    static boolean fits(List<Bundle> events){
        if(events.size()<2||events.size()>MAX_EVENTS)return false;
        long bytes=1024;
        for(Bundle event:events){
            if(event==null)return false;
            bytes+=256;
            for(String key:event.keySet()){
                bytes+=128L+stringBytes(key)+valueBytes(event.get(key));
                if(bytes>MAX_BYTES)return false;
            }
        }
        return bytes<=MAX_BYTES;
    }
    private static long stringBytes(String value){return value==null?16:16L+2L*value.length();}
    private static long valueBytes(Object value){
        if(value==null||value instanceof Integer||value instanceof Long||value instanceof Boolean)return 32;
        if(value instanceof String)return stringBytes((String)value);
        if(value instanceof int[])return 32L+4L*((int[])value).length;
        if(value instanceof String[]){
            long n=32;
            for(String s:(String[])value){n+=stringBytes(s);if(n>MAX_BYTES)break;}
            return n;
        }
        if(value instanceof ArrayList){
            long n=32;
            for(Object item:(ArrayList<?>)value){
                if(item!=null&&!(item instanceof String))return MAX_BYTES+1;
                n+=stringBytes((String)item);if(n>MAX_BYTES)break;
            }
            return n;
        }
        // New/unknown wire types take the existing single-request path.
        return MAX_BYTES+1;
    }
}
