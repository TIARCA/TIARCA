package io.mrarm.chatlib.irc;

/** IRC nickname comparison rules advertised through ISUPPORT CASEMAPPING. */
public enum IRCCaseMapping {
    ASCII,
    RFC1459,
    STRICT_RFC1459;

    public boolean equals(String first, String second) {
        if (first == null || second == null)
            return first == second;
        if (first.length() != second.length())
            return false;
        for (int i = 0; i < first.length(); i++) {
            if (fold(first.charAt(i)) != fold(second.charAt(i)))
                return false;
        }
        return true;
    }

    /** Returns whether {@code value} contains {@code query} using this IRC case mapping. */
    public boolean contains(String value, String query) {
        if (value == null || query == null)
            return false;
        if (query.isEmpty())
            return true;
        if (query.length() > value.length())
            return false;
        for (int start = 0; start <= value.length() - query.length(); start++) {
            int index = 0;
            while (index < query.length() &&
                    fold(value.charAt(start + index)) == fold(query.charAt(index))) {
                index++;
            }
            if (index == query.length())
                return true;
        }
        return false;
    }

    public String fold(String value) {
        char[] chars = null;
        for (int i = 0; i < value.length(); i++) {
            char c = fold(value.charAt(i));
            if (c == value.charAt(i)) continue;
            if (chars == null) chars = value.toCharArray();
            chars[i] = c;
        }
        return chars == null ? value : new String(chars);
    }

    private char fold(char character) {
        if (character >= 'A' && character <= 'Z')
            character = (char) (character + ('a' - 'A'));
        if (this == ASCII)
            return character;
        if (character == '[') return '{';
        if (character == ']') return '}';
        if (character == '\\') return '|';
        if (this == RFC1459 && character == '^') return '~';
        return character;
    }

    /**
     * Matches an IRC nickname mask with '*' and '?' wildcards, respecting the
     * server's CASEMAPPING (including RFC1459 special-character equivalents).
     */
    public boolean matchesWildcard(String mask, String nick) {
        if (mask == null || nick == null)
            return mask == nick;
        int maskIndex = 0;
        int nickIndex = 0;
        int lastStarIndex = -1;
        int retryNickIndex = 0;
        while (nickIndex < nick.length()) {
            if (maskIndex < mask.length() && (mask.charAt(maskIndex) == '?' ||
                    (mask.charAt(maskIndex) != '*' &&
                            fold(mask.charAt(maskIndex)) == fold(nick.charAt(nickIndex))))) {
                maskIndex++;
                nickIndex++;
            } else if (maskIndex < mask.length() && mask.charAt(maskIndex) == '*') {
                lastStarIndex = maskIndex++;
                retryNickIndex = nickIndex;
            } else if (lastStarIndex >= 0) {
                maskIndex = lastStarIndex + 1;
                nickIndex = ++retryNickIndex;
            } else {
                return false;
            }
        }
        while (maskIndex < mask.length() && mask.charAt(maskIndex) == '*')
            maskIndex++;
        return maskIndex == mask.length();
    }

    public static IRCCaseMapping fromISupportValue(String value) {
        if (value == null)
            return RFC1459;
        if ("ascii".equalsIgnoreCase(value))
            return ASCII;
        if ("strict-rfc1459".equalsIgnoreCase(value))
            return STRICT_RFC1459;
        return RFC1459;
    }
}
