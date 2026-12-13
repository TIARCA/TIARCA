package io.mrarm.irc.lua;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Bounded event projection of unbounded, row-oriented AutoMod preferences.
 * No channel/whitelist collection is ever needed in the Lua VM. */
final class LuaAutoModConfig {
    static final String CONFIG="v4.config", WRITE="v4.config.write", CHANNEL="v4.channel",
            COUNT="v4.channel.count", ONLY="v4.channel.only", ADD="v4.channel.add", DROP="v4.channel.drop",
            EXEMPT="v4.whitelisted", ALLOW="v4.whitelist.add", DISALLOW="v4.whitelist.drop",
            PRESENT="v4.whitelist.present", LIST="v4.config.list";
    static boolean legacy(String key){return "v4.cfg".equals(key)||"v4.allow".equals(key);}
    static boolean reserved(String key) {
        return CONFIG.equals(key)||WRITE.equals(key)||CHANNEL.equals(key)||COUNT.equals(key)||
                ONLY.equals(key)||ADD.equals(key)||DROP.equals(key)||EXEMPT.equals(key)||
                ALLOW.equals(key)||DISALLOW.equals(key)||PRESENT.equals(key)||LIST.equals(key);
    }
    static String lower(String s) {
        if(s==null)return "";
        StringBuilder out=new StringBuilder(s.length());
        for(int i=0;i<s.length();i++){char c=s.charAt(i);out.append(c>='A'&&c<='Z'?(char)(c+32):c);}
        return out.toString();
    }
    private static boolean token(String s,int max) {
        if(s==null||s.isEmpty()||bytes(s)>max)return false;
        for(int i=0;i<s.length();i++) {
            char c=s.charAt(i);
            if(c<=32||c==127||c==','||c==';'||c=='|')return false;
        }
        return true;
    }
    static boolean server(String s){return token(s,64);}
    static boolean channel(String s) {
        if(s==null||s.length()<2||bytes(s)>64||"#&+!".indexOf(s.charAt(0))<0)return false;
        for(int i=1;i<s.length();i++) {
            char c=s.charAt(i);
            if(c<=32||c==127||c==','||c==':')return false;
        }
        return true;
    }
    static boolean account(String s) {
        return token(s,256)&&!"*".equals(s)&&!"0".equals(s);
    }
    static boolean nick(String s){
        if(s==null||s.isEmpty()||bytes(s)>64)return false;
        for(int i=0;i<s.length();i++)if(s.charAt(i)<=32||s.charAt(i)==127)return false;
        return true;
    }
    static int bytes(String s){return s.getBytes(StandardCharsets.UTF_8).length;}

    static String defaults(String server) {
        return server+"\t1\t1\t0\t0\t0\t0";
    }
    private static long integer(String value,long min,long max) throws IOException {
        try {
            long n=Long.parseLong(value);
            if(n<min||n>max)throw new NumberFormatException();
            return n;
        }catch(NumberFormatException invalid){throw new IOException("Invalid AutoMod configuration number",invalid);}
    }
    static final class Config {
        final String server,wire;
        final long epoch;
        final List<String> channels;
        Config(String server,String wire,long epoch,List<String> channels){
            this.server=server;this.wire=wire;this.epoch=epoch;this.channels=channels;
        }
    }
    /** V8 wire: server, on, epoch, C, B2, C since, B2 since.
     * Legacy MONITOR is intentionally migrated to OFF, never to LIVE.
     * Old rows are accepted only for migration/portable restore. */
    static Config parse(String row,boolean migration) throws IOException {
        String[] f=row.split("\\t",-1);
        if(f.length==7&&server(f[0])) {
            integer(f[1],0,1);long epoch=integer(f[2],1,Long.MAX_VALUE);
            integer(f[3],0,1);integer(f[4],0,1);
            integer(f[5],0,Long.MAX_VALUE);integer(f[6],0,Long.MAX_VALUE);
            return new Config(f[0],String.join("\t",f),epoch,new ArrayList<>());
        }
        if(f.length<11||f.length>17||!server(f[0])||
                !("monitor".equals(f[2])||"live".equals(f[2])))
            throw new IOException("Invalid AutoMod configuration");
        integer(f[1],0,1);integer(f[3],0,1);integer(f[4],0,1);
        integer(f[5],50,100);integer(f[6],1,120);integer(f[7],0,3);integer(f[8],3,12);
        long epoch=integer(f[9],1,Long.MAX_VALUE);
        if(!migration&&!f[10].isEmpty())throw new IOException("Channel list must use row protocol");
        List<String> channels=new ArrayList<>();
        if(!f[10].isEmpty())for(String ch:f[10].split(",",-1)) {
            if(!channel(ch))throw new IOException("Invalid AutoMod channel");
            channels.add(lower(ch));
        }
        String[] old={f[0],"1","monitor","1","1","75","15","2","3","1","","30","3","1","1","0","0"};
        System.arraycopy(f,0,old,0,f.length);
        integer(old[11],0,120);integer(old[12],2,6);
        long c=integer(old[13],0,2),b=integer(old[14],0,2);
        integer(old[15],0,Long.MAX_VALUE);integer(old[16],0,Long.MAX_VALUE);
        boolean live="live".equals(old[2]);
        String canonical=String.join("\t",old[0],old[1],old[9],live&&c==2?"1":"0",
                live&&b==2?"1":"0",old[15],old[16]);
        return new Config(f[0],canonical,epoch,channels);
    }

