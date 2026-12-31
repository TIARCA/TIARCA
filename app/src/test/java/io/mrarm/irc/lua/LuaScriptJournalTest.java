package io.mrarm.irc.lua;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class LuaScriptJournalTest {
    private static final String SCRIPT = "11111111-1111-1111-1111-111111111111";
    private static final String OTHER = "33333333-3333-3333-3333-333333333333";
    private static final String A = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String B = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";
    private LuaScriptJournal journal;

    @Test public void purgeRemovesOnlySelectedNetworkJournalsAndPreservesOtherNetworks() throws Exception {
        append(SCRIPT,A,"{\"event\":\"active-a\"}");
        append(SCRIPT,B,"{\"event\":\"active-b\"}");
        File root=new File(((Context)ApplicationProvider.getApplicationContext()).getFilesDir(),"lua_journals/"+SCRIPT);
        File archives=new File(root,"archives");assertTrue(archives.mkdirs());
        File archiveA=new File(archives,A+"-one.jsonl"),archiveB=new File(archives,B+"-one.jsonl");
        Files.write(archiveA.toPath(),"{\"event\":\"archive-a\"}\n".getBytes(StandardCharsets.UTF_8));
        Files.write(archiveB.toPath(),"{\"event\":\"archive-b\"}\n".getBytes(StandardCharsets.UTF_8));
        long expected=Files.size(new File(root,A+".jsonl").toPath())+Files.size(archiveA.toPath());
        assertEquals(expected,journal.purgeBytes(SCRIPT,A,false));
        LuaScriptJournal.PurgeResult result=journal.purge(SCRIPT,A,false);
        assertEquals(expected,result.bytes);assertEquals(2,result.files);
        assertFalse(new File(root,A+".jsonl").exists());assertFalse(archiveA.exists());
        assertTrue(new File(root,B+".jsonl").isFile());assertTrue(archiveB.isFile());
        LuaScriptJournal.PurgeResult all=journal.purge(SCRIPT,A,true);
        assertEquals(2,all.files);assertFalse(new File(root,B+".jsonl").exists());assertFalse(archiveB.exists());
    }

    private void append(String script,String server,String line) throws IOException{
        journal.applyPlan(script,server,journal.plan(script,server,java.util.Collections.singletonList(line)));
    }

    @Test public void committedJournalPlanCompletesPartialAppendAndIsIdempotent() throws Exception {
        append(SCRIPT,A,"{\"event\":\"prefix\"}");
        String line="{\"event\":\"second\"}";
        String plan=journal.plan(SCRIPT,A,java.util.Collections.singletonList(line));
        File file=new File(((Context)ApplicationProvider.getApplicationContext()).getFilesDir(),
                "lua_journals/"+SCRIPT+"/"+A+".jsonl");
        try(java.io.FileOutputStream out=new java.io.FileOutputStream(file,true)){
            out.write(line.substring(0,7).getBytes(StandardCharsets.UTF_8));out.getFD().sync();
        }
        journal=new LuaScriptJournal(ApplicationProvider.getApplicationContext());
        assertEquals(1,journal.applyPlan(SCRIPT,A,plan));
        assertEquals(1,journal.applyPlan(SCRIPT,A,plan));
        assertEquals(java.util.Arrays.asList("{\"event\":\"prefix\"}",line),Files.readAllLines(file.toPath()));
    }

    @Test public void multiLinePlanResumesAcrossRecordBoundaryWithoutDuplicates() throws Exception {
        String first="{\"event\":\"one\"}",second="{\"event\":\"two\"}";
        String plan=journal.plan(SCRIPT,A,java.util.Arrays.asList(first,second));
        File file=new File(((Context)ApplicationProvider.getApplicationContext()).getFilesDir(),
                "lua_journals/"+SCRIPT+"/"+A+".jsonl");
        assertTrue(file.getParentFile().isDirectory()||file.getParentFile().mkdirs());
        Files.write(file.toPath(),(first+"\n"+second.substring(0,5)).getBytes(StandardCharsets.UTF_8));
        assertEquals(2,journal.applyPlan(SCRIPT,A,plan));
        assertEquals(2,journal.applyPlan(SCRIPT,A,plan));
        assertEquals(java.util.Arrays.asList(first,second),Files.readAllLines(file.toPath()));
    }

    @Test public void separatePlansShareOneSyncAndReplayIdempotently() throws Exception {
        String one=LuaScriptJournal.planAt(0,java.util.Collections.singletonList("{\"a\":1}"));
        String two=LuaScriptJournal.planAt(LuaScriptJournal.planEnd(one),java.util.Collections.singletonList("{\"a\":2}"));
        java.util.List<String> plans=java.util.Arrays.asList(one,two);
        assertEquals(2,journal.applyPlans(SCRIPT,A,plans));
        assertEquals(2,journal.applyPlans(SCRIPT,A,plans));
        File file=new File(((Context)ApplicationProvider.getApplicationContext()).getFilesDir(),"lua_journals/"+SCRIPT+"/"+A+".jsonl");
        assertEquals(java.util.Arrays.asList("{\"a\":1}","{\"a\":2}"),Files.readAllLines(file.toPath()));
    }

    @Test public void groupedAppendChecksPartialUtf8ReplayAndConflictingPrefix() throws Exception {
        String first="{\"text\":\"è\"}", second="{\"text\":\"漢字\"}", third="{\"text\":\"last\"}";
        String one=LuaScriptJournal.planAt(0,java.util.Collections.singletonList(first));
        String two=LuaScriptJournal.planAt(LuaScriptJournal.planEnd(one),java.util.Collections.singletonList(second));
        String three=LuaScriptJournal.planAt(LuaScriptJournal.planEnd(two),java.util.Collections.singletonList(third));
        File file=new File(((Context)ApplicationProvider.getApplicationContext()).getFilesDir(),
                "lua_journals/"+SCRIPT+"/"+A+".jsonl");
        assertTrue(file.getParentFile().isDirectory()||file.getParentFile().mkdirs());
        byte[] partial=(first+"\n"+second).getBytes(StandardCharsets.UTF_8);
        Files.write(file.toPath(),java.util.Arrays.copyOf(partial,partial.length-2));
        List<String> plans=java.util.Arrays.asList(one,two,three);
        assertEquals(3,journal.applyPlans(SCRIPT,A,plans));
        assertEquals(3,journal.applyPlans(SCRIPT,A,plans));
        assertEquals(java.util.Arrays.asList(first,second,third),Files.readAllLines(file.toPath(),StandardCharsets.UTF_8));
        byte[] before=Files.readAllBytes(file.toPath());
        String conflict=LuaScriptJournal.planAt(0,java.util.Collections.singletonList("{\"x\":1}"));
        try {
            journal.applyPlan(SCRIPT,A,conflict);
            fail("Conflicting journal prefix accepted");
        } catch(IOException expected) { }
        assertArrayEquals(before,Files.readAllBytes(file.toPath()));
    }

    @Before public void setup() {
        Context app = ApplicationProvider.getApplicationContext();
        journal = new LuaScriptJournal(app);
        for (String s : new String[]{SCRIPT, OTHER}) {
            for (String network : new String[]{A, B})
                new File(new File(new File(app.getFilesDir(), "lua_journals"), s),
                        network + ".jsonl").delete();
            File archives = new File(new File(new File(app.getFilesDir(), "lua_journals"), s),
                    "archives");
            File[] old = archives.listFiles();
            if (old != null) for (File entry : old) entry.delete();
        }
    }

    @Test public void fourHundredRecordsRemainIncrementalAndIsolated() throws Exception {
        for (int i = 0; i < 400; i++)
            append(SCRIPT, A,
                    new JSONObject().put("action", "kick")
                            .put("sequence", i)
                            .put("message", "ciao\n" + i).toString());
        append(SCRIPT, B, "{\"event\":\"ban\"}");
        append(OTHER, A, "{\"event\":\"automod\"}");
        List<String> lines = Files.readAllLines(journal.snapshot(SCRIPT,A,null,null,0,System.currentTimeMillis()/1000).toPath(),
                StandardCharsets.UTF_8);
        assertEquals(400, lines.size());
        assertEquals(0, new JSONObject(lines.get(0)).getInt("sequence"));
        assertEquals(399, new JSONObject(lines.get(399)).getInt("sequence"));
        assertEquals("ciao\n399", new JSONObject(lines.get(399)).getString("message"));
        assertEquals(1, Files.readAllLines(journal.snapshot(SCRIPT,B,null,null,0,System.currentTimeMillis()/1000).toPath()).size());
        assertEquals(1, Files.readAllLines(journal.snapshot(OTHER,A,null,null,0,System.currentTimeMillis()/1000).toPath()).size());
        assertTrue(journal.size(SCRIPT, A) > 8192); // No 128-KiB shared state quota.
    }

    @Test public void journalSurvivesNewInstanceAndDoesNotOverwrite() throws Exception {
        append(SCRIPT, A, "{\"event\":\"first\"}");
        journal = new LuaScriptJournal(ApplicationProvider.getApplicationContext());
        append(SCRIPT, A, "{\"event\":\"second\"}");
        List<String> lines = Files.readAllLines(journal.snapshot(SCRIPT,A,null,null,0,System.currentTimeMillis()/1000).toPath());
        assertEquals(2, lines.size());
        assertEquals("first", new JSONObject(lines.get(0)).getString("event"));
        assertEquals("second", new JSONObject(lines.get(1)).getString("event"));
    }

    @Test public void rotationKeepsRecoverableArchiveAndStartsFreshJournal() throws Exception {
        append(SCRIPT, A, "{\"event\":\"before\"}");
        append(SCRIPT, A, "{\"event\":\"older\"}");
        append(SCRIPT, B, "{\"event\":\"unrelated-network\"}");

        File exported = journal.rotate(SCRIPT,A,null,null);
        assertEquals(0, journal.size(SCRIPT, A));
        assertEquals(2, Files.readAllLines(exported.toPath()).size());
        File recovered = journal.snapshotLastArchive(SCRIPT,A,null,null);
        assertEquals(2, Files.readAllLines(recovered.toPath()).size());

        append(SCRIPT, A, "{\"event\":\"after\"}");
        assertEquals(1, Files.readAllLines(journal.snapshot(SCRIPT,A,null,null,0,System.currentTimeMillis()/1000).toPath()).size());
        assertEquals("before", new JSONObject(
                Files.readAllLines(journal.snapshotLastArchive(SCRIPT,A,null,null).toPath())
                        .get(0)).getString("event"));
        assertEquals("unrelated-network", new JSONObject(
                Files.readAllLines(journal.snapshot(SCRIPT,B,null,null,0,System.currentTimeMillis()/1000).toPath())
                        .get(0)).getString("event"));

        journal = new LuaScriptJournal(ApplicationProvider.getApplicationContext());
        assertEquals(2, Files.readAllLines(
                journal.snapshotLastArchive(SCRIPT,A,null,null).toPath()).size());
        File latest = journal.rotate(SCRIPT,A,null,null);
        assertEquals("after", new JSONObject(
                Files.readAllLines(latest.toPath()).get(0)).getString("event"));
        assertEquals(0, journal.size(SCRIPT, A));
    }

    @Test public void rotationRejectsEmptyJournalWithoutErasingArchives() throws Exception {
        append(SCRIPT, A, "{\"event\":\"keep\"}");
        journal.rotate(SCRIPT,A,null,null);
        try {
            journal.rotate(SCRIPT,A,null,null);
            fail("Rotated an empty journal");
        } catch (IOException expected) { }
        assertEquals("keep", new JSONObject(
                Files.readAllLines(journal.snapshotLastArchive(SCRIPT,A,null,null).toPath())
                        .get(0)).getString("event"));
    }

    @Test public void verifiedExportDeletesOnlyExactRotatedArchiveAfterConfirmation() throws Exception {
        append(SCRIPT, A, "{\"event\":\"first\"}");
        File original = journal.rotateArchive(SCRIPT, A);
        append(SCRIPT, A, "{\"event\":\"second\"}");
        File newer = journal.rotateArchive(SCRIPT, A);
        append(SCRIPT, A, "{\"event\":\"live\"}");
        append(SCRIPT, B, "{\"event\":\"other\"}");
        java.io.ByteArrayOutputStream saved = new java.io.ByteArrayOutputStream();
        String digest = LuaScriptJournal.copyVerified(original, saved,
                () -> new java.io.ByteArrayInputStream(saved.toByteArray()));
        assertTrue(original.exists()); // copy alone never deletes
        try {
            journal.deleteConfirmedArchive(SCRIPT, B, original.getName(), digest);
            fail("cross-network deletion");
        } catch (IOException expected) { }
        try {
            journal.deleteConfirmedArchive(SCRIPT, A, original.getName(), "0".repeat(64));
            fail("unverified deletion");
        } catch (IOException expected) { }
        assertTrue(original.exists());
        journal.deleteConfirmedArchive(SCRIPT, A, original.getName(), digest);
        assertFalse(original.exists());
        assertTrue(newer.exists());
        assertTrue(journal.size(SCRIPT, A)>0);
        assertTrue(journal.size(SCRIPT, B)>0);
        assertEquals("{\"event\":\"first\"}\n", saved.toString("UTF-8"));
    }

    @Test public void failedVerificationKeepsArchiveAndNewCollection() throws Exception {
        append(SCRIPT, A, "{\"event\":\"keep\"}");
        File original = journal.rotateArchive(SCRIPT, A);
        try {
            LuaScriptJournal.copyVerified(original, new java.io.ByteArrayOutputStream(),
                    () -> new java.io.ByteArrayInputStream(new byte[0]));
            fail("Accepted incomplete destination");
        } catch (IOException expected) { }
        assertTrue(original.exists());
        assertEquals(original, journal.latestArchive(SCRIPT,A));
        append(SCRIPT,A,"{\"event\":\"new\"}");
        assertTrue(journal.size(SCRIPT,A)>0);
        try {
            journal.requireArchive(SCRIPT,A,"../"+original.getName());
            fail("Accepted traversal");
        } catch (IOException expected) { }
    }

    @Test public void partialExportCarriesDefinitionsAndDoesNotMutateSource() throws Exception {
        append(SCRIPT, A, "{\"epoch\":1,\"segment\":1,\"ts\":100,\"defs\":[[1,\"nick\",\"Alice\"]],\"text\":\"old\"}");
        append(SCRIPT, A, "{\"epoch\":1,\"segment\":1,\"ts\":400,\"defs\":[[2,\"identity\",[1,0,0,0,0]]],\"text\":\"old2\"}");
        append(SCRIPT, A, "{\"epoch\":1,\"segment\":1,\"ts\":1000,\"sender\":2,\"text\":\"retained\"}");
        append(SCRIPT, A, "{\"epoch\":1,\"segment\":2,\"ts\":1100,\"defs\":[[1,\"nick\",\"Bob\"]],\"text\":\"next\"}");
        append(SCRIPT, A, "{\"epoch\":1,\"segment\":2,\"ts\":5000,\"text\":\"future\"}");
        long size = journal.size(SCRIPT, A);
        File first = journal.snapshot(SCRIPT, A, "Harvester.lua", "SimoSnap", 1, 4200);
        List<String> rows = Files.readAllLines(first.toPath());
        assertEquals(2, rows.size());
        JSONObject row = new JSONObject(rows.get(0));
        assertEquals("retained", row.getString("text"));
        assertEquals(2, row.getJSONArray("defs").length());
        assertEquals(1, new JSONObject(rows.get(1)).getJSONArray("defs").length());
        assertTrue(first.getName().startsWith("harvester-simosnap-"));
        assertTrue(first.getName().endsWith("-1h.jsonl"));
        File second = journal.snapshot(SCRIPT, A, "Harvester.lua", "SimoSnap", 1, 4200);
        assertNotEquals(first, second);
        assertEquals(size, journal.size(SCRIPT, A));
        assertEquals(5, Files.readAllLines(journal.snapshot(SCRIPT,A,null,null,0,System.currentTimeMillis()/1000).toPath()).size());
    }

    @Test public void rejectsNonJsonMultilineOversizeAndPathTraversal() throws Exception {
        for (String invalid : new String[]{"[1,2]", "not json", "{\"x\":1}\n{\"x\":2}",
                "{\"big\":\"" + "x".repeat(8192) + "\"}"}) {
            try {
                append(SCRIPT, A, invalid);
                fail("Accepted invalid JSONL");
            } catch (IOException expected) { }
        }
        try {
            append("../bad", A, "{\"ok\":true}");
            fail("Accepted invalid script path");
        } catch (IllegalArgumentException expected) { }
        assertEquals(0, journal.size(SCRIPT, A));
    }
}
