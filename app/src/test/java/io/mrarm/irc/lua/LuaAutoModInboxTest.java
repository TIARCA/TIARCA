package io.mrarm.irc.lua;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.File;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class LuaAutoModInboxTest {
    private static final String[] SENDER={"ident","host","+","account","","network","RFC1459","1","scope"};
    @Test public void durableFifoHasNoFormerThirtyTwoEventCeilingAndReopens() throws Exception {
        Context context=ApplicationProvider.getApplicationContext();
        File file=new File(context.getCacheDir(),"inbox-"+UUID.randomUUID()+".sqlite");
        LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try {
            assertEquals(0,inbox.beginSession("session",java.util.Collections.emptyList()));
            long[] ids=new long[150];
            for(int i=0;i<ids.length;i++)
                ids[i]=inbox.add("session","script","hash",i%2==0?"net1":"net2",
                        "#room","Nick","message "+i,"session:"+i,1000+i,1,2,SENDER,"anchor-"+i,5,123+i);
            inbox.add("session","other","hash","net1","#room","Nick","other","session:0",1000,1,2,SENDER,"",0,0);
            inbox.close();inbox=new LuaAutoModInbox(context,file);
            assertEquals(0,inbox.beginSession("session",java.util.Collections.emptyList()));
            assertEquals(151,inbox.count());
            assertNull(inbox.next("script",0,ids[0]-1));
            assertEquals(ids[0],inbox.next("script",0,ids[0]).id);
            assertEquals(ids[149],inbox.last("script"));
            assertEquals(0,inbox.last("missing"));
            long last=0;
            for(int i=0;i<ids.length;i++) {
                LuaAutoModInbox.Row row=inbox.next("script",last,Long.MAX_VALUE);
                assertNotNull(row);assertEquals(ids[i],row.id);
                assertEquals("message "+i,row.text);assertArrayEquals(SENDER,row.sender());
                assertEquals(i%2==0?"net1":"net2",row.server);
                assertEquals("session:"+i,row.source);assertEquals(1000+i,row.at);
                assertEquals(1,row.generation);assertEquals(2,row.policy);
                assertEquals("anchor-"+i,row.anchor);assertEquals(5,row.membership);
                assertEquals(123+i,row.receivedNanos);
                last=row.id;assertTrue(inbox.remove(row.id));assertFalse(inbox.remove(row.id));
            }
            assertNull(inbox.next("script",last,Long.MAX_VALUE));assertEquals(1,inbox.count());
            assertEquals(1,inbox.beginSession("new-process",java.util.Collections.emptyList())); // No synthetic live membership.
            assertEquals(0,inbox.count());
        } finally {inbox.close();deleteDatabase(file);}
    }

    @Test public void passiveRowsSurviveHostRestartWithoutSenderEvidence() throws Exception {
        Context context=ApplicationProvider.getApplicationContext();
        File file=new File(context.getCacheDir(),"inbox-"+UUID.randomUUID()+".sqlite");
        LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try {
            long passive=inbox.add("","reader","hash","net","#room","N","data","old:1",100,1,1,null,"",0,0);
            inbox.add("old","mod","hash","net","#room","N","data","old:1",100,1,1,SENDER,"",0,0);
            inbox.close();inbox=new LuaAutoModInbox(context,file);
            LuaScriptStore.Script reader=new LuaScriptStore.Script("reader","reader.lua","hash",
                    java.util.Collections.singletonList("net"),true,false,false,false,true,"");
            assertEquals(1,inbox.beginSession("new",java.util.Collections.singletonList(reader)));
            assertEquals(1,inbox.count());
            LuaAutoModInbox.Row row=inbox.next("reader",0,Long.MAX_VALUE);
            assertEquals(passive,row.id);assertEquals("data",row.text);assertNull(row.sender());
            assertEquals(1,inbox.beginSession("newer",java.util.Collections.emptyList()));
            assertEquals(0,inbox.count());
        } finally {inbox.close();deleteDatabase(file);}
    }

    @Test public void failedInsertCanBeRetriedWithoutDuplicatingAnExistingSource() {
        Context context=ApplicationProvider.getApplicationContext();
        File file=new File(context.getCacheDir(),"inbox-"+UUID.randomUUID()+".sqlite");
        LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try {
            android.database.sqlite.SQLiteDatabase db=inbox.getWritableDatabase();
            db.execSQL("CREATE TRIGGER reject_insert BEFORE INSERT ON inbox BEGIN SELECT RAISE(ABORT,'temporary failure'); END");
            try {
                inbox.add("s","script","hash","net","#room","N","message","s:1",100,1,1,SENDER,"",0,0);
                fail("Expected insert failure");
            } catch(android.database.sqlite.SQLiteException expected) {}
            assertEquals(0,inbox.count());
            db.execSQL("DROP TRIGGER reject_insert");
            long first=inbox.add("s","script","hash","net","#room","N","message","s:1",100,1,1,SENDER,"",0,0);
            assertTrue(first>0);
            assertEquals(-first,inbox.add("s","script","hash","net","#room","N","message","s:1",100,1,1,SENDER,"",0,0));
            assertEquals(1,inbox.count());
            assertEquals(first,inbox.next("script",0,Long.MAX_VALUE).id);
        } finally {inbox.close();deleteDatabase(file);}
    }

    @Test public void compactionReclaimsOnlyFreePagesAndKeepsFifoIds() throws Exception {
        Context context=ApplicationProvider.getApplicationContext();
        File file=new File(context.getCacheDir(),"inbox-"+UUID.randomUUID()+".sqlite");
        LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try {
            assertFalse(inbox.compactFreedPages());
            assertFalse(file.exists());
            inbox.setWriteAheadLoggingEnabled(false);
            android.database.sqlite.SQLiteDatabase raw=inbox.getWritableDatabase();
            raw.execSQL("PRAGMA auto_vacuum=0");
            raw.execSQL("VACUUM");
            long first=inbox.add("s","script","hash","net","#room","N","old","s:1",100,1,1,SENDER,"",0,0);
            raw.execSQL("UPDATE inbox SET text=zeroblob(14*1024*1024) WHERE id=?",new Object[]{first});
            long live=inbox.add("s","script","hash","net","#room","N","keep","s:2",101,1,1,SENDER,"",0,0);
            assertTrue(inbox.remove(first));
            assertTrue(inbox.compactFreedPages());
            assertFalse(inbox.compactFreedPages());
            assertEquals(1,inbox.count());
            assertEquals(live,inbox.next("script",0,Long.MAX_VALUE).id);
            assertEquals("keep",inbox.next("script",live-1,live).text);
            assertTrue(inbox.add("s","script","hash","net","#room","N","new","s:3",102,1,1,SENDER,"",0,0)>live);
        } finally {inbox.close();deleteDatabase(file);}
    }

    @Test public void consentAndNetworkInvalidationAreScopedWithoutAgeExpiry() throws Exception {
        Context context=ApplicationProvider.getApplicationContext();
        File file=new File(context.getCacheDir(),"inbox-"+UUID.randomUUID()+".sqlite");
        LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try {
            long a=inbox.add("s","script","hash","one","#room","N","old policy","s:1",100,1,1,SENDER,"",0,0);
            long b=inbox.add("s","script","hash","one","#room","N","old generation","s:2",200,1,2,SENDER,"",0,0);
            long c=inbox.add("s","script","hash","two","#room","N","old observation","s:3",300,1,2,SENDER,"",0,0);
            long d=inbox.add("s","script","hash","one","#room","N","current","s:4",500,2,2,SENDER,"",0,0);
            long other=inbox.add("s","other","hash","two","#room","N","unrelated script","s:1",100,1,1,SENDER,"",0,0);
            assertEquals(1,inbox.invalidateScriptPolicy("script",2));assertNull(inbox.next("script",a-1,a));
            assertNotNull(inbox.next("other",other-1,other));
            assertTrue(inbox.remove(other));
            assertEquals(1,inbox.invalidateNetwork("one",2));assertNull(inbox.next("script",b-1,b));
            assertEquals(2,inbox.count());
            assertEquals(c,inbox.next("script",0,Long.MAX_VALUE).id);
            assertEquals("old observation",inbox.next("script",c-1,c).text);
            assertEquals("current",inbox.next("script",d-1,d).text);
        } finally {inbox.close();deleteDatabase(file);}
    }

    @Test public void schemaOneRowsUpgradeWithoutInventingMembershipOrAnchors() throws Exception {
        Context context=ApplicationProvider.getApplicationContext();
        File file=new File(context.getCacheDir(),"inbox-"+UUID.randomUUID()+".sqlite");
        android.database.sqlite.SQLiteDatabase old=android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file,null);
        old.execSQL("CREATE TABLE inbox(id INTEGER PRIMARY KEY AUTOINCREMENT,session TEXT NOT NULL,"
                +"script TEXT NOT NULL,hash TEXT NOT NULL,server TEXT NOT NULL,channel TEXT NOT NULL,"
                +"nick TEXT NOT NULL,text TEXT NOT NULL,source TEXT NOT NULL,at INTEGER NOT NULL,"
                +"generation INTEGER NOT NULL,policy INTEGER NOT NULL,sender TEXT NOT NULL,UNIQUE(script,source))");
        old.execSQL("CREATE INDEX inbox_script ON inbox(script,id)");
        old.execSQL("CREATE INDEX inbox_age ON inbox(at)");
        org.json.JSONArray sender=new org.json.JSONArray();
        for(String field:SENDER)sender.put(field);
        old.execSQL("INSERT INTO inbox(session,script,hash,server,channel,nick,text,source,at,generation,policy,sender)"
                +" VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",new Object[]{"previous","script","hash","net","#room","Nick",
                "old row","previous:1",100,1,2,sender.toString()});
        old.setVersion(1);old.close();
        LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try {
            LuaAutoModInbox.Row row=inbox.next("script",0,1);
            assertNotNull(row);assertEquals("old row",row.text);
            assertEquals("",row.anchor);assertEquals(0,row.membership);assertEquals(0,row.receivedNanos);
            assertEquals(1,inbox.beginSession("new-process",java.util.Collections.emptyList()));assertEquals(0,inbox.count());
        } finally {inbox.close();deleteDatabase(file);}
    }

    private static void deleteDatabase(File file) {
        android.database.sqlite.SQLiteDatabase.deleteDatabase(file);
    }
}