    interface Rows {
        String config(String server) throws IOException;
        void config(String server,String wire) throws IOException;
        boolean channel(String server,String channel) throws IOException;
        long count(String server) throws IOException;
        String only(String server) throws IOException;
        void channel(String server,String channel,boolean add) throws IOException;
        boolean allowed(String server,String account) throws IOException;
        void allow(String server,String account,String nick) throws IOException;
        boolean hasNick(String nick) throws IOException;
        void dropNick(String nick) throws IOException;
        String list(String server,boolean whitelist,long page) throws IOException;
    }
    static void migrate(Rows rows,String cfg,String whitelist) throws IOException {
        if(cfg!=null&&!cfg.isEmpty())for(String line:cfg.split("\n",-1)) {
            if(line.isEmpty())continue;
            Config parsed=parse(line,true);
            if(rows!=null) {
                rows.config(parsed.server,parsed.wire);
                for(String ch:parsed.channels)rows.channel(parsed.server,ch,true);
            }
        }
        if(whitelist!=null&&!whitelist.isEmpty())for(String line:whitelist.split("\n",-1)) {
            if(line.isEmpty())continue;
            String[] f=line.split("\\t",-1);
            int separator=f.length==2?f[0].indexOf('|'):-1;
            if(separator<=0||!server(f[0].substring(0,separator))||
                    !account(f[0].substring(separator+1))||!nick(f[1]))
                throw new IOException("Invalid AutoMod whitelist");
            if(rows!=null)rows.allow(f[0].substring(0,separator),lower(f[0].substring(separator+1)),lower(f[1]));
        }
    }

    static long project(Rows rows,Map<String,String> values,String server,String channel,
                        String account,String command) throws IOException {
        long epoch=projectConfig(values,server,rows.config(server));
        String selected=lower(channel);
        String cmd=command==null?"":command.trim();
        String[] fields=cmd.isEmpty()?new String[0]:cmd.split("\\s+");
        if(fields.length>=4&&"mod".equals(fields[0])&&"whitelist".equals(fields[1])&&"add".equals(fields[2])) {
            if(fields.length==5)selected=lower(fields[4]);
            else if(selected.isEmpty()) {
                String only=rows.only(server);
                if(only!=null)selected=only;
            }
        }
        values.put(CHANNEL,channel(selected)&&rows.channel(server,selected)?"1":"0");
        values.put(EXEMPT,account(account)&&rows.allowed(server,lower(account))?"1":"0");
        if(fields.length>=2&&"mod".equals(fields[0])) {
            values.put(COUNT,Long.toString(rows.count(server)));
            if("whitelist".equals(fields[1])) {
                String only=rows.only(server);
                if(only!=null)values.put(ONLY,only);
                if(fields.length==4&&"drop".equals(fields[2])&&nick(fields[3]))
                    values.put(PRESENT,rows.hasNick(lower(fields[3]))?"1":"0");
            }
            if(fields.length>=3&&fields.length<=4&&"list".equals(fields[2])&&
                    ("whitelist".equals(fields[1])||"canali".equals(fields[1]))) {
                long page=1;
                if(fields.length==4)try{page=Long.parseLong(fields[3]);}
                    catch(NumberFormatException invalid){page=0;}
                values.put(LIST,page<=0?"Pagina non valida":rows.list(server,"whitelist".equals(fields[1]),page));
            }
        }
        return epoch;
    }

    static long projectConfig(Map<String,String> values,String server,String wire) throws IOException {
        Config cfg=parse(wire==null?defaults(server):wire,false);
        if(!server.equals(cfg.server))throw new IOException("Foreign configuration");
        values.put(CONFIG,cfg.wire);
        return cfg.epoch;
    }

    /** All writes are bound to the callback network; nickname removal retains
     * the previous command's cross-network semantics. */
    static void apply(Rows rows,String server,String op,String key,String value) throws IOException {
        if(!"store".equals(op))throw new IOException("Invalid configuration operation");
        switch(key) {
            case WRITE:
                if(value.split("\\t",-1).length!=7)throw new IOException("Retired AutoMod preference wire");
                Config cfg=parse(value,false);
                if(!server.equals(cfg.server))throw new IOException("Foreign configuration");
                rows.config(server,cfg.wire);break;
            case ADD:case DROP:
                if(!channel(value))throw new IOException("Invalid channel");
                rows.channel(server,lower(value),ADD.equals(key));break;
            case ALLOW:
                String[] f=value.split("\\t",-1);
                if(f.length!=2||!account(f[0])||!nick(f[1]))throw new IOException("Invalid whitelist entry");
                rows.allow(server,lower(f[0]),lower(f[1]));break;
            case DISALLOW:
                if(!nick(value))throw new IOException("Invalid whitelist nickname");
                rows.dropNick(lower(value));break;
            default:throw new IOException("Read-only AutoMod configuration projection");
        }
    }

    /** Streaming pagination. Page size is a byte budget, not an archive cap.
     * Iterator rows must be sorted; never split a UTF-8 entry. */
    static final class Page {
        private final long wanted;
        private long current=1;
        private final StringBuilder text=new StringBuilder();
        private int size;
        private boolean more;
        Page(long page){wanted=page;}
        boolean accept(String row) {
            int n=bytes(row);
            if(size>0&&size+2+n>420) {
                if(current==wanted){more=true;return false;}
                current++;size=0;
            }
            if(current>wanted)return false;
            if(current==wanted) {
                if(text.length()>0)text.append(", ");
                text.append(row);
            }
            size+=(size>0?2:0)+n;
            return true;
        }
        String result(boolean whitelist) {
            if(text.length()==0)return wanted==1?(whitelist?"Whitelist vuota":"Nessun canale"):"Pagina vuota";
            return text+" | Pagina "+wanted+(more?"; continua: list "+(wanted+1):"");
        }
    }
}
