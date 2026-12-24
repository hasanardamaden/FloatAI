package com.floatai.app;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.Deflater;

import static org.junit.Assert.*;

public class PdfInkTest {
    private static final String INK = "<</Type/Annot/Subtype/Ink/Rect[10 10 90 90]/C[0 0 1]/BS<</W 3>>/InkList[[10 10 50 90 90 10][20 20]]>>";

    private static byte[] ascii(String s) { return s.getBytes(StandardCharsets.ISO_8859_1); }

    /** Two pages. Annotations are on the second, with inherited size and rotation. */
    private static String pdf(String annots, String... more) {
        List<String> objects = new ArrayList<>(List.of("<</Type/Catalog/Pages 2 0 R/OCProperties<</D<</OFF[9 0 R]>>>>>>",
                "<</Type/Pages/Kids[3 0 R 4 0 R]/Count 2/MediaBox[0 0 200 300]/Rotate 90>>",
                "<</Type/Page/Parent 2 0 R>>", "<</Type/Page/Parent 2 0 R/CropBox[0 0 100 100]/Annots " + annots + ">>"));
        objects.addAll(List.of(more));
        StringBuilder s = new StringBuilder("%PDF-1.4\n"), table = new StringBuilder("0000000000 65535 f \n");
        for (int i = 0; i < objects.size(); i++) {
            table.append(String.format("%010d 00000 n \n", s.length()));
            s.append(i + 1).append(" 0 obj\n").append(objects.get(i)).append("\nendobj\n");
        }
        int at = s.length();
        return s + "xref\n0 " + (objects.size() + 1) + "\n" + table + "trailer\n<</Size " + (objects.size() + 1)
                + "/Root 1 0 R>>\nstartxref\n" + at + "\n%%EOF\n";
    }

    private static PdfInk.Overlay read(byte[] data, int page, int pages) throws Exception {
        return PdfInk.overlay(new PdfInk.Source() {
            @Override public long size() { return data.length; }
            @Override public int read(long at, byte[] into, int length) {
                int n = (int) Math.min(Math.min(length, 700), data.length - at); // short reads are allowed
                if (n <= 0) return -1;
                System.arraycopy(data, (int) at, into, 0, n);
                return n;
            }
        }, page, pages);
    }

    private static PdfInk.Overlay read(String s) throws Exception { return read(ascii(s), 1, 2); }
    private static String text(PdfInk.Overlay o) { return new String(o.pdf(), StandardCharsets.ISO_8859_1); }

    @Test public void penStrokesWithoutAnAppearance() throws Exception {
        PdfInk.Overlay o = read(pdf("[" + INK + "]"));
        assertEquals(1, o.drawn());
        assertEquals(0, o.missing());
        String s = text(o);
        assertTrue(s, s.contains("0.0000 0.0000 1.0000 RG 3.0000 w 10.0000 10.0000 m 50.0000 90.0000 l 90.0000 10.0000 l S"));
        assertTrue(s, s.contains("20.0000 20.0000 m 20.0100 20.0000 l S")); // a dot
        assertTrue(s, s.contains("/MediaBox [0.0000 0.0000 200.0000 300.0000 ]"));
        assertTrue(s, s.contains("/CropBox [0.0000 0.0000 100.0000 100.0000 ]") && s.contains("/Rotate 90"));
        // Older BOOX versions
        s = text(read(pdf("5 0 R", "[6 0 R]", "<</Subtype/PolyLine/Rect[0 0 9 9]/Vertices[1 2 3 4]>>")));
        assertTrue(s, s.contains("0 G 1.0000 w 1.0000 2.0000 m 3.0000 4.0000 l S"));
        // The overlay is a valid PDF by itself
        assertEquals(0, read(o.pdf(), 0, 1).drawn());
    }

    @Test public void appearanceIsCopiedWithEverythingItNeeds() throws Exception {
        PdfInk.Overlay o = read(pdf("[5 0 R]", "<</Subtype/Ink/P 4 0 R/Rect[10 20 110 70]/AP<</N 6 0 R>>>>",
                "<</BBox[0 0 50 100]/Resources<</ExtGState<</G 7 0 R>>>>/Length 8 0 R>>stream\n0 0 m 5 5 l S\nendstream",
                "<</LW 2/Name(a\\)\\101)>>", "13"));
        String s = text(o);
        assertEquals(1, o.drawn());
        assertTrue(s, s.contains("q 2.0000 0 0 0.5000 10.0000 20.0000 cm /A0 Do Q"));
        assertTrue(s, s.contains("/Type/XObject/Subtype/Form") && s.contains("0 0 m 5 5 l S"));
        assertTrue(s, s.contains("/LW 2") && s.contains("<612941>"));
        assertFalse(s, s.contains("/P "));
    }

