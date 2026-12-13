package io.mrarm.irc.lua;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure protocol and period calculation for the SQLite-backed AutoMod report. */
final class LuaAutoModStats {
    static final String RECORD="v4.stats.record", RESULT="v4.stats.result";
    static final long RETENTION=30L*86400;
    static final String USAGE="Uso: /lua mod stats [oggi|ieri|1d|7d|30d|all] [#canale] [utc]";
    private static final Pattern COMMAND=Pattern.compile("^\\s*mod\\s+stats(?:\\s+(.*?))?\\s*$");
    private LuaAutoModStats() {}

    static boolean legacyKey(String key) {return key!=null&&key.matches("v4\\.stat[0-2]");}
    static boolean reserved(String key) {return RECORD.equals(key)||RESULT.equals(key);}
    static boolean channel(String s) {
        return s!=null&&s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=64
                &&s.matches("[#&+!][^,\\s:\\p{Cntrl}]+");
    }
    // Incoming channel metadata can be up to 96 UTF-8 bytes. Do not let a
    // narrower report-filter syntax prevent an otherwise valid sanction.
    static boolean scope(String s) {
        return s!=null&&!s.isEmpty()&&s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=96
                &&"#&+!".indexOf(s.charAt(0))>=0
                &&s.indexOf('\0')<0&&s.indexOf('\n')<0&&s.indexOf('\r')<0;
    }
    static int category(String v) throws IOException {
        if(v==null||!v.matches("[1-7]"))throw new IOException("Invalid AutoMod statistic");
        return v.charAt(0)-'0';
    }

    static final class Request {
        final String period,channel,error;
        final boolean utc;
        final long from,to;
        Request(String period,String channel,boolean utc,long from,long to,String error) {
            this.period=period;this.channel=channel;this.utc=utc;this.from=from;this.to=to;this.error=error;
        }
        boolean all(){return "all".equals(period);}
    }
    static Request request(String command,long now) {
        if(command==null)return null;
        Matcher m=COMMAND.matcher(command);
        if(!m.matches())return null;
        String period=null,ch=null;
        boolean utc=false;
        String rest=m.group(1)==null?"":m.group(1).trim().toLowerCase(Locale.ROOT);
        if(!rest.isEmpty())for(String token:rest.split("\\s+")) {
            if(period==null&&token.matches("oggi|ieri|1d|7d|30d|all"))period=token;
            else if("utc".equals(token)&&!utc)utc=true;
            else if(ch==null&&channel(token))ch=token;
            else return new Request("",null,false,0,0,USAGE);
        }
        if(now<=0)return new Request("",null,false,0,0,"Orario non disponibile");
        if(period==null)period="oggi";
        long from=0,to=now+1;
        if("oggi".equals(period)||"ieri".equals(period)) {
            ZoneId zone=utc?ZoneOffset.UTC:ZoneId.of("Europe/Rome");
            LocalDate day=Instant.ofEpochSecond(now).atZone(zone).toLocalDate();
            if("ieri".equals(period)) {
                to=day.atStartOfDay(zone).toEpochSecond();day=day.minusDays(1);
            }
            from=day.atStartOfDay(zone).toEpochSecond();
        } else if(!"all".equals(period))from=now-Long.parseLong(period.substring(0,period.length()-1))*86400;
        return new Request(period,ch,utc,from,to,null);
    }

    static final class Summary {
        final Request request;
        final long[] counts=new long[7];
        long first=Long.MAX_VALUE,cut;
        boolean invalid;
        Summary(Request request){this.request=request;}
        void coverage(long start,long discardedThrough) {
            if(start>0)first=Math.min(first,start);
            cut=Math.max(cut,discardedThrough);
        }
        void add(int kind,long count){counts[kind-1]=Math.addExact(counts[kind-1],count);}
        String render() {
            if(request.error!=null)return request.error;
            String note=invalid||(!request.all()&&cut>=request.from&&cut>0)?
                    "\nATTENZIONE: periodo parziale (dettaglio storico non disponibile).":"";
            if(first==Long.MAX_VALUE||(!request.all()&&first>request.from))
                note+="\nRaccolta dal primo evento utile; nessun dato retroattivo.";
            long total=0;for(int i=1;i<=5;i++)total=Math.addExact(total,counts[i]);
            String zone="oggi".equals(request.period)||"ieri".equals(request.period)?
                    (request.utc?" (UTC)":" (Europe/Rome)"):"";
            return String.format(Locale.ROOT,"%s | %s%s\nAvvisi: %d\nMute 2m: %d\nMute 15m: %d\nMute 3h: %d\nBan+kick 3h: %d\nBan+kick 24h: %d\nTotale sanzioni richieste: %d\nMonitor: %d%s",
                    request.period,request.channel==null?"tutti i canali":request.channel,zone,
                    counts[0],counts[1],counts[2],counts[3],counts[4],counts[5],total,counts[6],note);
        }
    }

    static final class Bucket {
        final long at,count;final int kind;
        Bucket(long at,int kind,long count){this.at=at;this.kind=kind;this.count=count;}
    }
    static final class Legacy {
        final String server,channel;final long first,cut;
        final List<Bucket> buckets;
        Legacy(String server,String channel,long first,long cut,List<Bucket> buckets) {
            this.server=server;this.channel=channel;this.first=first;this.cut=cut;this.buckets=buckets;
        }
    }
    /** Preserve both the still-available timestamps and cumulative totals. */
    static List<Legacy> legacy(String raw) throws IOException {
        List<Legacy> result=new ArrayList<>();
        if(raw==null||raw.isEmpty())return result;
        try {
            for(String line:raw.split("\n")) {
                String[] f=line.split("\t",-1);
                if(f.length!=6||f[0].isEmpty()||!scope(f[1])||f[5].length()%11!=0)
                    throw new IllegalArgumentException();
                long first=Long.parseLong(f[2]),cut=Long.parseLong(f[3]);
                if(first<=0||cut<0)throw new IllegalArgumentException();
                String[] totals=f[4].split(",",-1);
                if(totals.length!=7)throw new IllegalArgumentException();
                long[] remainder=new long[7];
                for(int i=0;i<7;i++) {
                    remainder[i]=Long.parseLong(totals[i]);
                    if(remainder[i]<0)throw new IllegalArgumentException();
                }
                List<Bucket> buckets=new ArrayList<>();
                for(int pos=0;pos<f[5].length();pos+=11) {
                    long at=Long.parseLong(f[5].substring(pos,pos+10),16);
                    int kind=category(f[5].substring(pos+10,pos+11));
                    if(at<first||--remainder[kind-1]<0)throw new IllegalArgumentException();
                    buckets.add(new Bucket(at,kind,1));
                }
                for(int i=0;i<7;i++)if(remainder[i]>0)buckets.add(new Bucket(0,i+1,remainder[i]));
                result.add(new Legacy(f[0],f[1],first,cut,buckets));
            }
        } catch(IllegalArgumentException ex){throw new IOException("Invalid legacy AutoMod statistics",ex);}
        return result;
    }
}
