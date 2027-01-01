package io.mrarm.irc.identity;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.content.ContentValues;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Indexed IEv2 recognition and permanent identity consolidation inside the archive transaction. */
final class IdentityArchiveV2Store {
    private IdentityArchiveV2Store() {}

    /** Observe both sides, then honor only an explicit transition carrying one live session token. */
    static void observeEvent(SQLiteDatabase db,IdentityRecognition.Event event,long cutoffMillis) {
        if(event==null||event.before==null)return;
        long before=observe(db,event.before,cutoffMillis);
        if(event.after==null)return;
        long after=observe(db,event.after,cutoffMillis);
        if(before<=0||after<=0||event.transition==null)return;
        String scope=event.before.sessionScope;
        if(scope.isEmpty()||!scope.equals(event.after.sessionScope))return;
        long survivor=canonical(db,before),absorbed=canonical(db,after);
        if(survivor==absorbed)return;
        merge(db,Math.min(survivor,absorbed),Math.max(survivor,absorbed),findNetwork(db,event.before.network));
    }

    static long observe(SQLiteDatabase db,IdentityRecognition.Sample sample,long cutoffMillis) {
        List<IdentityRecognition.Key> keys=IdentityRecognition.keys(sample);
        if(keys.isEmpty())return 0;
        long network=network(db,sample.network);
        long cutoff=Math.max(0,cutoffMillis/1000L),at=Math.max(0,sample.at/1000L);
        if(at<cutoff)return 0;
        Set<Long> matches=new LinkedHashSet<>();
        Set<Long> staleOwners=new LinkedHashSet<>();
        List<long[]> refs=new ArrayList<>(keys.size());
        for(IdentityRecognition.Key key:keys) {
            long[] tuple=refs(db,key,true);refs.add(tuple);
            try(Cursor c=db.rawQuery("SELECT identity_id,last_seen FROM ie2_recognition_keys"
                    +" WHERE network_id=? AND kind=? AND p1=? AND p2=? AND p3=?",
                    new String[]{str(network),str(key.kind.code),str(tuple[0]),str(tuple[1]),str(tuple[2])})) {
                if(c.moveToFirst()) {
                    if(c.getLong(1)>=cutoff)matches.add(c.getLong(0));
                    else {
                        staleOwners.add(c.getLong(0));
                        db.delete("ie2_recognition_keys","network_id=? AND kind=? AND p1=? AND p2=? AND p3=?",
                                new String[]{str(network),str(key.kind.code),str(tuple[0]),str(tuple[1]),str(tuple[2])});
                    }
                }
            }
        }
        for(long stale:staleOwners) {
            db.delete("ie2_recognition_keys","identity_id=? AND last_seen<?",new String[]{str(stale),str(cutoff)});
            try(Cursor c=db.rawQuery("SELECT 1 FROM ie2_recognition_keys WHERE identity_id=? LIMIT 1",new String[]{str(stale)})) {
                if(!c.moveToFirst()) {
                    queueOwnerCleanup(db,stale);
                    db.delete("ie2_identities","id=?",new String[]{str(stale)});
                }
            }
        }
        long identity;
        if(matches.isEmpty())identity=createIdentity(db,network);
        else {
            identity=Long.MAX_VALUE;
            for(long match:matches)identity=Math.min(identity,match);
            for(long match:matches)if(match!=identity)merge(db,identity,match,network);
        }
        for(int i=0;i<keys.size();i++)upsertKey(db,network,identity,keys.get(i),refs.get(i),at);
        rememberIfUnrepresented(db,identity,IdentityArchiveV2Schema.VALUE_NICK,IdentityRecognition.fold(sample.nick,sample.mapping),keys,at);
        rememberIfUnrepresented(db,identity,IdentityArchiveV2Schema.VALUE_IDENT,sample.ident.toLowerCase(java.util.Locale.ROOT),keys,at);
        rememberIfUnrepresented(db,identity,IdentityArchiveV2Schema.VALUE_HOST,sample.host.toLowerCase(java.util.Locale.ROOT),keys,at);
        if(IdentityRecognition.authenticated(sample.account))rememberIfUnrepresented(db,identity,
                IdentityArchiveV2Schema.VALUE_ACCOUNT,IdentityRecognition.fold(sample.account,sample.mapping),keys,at);
        for(IdentityRecognition.Key key:keys) {
            if(key.kind==IdentityRecognition.Kind.NICK_PROVIDER||key.kind==IdentityRecognition.Kind.IDENT_PROVIDER)
                rememberIfUnrepresented(db,identity,IdentityArchiveV2Schema.VALUE_PROVIDER,
                        key.parts[key.kind==IdentityRecognition.Kind.NICK_PROVIDER?2:1],keys,at);
            if(key.kind==IdentityRecognition.Kind.NICK_IP1||key.kind==IdentityRecognition.Kind.IDENT_IP1)
                rememberIfUnrepresented(db,identity,IdentityArchiveV2Schema.VALUE_IP1,
                        key.parts[key.kind==IdentityRecognition.Kind.NICK_IP1?2:1],keys,at);
        }
        if(IdentityRecognition.validRealname(sample.realname))
            upsertValue(db,identity,IdentityArchiveV2Schema.VALUE_REALNAME,atom(db,sample.realname),at);
        return identity;
    }

