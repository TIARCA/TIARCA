package io.mrarm.irc.chat;

import org.junit.Test;
import static org.junit.Assert.*;

public class ReplyQuotePreviewTest {
    @Test public void removesFormattingEvenWhenMalformed() {
        assertEquals("hello world", ReplyQuotePreview.plainText("\u0002hello\u000f \u000304,12world\u000399"));
        assertEquals("hello", ReplyQuotePreview.plainText("hello\u0003"));
        assertEquals("a b c", ReplyQuotePreview.plainText("a\nb\tc"));
        assertEquals("hello, world", ReplyQuotePreview.plainText("\u000304hello, world"));
    }

    @Test public void boundsUnicodeWithoutBreakingSurrogates() {
        StringBuilder input = new StringBuilder();
        for (int i = 0; i < 250; i++)
            input.appendCodePoint(0x1f642);
        String result = ReplyQuotePreview.plainText(input.toString());
        assertEquals(241, result.codePointCount(0, result.length()));
        assertTrue(result.endsWith("…"));
    }
}
