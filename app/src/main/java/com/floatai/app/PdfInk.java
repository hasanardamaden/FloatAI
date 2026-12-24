package com.floatai.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Handwriting, highlights and stamps are annotations, and Android's PdfRenderer never draws those.
 * This copies the annotations of one page into a new one-page PDF of the same size and nothing else.
 * Rendering that on top of the page picture shows both. The original file is only read.
 *
 * NeoReader saves pen strokes as Ink, older versions as PolyLine. An annotation normally brings its
 * own drawing (the appearance stream). Without one, strokes and simple marks are drawn from their points.
 */
final class PdfInk {
    /** Positioned reads, so the renderer can use the same open file. Returns -1 at the end. */
    interface Source {
        long size();
        int read(long at, byte[] into, int length) throws IOException;
    }

    /** pdf is null if there is nothing to draw. missing counts visible annotations that couldn't be drawn. */
    record Overlay(byte[] pdf, int drawn, int missing) {}

    private record Name(String text) {}
    private record Num(String text) {}
    private record Str(byte[] bytes) {}
    private record Ref(int id) {}
    private record Word(String text) {}
    private record Stream(Map<String,Object> dict, long start, int length) {}
    private record Group(int[] ids, int[] at, byte[] data) {}

    private static final int MAX_COPY = 40_000_000, MAX_DATA = 80_000_000, MAX_IDS = 4_000_000, MAX_OBJECTS = 100_000;
    private static final long MAX_REPAIR = 200_000_000L;
    /** Links back into the original document, or parts that mean nothing outside of it. */
    private static final Set<String> SKIP = new HashSet<>(Arrays.asList("Parent", "P", "Popup", "StructParent",
            "StructParents", "OC", "Metadata", "PieceInfo", "Length"));

    private final Source file;
    private long header;
    /** 0 unknown, 1 deleted, positive offset + 2, or negative place in an object stream. */
    private long[] places = new long[1024];
    private final Map<String,Object> trailer = new HashMap<>();
    private final Map<Integer,Object> loaded = new HashMap<>();
    private final Map<Integer,Group> groups = new HashMap<>();
    private final Set<Integer> loading = new HashSet<>();
    private boolean repaired;

    private PdfInk(Source file) { this.file = file; }

    static Overlay overlay(Source file, int page, int pages) throws IOException {
        PdfInk pdf = new PdfInk(file);
        try {
            pdf.open();
            return pdf.build(page, pages);
        } catch (IOException | RuntimeException e) {
            if (pdf.repaired) throw e;
            // PDFium rebuilds a damaged object table. Do the same before giving up.
            PdfInk again = new PdfInk(file);
            again.repair();
            return again.build(page, pages);
        }
    }

    // ---------------------------------------------------------------- the page and its annotations

    private Overlay build(int index, int pages) throws IOException {
        Map<String,Object> root = dict(trailer.get("Root"));
        Object tree = root.get("Pages");
        Map<String,Object> page = new HashMap<>();
        boolean counted = number(dict(tree).get("Count"), -1) == pages;
        if (find(tree, new int[]{index}, page, counted, new HashSet<>()) == null) throw new IOException("page");
        if (!(get(page.get("Annots")) instanceof List<?> annots) || annots.isEmpty()) return new Overlay(null, 0, 0);

        Set<Integer> hidden = new HashSet<>();
        Map<String,Object> layers = dict(dict(root.get("OCProperties")).get("D"));
        for (Object layer : list(layers.get("OFF"))) if (layer instanceof Ref r) hidden.add(r.id);

        Copy out = new Copy();
        StringBuilder draw = new StringBuilder(), forms = new StringBuilder(), states = new StringBuilder();
        int drawn = 0, missing = 0;
        for (Object item : annots) {
            Map<String,Object> a;
            try { a = dict(item); }
            catch (IOException e) { missing++; continue; }
            String type = name(a.get("Subtype"));
            int flags = (int) number(a.get("F"), 0);
            if (type.isEmpty() || type.equals("Popup") || (flags & 2) != 0 || (flags & 32) != 0) continue; // hidden, no view
            if (a.get("OC") instanceof Ref layer && hidden.contains(layer.id)) continue;
            double[] rect = box(a.get("Rect"));
            Object look = appearance(a);
            if (look instanceof Ref ref && rect != null && get(ref) instanceof Stream s && s.length > 0 && box(s.dict.get("BBox")) != null
                    && !trailer.containsKey("Encrypt")) {
                double[] from = bounds(box(s.dict.get("BBox")), numbers(s.dict.get("Matrix")));
                double w = from[2] - from[0], h = from[3] - from[1];
                double x = Math.abs(w) < .001 ? 1 : (rect[2] - rect[0]) / w, y = Math.abs(h) < .001 ? 1 : (rect[3] - rect[1]) / h;
                draw.append("q ").append(n(x)).append("0 0 ").append(n(y)).append(n(rect[0] - from[0] * x)).append(n(rect[1] - from[1] * y))
                        .append("cm /A").append(drawn).append(" Do Q\n");
                forms.append("/A").append(drawn).append(' ').append(out.form(ref)).append(" 0 R ");
                drawn++;
                continue;
            }
            String shape = shape(type, a, rect);
            if (shape != null) {
                double alpha = Math.max(0, Math.min(1, number(a.get("CA"), 1)));
                draw.append("q /G").append(drawn).append(" gs 1 J 1 j ").append(shape).append("Q\n");
                states.append("/G").append(drawn).append("<</Type/ExtGState/CA ").append(n(alpha)).append("/ca ").append(n(alpha))
                        .append(type.equals("Highlight") ? "/BM/Multiply" : "").append(">>");
                drawn++;
            } else if (look != null || Arrays.asList("Ink", "PolyLine", "Polygon", "Line", "Square", "Circle", "FreeText", "Stamp",
                    "Highlight", "Underline", "StrikeOut", "Squiggly").contains(type)) missing++;
        }
        if (drawn == 0) return new Overlay(null, 0, missing);
        return new Overlay(out.finish(page, draw.toString(), forms.toString(), states.toString()), drawn, missing);
    }

