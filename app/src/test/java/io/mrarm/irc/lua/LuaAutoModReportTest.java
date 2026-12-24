package io.mrarm.irc.lua;

import org.junit.Test;

import static org.junit.Assert.*;

public class LuaAutoModReportTest {
    private static final String SERVER = "test-server";
    private static final String CHANNEL = "#room";
    private static final String NICK = "Nick-2";

    private String render(String text) {
        return LuaAutoModReport.fromEventLog("message", SERVER, CHANNEL, NICK, text);
    }

    @Test public void warningIsShownLocallyEvenWithoutKickOrBan() {
        String message = render(
                "AutoMod test-ser/#room Nick-2 100.0% infrazione 1 (avviso)");
        assertNotNull(message);
        assertTrue(message.contains("#room - Nick-2"));
        assertTrue(message.endsWith(", AVVISO"));
        assertFalse(message.contains("richiesto"));
        assertFalse(message.contains("esito non confermato"));
    }

    @Test public void escalationDecisionsAreDistinguishedFromSentCommands() {
        assertTrue(render("AutoMod test-ser/#room Nick-2 85.2% infrazione 2 (kick)")
                .contains("KICK"));
        assertTrue(render("AutoMod test-ser/#room Nick-2 100.0% infrazione 3 (tbankick)")
                .contains("KICK + BAN TEMPORANEO"));
        assertTrue(render("AutoMod test-ser/#room Nick-2 99.9% infrazione 4 (bankick)")
                .contains("KICK + BAN"));
        assertTrue(render("AutoMod test-ser/#room Nick-2 80.0% infrazione 1 (monitor)")
                .contains("MONITORAGGIO"));
    }

    @Test public void autoModBUsesConcentrationAndTimedMuteLabel() {
        String notice = render("AutoModB test-ser/#room Nick-2 66.7% infrazione 1 (avviso)");
        assertNotNull(notice);
        assertTrue(notice.contains("concentrazione 66.7%"));
        assertTrue(notice.endsWith("AVVISO"));
        assertTrue(render("AutoModB test-ser/#room Nick-2 80.0% infrazione 2 (tmute)")
                .contains("MUTE TEMPORANEO"));
        assertNull(render("AutoModB wrong-id/#room Nick-2 80.0% infrazione 2 (tmute)"));
    }

    @Test public void autoModV4UsesBinaryAdClassificationNotConcentration() {
        String ad = render("AutoModV4 test-ser/#room Nick-2 100.0% infrazione 1 (monitor) motore B");
        assertNotNull(ad);
        assertTrue(ad.contains("annunci riconosciuti"));
        assertFalse(ad.contains("concentrazione"));
        assertTrue(ad.contains("MONITORAGGIO"));
        String generic = render("AutoModV4 test-ser/#room Nick-2 75.0% infrazione 3 (tmute) motore A");
        assertNotNull(generic);
        assertTrue(generic.contains("ripetizione 75.0%"));
        assertTrue(generic.contains("MUTE TEMPORANEO"));
    }

    @Test public void engineCDisplaysMonitorAndLiveDecisions() {
        String line = "AutoModV4 test-ser/#room Nick-2 100.0% infrazione 0 (monitor) motore C"
                + " rule C_YOUNG_FAST score 3 threshold 3 count 3 refs -";
        String notice = render(line);
        assertNotNull(notice);
        assertTrue(notice.contains("schema antispam C"));
        assertTrue(notice.contains("MONITORAGGIO"));
        assertFalse(notice.contains("infrazione"));
        assertNull(render(line.replace("infrazione 0", "infrazione 1")));
        assertNull(render(line.replace("(monitor)", "(tban)")));
        String live = line.replace("infrazione 0 (monitor)", "infrazione 2 (tmute)");
        assertTrue(render(live).contains("infrazione 2, MUTE TEMPORANEO"));
    }

