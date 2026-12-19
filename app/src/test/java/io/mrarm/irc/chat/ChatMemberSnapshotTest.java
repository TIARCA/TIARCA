package io.mrarm.irc.chat;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import io.mrarm.chatlib.dto.NickWithPrefix;
import static org.junit.Assert.*;

public class ChatMemberSnapshotTest {
    @Test public void membershipIsCaseInsensitiveAndSnapshotIsIndependent(){
        ArrayList<NickWithPrefix> input=new ArrayList<>(Arrays.asList(
                new NickWithPrefix("Alpha",null),new NickWithPrefix("Beta",null),null));
        ChatMessagesFragment.MemberSnapshot snapshot=new ChatMessagesFragment.MemberSnapshot(input);
        input.clear();
        assertTrue(snapshot.contains("ALPHA"));
        assertTrue(snapshot.contains("beta"));
        assertFalse(snapshot.contains("Gamma"));
        assertFalse(snapshot.contains(null));
        assertEquals(3,snapshot.members.size());
    }
}
