package com.floatai.app;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import static org.junit.Assert.*;

public class FileTaskTest {
    private static final String ROOT = "primary:Campus/Uni";
    private static final String MATH = ROOT + "/Mathematics";
    private static final String INBOX = "primary:Inbox";

    private StudyTree.Doc file(String parent, String name) {
        return new StudyTree.Doc(parent + "/" + name, name, "application/pdf", 128, 80, 320);
    }

    private FileTask task(boolean read) {
        FileTask task = new FileTask(read);
        task.add("content://private/tree/a", ROOT, List.of(ROOT, MATH), List.of(
                file(MATH,"Circuits.pdf"), file(ROOT, "Term.docx")), false);
        task.add("content://private/tree/b", INBOX, List.of(INBOX),
                List.of(file(INBOX, "Diferansiyel Denklemler.pdf"), file(INBOX, "Çalışma.txt")), false);
        return task;
    }

    private FileTask.Response command(FileTask t, String text) { return t.accept(t.key(), text); }

    private String rejected(FileTask t, String text) {
        return assertThrows(text, FileTask.Rejected.class, () -> command(t, text)).getMessage();
    }

    @Test public void android9MissingOldPathNeedsAnExactResult() {
        StudyTree.Doc old = file(INBOX, "Scan.pdf"), next = file(MATH, "Notes.pdf");
        String id = next.id();
        assertTrue(StudyTree.confirmedRelocation(old, Set.of(), next, id));
        assertFalse(StudyTree.confirmedRelocation(old, Set.of("scan.pdf"), next, id));
        assertFalse(StudyTree.confirmedRelocation(old, Set.of(), old, old.id()));
        assertFalse(StudyTree.confirmedRelocation(old, Set.of(), file(ROOT,"Notes.pdf"), id));
        assertFalse(StudyTree.confirmedRelocation(old, Set.of(),
                new StudyTree.Doc(id,"Notes.pdf","application/pdf",127,80,320), id));
        assertFalse(StudyTree.confirmedRelocation(old, Set.of(),
                new StudyTree.Doc(id,"Notes.pdf","application/pdf",128,81,320), id));
    }

    @Test public void connectionSharesOnlyRootsUntilRequested() {
        FileTask t = task(true);
        String first = t.start(null);
        assertTrue(first.startsWith("FloatAI " + t.key() + " 1\n"));
        assertTrue(first.contains("D1 Uni") && first.contains("D3 Inbox"));
        assertFalse(first.contains("Circuits.pdf") || first.contains("Mathematics"));
        assertTrue(command(t, "LIST D1").listing().contains("Circuits.pdf"));
    }

    @Test public void noOutgoingLineLooksLikeARequest() {
        FileTask t = task(true);
        for (String message : List.of(t.start("Find Circuits"), t.message("Result\nF1 text")))
            for (String line : message.split("\n")) assertFalse(line, line.trim().equalsIgnoreCase("FILES " + t.key()));
    }

    @Test public void scopedDiscoveryAccentsAndRelativeNames() {
        FileTask t = task(true);
        String initial = t.start("Find calisma and differential equations notes");
        assertTrue(initial.contains("F4 D3 D3/Inbox/Çalışma.txt (128 B, "));
        assertFalse(initial.contains("Circuits"));
        assertFalse(initial.contains(ROOT));
        assertFalse(initial.contains("content://"));
        String listing = command(t,"LIST D1 0").listing();
        assertTrue(listing.contains("D2 D1 D1/Uni/Mathematics (folder)"));
        assertTrue(listing.contains("F1 D2 D1/Uni/Mathematics/Circuits.pdf"));
        assertFalse(listing.contains("Inbox"));
        assertEquals(2,command(t,"READ F1 1\nREAD F4 1").reads().size());
        assertTrue(command(t, "LIST ALL ÇALIŞMA").listing().startsWith("F4 "));
        assertTrue(command(t, "find circuits").listing().contains("F1 D2"));
        assertTrue(command(t, "LIST ALL nothing").listing().contains("No names match nothing"));
    }

    @Test public void wordingThatModelsActuallyUse() {
        FileTask t = task(true);
        t.start("Circuits calisma term");
        assertEquals(3, command(t, "- READ F1 1-3").reads().size());
        assertEquals(3, command(t, "1. read f1 pages 2, 3 and 4").reads().size());
        assertEquals(List.of(1, 1), command(t, "READ F1, F4").reads().stream().map(FileTask.Read::page).toList());
        assertEquals(4, command(t, "READ F1 1 - 2 F4 1 – 2").reads().size());
        FileTask.Response many = command(t, "READ F1 1-10");
        assertEquals(FileTask.TURN_PAGES, many.reads().size());
        assertTrue(many.listing().contains("4 more pages were left out"));
        assertEquals("F2", "F" + command(t, "`GET F2`").gets().get(0).id());
        assertEquals(2, command(t, "GET F1 F2").gets().size());
        assertEquals("Lecture Notes.docx", command(t, "RENAME F2 \"Lecture Notes\"").edits().get(0).name());
        assertEquals("Lecture 1.2.docx", command(t, "RENAME F2 Lecture 1.2").edits().get(0).name());
        assertEquals("Dr. Smith.pdf", command(t, "RENAME F1 Dr. Smith").edits().get(0).name());
        assertEquals("Notes.pdf", command(t, "RENAME F1 Notes.PDF").edits().get(0).name());
        assertEquals(INBOX, command(t, "MOVE F1 -> D3").edits().get(0).target().id());
        assertEquals("A, B.pdf", command(t, "MOVE F1 to D3 A, B.pdf").edits().get(0).name());
        assertEquals(2, command(t, "MOVE F1, F2 D3").edits().size());
        assertEquals("Week 4", command(t, "CREATE D1 Week 4").edits().get(0).name());
    }

