package io.mrarm.chatlib.util;

import org.junit.Test;
import java.io.IOException;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public class SettableFutureTest {
    @Test public void timeoutAndExceptionAreNotSuccessfulNullResults() throws Exception {
        SettableFuture<String> future=new SettableFuture<>();
        try{future.get(1,TimeUnit.MILLISECONDS);fail("Pending future returned");}
        catch(TimeoutException expected){}
        IOException failure=new IOException("transport closed");
        future.setExecutionException(failure);
        future.set("late success");
        try{future.get(1,TimeUnit.SECONDS);fail("Failure overwritten");}
        catch(ExecutionException expected){assertSame(failure,expected.getCause());}
    }
    @Test public void successCannotBeOverwrittenByLateDisconnect() throws Exception {
        SettableFuture<String> future=new SettableFuture<>();
        future.set("ready");
        future.setExecutionException(new IOException("late error"));
        assertEquals("ready",future.get());
    }
}
