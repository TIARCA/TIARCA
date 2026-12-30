package io.mrarm.irc.identity;

import io.mrarm.chatlib.irc.IRCCaseMapping;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Pure candidate-key generation. Keys are observations, not proof of personal identity. */
public final class IdentityRecognition {
    public static final String SIMOSNAP = "network:simosnap";
    private static final Set<String> GENERIC_IDENT = new HashSet<>(Arrays.asList(
            "guest","webirc","android","user","ident","unknown","anonymous","irccloud","mibbit",
            "androirc","kvirc","username","androidircx","androchat","usernick","ninjairc","userid","linux","jircii"));
    private static final Set<String> GENERIC_HOST = new HashSet<>(Arrays.asList(
            "localhost","services.simosnap.com","bot.simosnap.com","*","0","unknown",
            "0.0.0.0","127.0.0.1","::1"));
    private static final Pattern GENERIC_NICK = Pattern.compile("^(guest|utente|user|ospite|nick|nickname|anon|anonimo|anonymous|visitor|visitatore|chatter|chat|webchat|webuser|webirc|qwebirc|unknown|test)[0-9_-]*$");
    private static final Pattern CLOAK = Pattern.compile("simosnap-[a-z0-9]+(?:\\.[a-z0-9-]+)*");
    public enum Kind {
        ACCOUNT(1,2), NICK_CHANGE(2,0), NICK_IDENT(3,3), NICK_PROVIDER(4,3), NICK_IP1(5,3), NICK_IP2(6,3),
        HOST_IDENT(7,2), IDENT_PROVIDER(8,2), IDENT_IP1(9,2), IDENT_IP2(10,2), ACCOUNT_CHANGE(11,0), CHGHOST(12,0);

        // Database codes are explicit, independent of enum declaration order.
        final int code;
        private final int arity;
        Kind(int code,int arity){this.code=code;this.arity=arity;}
        private static final Kind[] CODES=new Kind[13];
        static {for(Kind kind:values())CODES[kind.code]=kind;}
        static Kind fromCode(int code) {
            if(code<=0||code>=CODES.length||CODES[code]==null)
                throw new IllegalArgumentException("Unknown identity criterion code");
            return CODES[code];
        }
        int keyArity() {
            if(arity==0)throw new IllegalArgumentException("Transition is not a recognition key");
            return arity;
        }
    }
    public static final class Key {
        public final Kind kind;
        final String[] parts;
        Key(Kind kind, String... parts) { this.kind = kind; this.parts = parts; }
        public String value() { return pack(parts); }
    }

    /** The endpoint, not a user-editable network display label, scopes observations.
     * Only the known official SimosNap aliases are shared across endpoints/ports.
     * Other networks are kept separate by actual endpoint and port pending explicit mapping.
     */
    public static String network(String address, int port) {
        String h = clean(address, 192).toLowerCase(Locale.ROOT);
        if (h.isEmpty() || port < 1 || port > 65535) return "";
        if ("irc.simosnap.com".equals(h) || "irc.simosnap.org".equals(h)) return SIMOSNAP;
        return "endpoint:" + h.length() + ":" + h + ":" + port;
    }

    public static final class Sample {
        public final String network, nick, ident, host, account, realname;
        public final IRCCaseMapping mapping;
        public final long at;
        final String sessionScope;
        private volatile List<Key> generatedKeys;
        public Sample(String network, IRCCaseMapping mapping, String nick, String ident,
                      String host, String account, long at) {
            this(network,mapping,nick,ident,host,account,at,"");
        }
        /** Trusted, transport-local segment token; never derived from historical nickname matching. */
        public Sample(String network, IRCCaseMapping mapping, String nick, String ident,
                      String host, String account, long at, String scope) {
            this.network = clean(network,256);
            this.mapping = mapping == null ? IRCCaseMapping.RFC1459 : mapping;
            this.nick = clean(nick,64);
            this.ident = clean(ident,64);
            this.host = clean(host,192);
            this.account = "0".equals(account) ? "*" : clean(account,64);
            this.realname = null;
            this.at = at;
            sessionScope=clean(scope,128);
        }
        private Sample(Sample sample,String scope,String realname) {
            network=sample.network;mapping=sample.mapping;nick=sample.nick;
            ident=sample.ident;host=sample.host;account=sample.account;at=sample.at;
            sessionScope=clean(scope,128);this.realname=realname;
            generatedKeys=sample.generatedKeys;
        }
        private Sample(Sample sample,String scope) {
            network=sample.network;mapping=sample.mapping;nick=sample.nick;
            ident=sample.ident;host=sample.host;account=sample.account;realname=sample.realname;at=sample.at;
            sessionScope=clean(scope,128);generatedKeys=sample.generatedKeys;
        }
        Sample withScope(String scope) {return new Sample(this,scope);}
        Sample withRealname(String value) {return new Sample(this,sessionScope,validRealname(value)?value:null);}
        String writerKey() {return tuple()+"/"+sessionScope+"/"+(realname==null?"-":pack(realname));}
        public boolean valid() {
            return !network.isEmpty() && !nick.isEmpty() && at > 0 &&
                    !ident.isEmpty() && !host.isEmpty();
        }
        /** Account-only evidence is metadata, never a technical observation node. */
        public boolean accountObservation() {
            return !network.isEmpty() && at > 0 && authenticated(account);
        }
        // Only a deduplication key for raw observations, never a recognition rule.
        String tuple() { return pack(network,mapping.name(),nick,ident,host,account); }
    }