    /** Collects inherited page attributes on the way down. */
    private Object find(Object node, int[] left, Map<String,Object> page, boolean counted, Set<Object> seen) throws IOException {
        Map<String,Object> d = dict(node);
        if (seen.size() > 100_000 || (node instanceof Ref && !seen.add(node))) throw new IOException("tree");
        Map<String,Object> old = new HashMap<>(page);
        for (String key : new String[]{"MediaBox", "CropBox", "Rotate"}) if (d.containsKey(key)) page.put(key, d.get(key));
        if (!d.containsKey("Kids")) {
            if (left[0]-- == 0) {
                page.put("Annots", d.get("Annots"));
                page.put("UserUnit", d.get("UserUnit"));
                return d;
            }
        } else {
            for (Object kid : list(d.get("Kids"))) {
                Map<String,Object> k = dict(kid);
                int count = (int) number(k.get("Count"), 0);
                if (counted && k.containsKey("Kids") && count > 0 && count <= left[0]) { left[0] -= count; continue; }
                Object hit = find(kid, left, page, counted, seen);
                if (hit != null) return hit;
            }
        }
        page.clear();
        page.putAll(old);
        return null;
    }

    private Object appearance(Map<String,Object> a) throws IOException {
        Object normal = dict(a.get("AP")).get("N");
        if (get(normal) instanceof Map<?,?>) return dict(normal).get(name(a.get("AS")));
        return normal;
    }

    /** Drawing commands for annotations that come without their own. */
    private String shape(String type, Map<String,Object> a, double[] rect) throws IOException {
        Map<String,Object> style = dict(a.get("BS"));
        double[] border = numbers(a.get("Border"));
        double w = number(style.get("W"), border.length > 2 ? border[2] : 1);
        String line = color(a.get("C"), true), fill = color(a.get("IC"), false);
        StringBuilder s = new StringBuilder();
        switch (type) {
            case "Ink": {
                s.append(line).append(n(w > 0 ? w : 1)).append("w ");
                boolean any = false;
                for (Object stroke : list(a.get("InkList"))) any |= path(s, numbers(stroke), "S ");
                return any ? s.toString() : null;
            }
            case "PolyLine": case "Line": {
                s.append(line).append(n(w > 0 ? w : 1)).append("w ");
                return path(s, numbers(a.get(type.equals("Line") ? "L" : "Vertices")), "S ") ? s.toString() : null;
            }
            case "Polygon":
                s.append(line).append(fill).append(n(w > 0 ? w : 1)).append("w ");
                return path(s, numbers(a.get("Vertices")), fill.isEmpty() ? "s " : "b ") ? s.toString() : null;
            case "Square": case "Circle": {
                if (rect == null || (w <= 0 && fill.isEmpty())) return null;
                double x = rect[0] + w / 2, y = rect[1] + w / 2, r = (rect[2] - rect[0] - w) / 2, t = (rect[3] - rect[1] - w) / 2;
                if (r <= 0 || t <= 0) return null;
                s.append(line).append(fill).append(n(w)).append("w ");
                if (type.equals("Square")) s.append(n(x)).append(n(y)).append(n(r * 2)).append(n(t * 2)).append("re ");
                else {
                    double cx = x + r, cy = y + t, k = .5523;
                    s.append(n(cx + r)).append(n(cy)).append("m ");
                    double[][] turns = {{1, 0, 0, 1}, {0, 1, -1, 0}, {-1, 0, 0, -1}, {0, -1, 1, 0}};
                    for (double[] q : turns) s.append(n(cx + r * (q[0] + k * q[2]))).append(n(cy + t * (q[1] + k * q[3])))
                            .append(n(cx + r * (q[2] + k * q[0]))).append(n(cy + t * (q[3] + k * q[1])))
                            .append(n(cx + r * q[2])).append(n(cy + t * q[3])).append("c ");
                }
                return s.append(w <= 0 ? "f " : fill.isEmpty() ? "s " : "b ").toString();
            }
            case "Highlight": case "Underline": case "StrikeOut": case "Squiggly": {
                double[] quads = numbers(a.get("QuadPoints"));
                if (quads.length < 8) {
                    if (rect == null) return null;
                    quads = new double[]{rect[0], rect[3], rect[2], rect[3], rect[0], rect[1], rect[2], rect[1]};
                }
                // Points are upper left, upper right, lower left, lower right, also on turned text.
                for (int i = 0; i + 7 < quads.length; i += 8) {
                    double[] q = Arrays.copyOfRange(quads, i, i + 8);
                    if (type.equals("Highlight")) {
                        s.append(color(a.get("C"), true).toLowerCase(Locale.ROOT));
                        path(s, new double[]{q[0], q[1], q[2], q[3], q[6], q[7], q[4], q[5]}, "f ");
                    } else {
                        double up = type.equals("StrikeOut") ? .5 : .08;
                        s.append(line).append(n(Math.max(.7, Math.hypot(q[0] - q[4], q[1] - q[5]) / 16))).append("w ");
                        path(s, new double[]{q[4] + (q[0] - q[4]) * up, q[5] + (q[1] - q[5]) * up,
                                q[6] + (q[2] - q[6]) * up, q[7] + (q[3] - q[7]) * up}, "S ");
                    }
                }
                return s.toString();
            }
            default: return null;
        }
    }

