package io.mrarm.irc.lua;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/** Streaming sufficient statistics for B2 and C. Classification and thresholds
 * remain in Lua; this class never receives raw message text or chooses sanctions. */
final class LuaAutoModSamples {
    static final String REQUEST="v4.sample.request", RESULT="v4.sample.result", DONE="v4.sample.done";
    static final int TTL=86400;
    static final int[] WINDOWS={300,3600,21600,TTL};
    private static final int[] CHANGE_AGES={300,3600,21600,TTL};
    private LuaAutoModSamples() {}

    static boolean reserved(String key) {
        return REQUEST.equals(key)||RESULT.equals(key)||DONE.equals(key);
    }

    static final class Description {
        final boolean slow,hasKey,cTalk,cEnabled,bEnabled;
        final long exact,ad,cSince,bSince;
        final int flags,family,form;
        Description(boolean slow,long exact,long ad,int flags,boolean hasKey,int family,int form,
                    boolean cTalk,long cSince,long bSince,boolean cEnabled,boolean bEnabled) {
            this.slow=slow;this.exact=exact;this.ad=ad;this.flags=flags;this.hasKey=hasKey;
            this.family=family;this.form=form;this.cTalk=cTalk;this.cSince=cSince;this.bSince=bSince;
            this.cEnabled=cEnabled;this.bEnabled=bEnabled;
        }
        // A no-decision request must not be able to trigger B2 or C.
        boolean noDecisionPossible() {
            return (!bEnabled || ad==0) &&
                    (!cEnabled || (!hasKey && (flags&1)==0 && family==0));
        }
        static Description parse(String wire,long now) throws IOException {
            try {
                String[] f=wire.split(",",-1);
                if(f.length!=12)throw new IllegalArgumentException();
                Description d=new Description(bit(f[0]),Long.parseLong(f[1]),Long.parseLong(f[2]),
                        Integer.parseInt(f[3]),bit(f[4]),Integer.parseInt(f[5]),Integer.parseInt(f[6]),
                        bit(f[7]),Long.parseLong(f[8]),Long.parseLong(f[9]),bit(f[10]),bit(f[11]));
                int[] forms={0,5,3,4,4};
                if(d.flags<0||d.flags>3||d.family<0||d.family>4||d.form<0||
                        (d.family==0?d.form!=0:d.form<1||d.form>forms[d.family])||
                        d.cSince<0||d.cSince>now||d.bSince<0||d.bSince>now||
                        (!d.cEnabled&&!d.bEnabled)||(!d.cEnabled&&d.family!=0)||
                        (!d.slow&&(d.flags!=0||d.hasKey||d.ad!=0))||
                        (!d.slow&&d.family==0&&!d.cTalk))throw new IllegalArgumentException();
                return d;
            } catch(IllegalArgumentException ex) {throw new IOException("Invalid AutoMod sample description",ex);}
        }
    }

    static boolean bit(String s) {
        if("0".equals(s))return false;
        if("1".equals(s))return true;
        throw new IllegalArgumentException("Invalid bit");
    }

    static final class Row {
        final long at,exact,ad;
        final String channel;
        final boolean slow,cTalk,bReport,cReport;
        final int flags,family,form;
        Row(long at,String channel,boolean slow,long exact,long ad,int flags,int family,int form,
            boolean cTalk,boolean bReport,boolean cReport) {
            this.at=at;this.channel=channel;this.slow=slow;this.exact=exact;this.ad=ad;
            this.flags=flags;this.family=family;this.form=form;this.cTalk=cTalk;
            this.bReport=bReport;this.cReport=cReport;
        }
        boolean useful() {return slow||family!=0||cTalk||bReport||cReport;}
    }

    static final class Summary {
        final Description d;
        final long now,bFrom,cFrom;
        final String channel;
        final boolean bDecision,cExact,cFamily,selective;
        long bHits,bTotal,bFirst,bCooldown,lastBTalk,cHits,cTotal,cFirst,cCooldown,cTalk;
        boolean older,other,duplicateSlow,duplicateFamily,finished;
        long nextChange=Long.MAX_VALUE;
        // The graduated B2 threshold is identical for 5 and any larger number
        // of distinct ordinary messages; no observation is discarded.
        final Set<Long> ordinary=new HashSet<>();
        final long[] familyHits=new long[4],familyTotal=new long[4],familyFirst=new long[4];
        final int[] variants=new int[4];