    @Test public void engineB2DisplaysMonitorAndLiveDecisionsDistinctFromB1() {
        String line = "AutoModV4 test-ser/#room Nick-2 75.0% infrazione 0 (monitor) motore B2"
                + " rule B2_HOUR score 3 threshold 3 count 3 refs -";
        assertTrue(render(line).contains("annunci B2"));
        assertTrue(render(line).contains("75.0%"));
        assertNull(render(line.replace("infrazione 0", "infrazione 1")));
        assertNull(render(line.replace("(monitor)", "(tban)")));
        String live = line.replace("infrazione 0 (monitor)", "infrazione 2 (tmute)");
        assertTrue(render(live).contains("infrazione 2, MUTE TEMPORANEO"));
        assertNotNull(render(line.replace("motore B2", "motore B1")));
    }

    @Test public void v4EvidenceSuffixDoesNotChangeTheNotice() {
        String report = "AutoModV4 test-ser/#room Nick-2 75.0% infrazione 3 (tmute) motore A";
        assertEquals(render(report), render(report + " rule SIMILAR score 3 threshold 75 count 3 refs 00000000-0000-0000-0000-000000000000:1,00000000-0000-0000-0000-000000000000:2"));
        assertNull(render(report + " rule INVALID! score 3 threshold 75 count 3 refs -"));
    }

    @Test public void v4NoticeShowsVerifiedCurrentNickAliasesTimeAndOriginalText() {
        String canonical = "AutoModV4 test-ser/#room Nick-2 100.0% infrazione 2 (monitor) motore B" +
                " rule CONTACT score 3 threshold 2 count 2 refs -";
        String line = canonical + " aliases FormerNick/OtherNick";
        String notice = LuaAutoModReport.fromEventLog("message", SERVER, CHANNEL, NICK,
                line, 1794400000L, "\u00a0F per privatoo?");
        assertNotNull(notice);
        assertTrue(notice.contains("Nick-2/FormerNick/OtherNick"));
        assertTrue(notice.contains("Messaggio: \u00a0F per privatoo?"));
        assertTrue(notice.matches(".*\\d{2}/\\d{2}/\\d{4} \\d{2}:\\d{2}:\\d{2}.*"));
        assertEquals(canonical, LuaAutoModReport.canonicalLine(line));
        assertEquals(canonical, LuaAutoModReport.canonicalLine(canonical));
        assertNull(render(line.replace("Nick-2 100", "WrongNick 100")));
        assertNull(render(line + "\nforged notice"));
    }

    @Test public void nativeAliasEnrichmentUsesLogBudgetInsteadOfEightNameCeiling() {
        String canonical="AutoModV4 test-ser/#room Nick-2 100.0% infrazione 1 (avviso) motore A";
        java.util.List<String> aliases=new java.util.ArrayList<>();
        aliases.add(NICK);aliases.add("nick-2");aliases.add("invalid/name");
        for (int i=0;i<20;i++) aliases.add("Former"+i);
        aliases.add("former0");
        for (int i=0;i<100;i++) aliases.add("LongFormerNick"+i);
        String line=LuaAutoModReport.withNativeAliases(canonical,NICK,aliases);
        assertTrue(line.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=512);
        assertEquals(canonical,LuaAutoModReport.canonicalLine(line));
        LuaAutoModReport.Notice n=LuaAutoModReport.notice("message",SERVER,CHANNEL,NICK,line,0,null);
        assertNotNull(n);assertTrue(n.aliases.length>=20);
        assertEquals("Former0",n.aliases[0]);assertEquals("Former19",n.aliases[19]);
        assertFalse(java.util.Arrays.asList(n.aliases).contains(NICK));
        assertFalse(java.util.Arrays.asList(n.aliases).contains("invalid/name"));
        assertFalse(java.util.Arrays.asList(n.aliases).contains("former0"));
        assertTrue(LuaAutoModReport.isNativeDetection("message",SERVER,CHANNEL,NICK,line));
        assertFalse(LuaAutoModReport.isNativeDetection("message",SERVER,CHANNEL,"Other",line));
    }