    @Test public void multiRootCombinedPlan() {
        FileTask t = task(true);
        t.start("Find my Diferansiyel notes and put them in Mathematics");
        var plans = command(t, "CREATE N1 D2 Exam notes\nCREATE N2 N1 Week 4\n"
                + "MOVE F3 N2 Differential Equations.pdf\nCOPY F3 D1 Backup.pdf").edits();
        assertEquals(4,plans.size());
        assertEquals(FileTask.Action.COPY,plans.get(2).action());
        assertEquals(FileTask.Action.MOVE,plans.get(3).action());
        assertEquals("Differential Equations.pdf",plans.get(3).name());
        assertEquals(INBOX,plans.get(3).file().parent().id());
        assertEquals(MATH+"/Exam notes/Week 4",plans.get(3).target().id());
        assertTrue(plans.get(3).target().planned());
    }

    @Test public void rejectedPathsAliasesUnknownOrUndisclosedIds() {
        for (String bad : List.of("READ F4 1","READ F0 1","READ F1 -1","READ","GET D1","READ circuits",
                "READ F1 1\nMOVE F1 D3", "MOVE F1 D77", "MOVE F1 D3 ../Other.pdf",
                "MOVE F1 D3 name.exe","COPY F1 D3 a/b.pdf","COPY F1 N9","MOVE F1 /sdcard/Other","MOVE D2 D3","RENAME D2 Maths",
                "CREATE N1 D2 ..","CREATE N1 D1 .hidden","CREATE N1 D2 /root","CREATE N1 D1 Mathematics",
                "CREATE N1 D2 A\nCREATE N1 D3 B", "CREATE N1 D1 A\nMOVE F1 D3\nRENAME F1 c.pdf","MOVE F1 D2",
                "DELETE F1","LIST D9","LIST F1","rm -rf F1","CREATE N1 D1 A\nLIST ALL","RENAME F1 .pdf","RENAME F1")) {
            FileTask t = task(true);
            t.start("Circuits");
            rejected(t, bad);
        }
        FileTask t = task(true);
        t.start("Find Term");
        rejected(t,"MOVE F2 D2");
    }

    @Test public void aRefusalExplainsItselfAndTheSessionGoesOn() {
        FileTask t = task(true);
        t.start("Circuits");
        assertTrue(rejected(t, "READ F9").contains("Unknown file F9"));
        assertTrue(rejected(t, "DELETE F1").contains("no delete command"));
        assertTrue(rejected(t, "CREATE N1 D1 Mathematics").contains("already exists as D2"));
        assertFalse(rejected(t, "MOVE F1 D3 ../x.pdf").contains(ROOT));
        assertTrue(assertThrows(FileTask.Rejected.class, () -> t.accept("aaaaaaaaaaaa", "LIST ALL")).getMessage().contains(t.key()));
        assertTrue(t.accept("", "LIST ALL").listing().contains("F2 "));
        assertTrue(command(t, "LIST ALL").listing().contains("F2 ")); // asking again is fine
        assertEquals(1, command(t, "MOVE F1 D2 Notes.pdf\n").edits().size());
    }

    @Test public void disablingPagesStillAllowsNamesAndReview() {
        FileTask t = task(false);
        assertFalse(t.start("Circuits").contains("GET F1"));
        rejected(t,"READ F1 1");
        rejected(t,"GET F1");
        FileTask other = task(false);
        other.start("Term");
        assertEquals("Lecture Notes.docx",command(other,"RENAME F2 Lecture Notes.docx").edits().get(0).name());
    }

    @Test public void oneKeyPerSessionAndANewMarkerPerMessage() {
        FileTask t = task(true);
        t.start("Circuits");
        String key = t.key(), marker = t.marker();
        t.message("Results");
        assertEquals(key, t.key());
        assertNotEquals(marker, t.marker());
        assertNotEquals(key, task(true).key());
        for (int page = 1; page <= FileTask.MAX_PAGES; page++) command(t, "READ F1 " + page);
        assertTrue(rejected(t, "READ F1 100").contains("page limit"));
        assertThrows(IllegalStateException.class, () -> { while (true) t.message("Results"); });
    }