    static long find(SQLiteDatabase db,IdentityRecognition.Sample sample,long cutoffMillis) {
        long network=findNetwork(db,sample.network);
        if(network==0)return 0;
        long cutoff=Math.max(0,cutoffMillis/1000L),found=0;
        for(IdentityRecognition.Key key:IdentityRecognition.keys(sample)) {
            long[] tuple=refs(db,key,false);
            if(tuple==null)continue;
            try(Cursor c=db.rawQuery("SELECT identity_id FROM ie2_recognition_keys"
                    +" WHERE network_id=? AND kind=? AND p1=? AND p2=? AND p3=? AND last_seen>=?",
                    new String[]{str(network),str(key.kind.code),str(tuple[0]),str(tuple[1]),str(tuple[2]),str(cutoff)})) {
                if(c.moveToFirst()) {
                    long current=c.getLong(0);
                    if(found!=0&&found!=current)return 0;
                    found=current;
                }
            }
        }
        return found;
    }

    static long findDuring(SQLiteDatabase db,IdentityRecognition.Sample sample,long fromMillis,long toMillis) {
        long network=findNetwork(db,sample.network);if(network==0)return 0;
        long from=Math.max(0,fromMillis/1000L),to=Math.max(from,(toMillis+999L)/1000L),found=0;
        for(IdentityRecognition.Key key:IdentityRecognition.keys(sample)) {
            long[] tuple=refs(db,key,false);if(tuple==null)continue;
            try(Cursor c=db.rawQuery("SELECT identity_id FROM ie2_recognition_keys WHERE network_id=? AND kind=? AND p1=? AND p2=? "
                    +"AND p3=? AND last_seen BETWEEN ? AND ?",new String[]{str(network),str(key.kind.code),str(tuple[0]),str(tuple[1]),
                    str(tuple[2]),str(from),str(to)})) {
                if(c.moveToFirst()) {
                    long current=canonical(db,c.getLong(0));
                    if(found!=0&&found!=current)return 0;
                    found=current;
                }
            }
        }
        return found;
    }

