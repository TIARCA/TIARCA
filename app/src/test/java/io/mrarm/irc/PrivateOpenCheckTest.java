package io.mrarm.irc;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class PrivateOpenCheckTest {
    @Test public void unchangedSessionAndEvidenceDoNotRepeatWork() {
        Object token=new Object(), observation=new Object();
        List<String> candidates=Collections.singletonList("old");
        PrivateOpenCheck check=new PrivateOpenCheck(token,observation,3,7,candidates);
        assertTrue(check.matches(token,observation,3,7,candidates));
        assertFalse(check.matches(new Object(),observation,3,7,candidates));
        assertFalse(check.matches(token,new Object(),3,7,candidates));
        assertFalse(check.matches(token,observation,4,7,candidates));
        assertFalse(check.matches(token,observation,3,8,candidates));
    }
    @Test public void changingOpenCandidatesAllowsAnotherAttempt() {
        Object token=new Object(), observation=new Object();
        List<String> candidates=new ArrayList<>(Collections.singletonList("old"));
        PrivateOpenCheck check=new PrivateOpenCheck(token,observation,3,7,candidates);
        candidates.add("another");
        assertFalse(check.matches(token,observation,3,7,candidates));
        assertTrue(check.matches(token,observation,3,7,Collections.singletonList("old")));
        assertFalse(check.matches(token,observation,3,7,Arrays.asList("another","old")));
    }

}
