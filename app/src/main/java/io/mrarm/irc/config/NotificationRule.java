package io.mrarm.irc.config;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.irc.NotificationManager;

public class NotificationRule {

    private static final String WORD_PREFIX = "(^|[ ,:;@])";
    private static final String WORD_SUFFIX = "($|[ ,:;'?])";

    private String name;
    private int nameId = -1;
    private String regex;
    private boolean regexCaseInsensitive;
    private volatile List<AppliesToEntry> appliesTo = new ArrayList<>();
    public volatile NotificationSettings settings = new NotificationSettings();
    public transient boolean notEditable = false;

    private transient Pattern mCompiledPattern;
    private transient boolean mRegexPrepared;
    private transient long regexRevision;

    public NotificationRule() {
    }

    public NotificationRule(String name, AppliesToEntry applies, String regex, boolean caseInsensitive) {
        this.name = name;
        appliesTo.add(applies);
        setRegex(regex, caseInsensitive);
    }

    public NotificationRule(String name, AppliesToEntry applies, String regex) {
        this(name, applies, regex, false);
    }

    public NotificationRule(int nameId, AppliesToEntry applies, String regex, boolean caseInsensitive) {
        this.nameId = nameId;
        appliesTo.add(applies);
        setRegex(regex, caseInsensitive);
    }

    public NotificationRule(int nameId, AppliesToEntry applies, String regex) {
        this(nameId, applies, regex, false);
    }

    public String getName() {
        return name;
    }

