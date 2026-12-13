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
            assertEquals(0,inbox.beginSession("session"));
            long[] ids=new long[150];
            for(int i=0;i<ids.length;i++)
                ids[i]=inbox.add("session","script","hash",i%2==0?"net1":"net2",
                        "#room","Nick","message "+i,"session:"+i,1000+i,1,2,SENDER);
            inbox.add("session","other","hash","net1","#room","Nick","other","session:0",1000,1,2,SENDER);
            inbox.close();inbox=new LuaAutoModInbox(context,file);
            assertEquals(0,inbox.beginSession("session"));
            assertEquals(151,inbox.count());
            long last=0;
            for(int i=0;i<ids.length;i++) {
                LuaAutoModInbox.Ref ref=inbox.next("script",last);
                assertNotNull(ref);assertEquals(ids[i],ref.id);
                LuaAutoModInbox.Row row=inbox.read(ref.id);
                assertEquals("message "+i,row.text);assertArrayEquals(SENDER,row.sender);
                assertEquals(i%2==0?"net1":"net2",row.server);
                assertEquals("session:"+i,row.source);assertEquals(1000+i,row.at);
                assertEquals(1,row.generation);assertEquals(2,row.policy);
                last=ref.id;assertTrue(inbox.remove(ref.id));assertFalse(inbox.remove(ref.id));
            }
            assertNull(inbox.next("script",last));assertEquals(1,inbox.count());
            assertEquals(1,inbox.beginSession("new-process")); // No synthetic live membership.
            assertEquals(0,inbox.count());
        } finally {inbox.close();deleteDatabase(file);}
    }

    @Test public void consentAndNetworkInvalidationAndNativeAgeAreScoped() throws Exception {
        Context context=ApplicationProvider.getApplicationContext();
        File file=new File(context.getCacheDir(),"inbox-"+UUID.randomUUID()+".sqlite");
        LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try {
            long a=inbox.add("s","script","hash","one","#room","N","old policy","s:1",100,1,1,SENDER);
            long b=inbox.add("s","script","hash","one","#room","N","old generation","s:2",200,1,2,SENDER);
            long c=inbox.add("s","script","hash","two","#room","N","old observation","s:3",300,1,2,SENDER);
            long d=inbox.add("s","script","hash","one","#room","N","current","s:4",500,2,2,SENDER);
            assertEquals(1,inbox.invalidatePolicy(2));assertNull(inbox.read(a));
            assertEquals(1,inbox.invalidateNetwork("one",2));assertNull(inbox.read(b));
            assertEquals(1,inbox.expire(400));assertNull(inbox.read(c));
            assertEquals(1,inbox.count());assertEquals("current",inbox.read(d).text);
        } finally {inbox.close();deleteDatabase(file);}
    }

    private static void deleteDatabase(File file) {
        android.database.sqlite.SQLiteDatabase.deleteDatabase(file);
    }
}
