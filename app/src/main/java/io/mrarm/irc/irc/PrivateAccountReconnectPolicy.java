package io.mrarm.irc.irc;

import io.mrarm.chatlib.irc.IRCCaseMapping;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Strict PVT policy. Technical graph edges alone never authorize a history move. */
public final class PrivateAccountReconnectPolicy {
    private PrivateAccountReconnectPolicy() {}

    public static boolean authenticated(String account) {
        return account!=null&&!account.isEmpty()&&!"*".equals(account)&&!"0".equals(account);
    }

    public static Map<String,String> findRenames(List<String> queries,Map<String,String> bound,
            Map<String,String> live,IRCCaseMapping mapping) {
        Map<String,String> result=new LinkedHashMap<>();
        if(queries==null||bound==null||live==null||mapping==null)return result;
        for(String old:queries) {
            if(old==null||contains(live,old,mapping))continue;
            String account=bound.get(old);
            if(!authenticated(account))continue;
            String candidate=null;
            boolean ambiguous=false;
            for(Map.Entry<String,String> entry:live.entrySet()) {
                if(entry.getKey()==null||!authenticated(entry.getValue())||!mapping.equals(account,entry.getValue()))continue;
                if(candidate!=null&&!mapping.equals(candidate,entry.getKey())) {ambiguous=true;break;}
                candidate=entry.getKey();
            }
            if(ambiguous||candidate==null||contains(queries,candidate,mapping))continue;
            // Do not move two old histories to one current nickname.
            int sources=0;
            for(String query:queries) {
                String other=bound.get(query);
                if(authenticated(other)&&mapping.equals(account,other))sources++;
            }
            if(sources==1)result.put(old,candidate);
        }
        return result;
    }

    private static boolean contains(Map<String,String> values,String nick,IRCCaseMapping mapping) {
        for(String key:values.keySet())if(key!=null&&mapping.equals(key,nick))return true;
        return false;
    }
    private static boolean contains(List<String> values,String nick,IRCCaseMapping mapping) {
        for(String key:values)if(key!=null&&mapping.equals(key,nick))return true;
        return false;
    }
}
