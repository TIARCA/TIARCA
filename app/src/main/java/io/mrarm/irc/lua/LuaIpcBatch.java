package io.mrarm.irc.lua;

import android.os.Bundle;
import java.util.Arrays;
import java.util.List;
import static io.mrarm.irc.lua.LuaDiagnosticService.*;

/** Conservative envelope budget without a second Parcel serialization. */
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
                bytes+=144L+2L*key.length()+valueBytes(event,key);
                if(bytes>MAX_BYTES)return false;
            }
        }
        return true;
    }
    private static long valueBytes(Bundle b,String key){
        switch(key){
            case EXTRA_SCRIPT_ID:case EXTRA_EVENT:case EXTRA_SERVER:case EXTRA_CHANNEL:
            case EXTRA_NICK:case EXTRA_TEXT:case EXTRA_MESSAGE_TYPE:case EXTRA_SOURCE_ID:
            case EXTRA_HISTORY_IDENT:case EXTRA_HISTORY_HOST:
                String s=b.getString(key);
                return s==null?MAX_BYTES:16L+2L*s.length();
            case EXTRA_TIME:case EXTRA_STORAGE_VERSION:case EXTRA_STORAGE_BASE:
                return b.getLong(key,Long.MIN_VALUE)==Long.MIN_VALUE?MAX_BYTES:32;
            case EXTRA_REQUEST_ID:
                return b.getInt(key,Integer.MIN_VALUE)==Integer.MIN_VALUE?MAX_BYTES:32;
            case EXTRA_CHANNELS_TRUNCATED:case EXTRA_USERS_TRUNCATED:
            case EXTRA_CAN_READ_USERS:case EXTRA_CAN_STORE:
                return b.getBoolean(key,true)==b.getBoolean(key,false)?32:MAX_BYTES;
            case EXTRA_CHANNEL_COUNTS:
                int[] counts=b.getIntArray(key);
                return counts==null?MAX_BYTES:32L+4L*counts.length;
            case EXTRA_SENDER:
                String[] sender=b.getStringArray(key);
                return sender==null?MAX_BYTES:strings(Arrays.asList(sender));
            case EXTRA_CHANNEL_NAMES:case EXTRA_USER_FIELDS:case EXTRA_ROSTER_REALNAMES:
            case EXTRA_STORAGE_PAIRS:case EXTRA_CHANNEL_STATE:
                return strings(b.getStringArrayList(key));
            default:return MAX_BYTES; // Unknown fields use single-request transport.
        }
    }
    private static long strings(List<?> values){
        if(values==null)return MAX_BYTES;
        long n=32;
        for(Object value:values){
            if(value!=null&&!(value instanceof String))return MAX_BYTES;
            n+=value==null?16:16L+2L*((String)value).length();
            if(n>MAX_BYTES)break;
        }
        return n;
    }
}