    public int getNameId() {
        return nameId;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getRegex() {
        return regex;
    }

    public boolean isRegexCaseInsensitive() {
        return regexCaseInsensitive;
    }

    public synchronized void setRegex(String regex, boolean caseInsensitive) {
        // Validate before publishing either the expression or its flags.
        Pattern compiled = prepareRegex(regex, caseInsensitive);
        this.regex = regex;
        this.regexCaseInsensitive = caseInsensitive;
        mCompiledPattern = compiled;
        mRegexPrepared = true;
        regexRevision++;
    }

    public void setMatchText(String text, boolean matchWord, boolean caseInsensitive) {
        setRegex(literalRegex(text, matchWord), caseInsensitive);
    }

    private static String literalRegex(String text, boolean matchWord) {
        String quoted = Pattern.quote(text);
        return matchWord ? WORD_PREFIX + quoted + WORD_SUFFIX : quoted;
    }

    /**
     * Recognize only the canonical expression that setMatchText would produce.
     * Older word delimiters and arbitrary regexes must stay in regex mode.
     */
    public static String decodeLiteralRegex(String expression, boolean matchWord) {
        if (expression == null) return null;
        String quoted = expression;
        if (matchWord) {
            if (!expression.startsWith(WORD_PREFIX) || !expression.endsWith(WORD_SUFFIX))
                return null;
            quoted = expression.substring(WORD_PREFIX.length(),
                    expression.length() - WORD_SUFFIX.length());
        }
        if (quoted.length() < 4 || !quoted.startsWith("\\Q") || !quoted.endsWith("\\E"))
            return null;
        String text = quoted.substring(2, quoted.length() - 2)
                .replace("\\E\\\\E\\Q", "\\E");
        return expression.equals(literalRegex(text, matchWord)) ? text : null;
    }

    public static boolean isValidRegex(String expression, boolean caseInsensitive) {
        try {
            prepareRegex(expression, caseInsensitive);
            return true;
        } catch (PatternSyntaxException invalid) {
            return false;
        }
    }

    public List<AppliesToEntry> getAppliesTo() {
        return appliesTo;
    }

    public void setAppliesTo(List<AppliesToEntry> appliesTo) {
        this.appliesTo = appliesTo;
    }

    public synchronized void updateRegex() {
        mCompiledPattern = prepareRegex(regex, regexCaseInsensitive);
        mRegexPrepared = true;
        regexRevision++;
    }

    private static Pattern prepareRegex(String expression, boolean caseInsensitive) {
        if (expression == null)
            return null;
        int flags = caseInsensitive ? Pattern.CASE_INSENSITIVE : 0;
        if (!CommandAliasManager.mMatchVariablesRegex.matcher(expression).find())
            return Pattern.compile(expression, flags);
        Pattern.compile(resolveSpecificRegex(expression, "nick"), flags);
        return null;
    }

    private static String resolveSpecificRegex(String expression, String currentNick) {
        Matcher matcher = CommandAliasManager.mMatchVariablesRegex.matcher(expression);
        StringBuffer buf = new StringBuffer();
        while (matcher.find()) {
            String type = matcher.group(1);
            String replaceWith = "";
            if (type.equals("nick") && currentNick != null)
                replaceWith = currentNick;
            matcher.appendReplacement(buf, Matcher.quoteReplacement(Pattern.quote(replaceWith)));
        }
        matcher.appendTail(buf);
        return buf.toString();
    }

    public synchronized Pattern createSpecificRegex(NotificationManager.ConnectionManager conn) {
        return Pattern.compile(resolveSpecificRegex(regex, conn.getConnection().getUserNick()),
                regexCaseInsensitive ? Pattern.CASE_INSENSITIVE : 0);
    }

    public synchronized Pattern getCompiledPattern(NotificationManager.ConnectionManager conn) {
        return getCompiledPattern(conn, conn.getConnection() == null ? null : conn.getConnection().getUserNick());
    }

    /** Package-private for tests: a nickname change must invalidate a resolved ${nick} rule. */
    synchronized Pattern getCompiledPattern(NotificationManager.ConnectionManager conn, String currentNick) {
        if (!mRegexPrepared) updateRegex();
        java.util.Map<NotificationRule, ResolvedPattern> cache = conn.getCompiledPatterns();
        synchronized (cache) {
            if (mCompiledPattern != null || regex == null) {
                cache.remove(this);
                return mCompiledPattern;
            }
            ResolvedPattern cached = cache.get(this);
            if (cached == null || cached.revision != regexRevision ||
                    !java.util.Objects.equals(cached.nick, currentNick)) {
                cached = new ResolvedPattern(regexRevision, currentNick,
                        Pattern.compile(resolveSpecificRegex(regex, currentNick),
                                regexCaseInsensitive ? Pattern.CASE_INSENSITIVE : 0));
                cache.put(this, cached);
            }
            return cached.pattern;
        }
    }

    /** Per-connection cache value; never holds a strong reference to its weak rule key. */
    public static final class ResolvedPattern {
        final long revision;
        final String nick;
        final Pattern pattern;
        ResolvedPattern(long revision, String nick, Pattern pattern) {
            this.revision = revision;
            this.nick = nick;
            this.pattern = pattern;
        }
    }

    public boolean appliesTo(NotificationManager.ConnectionManager conn, String channel, MessageInfo message) {
        boolean isNotice = message.getType() == MessageInfo.MessageType.NOTICE;
        for (AppliesToEntry entry : appliesTo) {
            if (entry.server != null && !entry.server.equals(conn.getServerUUID()))
                continue;
            if (channel == null) {
                if ((isNotice && !entry.matchDirectNotices) ||
                        (!isNotice && !entry.matchDirectMessages))
                    continue;
            } else {
                if ((isNotice && !entry.matchChannelNotices) ||
                        (!isNotice && !entry.matchChannelMessages) ||
                        (entry.channels != null && !entry.channels.contains(channel)))
                    continue;
            }
            if (entry.nicks != null && (message.getSender() == null || !entry.nicks.contains(message.getSender().getNick())))
                continue;
            if (entry.messageBatches != null && (message.getBatch() == null || !entry.messageBatches.contains(message.getBatch().getType())))
                continue;
            Pattern pattern = getCompiledPattern(conn);
            return pattern == null || (message.getMessage() != null
                    && pattern.matcher(message.getMessage()).find());
        }
        return false;
    }

    public static class AppliesToEntry implements Cloneable {

        public UUID server = null;
        public List<String> channels = null;
        public List<String> nicks = null;
        public List<String> messageBatches = null;

        public boolean matchDirectMessages = true;
        public boolean matchDirectNotices = true;
        public boolean matchChannelMessages = true;
        public boolean matchChannelNotices = true;

        public AppliesToEntry clone() {
            try {
                AppliesToEntry copy = (AppliesToEntry) super.clone();
                copy.channels = channels == null ? null : new ArrayList<>(channels);
                copy.nicks = nicks == null ? null : new ArrayList<>(nicks);
                copy.messageBatches = messageBatches == null ? null : new ArrayList<>(messageBatches);
                return copy;
            } catch (CloneNotSupportedException e) {
                throw new RuntimeException(e);
            }
        }

        public static AppliesToEntry any() {
            return new AppliesToEntry();
        }

        public static AppliesToEntry channelEvents() {
            AppliesToEntry ret = any();
            ret.matchDirectMessages = false;
            ret.matchDirectNotices = false;
            return ret;
        }

        public static AppliesToEntry channelMessages() {
            AppliesToEntry ret = channelEvents();
            ret.matchChannelNotices = false;
            return ret;
        }

        public static AppliesToEntry channelNotices() {
            AppliesToEntry ret = channelEvents();
            ret.matchChannelMessages = false;
            return ret;
        }

        public static AppliesToEntry directEvents() {
            AppliesToEntry ret = any();
            ret.matchChannelMessages = false;
            ret.matchChannelNotices = false;
            return ret;
        }

        public static AppliesToEntry directMessages() {
            AppliesToEntry ret = directEvents();
            ret.matchDirectNotices = false;
            return ret;
        }

        public static AppliesToEntry directNotices() {
            AppliesToEntry ret = directEvents();
            ret.matchDirectMessages = false;
            return ret;
        }

    }

}
