package com.floatai.app;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Pure validation for external-storage IDs and a deliberately small plain-text reply format. */
final class FolderRules {
    static final int MAX_PAGES = 4, MAX_FILES = 30, MAX_REPLY = 8192;
    private static final Pattern UNSAFE = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}/\\\\:*?\"<>|]");
    private static final Pattern GENERIC = Pattern.compile(
            "(?:[0-9 _().-]+|(?:scan(?:ned)?|img|document|download|file|untitled|image|screenshot|pdf|photo|cam[ _-]?scanner|belge|tarama|adsız)[ _().0-9-]*|[a-f0-9-]{16,})");
    private FolderRules() {}

    static boolean validRoot(String root) {
        int colon = root.indexOf(':');
        if (colon <= 0 || colon >= root.length() - 1 || !safePart(root.substring(0, colon))) return false;
        for (String part : root.substring(colon + 1).split("/", -1)) if (!safePart(part)) return false;
        return true;
    }

    static boolean overlap(String a, String b) {
        return a.equals(b) || a.startsWith(b + "/") || b.startsWith(a + "/");
    }

    static boolean child(String root, String parent, String id, String name) {
        return (parent.equals(root) || parent.startsWith(root + "/"))
                && validRoot(parent) && safePart(name) && id.equals(parent + "/" + name);
    }

    static boolean safePart(String name) {
        return name != null && !name.isEmpty() && !name.startsWith(".") && !name.endsWith(".")
                && name.equals(name.trim()) && !UNSAFE.matcher(name).find();
    }

    static String extension(String name) {
        int pos = name.lastIndexOf('.');
        return pos > 0 ? name.substring(pos) : "";
    }

    static boolean supported(String name) {
        switch (extension(name).toLowerCase(Locale.ROOT)) {
            case ".pdf": case ".txt": case ".md": case ".csv": case ".log": case ".tsv": case ".jpeg": case ".jpg": case ".png": case ".webp":
                return true;
            default: return false;
        }
    }

    static boolean generic(String name) {
        return GENERIC.matcher(name.substring(0, name.length() - extension(name).length())
                .toLowerCase(Locale.ROOT)).matches();
    }

    static String key(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    static void reserve(Set<String> occupied, String proposed) throws java.io.IOException {
        if (!occupied.add(key(proposed)))
            throw new java.io.IOException("Name already used in this folder.\n" + proposed);
    }

    static void checkName(String old, String next) {
        if (!supported(old)) throw invalid();
        checkFileName(old, next);
    }

    // A file organization task may move or copy any visible regular file. Never change its type.
    static void checkFileName(String old, String next) {
        String ext = extension(old);
        if (!safePart(old) || !safePart(next) || !extension(next).equals(ext)
                || !safePart(next.substring(0, next.length() - ext.length()))
                || next.getBytes(StandardCharsets.UTF_8).length > 255 || key(old).equals(key(next))) {
            throw new IllegalArgumentException("Use a different plain filename with the original " + ext + " extension.");
        }
    }

    enum Action { READ, RENAME, FIND }
    record Item(int id, int page, String name) {}
    record Reply(Action action, List<Item> items, String search) {}

    static Reply parse(String text, String token, Set<Integer> shared) {
        if (text == null || text.length() > MAX_REPLY) throw invalid();
        String[] lines = text.trim().split("\\r?\\n", -1);
        if (lines.length < 2 || lines.length > MAX_FILES + 1) throw invalid();
        Action action;
        if (lines[0].equals("READ " + token)) action = Action.READ;
        else if (lines[0].equals("RENAME " + token)) action = Action.RENAME;
        else if (lines[0].equals("FIND " + token)) action = Action.FIND;
        else throw invalid();
        List<Item> items = new ArrayList<>();
        if (action == Action.FIND) {
            if (lines.length != 2 || lines[1].length() > 80 || !safePart(lines[1])) throw invalid();
            return new Reply(action, items, lines[1]);
        }
        if (action == Action.READ && lines.length > MAX_PAGES + 1) throw invalid();
        Set<String> seen = new HashSet<>();
        for (int i = 1; i < lines.length; ++i) {
            int split = lines[i].indexOf(' ');
            if (split <= 0 || split == lines[i].length() - 1) throw invalid();
            int id = number(lines[i].substring(0, split));
            if (!shared.contains(id)) throw invalid();
            String arg = lines[i].substring(split + 1);
            int page = action == Action.READ ? number(arg) : 0;
            if (!seen.add(id + "/" + page)) throw invalid();
            if (page == 0 && !safePart(arg)) throw invalid();
            items.add(new Item(id, page, page == 0 ? arg : ""));
        }
        return new Reply(action, items, "");
    }

    private static int number(String value) {
        if (!value.matches("[1-9][0-9]{0,5}")) throw invalid();
        return Integer.parseInt(value);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Expected a single command for this session with the IDs you shared.");
    }
}