        Summary(Description d,long now,String channel) {this(d,now,channel,false);}

        // Selective mode is opt-in: legacy callers receive the full projection.
        Summary(Description d,long now,String channel,boolean selective) {
            this.d=d;this.now=now;this.channel=channel;this.selective=selective;
            bDecision=!selective || (d.bEnabled && d.slow && d.ad!=0);
            cExact=!selective || (d.cEnabled && d.slow && (d.hasKey || (d.flags&1)!=0));
            cFamily=!selective || (d.cEnabled && d.family!=0);
            bFrom=Math.max(now-3600,d.bSince);cFrom=Math.max(now-21600,d.cSince);
            bFirst=now;cFirst=now;java.util.Arrays.fill(familyFirst,now);
            boundary(0,3600);boundary(0,21600);
        }

        // A snapshot excludes finish()'s synthetic current sample.
        Summary copyAt(long newNow) {
            if(finished||newNow<now||newNow>=nextChange)
                throw new IllegalStateException("Expired sample summary");
            Summary c=new Summary(d,newNow,channel,selective);
            c.bHits=bHits;c.bTotal=bTotal;c.bFirst=bHits==0?newNow:bFirst;
            c.bCooldown=bCooldown;c.lastBTalk=lastBTalk;
            c.cHits=cHits;c.cTotal=cTotal;c.cFirst=cHits==0?newNow:cFirst;
            c.cCooldown=cCooldown;c.cTalk=cTalk;c.older=older;c.other=other;
            c.duplicateSlow=newNow==now&&duplicateSlow;c.duplicateFamily=duplicateFamily;
            c.ordinary.addAll(ordinary);
            System.arraycopy(familyHits,0,c.familyHits,0,4);
            System.arraycopy(familyTotal,0,c.familyTotal,0,4);
            System.arraycopy(variants,0,c.variants,0,4);
            for(int i=0;i<4;i++)c.familyFirst[i]=familyHits[i]==0?newNow:familyFirst[i];
            c.nextChange=nextChange;
            return c;
        }

        private void boundary(long at,int age) {
            if(at<=Long.MAX_VALUE-age-1) {
                long next=at+age+1;
                if(next>now)nextChange=Math.min(nextChange,next);
            }
        }

        void accept(Row r) {
            if(finished)throw new IllegalStateException("Summary already finished");
            if(r.at>now){nextChange=Math.min(nextChange,r.at);return;}
            if(r.at<now-TTL)return;
            // Conservative invalidation at every boundary used by the reducer.
            for(int age:CHANGE_AGES)boundary(r.at,age);
            if(d.family!=0&&r.family==d.family&&r.form==d.form&&r.at>=d.cSince)boundary(r.at,2);
            boolean same=channel.equals(r.channel);
            if(r.at>=d.cSince) {
                if((cExact||cFamily)&&r.cTalk)cTalk=Math.max(cTalk,r.at);
                if((cExact||cFamily)&&r.cReport)cCooldown=Math.max(cCooldown,r.at);
                if(d.family!=0&&r.family!=0) {
                    if(r.family==d.family&&r.form==d.form&&now-r.at<=2)duplicateFamily=true;
                    if(cFamily)family(r.at,r.family,r.form);
                }
            }
            if(bDecision&&r.bReport&&same)bCooldown=Math.max(bCooldown,r.at);
            if(!r.slow)return;
            if(bDecision&&(r.flags&2)!=0&&r.at>=now-21600) {
                lastBTalk=Math.max(lastBTalk,r.at);
                if(same&&r.at<now-3600)older=true;
            }
            if(!same)return;
            if(r.at==now&&r.exact==d.exact&&r.ad==d.ad)duplicateSlow=true;
            slow(r.at,r.exact,r.ad,r.flags);
        }

        private void family(long at,int family,int form) {
            for(int w=0;w<WINDOWS.length;w++)if(now-at<=WINDOWS[w]) {
                familyTotal[w]++;
                if(family==d.family) {
                    familyHits[w]++;familyFirst[w]=Math.min(familyFirst[w],at);
                    variants[w]|=1<<form;
                }
            }
        }

