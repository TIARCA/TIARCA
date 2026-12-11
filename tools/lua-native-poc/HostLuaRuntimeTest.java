package io.mrarm.irc.lua;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Host-JVM acceptance test for the real Lua 5.5.1 native bridge. */
public final class HostLuaRuntimeTest {
    private static final String ID = "8a1bb9fa-8100-40cc-9193-d00a45ab719a";
    private static final String OTHER = "16a6f13c-2b6d-4e0e-a16b-6f37e40be6d0";

    // Simulate the Java C6 persistence bridge between native event callbacks.
    private static final java.util.Map<String, String> automodStorage =
            new java.util.LinkedHashMap<>();
    private static boolean automodActive = false;

    private static byte[][] automodSnapshot() {
        if (!automodActive) return new byte[0][];
        byte[][] out = new byte[automodStorage.size() * 2][];
        int i = 0;
        for (java.util.Map.Entry<String, String> entry : automodStorage.entrySet()) {
            out[i++] = bytes(entry.getKey());
            out[i++] = bytes(entry.getValue());
        }
        return out;
    }

    private static String[] collect(byte[][] data) {
        check(data != null, "Expected script response");
        java.util.ArrayList<String> output = new java.util.ArrayList<>();
        output.add(decode(data[0]));
        for (int i = 1; i < data.length; i += 3) {
            String kind = decode(data[i]);
            String key = decode(data[i + 1]);
            String value = decode(data[i + 2]);
            if (automodActive && "store".equals(kind)) {
                automodStorage.put(key, value);
            } else if (automodActive && "erase".equals(kind)) {
                automodStorage.remove(key);
            } else {
                output.add(kind);
                output.add(key);
                output.add(value);
            }
        }
        return output.toArray(new String[0]);
    }

