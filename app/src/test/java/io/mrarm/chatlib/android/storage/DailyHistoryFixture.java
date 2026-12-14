package io.mrarm.chatlib.android.storage;

import java.io.File;
import java.util.*;
import android.database.sqlite.SQLiteDatabase;
import io.mrarm.chatlib.dto.*;

/** Test adapter for a single logical day; production uses the same store across days. */
final class DailyHistoryFixture {
    final SQLiteMessageStorageFile store;
    final File path;
    final long day;
    DailyHistoryFixture(SQLiteMessageStorageApi unused,long day,File path,boolean readOnly){
        this.day=day;this.path=path;
        store=new SQLiteMessageStorageFile(path);
    }
    long addMessage(String nick,MessageInfo message){return addMessage(nick,message,null);}
    long addMessage(String nick,MessageInfo message,PrivateHistoryScope scope){return store.addMessage(day,nick,message,scope);}
    MessageQueryResult getMessages(String nick,int id,int offset,int limit,boolean newer,MessageFilterOptions options){
        return getMessages(nick,id,offset,limit,newer,options,null);
    }
    MessageQueryResult getMessages(String nick,int id,int offset,int limit,boolean newer,MessageFilterOptions options,PrivateHistoryScope scope){
        if(offset!=0)throw new IllegalArgumentException("Fixture does not use offset paging");
        return store.page(nick,id==-1?-1:day,id,limit,newer,options,scope);
    }
    boolean updateOutgoingMessage(String nick,long id,MessageInfo old,MessageInfo replacement){
        return store.updateOutgoingMessage(nick,day,id,old,replacement,null);
    }
    void removeMessage(String nick,long id){removeMessageRange(nick,id,id,null);}
    void removeMessageRange(String nick,long first,long last,PrivateHistoryScope scope){store.removeMessageRange(nick,day,first,last,scope);}
    void deletePrivateOwners(Set<String> owners){deleteHistories(Collections.emptySet(),owners);}
    void deleteHistories(Set<String> channels,Set<String> owners){store.deleteHistories(day,channels,owners);}
    List<PrivateHistoryEntry> privateHistoryEntries(){
        List<PrivateHistoryEntry> result=new ArrayList<>();
        for(SQLiteMessageStorageFile.Slice slice:store.inventory(true))result.add(slice.entry);
        return result;
    }
    List<String> privatePeerOwners(){return new ArrayList<>(store.privatePeerOwners().getOrDefault(day,Collections.emptySet()));}
    SQLiteMessageStorageApi.ReplyOriginal findReplyOriginal(String nick,int before,String ircId,boolean status){
        return store.findReplyOriginal(nick,day,before,ircId,status,null);
    }
    void close(boolean unused){store.close();}

    // Convert a closed single-day test DB to the exact preceding schema.
    static void exportV4(File path){
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(path.getPath(),null,SQLiteDatabase.OPEN_READWRITE)){
            db.beginTransaction();
            try{
                db.execSQL("ALTER TABLE tiarca_history RENAME TO new_history");
                db.execSQL("DROP INDEX tiarca_history_private");
                db.execSQL("CREATE TABLE tiarca_history(stream TEXT COLLATE NOCASE NOT NULL,_id INTEGER NOT NULL,"
                        +"sender_data TEXT,sender_uuid BLOB,date INTEGER,text TEXT,type INTEGER,extra TEXT,private_owner TEXT NOT NULL,"
                        +"PRIMARY KEY(stream,_id)) WITHOUT ROWID");
                String cols="stream,_id,sender_data,sender_uuid,date,text,type,extra,private_owner";
                db.execSQL("INSERT INTO tiarca_history("+cols+") SELECT "+cols+" FROM new_history");
                db.execSQL("DROP TABLE new_history");
                db.execSQL("ALTER TABLE tiarca_private_peers RENAME TO new_peers");
                db.execSQL("CREATE TABLE tiarca_private_peers(owner TEXT PRIMARY KEY,nick TEXT NOT NULL,at INTEGER NOT NULL)");
                db.execSQL("INSERT INTO tiarca_private_peers SELECT owner,nick,at FROM new_peers");
                db.execSQL("DROP TABLE new_peers");
                db.execSQL("DROP TABLE history_imports");
                db.setVersion(4);
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }
    }
}
