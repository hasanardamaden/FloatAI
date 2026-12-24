package com.floatai.app;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

public class FolderRulesTest {
    private static final String TOKEN = "ace012345678";
    private static final String ROOT = "primary:Üniversite";
    private static final String TREE_URI = "content://com.android.externalstorage.documents/tree/primary%3A%C3%9Cniversite";

    @Test public void onlyDirectChildrenOfKnownDirectoriesInThisTree() {
        String parent = ROOT + "/Math/Week 1";
        assertTrue(FolderRules.child(ROOT, parent, parent + "/1.pdf", "1.pdf"));
        assertTrue(FolderRules.child(ROOT, ROOT, ROOT + "/Math", "Math"));
        assertFalse(FolderRules.child(ROOT, ROOT, parent + "/1.pdf", "1.pdf"));
        assertFalse(FolderRules.child(ROOT, ROOT, "primary:Private/1.pdf", "1.pdf"));
        assertFalse(FolderRules.child(ROOT, ROOT + "2", ROOT + "2/1.pdf", "1.pdf"));
        for (String bad : List.of("..", "../other", ".hidden", "x/y", "name\\x", "tmp\n", "\u202Efdp"))
            assertFalse(FolderRules.child(ROOT, ROOT, ROOT + "/" + bad, bad));
        for (String bad : List.of("primary:", "primary:/", "primary:.", "bad", "primary:ok/../secret", "primary:ok//x"))
            assertFalse(FolderRules.validRoot(bad));
        assertTrue(FolderRules.validRoot("45AB-B7CA:Notes/Math"));
        assertTrue(FolderRules.overlap(ROOT, parent));
        assertTrue(FolderRules.overlap(parent, ROOT));
        assertFalse(FolderRules.overlap(ROOT, ROOT + "2"));
    }

    private StudyTree.Doc doc(String folder, String name) {
        return new StudyTree.Doc(ROOT + "/" + folder + "/" + name, name, "application/pdf", 42, 1234, 64);
    }

    private FolderSession session(boolean naming) {
        List<StudyTree.Doc> files = new ArrayList<>(List.of(doc("Physics", "Waves.pdf"), doc("Math", "10001231.pdf"),
                doc("Physics", "scan_4.pdf")));
        return new FolderSession(TREE_URI, StudyTree.Catalog.snapshot(ROOT, files, false),
                naming, "https://chatgpt.com/");
    }

    @Test public void noAbsolutePathsAndStableIdsAcrossFilters() {
        FolderSession s = session(false);
        assertEquals("Math/10001231.pdf", s.path(1));
        assertEquals(List.of(1,2,3), s.filter(""));
        assertEquals(List.of(2,3), s.filter("PHYSICS"));
        assertEquals(List.of(3), s.filter("wave"));
        assertTrue(s.filter("primary").isEmpty());
        assertFalse(s.prompt(s.path(1)).contains(ROOT));
        assertFalse(s.prompt(s.path(1)).contains(TREE_URI));
        assertTrue(s.prompt("").contains("READ " + s.token));
    }

    @Test public void candidatesNotAllDocuments() {
        for (String n : List.of("1000097911.pdf", "scan_0042.PDF", "download (7).pdf", "IMG_9783.jpg",
                "f4bcf7de-7d22-4b2c-8011-2a3e83be2319.pdf")) assertTrue(n, FolderRules.generic(n));
        for (String n : List.of("AC Circuit Analysis.pdf", "Physics 1.pdf", "scan optics.pdf"))
            assertFalse(n, FolderRules.generic(n));
        assertFalse(FolderRules.supported("unsafe.apk"));
        assertTrue(FolderRules.supported("TEST.PDF"));
    }

    @Test public void multiplePagesOneDocumentAndFilenameSearch() {
        FolderRules.Reply r = parse("READ " + TOKEN + "\r\n2 5\r\n2 6\r\n1 1");
        assertEquals(FolderRules.Action.READ, r.action());
        assertEquals(3, r.items().size());
        assertEquals(6, r.items().get(1).page());
        assertEquals("Cálculo", parse("FIND " + TOKEN + "\nCálculo").search());
    }

    private static FolderRules.Reply parse(String block) {
        return FolderRules.parse(block, TOKEN, Set.of(1,2));
    }