    @Test public void idsSurviveRescansMovesAndRenames() {
        FileTask t = task(true);
        t.start("Circuits calisma");
        var plan = command(t, "MOVE F1 D3 AC Circuits.pdf").edits();
        t.moved("content://private/tree/a", MATH + "/Circuits.pdf", "content://private/tree/b", INBOX + "/AC Circuits.pdf");
        t.clear();
        t.add("content://private/tree/a", ROOT, List.of(ROOT, MATH), List.of(file(ROOT, "Term.docx")), false);
        t.add("content://private/tree/b", INBOX, List.of(INBOX), List.of(file(INBOX, "AC Circuits.pdf"),
                file(INBOX, "Diferansiyel Denklemler.pdf"), file(INBOX, "New.txt")), false);
        String report = t.outcome(plan, 1, 0);
        assertTrue(report, report.contains("1 of 1 done") && report.contains("F1 D3 D3/Inbox/AC Circuits.pdf"));
        assertFalse(report.contains(INBOX));
        assertEquals("AC Circuits.pdf", command(t, "READ F1").reads().get(0).file().doc().name());
        assertTrue(command(t, "LIST D3").listing().contains("F5 D3 D3/Inbox/New.txt"));
        assertTrue(rejected(t, "READ F4").contains("no longer exists"));
        assertTrue(t.outcome(plan, 0, 2).contains("failed"));
    }

    @Test public void newestFilesFirst() {
        FileTask t = new FileTask(true);
        t.add("grant", ROOT, List.of(ROOT), List.of(new StudyTree.Doc(ROOT+"/a.pdf","a.pdf","",1,1000,0),
                new StudyTree.Doc(ROOT+"/b.pdf","b.pdf","",2_500_000,1_760_000_000_000L,0)), false);
        t.start(null);
        String out = command(t, "RECENT").listing();
        assertTrue(out, out.indexOf("b.pdf (2.5 MB, 2025-10-") < out.indexOf("a.pdf (1 B"));
    }

    @Test public void noIdleTasksOnOtherSitesOrSharedLinks() {
        assertTrue(AutoFolders.normalChat("https://chatgpt.com/"));
        assertTrue(AutoFolders.normalChat("https://chatgpt.com/c/example-id"));
        for (String url : List.of("http://chatgpt.com/","https://auth.openai.com/","https://chatgpt.com/share/abc",
                "https://chatgpt.com.example.org/c/abc","https://chatgpt.com/c/../x","https://chatgpt.com/%73hare/abc","https://chatgpt.com/auth/login"))
            assertFalse(AutoFolders.normalChat(url));
    }

    @Test public void privateWorkspaceRoutesAndRichQueryStrings() {
        assertTrue(AutoFolders.normalChat("https://chatgpt.com/workspace/abc/thread/23.5?view=work"));
        assertTrue(AutoFolders.normalChat("https://chatgpt.com/g/project/c/id:1?view[]=chat#my chat"));
        assertFalse(AutoFolders.normalChat("https://chatgpt.com/g/project/share/abc"));
        assertFalse(AutoFolders.normalChat("https://chatgpt.com/workspace/../auth"));
        assertFalse(AutoFolders.normalChat("https://chatgpt.com@other.example/chat"));
    }

    @Test public void chatIdentityIgnoresOnlyIncidentalAddressChanges() {
        String chat = "https://chatgpt.com/c/abc?model=example";
        assertTrue(AutoFolders.sameChat(chat,"https://chatgpt.com/c/abc/#latest"));
        assertTrue(AutoFolders.sameChat("https://chatgpt.com/?model=a","https://chatgpt.com/"));
        assertFalse(AutoFolders.sameChat(chat,"https://chatgpt.com/c/def"));
        assertFalse(AutoFolders.sameChat(chat,"https://chatgpt.com/share/abc"));
        assertFalse(AutoFolders.sameChat(chat,"https://example.com/c/abc"));
        assertFalse(AutoFolders.sameChat(chat,null));
    }

    @Test public void tenThousandNamesArePagedAndOnlyReturnedFilesCanBeRead() {
        List<StudyTree.Doc> docs = new ArrayList<>();
        for (int i = 0; i < 10000; ++i) docs.add(file(ROOT, "Lecture " + i + ".pdf"));
        FileTask t = new FileTask(true);
        t.add("grant",ROOT,List.of(ROOT),docs,true);
        String start = t.start("Find my notes");
        assertTrue(start.contains("scan is incomplete"));
        assertFalse(start.contains("Lecture"));
        String first = command(t,"LIST ALL lecture").listing();
        assertTrue(first.contains("9940 more. Use MORE"));
        assertTrue(first.length() < 6500);
        String second = command(t,"MORE").listing();
        assertTrue(second.contains("9880 more"));
        assertFalse(second.contains("F1 D1 "));
        assertTrue(rejected(t,"READ F10000 1").contains("Unknown file"));
    }
}
