package io.mrarm.irc.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class AboutDialogUiTest {
    @Test public void compactBodyCollapsesBlankLinesToRealLineBreaks() {
        assertEquals("About\nDetails", AboutDialogUi.compactText("About\n\nDetails"));
    }
}
