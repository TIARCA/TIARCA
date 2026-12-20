package io.mrarm.irc;

import org.junit.Test;
import static org.junit.Assert.*;

public class PrivateOpenCheckTest {
    @Test public void unchangedSessionAndEvidenceDoNotRepeatWork() {
        Object token=new Object(), observation=new Object();
        PrivateOpenCheck check=new PrivateOpenCheck(token,observation,3,7);
        assertTrue(check.matches(token,observation,3,7));
        assertFalse(check.matches(new Object(),observation,3,7));
        assertFalse(check.matches(token,new Object(),3,7));
        assertFalse(check.matches(token,observation,4,7));
        assertFalse(check.matches(token,observation,3,8));
    }
}