        private void slow(long at,long exact,long ad,int flags) {
            if(bDecision&&at>=bFrom) {
                bTotal++;
                if(ad==d.ad&&d.ad!=0){bHits++;bFirst=Math.min(bFirst,at);}
                if((flags&2)!=0&&ordinary.size()<5)ordinary.add(exact);
            }
            if(cExact&&at>=cFrom) {
                cTotal++;
                if(exact==d.exact){cHits++;cFirst=Math.min(cFirst,at);}
                else if((flags&1)!=0)other=true;
            }
        }

        String finish() {
            if(finished)throw new IllegalStateException("Summary already finished");
            finished=true;
            older|=lastBTalk>=now-21600&&lastBTalk<now-3600;
            if(d.slow&&!duplicateSlow)slow(now,d.exact,d.ad,d.flags);
            if((cExact||cFamily)&&d.cTalk)cTalk=Math.max(cTalk,now);
            if(cFamily&&d.family!=0&&!duplicateFamily)family(now,d.family,d.form);
            if(cExact&&d.hasKey&&cTalk>=cFrom)other=true;
            StringBuilder out=new StringBuilder();
            append(out,bHits,bTotal,bFirst,ordinary.size(),older?1:0,bCooldown,
                    cHits,cTotal,cFirst,other?1:0,cCooldown,cTalk,
                    duplicateSlow?1:0,duplicateFamily?1:0);
            for(int w=0;w<WINDOWS.length;w++)
                append(out,familyHits[w],familyTotal[w],familyFirst[w],Integer.bitCount(variants[w]));
            return out.toString();
        }

        Row record(String wire) throws IOException {
            if(!finished)throw new IOException("Unprepared AutoMod sample");
            try {
                String[] f=wire.split(",",-1);
                if(f.length!=2)throw new IllegalArgumentException();
                boolean b=bit(f[0]),c=bit(f[1]);
                if(b&&(!d.bEnabled||!d.slow||duplicateSlow||d.ad==0)||
                        c&&(!d.cEnabled||((!d.slow||duplicateSlow||(!d.hasKey&&(d.flags&1)==0))&&
                                (d.family==0||duplicateFamily))))throw new IllegalArgumentException();
                return new Row(now,channel,d.slow&&!duplicateSlow,d.exact,d.ad,d.flags,
                        duplicateFamily?0:d.family,duplicateFamily?0:d.form,d.cTalk,b,c);
            } catch(IllegalArgumentException ex){throw new IOException("Invalid AutoMod sample completion",ex);}
        }
    }

    /** Bounded incremental projections of a verified component's sample rows. */
    static final class Incremental {
        private static final int LIMIT=8;
        private static final class Entry {
            final Summary summary;
            final int count;
            Entry(Summary summary,int count){this.summary=summary;this.count=count;}
        }
        private final java.util.LinkedHashMap<String,Entry> entries=
                new java.util.LinkedHashMap<>(8,0.75f,true);
        int reused;
        private static String key(String wire,String channel,boolean selective) {
            return (selective?"1":"0")+channel.length()+":"+channel+wire;
        }
        void remember(String wire,Summary summary,int count) {
            entries.put(key(wire,summary.channel,summary.selective),new Entry(summary.copyAt(summary.now),count));
            while(entries.size()>LIMIT)entries.remove(entries.keySet().iterator().next());
        }
        Summary prepare(Description d,long now,String channel,boolean selective,
                        String wire,java.util.List<Row> rows) {
            Entry previous=entries.get(key(wire,channel,selective));
            Summary summary;
            int start;
            if(previous!=null&&previous.count<=rows.size()&&now>=previous.summary.now&&
                    now<previous.summary.nextChange) {
                summary=previous.summary.copyAt(now);start=previous.count;reused++;
            } else {summary=new Summary(d,now,channel,selective);start=0;}
            for(int i=start;i<rows.size();i++)summary.accept(rows.get(i));
            remember(wire,summary,rows.size());
            return summary;
        }
    }

    private static void append(StringBuilder out,long... values) {
        for(long v:values){if(out.length()>0)out.append(',');out.append(v);}
    }
}
