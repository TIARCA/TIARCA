package io.mrarm.irc.chat;

/** Bounded, plain-text IRC quote preview. Malformed color sequences must never crash a row. */
final class ReplyQuotePreview {
    private static final int MAX_CODE_POINTS = 240;

    private ReplyQuotePreview() { }

    static String plainText(String text) {
        if (text == null)
            return "";
        StringBuilder out = new StringBuilder();
        int count = 0;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == 0x03) {
                i = skipDigits(text, i);
                if (i + 1 < text.length() && text.charAt(i) == ',' && isDigit(text.charAt(i + 1)))
                    i = skipDigits(text, i + 1);
                continue;
            }
            if (cp == '\n' || cp == '\r' || cp == '\t')
                cp = ' ';
            else if (Character.isISOControl(cp))
                continue;
            if (count == MAX_CODE_POINTS) {
                out.append('…');
                break;
            }
            out.appendCodePoint(cp);
            count++;
        }
        return out.toString();
    }

    private static int skipDigits(String text, int start) {
        int i = start;
        while (i < text.length() && i - start < 2 && isDigit(text.charAt(i)))
            i++;
        return i;
    }

    private static boolean isDigit(char ch) {
        return ch >= '0' && ch <= '9';
    }
}