    public static final class Event {
        public final Sample before, after;
        public final Kind transition;
        public Event(Sample sample) { this(sample,null,null); }
        public Event(Sample before, Sample after, Kind transition) {
            this.before = before; this.after = after; this.transition = transition;
            if (after != null && (before == null || !before.network.equals(after.network)
                    || before.at != after.at || before.ident.isEmpty() || before.host.isEmpty()
                    || after.ident.isEmpty() || after.host.isEmpty()
                    || !(transition == Kind.NICK_CHANGE || transition == Kind.ACCOUNT_CHANGE
                    || transition == Kind.CHGHOST)))
                throw new IllegalArgumentException("Invalid explicit transition");
        }
    }

    private IdentityRecognition() {}
    static String clean(String s, int max) {
        if (s == null || s.length() > max) return "";
        for (int i=0;i<s.length();i++) {
            char c=s.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)
                    || c==',' || c==';') return "";
        }
        return s;
    }
    static boolean validRealname(String value) {
        if(value==null||value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>256)return false;
        for(int i=0;i<value.length();i++) {
            char c=value.charAt(i);
            if(Character.isISOControl(c))return false;
            if(Character.isHighSurrogate(c)) {
                if(i+1>=value.length()||!Character.isLowSurrogate(value.charAt(++i)))return false;
            } else if(Character.isLowSurrogate(c))return false;
        }
        return true;
    }
    static boolean authenticated(String a) { return a != null && !a.isEmpty() && !"*".equals(a) && !"0".equals(a); }
    static String fold(String s, IRCCaseMapping mapping) {
        return mapping.fold(s);
    }
    private static boolean distinct(String i) {
        String check=i.startsWith("~")?i.substring(1):i;
        return check.length() >= 5 && !GENERIC_IDENT.contains(check);
    }
    private static String asciiLower(String s) {
        StringBuilder out=null;
        for(int i=0;i<s.length();i++) {
            char c=s.charAt(i);
            if(c>='A'&&c<='Z') {
                if(out==null)out=new StringBuilder(s);
                out.setCharAt(i,(char)(c+('a'-'A')));
            }
        }
        return out==null?s:out.toString();
    }
    // Length prefix makes combinations collision-free even with punctuation.
    static String pack(String... values) {
        StringBuilder b=new StringBuilder();
        for(String v:values) b.append(v.length()).append(':').append(v);
        return b.toString();
    }
    /** Inverse of pack; lengths are Java UTF-16 code units, not UTF-8 bytes. */
    static String[] unpack(String packed, int count) {
        String[] parts=new String[count];
        int offset=0;
        for(int i=0;i<count;i++) {
            int colon=packed.indexOf(':',offset);
            if(colon<=offset)throw new IllegalArgumentException("Invalid packed identity value");
            int length=Integer.parseInt(packed.substring(offset,colon));
            if(length<0||length>packed.length()-colon-1)
                throw new IllegalArgumentException("Invalid packed identity length");
            offset=colon+1+length;
            parts[i]=packed.substring(colon+1,offset);
        }
        if(offset!=packed.length())throw new IllegalArgumentException("Trailing packed identity value");
        return parts;
    }

    private static void add(List<Key> keys, Kind kind, String... values) {
        keys.add(new Key(kind,values));
    }

    // Passive duplicates need no recognition keys until a retained write.
    public static List<Key> keys(Sample s) {
        List<Key> keys=s.generatedKeys;
        if(keys==null)s.generatedKeys=keys=generateKeys(s);
        return keys;
    }

    private static List<Key> generateKeys(Sample s) {
        if (!s.valid()&&!s.accountObservation()) return Collections.emptyList();
        List<Key> result=new ArrayList<>(7);
        String n=fold(s.nick,s.mapping), a=fold(s.account,s.mapping);
        String i=asciiLower(s.ident), h=asciiLower(s.host);
        boolean nick=!GENERIC_NICK.matcher(n).matches(), ident=distinct(i), host=!GENERIC_HOST.contains(h);
        // Keep separate namespace for different server CASEMAPPING settings.
        String m=s.mapping.name();
        if(authenticated(a)) add(result,Kind.ACCOUNT,m,a);
        if(!s.valid())return Collections.unmodifiableList(result);
        if(nick&&ident) add(result,Kind.NICK_IDENT,m,n,i);
        if(host&&ident) add(result,Kind.HOST_IDENT,h,i);
        if(host&&SIMOSNAP.equals(s.network)&&CLOAK.matcher(h).matches()) {
            String[] labels=h.split("\\.",-1);
            if(labels.length>=4 && h.endsWith(".ip")) {
                // The historic SimosNap IP1 projection is the observed label count plus its final suffix.
                int end=labels.length-1;
                String count=Integer.toString(labels.length), last=labels[end-1], prev=labels[end-2];
                String one=end>=5?pack(count,prev,last):pack(count,last);
                if(nick) add(result,Kind.NICK_IP1,m,n,one);
                if(ident) add(result,Kind.IDENT_IP1,i,one);
            } else if(labels.length>=3 && !h.endsWith(".ip")) {
                int labelCount=labels.length;
                int suffixLabels=h.endsWith(".co.uk")||h.endsWith(".com.au")?3:2;
                if(labelCount>suffixLabels) {
                    String provider=String.join(".",Arrays.copyOfRange(labels,labelCount-suffixLabels,labelCount));
                    if(nick) add(result,Kind.NICK_PROVIDER,m,n,provider);
                    if(ident) add(result,Kind.IDENT_PROVIDER,i,provider);
                }
            }
        }
        return Collections.unmodifiableList(result);
    }
}