    @Test public void rejectsUnsupportedStaleMalformedOrOversizedRequests() {
        for (String body : List.of("DELETE " + TOKEN + "\n1 1", "READ old\n1 1", "READ " + TOKEN,
                "FIND " + TOKEN + "\n../other", "RENAME " + TOKEN + "\n1 A.pdf\n1 B.pdf",
                "RENAME " + TOKEN + "\n1 ../secret.pdf", "READ " + TOKEN + "\n" + "x".repeat(10000)))
            assertThrows(IllegalArgumentException.class, () -> parse(body));
        for (String args : List.of("3 1", "0 1", "1 0", "1 -1", "1 00001", "1 1\n1 1", "2 1 extra",
                "1 1\n1 2\n1 3\n1 4\n1 5", "content://fake 1", "1 1\nRENAME " + TOKEN + "\n1 A.pdf"))
            assertThrows(IllegalArgumentException.class, () -> parse("READ " + TOKEN + "\n" + args));
    }

    @Test public void onlySharedIdsAndOnlyInNamingMode() {
        FolderSession s = session(true);
        String request = "RENAME " + s.token + "\n1 Devre Analizi.pdf";
        assertThrows(IllegalArgumentException.class, () -> FolderRules.parse(request, s.token, s.shared));
        s.shared.add(1);
        FolderRules.Reply r = FolderRules.parse(request, s.token, s.shared);
        assertEquals("Devre Analizi.pdf", s.changes(r).get(0).next());
        assertEquals("10001231.pdf", s.changes(r).get(0).doc().name());
        assertThrows(IllegalArgumentException.class, () -> session(false).changes(r));
        assertThrows(IllegalArgumentException.class, () -> FolderRules.parse(request, session(true).token, s.shared));
    }

    @Test public void extensionAndNameValidation() {
        FolderRules.checkName("old.PDF", "Çalışma 02.PDF");
        for (String bad : List.of("old.pdf", "OLD.pdf", "name.exe", "a.pdf.exe", ".pdf", ".a.pdf",
                "a.PDF", "a/b.pdf", "a\\b.pdf", "a\u202E.pdf", "a\n.pdf", "a:.pdf", "ä".repeat(129)+".pdf"))
            assertThrows(bad, IllegalArgumentException.class, () -> FolderRules.checkName("old.pdf", bad));
    }

    @Test public void normalizedCollisionsWithExistingFilesAndTheSameBatch() throws IOException {
        Set<String> names = new HashSet<>();
        names.add(FolderRules.key("Résumé.pdf"));
        assertThrows(IOException.class, () -> FolderRules.reserve(names, "Re\u0301sume\u0301.pdf"));
        FolderRules.reserve(names, "Course.pdf");
        assertThrows(IOException.class, () -> FolderRules.reserve(names, "COURSE.pdf"));
        FolderRules.reserve(new HashSet<>(), "Course.pdf");
    }

    @Test public void notesInOldEncodings() throws Exception {
        assertEquals("Çalışma ş", FolderRules.decode("Çalışma ş".getBytes("UTF-8"), "tr"));
        assertEquals("Çalışma ş", FolderRules.decode("Çalışma ş".getBytes("windows-1254"), "tr"));
        assertEquals("Résumé", FolderRules.decode("Résumé".getBytes("windows-1252"), "fr"));
        assertEquals("Ders", FolderRules.decode("\uFEFFDers".getBytes("UTF-8"), "tr"));
        assertEquals("Ders", FolderRules.decode("\uFEFFDers".getBytes("UTF-16LE"), "tr"));
        assertEquals("", FolderRules.decode(new byte[0], "tr"));
        byte[] cut = java.util.Arrays.copyOf("Notş".getBytes("UTF-8"), 4); // ends inside a character
        assertEquals("Not", FolderRules.decode(cut, "tr"));
    }

    @Test public void onlyDocumentsAreAttached() {
        for (String n : List.of("a.pdf", "a.DOCX", "a.pptx", "a.xlsx", "a.txt", "a.py", "a.png")) assertTrue(n, FolderRules.attachable(n));
        for (String n : List.of("a.apk", "a.exe", "a.zip", "noextension", ".pdf")) assertFalse(n, FolderRules.attachable(n));
    }
}