    private static boolean path(StringBuilder s, double[] p, String end) {
        if (p.length < 2) return false;
        s.append(n(p[0])).append(n(p[1])).append("m ");
        // A dot of the pen is one point. Round caps make a line of no length visible.
        if (p.length < 4) s.append(n(p[0] + .01)).append(n(p[1])).append("l ");
        for (int i = 2; i + 1 < p.length; i += 2) s.append(n(p[i])).append(n(p[i + 1])).append("l ");
        s.append(end);
        return true;
    }

    private String color(Object value, boolean stroke) throws IOException {
        double[] c = numbers(value);
        String op = c.length == 1 ? "g" : c.length == 3 ? "rg" : c.length == 4 ? "k" : null;
        if (op == null) return stroke ? "0 G " : "";
        StringBuilder s = new StringBuilder();
        for (double part : c) s.append(n(part));
        return s.append(stroke ? op.toUpperCase(Locale.ROOT) : op).append(' ').toString();
    }

    private static String n(double value) {
        if (Double.isNaN(value) || Math.abs(value) > 1e7) return "0 ";
        return String.format(Locale.ROOT, "%.4f ", value);
    }

    private static double[] bounds(double[] box, double[] m) {
        if (m.length != 6) return box;
        double[] out = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (int i = 0; i < 4; i++) {
            double x = box[(i & 1) * 2], y = box[1 + (i & 2)];
            double u = m[0] * x + m[2] * y + m[4], v = m[1] * x + m[3] * y + m[5];
            out[0] = Math.min(out[0], u); out[1] = Math.min(out[1], v);
            out[2] = Math.max(out[2], u); out[3] = Math.max(out[3], v);
        }
        return out;
    }

    // ---------------------------------------------------------------- the new PDF

    private final class Copy {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private final Map<Integer,Integer> ids = new HashMap<>();
        private final Set<Integer> forms = new HashSet<>();
        private final ArrayDeque<Integer> queue = new ArrayDeque<>();
        private final List<Integer> offsets = new ArrayList<>();

        private int id(int old) {
            return ids.computeIfAbsent(old, k -> { queue.add(k); return ids.size() + 5; });
        }

        int form(Ref ref) {
            forms.add(ref.id);
            return id(ref.id);
        }

        private void text(String s) throws IOException {
            out.write(s.getBytes(StandardCharsets.ISO_8859_1));
            if (out.size() > MAX_COPY) throw new IOException("large");
        }

        private void begin(int id) throws IOException {
            while (offsets.size() < id) offsets.add(0);
            offsets.set(id - 1, out.size());
            text(id + " 0 obj\n");
        }

