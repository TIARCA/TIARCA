package io.mrarm.irc;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class PrivateConversationMergeTest {
    @Test public void verifiedOnlineAliasSurvivesOnlyTheSameSession() {
        Object session=new Object();
        assertTrue(PrivateConversationAliases.sameVerifiedSession(session,session));
        assertFalse(PrivateConversationAliases.sameVerifiedSession(session,new Object()));
        assertFalse(PrivateConversationAliases.sameVerifiedSession(null,null));
    }

    @Test public void existingDuplicateTabsCollapseIntoCurrentNick() {
        Map<String,String> aliases=new LinkedHashMap<>();
        PrivateConversationAliases.recordNickChange(aliases,"Old1","New");
        PrivateConversationAliases.recordNickChange(aliases,"Old2","New");
        List<String> visible=new ArrayList<>();
        for(String nick:Arrays.asList("#chat","Old1","New","Old2","Other"))
            PrivateConversationAliases.addVisible(visible,aliases,nick);
        assertEquals(Arrays.asList("#chat","New","Other"),visible);
        assertEquals("New",PrivateConversationAliases.resolve(aliases,"Old1"));
        assertEquals("New",PrivateConversationAliases.resolve(aliases,"Old2"));
        assertTrue(PrivateConversationAliases.buildCloseTargets(aliases,"New").containsAll(
                Arrays.asList("old1","old2","New")));
    }
    @Test public void reusedNickAfterAliasRemovalCanOpenItsOwnTab() {
        Map<String,String> aliases=new LinkedHashMap<>();
        PrivateConversationAliases.recordNickChange(aliases,"Old","New");
        aliases.remove("old");
        List<String> visible=new ArrayList<>();
        for(String nick:Arrays.asList("Old","New"))
            PrivateConversationAliases.addVisible(visible,aliases,nick);
        assertEquals(Arrays.asList("Old","New"),visible);
    }
}
