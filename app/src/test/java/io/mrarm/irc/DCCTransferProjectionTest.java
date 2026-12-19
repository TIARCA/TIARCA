package io.mrarm.irc;

import io.mrarm.chatlib.irc.ServerConnectionData;
import io.mrarm.chatlib.irc.dcc.DCCServerManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class DCCTransferProjectionTest {
    @Test public void projectionKeepsPendingOffersAndDoesNotMutateSource() {
        DCCServerManager manager=new DCCServerManager();
        ServerConnectionData connection=new ServerConnectionData();
        DCCServerManager.UploadEntry first=manager.addReverseUpload(connection,"one","first",()->null);
        DCCServerManager.UploadEntry second=manager.addReverseUpload(connection,"two","second",()->null);
        try {
            List<DCCServerManager.UploadEntry> pending=new ArrayList<>(Arrays.asList(first,second));
            List<Object> previous=DCCManager.transferRows(pending,Collections.emptyList(),Collections.emptyList());
            assertEquals(Arrays.asList(first,second),previous);
            pending.remove(first);
            assertEquals(Collections.singletonList(second),
                    DCCManager.transferRows(pending,Collections.emptyList(),Collections.emptyList()));
            assertEquals(Arrays.asList(first,second),previous);
            assertEquals(Collections.singletonList(second),pending);
        } finally {
            manager.cancelUpload(first);manager.cancelUpload(second);
        }
    }
}
