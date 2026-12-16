package io.mrarm.irc.lua;

import android.os.Bundle;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class LuaIpcBatchTest {
    @Test public void acceptsOnlySmallSupportedMultiRequestEnvelopes(){
        Bundle a=new Bundle(),b=new Bundle();
        a.putString("event","message");a.putStringArray("sender",new String[]{"Nick","host"});
        b.putStringArrayList("storage",new ArrayList<>(Arrays.asList("key","value")));
        b.putIntArray("counts",new int[]{1,2});
        assertTrue(LuaIpcBatch.fits(Arrays.asList(a,b)));
        assertFalse(LuaIpcBatch.fits(Collections.singletonList(a)));
        assertFalse(LuaIpcBatch.fits(Collections.nCopies(9,a)));
        b.putString("large",new String(new char[40000]));
        assertFalse(LuaIpcBatch.fits(Arrays.asList(a,b)));
        b.remove("large");b.putBundle("unknown",new Bundle());
        assertFalse(LuaIpcBatch.fits(Arrays.asList(a,b)));
    }
}