    private static void check(boolean okay, String message) {
        if (!okay) throw new AssertionError(message);
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static String decode(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }

    private static String[] event(String id, String event, String channel,
                                   String nick, String message) {
        return eventWithChannels(id, event, channel, nick, message,
                new byte[0][], new int[0], false);
    }

    private static String[] eventWithChannels(String id, String event, String channel,
            String nick, String message, byte[][] channelNames, int[] memberCounts,
            boolean truncated) {
        byte[][] data = NativeLuaRuntime.dispatch(id, event, bytes("test-server"),
                bytes(channel), bytes(nick), bytes(message), bytes("normal"), 1794400000L,
                channelNames, memberCounts, truncated,
                new byte[0][], false, false, automodSnapshot(), automodActive);
        return collect(data);
    }

    private static String[] eventAt(String id, String kind, String channel,
                                    String nick, String text, long when) {
        return eventAs(id, kind, channel, nick, text, when, "", "*");
    }

    private static String[] eventAs(String id, String kind, String channel,
                                    String nick, String text, long when,
                                    String prefix, String account) {
        byte[][] roster = "message".equals(kind) ?
                new byte[][]{bytes(nick), bytes(prefix), bytes("ident"),
                        bytes("host.example"), bytes(account)} :
                new byte[0][];
        byte[][] reply = NativeLuaRuntime.dispatch(id, kind, bytes("test-server"),
                bytes(channel), bytes(nick), bytes(text), bytes("normal"), when,
                new byte[0][], new int[0], false,
                roster, false, true, automodSnapshot(), automodActive);
        return collect(reply);
    }

    private static String[] automodOn(String server, String kind, String nick,
                                       String text, long when) {
        byte[][] roster = "message".equals(kind) ? new byte[][]{
                bytes(nick), bytes(""), bytes("ident"), bytes("host.example"), bytes("*")
        } : new byte[0][];
        return collect(NativeLuaRuntime.dispatch(OTHER, kind, bytes(server),
                bytes("#room"), bytes(nick), bytes(text), bytes("normal"), when,
                new byte[0][], new int[0], false, roster, false, true,
                automodSnapshot(), automodActive));
    }

    private static String[] twoUserMessage(String nick, String text, long when) {
        byte[][] roster = new byte[][]{
                bytes("Nick-1"), bytes(""), bytes("id1"), bytes("host1.example"), bytes("*"),
                bytes("Nick-2"), bytes(""), bytes("id2"), bytes("host2.example"), bytes("*")
        };
        return collect(NativeLuaRuntime.dispatch(OTHER, "message", bytes("test-server"),
                bytes("#room"), bytes(nick), bytes(text), bytes("normal"), when,
                new byte[0][], new int[0], false,
                roster, false, true, automodSnapshot(), automodActive));
    }


    private static String[] collectorEvent(String event, String nick, String text,
                                           String messageType, long when) {
        byte[][] roster = new byte[][]{
                bytes("Target"), bytes(""), bytes("ident"),
                bytes("host.example"), bytes("account")
        };
        return collect(NativeLuaRuntime.dispatch(ID, event, bytes("test-server"),
                bytes("#room"), bytes(nick), bytes(text), bytes(messageType), when,
                new byte[0][], new int[0], false,
                roster, false, true, automodSnapshot(), true));
    }

    private static String[] historyWithStoredSender() {
        byte[][] roster = new byte[][]{
                bytes("Target"), bytes(""), bytes("ident"),
                bytes("host.example"), bytes("account")
        };
        return collect(NativeLuaRuntime.dispatchWithIdentity(ID, "history",
                bytes("test-server"), bytes("#room"), bytes("Target"),
                bytes("Messaggio precedente"), bytes("1"), 1794404999L,
                new byte[0][], new int[0], false, roster, false, true,
                automodSnapshot(), true, new byte[][]{
                        bytes("saved-ident"), bytes("saved.host.example")
                }));
    }

    private static String[] revisionEvent(String vm, String operation, long revision,
                                          String value) {
        byte[][] storage = {bytes("count"), bytes(value)};
        return collect(NativeLuaRuntime.dispatchVersioned(vm, "command", bytes("test-server"),
                bytes("#room"), bytes("me"), bytes(operation), bytes(""), 0L,
                new byte[0][], new int[0], false, new byte[0][], false, false,
                storage, true, new byte[0][], revision));
    }

    private static void checkStorageRevisions() {
        String source = "tiarca.on('command', function(e) "
                + "if e.text == 'mutate' then tiarca.storage.set('count','99') end "
                + "if e.text == 'fail' then tiarca.storage.set('count','88'); error('rollback') end "
                + "tiarca.log(tiarca.storage.get('count')) end)";
        check("OK".equals(decode(NativeLuaRuntime.load(ID, bytes(source)))), "Revision VM loads");
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes(source)))), "Second VM loads");
        check("1".equals(revisionEvent(ID, "read", 1, "1")[3]), "Initial committed revision");
        check("1".equals(revisionEvent(ID, "read", 1, "1")[3]), "Reuse unchanged revision");
        String[] mutation = revisionEvent(ID, "mutate", 1, "1");
        check(mutation.length == 7 && "store".equals(mutation[1]) && "99".equals(mutation[6]),
                "Local mutation visible inside event");
        check("1".equals(revisionEvent(ID, "read", 1, "1")[3]),
                "Uncommitted native mutation is not reused");
        check("2".equals(revisionEvent(ID, "read", 2, "2")[3]), "New host revision replaces old");
        check("2".equals(revisionEvent(OTHER, "read", 2, "2")[3]), "Other VM receives same revision");
        check(revisionEvent(ID, "fail", 2, "2")[0].startsWith("ERROR"), "Failed callback rolls back");
        check("2".equals(revisionEvent(ID, "read", 2, "2")[3]), "Failed mutation invalidates native cache");
        NativeLuaRuntime.clear();
    }

    private static String[] v4Event(String event, String nick, String text, long time,
                                    String prefix, String account, String... mentions) {
        String host = "*".equals(account) ? "host.example" :
                "host-" + (account.isEmpty() ? nick : account) + ".example";
        return v4EventIdentity(event, nick, text, time, prefix, account, "ident", host, mentions);
    }

    private static String[] v4EventIdentity(String event, String nick, String text, long time,
                                           String prefix, String account, String ident,
                                           String host, String... mentions) {
        byte[][] roster = new byte[mentions.length * 5][];
        for (int i = 0; i < mentions.length; i++) {
            roster[5*i] = bytes(mentions[i]);
            for (int j = 1; j < 5; j++) roster[5*i+j] = bytes("");
        }
        byte[][] sender = prefix == null ? new byte[0][] :
                new byte[][]{bytes(ident), bytes(host), bytes(prefix), bytes(account)};
        return collect(NativeLuaRuntime.dispatchWithIdentity(OTHER, event,
                bytes("test-server"), bytes("#room"), bytes(nick), bytes(text), bytes("normal"), time,
                new byte[0][], new int[0], false, roster, false, true,
                automodSnapshot(), true, sender));
    }

    private static void checkV4Identity() throws Exception {
        byte[] source = Files.readAllBytes(Path.of("docs/lua-examples/automod_v4.lua"));
        check(source.length <= 131072, "V4 source quota");
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "V4 loads");
        check((NativeLuaRuntime.eventMask(OTHER) & (1 << 20)) != 0, "V4 opts in");
        automodStorage.clear();
        automodActive = true;
        long t = 1794400000L;
        check("OK".equals(v4Event("command", "me", "mod canali add #room", t, null, "")[0]),
                "Configure V4");
        String[] first = v4Event("message", "Voice", "cerco ragazza", t+1, "+", "voiceacct");
        String[] second = v4Event("message", "Voice", "cerco ragazza", t+2, "+", "voiceacct");
        check(first.length == 1 && java.util.Arrays.toString(second).contains("AutoModV4"),
                "Voice detection works without roster or query");
        check(v4Event("message", "Operator", "cerco ragazza", t+3, "@+", "opacct").length == 1 &&
                v4Event("message", "Operator", "cerco ragazza", t+4, "@+", "opacct").length == 1,
                "Higher prefixes excluded");
        String[] unknown = v4Event("message", "Unknown", "cerco ragazza", t+5, null, "");
        check(java.util.Arrays.toString(unknown).contains("UNKNOWN"), "No sender fails closed");
        String[] request = v4Event("command", "me", "mod whitelist add Voice", t+6, null, "");
        check(java.util.Arrays.toString(request).contains("u\tv4w1\tVoice"),
                "Whitelist uses single point query");
        String[] result = collect(NativeLuaRuntime.dispatch(OTHER, "identity",
                bytes("test-server"), bytes("#room"), bytes(""), bytes("u ok 1 -1 1"),
                bytes("v4w1"), t+6, new byte[0][], new int[0], false,
                new byte[][]{bytes("Voice"), bytes("+"), bytes("ident"), bytes("host.example"), bytes("voiceacct")},
                false, true, automodSnapshot(), true));
        check(java.util.Arrays.toString(result).contains("Whitelist aggiornata") &&
                automodStorage.get("v4.allow").contains("voiceacct"), "Verified result persists");
        check(v4Event("message", "Voice", "cerco ragazza", t+7, "+", "voiceacct").length == 1,
                "Whitelist applies immediately");
        // A mention must be verified and must not erase a real announcement.
        check(v4Event("message", "Ajejeje", "M99", t+10, "", "aje", "M99").length == 1 &&
                v4Event("message", "Ajejeje", "M99 ti ricordi quella ragazza della foto?",
                        t+11, "", "aje", "M99").length == 1,
                "V4 verified M99 conversation is not an announcement");
        String[][] ads = {{"m 99", "m"}, {"m-99", "m-99"}, {"cerco F35", "F35"},
                {"F35 pvt", "F35", "pvt"}, {"io F35", "F35"},
                {"F35 cerco uomo", "F35"}, {"ragazze in pvt", "pvt"},
                {"donna Roma", "Roma"}, {"M99", ""}};
        for (int i = 0; i < ads.length; i++) {
            String[] row = ads[i];
            String account = "mention-regression-" + i;
            String[] hits = row[1].isEmpty() ? new String[0] :
                    java.util.Arrays.copyOfRange(row, 1, row.length);
            String[] one = v4Event("message", "Tester"+i, row[0], t+12, "", account, hits);
            String[] two = v4Event("message", "Tester"+i, row[0], t+13, "", account, hits);
            check("OK".equals(one[0]) && java.util.Arrays.toString(two).contains("motore B"),
                    "V4 preserves announcement: "+row[0]+" "+java.util.Arrays.toString(two));
        }
        // Weak fragments cannot become a B violation merely through repetition.
        String[] weak = {"qualcuno?", "Nessuna", "Nessuna?", "F", "3", "08?", "2007",
                "io bologna", "Chat f", "ragazze per parlare?",
                "f 23 qualcuno in chat?", "Qualcuna che mi fa compagnia mentre lavoro?",
                "Ragaaa ma qualcuna simpatica che cerca compagnia c'e?",
                "Bella genteee, ci sta qualcuno intenzionato a farmi compagnia in chat?",
                "Maxto: ma infatti si altrimenti sclero con gli admin di sto canale " +
                        "non si puo chiedere alla chat se qualcuno cerca compagnia"};
        for (int i = 0; i < weak.length; i++) {
            String account = "permissive-" + i;
            for (int j = 0; j < 2; j++) {
                String[] response = v4Event("message", "Weak"+i, weak[i], t+20+j, "", account);
                check("OK".equals(response[0]) &&
                                !java.util.Arrays.toString(response).contains("motore B"),
                        "Weak message must not trigger B: "+weak[i]);
            }
        }
        check(v4Event("message", "Asia", "F", t+30, "", "asia").length == 1 &&
                v4Event("message", "Asia", "3", t+30+728, "", "asia").length == 1,
                "Unrelated numeric fragments cannot combine into an ad");
        String[] strong = {"F?", "ragazze?", "f x chat?", "donna x chattare",
                "cerco donna sposata con cui parlare", "qualcuna per conoscenza?",
                "F per compagnia va bene qualsiasi eta", "ragazze di Roma?",
                "cerco f", "f in pvt?"};
        for (int i = 0; i < strong.length; i++) {
            String account = "strong-" + i;
            String[] one = v4Event("message", "Strong"+i, strong[i], t+800, "", account);
            String[] two = v4Event("message", "Strong"+i, strong[i], t+801, "", account);
            check("OK".equals(one[0]) && java.util.Arrays.toString(two).contains("motore B"),
                    "Explicit repeated ad still detected: "+strong[i]);
        }
        String different = java.util.Arrays.toString(v4Event("message", "Local", "Chi di Bologna?",
                t+811, "", "locals"));
        check(!different.contains("motore B"), "The first generic ad does not trigger");
        different = java.util.Arrays.toString(v4Event("message", "Local", "Chi di Verona?",
                t+820, "", "locals"));
        check(!different.contains("motore B"), "Different cities do not accumulate");
        v4Event("message", "Numeric", "07-09", t+830, "", "numerics");
        check(java.util.Arrays.toString(v4Event("message", "Numeric", "07/09",
                t+850, "", "numerics")).contains("RAPID_NUMERIC"), "Numeric separators are equivalent");
        v4Event("command", "me", "mod modo live", t+860, null, "");
        for (int i = 0; i < 4; i++) {
            String response = java.util.Arrays.toString(v4Event("message", "Rapid", "F?",
                    t+861+30*i, "", "rapid-account"));
            if (i > 0) check(response.contains("RAPID_SINGLE") && response.contains("infrazione "+i),
                    "Each quick duplicate advances at the inclusive limit: "+response);
            else check(!response.contains("motore B"), "Initial rapid ad does not trigger");
        }
        v4Event("command", "me", "mod modo monitor", t+952, null, "");
        v4Event("message", "Slow", "F?", t+953, "", "slow-account");
        check(!java.util.Arrays.toString(v4Event("message", "Slow", "F?", t+984,
                "", "slow-account")).contains("motore B"), "31 seconds uses the normal generic threshold");
        check(java.util.Arrays.toString(v4Event("message", "Slow", "F?", t+1015,
                "", "slow-account")).contains("threshold 3 count 3"), "Generic ad triggers at the third copy");
        String generic = "qualcuno vuole fare due chiacchiere";
        for (int i = 0; i < 2; i++)
            check(v4Event("message", "Repeat", generic, t+810+i, "", "repeat").length == 1,
                    "Ordinary chat not immediately sanctioned");
        check(java.util.Arrays.toString(v4Event("message", "Repeat", generic,
                        t+812, "", "repeat")).contains("motore A"),
                "Repeated ordinary chat remains subject to Engine A");
        check(v4Event("message", "Greeting", "M99: felice pomeriggio a te",
                t+14, "", "greetacct", "M99").length == 1 &&
                v4Event("message", "Greeting", "Sarah felice pomeriggio a te",
                t+15, "", "greetacct", "Sarah").length == 1 &&
                v4Event("message", "Greeting", "Gianna felice pomeriggio a te",
                t+16, "", "greetacct", "Gianna").length == 1,
                "V4 personalized greetings remain ignored");
        // Journal regression (2026-12-02): same greeting, three different recipients,
        // 226 and 396 seconds apart, without relying on mention extraction.
        String[] reciprocal = {"_Francadel58 buon pomeriggio anche a te",
                "Barbarq buon pomeriggio anche a te",
                "Diversamentegiovane buon pomeriggio anche a te"};
        int[] offsets = {0, 226, 622};
        for (int i = 0; i < reciprocal.length; i++) {
            String[] response = v4Event("message", "Capellidoro", reciprocal[i],
                    t+1100+offsets[i], "", "greeting-journal");
            check(response.length == 1 && "OK".equals(response[0]),
                    "Journal reciprocal greeting ignored: " + java.util.Arrays.toString(response));
        }
        String[] wishes = {"buon pomeriggio anche a te", "buonasera anche a voi",
                "Marco buon pomeriggio a te", "buon pranzo a tutti",
                "ciao Marco come stai?", "buonanotte carissima", "a domani",
                "grazie mille buon pomeriggio", "M99 buon pomeriggio a chi modera",
                "Buona serata anche a te 😊"};
        for (int i = 0; i < wishes.length; i++) {
            for (int j = 0; j < 5; j++) {
                String[] response = v4Event("message", "Wish"+i, wishes[i],
                        t+1800+j*65, "", "wish-"+i, "M99");
                check(response.length == 1 && "OK".equals(response[0]),
                        "Repeated whole greeting ignored: " + wishes[i] + " " + java.util.Arrays.toString(response));
            }
        }
        // Journal regression (2026-12-07): English greetings addressed to different nicks.
        String[] english = {"Principessaribelle hello my friend",
                "Napoletana95__ hello my friend", "Wolffe hello my friend"};
        int[] englishOffsets = {0, 193, 280};
        for (int i = 0; i < english.length; i++) {
            String[] response = v4Event("message", "Capellidoro", english[i],
                    t+2200+englishOffsets[i], "", "greeting-journal-en");
            check(response.length == 1 && "OK".equals(response[0]),
                    "Journal English greeting ignored: " + java.util.Arrays.toString(response));
        }
        String[] french = {"Marco bonjour mon ami", "Bonne journée, Gianna !",
                "BONNE SOIRÉE À TOUS", "À bientôt 👋"};
        for (int i = 0; i < french.length; i++) {
            for (int j = 0; j < 3; j++) {
                String[] response = v4Event("message", "French"+i, french[i],
                        t+2500+j*65, "", "greeting-fr-"+i);
                check(response.length == 1 && "OK".equals(response[0]),
                        "Repeated French greeting ignored: " + french[i] + " " + java.util.Arrays.toString(response));
            }
        }
        String[] disguised = {"ciao Marco cerco donne in privato",
                "hello my friend, cerco donne in privato", "bonjour mon ami, cerco donne in privato"};
        for (int i = 0; i < disguised.length; i++) {
            long at = t+2700+i*20;
            String nick = "GreetingAd"+i;
            String account = "greeting-ad-"+i;
            v4Event("message", nick, disguised[i], at, "", account, "Marco");
            check(java.util.Arrays.toString(v4Event("message", nick, disguised[i],
                    at+10, "", account, "Marco")).contains("motore B"),
                    "A greeting prefix does not exempt an explicit announcement: " + disguised[i]);
        }
        NativeLuaRuntime.unload(OTHER);
        automodStorage.clear();
        automodActive = false;
    }

    private static void checkV4RefinementsAndGraph() throws Exception {
        byte[] source = Files.readAllBytes(Path.of("docs/lua-examples/automod_v4.lua"));
        check(source.length <= 131072, "Refined V4 fits source quota");
        // Exercise the new boundary with the real V4 source plus a valid Lua comment.
        byte[] padded = bytes(new String(source, java.nio.charset.StandardCharsets.UTF_8)
                + "\n--" + "x".repeat(131072 - source.length - 3));
        check(padded.length == 131072, "Exact 128 KiB UTF-8 test fixture");
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, padded))),
                "Native runtime accepts V4 at exactly 128 KiB");
        NativeLuaRuntime.unload(OTHER);
        check(!"OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes("--" + "x".repeat(131071))))),
                "Native runtime rejects 128 KiB plus one byte");
        automodStorage.clear();
        automodActive = true;
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Refined V4 loads");
        long t = 1794401000L;
        v4Event("command", "me", "mod canali add #room", t, null, "");
        v4Event("message", "Contact", "\u00a0F per privato?", t+1, "", "contact");
        check(java.util.Arrays.toString(v4Event("message", "Contact", "F per privatoo?",
                t+17, "", "contact")).contains("RAPID_CONTACT"), "Unicode and trailing letters");
        check(java.util.Arrays.toString(v4Event("message", "Contact", "una tipa per pvt?",
                t+29, "", "contact")).contains("motore B"), "Equivalent contact phrases share group");
        v4Event("message", "Geo", "Ragazzi pugliesi ci siete", t+40, "", "geo");
        check(java.util.Arrays.toString(v4Event("message", "Geo", "Ragazzi dalla Pugliaaa?",
                t+61, "", "geo")).contains("RAPID_GEO"), "Demonym and geographic alias");
        for (int i=0; i<3; i++) {
            check(v4Event("message", "Hello", "Ciao ragazzi pugliesi", t+70+i, "", "hello").length==1,
                    "Geographic greeting remains ignored");
            check(v4Event("message", "Hmm", "mmm", t+70+i, "", "hmm").length==1,
                    "Short hesitation not transformed to gender code");
        }
        v4Event("message", "Code", "Io m06 cerco ragazza coetanea che vuole parlare",
                t+80, "", "code");
        check(java.util.Arrays.toString(v4Event("message", "Code",
                "Io m06 cerco ragazza coetanea che vuole parlare", t+81, "", "code"))
                .contains("MCODE"), "Explicit code is not swallowed by CHAT");
        String repeated = "forza sveglia che mi fate venire sonno";
        v4Event("message", "Repeat", repeated, t+100, "", "repeat");
        v4Event("message", "Repeat", "qui oggi piove davvero tanto", t+110, "", "repeat");
        v4Event("message", "Repeat", repeated, t+120, "", "repeat");
        v4Event("message", "Repeat", "io sto guardando la televisione", t+125, "", "repeat");
        check(java.util.Arrays.toString(v4Event("message", "Repeat", repeated,
                t+130, "", "repeat")).contains("RAPID_SIMILAR"), "Nonconsecutive exact burst");
        // A--B same account, B--C same host, C--D same meaningful ident/domain.
        v4EventIdentity("message", "First", "F per privato?", t+200, "", "alpha",
                "ident-one", "simosnap-aaa.vodafone.it");
        v4EventIdentity("message", "Second", "ciao", t+201, "", "alpha",
                "ident-two", "simosnap-bbb.vodafone.it");
        v4EventIdentity("message", "Third", "ciao", t+202, "", "beta",
                "ident-three", "simosnap-bbb.vodafone.it");
        String graph = java.util.Arrays.toString(v4EventIdentity("message", "Fourth",
                "F per pvt?", t+203, "", "gamma", "ident-three", "simosnap-ccc.vodafone.it"));
        check(graph.contains("RAPID_CONTACT") && graph.contains("aliases ") &&
                graph.contains("First") && graph.contains("Third"), "Transitive cross-account graph: " + graph);
        v4Event("command", "me", "mod modo live", t+204, null, "");
        String warning = java.util.Arrays.toString(v4EventIdentity("message", "Fourth",
                "F per privato?", t+205, "", "gamma", "ident-three", "simosnap-ccc.vodafone.it"));
        check(warning.contains("infrazione 1 (avviso)"), "Monitor did not advance escalation");
        NativeLuaRuntime.unload(OTHER);
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Graph VM reload");
        v4EventIdentity("message", "Fifth", "F per privato?", t+210, "", "delta",
                "ident-three", "simosnap-ddd.vodafone.it");
        String mute = java.util.Arrays.toString(v4EventIdentity("message", "Fifth",
                "F per pvt?", t+211, "", "delta", "ident-three", "simosnap-ddd.vodafone.it"));
        check(mute.contains("infrazione 2 (tmute)") && mute.contains("Fourth"),
                "Escalation and observed aliases survive restart: " + mute);
        v4EventIdentity("message", "Fifth", "F per privato?", t+220, "", "epsilon",
                "other-ident", "simosnap-eee.telecomitalia.it");
        String independent = java.util.Arrays.toString(v4EventIdentity("message", "Fifth",
                "F per pvt?", t+221, "", "epsilon", "other-ident", "simosnap-eee.telecomitalia.it"));
        check(independent.contains("infrazione 1 (avviso)"),
                "Same nickname with different domain does not inherit sanctions: " + independent);
        NativeLuaRuntime.unload(OTHER);
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Nick/ident graph VM reload");
        v4EventIdentity("message", "Fifth", "F per privato?", t+230, "", "",
                "other-ident", "simosnap-4h6.a2s.150.93.ip");
        String crossHost = java.util.Arrays.toString(v4EventIdentity("message", "Fifth",
                "F per pvt?", t+231, "", "", "other-ident", "simosnap-4h6.a2s.150.93.ip"));
        check(crossHost.contains("infrazione 2 (tmute)"),
                "Same meaningful nick/ident retains escalation across hosts and restart: " + crossHost);
        v4EventIdentity("message", "Guest5677", "F per privato?", t+240, "", "",
                "guest-session-ident", "simosnap-aaa.bbb.151.94.ip");
        String guest = java.util.Arrays.toString(v4EventIdentity("message", "Guest5677",
                "F per pvt?", t+241, "", "", "guest-session-ident", "simosnap-aaa.bbb.151.94.ip"));
        check(guest.contains("infrazione 1 (avviso)"), "Generic nickname is moderated: " + guest);
        String guestNext = java.util.Arrays.toString(v4EventIdentity("message", "Guest5677",
                "F per privato?", t+242, "", "", "guest-session-ident", "simosnap-aaa.bbb.151.94.ip"));
        check(guestNext.contains("infrazione 2 (tmute)"), "Generic nickname escalates: " + guestNext);
        v4EventIdentity("message", "Guest5677", "F per privato?", t+250, "", "",
                "guest-session-ident", "simosnap-ccc.ddd.152.95.ip");
        String guestNewHost = java.util.Arrays.toString(v4EventIdentity("message", "Guest5677",
                "F per pvt?", t+251, "", "", "guest-session-ident", "simosnap-ccc.ddd.152.95.ip"));
        check(guestNewHost.contains("infrazione 1 (avviso)"),
                "Generic nickname/ident does not link different masked IPs: " + guestNewHost);
        NativeLuaRuntime.unload(OTHER);
        automodStorage.clear();
        automodActive = false;
    }

    private static void checkV4ReformulatedAdsAndCredit() throws Exception {
        byte[] source = Files.readAllBytes(Path.of("docs/lua-examples/automod_v4.lua"));
        check(source.length <= 131072, "Reformulated ads fit source quota");
        automodStorage.clear();
        automodActive = true;
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Reformulated V4 loads");
        long t = 1794415000L;
        v4Event("command", "me", "mod canali add #room", t, null, "");
        v4Event("message", "Age", "Una ragazza della mia età?", t+1, "", "age");
        check(!java.util.Arrays.toString(v4Event("message", "Age",
                "Esiste una ragazza della mia età?", t+62, "", "age")).contains("motore B"),
                "Age variants still require three ordinary occurrences");
        check(java.util.Arrays.toString(v4Event("message", "Age",
                "Nessuna ragazza della mia età x favore?", t+123, "", "age")).contains("rule AGE"),
                "Equivalent age announcements share group");
        for (String msg : new String[]{"Una ragazza di 18?", "Esiste una ragazza di 19?",
                "Una ragazza della mia età?", "Una ragazza di 20?"}) {
            t += 61;
            check(!java.util.Arrays.toString(v4Event("message", "SeparateAge", msg,
                    t+200, "", "separateage")).contains("motore B"),
                    "Different explicit ages and relative age remain separate");
        }
        v4Event("message", "Numeric", "m011/010? di Bari", t+501, "", "numeric");
        v4Event("message", "Numeric", "m010:011 di Bari?", t+562, "", "numeric");
        check(java.util.Arrays.toString(v4Event("message", "Numeric",
                "m010/011 di bariiii?", t+623, "", "numeric")).contains("rule MCODE"),
                "Reordered numeric codes and normalized locality share group");
        int k=0;
        for (String msg : new String[]{"m010/011 di Bari?", "m010 di Bari?",
                "m010/011 di Roma?", "f010/011 di Bari?"}) {
            check(!java.util.Arrays.toString(v4Event("message", "SeparateCode", msg,
                    t+700+61*k++, "", "separatecode")).contains("motore B"),
                    "Different codes, gender and locality stay separate");
        }
        // A non-repeated ordinary message must not become an age announcement.
        for (int i=0;i<3;i++) {
            check(!java.util.Arrays.toString(v4Event("message", "Narrative",
                    "Ieri ho conosciuto una ragazza della mia età", t+1000+i*61,
                    "", "narrative")).contains("motore B"), "Narrative is not a new age ad");
        }
        String[] conversation={"oggi ho fatto una passeggiata", "il treno parte domani mattina",
                "preferisco leggere romanzi storici", "abbiamo cucinato un risotto",
                "la pioggia batte forte"};
        for (int i=0;i<conversation.length;i++) {
            v4Event("message", "Credited", conversation[i], t+1500+i*61, "", "credited");
            if (i<4) v4Event("message", "Four", conversation[i], t+1500+i*61, "", "four");
            v4Event("message", "SimilarFive", i==0 ? "la pioggia batte molto forte" : conversation[i],
                    t+1500+i*61, "", "similarfive");
        }
        for (int i=0;i<6;i++) {
            long at=t+1805+i*61;
            boolean hit=java.util.Arrays.toString(v4Event("message", "Credited", "cerco ragazza",
                    at, "", "credited")).contains("motore B");
            check(hit==(i==5), "Five distinct normal references grant exactly one additional credit");
            if (i<5) {
                for (String name : new String[]{"Four","SimilarFive"}) {
                    boolean other=java.util.Arrays.toString(v4Event("message", name, "cerco ragazza",
                            at, "", name.toLowerCase(java.util.Locale.ROOT))).contains("motore B");
                    check(other==(i==4), "Four or non-distinct references do not earn bonus: "+name);
                }
            }
        }
        // Inactivity clears the watchdog and its one-bit bonus.
        for (int i=0;i<3;i++) {
            boolean hit=java.util.Arrays.toString(v4Event("message", "Credited", "cerco ragazza",
                    t+3200+i*61, "", "credited")).contains("motore B");
            check(hit==(i==2), "Watchdog bonus expires after inactivity");
        }
        NativeLuaRuntime.unload(OTHER);
        automodStorage.clear();
        automodActive = false;
    }

    private static void checkV4EngineC() throws Exception {
        byte[] source = Files.readAllBytes(Path.of("docs/lua-examples/automod_v4.lua"));
        check(source.length <= 131072, "Engine C fits source quota");
        automodStorage.clear();
        automodActive = true;
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Engine C loads");
        long t = 1794418000L;
        v4Event("command", "me", "mod canali add #room", t, null, "");
        v4Event("command", "me", "mod modo live", t, null, "");
        v4Event("command", "me", "mod motore b off", t, null, "");
        v4Event("message", "Tipetta", "Ragazzi?", t+1, "", "alias-c");
        v4Event("message", "Giorgia", "Ragazzi liceali?", t+80, "", "alias-c");
        v4Event("message", "Giorgia", "Marco buon pomeriggio anche a te", t+90, "", "alias-c");
        String report = java.util.Arrays.toString(v4Event("message", "Adriana",
                "Giovani?", t+160, "", "alias-c"));
        check(report.contains("infrazione 0 (monitor) motore C rule C_YOUNG_FAST"),
                "C detects different forms across aliases despite A/B live");
        for (String key : automodStorage.keySet()) {
            check(!key.startsWith("v4.s") && !key.startsWith("v4.g"),
                    "C does not write escalation or persistent identity links");
        }
        v4Event("message", "Conversational", "Ragazzi?", t+200, "", "chat-c");
        v4Event("message", "Conversational", "Oggi ho cucinato un risotto", t+240, "", "chat-c");
        v4Event("message", "Conversational", "Ragazzi liceali?", t+270, "", "chat-c");
        check(!java.util.Arrays.toString(v4Event("message", "Conversational",
                "Giovani?", t+300, "", "chat-c")).contains("motore C"),
                "C vetoes plausible conversation");
        v4Event("message", "SlowC", "Ragazzi?", t+310, "", "slow-c");
        v4Event("message", "SlowC", "Ragazzi liceali?", t+1000, "", "slow-c");
        check(java.util.Arrays.toString(v4Event("message", "SlowC",
                "Giovani?", t+1800, "", "slow-c")).contains("C_YOUNG_HOUR"),
                "C retains slow reformulations outside the ordinary watchdog");
        v4Event("command", "me", "mod motore a off", t+1801, null, "");
        v4Event("message", "OnlyC", "Ragazze?", t+1802, "", "only-c");
        v4Event("message", "OnlyC", "F??", t+1850, "", "only-c");
        check(java.util.Arrays.toString(v4Event("message", "OnlyC", "Donne?",
                t+1900, "", "only-c")).contains("motore C"), "C independent of A/B");
        v4Event("command", "me", "mod motore b on", t+1901, null, "");
        v4Event("message", "BActive", "cerco ragazza", t+1910, "", "b-active");
        check(java.util.Arrays.toString(v4Event("message", "BActive", "cerco ragazza",
                t+1920, "", "b-active")).contains("(avviso) motore B"), "B live still works");
        v4Event("command", "me", "mod motore c off", t+1930, null, "");
        NativeLuaRuntime.unload(OTHER);
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Reload C configuration");
        check(java.util.Arrays.toString(v4Event("command", "me", "mod stato", t+1940,
                null, "")).contains("Motore C: OFF"), "C off persists after reload");
        v4Event("command", "me", "mod motore b off", t+1941, null, "");
        v4Event("message", "OffC", "Ragazzi?", t+1942, "", "off-c");
        v4Event("message", "OffC", "Ragazzi liceali?", t+1990, "", "off-c");
        check(!java.util.Arrays.toString(v4Event("message", "OffC", "Giovani?",
                t+2040, "", "off-c")).contains("motore C"), "C disabled");
        NativeLuaRuntime.unload(OTHER);
        automodStorage.clear();
        automodActive = false;
    }

    private static void checkV4SlowEngines() throws Exception {
        byte[] source = Files.readAllBytes(Path.of("docs/lua-examples/automod_v4.lua"));
        automodStorage.clear();
        automodActive = true;
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Slow engines load");
        long t = 1794500000L;
        v4Event("command", "me", "mod canali add #room", t-21602, null, "");
        v4Event("command", "me", "mod modo live", t-21602, null, "");
        v4Event("command", "me", "mod motore a off", t-21602, null, "");
        v4Event("command", "me", "mod motore b1 off", t-21602, null, "");
        v4Event("message", "Warmup", "ciao", t-21601, "", "warmup");
        v4Event("message", "Slow", "Teramo?", t+1, "", "slow-b2");
        v4Event("message", "Slow", "Teramana?", t+1201, "", "slow-b2");
        String report = java.util.Arrays.toString(v4Event("message", "Slow",
                "Qualcuna di Teramo?", t+2401, "", "slow-b2"));
        check(report.contains("infrazione 0 (monitor) motore B2 rule B2_HOUR"), "B2 slow geographic equivalents");
        v4Event("message", "Social", "Oggi ho cucinato un risotto", t+2500, "", "social-b2");
        for (int i=0;i<3;i++) {
            check(!java.util.Arrays.toString(v4Event("message", "Social", "Bologna?",
                    t+2510+i*600, "", "social-b2")).contains("motore B2"), "B2 conversation veto");
        }
        for (int i=0;i<4;i++) {
            report=java.util.Arrays.toString(v4Event("message", "Generic", "Qualcuna del Veneto",
                    t+3800+i*1200, "", "generic-c"));
        }
        check(report.contains("infrazione 0 (monitor) motore C rule C_EXACT_SIX"), "C generic exact slow repetition");
        for (int i=0;i<4;i++) {
            check(!java.util.Arrays.toString(v4Event("message", "Greeting", "Buona domenica",
                    t+7500+i*600, "", "greet-c")).contains("motore C"), "C excludes social greeting");
        }
        for (String key : automodStorage.keySet()) {
            check(!key.startsWith("v4.s") && !key.startsWith("v4.g"), "Monitor engines cannot write sanctions");
        }
        v4Event("command", "me", "mod motore b2 off", t+9500, null, "");
        NativeLuaRuntime.unload(OTHER);
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "B2 config reloads");
        check(java.util.Arrays.toString(v4Event("command", "me", "mod stato", t+9501, null, "")).contains("Motore B2: OFF"), "B2 off persists");
        NativeLuaRuntime.unload(OTHER);
        automodStorage.clear();
        automodActive = false;
    }

    private static void checkV4SlowEnginesLive() throws Exception {
        byte[] source = Files.readAllBytes(Path.of("docs/lua-examples/automod_v4.lua"));
        automodStorage.clear();
        automodActive = true;
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Slow live engines load");
        long t = 1794500000L;
        v4Event("command", "me", "mod canali add #room", t, null, "");
        v4Event("command", "me", "mod motore a off", t, null, "");
        v4Event("command", "me", "mod motore b1 off", t, null, "");
        v4Event("command", "me", "mod motore b2 live", t, null, "");
        v4Event("command", "me", "mod motore c live", t, null, "");
        b2Message("Observe", "Bologna?", t+1, "observer");
        b2Message("Observe", "Bologna?", t+301, "observer");
        check(b2Message("Observe", "Bologna?", t+601, "observer")
                .contains("infrazione 0 (monitor) motore B2"), "Global monitor blocks B2 live");

        v4Event("command", "me", "mod modo live", t+602, null, "");
        NativeLuaRuntime.unload(OTHER);
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Reload slow live settings");
        String status = java.util.Arrays.toString(v4Event("command", "me", "mod stato", t+603, null, ""));
        check(status.contains("Motore B2: LIVE") && status.contains("Motore C: LIVE"),
                "Both live modes persist after reload");

        b2Message("Slow", "Bologna?", t+610, "slow");
        b2Message("Slow", "Bologna?", t+1210, "slow");
        String b2 = b2Message("Slow", "Bologna?", t+1810, "slow");
        check(b2.contains("infrazione 1 (avviso) motore B2"), "B2 requests a private warning");
        String overlap = b2Message("Slow", "Bologna?", t+2410, "slow");
        check(overlap.contains("infrazione 2 (tmute) motore B2") && !overlap.contains("motore C"),
                "Overlapping B2 and C yield one decision");

        v4Event("command", "me", "mod motore b2 off", t+2420, null, "");
        String c = b2Message("Slow", "Bologna?", t+3010, "slow");
        check(c.contains("infrazione 3 (tmute) motore C"), "C continues the shared escalation");

        v4Event("command", "me", "mod motore b2 live", t+3020, null, "");
        v4Event("command", "me", "mod motore b1 on", t+3020, null, "");
        b2Message("Fast", "Donna in privato?", t+3030, "fast");
        b2Message("Fast", "Donna in privato?", t+3330, "fast");
        String fast = b2Message("Fast", "Donna in privato?", t+3630, "fast");
        check(fast.contains("infrazione 1 (avviso) motore B rule") && !fast.contains("motore B2"),
                "B1 keeps priority when B1 and B2 overlap");
        NativeLuaRuntime.unload(OTHER);
        automodStorage.clear();
        automodActive = false;
    }

    private static String b2Message(String nick, String message, long t, String account) {
        String[] result = v4Event("message", nick, message, t, "", account);
        check("OK".equals(result[0]), "B2 callback: " + java.util.Arrays.toString(result));
        return java.util.Arrays.toString(result);
    }

    private static void checkV4B2Graduated() throws Exception {
        byte[] source = Files.readAllBytes(Path.of("docs/lua-examples/automod_v4.lua"));
        check(source.length <= 131072, "B2 graduated fits source quota");
        automodStorage.clear();
        automodActive = true;
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Graduated B2 loads");
        long t = 1794600000L;
        v4Event("command", "me", "mod canali add #room", t, null, "");
        v4Event("command", "me", "mod modo live", t, null, "");
        v4Event("command", "me", "mod motore a off", t, null, "");
        v4Event("command", "me", "mod motore b1 off", t, null, "");
        for (int i=0;i<3;i++) {
            String r=b2Message("Early", "Donna in privato?", t+10+i*300, "early");
            check(r.contains("motore B2") == (i==2), "No B2 startup embargo");
            if (i==2) check(r.contains("threshold 3 count 3"), "No hypothetical conversation penalty");
        }
        b2Message("Reconnect", "Donna in privato?", t+3610, "reconnect");
        b2Message("Reconnect", "Donna in privato?", t+3910, "reconnect");
        v4Event("disconnected", "me", "", t+4000, null, "");
        String reconnected=b2Message("Reconnect", "Donna in privato?", t+4210, "reconnect");
        check(reconnected.contains("motore B2 rule B2_HOUR") &&
                reconnected.contains("threshold 3 count 3"), "Reconnect preserves B2 observations");
        long u=t+21610;
        b2Message("Social", "Oggi ho cucinato un risotto", u, "social");
        for (int i=0;i<3;i++) {
            check(!b2Message("Social", "Donna in privato?", u+10+i*300, "social").contains("motore B2"),
                    "One ordinary message requires four ads");
        }
        v4Event("command", "me", "mod motore c off", u+700, null, "");
        String report=b2Message("SocialAlias", "Donna in privato?", u+910, "social");
        check(report.contains("motore B2 rule B2_HOUR") && report.contains("threshold 4 count 4"),
                "C off and nickname change preserve graduated B2 conversation");
        long v=u+1000;
        // With two conversational messages, concentration 75% also requires six ads.
        v4Event("command", "me", "mod motore c monitor", v, null, "");
        b2Message("Talker", "Oggi ho cucinato un risotto", v+1, "talker");
        b2Message("Talker", "Il mio cane dorme sempre", v+2, "talker");
        for (int i=0;i<6;i++) {
            String r=b2Message("Talker", "Donna in privato?", v+10+i*300, "talker");
            check(r.contains("motore B2") == (i==5), "Two distinct ordinary messages and 75 percent");
            if (i==5) check(r.contains("threshold 5 count 6"), "Graduated threshold is five");
        }
        long w=v+1600;
        b2Message("Older", "Oggi ho cucinato un risotto", w, "older");
        v4Event("command", "me", "mod motore c off", w+1, null, "");
        for (int i=0;i<4;i++) {
            String r=b2Message("Older", "Donna in privato?", w+3610+i*300, "older");
            check(r.contains("motore B2") == (i==3), "Conversation one to six hours ago adds one");
        }
        long x=w+4600;
        b2Message("ChatAd", "Chi fa 2 chiacchere??", x, "chat-ad");
        b2Message("ChatAd", "Chi per chattare?", x+300, "chat-ad");
        report=b2Message("ChatAd", "Chi vuole fare una chiacchierata?", x+600, "chat-ad");
        check(report.contains("motore B2 rule B2_HOUR") && report.contains("threshold 3 count 3"),
                "B2 reformulations do not become conversation");
        for (String key : automodStorage.keySet()) {
            check(!key.startsWith("v4.s") && !key.startsWith("v4.g"), "Graduated B2 cannot persist sanctions");
        }
        NativeLuaRuntime.unload(OTHER);
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Reload graduated B2");
        for (int i=0;i<3;i++) {
            String r=b2Message("Reloaded", "Donna in privato?", x+1000+i*300, "reloaded");
            check(r.contains("motore B2") == (i==2), "Reload has no startup embargo");
            if (i==2) check(r.contains("threshold 3 count 3"), "Reload does not assume conversation");
        }
        NativeLuaRuntime.unload(OTHER);
        automodStorage.clear();
        automodActive = false;
    }

    private static void checkV4MicroAnnouncements() throws Exception {
        byte[] source = Files.readAllBytes(Path.of("docs/lua-examples/automod_v4.lua"));
        check(source.length <= 131072, "Microannouncements fit source quota");
        automodStorage.clear();
        automodActive = true;
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Microannouncements load");
        long t = 1794410000L;
        v4Event("command", "me", "mod canali add #room", t, null, "");
        String[] greetings = {"Ciao ragazzi pugliesi", "Ciao da Bologna", "Buongiorno a tutti da Roma"};
        for (int i = 0; i < greetings.length; i++) {
            for (int j = 0; j < 4; j++)
                check(v4Event("message", "Greeting"+i, greetings[i], t+j*65, "", "greeting-"+i).length==1,
                        "Whole geographic greeting ignored: "+greetings[i]);
        }
        String ad = "Ciao a tutti. Una tipa zona Venezia Treviso che venga a cena? Offro io. La solita mi ha appena tirato pacco. No sex";
        v4Event("message", "Long", ad, t+210, "", "long");
        check(!java.util.Arrays.toString(v4Event("message", "Long", ad, t+289, "", "long")).contains("motore B"),
                "Ordinary explicit ad needs three occurrences by default");
        check(java.util.Arrays.toString(v4Event("message", "Long", ad, t+370, "", "long")).contains("rule GEO"),
                "A greeting prefix must not hide a long ad");
        v4Event("message", "Talk", "Due chiacchiere", t+380, "", "talk");
        String fast = java.util.Arrays.toString(v4Event("message", "Talk", "2 chiacchiere?", t+390, "", "talk"));
        check(!fast.contains("motore B"), "No rapid aggravation for new forms");
        check(java.util.Arrays.toString(v4Event("message", "Talk", "Una chiacchierata?", t+445, "", "talk")).contains("rule MICRO"),
                "Equivalent whole requests share the generic conversation group");
        v4Event("message", "Company", "Compagnia?", t+400, "", "company");
        check(!java.util.Arrays.toString(v4Event("message", "Company", "Compagnia?", t+470, "", "company")).contains("motore B"),
                "Ambiguous generic request needs three occurrences");
        check(java.util.Arrays.toString(v4Event("message", "Company", "Amicizia?", t+535, "", "company")).contains("threshold 3"),
                "Three ambiguous equivalent requests are detected");
        v4Event("message", "Mixed", "Qualcuna per compagnia?", t+550, "", "mixed");
        check(!java.util.Arrays.toString(v4Event("message", "Mixed", "Compagnia?", t+620, "", "mixed")).contains("motore B"),
                "Explicit micro request cannot bypass the ordinary minimum");
        check(java.util.Arrays.toString(v4Event("message", "Mixed", "Compagnia?", t+690, "", "mixed")).contains("threshold 3"),
                "Three equivalent micro requests trigger");
        v4EventIdentity("message", "FirstAlias", "Ragazzi?", t+640, "", "", "distinct-first", "simosnap-abc.def.150.93.ip");
        v4EventIdentity("message", "SecondAlias", "Ragazzi liceali?", t+675, "", "", "distinct-second", "simosnap-abc.def.150.93.ip");
        check(java.util.Arrays.toString(v4EventIdentity("message", "ThirdAlias", "Giovani?", t+710, "", "", "distinct-third",
                "simosnap-abc.def.150.93.ip")).contains("threshold 3"),
                "Exact host shares new ad groups across different nicknames and idents");
        for (int j=0; j<3; j++) {
            check(!java.util.Arrays.toString(v4Event("message", "Island", "Sardegna", t+730+j*65, "", "island")).contains("motore B"),
                    "Bare locality needs four occurrences");
            check(!java.util.Arrays.toString(v4Event("message", "Mention", "Compagnia?", t+730+j*65, "", "mention", "Compagnia")).contains("motore B"),
                    "Verified nickname mention is excluded from new rules");
        }
        check(java.util.Arrays.toString(v4Event("message", "Island", "Sardegna", t+930, "", "island")).contains("threshold 4"),
                "Fourth bare locality is detected");
        v4Event("message", "Conversation", "oggi ho visto un film bellissimo", t+950, "", "conversation");
        for (int j=0; j<4; j++) {
            check(!java.util.Arrays.toString(v4Event("message", "Conversation", "Due chiacchiere", t+960+j*65,
                    "", "conversation")).contains("motore B"), "Conversation blocks new categories");
            check(!java.util.Arrays.toString(v4Event("message", "MentionTalk", "Kastalia91 ti vanno due chiacchiere?",
                    t+960+j*65, "", "mentiontalk", "Kastalia91")).contains("rule MICRO"), "Directed chat is not a microannouncement");
        }
        check(java.util.Arrays.toString(v4Event("command", "me", "mod stato", t+1200, null, "")).contains("occorrenze 3"),
                "Default ordinary minimum is visible");
        v4Event("command", "me", "mod parametro occorrenze 2", t+1201, null, "");
        NativeLuaRuntime.unload(OTHER);
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Occurrence setting reload");
        check(java.util.Arrays.toString(v4Event("command", "me", "mod stato", t+1202, null, "")).contains("occorrenze 2"),
                "Custom ordinary minimum persists");
        v4Event("message", "Legacy", "cerco ragazza", t+1203, "", "legacy");
        check(java.util.Arrays.toString(v4Event("message", "Legacy", "cerco ragazza", t+1270, "", "legacy")).contains("threshold 2"),
                "Two restores previous ordinary threshold");
        v4Event("command", "me", "mod parametro occorrenze 7", t+1271, null, "");
        check(java.util.Arrays.toString(v4Event("command", "me", "mod stato", t+1272, null, "")).contains("occorrenze 2"),
                "Invalid occurrence setting rejected");
        v4Event("command", "me", "mod parametro occorrenze 3", t+1273, null, "");
        v4Event("command", "me", "mod modo live", t+1250, null, "");
        String host = "simosnap-xyz.uvw.151.94.ip";
        v4EventIdentity("message", "OldAlias", "F per pvt?", t+1260, "", "", "distinct-old", host);
        check(java.util.Arrays.toString(v4EventIdentity("message", "OldAlias", "F per pvt?", t+1261, "", "", "distinct-old", host)).contains("infrazione 1 (avviso)"),
                "First exact-host infraction");
        NativeLuaRuntime.unload(OTHER);
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Exact-host graph reload");
        long later = t+1261+86300;
        v4EventIdentity("message", "NewAlias", "F per pvt?", later, "", "", "distinct-new", host);
        check(java.util.Arrays.toString(v4EventIdentity("message", "NewAlias", "F per pvt?", later+1, "", "", "distinct-new", host)).contains("infrazione 2 (tmute)"),
                "Exact host restores escalation within 24 hours across VM reload");
        later += 86402;
        v4EventIdentity("message", "ExpiredAlias", "F per pvt?", later, "", "", "distinct-expired", host);
        check(java.util.Arrays.toString(v4EventIdentity("message", "ExpiredAlias", "F per pvt?", later+1, "", "", "distinct-expired", host)).contains("infrazione 1 (avviso)"),
                "Exact-host escalation expires after 24 hours");
        NativeLuaRuntime.unload(OTHER);
        automodStorage.clear();
        automodActive = false;
    }

    private static int v4Shard(String id) {
        int n = 0;
        for (byte b : bytes(id)) n = (n * 33 + (b & 255)) % 20;
        return n;
    }

    private static String v4ShardKey(int n) {
        return String.format(java.util.Locale.ROOT, "v4.s%02d", n);
    }

    private static void checkV4BalancedLinks() throws Exception {
        byte[] source = Files.readAllBytes(Path.of("docs/lua-examples/automod_v4.lua"));
        automodStorage.clear();
        automodActive = true;
        long t = 1794401000L;
        // Fill the former fixed-hash bucket almost to capacity with distinct
        // full signatures. Preserve each one, including signatures on other networks.
        java.util.Set<String> keys = new java.util.HashSet<>();
        java.util.Set<String> expired = new java.util.HashSet<>();
        for (int i=0; i<6; i++) {
            String server = i==5 ? "other-server" : "test-server";
            StringBuilder old = new StringBuilder();
            for (int j=0; j<20000; j++) {
                String key = server+"/h:simosnap-archive-"+i+"-"+j+".vodafone.it";
                if (v4Shard(key)%6!=i) continue;
                String root = "a:archive-"+i+"-"+(j%7);
                boolean stale = i==0 && j%3==0;
                String row = key+"\t"+root+"\t"+(stale?t-86401:t-100)+"\t1\t";
                if (bytes(old.toString()).length+bytes(row).length+1>8000) break;
                if (old.length()>0) old.append('\n');
                old.append(row);
                (stale?expired:keys).add(key.substring(key.indexOf('/')+1));
            }
            automodStorage.put("v4.g"+i,old.toString());
        }
        check(keys.size()>400,"Large legacy alias fixture");
        // Target is deliberately placed in legacy storage and its existing
        // level in the unchanged v4.sNN format, before the first live decision.
        String target="test-server/a:target-balanced";
        int shard=v4Shard(target)%6;
        String old=automodStorage.get("v4.g"+shard);
        String rootRow=target+"\ta:target-balanced\t"+(t-10)+"\t1\tOldAlias:"+(t-10);
        check(bytes(old+"\n"+rootRow).length<=8192,"Legacy target fits");
        automodStorage.put("v4.g"+shard,old+"\n"+rootRow);
        automodStorage.put(v4ShardKey(v4Shard(target)),target+"\t2\t"+(t-10)+"\t1");
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER,source))),"Balanced archive VM loads");
        v4Event("command","me","mod canali add #room",t,null,"");
        v4Event("command","me","mod modo live",t,null,"");
        String[] first=v4EventIdentity("message","Balanced","cerco ragazza",t+1,"",
                "target-balanced","ident-balanced","simosnap-balanced.vodafone.it");
        check("OK".equals(first[0]),"First message with near-full legacy links");
        String[] decision=v4EventIdentity("message","Balanced","cerco ragazza",t+2,"",
                "target-balanced","ident-balanced","simosnap-balanced.vodafone.it");
        String report=java.util.Arrays.toString(decision);
        check("OK".equals(decision[0])&&report.contains("infrazione 3")&&report.contains("OldAlias"),
                "Near-full legacy links migrate, preserving level and alias: "+report);
        java.util.Set<String> actual=new java.util.HashSet<>();
        int min=8192,max=0;
        for(int i=0;i<6;i++) {
            String raw=automodStorage.get("v4.g"+i);
            check(raw.startsWith("!3"),"All alias blocks use balanced format");
            int size=bytes(raw).length;
            min=Math.min(min,size);max=Math.max(max,size);
            check(size<=8192,"Balanced page fits quota");
            for(String row:raw.split("\n")) {
                if(row.equals("!3"))continue;
                String[] fields=row.split("\t",-1);
                for(int k=4;k<fields.length-1;k++)
                    check(actual.add(fields[k]),"No duplicate alias key in fixture");
            }
        }
        check(actual.containsAll(keys),"Every fresh legacy signature retained");
        for(String key:expired)check(!actual.contains(key),"Expired alias removed");
        check(max-min<1500,"Balanced pages have similar sizes");
        NativeLuaRuntime.unload(OTHER);
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER,source))),"Balanced archive reload");
        v4EventIdentity("message","NewAlias","cerco ragazza",t+3,"",
                "new-balanced","ident-balanced","simosnap-new-balanced.vodafone.it");
        String[] next=v4EventIdentity("message","NewAlias","cerco ragazza",t+4,"",
                "new-balanced","ident-balanced","simosnap-new-balanced.vodafone.it");
        check("OK".equals(next[0])&&java.util.Arrays.toString(next).contains("infrazione 4"),
                "Escalation survives restart and ident/domain bridge: "+java.util.Arrays.toString(next));
        NativeLuaRuntime.unload(OTHER);
        automodStorage.clear();
        automodActive=false;
    }

    private static void checkV4LargeHistory() throws Exception {
        byte[] source = Files.readAllBytes(Path.of("docs/lua-examples/automod_v4.lua"));
        check(source.length <= 131072, "V4 source quota");
        automodStorage.clear();
        automodActive = true;
        long t = 1794400000L;
        // Legacy-format archive: populate all twenty shards, below the 128 KiB
        // total storage quota, but far above the original full-scan CPU budget.
        int[] counts = new int[20];
        java.util.Set<String> expired = new java.util.HashSet<>();
        java.util.Map<String, String> retained = new java.util.HashMap<>();
        for (int i = 0, added = 0; added < 1200; i++) {
            String server = i % 3 == 0 ? "other-server" : "test-server";
            String id = server + "/a:archive" + "x".repeat(32) + i;
            int shard = v4Shard(id);
            if (counts[shard] >= 60) continue;
            counts[shard]++;
            added++;
            boolean remove = server.equals("test-server") && i % 2 == 0;
            long at = remove || server.equals("other-server") ? t - 86401 : t - 10;
            String row = id + "\t2\t" + at + "\t1";
            automodStorage.merge(v4ShardKey(shard), row, (a, b) -> a + "\n" + b);
            if (remove) expired.add(id);
            else retained.put(id, row);
        }
        String target = "test-server/a:targetaccount";
        String targetShard = v4ShardKey(v4Shard(target));
        automodStorage.merge(targetShard, target + "\t2\t" + (t - 10) + "\t1",
                (a, b) -> a + "\n" + b);
        int total = automodStorage.entrySet().stream()
                .mapToInt(e -> bytes(e.getKey()).length + bytes(e.getValue()).length).sum();
        check(total > 65536 && total < 128 * 1024, "Realistic large archive within quota");
        check(automodStorage.values().stream().allMatch(v -> bytes(v).length <= 8192),
                "Every shard fits the legacy value quota");

        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Large V4 VM loads");
        check("OK".equals(v4Event("command", "me", "mod canali add #room", t, null, "")[0]),
                "Configuration does not scan the complete archive");
        check("OK".equals(v4Event("command", "me", "mod modo live", t, null, "")[0]),
                "Live mode configured with large archive");
        java.util.Map<String, String> before = new java.util.HashMap<>(automodStorage);
        check("OK".equals(v4Event("message", "Target", "cerco ragazza", t+1, "", "targetaccount")[0]),
                "First ad with large archive");
        String[] detection = v4Event("message", "Target", "cerco ragazza", t+2, "", "targetaccount");
        check("OK".equals(detection[0]) && java.util.Arrays.toString(detection).contains("infrazione 3"),
                "Persisted level survives and advances without budget exhaustion");
        check(automodStorage.get(targetShard).contains(target + "\t3\t" + (t+2) + "\t1"),
                "Only target level advances");
        before.forEach((key, value) -> {
            if (!key.equals(targetShard)) check(value.equals(automodStorage.get(key)),
                    "Unrelated storage remains unchanged: " + key);
        });
        for (int i = 0; i < 20; i++) {
            java.util.Map<String, String> previous = new java.util.HashMap<>(automodStorage);
            String[] tick = v4Event("timer", "", "", t+3+i, null, "");
            check("OK".equals(tick[0]), "Bounded archive cleanup tick " + i);
            String cleaned = v4ShardKey(i);
            previous.forEach((key, value) -> {
                if (!key.equals(cleaned)) check(value.equals(automodStorage.get(key)),
                        "Timer must touch only its scheduled shard");
            });
        }
        java.util.Map<String, String> actual = new java.util.HashMap<>();
        for (int i = 0; i < 20; i++) {
            for (String row : automodStorage.getOrDefault(v4ShardKey(i), "").split("\n")) {
                if (!row.isEmpty()) actual.put(row.substring(0, row.indexOf('\t')), row);
            }
        }
        for (String id : expired) check(!actual.containsKey(id), "Expired row removed");
        retained.forEach((id, row) -> check(row.equals(actual.get(id)),
                "Fresh or other-network row preserved: " + id));
        check(actual.size() == retained.size()+1, "No history lost or invented");

        NativeLuaRuntime.unload(OTHER);
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "V4 reloads");
        check("OK".equals(v4Event("message", "Target", "cerco ragazza", t+30, "", "targetaccount")[0]),
                "Detection resumes after VM reload");
        detection = v4Event("message", "Target", "cerco ragazza", t+31, "", "targetaccount");
        check("OK".equals(detection[0]) && java.util.Arrays.toString(detection).contains("infrazione 4"),
                "Escalation persists across restart");
        NativeLuaRuntime.unload(OTHER);

        // A malformed shard must not be silently overwritten or trigger a sanction.
        automodStorage.put(targetShard, "invalid-row");
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Reload with malformed shard");
        v4Event("message", "Target", "cerco ragazza", t+40, "", "targetaccount");
        String[] malformed = v4Event("message", "Target", "cerco ragazza", t+41, "", "targetaccount");
        check("OK".equals(malformed[0]) &&
                java.util.Arrays.toString(malformed).contains("moderazione sospesa") &&
                !java.util.Arrays.asList(malformed).contains("tmute") &&
                !java.util.Arrays.asList(malformed).contains("kick") &&
                "invalid-row".equals(automodStorage.get(targetShard)),
                "Corrupt history fails closed without overwriting it");
        // A bad shard cannot stop other users or permanently latch the VM off.
        String healthy = "healthy";
        while (v4Shard("test-server/a:" + healthy) == v4Shard(target) ||
                v4Shard("test-server/h:host-" + healthy + ".example") == v4Shard(target)) healthy += "x";
        v4Event("message", "Healthy", "cerco ragazza", t+42, "", healthy);
        String[] independent = v4Event("message", "Healthy", "cerco ragazza", t+43, "", healthy);
        check("OK".equals(independent[0]) && java.util.Arrays.toString(independent).contains("infrazione 1"),
                "Healthy shard continues after malformed archive");
        automodStorage.put(targetShard, target + "\t4\t" + (t+31) + "\t1");
        String[] recovered = v4Event("message", "Target", "cerco ragazza", t+44, "", "targetaccount");
        check("OK".equals(recovered[0]) && java.util.Arrays.toString(recovered).contains("infrazione 5"),
                "Restored shard resumes with original history without restarting");
        String config = automodStorage.get("v4.cfg");
        NativeLuaRuntime.unload(OTHER);
        automodStorage.put("v4.cfg", config + "\ninvalid-row");
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "V4 with invalid config");
        check(v4Event("message", "Healthy", "cerco ragazza", t+45, "", healthy).length == 1,
                "Invalid configuration prevents moderation");
        automodStorage.put("v4.cfg", config);
        check("OK".equals(v4Event("timer", "", "", t+46, null, "")[0]), "Timer retries configuration");
        v4Event("message", "Healthy", "cerco ragazza", t+47, "", healthy);
        String[] resumed = v4Event("message", "Healthy", "cerco ragazza", t+48, "", healthy);
        check("OK".equals(resumed[0]) && java.util.Arrays.toString(resumed).contains("infrazione 2"),
                "Configuration recovery restores live mode, channels and escalation");
        NativeLuaRuntime.unload(OTHER);
        automodStorage.clear();
        automodActive = false;
    }

    private static String harvesterLine(String[] response) {
        check("OK".equals(response[0]), "Harvester callback: " + java.util.Arrays.toString(response));
        for (int i = 1; i < response.length; i += 3) {
            if ("journal".equals(response[i])) return response[i+2];
        }
        throw new AssertionError("Expected Harvester journal action");
    }

    private static String[] harvesterEvent(String event, String nick, String text, String kind,
            long time, byte[][] sender, byte[][] roster, byte[][] realnames, byte[][] state, String source) {
        return collect(NativeLuaRuntime.dispatchWithMetadata(OTHER, event, bytes("test-server"),
                bytes("#room"), bytes(nick), bytes(text), bytes(kind), time,
                new byte[0][], new int[0], false, roster, false, true,
                automodSnapshot(), true, sender, 0, bytes(source), realnames, state));
    }

    private static void checkHarvester() throws Exception {
        byte[] script = Files.readAllBytes(Path.of("docs/lua-examples/harvester.lua"));
        check(script.length <= 131072, "Harvester source quota");
        automodStorage.clear();
        automodActive = true;
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, script))), "Harvester loads");
        long t = 1794400000L;
        check(v4Event("message", "Mario", "before opt in", t, "", "*").length == 1,
                "Harvester starts OFF");
        check("OK".equals(v4Event("command", "me", "harvester add #room", t, null, "")[0]),
                "Harvester explicit channel");
        check("OK".equals(v4Event("command", "me", "harvester on", t, null, "")[0]),
                "Harvester start");
        byte[][] empty = new byte[0][];
        String[] rosterReply = harvesterEvent("identity", "", "r ok 1 -1 1", "harv-1-1", t,
                empty, new byte[][]{bytes("Initial"),bytes("@"),bytes("otherident"),bytes("other.host"),bytes("acct")},
                new byte[][]{bytes("1Initial Name")}, new byte[][]{bytes("+b"),bytes("*!*@bad.host"),bytes("LIST")}, "");
        String snapshot = java.util.Arrays.toString(rosterReply);
        check("OK".equals(rosterReply[0]) && snapshot.contains("snapshot_modes") &&
                snapshot.contains("bad.host") && snapshot.contains("Initial Name") &&
                snapshot.contains("snapshot_end"), "Snapshot includes cached public modes and roster realname");
        String first = harvesterLine(v4Event("message", "Mario", "hello \"world\"", t+1, "+", "*"));
        String second = harvesterLine(v4Event("message", "Mario", "hello \"world\"", t+2, "+", "*"));
        check(first.contains("\"type\":\"message\"") && first.contains("\"defs\"") &&
                first.contains("host.example") && first.contains("hello \\\"world\\\""),
                "First message includes identity definitions and escaped text");
        check(second.contains("\"type\":\"message\"") && !second.contains("\"defs\"") &&
                !second.contains("host.example"), "Repeated identity is not serialized again");
        check(!first.equals(second), "Identical utterances remain separate records");
        String third = harvesterLine(v4Event("message", "Other", "hi", t+3, "", "*"));
        check(third.contains("\"defs\"") && !third.contains("host.example") &&
                !third.contains("\"ident\",\"ident\""), "Field dictionaries shared by distinct identities");
        String[] privateEvent = collect(NativeLuaRuntime.dispatchWithIdentity(OTHER, "message",
                bytes("test-server"), bytes("privateNick"), bytes("Mario"), bytes("private text"),
                bytes("normal"), t+4, new byte[0][], new int[0], false, new byte[0][], false, true,
                automodSnapshot(), true, new byte[][]{bytes("ident"),bytes("host.example"),bytes(""),bytes("*")}));
        check(privateEvent.length == 1, "No private conversation collection");
        byte[][] namedSender = {bytes("ident"),bytes("host.example"),bytes("+"),bytes("*"),bytes("1Common Realname")};
        String source = "00000000-0000-0000-0000-000000000000:1";
        String own = harvesterLine(harvesterEvent("own_message","Mario","own message","normal",
                t+4,namedSender,empty,empty,null,source));
        check(own.contains("\"own\":true") && own.contains("Common Realname") && own.contains("source_session") && own.contains("\"source_id\":["),
                "Own message has source ID and normalized realname");
        String changed = harvesterLine(harvesterEvent("account","Mario","","",t+4,
                new byte[][]{bytes("ident"),bytes("host.example"),bytes(""),bytes("registered"),bytes("1Common Realname")},
                empty,empty,null,""));
        check(changed.contains("\"type\":\"account\"") && changed.contains("registered") &&
                !changed.contains("Common Realname"), "Account change reuses realname dictionary");
        String mode = harvesterLine(harvesterEvent("mode","Op","m:*!*@bad.host","-b:LIST",t+4,
                empty,empty,empty,null,""));
        check(mode.contains("\"action\":\"unmute\""), "Mode removal classified exactly once");
        String decision = harvesterLine(harvesterEvent("moderation_log","Mario",
                "AutoModV4 test-ser/#room Mario 75.0% infrazione 2 (tmute) motore A rule SIMILAR score 3 threshold 75 count 3 refs -,-",
                "automod_v4.lua",t+4,empty,empty,empty,null,source));
        check(decision.contains("\"rule\":\"SIMILAR\"") && decision.contains("\"threshold\":75") &&
                decision.contains("\"source_id\":[") && !decision.contains("source_session"), "Decision reuses actual triggering source ID and parameters");
        String slowDecision = harvesterLine(harvesterEvent("moderation_log","Mario",
                "AutoModV4 test-ser/#room Mario 75.0% infrazione 0 (monitor) motore B2 rule B2_HOUR score 3 threshold 3 count 3 refs -",
                "automod_v4.lua",t+4,empty,empty,empty,null,source));
        check(slowDecision.contains("\"engine\":\"B2\"") && slowDecision.contains("\"level\":0"), "Harvester retains B2 monitor reports");
        String slowLiveDecision = harvesterLine(harvesterEvent("moderation_log","Mario",
                "AutoModV4 test-ser/#room Mario 80.0% infrazione 2 (tmute) motore C rule C_EXACT_SIX score 4 threshold 4 count 4 refs -",
                "automod_v4.lua",t+4,empty,empty,empty,null,source));
        check(slowLiveDecision.contains("\"engine\":\"C\"") && slowLiveDecision.contains("\"level\":2")
                && slowLiveDecision.contains("\"action\":\"tmute\""), "Harvester retains slow live reports");
        String[] fullExport = v4Event("command","me","harvester export",t+4,null,"");
        check(java.util.Arrays.asList(fullExport).contains("export") && java.util.Arrays.asList(fullExport).contains("1"), "Legacy full export action");
        String[] partialExport = v4Event("command","me","harvester export 6",t+4,null,"");
        check(java.util.Arrays.asList(partialExport).contains("export") && java.util.Arrays.asList(partialExport).contains("hours:6"), "Six hour export action");
        check(!java.util.Arrays.asList(v4Event("command","me","harvester export -1",t+4,null,"")).contains("export"), "Invalid export cannot trigger action");
        check(java.util.Arrays.toString(v4Event("command","me","harvester stats",t+4,null,"")).contains("jstats"),
                "Stats requests host disk counters");
        check("OK".equals(harvesterEvent("journal_status","","append_failed","error",t+4,empty,empty,empty,null,"")[0]),
                "Journal failure is handled without recursive write");
        String recovery = harvesterLine(v4Event("message","Mario","after failed append",t+4,"+","*"));
        check(recovery.contains("\"disk_gap\":1") && recovery.contains("\"defs\""), "New segment after disk error");
        String[] gap = harvesterEvent("journal_status","","2300 12 3","sandbox_gap",t+5,empty,empty,empty,null,"");
        check(gap.length == 1 && "OK".equals(gap[0]), "Sandbox notification has no recursive journal action");
        String withGap = harvesterLine(v4Event("message","Mario","after sandbox gap",t+6,"+","*"));
        check(withGap.contains("\"sandbox_gap\":{\"duration_ms\":2300,\"global_ingress_unavailable\":12,\"global_slots_cancelled\":3}"), "Next record carries sandbox gap");
        check(!harvesterLine(v4Event("message","Mario","another message",t+7,"+","*")).contains("\"sandbox_gap\""), "Gap reported only once");
        NativeLuaRuntime.unload(OTHER);
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, script))), "Harvester reload");
        String after = harvesterLine(v4Event("message", "Mario", "after restart", t+5, "+", "*"));
        check(after.contains("\"epoch\":2") && after.contains("\"defs\""),
                "Persisted activation and new epoch with self-contained definitions after reload");
        check("OK".equals(v4Event("command", "me", "harvester off", t+6, null, "")[0]), "Harvester stop");
        check(v4Event("message", "Mario", "after stop", t+7, "", "*").length == 1,
                "No journal when off");
        NativeLuaRuntime.unload(OTHER);
        automodStorage.clear();
        automodActive = false;
    }


    private static void checkV4LevelFiveRepeat() throws Exception {
        byte[] source = Files.readAllBytes(Path.of("docs/lua-examples/automod_v4.lua"));
        automodStorage.clear();
        automodActive = true;
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Level-five V4 loads");
        long t = 1794410000L;
        v4Event("command", "me", "mod canali add #room", t, null, "");
        v4Event("command", "me", "mod modo live", t, null, "");
        for (int i = 1; i <= 6; i++) {
            String[] response = v4Event("message", "Repeat", "cerco ragazza", t+i, "", "repeat5");
            check("OK".equals(response[0]), "Initial escalation callback");
            if (i == 6) check(java.util.Arrays.toString(response).contains("infrazione 5 (tbankick)") &&
                    java.util.Arrays.asList(response).contains("tban") &&
                    java.util.Arrays.asList(response).contains("kick"), "First level-five sanction");
        }
        String[] duplicate = v4Event("message", "Repeat", "cerco ragazza", t+15, "", "repeat5");
        check(java.util.Arrays.toString(duplicate).contains("infrazione 5 (escalation)") &&
                !java.util.Arrays.asList(duplicate).contains("tban") &&
                !java.util.Arrays.asList(duplicate).contains("kick"), "Cooldown suppresses duplicate");
        String[] repeat = v4Event("message", "Repeat", "cerco ragazza", t+16, "", "repeat5");
        check("OK".equals(repeat[0]) &&
                java.util.Arrays.toString(repeat).contains("infrazione 5 (tbankick)") &&
                java.util.Arrays.asList(repeat).contains("tban") &&
                java.util.Arrays.asList(repeat).contains("kick"), "Fresh infraction reapplies level five");
        NativeLuaRuntime.unload(OTHER);
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Level-five history reload");
        v4Event("message", "Repeat", "cerco ragazza", t+17, "", "repeat5");
        String[] reloaded = v4Event("message", "Repeat", "cerco ragazza", t+18, "", "repeat5");
        check(java.util.Arrays.toString(reloaded).contains("infrazione 5 (escalation)") &&
                !java.util.Arrays.asList(reloaded).contains("tban"), "Cooldown survives reload");
        String[] again = v4Event("message", "Repeat", "cerco ragazza", t+26, "", "repeat5");
        check(java.util.Arrays.toString(again).contains("infrazione 5 (tbankick)") &&
                java.util.Arrays.asList(again).contains("tban") &&
                java.util.Arrays.asList(again).contains("kick"), "Cooldown expires without sliding");
        String stats = java.util.Arrays.toString(v4Event("command", "me", "mod stats all", t+27, null, ""));
        check(stats.contains("Ban+kick 24h: 3"), "Only actual sanction requests count: "+stats);
        v4Event("command", "me", "mod modo monitor", t+28, null, "");
        java.util.Map<String, String> history = new java.util.HashMap<>(automodStorage);
        String[] monitor = v4Event("message", "Repeat", "cerco ragazza", t+40, "", "repeat5");
        check(java.util.Arrays.toString(monitor).contains("infrazione 5 (monitor)") &&
                !java.util.Arrays.asList(monitor).contains("tban") &&
                !java.util.Arrays.asList(monitor).contains("kick"), "Monitor remains passive at level five");
        history.forEach((key, value) -> {
            if (key.startsWith("v4.s") && !key.startsWith("v4.stat") || key.startsWith("v4.g"))
                check(value.equals(automodStorage.get(key)), "Monitor preserves escalation and links");
        });
        v4Event("command", "me", "mod modo live", t+41, null, "");
        v4Event("message", "Repeat", "cerco ragazza", t+86427, "", "repeat5");
        String[] expired = v4Event("message", "Repeat", "cerco ragazza", t+86428, "", "repeat5");
        check(java.util.Arrays.toString(expired).contains("infrazione 1 (avviso)") &&
                !java.util.Arrays.asList(expired).contains("tban"), "Level five expires naturally");
        NativeLuaRuntime.unload(OTHER);
        automodStorage.clear();
        automodActive = false;
    }

    private static void checkV4Stats() throws Exception {
        byte[] source = Files.readAllBytes(Path.of("docs/lua-examples/automod_v4.lua"));
        automodStorage.clear();
        automodActive = true;
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Stats V4 loads");
        long t = java.time.Instant.parse("2026-11-28T10:00:00Z").getEpochSecond();
        v4Event("command", "me", "mod canali add #room", t, null, "");
        v4Event("message", "Monitor", "cerco ragazza", t+1, "", "monitorstats");
        v4Event("message", "Monitor", "cerco ragazza", t+2, "", "monitorstats");
        String monitor = java.util.Arrays.toString(v4Event("command", "me", "mod stats all", t+3, null, ""));
        check(monitor.contains("Monitor: 1") && monitor.contains("Totale sanzioni richieste: 0"), monitor);
        v4Event("command", "me", "mod modo live", t+4, null, "");
        v4Event("message", "Live", "cerco ragazza", t+5, "", "livestats");
        v4Event("message", "Live", "cerco ragazza", t+6, "", "livestats");
        v4Event("message", "Live", "cerco ragazza", t+7, "", "livestats");
        String live = java.util.Arrays.toString(v4Event("command", "me", "mod stats 1d #room", t+8, null, ""));
        check(live.contains("Avvisi: 1") && live.contains("Mute 2m: 1") &&
                live.contains("Totale sanzioni richieste: 1") && live.contains("Monitor: 1"), live);
        NativeLuaRuntime.unload(OTHER);
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Stats survive reload");
        String all = java.util.Arrays.toString(v4Event("command", "me", "mod stats all", t+9, null, ""));
        check(all.contains("Avvisi: 1") && all.contains("Mute 2m: 1"), all);
        long midnight = java.time.Instant.parse("2026-11-28T23:00:00Z").getEpochSecond();
        String today = java.util.Arrays.toString(v4Event("command", "me", "mod stats oggi", midnight, null, ""));
        check(today.contains("Avvisi: 0") && today.contains("Europe/Rome"), today);
        String yesterday = java.util.Arrays.toString(v4Event("command", "me", "mod stats ieri", midnight, null, ""));
        check(yesterday.contains("Avvisi: 1"), yesterday);
        String rolling = java.util.Arrays.toString(v4Event("command", "me", "mod stats 1d", midnight, null, ""));
        check(rolling.contains("Avvisi: 1"), rolling);
        String other = java.util.Arrays.toString(v4Event("command", "me", "mod stats all #else", midnight, null, ""));
        check(other.contains("Avvisi: 0") && other.contains("Monitor: 0"), other);
        v4Event("command", "me", "mod reset", midnight, null, "");
        String reset = java.util.Arrays.toString(v4Event("command", "me", "mod stats all", midnight, null, ""));
        check(reset.contains("Avvisi: 1") && reset.contains("Monitor: 1"), reset);
        NativeLuaRuntime.unload(OTHER);
        automodStorage.clear();
        automodActive = false;
    }

    private static void checkActionBudget() {
        String source = "tiarca.on('command', function(e) "
                + "for i=1,tonumber(e.text) do tiarca.log(tostring(i)) end end)";
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes(source)))),
                "Action budget test script loads");
        for (int count : new int[]{12, 13, 32}) {
            String[] result = event(OTHER, "command", "#room", "me", Integer.toString(count));
            check(result.length == 1 + count * 3 && "OK".equals(result[0]),
                    "Expected all " + count + " actions");
            check(Integer.toString(count).equals(result[result.length - 1]),
                    "Last queued action must be preserved");
        }
        String[] overflow = event(OTHER, "command", "#room", "me", "33");
        check(overflow.length == 1 && overflow[0].contains("too many actions")
                        && overflow[0].contains("limit=32")
                        && overflow[0].contains("attempted=33")
                        && overflow[0].contains("kind=log"),
                "Overflow must report the budget and discard all queued actions");
        String[] next = event(OTHER, "command", "#room", "me", "1");
        check(next.length == 4 && "OK".equals(next[0]),
                "Action budget must reset per event");
        NativeLuaRuntime.unload(OTHER);
    }

    private static String nativeMessage(String nick, String message, long t, String account,
            String instance, String node, String component, int flags, int revision) {
        String wire = "native|1|" + revision + "|" + instance + "|" + node + "|" + flags + "|" + component;
        String[] r = collect(NativeLuaRuntime.dispatchWithIdentity(OTHER, "message",
                bytes("test-server"), bytes("#room"), bytes(nick), bytes(message), bytes("normal"), t,
                new byte[0][], new int[0], false, new byte[0][], false, true, automodSnapshot(), true,
                new byte[][]{bytes("ident"), bytes("native.example"), bytes(""), bytes(account),
                        bytes(""), bytes(wire)}));
        check("OK".equals(r[0]), "Native V4 callback: " + java.util.Arrays.toString(r));
        return java.util.Arrays.toString(r);
    }

    private static void checkV4NativeIdentity() throws Exception {
        byte[] source = Files.readAllBytes(Path.of("docs/lua-examples/automod_v4.lua"));
        String instance = "01234567-89ab-cdef-0123-456789abcdef";
        String recreated = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
        long t = 1794500000L;
        automodStorage.clear();
        automodActive = true;
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Native identity V4 loads");
        v4Event("command", "me", "mod canali add #room", t, null, "");
        v4Event("command", "me", "mod modo live", t, null, "");
        String legacy = "test-server/a:legacyacct";
        String oldHost = "test-server/h:native.example";
        automodStorage.merge(v4ShardKey(v4Shard(legacy)), legacy + "\t2\t" + (t-10) + "\t1",
                (a,b) -> a+"\n"+b);
        automodStorage.merge(v4ShardKey(v4Shard(oldHost)), oldHost + "\t4\t" + (t-10) + "\t1",
                (a,b) -> a+"\n"+b);
        check(!nativeMessage("Alice","cerco ragazza",t+1,"legacyacct",instance,"10","10",3,0)
                .contains("infrazione"), "First native observation");
        String migrated = nativeMessage("Alias","cerco ragazza",t+2,"legacyacct",instance,"11","10,11",3,0);
        check(migrated.contains("infrazione 3") && migrated.contains("motore B"), "Native growth keeps samples and adopts exact history: "+migrated);
        String nativeKey = "test-server/n:" + instance + ":11";
        check(automodStorage.get(v4ShardKey(v4Shard(nativeKey))).contains(nativeKey+"\t3\t"+(t+2)+"\t1"),
                "Sanction is anchored to actual sender");
        check(!automodStorage.getOrDefault(v4ShardKey(v4Shard(legacy)), "").contains(legacy+"\t"),
                "Adopted row removed atomically with next actual sanction");
        check(automodStorage.get(v4ShardKey(v4Shard(oldHost))).contains(oldHost+"\t4\t"),
                "Host-only legacy history preserved but not adopted");
        check(automodStorage.keySet().stream().noneMatch(k -> k.startsWith("v4.g")),
                "Native mode does not write duplicate identity links");
        // New revision after a manual split drops contaminated detector state.
        check(!nativeMessage("Alice","cerco ragazza",t+3,"",instance,"10","10",0,1).contains("infrazione"),
                "Split drops merged volatile samples");
        String split = nativeMessage("Alice","cerco ragazza",t+4,"",instance,"10","10",0,1);
        check(split.contains("infrazione 1"), "Split cannot inherit node 11 escalation: "+split);
        NativeLuaRuntime.unload(OTHER);
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Native history reloads");
        nativeMessage("Alias","cerco ragazza",t+5,"legacyacct",instance,"11","11",0,1);
        String persisted = nativeMessage("Alias","cerco ragazza",t+6,"legacyacct",instance,"11","11",0,1);
        check(persisted.contains("infrazione 4"), "Native row survives VM restart: "+persisted);
        for (int i=0;i<3;i++)
            check(!nativeMessage("Unknown","cerco ragazza",t+7+i,"legacyacct","","0","",0,1)
                    .contains("infrazione"), "Missing native evidence never falls back to legacy");
        nativeMessage("Alias","cerco ragazza",t+11,"",recreated,"11","11",0,2);
        check(nativeMessage("Alias","cerco ragazza",t+12,"",recreated,"11","11",0,2)
                .contains("infrazione 1"), "Recreated archive cannot reuse old node IDs");
        String repeated="forza sveglia che mi fate venire sonno";
        nativeMessage("Repeat",repeated,t+13,"",instance,"30","30",0,2);
        nativeMessage("Repeat",repeated,t+14,"",instance,"30","30",0,2);
        String repeat=nativeMessage("RepeatAlias",repeated,t+15,"",instance,"31","30,31",0,2);
        check(repeat.contains("motore A") && repeat.contains("infrazione 1"),
                "Native A retains samples on component growth: "+repeat);
        v4Event("command","me","mod reset",t+16,null,"");
        nativeMessage("Alias","cerco ragazza",t+17,"",instance,"11","11",0,2);
        check(nativeMessage("Alias","cerco ragazza",t+18,"",instance,"11","11",0,2)
                .contains("infrazione 1"), "Reset epoch rejects native history");
        NativeLuaRuntime.unload(OTHER);
        automodStorage.clear();
        automodActive=false;
    }

    private static void checkV4NativeSlowEngines() throws Exception {
        byte[] source = Files.readAllBytes(Path.of("docs/lua-examples/automod_v4.lua"));
        String instance = "01234567-89ab-cdef-0123-456789abcdef";
        long t = 1794500000L;
        automodStorage.clear(); automodActive=true;
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, source))), "Native slow engines load");
        v4Event("command", "me", "mod canali add #room", t, null, "");
        v4Event("command", "me", "mod modo live", t, null, "");
        v4Event("command", "me", "mod motore a off", t, null, "");
        v4Event("command", "me", "mod motore b1 off", t, null, "");
        v4Event("command", "me", "mod motore b2 live", t, null, "");
        v4Event("command", "me", "mod motore c live", t, null, "");
        nativeMessage("Slow","Bologna?",t+610,"slow",instance,"20","20",0,0);
        nativeMessage("SlowAlias","Bologna?",t+1210,"slow",instance,"21","20,21",0,0);
        String b2 = nativeMessage("SlowAlias","Bologna?",t+1810,"slow",instance,"21","20,21",0,0);
        check(b2.contains("infrazione 1 (avviso) motore B2"), "Native B2 shares component samples: "+b2);
        String overlap = nativeMessage("Slow","Bologna?",t+2410,"slow",instance,"20","20,21",0,0);
        check(overlap.contains("infrazione 2 (tmute) motore B2") && !overlap.contains("motore C"),
                "Native B2 and C share precedence");
        v4Event("command", "me", "mod motore b2 off", t+2420, null, "");
        String c = nativeMessage("Slow","Bologna?",t+3010,"slow",instance,"20","20,21",0,0);
        check(c.contains("infrazione 3 (tmute) motore C"), "Native C continues shared escalation: "+c);
        NativeLuaRuntime.unload(OTHER); automodStorage.clear(); automodActive=false;
    }

    public static void main(String[] args) throws Exception {
        checkActionBudget();
        checkHarvester();
        checkStorageRevisions();
        checkV4Identity();
        checkV4NativeIdentity();
        checkV4NativeSlowEngines();
        checkV4RefinementsAndGraph();
        checkV4ReformulatedAdsAndCredit();
        checkV4EngineC();
        checkV4SlowEngines();
        checkV4SlowEnginesLive();
        checkV4B2Graduated();
        checkV4MicroAnnouncements();
        checkV4BalancedLinks();
        checkV4LargeHistory();
        checkV4Stats();
        checkV4LevelFiveRepeat();
        // Read subscriptions from the actual loaded VM, not Lua source text.
        check(NativeLuaRuntime.eventMask(OTHER) == -1, "Absent VM has no known mask");
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER,
                bytes("local register = tiarca.on; register('command', function(e) end)")))),
                "Indirect registration must load");
        check(NativeLuaRuntime.eventMask(OTHER) == (1 << 3),
                "Only command is registered, not message or timer");
        String[] allEvents = {"message", "connected", "disconnected", "command",
                "join", "part", "quit", "nick", "timer", "kick", "ban", "history",
                "moderation_log", "identity", "mode", "topic", "own_message", "account", "chghost", "journal_status"};
        for (int i = 0; i < allEvents.length; i++) {
            check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes(
                    "tiarca.on('" + allEvents[i] + "', function(e) end)")))),
                    "Event kind should load: " + allEvents[i]);
            check(NativeLuaRuntime.eventMask(OTHER) == (1 << i),
                    "Subscription order must match Java: " + allEvents[i]);
        }
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes("local x = 1")))),
                "Script without handlers should load");
        check(NativeLuaRuntime.eventMask(OTHER) == 0, "No callbacks means empty mask");
        NativeLuaRuntime.unload(OTHER);
        check(NativeLuaRuntime.eventMask(OTHER) == -1, "Unloaded VM has no mask");

        {
            String identityScript = "tiarca.identity_v2()\n"
                    + "tiarca.on('message', function(e) "
                    + "if e.sender then tiarca.log(e.sender.nick..':'..e.sender.prefix..':'.."
                    + "tostring(e.sender.account)..':'..tostring(e.sender.account_known).."
                    + "(e.sender.archive_identity and ':'..e.sender.archive_identity or '')) "
                    + "else tiarca.log('no sender') end end)\n"
                    + "tiarca.on('command', function(e) "
                    + "tiarca.get_users(e.channel,{token='voice',prefix='+',limit=100}) end)\n"
                    + "tiarca.on('identity', function(e) "
                    + "tiarca.log(e.token..':'..e.total..':'..e.next_offset..':'.."
                    + "tostring(e.complete)..':'..e.users[1].nick) end)";
            check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes(identityScript)))),
                    "Identity v2 script loads");
            check(NativeLuaRuntime.eventMask(OTHER) == ((1 << 20) | (1 << 0) | (1 << 3) | (1 << 13)),
                    "Identity opt-in must be in real runtime metadata");
            String[] direct = collect(NativeLuaRuntime.dispatchWithIdentity(OTHER, "message",
                    bytes("test-server"), bytes("#room"), bytes("Alice"), bytes("hello"),
                    bytes("normal"), 0L, new byte[0][], new int[0], false,
                    new byte[0][], false, true, new byte[0][], false,
                    new byte[][]{bytes("ident"), bytes("host"), bytes("+"), bytes("*")}));
            check(direct.length == 4 && "Alice:+:*:true".equals(direct[3]),
                    "Sender available without roster");
            // The sixth sender field is an optional read-only v2 message observation.
            String[] withArchive = collect(NativeLuaRuntime.dispatchWithIdentity(OTHER, "message",
                    bytes("test-server"), bytes("#room"), bytes("Alice"), bytes("hello"),
                    bytes("normal"), 0L, new byte[0][], new int[0], false,
                    new byte[0][], false, true, new byte[0][], false,
                    new byte[][]{bytes("ident"), bytes("host"), bytes("+"), bytes("*"),
                            bytes(""), bytes("ok|1|10|0|10,11")}));
            check(withArchive.length == 4 && "Alice:+:*:true:ok|1|10|0|10,11".equals(withArchive[3]),
                    "Optional archive metadata reaches Lua without changing existing sender fields");
            String[] denied = event(OTHER, "message", "#room", "Alice", "hello");
            check(denied.length == 4 && "no sender".equals(denied[3]),
                    "No sender without identity permission");
            String[] request = collect(NativeLuaRuntime.dispatch(OTHER, "command",
                    bytes("test-server"), bytes("#room"), bytes("me"), bytes("voice"),
                    bytes(""), 0L, new byte[0][], new int[0], false, new byte[0][],
                    false, true, new byte[0][], false));
            check(request.length == 4 && "query".equals(request[1]) &&
                    "#room".equals(request[2]) && request[3].startsWith("r\tvoice\t0\t100\t"),
                    "Query action must carry bounded page request");
            String[] page = collect(NativeLuaRuntime.dispatch(OTHER, "identity",
                    bytes("test-server"), bytes("#room"), bytes(""), bytes("r ok 130 100 1"),
                    bytes("voice"), 0L, new byte[0][], new int[0], false,
                    new byte[][]{bytes("Alice"), bytes("+"), bytes("ident"), bytes("host"), bytes("*")},
                    true, true, new byte[0][], false));
            check(page.length == 4 && "voice:130:100:true:Alice".equals(page[3]),
                    "Asynchronous result includes page metadata and users");
            NativeLuaRuntime.unload(OTHER);
            String lookupScript = "tiarca.identity_v2()\n"
                    + "tiarca.on('command',function(e) "
                    + "if e.text=='channels' then tiarca.get_channels('channels') "
                    + "else tiarca.get_user(e.channel,'Alice','one') end end)\n"
                    + "tiarca.on('identity',function(e) "
                    + "if e.query=='channels' then tiarca.log(e.channels[1].name..':'..e.total) "
                    + "else tiarca.log(e.user.nick..':'..tostring(e.user.account_known)) end end)";
            check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes(lookupScript)))),
                    "Point and channel lookup script loads");
            String[] one = collect(NativeLuaRuntime.dispatch(OTHER, "command", bytes("test-server"),
                    bytes("#room"), bytes("me"), bytes("one"), bytes(""), 0L,
                    new byte[0][], new int[0], false, new byte[0][],
                    false, true, new byte[0][], false));
            check(one.length == 4 && "query".equals(one[1]) && "u\tone\tAlice".equals(one[3]),
                    "Point lookup action");
            String[] oneResult = collect(NativeLuaRuntime.dispatch(OTHER, "identity", bytes("test-server"),
                    bytes("#room"), bytes(""), bytes("u ok 1 -1 0"), bytes("one"), 0L,
                    new byte[0][], new int[0], false,
                    new byte[][]{bytes("Alice"), bytes("+"), bytes("ident"), bytes("host"), bytes("")},
                    false, true, new byte[0][], false));
            check(oneResult.length == 4 && "Alice:false".equals(oneResult[3]),
                    "Point result carries unknown account without treating it as logout");
            String[] channelRequest = event(OTHER, "command", "", "me", "channels");
            check(channelRequest.length == 4 && "query".equals(channelRequest[1]) &&
                    "c\tchannels".equals(channelRequest[3]), "Channel query needs no user consent");
            String[] channelResult = collect(NativeLuaRuntime.dispatch(OTHER, "identity", bytes("test-server"),
                    bytes(""), bytes(""), bytes("c ok 1 -1 1"), bytes("channels"), 0L,
                    new byte[][]{bytes("#room")}, new int[]{1000}, false,
                    new byte[0][], false, false, new byte[0][], false));
            check(channelResult.length == 4 && "#room:1".equals(channelResult[3]),
                    "Channel result uses local list");
            NativeLuaRuntime.unload(OTHER);
        }

        String source = "local counter = 0\n"
                + "tiarca.on('message', function(event)\n"
                + " counter = counter + 1\n"
                + " tiarca.log(event.nick .. ':' .. counter)\n"
                + " if event.text == '!ping' then tiarca.send(event.channel, 'pong') end\n"
                + "end)\n"
                + "tiarca.on('connected', function(event)\n"
                + " tiarca.log('connected:' .. event.server)\n"
                + "end)\n";
        check("OK".equals(decode(NativeLuaRuntime.load(ID, bytes(source)))),
                "Script should load");

        String[] first = event(ID, "message", "#example", "alice", "hello");
        check(first.length == 4 && "OK".equals(first[0]) &&
                        "log".equals(first[1]) && "alice:1".equals(first[3]),
                "First callback expected");

        String[] second = event(ID, "message", "#example", "alice", "!ping");
        check(second.length == 7 && "OK".equals(second[0]) &&
                        "alice:2".equals(second[3]) && "send".equals(second[4]) &&
                        "#example".equals(second[5]) && "pong".equals(second[6]),
                "Persistent counter and send action expected");

        String[] connected = event(ID, "connected", "", "", "");
        check(connected.length == 4 && "connected:test-server".equals(connected[3]),
                "Connection event callback expected");

        String commands = "tiarca.on('command', function(e) "
                + "if e.text == 'ping' then tiarca.log('pong') end end)";
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes(commands)))),
                "Command callback should register");
        String[] invoked = event(OTHER, "command", "#example", "myNick", "ping");
        check(invoked.length == 4 && "OK".equals(invoked[0]) &&
                        "log".equals(invoked[1]) && "pong".equals(invoked[3]),
                "Only explicit command invocation should trigger command callbacks");
        String[] notInvoked = event(OTHER, "message", "#example", "alice", "ping");
        check(notInvoked.length == 1 && "OK".equals(notInvoked[0]),
                "Incoming chat text must not be treated as a local command");

        // Import the exact user-facing example, not a separate simplified stub.
        String maskScript = Files.readString(Path.of("docs/lua-examples/mask_finder.lua"));
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes(maskScript)))),
                "Mask Finder Lua action should load");
        String[] maskResult = event(OTHER, "command", "#example", "self", "mask pippo");
        check(maskResult.length == 4 && "OK".equals(maskResult[0]) &&
                        "mask".equals(maskResult[1]) &&
                        "#example".equals(maskResult[2]) &&
                        "pippo".equals(maskResult[3]),
                "Mask Finder native action should preserve command channel and query");
        String[] fromServerTab = event(OTHER, "command", "", "self",
                "mask #example *!*@*.example.net");
        check(fromServerTab.length == 4 && "mask".equals(fromServerTab[1]) &&
                        "#example".equals(fromServerTab[2]) &&
                        "*!*@*.example.net".equals(fromServerTab[3]),
                "Mask Finder supports explicit joined channel from Server tab");
        String[] fromOtherChannel = event(OTHER, "command", "#another", "self",
                "mask #example pippo");
        check(fromOtherChannel.length == 4 && "mask".equals(fromOtherChannel[1]) &&
                        "#example".equals(fromOtherChannel[2]) &&
                        "pippo".equals(fromOtherChannel[3]),
                "Mask Finder supports explicit joined channel from different chat");
        String[] fromPrivate = event(OTHER, "command", "friend", "self",
                "mask #example nick!ident@host");
        check(fromPrivate.length == 4 && "mask".equals(fromPrivate[1]) &&
                        "#example".equals(fromPrivate[2]),
                "Mask Finder supports explicit joined channel from private tab");
        check(event(OTHER, "command", "", "self", "mask pippo").length == 4,
                "Without a channel, Mask Finder returns a local usage warning");
        check(event(OTHER, "message", "#example", "stranger", "mask pippo").length == 1,
                "Mask Finder script must ignore remote chat input");

        String channelsScript = "tiarca.on('command', function(e) "
                + "local channels = tiarca.get_channels() "
                + "if #channels == 0 then "
                + "tiarca.log('empty:' .. tostring(channels.truncated)) "
                + "else tiarca.log(#channels .. ':' .. channels[1].name .. ':' "
                + ".. channels[1].users .. ':' .. tostring(channels.truncated)) end end)";
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes(channelsScript)))),
                "Channel snapshot callback should register");
        String[] withChannels = eventWithChannels(OTHER, "command", "#example", "myNick",
                "channels", new byte[][]{bytes("#alpha"), bytes("#beta")},
                new int[]{4, 8}, true);
        check(withChannels.length == 4 && "OK".equals(withChannels[0]) &&
                        "2:#alpha:4:true".equals(withChannels[3]),
                "Bounded channel snapshot should reach the native Lua callback");
        String[] emptyChannels = event(OTHER, "command", "#example", "myNick", "channels");
        check(emptyChannels.length == 4 && "empty:false".equals(emptyChannels[3]),
                "An empty event must not leak a previous channel snapshot");
        check(decode(NativeLuaRuntime.load(OTHER,
                        bytes("tiarca.get_channels()"))).contains("only available in a callback"),
                "Channel data must not be accessible during script initialization");

        String rosterScript = "tiarca.on('command', function(e) "
                + "local users = tiarca.get_users(e.channel) "
                + "if #users > 0 then tiarca.log(users[1].nick .. ':' "
                + ".. tostring(users[1].mask) .. ':' .. users[1].account) "
                + "else tiarca.log('empty:' .. tostring(users.truncated)) end "
                + "tiarca.refresh_users(e.channel) "
                + "tiarca.kick(e.channel, 'Target', 'Reason') "
                + "tiarca.ban(e.channel, 'Target') "
                + "tiarca.mute(e.channel, 'Target') "
                + "tiarca.tban(e.channel, 'Target', '3h') "
                + "tiarca.tmute(e.channel, 'Target', '2m') "
                + "tiarca.mode(e.channel, 'Target', '+v') end)";
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes(rosterScript)))),
                "Advanced scripting callbacks should register");
        byte[][] userValues = {bytes("Target"), bytes("@"), bytes("ident"),
                bytes("host.example"), bytes("account")};
        byte[][] rosterActions = NativeLuaRuntime.dispatch(OTHER, "command",
                bytes("test-server"), bytes("#example"), bytes("self"), bytes("mod"),
                bytes(""), 1794400000L, new byte[0][], new int[0], false,
                userValues, false, true, new byte[0][], false);
        check(rosterActions != null && rosterActions.length == 25 &&
                        "OK".equals(decode(rosterActions[0])) &&
                        "Target:Target!ident@host.example:account".equals(decode(rosterActions[3])) &&
                        "who".equals(decode(rosterActions[4])) &&
                        "kick".equals(decode(rosterActions[7])) &&
                        "ban".equals(decode(rosterActions[10])) &&
                        "mute".equals(decode(rosterActions[13])) &&
                        "tban".equals(decode(rosterActions[16])) &&
                        "tmute".equals(decode(rosterActions[19])) &&
                        "Target\t2m".equals(decode(rosterActions[21])) &&
                        "mode".equals(decode(rosterActions[22])),
                "C3 roster and C5 structured actions should reach the JNI host");
        byte[][] noUsers = NativeLuaRuntime.dispatch(OTHER, "command",
                bytes("test-server"), bytes("#example"), bytes("self"), bytes("mod"),
                bytes(""), 1794400001L, new byte[0][], new int[0], false,
                new byte[0][], false, false, new byte[0][], false);
        check(noUsers != null && noUsers.length == 1 &&
                        decode(noUsers[0]).contains("not authorized"),
                "C3 must reject missing user-data permission");
        byte[] announcements = Files.readAllBytes(
                Path.of("tools/lua-native-poc/fixtures/automod_annunci.lua"));
        check(announcements.length <= 131072 &&
                        "OK".equals(decode(NativeLuaRuntime.load(OTHER, announcements))),
                "AutoMod B must load under source size and runtime limits");
        String presence = "tiarca.on('join', function(e) tiarca.log('joined:'..e.nick) end) "
                + "tiarca.on('timer', function(e) tiarca.log('tick:'..e.type) end)";
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes(presence)))),
                "C4 join/timer callbacks should register");
        String[] joinEvent = event(OTHER, "join", "#example", "alice", "");
        check(joinEvent.length == 4 && "joined:alice".equals(joinEvent[3]),
                "C4 join event should be dispatched");
        String[] tickEvent = event(OTHER, "timer", "", "", "");
        check(tickEvent.length == 4 && "tick:timer".equals(tickEvent[3]),
                "C4 timer event should be dispatched");

        String newApis = "tiarca.on('command', function(e) "
                + "if e.text == 'set' then "
                + "tiarca.storage.set('counter','7') "
                + "tiarca.log(tiarca.storage.get('counter')) "
                + "tiarca.show('Counter','Saved value 7') "
                + "elseif e.text == 'read' then "
                + "tiarca.log(tiarca.storage.get('counter') or 'missing') "
                + "elseif e.text == 'erase' then "
                + "tiarca.storage.delete('counter') "
                + "tiarca.show_list('Nicknames', {'Alice','Bob'}) "
                + "end end)";
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes(newApis)))),
                "C6/C7 callbacks should load");
        byte[][] wrote = NativeLuaRuntime.dispatch(OTHER, "command", bytes("test-server"),
                bytes("#room"), bytes("me"), bytes("set"), bytes(""), 1794400002L,
                new byte[0][], new int[0], false, new byte[0][], false, false,
                new byte[0][], true);
        check(wrote != null && wrote.length == 10 &&
                        "OK".equals(decode(wrote[0])) &&
                        "store".equals(decode(wrote[1])) &&
                        "counter".equals(decode(wrote[2])) &&
                        "7".equals(decode(wrote[3])) &&
                        "log".equals(decode(wrote[4])) &&
                        "7".equals(decode(wrote[6])) &&
                        "show".equals(decode(wrote[7])),
                "C6 writes and C7 local output should be structured actions");
        byte[][] withoutConsent = NativeLuaRuntime.dispatch(OTHER, "command",
                bytes("test-server"), bytes("#room"), bytes("me"), bytes("read"),
                bytes(""), 1794400002L, new byte[0][], new int[0], false,
                new byte[0][], false, false, new byte[0][], false);
        check(withoutConsent != null && withoutConsent.length == 1 &&
                        decode(withoutConsent[0]).contains("not authorized"),
                "C6 read without explicit consent must be rejected");
        byte[][] persisted = NativeLuaRuntime.dispatch(OTHER, "command", bytes("test-server"),
                bytes("#room"), bytes("me"), bytes("read"), bytes(""), 1794400003L,
                new byte[0][], new int[0], false, new byte[0][], false, false,
                new byte[][]{bytes("counter"), bytes("7")}, true);
        check(persisted != null && persisted.length == 4 &&
                        "7".equals(decode(persisted[3])),
                "C6 values must be available from a fresh host snapshot");
        byte[][] erased = NativeLuaRuntime.dispatch(OTHER, "command", bytes("test-server"),
                bytes("#room"), bytes("me"), bytes("erase"), bytes(""), 1794400004L,
                new byte[0][], new int[0], false, new byte[0][], false, false,
                new byte[][]{bytes("counter"), bytes("7")}, true);
        check(erased != null && erased.length == 7 &&
                        "erase".equals(decode(erased[1])) &&
                        "counter".equals(decode(erased[2])) &&
                        "list".equals(decode(erased[4])) &&
                        "Alice\nBob".equals(decode(erased[6])),
                "C6 deletion and C7 bounded list should be structured actions");
        String invalidKey = "tiarca.on('command', function(e) "
                + "tiarca.storage.set('bad/key','oops') end)";
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes(invalidKey)))),
                "Invalid key probe should load");
        byte[][] rejected = NativeLuaRuntime.dispatch(OTHER, "command",
                bytes("test-server"), bytes("#room"), bytes("me"), bytes("bad"),
                bytes(""), 1794400005L, new byte[0][], new int[0], false,
                new byte[0][], false, false, new byte[0][], true);
        check(rejected != null && rejected.length == 1 &&
                        decode(rejected[0]).contains("invalid key"),
                "Path-like storage keys must be blocked in the sandbox");

        String noLibs = "tiarca.on('message', function(e) "
                + "tiarca.log(type(io)..':'..type(os)..':'..type(package)..':'"
                + "..type(debug)..':'..type(require)) end)";
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes(noLibs)))),
                "Restricted script should load");
        String[] denied = event(OTHER, "message", "#x", "b", "hi");
        check(denied.length == 4 && "nil:nil:nil:nil:nil".equals(denied[3]),
                "Dangerous standard libraries unavailable");

        String loop = "tiarca.on('message', function(e) while true do end end)";
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes(loop)))),
                "Loop callback should register");
        String[] stopped = event(OTHER, "message", "#x", "b", "hi");
        check(stopped.length == 1 && stopped[0].contains("instruction budget exceeded"),
                "Infinite loop must stop");

        String memory = "tiarca.on('message', function(e) "
                + "local x = string.rep('a', 32 * 1024 * 1024) end)";
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes(memory)))),
                "Memory callback should register");
        String[] exhausted = event(OTHER, "message", "#x", "b", "hi");
        check(exhausted.length == 1 &&
                        (exhausted[0].contains("memory") || exhausted[0].contains("allocation")),
                "Memory budget must stop script");

        // A network restart loads a new VM identity for that network only.
        String isolatedCounter = "local n=0;tiarca.on('message',function(e) "
                + "n=n+1;tiarca.log(tostring(n)) end)";
        check("OK".equals(decode(NativeLuaRuntime.load(ID, bytes(isolatedCounter)))),
                "Initial script VM should load");
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes(isolatedCounter)))),
                "Scoped network VM should load");
        check("1".equals(event(ID, "message", "#x", "a", "one")[3]),
                "Original VM counter starts at one");
        check("1".equals(event(OTHER, "message", "#x", "a", "one")[3]),
                "Scoped VM independently starts at one");
        check("2".equals(event(ID, "message", "#x", "a", "two")[3]),
                "Original VM retains its state");
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, bytes(isolatedCounter)))),
                "Reinitialize scoped network VM");
        check("1".equals(event(OTHER, "message", "#x", "a", "again")[3]),
                "Scoped network state cleared");
        check("3".equals(event(ID, "message", "#x", "a", "three")[3]),
                "Other network state remains intact");

        // Import the actual user-facing AutoMod source. Also check size.
        byte[] automod = Files.readAllBytes(
                Path.of("tools/lua-native-poc/fixtures/automod_antiripetizione.lua"));
        check(automod.length <= 131072, "AutoMod fits 128 KiB source limit");
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, automod))),
                "AutoMod loads into official Lua native sandbox");
        automodActive = true;
        String[] close = event(OTHER, "command", "#room", "me", "mod close");
        check(close.length >= 4 && "closepm".equals(close[1]) &&
                        "".equals(close[2]) && "1".equals(close[3]),
                "/lua mod close requests local-only cleanup");
        String[] invalidClose = event(OTHER, "command", "#room", "me", "mod close extra");
        check(invalidClose.length >= 4 && !"closepm".equals(invalidClose[1]),
                "/lua mod close rejects unexpected arguments");
        String[] help = event(OTHER, "command", "#room", "me", "mod help");
        boolean hasRestart = false, hasWhitelist = false, hasCategories = false, hasClose = false;
        for (String field : help) {
            if (field.contains("/lua restart")) hasRestart = true;
            if (field.contains("whitelist")) hasWhitelist = true;
            if (field.contains("registrati")) hasCategories = true;
            if (field.contains("/lua mod close")) hasClose = true;
        }
        check(help.length > 10 && "show".equals(help[1]) &&
                        hasRestart && hasWhitelist && hasCategories && hasClose,
                "Grouped AutoMod help documents all command families");

        // Actual AutoMod escalation: warning, kick, temporary kick+ban,
        // permanent kick+ban. A kick/rejoin must not erase infraction level.
        String repeat = "io maschio cerco ragazza per divertimento";
        check(eventAt(OTHER, "message", "#room", "Target", repeat,
                1794399980L).length == 1,
                "Default with no channels must not monitor messages");
        String[] defaultState = eventAt(OTHER, "command", "#room", "me",
                "mod stato", 1794399981L);
        check(defaultState.length == 22 &&
                        java.util.Arrays.toString(defaultState).contains("azione monitor") &&
                        java.util.Arrays.toString(defaultState).contains("parole 3") &&
                        java.util.Arrays.toString(defaultState).contains("soglia 75%") &&
                        java.util.Arrays.toString(defaultState).contains("occorrenze 3; ultimi 8") &&
                        java.util.Arrays.toString(defaultState).contains("pausa 0s") &&
                        java.util.Arrays.toString(defaultState).contains("utenti attuali 0; utenti storici 0"),
                "New AutoMod configuration defaults to private warnings and three words");
        String[] emptyList = eventAt(OTHER, "command", "#room", "me",
                "mod canali", 1794399981L);
        check(emptyList.length == 4 && emptyList[3].contains("nessuno"),
                "Channel list starts empty");
        String[] invalid = eventAt(OTHER, "command", "#room", "me",
                "mod canali add nonsensical", 1794399982L);
        check(invalid.length == 4 && invalid[3].contains("Uso:"),
                "Commands reject invalid channel targets");
        String[] added = eventAt(OTHER, "command", "#room", "me",
                "mod canali add #ROOM", 1794399983L);
        check(added.length == 4 && added[3].contains("#room"),
                "Channel add accepts a channel and normalizes case");
        String[] channelList = eventAt(OTHER, "command", "#room", "me",
                "mod canali", 1794399984L);
        check(channelList.length == 4 && channelList[3].contains("#room"),
                "Channel list shows only explicitly added channels");
        check(eventAt(OTHER, "message", "#unlisted", "Target", repeat,
                1794399985L).length == 1,
                "Unlisted channels must remain inactive");
        byte[][] otherNetwork = NativeLuaRuntime.dispatch(OTHER, "message",
                bytes("second-server"), bytes("#room"), bytes("Target"),
                bytes(repeat), bytes("normal"), 1794399986L,
                new byte[0][], new int[0], false, new byte[0][], false,
                false, new byte[0][], false);
        check(otherNetwork != null && otherNetwork.length == 1 &&
                        "OK".equals(decode(otherNetwork[0])),
                "Adding on one network must not monitor on another");
        String[] configured = eventAt(OTHER, "command", "#room", "me",
                "mod azione escalation", 1794400000L);
        check(configured.length == 4 && "show".equals(configured[1]),
                "AutoMod escalation selected");

        // X=3 matches within Y=8 eligible messages in Z=30 minutes.
        // The current message is the third occurrence: it must warn now,
        // and each further comparable message escalates with pause=0.
        automodOn("three-server","command","me","mod canali add #room",1794400000L);
        automodOn("three-server","command","me","mod azione escalation",1794400000L);
        String exact = "cerco ragazza di roma", approximate = "cerco amica di roma";
        check(automodOn("three-server","message","Three",exact,1794400001L).length==1,
                "First occurrence does not warn");
        check(automodOn("three-server","message","Three",exact,1794400002L).length==1,
                "Second occurrence does not warn");
        String[] threeWarning= automodOn("three-server","message","Three",approximate,
                1794400003L);
        check(threeWarning.length==7 && "pm".equals(threeWarning[4]),
                "Third occurrence at exactly 75 percent warns, not fourth");
        String[] threeKick=automodOn("three-server","message","Three",exact,1794400003L);
        check(threeKick.length==7 && "kick".equals(threeKick[4]),
                "A fourth matching message immediately KICKs with zero pause");
        String[] threeTemp=automodOn("three-server","message","Three",exact,1794400003L);
        check(threeTemp.length==7 && "ktban".equals(threeTemp[4]),
                "Next occurrence requests temporary kick+ban");
        String[] threePermanent=automodOn("three-server","message","Three",exact,1794400003L);
        check(threePermanent.length==7 && "kban".equals(threePermanent[4]),
                "Next occurrence requests permanent kick+ban");
        String[] invalidY=automodOn("three-server","command","me",
                "mod ultimi 2",1794400004L);
        check(invalidY.length==4 && invalidY[3].contains("Occorrenze"),
                "Reject a window smaller than the occurrence threshold");
        String[] persistedThree=automodOn("three-server","command","me",
                "mod stato",1794400004L);
        check(java.util.Arrays.toString(persistedThree).contains(
                "occorrenze 3; ultimi 8"),
                "Invalid window command must not damage saved settings");

        automodOn("window-server","command","me","mod canali add #room",1794400000L);
        automodOn("window-server","command","me","mod azione escalation",1794400000L);
        automodOn("window-server","message","Walker",exact,1794400001L);
        for (int i=1;i<=5;i++) automodOn("window-server","message","Walker",
                "filler"+i+" alpha"+i+" beta"+i,1794400001L+i);
        automodOn("window-server","message","Walker",exact,1794400007L);
        for (int i=1;i<=12;i++) automodOn("window-server","message","Walker",
                "ok",1794400007L);
        String[] withinWindow=automodOn("window-server","message","Walker",
                approximate,1794400008L);
        check(withinWindow.length==7 && "pm".equals(withinWindow[4]),
                "Third occurrence counts within 8 eligible messages; short messages do not evict");

        automodOn("outside-server","command","me","mod canali add #room",1794400000L);
        automodOn("outside-server","command","me","mod azione escalation",1794400000L);
        automodOn("outside-server","message","Walker",exact,1794400001L);
        for (int i=1;i<=6;i++) automodOn("outside-server","message","Walker",
                "other"+i+" no"+i+" common"+i,1794400001L+i);
        automodOn("outside-server","message","Walker",exact,1794400008L);
        check(automodOn("outside-server","message","Walker",approximate,
                1794400009L).length==1,
                "A matching message outside the last 8 eligible messages is not counted");

        automodOn("expired-server","command","me","mod canali add #room",1794400000L);
        automodOn("expired-server","command","me","mod azione escalation",1794400000L);
        automodOn("expired-server","message","Walker",exact,1794400001L);
        automodOn("expired-server","message","Walker",exact,1794400002L);
        check(automodOn("expired-server","message","Walker",approximate,
                1794401803L).length==1,
                "Occurrences older than Z=30 minutes do not contribute");

        // Keep historical two-occurrence acceptance checks using an explicit
        // setting, while the independent fresh-server tests verify the new defaults.
        eventAt(OTHER, "command", "#room", "me",
                "mod occorrenze 2",1794400000L);
        eventAt(OTHER, "command", "#room", "me",
                "mod ultimi 4",1794400000L);

        // Mentions are not words: two users talking to one another must not
        // trigger each other's history, even with hyphenated IRC nicknames.
        check(twoUserMessage("Nick-1", "Nick-2: ciao", 1794400000L).length == 1,
                "First addressed one-word message is safe");
        check(twoUserMessage("Nick-2", "Nick-1: salve", 1794400000L).length == 1,
                "Different sender does not inherit the first sender's history");
        check(twoUserMessage("Nick-1", "@Nick-2, ciao", 1794400000L).length == 1,
                "Repeated one-word message with nickname mention is too short");
        check(twoUserMessage("Nick-2", "Nick-1: salve", 1794400000L).length == 1,
                "Repeated short reply must not trigger escalation");
        check(twoUserMessage("Nick-2", "Nick-1: questa frase viene ripetuta",
                1794400000L).length == 1, "Long addressed message is monitored");
        String[] genuineRepeat = twoUserMessage("Nick-2",
                "Nick-1: questa frase viene ripetuta", 1794400000L);
        check(genuineRepeat.length == 7 && "pm".equals(genuineRepeat[4]),
                "Repeated multi-word content still triggers first warning");
        check(eventAt(OTHER, "message", "#room", "Target", repeat,
                1794400001L).length == 1, "First message not a violation");
        String[] warning = eventAt(OTHER, "message", "#room", "Target", repeat,
                1794400002L);
        check(warning.length == 7 && "pm".equals(warning[4]) &&
                        "Target".equals(warning[5]) &&
                        "non ripetere su #room".equals(warning[6]),
                "Default warning is a private channel-specific message");
        String[] kick = eventAt(OTHER, "message", "#room", "Target", repeat,
                1794400014L);
        check(kick.length == 7 && "kick".equals(kick[4]) &&
                        ("Target" + (char)9 + "non ripetere").equals(kick[6]),
                "Second repetition KICK reason must be non ripetere");
        eventAt(OTHER, "part", "#room", "Target", "", 1794400015L);
        eventAt(OTHER, "join", "#room", "Target", "", 1794400016L);
        check(eventAt(OTHER, "message", "#room", "Target", repeat,
                1794400020L).length == 1,
                "Rejoin clears message history but not infractions");
        String[] temporary = eventAt(OTHER, "message", "#room", "Target", repeat,
                1794400030L);
        check(temporary.length == 7 && "ktban".equals(temporary[4]) &&
                        ("Target" + (char)9 + "10m" + (char)9 + "non ripetere")
                                .equals(temporary[6]),
                "Third infraction requests KICK then timed BAN atomically");
        eventAt(OTHER, "quit", "#room", "Target", "", 1794400031L);
        eventAt(OTHER, "join", "#room", "Target", "", 1794400032L);
        eventAt(OTHER, "message", "#room", "Target", repeat, 1794400045L);
        String[] permanent = eventAt(OTHER, "message", "#room", "Target", repeat,
                1794400056L);
        check(permanent.length == 7 && "kban".equals(permanent[4]) &&
                        ("Target" + (char)9 + "non ripetere").equals(permanent[6]),
                "Fourth infraction requests KICK then permanent BAN atomically");
        String[] actionCounts = eventAt(OTHER, "command", "#room", "me",
                "mod stato", 1794400056L);
        check(actionCounts.length == 22 &&
                        java.util.Arrays.toString(actionCounts).contains("avvisi richiesti 2") &&
                        java.util.Arrays.toString(actionCounts).contains("kick richiesti 3") &&
                        java.util.Arrays.toString(actionCounts).contains("ban richiesti 2") &&
                        java.util.Arrays.toString(actionCounts).contains("utenti storici "),
                "Warnings, kicks and bans are counted without double-counting combos");
        eventAt(OTHER, "nick", "#room", "Target", "NewNick", 1794400057L);
        eventAt(OTHER, "message", "#room", "NewNick", repeat, 1794400070L);
        String[] renamed = eventAt(OTHER, "message", "#room", "NewNick", repeat,
                1794400082L);
        check(renamed.length == 7 && "kban".equals(renamed[4]),
                "Nick change preserves the escalation counter");
        String[] dropped = eventAt(OTHER, "command", "#room", "me",
                "mod canali drop #room", 1794400083L);
        check(dropped.length == 4 && dropped[3].contains("rimosso: #room"),
                "Channel drop is acknowledged");
        check(eventAt(OTHER, "message", "#room", "NewNick", repeat,
                1794400095L).length == 1,
                "Dropped channel must ignore repeated messages");
        eventAt(OTHER, "command", "#room", "me",
                "mod canali add #room", 1794400100L);
        check(eventAt(OTHER, "message", "#room", "NewNick", repeat,
                1794400102L).length == 1,
                "Readding dropped channel starts with clean message history");

        // Registered and channel-privileged users are whitelisted by default.
        String[] registered = eventAs(OTHER, "message", "#room", "RegUser",
                repeat, 1794400110L, "", "knownaccount");
        check(registered.length == 1, "Registered accounts are exempt by default");
        for (String prefix : new String[]{"+", "%", "@", "&", "~"}) {
            String[] privileged = eventAs(OTHER, "message", "#room",
                    "Privileged", repeat, 1794400111L, prefix, "*");
            check(privileged.length == 1, "Prefixed " + prefix + " is whitelisted");
        }
        String[] unknown = eventAs(OTHER, "message", "#room", "Unknown",
                repeat, 1794400112L, "", "");
        check(unknown.length == 4 && "who".equals(unknown[1]) &&
                        "#room".equals(unknown[2]),
                "Unknown account fails closed and requests bounded WHOX");
        String[] diagnostic = eventAt(OTHER, "command", "#room", "me",
                "mod stato", 1794400112L);
        check(diagnostic.length == 22 &&
                        java.util.Arrays.toString(diagnostic).contains("ricevuti ") &&
                        java.util.Arrays.toString(diagnostic).contains("esenti ") &&
                        java.util.Arrays.toString(diagnostic).contains("ignoti 1") &&
                        java.util.Arrays.toString(diagnostic).contains("monitorati "),
                "Status separates incoming, exempt, unknown and monitored");

        // A missing account tag is not evidence of exemption or guilt.
        // Keep known text evidence while withholding any moderation until
        // the IRC server supplies an authenticated account/logout.
        check(eventAs(OTHER, "message", "#room", "PendingUser", repeat,
                1794400113L, "", "").length == 1,
                "Unknown account retains first fingerprint without punishment");
        check(eventAs(OTHER, "message", "#room", "PendingUser", repeat,
                1794400114L, "", "").length == 1,
                "Unknown repeat is still not punished");
        String[] verifiedRepeat = eventAs(OTHER, "message", "#room", "PendingUser",
                repeat, 1794400115L, "", "*");
        check(verifiedRepeat.length == 7 && "pm".equals(verifiedRepeat[4]),
                "After confirmed logout, repeat uses retained unknown history");
        check(eventAs(OTHER, "message", "#room", "ExemptPending", repeat,
                1794400116L, "", "").length == 1,
                "Unknown future-exempt user is never punished");
        check(eventAs(OTHER, "message", "#room", "ExemptPending", repeat,
                1794400117L, "", "").length == 1,
                "Repeated unknown future-exempt user is never punished");
        check(eventAs(OTHER, "message", "#room", "ExemptPending", repeat,
                1794400118L, "", "registered").length == 1,
                "Confirmed registered exemption prevails over retained history");

        eventAt(OTHER, "command", "#room", "me",
                "mod azione kick", 1794400113L);
        eventAt(OTHER, "command", "#room", "me",
                "mod blacklist add trouble", 1794400114L);
        String[] blacklistList = eventAt(OTHER, "command", "#room", "me",
                "mod blacklist", 1794400115L);
        check(blacklistList.length == 4 &&
                        blacklistList[3].contains("trouble"),
                "Blacklist lists added authenticated accounts");
        check(eventAs(OTHER, "message", "#room", "VoiceUser",
                repeat, 1794400120L, "+", "trouble").length == 1,
                "First blacklisted voice message initializes history");
        String[] forced = eventAs(OTHER, "message", "#room", "VoiceUser",
                repeat, 1794400121L, "+", "trouble");
        check(forced.length == 7 && "blkmod".equals(forced[4]) &&
                        ("VoiceUser" + (char)9 + "trouble" + (char)9 +
                                "kick" + (char)9 + "10m").equals(forced[6]),
                "Blacklisted account overrides default voice and registered whitelist");
        eventAt(OTHER, "command", "#room", "me",
                "mod blacklist drop trouble", 1794400122L);
        check(eventAs(OTHER, "message", "#room", "VoiceUser",
                repeat, 1794400123L, "+", "trouble").length == 1,
                "Dropped blacklist account becomes exempt again");
        eventAt(OTHER, "command", "#room", "me",
                "mod whitelist categoria registrati off", 1794400124L);
        eventAt(OTHER, "command", "#room", "me",
                "mod whitelist add personal", 1794400125L);
        check(eventAs(OTHER, "message", "#room", "PersonalUser",
                repeat, 1794400126L, "", "personal").length == 1,
                "Individually whitelisted account stays exempt if category is off");
        eventAt(OTHER, "command", "#room", "me",
                "mod whitelist categoria voice off", 1794400127L);
        check(eventAs(OTHER, "message", "#room", "VoiceOther",
                repeat, 1794400128L, "+", "*").length == 1,
                "Voice can be excluded from default whitelist");
        String[] voiceUnprotected = eventAs(OTHER, "message", "#room",
                "VoiceOther", repeat, 1794400129L, "+", "*");
        check(voiceUnprotected.length == 7 &&
                        "blkmod".equals(voiceUnprotected[4]) &&
                        ("VoiceOther" + (char)9 + "*" + (char)9 +
                                "kick" + (char)9 + "10m").equals(voiceUnprotected[6]),
                "Voice category toggle requests verified logged-out override");

        // Persist preferences, not volatile message/infraction history.
        check(automodStorage.containsKey("automod.test-server"),
                "AutoMod must issue persistent C6 writes");
        String firstState = automodStorage.get("automod.test-server");
        check(firstState.startsWith("v2;") && firstState.contains("C#room")
                && firstState.contains("Wpersonal"),
                "Channels and individual account allowlist must be saved");
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, automod))),
                "AutoMod VM restart must load");
        String[] resumedChannels = eventAt(OTHER, "command", "#room", "me",
                "mod canali", 1794400130L);
        check(resumedChannels.length == 4 && resumedChannels[3].contains("#room"),
                "Previously approved channel must survive VM restart");
        String[] resumedWhite = eventAt(OTHER, "command", "#room", "me",
                "mod whitelist", 1794400131L);
        check(resumedWhite.length >= 7 && resumedWhite[3].contains("personal") &&
                        java.util.Arrays.toString(resumedWhite).contains("voice=off") &&
                        java.util.Arrays.toString(resumedWhite).contains("registrati=off"),
                "Account and category exceptions must survive VM restart");
        String[] resumedStatus = eventAt(OTHER, "command", "#room", "me",
                "mod stato", 1794400132L);
        check(resumedStatus.length == 22 &&
                        java.util.Arrays.toString(resumedStatus).contains("azione kick") &&
                        java.util.Arrays.toString(resumedStatus).contains("canali 1") &&
                        java.util.Arrays.toString(resumedStatus).contains("registrati=off") &&
                        java.util.Arrays.toString(resumedStatus).contains("voice=off"),
                "Action and channel counts must survive VM restart");

        byte[][] secondary = NativeLuaRuntime.dispatch(OTHER, "command",
                bytes("second-server"), bytes("#secondary"), bytes("me"),
                bytes("mod canali add #secondary"), bytes("normal"), 1794400133L,
                new byte[0][], new int[0], false, new byte[0][], false,
                true, automodSnapshot(), true);
        String[] secondaryResult = collect(secondary);
        check(secondaryResult.length == 4 && secondaryResult[3].contains("#secondary"),
                "Second network settings are editable independently");
        check(automodStorage.containsKey("automod.second-server") &&
                        !automodStorage.get("automod.test-server").contains("#secondary"),
                "Second network must not overwrite first network");
        String[] secondaryStatus = collect(NativeLuaRuntime.dispatch(
                OTHER, "command", bytes("second-server"), bytes("#secondary"),
                bytes("me"), bytes("mod stato"), bytes("normal"), 1794400133L,
                new byte[0][], new int[0], false, new byte[0][], false,
                true, automodSnapshot(), true));
        check(secondaryStatus.length == 22 &&
                        java.util.Arrays.toString(secondaryStatus).contains(
                                "utenti attuali 0; utenti storici 0") &&
                        java.util.Arrays.toString(secondaryStatus).contains(
                                "ricevuti 0"),
                "Status must not mix user history and counters from other networks");
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, automod))),
                "Second restart must load AutoMod");
        byte[][] secondaryRestored = NativeLuaRuntime.dispatch(OTHER, "command",
                bytes("second-server"), bytes("#secondary"), bytes("me"),
                bytes("mod canali"), bytes("normal"), 1794400134L,
                new byte[0][], new int[0], false, new byte[0][], false,
                true, automodSnapshot(), true);
        check(collect(secondaryRestored)[3].contains("#secondary"),
                "Settings for second network survive VM restart");

        // Legacy v2 persisted counters and recent user histories must migrate
        // without pretending that older, expired users can be reconstructed.
        automodStorage.put("automod.migration-server",
                "v1;1;80;3;30;3;5;10m;monitor;pvt;000000\nC#room");
        automodStorage.put("amst.migration-server",
                "v2;5;2;1;2;1;1;0;0\n#room\toldnick\t1\t1794400130\t1794400131\t1794400132\t1794400132:salve ciao amico");
        String[] legacyStatus = collect(NativeLuaRuntime.dispatch(
                OTHER, "command", bytes("migration-server"), bytes("#room"),
                bytes("me"), bytes("mod stato"), bytes("normal"), 1794400134L,
                new byte[0][], new int[0], false, new byte[0][], false,
                true, automodSnapshot(), true));
        check(legacyStatus.length == 22 &&
                        java.util.Arrays.toString(legacyStatus).contains(
                                "utenti attuali 1; utenti storici 1") &&
                        java.util.Arrays.toString(legacyStatus).contains(
                                "ricevuti 5; esenti 2; ignoti 1") &&
                        java.util.Arrays.toString(legacyStatus).contains(
                                "soglia 80%; occorrenze 3; ultimi 4") &&
                        java.util.Arrays.toString(legacyStatus).contains(
                                "pausa 5s"),
                "v2 migration retains historical counters and seeds user history: " +
                        java.util.Arrays.toString(legacyStatus));
        byte[][] migratedRoster = new byte[][]{
                bytes("oldnick"), bytes(""), bytes("ident"),
                bytes("host.example"), bytes("*")};
        collect(NativeLuaRuntime.dispatch(OTHER, "message",
                bytes("migration-server"), bytes("#room"), bytes("oldnick"),
                bytes("unrelated three words"), bytes("normal"), 1794400135L,
                new byte[0][], new int[0], false,
                migratedRoster, false, true, automodSnapshot(), true));
        check(automodStorage.get("amst.migration-server").startsWith("v3;"),
                "A v2 history is persisted in v3 after the next message");

        // Fill the documented maximum configuration on one network. This is
        // substantially larger than the former 384-byte persistent value cap.
        for (int i = 1; i <= 15; i++) {
            String channelName = "#c" + "x".repeat(58)
                    + String.format(java.util.Locale.ROOT, "%02d", i);
            String[] result = eventAt(OTHER, "command", "#room", "me",
                    "mod canali add " + channelName, 1794400140L + i);
            check("OK".equals(result[0]), "Adding maximum channel entry should work");
        }
        for (int i = 1; i <= 31; i++) {
            String account = "w" + "x".repeat(60)
                    + String.format(java.util.Locale.ROOT, "%02d", i);
            String[] result = eventAt(OTHER, "command", "#room", "me",
                    "mod whitelist add " + account, 1794400170L + i);
            check("OK".equals(result[0]), "Adding maximum whitelist entry should work");
        }
        for (int i = 1; i <= 32; i++) {
            String account = "b" + "y".repeat(60)
                    + String.format(java.util.Locale.ROOT, "%02d", i);
            String[] result = eventAt(OTHER, "command", "#room", "me",
                    "mod blacklist add " + account, 1794400210L + i);
            check("OK".equals(result[0]), "Adding maximum blacklist entry should work");
        }
        String capacityState = automodStorage.get("automod.test-server");
        check(capacityState != null && bytes(capacityState).length > 4096 &&
                        bytes(capacityState).length <= 8192,
                "Full per-network AutoMod preferences must fit 8 KiB");
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, automod))),
                "Large saved AutoMod preferences must survive reload");
        String[] fullState = eventAt(OTHER, "command", "#room", "me",
                "mod stato", 1794400250L);
        check(fullState.length == 22 &&
                        java.util.Arrays.toString(fullState).contains("canali 16") &&
                        java.util.Arrays.toString(fullState).contains("white 32") &&
                        java.util.Arrays.toString(fullState).contains("black 32") &&
                        java.util.Arrays.toString(fullState).contains("altri (/lua mod whitelist)") &&
                        java.util.Arrays.toString(fullState).contains("altri (/lua mod blacklist)"),
                "All maximum-size channel and account exception lists must restore");

        // IRC-facing warnings may not disclose the internal script name,
        // regardless of whether sent publicly, via PM, or via NOTICE.
        eventAt(OTHER, "command", "#room", "me",
                "mod azione avviso", 1794400260L);
        for (String method : new String[]{"pvt", "notice"}) {
            String nick = method.equals("pvt") ? "TestPrivate" : "TestNotice";
            eventAt(OTHER, "command", "#room", "me",
                    "mod avviso " + method, 1794400270L);
            check(eventAs(OTHER, "message", "#room", nick, repeat,
                    1794400271L, "", "*").length == 1,
                    "First " + method + " message initializes history");
            String[] response = eventAs(OTHER, "message", "#room", nick, repeat,
                    1794400272L, "", "*");
            check(response.length == 7 &&
                            (method.equals("pvt") ? "pm" : "notice").equals(response[4]) &&
                            nick.equals(response[5]) &&
                            "non ripetere su #room".equals(response[6]),
                    "The " + method + " warning must not disclose the script name");
        }

        eventAt(OTHER, "command", "#room", "me",
                "mod avviso pubblico", 1794400280L);
        check(eventAs(OTHER, "message", "#room", "TestPublic", repeat,
                1794400281L, "", "*").length == 1,
                "First public-warning message initializes history");
        String[] publicWarning = eventAs(OTHER, "message", "#room", "TestPublic", repeat,
                1794400282L, "", "*");
        check(publicWarning.length == 7 && "send".equals(publicWarning[4]) &&
                        "#room".equals(publicWarning[5]) &&
                        "TestPublic: non ripetere".equals(publicWarning[6]),
                "Explicit public warning has the short nick-prefixed format");

        // A transport disconnect must not clear the recent escalation state,
        // and a new Lua worker must restore it from per-script storage.
        eventAt(OTHER, "command", "#room", "me",
                "mod azione escalation", 1794400283L);
        check(eventAs(OTHER, "message", "#room", "Retained", repeat,
                1794400284L, "", "*").length == 1,
                "Fresh nickname initializes persisted history");
        String[] retainedWarn = eventAs(OTHER, "message", "#room", "Retained", repeat,
                1794400285L, "", "*");
        check(retainedWarn.length == 7 && "send".equals(retainedWarn[4]),
                "First infraction on persisted history is a warning");
        String[] beforeDisconnect = eventAt(OTHER, "command", "#room", "me",
                "mod stato", 1794400286L);
        eventAt(OTHER, "disconnected", "", "", "", 1794400287L);
        String[] afterDisconnect = eventAt(OTHER, "command", "#room", "me",
                "mod stato", 1794400288L);
        check(afterDisconnect.length == 22 &&
                        java.util.Arrays.toString(afterDisconnect).contains("utenti attuali ") &&
                        java.util.Arrays.toString(afterDisconnect).contains("ricevuti ") &&
                        java.util.Arrays.equals(afterDisconnect,beforeDisconnect),
                "Disconnect preserves active fingerprints and cumulative counters");
        check(automodStorage.containsKey("amst.test-server"),
                "Active AutoMod state is saved separately from configuration");
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, automod))),
                "Worker restart restores persisted state");
        String[] afterWorkerRestart = eventAt(OTHER, "command", "#room", "me",
                "mod stato", 1794400290L);
        check(afterWorkerRestart.length == 22 &&
                        java.util.Arrays.equals(afterWorkerRestart,beforeDisconnect),
                "Counters and active users survive a Lua VM restart");
        String[] nextEscalation = eventAs(OTHER, "message", "#room", "Retained", repeat,
                1794400300L, "", "*");
        check(nextEscalation.length == 7 && "kick".equals(nextEscalation[4]),
                "Second infraction KICKs after disconnect and Lua restart");
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER, automod))),
                "Worker reload for expiration test succeeds");
        check(eventAs(OTHER, "message", "#room", "Retained", repeat,
                1794402301L, "", "*").length == 1,
                "Expired message and escalation history is dropped after reload");
        String[] freshWarn = eventAs(OTHER, "message", "#room", "Retained", repeat,
                1794402302L, "", "*");
        check(freshWarn.length == 7 && "send".equals(freshWarn[4]),
                "New natural-expiry window starts from first warning");


        // Reset statistics independently of active infraction histories and settings.
        automodOn("stats-only-server", "command", "me",
                "mod canali add #room", 1794406000L);
        automodOn("stats-only-server", "command", "me",
                "mod azione escalation", 1794406000L);
        for (int i = 0; i < 3; i++)
            automodOn("stats-only-server", "message", "RepeatUser",
                    "hello hello world", 1794406001L + i);
        String statsBefore = automodStorage.get("amst.stats-only-server");
        check(statsBefore != null && statsBefore.contains("\n#room\t") &&
                        !statsBefore.startsWith("v3;0;0;0;0;0;0;0;0;0"),
                "AutoMod has cumulative counters and active infraction history");
        String historicalRows = statsBefore.substring(statsBefore.indexOf('\n'));
        String configBefore = automodStorage.get("automod.stats-only-server");
        automodOn("stats-only-server", "command", "me",
                "mod stats reset", 1794406004L);
        String statsAfter = automodStorage.get("amst.stats-only-server");
        check(statsAfter.startsWith("v3;0;0;0;0;0;0;0;0;0") &&
                        statsAfter.substring(statsAfter.indexOf('\n')).equals(historicalRows) &&
                        configBefore.equals(automodStorage.get("automod.stats-only-server")),
                "Stats-only reset must preserve all persisted messages, escalation and config");
        String[] afterReset = automodOn("stats-only-server", "message",
                "RepeatUser", "hello hello world", 1794406005L);
        check(java.util.Arrays.toString(afterReset).contains("(kick)"),
                "Next repeated message after stats reset must retain escalation level");

        // Standalone Collector: load the actual shipped Lua source and exercise
        // generic script actions, rather than a Java host-side collector.
        automodStorage.clear();
        automodActive = true;
        String collectorSource = Files.readString(
                Path.of("docs/lua-examples/moderation_collector.lua"));
        String collectorLoad = decode(NativeLuaRuntime.load(ID, bytes(collectorSource)));
        check("OK".equals(collectorLoad),
                "Standalone collector Lua source must load: " + collectorLoad);

        String[] collectorKick = collectorEvent("kick", "ChannelOp", "spam",
                "Target", 1794405000L);
        check(collectorKick.length == 4 && "OK".equals(collectorKick[0]) &&
                        "history".equals(collectorKick[1]) &&
                        "#room".equals(collectorKick[2]) &&
                        ("Target" + (char)9 + "1").equals(collectorKick[3]),
                "KICK asks for the target's last stored channel message");
        String[] kickHistory = historyWithStoredSender();
        check(kickHistory.length == 4 && "journal".equals(kickHistory[1]) &&
                        kickHistory[3].contains("\"event\":\"kick\"") &&
                        kickHistory[3].contains("\"operator\":\"ChannelOp\"") &&
                        kickHistory[3].contains("\"reason\":\"spam\"") &&
                        kickHistory[3].contains("\"last_message\":{") &&
                        kickHistory[3].contains("\"ident\":\"saved-ident\"") &&
                        kickHistory[3].contains("\"host\":\"saved.host.example\"") &&
                        kickHistory[3].contains("Messaggio precedente"),
                "KICK JSONL must contain operator, reason and SQLite message/identity");

        String[] collectorAutoMod = collectorEvent("moderation_log", "Target",
                "AutoMod test-ser/#room Target 78.0% infrazione 2 (mute)",
                "automod_antiripetizione.lua", 1794405010L);
        check(collectorAutoMod.length == 4 && "history".equals(collectorAutoMod[1]) &&
                        ("Target" + (char)9 + "2").equals(collectorAutoMod[3]),
                "AutoMod mute decision asks for last historical public message");
        String[] autoHistory = collectorEvent("history", "Target",
                "Messaggio ripetuto", "2", 1794405010L);
        check(autoHistory.length == 4 && "journal".equals(autoHistory[1]) &&
                        autoHistory[3].contains("\"event\":\"automod\"") &&
                        autoHistory[3].contains("\"action\":\"mute\"") &&
                        autoHistory[3].contains("\"similarity_percent\":78.0") &&
                        autoHistory[3].contains("\"infraction_level\":2") &&
                        autoHistory[3].contains("Messaggio ripetuto"),
                "AutoMod JSONL must contain action, detection data and context");

        String[] collectorBan = collectorEvent("ban", "ChannelOp",
                "Target!*@*", "", 1794405020L);
        check(collectorBan.length == 4 && "history".equals(collectorBan[1]) &&
                        ("Target" + (char)9 + "3").equals(collectorBan[3]),
                "Exact-nick ban requests target history");
        String[] banHistory = collectorEvent("history", "Target",
                "Ultimo ban", "3", 1794405019L);
        check(banHistory.length == 4 && "journal".equals(banHistory[1]) &&
                        banHistory[3].contains("\"event\":\"ban\"") &&
                        banHistory[3].contains("\"operator\":\"ChannelOp\"") &&
                        banHistory[3].contains("\"ban_mask\":\"Target!*@*\""),
                "Observed ban JSONL must contain setter, mask and message context");

        String[] ambiguous = collectorEvent("ban", "ChannelOp", "*!*@other.example",
                "", 1794405030L);
        check(ambiguous.length == 4 && "journal".equals(ambiguous[1]) &&
                        ambiguous[3].contains("\"nickname\":null") &&
                        ambiguous[3].contains("\"last_message\":null"),
                "Generic unmatched ban must not invent a victim or chat evidence");

        // The imported AutoMod filename can differ from the repository example.
        // A previously hardcoded filename silently discarded these real events.
        String[] renamedAutoMod = collectorEvent("moderation_log", "Target",
                "AutoMod test-ser/#room Target 100.0% infrazione 1 (avviso)",
                "automod.lua", 1794405031L);
        check(renamedAutoMod.length == 4 && "history".equals(renamedAutoMod[1]) &&
                        ("Target" + (char)9 + "4").equals(renamedAutoMod[3]),
                "Collector must capture AutoMod reports from automod.lua");
        String[] renamedHistory = collectorEvent("history", "Target",
                "Ultimo messaggio avvisato", "4", 1794405030L);
        check(renamedHistory.length == 4 &&
                        "journal".equals(renamedHistory[1]) &&
                        renamedHistory[3].contains("\"action\":\"avviso\"") &&
                        renamedHistory[3].contains("\"source_script\":\"automod.lua\"") &&
                        renamedHistory[3].contains("Ultimo messaggio avvisato"),
                "Renamed AutoMod warning must be archived with last message");

        String[] customAutoMod = collectorEvent("moderation_log", "Target",
                "AutoMod test-ser/#room Target 75.0% infrazione 2 (kick)",
                "my_custom_script.lua", 1794405032L);
        check(customAutoMod.length == 4 &&
                        ("Target" + (char)9 + "5").equals(customAutoMod[3]),
                "Collector must not rely on any AutoMod source filename");
        String[] customHistory = collectorEvent("history", "Target",
                "Ultima ripetizione", "5", 1794405031L);
        check(customHistory.length == 4 &&
                        customHistory[3].contains("\"action\":\"kick\"") &&
                        customHistory[3].contains("\"source_script\":\"my_custom_script.lua\""),
                "AutoMod kick is retained under a custom script name");

        String[] unrelatedLog = collectorEvent("moderation_log", "Target",
                "Other script called moderation", "automod.lua", 1794405033L);
        check(unrelatedLog.length == 1 && "OK".equals(unrelatedLog[0]),
                "Do not archive unrelated Lua logs as AutoMod events");
        String[] forgedNick = collectorEvent("moderation_log", "Target",
                "AutoMod test-ser/#room SomeoneElse 75.0% infrazione 1 (avviso)",
                "automod.lua", 1794405034L);
        check(forgedNick.length == 1 && "OK".equals(forgedNick[0]),
                "Do not attribute AutoMod records to the wrong nickname");

        String[] off = collectorEvent("command", "self", "collector off",
                "", 1794405040L);
        check("OK".equals(off[0]) &&
                        "off".equals(automodStorage.get("collector.test-server")),
                "OFF state must be persisted by the Lua script");
        String[] silent = collectorEvent("kick", "ChannelOp", "again",
                "Target", 1794405050L);
        check(silent.length == 1 && "OK".equals(silent[0]),
                "With Collector OFF: no SQLite history request or journal action");
        String[] on = collectorEvent("command", "self", "collector on",
                "", 1794405060L);
        check("OK".equals(on[0]) &&
                        "on".equals(automodStorage.get("collector.test-server")),
                "ON state must be persisted by the Lua script");
        check(collectorEvent("kick", "ChannelOp", "again",
                "Target", 1794405070L).length == 4,
                "Collector resumes after ON");
        String[] offWithPending = collectorEvent("command", "self", "collector off",
                "", 1794405071L);
        check(offWithPending.length == 7 &&
                        "journal".equals(offWithPending[1]) &&
                        offWithPending[3].contains("\"event\":\"kick\"") &&
                        offWithPending[3].contains("\"last_message\":null") &&
                        "show".equals(offWithPending[4]),
                "OFF flushes already detected moderation events before stopping");
        collectorEvent("command", "self", "collector on", "", 1794405072L);
        check(collectorEvent("kick", "ChannelOp", "disconnect",
                "Target", 1794405073L).length == 4,
                "A pending record remains before disconnection");

        String[] disconnectedCollector = collectorEvent("disconnected", "", "",
                "", 1794405080L);
        check(disconnectedCollector.length == 4 &&
                        "journal".equals(disconnectedCollector[1]) &&
                        disconnectedCollector[3].contains("\"event\":\"kick\"") &&
                        disconnectedCollector[3].contains("\"last_message\":null"),
                "A disconnect must flush pending moderation records without fabricating context");

        // Scope defaults to all channels, then persists per-network selection.
        String[] filtered = collectorEvent("command", "self",
                "collector channels add #room", "", 1794405090L);
        check("only:#room".equals(automodStorage.get("colch.test-server")) &&
                        java.util.Arrays.toString(filtered).contains("show"),
                "Adding one channel persists an allowlist");
        String[] otherChannel = collect(NativeLuaRuntime.dispatch(ID, "kick",
                bytes("test-server"), bytes("#elsewhere"), bytes("Operator"),
                bytes("spam"), bytes("Target"), 1794405091L,
                new byte[0][], new int[0], false, new byte[0][], false,
                true, automodSnapshot(), true));
        check(otherChannel.length == 1 && "OK".equals(otherChannel[0]),
                "Collector ignores KICK outside selected channels");
        collectorEvent("command", "self", "collector channels del #room",
                "", 1794405092L);
        check("none".equals(automodStorage.get("colch.test-server")),
                "Removing the last channel must not silently enable all channels");
        check(collectorEvent("kick", "Operator", "spam", "Target",
                1794405093L).length == 1,
                "Empty selection excludes every channel");
        collectorEvent("command", "self", "collector channels all",
                "", 1794405094L);
        check("all".equals(automodStorage.get("colch.test-server")),
                "Explicit all mode restores original monitoring behavior");
        check(collectorEvent("kick", "Operator", "spam", "Target",
                1794405095L).length == 4,
                "All channels mode still requests SQLite context");

        String[] awaitingConfirmation = collectorEvent("command", "self",
                "collector exportreset", "", 1794405096L);
        check(awaitingConfirmation.length == 4 &&
                        "show".equals(awaitingConfirmation[1]),
                "Collector reset must require an explicit confirm command");
        String[] confirmed = collectorEvent("command", "self",
                "collector exportreset confirm", "", 1794405097L);
        check(confirmed.length == 10 &&
                        "journal".equals(confirmed[1]) &&
                        "rotate".equals(confirmed[4]) &&
                        "show".equals(confirmed[7]),
                "Confirmed rotation flushes pending events before rotating");
        String[] recoveredArchive = collectorEvent("command", "self",
                "collector archive", "", 1794405098L);
        check(recoveredArchive.length == 7 &&
                        "archive".equals(recoveredArchive[1]),
                "A cancelled archive share can be re-requested");
        // AutoMod B: two recognized announcements within 20m, then one more
        // recognized announcement immediately advances the shared escalation.
        automodStorage.clear();
        automodActive = true;
        check("OK".equals(decode(NativeLuaRuntime.load(OTHER,
                        Files.readAllBytes(Path.of("tools/lua-native-poc/fixtures/automod_annunci.lua"))))),
                "AutoMod B must reload with isolated persistent state");
        eventAt(OTHER, "command", "#room", "self", "b canali add #room", 1794406000L);
        eventAt(OTHER, "command", "#room", "self", "b on", 1794406001L);
        eventAt(OTHER, "command", "#room", "self", "b modo live", 1794406002L);
        String[] firstB = eventAs(OTHER, "message", "#room", "Target",
                "f per m011", 1794406010L, "", "*");
        check(!java.util.Arrays.asList(firstB).contains("pm"),
                "First B occurrence must not warn");
        String[] repeatedB = eventAs(OTHER, "message", "#room", "Target",
                "f per m010", 1794406020L, "", "*");
        check(java.util.Arrays.asList(repeatedB).contains("pm"),
                "Second recognized B occurrence must trigger first-level warning");
        String[] nextB = eventAs(OTHER, "message", "#room", "Target",
                "f per m09", 1794406030L, "", "*");
        check(java.util.Arrays.asList(nextB).contains("tmute") &&
                        java.util.Arrays.asList(nextB).contains("Target\t2m"),
                "After the warning, one B message must request a 2m timed mute");
        String[] thirdB = eventAs(OTHER, "message", "#room", "Target",
                "ragazze in privato", 1794406040L, "", "*");
        check(java.util.Arrays.asList(thirdB).contains("kick"),
                "Third B infraction must request kick");
        String[] fourthB = eventAs(OTHER, "message", "#room", "Target",
                "f per m07", 1794406050L, "", "*");
        check(java.util.Arrays.asList(fourthB).contains("tmute") &&
                        java.util.Arrays.asList(fourthB).contains("Target\t3h"),
                "Fourth B infraction must request 3h server-managed mute");
        String[] fifthB = eventAs(OTHER, "message", "#room", "Target",
                "f per m06", 1794406060L, "", "*");
        check(java.util.Arrays.asList(fifthB).contains("kban"),
                "Fifth B infraction must request atomic kick and ban");
        String[] expiredB = eventAs(OTHER, "message", "#room", "Target",
                "f per m05", 1794406060L + 86401L, "", "*");
        check(!java.util.Arrays.asList(expiredB).contains("kban"),
                "Old escalation expires after 24h without further infractions");
        // A new authenticated person behind the same host cannot inherit
        // anonymous history from a different nickname.
        String[] differentUser = eventAs(OTHER, "message", "#room", "Second",
                "f per m011", 1794406070L, "", "different-account");
        check(!java.util.Arrays.asList(differentUser).contains("kban") &&
                        !java.util.Arrays.asList(differentUser).contains("tmute"),
                "A distinct account on the same host must not inherit a ban");
        automodActive = false;

        NativeLuaRuntime.unload(ID);
        check("OK".equals(decode(NativeLuaRuntime.load(ID, bytes(collectorSource)))),
                "Collector source reloads cleanly after channel changes");
        check(collectorEvent("kick", "Operator", "spam", "Target",
                1794405100L).length == 4,
                "Persisted ALL channel scope is restored after reload");

        // Collector V2: source must remain importable within native Lua limit.
        check(bytes(collectorSource).length <= 131072,
                "Collector V2 must fit the Lua 128 KiB source limit");
        check(collectorEvent("message", "Target",
                "cerco persone in privato", "normal", 1794405110L).length == 1,
                "The first ordinary message stays only in bounded memory");
        String[] repeatTwo = collectorEvent("message", "Target",
                "cerco persone in privato", "normal", 1794405111L);
        check(repeatTwo.length == 4 && "journal".equals(repeatTwo[1]) &&
                        repeatTwo[3].contains("\"schema\":2") &&
                        repeatTwo[3].contains("\"event\":\"candidate\"") &&
                        repeatTwo[3].contains("\"candidate_stage\":\"repeat_2\"") &&
                        repeatTwo[3].contains("\"execution\":\"shadow_only\"") &&
                        repeatTwo[3].contains("\"context_messages\":[{"),
                "Second matching message is logged as shadow-only evidence");
        String[] repeatThree = collectorEvent("message", "Target",
                "cerco persone in privato", "normal", 1794405112L);
        check(repeatThree.length == 4 &&
                        repeatThree[3].contains("\"candidate_stage\":\"would_warn\"") &&
                        repeatThree[3].contains("\"candidate_occurrences\":3"),
                "Third matching message simulates a warning, never sends one");
        String[] repeatFour = collectorEvent("message", "Target",
                "cerco persone in privato", "normal", 1794405113L);
        check(repeatFour.length == 4 &&
                        "journal".equals(repeatFour[1]) &&
                        repeatFour[3].contains("would_mute_120s") &&
                        repeatFour[3].contains("shadow_only"),
                "Fourth matching message is audit-only, no IRC moderation request");
        String[] kickWithContext = collectorEvent("kick", "ChannelOp",
                "spam", "Target", 1794405114L);
        check(kickWithContext.length == 4 && "history".equals(kickWithContext[1]),
                "Observed kick still requests SQLite history");
        String contextToken = kickWithContext[3].substring(
                kickWithContext[3].lastIndexOf('\t') + 1);
        String[] missingSql = collectorEvent("history", "Target",
                "", contextToken, 0L);
        check(missingSql.length == 4 &&
                        missingSql[3].contains("\"history_status\":\"not_found_in_last_200\"") &&
                        missingSql[3].contains("\"context_messages\":[{") &&
                        missingSql[3].contains("\"source\":\"live_buffer\"") &&
                        missingSql[3].contains("\"message_age_seconds\":1"),
                "SQLite miss retains observed context and an explicit reason");

        // A separate observed IRC KICK may be associated with a recent
        // AutoMod request, but only as a temporal correlation, not proof.
        String[] request = collectorEvent("moderation_log", "Target",
                "AutoMod test-ser/#room Target 81.0% infrazione 2 (kick)",
                "automod.lua", 1794405120L);
        check(request.length == 4 && "history".equals(request[1]),
                "AutoMod request remains an independent history-bearing event");
        String[] observedKick = collectorEvent("kick", "ChannelOp",
                "non ripetere", "Target", 1794405122L);
        String kickToken = observedKick[3].substring(
                observedKick[3].lastIndexOf('\t') + 1);
        String[] linked = collectorEvent("history", "Target",
                "", kickToken, 0L);
        check(linked.length == 4 &&
                        linked[3].contains("\"correlation\":\"same_nick_10s\"") &&
                        linked[3].contains("\"case_id\":\""),
                "Correlate same-channel/nick nearby KICK, without confirming cause");


        // Collector V2 must also log very short repeated phrases.
        check(collectorEvent("message", "Target", "ciao",
                "normal", 1794405130L).length == 1 &&
                collectorEvent("message", "Target", "ciao",
                "normal", 1794405131L).length == 1,
                "One-word repetitions must remain below the minimum");
        check(collectorEvent("message", "Target", "cerco f",
                "normal", 1794405132L).length == 1,
                "First two-word message is buffered, not archived");
        String[] twoWords = collectorEvent("message", "Target", "cerco f",
                "normal", 1794405133L);
        check(twoWords.length == 4 &&
                "journal".equals(twoWords[1]) &&
                twoWords[3].contains("repeat_2") &&
                twoWords[3].contains("cerco f"),
                "Repeated two-word messages must produce shadow-only evidence");
        String[] twoWordWarning = collectorEvent("message", "Target", "cerco f",
                "normal", 1794405134L);
        check(twoWordWarning.length == 4 &&
                twoWordWarning[3].contains("would_warn"),
                "Three repeated two-word messages simulate a warning");
        String[] twoWordMute = collectorEvent("message", "Target", "cerco f",
                "normal", 1794405135L);
        check(twoWordMute.length == 4 &&
                twoWordMute[3].contains("would_mute_120s"),
                "Four repeated two-word messages simulate a mute");
        check(collectorEvent("message", "Target", "m 08",
                "normal", 1794405136L).length == 1,
                "First short message containing numbers is buffered");
        String[] numericShort = collectorEvent("message", "Target", "m 08",
                "normal", 1794405137L);
        check(numericShort.length == 4 &&
                numericShort[3].contains("repeat_2") &&
                numericShort[3].contains("m 08"),
                "Repeated two-word numeric message preserves digits in evidence");

        // Explicit compound moderation API must remain one structured action,
        // including when the command originates in the server tab.
        byte[] ejectScript = Files.readAllBytes(
                Path.of("docs/lua-examples/espelli.lua"));
        check(ejectScript.length <= 131072, "Eject example fits source limit");
        check("OK".equals(decode(NativeLuaRuntime.load(ID, ejectScript))),
                "Exact user-facing Eject script should load");
        String[] fromServer = event(ID, "command", "", "", "espelli #room Target");
        check(fromServer.length == 4 && "OK".equals(fromServer[0]) &&
                        "eject".equals(fromServer[1]) &&
                        "#room".equals(fromServer[2]) &&
                        "Target\tutente non gradito".equals(fromServer[3]),
                "Server-tab eject must emit one validated compound action");
        String[] fromChannel = event(ID, "command", "#room", "", "espelli Target");
        check(fromChannel.length == 4 && "eject".equals(fromChannel[1]) &&
                        "#room".equals(fromChannel[2]),
                "Channel-tab eject should emit the same structured action");

        String[] wrongTab = event(ID, "command", "#room", "",
                "espelli #other Target");
        check(wrongTab.length == 4 && "show".equals(wrongTab[1]),
                "Eject may not retarget another channel from an opened channel");
        String[] invalidNickname = event(ID, "command", "#room", "",
                "espelli Bad!Nick");
        check(invalidNickname.length == 4 && "show".equals(invalidNickname[1]),
                "Eject must reject malformed nicknames locally");

        byte[] killScript = Files.readAllBytes(Path.of("docs/lua-examples/kill.lua"));
        check("OK".equals(decode(NativeLuaRuntime.load(ID, killScript))), "Kill example loads");
        String[] killServer = event(ID, "command", "", "", "kill #room Target");
        check(killServer.length == 4 && "ejectr".equals(killServer[1]) &&
                        "#room".equals(killServer[2]) &&
                        "Target\tutente non gradito".equals(killServer[3]),
                "Kill emits one distinct structured action");
        String[] killChannel = event(ID, "command", "#room", "", "kill Target");
        check(killChannel.length == 4 && "ejectr".equals(killChannel[1]),
                "Kill works from channel tab");
        String[] killWrong = event(ID, "command", "#room", "", "kill #other Target");
        check(killWrong.length == 4 && "show".equals(killWrong[1]),
                "Kill cannot target another channel");
        String[] killOther = event(ID, "command", "#room", "", "espelli Target");
        check(killOther.length == 1, "Kill does not intercept Espelli");
        String[] killBad = event(ID, "command", "#room", "", "kill Bad!Nick");
        check(killBad.length == 4 && "show".equals(killBad[1]), "Kill rejects invalid nick");

        NativeLuaRuntime.unload(ID);
        check(NativeLuaRuntime.dispatch(ID, "message", bytes("test-server"),
                bytes("#x"), bytes("a"), bytes("b"), bytes("normal"), 0L,
                new byte[0][], new int[0], false,
                new byte[0][], false, false, new byte[0][], false) == null,
                "Unloaded script must disappear");
        NativeLuaRuntime.clear();
        System.out.println("Native Lua script JNI: commands, channel snapshots and sandbox acceptance passed.");
    }
}