        byte[] finish(Map<String,Object> page, String draw, String names, String states) throws IOException {
            text("%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n");
            begin(1); text("<</Type/Catalog/Pages 2 0 R>>\nendobj\n");
            begin(2); text("<</Type/Pages/Kids[3 0 R]/Count 1>>\nendobj\n");
            begin(3); text("<</Type/Page/Parent 2 0 R/Contents 4 0 R/Resources<</XObject<<" + names + ">>/ExtGState<<" + states + ">>>>");
            for (String key : new String[]{"MediaBox", "CropBox", "Rotate", "UserUnit"}) {
                Object value = get(page.get(key));
                if (value == null) continue;
                text("/" + key + " ");
                if (value instanceof List<?>) { text("["); for (double d : numbers(value)) text(n(d)); text("]"); }
                else text(n(number(value, 0)).replaceAll("\\.0+ $", " "));
            }
            text(">>\nendobj\n");
            begin(4); text("<</Length " + draw.length() + ">>stream\n" + draw + "\nendstream\nendobj\n");
            while (!queue.isEmpty()) {
                if (ids.size() > MAX_OBJECTS) throw new IOException("large");
                int old = queue.remove();
                Object value;
                try { value = get(new Ref(old)); }
                catch (IOException e) { value = null; } // one bad font must not hide every stroke
                begin(ids.get(old));
                if (value instanceof Stream s) {
                    text("<<");
                    if (forms.contains(old)) text("/Type/XObject/Subtype/Form");
                    entries(s.dict, forms.contains(old));
                    text("/Length " + s.length + ">>stream\n");
                    byte[] data = raw(s);
                    out.write(data, 0, data.length);
                    text("\nendstream");
                } else write(value, 0);
                text("\nendobj\n");
            }
            int xref = out.size();
            text("xref\n0 " + (offsets.size() + 1) + "\n0000000000 65535 f \n");
            for (int at : offsets) text(String.format(Locale.ROOT, "%010d 00000 n \n", at));
            text("trailer\n<</Size " + (offsets.size() + 1) + "/Root 1 0 R>>\nstartxref\n" + xref + "\n%%EOF\n");
            return out.toByteArray();
        }

        private void entries(Map<String,Object> d, boolean form) throws IOException {
            for (Map.Entry<String,Object> e : d.entrySet()) {
                if (SKIP.contains(e.getKey()) || (form && (e.getKey().equals("Type") || e.getKey().equals("Subtype")))) continue;
                write(new Name(e.getKey()), 0);
                text(" ");
                write(e.getValue(), 1);
            }
        }

        private void write(Object v, int depth) throws IOException {
            if (depth > 60) throw new IOException("deep");
            if (v instanceof Ref r) text(id(r.id) + " 0 R");
            else if (v instanceof Num num) text(num.text);
            else if (v instanceof Boolean b) text(b.toString());
            else if (v instanceof Name name) {
                StringBuilder s = new StringBuilder("/");
                for (char c : name.text.toCharArray())
                    if (c > 32 && c < 127 && "()<>[]{}/%#".indexOf(c) < 0) s.append(c);
                    else s.append(String.format(Locale.ROOT, "#%02X", (int) c & 0xff));
                text(s.toString());
            } else if (v instanceof Str str) {
                StringBuilder s = new StringBuilder("<");
                for (byte b : str.bytes) s.append(Character.forDigit(b >> 4 & 15, 16)).append(Character.forDigit(b & 15, 16));
                text(s.append('>').toString());
            } else if (v instanceof List<?> l) {
                text("[");
                for (Object o : l) { write(o, depth + 1); text(" "); }
                text("]");
            } else if (v instanceof Map<?,?>) {
                text("<<");
                entries(dict(v), false);
                text(">>");
            } else text("null");
        }
    }

    // ---------------------------------------------------------------- values