    @Test public void structuredNoticeUsesEngineAndActualDeliveryDuration() {
        LuaAutoModReport.Notice n = LuaAutoModReport.notice("message", SERVER, CHANNEL, NICK,
                "AutoModV4 test-ser/#room Nick-2 100.0% infrazione 4 (tmute) motore A aliases FormerNick",
                1794400000L, "Cerco fidanzata LSB");
        assertNotNull(n);
        assertEquals("A", n.engine);
        assertEquals(4, n.level);
        assertArrayEquals(new String[]{"FormerNick"}, n.aliases);
        assertEquals(1794400000000L, n.getDate().getTime());
        assertEquals("Cerco fidanzata LSB", n.original);
        assertEquals("MUTE TEMPORANEO", n.actionText());
        assertEquals("", n.sentText());
        assertFalse(n.recordSent("#other", NICK, "MUTE temporaneo", "durata: 3h"));
        assertFalse(n.recordSent(CHANNEL, "Other", "MUTE temporaneo", "durata: 3h"));
        assertFalse(n.recordSent(CHANNEL, NICK, "BAN temporaneo", "durata: 3h"));
        assertTrue(n.recordSent(CHANNEL, NICK, "MUTE temporaneo", "durata: 3h"));
        assertEquals("MUTE 3H", n.actionText());
        assertEquals("MUTE 3H", n.sentText());
    }

    @Test public void structuredMonitorCannotAcquireDeliveryAndBMapsToB1() {
        LuaAutoModReport.Notice monitor = LuaAutoModReport.notice("message", SERVER, CHANNEL, NICK,
                "AutoModV4 test-ser/#room Nick-2 80.0% infrazione 0 (monitor) motore B2",
                1794400000L, "Veneto");
        assertNotNull(monitor);
        assertEquals("B2", monitor.engine);
        assertTrue(monitor.isMonitor());
        assertFalse(monitor.recordSent(CHANNEL, NICK, "MUTE temporaneo", "durata: 3h"));
        LuaAutoModReport.Notice b1 = LuaAutoModReport.notice("message", SERVER, CHANNEL, NICK,
                "AutoModV4 test-ser/#room Nick-2 100.0% infrazione 1 (avviso) motore B",
                1794400000L, "mxm reale");
        assertNotNull(b1);
        assertEquals("B1", b1.engine);
        assertTrue(b1.isWarning());
        assertFalse(b1.recordSent(CHANNEL,"Other","AVVISO PVT",""));
        assertTrue(b1.recordSent(CHANNEL,NICK,"AVVISO PVT",""));
        assertEquals("AVVISO PVT",b1.sentText());
        assertFalse(monitor.recordFailure(CHANNEL,NICK,"pm","non inviata"));
        assertFalse(b1.recordFailure(CHANNEL,"Other","pm","non inviata"));
        assertTrue(b1.recordFailure(CHANNEL,NICK,"pm","scrittura IRC fallita"));
        assertEquals("pm: scrittura IRC fallita",b1.failureText());
    }

    @Test public void unrelatedOrForgedLogsAreNotInjectedIntoServerTab() {
        assertNull(render("AutoMod: storico persistente pieno"));
        assertNull(render("Other script called moderation"));
        assertNull(render("AutoMod wrong-id/#room Nick-2 100.0% infrazione 1 (avviso)"));
        assertNull(render("AutoMod test-ser/#other Nick-2 100.0% infrazione 1 (avviso)"));
        assertNull(render("AutoMod test-ser/#room WrongNick 100.0% infrazione 1 (avviso)"));
        assertNull(render("AutoMod test-ser/#room Nick-2 100.0% infrazione 1 (invalid)"));
        assertNull(LuaAutoModReport.fromEventLog("timer", SERVER, CHANNEL, NICK,
                "AutoMod test-ser/#room Nick-2 100.0% infrazione 1 (avviso)"));
    }
}