    static int prune(SQLiteDatabase db,long cutoffMillis) {
        long cutoff=Math.max(0,cutoffMillis/1000L);
        int removed=0;
        List<Long> expired=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT i.id FROM ie2_identities i WHERE NOT EXISTS(SELECT 1 FROM ie2_recognition_keys k "
                +"WHERE k.identity_id=i.id AND k.last_seen>=?)",new String[]{str(cutoff)})) {
            while(c.moveToNext())expired.add(c.getLong(0));
        }
        for(long identity:expired)queueOwnerCleanup(db,identity);
        removed+=db.delete("ie2_recognition_keys","last_seen<?",new String[]{str(cutoff)});
        removed+=db.delete("ie2_identity_values","last_seen<?",new String[]{str(cutoff)});
        removed+=db.delete("ie2_identities","NOT EXISTS(SELECT 1 FROM ie2_recognition_keys k WHERE k.identity_id=ie2_identities.id)",null);
        // Build the referenced-id set once. The former correlated NOT EXISTS scan
        // ran over the entire key/value tables once for every atom (quadratic on a
        // populated archive) while maintenance held the archive monitor.
        removed+=db.delete("ie2_atoms","id>0 AND id NOT IN ("
                +"SELECT p1 FROM ie2_recognition_keys UNION "
                +"SELECT p2 FROM ie2_recognition_keys UNION "
                +"SELECT p3 FROM ie2_recognition_keys UNION "
                +"SELECT value_id FROM ie2_identity_values)",null);
        return removed;
    }

    private static String archiveInstance(SQLiteDatabase db) {
        try(Cursor c=db.rawQuery("SELECT instance FROM ie2_metadata WHERE id=1",null))
            {return c.moveToFirst()?c.getString(0):"";}
        catch(android.database.sqlite.SQLiteException missingMetadata) {return "";}
    }

    private static void queueOwnerCleanup(SQLiteDatabase db,long identity) {
        String instance=archiveInstance(db);
        db.execSQL("INSERT OR IGNORE INTO ie2_pending_pvt_cleanup(owner) VALUES(?)",
                new Object[]{instance+"/identity/"+identity});
        for(String alias:ownerAliases(db,identity,instance))
            db.execSQL("INSERT OR IGNORE INTO ie2_pending_pvt_cleanup(owner) VALUES(?)",new Object[]{alias});
        try(Cursor absorbed=db.rawQuery("SELECT absorbed_identity_id FROM ie2_merge_journal WHERE survivor_identity_id=?",
                new String[]{str(identity)})) {
            while(absorbed.moveToNext())db.execSQL("INSERT OR IGNORE INTO ie2_pending_pvt_cleanup(owner) VALUES(?)",
                    new Object[]{instance+"/identity/"+absorbed.getLong(0)});
        }
    }

    static boolean removeValue(SQLiteDatabase db,long identity,int type,String value) {
        identity=canonical(db,identity);
        if(identity<=0||value==null)return false;
        long atom=atom(db,value,false);
        if(atom<=0)return false;
        String predicate;
        switch(type) {
            case IdentityArchiveV2Schema.VALUE_NICK: predicate="(kind IN(3,4,5) AND p2=?)";break;
            case IdentityArchiveV2Schema.VALUE_IDENT: predicate="((kind=3 AND p3=?) OR (kind=7 AND p2=?) OR (kind IN(8,9) AND p1=?))";break;
            case IdentityArchiveV2Schema.VALUE_HOST: predicate="(kind=7 AND p1=?)";break;
            case IdentityArchiveV2Schema.VALUE_ACCOUNT: predicate="(kind=1 AND p2=?)";break;
            case IdentityArchiveV2Schema.VALUE_PROVIDER:predicate="((kind=4 AND p3=?) OR (kind=8 AND p2=?))";break;
            case IdentityArchiveV2Schema.VALUE_IP1:predicate="((kind=5 AND p3=?) OR (kind=9 AND p2=?))";break;
            default: predicate=null;
        }
        boolean removed=false;
        if(predicate!=null) {
            String[] args;
            if(type==IdentityArchiveV2Schema.VALUE_IDENT)args=new String[]{str(identity),str(atom),str(atom),str(atom)};
            else if(type==IdentityArchiveV2Schema.VALUE_PROVIDER||type==IdentityArchiveV2Schema.VALUE_IP1)
                args=new String[]{str(identity),str(atom),str(atom)};
            else args=new String[]{str(identity),str(atom)};
            removed=db.delete("ie2_recognition_keys","identity_id=? AND "+predicate,args)>0;
        }
        removed|=db.delete("ie2_identity_values","identity_id=? AND type=? AND value_id=?",
                new String[]{str(identity),str(type),str(atom)})>0;
        try(Cursor c=db.rawQuery("SELECT 1 FROM ie2_identities i WHERE i.id=? AND NOT EXISTS("
                +"SELECT 1 FROM ie2_recognition_keys k WHERE k.identity_id=i.id)",new String[]{str(identity)})) {
            if(c.moveToFirst()) {
                queueOwnerCleanup(db,identity);
            }
        }
        db.delete("ie2_identities","id=? AND NOT EXISTS(SELECT 1 FROM ie2_recognition_keys WHERE identity_id=?)",
                new String[]{str(identity),str(identity)});
        return removed;
    }

    static long canonical(SQLiteDatabase db,long identity) {
        try(Cursor c=db.rawQuery("SELECT survivor_identity_id FROM ie2_merge_journal WHERE absorbed_identity_id=?",
                new String[]{str(identity)})) {return c.moveToFirst()?c.getLong(0):identity;}
    }

    static List<String> ownerAliases(SQLiteDatabase db,long identity,String instance) {
        List<String> result=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT absorbed_identity_id FROM ie2_merge_journal WHERE survivor_identity_id=?",
                new String[]{str(identity)})) {
            while(c.moveToNext())result.add(instance+"/identity/"+c.getLong(0));
        }
        return result;
    }

    private static long network(SQLiteDatabase db,String name) {
        long id=findNetwork(db,name);
        if(id!=0)return id;
        ContentValues row=new ContentValues();row.put("name",name);
        return db.insertOrThrow("ie2_networks",null,row);
    }

    private static long findNetwork(SQLiteDatabase db,String name) {
        try(Cursor c=db.rawQuery("SELECT id FROM ie2_networks WHERE name=?",new String[]{name}))
            {return c.moveToFirst()?c.getLong(0):0;}
    }

    private static long createIdentity(SQLiteDatabase db,long network) {
        ContentValues row=new ContentValues();row.put("network_id",network);
        return db.insertOrThrow("ie2_identities",null,row);
    }

    private static long[] refs(SQLiteDatabase db,IdentityRecognition.Key key,boolean create) {
        String[] parts=key.parts;
        long p1=atom(db,parts[0],create),p2=atom(db,parts[1],create),p3=parts.length==3?atom(db,parts[2],create):0;
        if(p1==0||p2==0||(parts.length==3&&p3==0))return null;
        return new long[]{p1,p2,p3};
    }

    private static long atom(SQLiteDatabase db,String value) {return atom(db,value,true);}

    private static long atom(SQLiteDatabase db,String value,boolean create) {
        try(Cursor c=db.rawQuery("SELECT id FROM ie2_atoms WHERE value=?",new String[]{value}))
            {if(c.moveToFirst())return c.getLong(0);}
        if(!create)return 0;
        ContentValues row=new ContentValues();row.put("value",value);
        return db.insertOrThrow("ie2_atoms",null,row);
    }

    private static void upsertKey(SQLiteDatabase db,long network,long identity,IdentityRecognition.Key key,
                                  long[] refs,long at) {
        db.execSQL("INSERT OR IGNORE INTO ie2_recognition_keys(network_id,kind,p1,p2,p3,identity_id,last_seen)"
                +" VALUES(?,?,?,?,?,?,?)",new Object[]{network,key.kind.code,refs[0],refs[1],refs[2],identity,at});
        db.execSQL("UPDATE ie2_recognition_keys SET identity_id=?,last_seen=max(last_seen,?)"
                +" WHERE network_id=? AND kind=? AND p1=? AND p2=? AND p3=?",
                new Object[]{identity,at,network,key.kind.code,refs[0],refs[1],refs[2]});
    }

    private static void merge(SQLiteDatabase db,long survivor,long absorbed,long network) {
        List<KeyRow> keys=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT kind,p1,p2,p3,last_seen FROM ie2_recognition_keys WHERE identity_id=?",
                new String[]{str(absorbed)})) {
            while(c.moveToNext())keys.add(new KeyRow(c.getInt(0),c.getLong(1),c.getLong(2),c.getLong(3),c.getLong(4)));
        }
        for(KeyRow key:keys) {
            db.execSQL("INSERT OR IGNORE INTO ie2_recognition_keys(network_id,kind,p1,p2,p3,identity_id,last_seen)"
                    +" VALUES(?,?,?,?,?,?,?)",new Object[]{network,key.kind,key.p1,key.p2,key.p3,survivor,key.lastSeen});
            db.execSQL("UPDATE ie2_recognition_keys SET identity_id=?,last_seen=max(last_seen,?)"
                    +" WHERE network_id=? AND kind=? AND p1=? AND p2=? AND p3=?",
                    new Object[]{survivor,key.lastSeen,network,key.kind,key.p1,key.p2,key.p3});
        }
        List<ValueRow> values=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT type,value_id,last_seen FROM ie2_identity_values WHERE identity_id=?",
                new String[]{str(absorbed)})) {
            while(c.moveToNext())values.add(new ValueRow(c.getInt(0),c.getLong(1),c.getLong(2)));
        }
        for(ValueRow value:values)upsertValue(db,survivor,value.type,value.id,value.lastSeen);
        db.execSQL("UPDATE ie2_merge_journal SET survivor_identity_id=? WHERE survivor_identity_id=?",
                new Object[]{survivor,absorbed});
        db.execSQL("INSERT OR REPLACE INTO ie2_merge_journal(absorbed_identity_id,survivor_identity_id) VALUES(?,?)",
                new Object[]{absorbed,survivor});
        db.delete("ie2_identities","id=?",new String[]{str(absorbed)});
    }

    private static void upsertValue(SQLiteDatabase db,long identity,int type,long value,long at) {
        db.execSQL("INSERT OR IGNORE INTO ie2_identity_values(identity_id,type,value_id,last_seen) VALUES(?,?,?,?)",
                new Object[]{identity,type,value,at});
        db.execSQL("UPDATE ie2_identity_values SET last_seen=max(last_seen,?) WHERE identity_id=? AND type=? AND value_id=?",
                new Object[]{at,identity,type,value});
    }

    private static void rememberValue(SQLiteDatabase db,long identity,int type,String value,long at) {
        if(value==null||value.isEmpty())return;
        upsertValue(db,identity,type,atom(db,value),at);
    }

    private static void rememberIfUnrepresented(SQLiteDatabase db,long identity,int type,String value,
            List<IdentityRecognition.Key> keys,long at) {
        if(value==null||value.isEmpty())return;
        for(IdentityRecognition.Key key:keys) {
            int position=-1;
            switch(type) {
                case IdentityArchiveV2Schema.VALUE_NICK:
                    if(key.kind==IdentityRecognition.Kind.NICK_IDENT||key.kind==IdentityRecognition.Kind.NICK_PROVIDER
                            ||key.kind==IdentityRecognition.Kind.NICK_IP1)position=1;break;
                case IdentityArchiveV2Schema.VALUE_IDENT:
                    if(key.kind==IdentityRecognition.Kind.NICK_IDENT)position=2;
                    else if(key.kind==IdentityRecognition.Kind.HOST_IDENT)position=1;
                    else if(key.kind==IdentityRecognition.Kind.IDENT_PROVIDER||key.kind==IdentityRecognition.Kind.IDENT_IP1)position=0;break;
                case IdentityArchiveV2Schema.VALUE_HOST:
                    if(key.kind==IdentityRecognition.Kind.HOST_IDENT)position=0;break;
                case IdentityArchiveV2Schema.VALUE_ACCOUNT:
                    if(key.kind==IdentityRecognition.Kind.ACCOUNT)position=1;break;
                case IdentityArchiveV2Schema.VALUE_PROVIDER:
                    if(key.kind==IdentityRecognition.Kind.NICK_PROVIDER)position=2;
                    else if(key.kind==IdentityRecognition.Kind.IDENT_PROVIDER)position=1;break;
                case IdentityArchiveV2Schema.VALUE_IP1:
                    if(key.kind==IdentityRecognition.Kind.NICK_IP1)position=2;
                    else if(key.kind==IdentityRecognition.Kind.IDENT_IP1)position=1;break;
            }
            if(position>=0&&position<key.parts.length&&value.equals(key.parts[position]))return;
        }
        rememberValue(db,identity,type,value,at);
    }

    private static String str(long value){return Long.toString(value);}

    private static final class KeyRow {
        final int kind;final long p1,p2,p3,lastSeen;
        KeyRow(int kind,long p1,long p2,long p3,long lastSeen){
            this.kind=kind;this.p1=p1;this.p2=p2;this.p3=p3;this.lastSeen=lastSeen;
        }
    }
    private static final class ValueRow {
        final int type;final long id,lastSeen;
        ValueRow(int type,long id,long lastSeen){this.type=type;this.id=id;this.lastSeen=lastSeen;}
    }
}
