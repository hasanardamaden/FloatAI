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

    private FileTask.Response command(FileTask t, String text) {
        return t.accept("FILES " + t.token() + "\n" + text);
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
        assertTrue(first.contains("D1 Uni") && first.contains("D3 Inbox"));
        assertFalse(first.contains("Circuits.pdf") || first.contains("Mathematics"));
        assertTrue(command(t, "LIST D1 0").listing().contains("Circuits.pdf"));
    }

    @Test public void scopedDiscoveryAccentsAndRelativeNames() {
        FileTask t = task(true);
        String initial = t.start("Find calisma and differential equations notes");
        assertTrue(initial.contains("F4 D3 D3/Inbox/Çalışma.txt"));
        assertFalse(initial.contains("Circuits"));
        assertFalse(initial.contains(ROOT));
        assertFalse(initial.contains("content://"));
        String listing = command(t,"LIST D1 0").listing();
        assertTrue(listing.contains("D2 D1 D1/Uni/Mathematics"));
        assertTrue(listing.contains("F1 D2 D1/Uni/Mathematics/Circuits.pdf"));
        assertFalse(listing.contains("Inbox"));
        t.message(listing);
        assertEquals(2,command(t,"READ F1 1\nREAD F4 1").reads().size());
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
        for (String bad : List.of("READ F4 1","READ F0 1","READ F1 -1","READ F1 1\nREAD F1 1",
                "READ F1 1\nMOVE F1 D3", "MOVE F1 D77", "MOVE F1 D3 ../Other.pdf",
                "MOVE F1 D3 name.exe","COPY F1 D3 a/b.pdf","COPY F1 N9",
                "CREATE N1 D2 ..","CREATE N1 D1 .hidden","CREATE N1 D2 /root",
                "CREATE N1 D2 A\nCREATE N1 D3 B", "CREATE N1 D1 A\nMOVE F1 D3\nRENAME F1 c.pdf",
                "DELETE F1 D1","LIST D9 0","LIST ALL -1","READ F1 1\nLIST ALL 0","RENAME F1 .pdf")) {
            FileTask t = task(true);
            t.start("Circuits");
            assertThrows(bad,IllegalArgumentException.class,()->command(t,bad));
        }
        FileTask t = task(true);
        t.start("Find Term");
        assertThrows(IllegalArgumentException.class,()->command(t,"MOVE F2 D2"));
    }

    @Test public void disablingPagesStillAllowsNamesAndReview() {
        FileTask t = task(false);
        t.start("Circuits");
        assertThrows(IllegalArgumentException.class,()->command(t,"READ F1 1"));
        FileTask other = task(false);
        other.start("Term");
        assertEquals("Lecture Notes.docx",command(other,"RENAME F2 Lecture Notes.docx").edits().get(0).name());
    }

    @Test public void freshKeyForEveryTurnAndLimits() {
        FileTask t = task(true);
        t.start("Circuits");
        String old = t.token();
        command(t,"READ F1 1\nREAD F1 2\nREAD F1 3\nREAD F1 4");
        t.message("Results");
        assertNotEquals(old, t.token());
        assertThrows(IllegalArgumentException.class,()->t.accept("FILES " + old + "\nREAD F1 5"));
        command(t,"READ F1 5\nREAD F1 6\nREAD F1 7\nREAD F1 8");
        t.message("Results");
        assertThrows(IllegalArgumentException.class,()->command(t,"READ F1 9"));
        FileTask repeat = task(true);
        repeat.start("Look up my files");
        command(repeat,"LIST ALL 0");
        repeat.message("Results");
        assertThrows(IllegalArgumentException.class,()->command(repeat,"LIST ALL 0"));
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
        assertTrue(start.contains("Incomplete scan"));
        assertFalse(start.contains("Lecture"));
        String first = command(t,"LIST ALL 0 lecture").listing();
        assertTrue(first.contains("next offset 24"));
        assertTrue(first.length() < 6500);
        t.message(first);
        String second = command(t,"LIST ALL 24 lecture").listing();
        assertTrue(second.contains("next offset 48"));
        assertFalse(second.contains("F1 D1 "));
        t.message(second);
        assertThrows(IllegalArgumentException.class,()->command(t,"READ F10000 1"));
    }
}