    @Test public void onlyVisibleAnnotationsOfThisPage() throws Exception {
        assertNull(read(ascii(pdf("[" + INK + "]")), 0, 2).pdf());
        for (String none : List.of("[]", "null", "[" + INK.replace("/Rect", "/F 2/Rect") + INK.replace("/Rect", "/F 32/Rect") + "]",
                "[" + INK.replace("/Rect", "/OC 9 0 R/Rect") + "]", "[<</Subtype/Popup/Rect[0 0 9 9]>> <</Subtype/Link/Rect[0 0 9 9]>>]")) {
            PdfInk.Overlay o = read(pdf(none));
            assertNull(none, o.pdf());
            assertEquals(none, 0, o.missing());
        }
        // Typed notes without a drawing can't be shown. Say so.
        assertEquals(1, read(pdf("[<</Subtype/FreeText/Rect[0 0 9 9]/Contents(Hi)>>]")).missing());
        assertEquals(1, read(pdf("[" + INK + "<</Subtype/FreeText/Rect[0 0 9 9]>>]")).missing());
    }

    @Test public void notesAddedByALaterSave() throws Exception {
        String first = pdf("[]");
        int page = first.length();
        String added = "4 0 obj\n<</Type/Page/Parent 2 0 R/Annots[5 0 R]>>\nendobj\n";
        String second = first + added + "5 0 obj\n" + INK + "\nendobj\n";
        int at = second.length();
        second += "xref\n4 2\n" + String.format("%010d 00000 n \n%010d 00000 n \n", page, page + added.length())
                + "trailer\n<</Size 6/Root 1 0 R/Prev " + first.substring(first.indexOf("startxref") + 10, first.indexOf("\n%%EOF"))
                + ">>\nstartxref\n" + at + "\n%%EOF\n";
        assertEquals(1, read(second).drawn());
        // Damaged tables and bytes before the header
        assertEquals(1, read(second.replaceAll("startxref\n\\d+", "startxref\n3")).drawn());
        assertEquals(1, read("junk\n" + second).drawn());
    }

    @Test public void compressedObjects() throws Exception {
        String[] objects = {"<</Type/Catalog/Pages 2 0 R>>", "<</Type/Pages/Kids[3 0 R]/Count 1>>",
                "<</Type/Page/MediaBox[0 0 9 9]/Annots[4 0 R]>>", INK};
        StringBuilder index = new StringBuilder(), body = new StringBuilder();
        for (int i = 0; i < 4; i++) { index.append(i + 1).append(' ').append(body.length()).append(' '); body.append(objects[i]).append(' '); }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(ascii("%PDF-1.5\n"));
        int group = out.size();
        stream(out, "5 0 obj\n<</Type/ObjStm/N 4/First " + index.length(), ascii(index + body.toString()));
        int table = out.size();
        ByteArrayOutputStream rows = new ByteArrayOutputStream();
        int[][] entries = {{0, 0, 0}, {2, 5, 0}, {2, 5, 1}, {2, 5, 2}, {2, 5, 3}, {1, group, 0}};
        byte[] last = new byte[4];
        for (int[] e : entries) { // PNG "up" predictor, as most writers use
            byte[] row = {(byte) e[0], (byte) (e[1] >> 8), (byte) e[1], (byte) e[2]};
            rows.write(2);
            for (int i = 0; i < 4; i++) rows.write(row[i] - last[i]);
            last = row;
        }
        stream(out, "6 0 obj\n<</Type/XRef/W[1 2 1]/Size 6/Root 1 0 R/DecodeParms<</Predictor 12/Columns 4>>", rows.toByteArray());
        String tail = "startxref\n" + table + "\n%%EOF";
        out.write(ascii(tail));
        assertEquals(1, read(out.toByteArray(), 0, 1).drawn());
        byte[] broken = ascii(new String(out.toByteArray(), StandardCharsets.ISO_8859_1).replace(tail, "startxref\n1\n%%EOF"));
        assertEquals(1, read(broken, 0, 1).drawn());
    }

    private static void stream(ByteArrayOutputStream out, String head, byte[] data) throws Exception {
        Deflater d = new Deflater();
        d.setInput(data);
        d.finish();
        byte[] packed = new byte[data.length + 200];
        int n = d.deflate(packed);
        out.write(ascii(head + "/Filter/FlateDecode/Length " + n + ">>stream\r\n"));
        out.write(packed, 0, n);
        out.write(ascii("\nendstream\nendobj\n"));
    }

    @Test public void loopsAndRubbishEnd() {
        for (String s : List.of("", "%PDF-1.4", "not a pdf", pdf("[5 0 R]", "5 0 R").replace("/Kids[3 0 R 4 0 R]", "/Kids[2 0 R]"),
                pdf("[").replace("startxref", "x"), "%PDF-1.4\n1 0 obj\n" + "[".repeat(5000)))
            assertThrows(java.io.IOException.class, () -> read(s));
    }
}
