package io.mrarm.irc.lua;

import android.content.Intent;
import android.os.Bundle;
import android.os.Parcelable;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import static io.mrarm.irc.lua.LuaDiagnosticService.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class LuaIpcBatchTest {
    @Test public void acceptsOnlySmallSupportedMultiRequestEnvelopes(){
        Bundle a=new Bundle(),b=new Bundle();
        a.putString(EXTRA_EVENT,"message");a.putStringArray(EXTRA_SENDER,new String[]{"Nick","host"});
        a.putLong(EXTRA_TIME,123L);a.putBoolean(EXTRA_CAN_STORE,true);
        b.putStringArrayList(EXTRA_STORAGE_PAIRS,new ArrayList<>(Arrays.asList("key","value")));
        b.putLong(EXTRA_STORAGE_BASE,1L);
        b.putIntArray(EXTRA_CHANNEL_COUNTS,new int[]{1,2});
        assertTrue(LuaIpcBatch.fits(Arrays.asList(a,b)));
        assertFalse(LuaIpcBatch.fits(Collections.singletonList(a)));
        assertFalse(LuaIpcBatch.fits(Collections.nCopies(9,a)));
        b.putString(EXTRA_TEXT,new String(new char[40000]));
        assertFalse(LuaIpcBatch.fits(Arrays.asList(a,b)));
        b.remove(EXTRA_TEXT);b.putBundle("unknown",new Bundle());
        assertFalse(LuaIpcBatch.fits(Arrays.asList(a,b)));
        b.remove("unknown");b.putString(EXTRA_TIME,"wrong type");
        assertFalse(LuaIpcBatch.fits(Arrays.asList(a,b)));
        b.remove(EXTRA_TIME);b.putString(EXTRA_CAN_STORE,"wrong type");
        assertFalse(LuaIpcBatch.fits(Arrays.asList(a,b)));
    }

    @Test @Config(sdk={28,33,34}) public void readsTypedBatchesAndRejectsInvalidElements(){
        Bundle data=new Bundle(),a=new Bundle(),b=new Bundle();
        a.putString(EXTRA_EVENT,"message");b.putString(EXTRA_EVENT,"join");
        data.putParcelableArrayList(EXTRA_BATCH_EVENTS,new ArrayList<>(Arrays.asList(a,b)));
        ArrayList<Bundle> read=LuaDiagnosticService.readEventBatch(data);
        assertNotNull(read);assertEquals(2,read.size());
        assertEquals("message",read.get(0).getString(EXTRA_EVENT));
        assertEquals("join",read.get(1).getString(EXTRA_EVENT));
        ArrayList<Parcelable> wrong=new ArrayList<>(Arrays.asList(a,new Intent()));
        data.putParcelableArrayList(EXTRA_BATCH_EVENTS,wrong);
        assertNull(LuaDiagnosticService.readEventBatch(data));
        data.putParcelableArrayList(EXTRA_BATCH_EVENTS,new ArrayList<>(Collections.singletonList(a)));
        assertNull(LuaDiagnosticService.readEventBatch(data));
        data.remove(EXTRA_BATCH_EVENTS);
        assertNull(LuaDiagnosticService.readEventBatch(data));
    }
}