    private Object get(Object value) throws IOException {
        for (int i = 0; value instanceof Ref ref; i++) {
            if (i > 20) throw new IOException("loop");
            value = load(ref.id);
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private Map<String,Object> dict(Object value) throws IOException {
        Object v = get(value);
        if (v instanceof Stream s) return s.dict;
        return v instanceof Map<?,?> ? (Map<String,Object>) v : new HashMap<>();
    }

    private List<?> list(Object value) throws IOException {
        return get(value) instanceof List<?> l ? l : new ArrayList<>();
    }

    private String name(Object value) throws IOException { return get(value) instanceof Name n ? n.text : ""; }

    private double number(Object value, double other) throws IOException {
        if (!(get(value) instanceof Num n)) return other;
        try { return Double.parseDouble(n.text); } catch (NumberFormatException e) { return other; }
    }

    private double[] numbers(Object value) throws IOException {
        List<?> l = list(value);
        double[] out = new double[l.size()];
        for (int i = 0; i < out.length; i++) out[i] = number(l.get(i), 0);
        return out;
    }

    private double[] box(Object value) throws IOException {
        double[] b = numbers(value);
        if (b.length < 4) return null;
        return new double[]{Math.min(b[0], b[2]), Math.min(b[1], b[3]), Math.max(b[0], b[2]), Math.max(b[1], b[3])};
    }

    // ---------------------------------------------------------------- objects in the file

    private void open() throws IOException {
        byte[] head = new byte[(int) Math.min(1024, file.size())];
        full(0, head);
        int at = new String(head, StandardCharsets.ISO_8859_1).indexOf("%PDF-");
        header = Math.max(0, at); // offsets count from here
        byte[] end = new byte[(int) Math.min(4096, file.size())];
        full(file.size() - end.length, end);
        int start = new String(end, StandardCharsets.ISO_8859_1).lastIndexOf("startxref");
        if (start < 0) throw new IOException("startxref");
        Lexer lex = new Lexer(file, file.size() - end.length + start + 9);
        if (!(lex.value(0) instanceof Num first)) throw new IOException("startxref");
        ArrayDeque<Long> todo = new ArrayDeque<>();
        Set<Long> seen = new HashSet<>();
        todo.add(whole(first));
        while (!todo.isEmpty()) {
            long offset = todo.remove();
            if (!seen.add(offset)) continue;
            Map<String,Object> t = table(offset + header);
            // The newest table comes first, so earlier entries win.
            for (Map.Entry<String,Object> e : t.entrySet()) trailer.putIfAbsent(e.getKey(), e.getValue());
            if (t.get("XRefStm") instanceof Num n) todo.add(whole(n));
            if (t.get("Prev") instanceof Num n) todo.add(whole(n));
        }
        if (!(trailer.get("Root") instanceof Ref)) throw new IOException("root");
    }

    private static long whole(Num n) throws IOException {
        try { return (long) Double.parseDouble(n.text); } catch (NumberFormatException e) { throw new IOException("number"); }
    }

    private void place(int id, long where, boolean replace) throws IOException {
        if (id < 0 || id > MAX_IDS) return;
        if (id >= places.length) places = Arrays.copyOf(places, Math.max(id + 1, places.length * 2));
        if (replace || places[id] == 0) places[id] = where;
    }

    @SuppressWarnings("unchecked")
    private Map<String,Object> table(long at) throws IOException {
        Lexer lex = new Lexer(file, at);
        Object first = lex.value(0);
        if (first instanceof Word w && w.text.equals("xref")) {
            while (true) {
                Object from = lex.value(0);
                if (from instanceof Word t && t.text.equals("trailer")) break;
                if (!(from instanceof Num a) || !(lex.value(0) instanceof Num b)) throw new IOException("xref");
                long id = whole(a), count = whole(b);
                for (long i = 0; i < count; i++, id++) {
                    if (!(lex.value(0) instanceof Num offset) || !(lex.value(0) instanceof Num)
                            || !(lex.value(0) instanceof Word kind)) throw new IOException("xref");
                    place((int) Math.min(id, Integer.MAX_VALUE), kind.text.equals("n") ? whole(offset) + 2 : 1, false);
                }
            }
            if (!(lex.value(0) instanceof Map<?,?> t)) throw new IOException("trailer");
            return (Map<String,Object>) t;
        }
        if (!(first instanceof Num) || !(lex.value(0) instanceof Num) || !(lex.value(0) instanceof Word w) || !w.text.equals("obj")
                || !(body(lex) instanceof Stream s)) throw new IOException("xref");
        double[] widths = numbers(s.dict.get("W"));
        if (widths.length < 3) throw new IOException("xref");
        int[] w3 = {(int) widths[0], (int) widths[1], (int) widths[2]};
        int size = w3[0] + w3[1] + w3[2];
        if (size <= 0 || w3[0] < 0 || w3[1] < 0 || w3[2] < 0) throw new IOException("xref");
        byte[] data = data(s);
        double[] index = numbers(s.dict.get("Index"));
        if (index.length < 2) index = new double[]{0, number(s.dict.get("Size"), 0)};
        int p = 0;
        for (int i = 0; i + 1 < index.length; i += 2) {
            for (int id = (int) index[i], end = id + (int) index[i + 1]; id < end && p + size <= data.length; id++, p += size) {
                long kind = w3[0] == 0 ? 1 : big(data, p, w3[0]), a = big(data, p + w3[0], w3[1]), b = big(data, p + w3[0] + w3[1], w3[2]);
                place(id, kind == 1 ? a + 2 : kind == 2 ? inGroup(a, b) : 1, false);
            }
        }
        return s.dict;
    }

    private static long inGroup(long group, long index) { return -(group << 24 | index & 0xffffff) - 1; }

    private static long big(byte[] data, int at, int length) {
        long v = 0;
        for (int i = 0; i < length; i++) v = v << 8 | data[at + i] & 0xff;
        return v;
    }

    private Object load(int id) throws IOException {
        if (loaded.containsKey(id)) return loaded.get(id);
        long where = id < 0 || id >= places.length ? 1 : places[id];
        if (where == 0 || where == 1) return null;
        if (!loading.add(id)) throw new IOException("loop");
        try {
            Object value;
            if (where > 0) {
                Lexer lex = new Lexer(file, where - 2 + header);
                if (!(lex.value(0) instanceof Num n) || whole(n) != id || !(lex.value(0) instanceof Num)
                        || !(lex.value(0) instanceof Word w) || !w.text.equals("obj")) throw new IOException("object");
                value = body(lex);
            } else {
                long packed = -(where + 1);
                Group g = group((int) (packed >> 24));
                int i = (int) (packed & 0xffffff);
                if (i >= g.ids.length || g.ids[i] != id) {
                    i = 0;
                    while (i < g.ids.length && g.ids[i] != id) i++;
                    if (i == g.ids.length) return null;
                }
                value = new Lexer(bytes(g.data), g.at[i]).value(0);
            }
            loaded.put(id, value);
            return value;
        } finally { loading.remove(id); }
    }

    private Group group(int id) throws IOException {
        Group g = groups.get(id);
        if (g != null) return g;
        if (trailer.containsKey("Encrypt")) throw new IOException("locked");
        if (!(load(id) instanceof Stream s)) throw new IOException("group");
        byte[] data = data(s);
        int count = Math.min(MAX_OBJECTS, (int) number(s.dict.get("N"), 0)), first = (int) number(s.dict.get("First"), 0);
        int[] ids = new int[count], at = new int[count];
        Lexer lex = new Lexer(bytes(data), 0);
        for (int i = 0; i < count; i++) {
            if (!(lex.value(0) instanceof Num a) || !(lex.value(0) instanceof Num b)) throw new IOException("group");
            ids[i] = (int) whole(a);
            at[i] = first + (int) whole(b);
        }
        g = new Group(ids, at, data);
        if (groups.size() > 12) groups.clear();
        groups.put(id, g);
        return g;
    }

    /** The value after "obj". Finds the end of a stream even if its length is wrong. */
    @SuppressWarnings("unchecked")
    private Object body(Lexer lex) throws IOException {
        Object value = lex.value(0);
        if (!(value instanceof Map<?,?>)) return value;
        if (!(lex.value(0) instanceof Word w) || !w.text.equals("stream")) return value;
        long start = lex.at;
        int c = lex.read();
        if (c == '\r') { start++; c = lex.read(); }
        if (c == '\n') start++;
        Map<String,Object> d = (Map<String,Object>) value;
        long length = (long) number(d.get("Length"), -1);
        if (length < 0 || start + length > file.size() || !endsAt(start + length)) {
            length = -1;
            byte[] block = new byte[65536];
            for (long at = start; at < Math.min(file.size(), start + MAX_COPY); at += block.length - 9) {
                int n = file.read(at, block, (int) Math.min(block.length, file.size() - at));
                if (n <= 0) break;
                int hit = new String(block, 0, n, StandardCharsets.ISO_8859_1).indexOf("endstream");
                if (hit >= 0) { length = at + hit - start; break; }
            }
            if (length < 0) throw new IOException("stream");
        }
        if (length > MAX_DATA) throw new IOException("large");
        return new Stream(d, start, (int) length);
    }

    private boolean endsAt(long at) throws IOException {
        byte[] end = new byte[(int) Math.min(16, file.size() - at)];
        full(at, end);
        return new String(end, StandardCharsets.ISO_8859_1).trim().startsWith("endstrea");
    }

    private void full(long at, byte[] into) throws IOException {
        byte[] part = new byte[into.length];
        for (int done = 0; done < into.length; ) {
            int n = file.read(at + done, part, into.length - done);
            if (n <= 0) throw new IOException("end");
            System.arraycopy(part, 0, into, done, n);
            done += n;
        }
    }

    private byte[] raw(Stream s) throws IOException {
        byte[] data = new byte[s.length];
        full(s.start, data);
        return data;
    }

    /** Only object tables and object streams are decoded here. Drawings are copied as they are. */
    private byte[] data(Stream s) throws IOException {
        byte[] data = raw(s);
        Object filter = get(s.dict.get("Filter")), parms = get(s.dict.get("DecodeParms"));
        if (filter instanceof List<?> l) {
            if (l.size() > 1) throw new IOException("filter");
            filter = l.isEmpty() ? null : get(l.get(0));
            if (parms instanceof List<?> p) parms = p.isEmpty() ? null : p.get(0);
        }
        if (filter == null) return data;
        if (!(filter instanceof Name f) || !(f.text.equals("FlateDecode") || f.text.equals("Fl"))) throw new IOException("filter");
        Inflater inflater = new Inflater();
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length * 3);
        try {
            inflater.setInput(data);
            byte[] part = new byte[65536];
            while (!inflater.finished()) {
                int n = inflater.inflate(part);
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break;
                out.write(part, 0, n);
                if (out.size() > MAX_DATA) throw new IOException("large");
            }
        } catch (DataFormatException e) {
            if (out.size() == 0) throw new IOException("data");
        } finally { inflater.end(); }
        byte[] plain = out.toByteArray();
        Map<String,Object> p = dict(parms);
        int predictor = (int) number(p.get("Predictor"), 1);
        if (predictor < 2) return plain;
        if (predictor < 10) throw new IOException("predictor");
        int bits = (int) (number(p.get("Colors"), 1) * number(p.get("BitsPerComponent"), 8));
        int row = (int) ((number(p.get("Columns"), 1) * bits + 7) / 8), pixel = Math.max(1, bits / 8);
        if (row <= 0) throw new IOException("predictor");
        int rows = (plain.length + row) / (row + 1);
        byte[] done = new byte[rows * row];
        for (int y = 0; y < rows; y++) {
            int kind = plain[y * (row + 1)];
            for (int x = 0; x < row && y * (row + 1) + 1 + x < plain.length; x++) {
                int here = y * row + x;
                int left = x < pixel ? 0 : done[here - pixel] & 0xff, up = y == 0 ? 0 : done[here - row] & 0xff;
                int corner = x < pixel || y == 0 ? 0 : done[here - row - pixel] & 0xff, add = 0;
                if (kind == 1) add = left;
                else if (kind == 2) add = up;
                else if (kind == 3) add = (left + up) / 2;
                else if (kind == 4) {
                    int e = left + up - corner, a = Math.abs(e - left), b = Math.abs(e - up), c = Math.abs(e - corner);
                    add = a <= b && a <= c ? left : b <= c ? up : corner;
                }
                done[here] = (byte) (plain[y * (row + 1) + 1 + x] + add);
            }
        }
        return done;
    }

    /** Finds every object by its text if the table is damaged. The last copy of an object counts. */
    @SuppressWarnings("unchecked")
    private void repair() throws IOException {
        repaired = true;
        if (file.size() > MAX_REPAIR) throw new IOException("large");
        List<Integer> packed = new ArrayList<>();
        List<Long> trailers = new ArrayList<>();
        int overlap = 300, catalog = -1;
        byte[] block = new byte[1 << 20];
        for (long at = 0; at < file.size(); at += block.length - overlap) {
            int n = 0;
            while (n < block.length) {
                byte[] part = new byte[block.length - n];
                int got = file.read(at + n, part, part.length);
                if (got <= 0) break;
                System.arraycopy(part, 0, block, n, got);
                n += got;
            }
            for (int i = 0; i + 7 <= n; i++) {
                if (block[i] == 't' && new String(block, i, 7, StandardCharsets.ISO_8859_1).equals("trailer")) trailers.add(at + i + 7);
                if (block[i] != 'o' || block[i + 1] != 'b' || block[i + 2] != 'j') continue;
                int p = i;
                int[] value = new int[2], digits = new int[2];
                for (int part = 0; part < 2; part++) {
                    int space = p;
                    while (p > 0 && block[p - 1] <= 32 && block[p - 1] >= 0) p--;
                    if (part == 1 && space == p) break;
                    int unit = 1;
                    while (p > 0 && block[p - 1] >= '0' && block[p - 1] <= '9' && digits[part] < 9) {
                        value[part] += (block[--p] - '0') * unit;
                        unit *= 10;
                        digits[part]++;
                    }
                    if (digits[part] == 0) break;
                }
                if (digits[1] == 0) continue;
                place(value[1], at + p + 2, true);
                String after = new String(block, i, Math.min(overlap, n - i), StandardCharsets.ISO_8859_1);
                if (after.contains("/ObjStm")) packed.add(value[1]);
                if (after.contains("/XRef")) trailers.add(at + i + 3);
                if (after.contains("/Catalog")) catalog = value[1];
            }
        }
        for (long at : trailers) {
            try { if (new Lexer(file, at).value(0) instanceof Map<?,?> t) trailer.putAll((Map<String,Object>) t); }
            catch (IOException ignored) { /* another trailer may be intact */ }
        }
        for (int id : packed) {
            try {
                Group g = group(id);
                for (int i = 0; i < g.ids.length; i++) if (g.ids[i] < places.length && places[g.ids[i]] > 1) continue;
                    else place(g.ids[i], inGroup(id, i), true);
            } catch (IOException ignored) { /* use the objects that can be read */ }
        }
        if (!dict(trailer.get("Root")).containsKey("Pages") && catalog >= 0) trailer.put("Root", new Ref(catalog));
        if (!(trailer.get("Root") instanceof Ref)) throw new IOException("root");
    }

    private static Source bytes(byte[] data) {
        return new Source() {
            @Override public long size() { return data.length; }
            @Override public int read(long at, byte[] into, int length) {
                int n = (int) Math.min(length, data.length - at);
                if (n <= 0) return -1;
                System.arraycopy(data, (int) at, into, 0, n);
                return n;
            }
        };
    }

    /** Reads one value at a time. Closing brackets and unknown words come back as Word. */
    private static final class Lexer {
        private final Source source;
        private final byte[] buffer = new byte[2048];
        private long from = -1;
        private int filled;
        long at;

        Lexer(Source source, long at) { this.source = source; this.at = at; }

        private int peek() throws IOException {
            if (from < 0 || at < from || at >= from + filled) {
                if (at < 0 || at >= source.size()) return -1;
                filled = source.read(at, buffer, buffer.length);
                from = at;
                if (filled <= 0) { filled = 0; return -1; }
            }
            return buffer[(int) (at - from)] & 0xff;
        }

        int read() throws IOException {
            int c = peek();
            if (c >= 0) at++;
            return c;
        }

        private static boolean ends(Word w, String close) {
            return w.text.equals(close) || w.text.equals("endobj") || w.text.equals("stream");
        }

        private static boolean space(int c) { return c == 32 || c == 10 || c == 13 || c == 9 || c == 12 || c == 0; }
        private static boolean regular(int c) { return c >= 0 && !space(c) && "()<>[]{}/%".indexOf(c) < 0; }

        Object value(int depth) throws IOException {
            if (depth > 60) throw new IOException("deep");
            int c = read();
            while (space(c) || c == '%') {
                if (c == '%') while (c >= 0 && c != 10 && c != 13) c = read();
                else c = read();
            }
            if (c < 0) throw new IOException("end");
            if (c == '/') {
                StringBuilder s = new StringBuilder();
                while (regular(peek())) {
                    int x = read();
                    if (x == '#') {
                        int a = Character.digit(read(), 16), b = Character.digit(read(), 16);
                        x = a < 0 || b < 0 ? '#' : a * 16 + b;
                    }
                    s.append((char) x);
                }
                return new Name(s.toString());
            }
            if (c == '(') return string();
            if (c == '<') {
                if (peek() != '<') return hex();
                read();
                Map<String,Object> d = new LinkedHashMap<>();
                while (true) {
                    Object key = value(depth + 1);
                    if (key instanceof Word w && ends(w, ">>")) return d;
                    if (!(key instanceof Name name)) continue; // skip stray bytes, as PDFium does
                    Object v = value(depth + 1);
                    if (v instanceof Word w && ends(w, ">>")) return d;
                    d.put(name.text, v instanceof Word ? null : v);
                }
            }
            if (c == '[') {
                List<Object> l = new ArrayList<>();
                while (true) {
                    Object v = value(depth + 1);
                    if (v instanceof Word w) {
                        if (ends(w, "]")) return l;
                        if (!w.text.equals("null")) continue;
                        v = null;
                    }
                    l.add(v);
                }
            }
            if (c == '>') {
                if (peek() == '>') read();
                return new Word(">>");
            }
            if (!regular(c)) return new Word(String.valueOf((char) c));
            StringBuilder s = new StringBuilder().append((char) c);
            while (regular(peek()) && s.length() < 200) s.append((char) read());
            String text = s.toString();
            if (text.equals("true")) return true;
            if (text.equals("false")) return false;
            if (!(c >= '0' && c <= '9') && c != '-' && c != '+' && c != '.') return new Word(text);
            for (int i = 0; i < text.length(); i++) if ("0123456789+-.".indexOf(text.charAt(i)) < 0) return new Word(text);
            // "12 0 R" is a reference, "12 0 13" is three numbers.
            if (c >= '0' && c <= '9' && text.length() < 10 && text.indexOf('.') < 0 && space(peek())) {
                long back = at;
                while (space(peek())) read();
                int digits = 0;
                while (peek() >= '0' && peek() <= '9' && digits < 6) { read(); digits++; }
                if (digits > 0 && space(peek())) {
                    while (space(peek())) read();
                    if (read() == 'R' && !regular(peek())) {
                        try { return new Ref(Integer.parseInt(text)); } catch (NumberFormatException ignored) { }
                    }
                }
                at = back;
            }
            return new Num(text);
        }

        private Str hex() throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int high = -1;
            for (int c = read(); c != '>'; c = read()) {
                if (c < 0) throw new IOException("string");
                int d = Character.digit(c, 16);
                if (d < 0) continue;
                if (high < 0) high = d;
                else { out.write(high * 16 + d); high = -1; }
            }
            if (high >= 0) out.write(high * 16);
            return new Str(out.toByteArray());
        }

        private Str string() throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (int open = 1; ; ) {
                int c = read();
                if (c < 0) throw new IOException("string");
                if (c == '(') open++;
                else if (c == ')' && --open == 0) return new Str(out.toByteArray());
                else if (c == '\\') {
                    c = read();
                    int i = "nrtbf".indexOf(c);
                    if (i >= 0) c = "\n\r\t\b\f".charAt(i);
                    else if (c == '\r') { if (peek() == '\n') read(); continue; }
                    else if (c == '\n') continue;
                    else if (c >= '0' && c <= '7') {
                        c -= '0';
                        for (int k = 0; k < 2 && peek() >= '0' && peek() <= '7'; k++) c = c * 8 + read() - '0';
                    }
                }
                out.write(c);
            }
        }
    }
}
