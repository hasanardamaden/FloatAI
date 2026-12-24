package com.floatai.app;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One local, user-picked SAF tree. All methods that contact a provider run on a worker. */
final class StudyTree {
    private static final String[] COLUMNS = { Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS };
    private static final int MAX_ROWS = 10000, MAX_DIRS = 1000;

    record Doc(String id, String name, String mime, long size, long modified, int flags) {
        String parent() { return id.substring(0, id.lastIndexOf('/')); }
        boolean directory() { return Document.MIME_TYPE_DIR.equals(mime); }
        boolean canRename() { return !directory() && (flags & Document.FLAG_SUPPORTS_RENAME) != 0; }
    }
    record Catalog(String rootId, List<Doc> files, List<String> searchKeys, boolean partial) {
        static Catalog snapshot(String rootId, List<Doc> files, boolean partial) {
            // Bucket first to avoid applying regexes during every sort comparison.
            files.sort(Comparator.comparing(Doc::id, String.CASE_INSENSITIVE_ORDER));
            List<Doc> ordered = new ArrayList<>(files.size());
            List<Doc> named = new ArrayList<>();
            for (Doc doc : files) (FolderRules.generic(doc.name) ? ordered : named).add(doc);
            ordered.addAll(named);
            List<String> keys = new ArrayList<>(ordered.size());
            for (Doc doc : ordered) keys.add(FolderRules.key(doc.id.substring(rootId.length() + 1)));
            return new Catalog(rootId, ordered, keys, partial);
        }
    }
    record Change(Doc doc, String next) {}
    record Result(List<Change> undo, List<String> notes) {}

    final Uri tree;
    final String root;
    private final Context app;
    private final ContentResolver resolver;
    final CancellationSignal stop;

    StudyTree(Context ctx, String selected) {
        this(ctx, selected, new CancellationSignal());
    }

    StudyTree(Context ctx, String selected, CancellationSignal signal) {
        stop = signal;
        app = ctx.getApplicationContext();
        resolver = app.getContentResolver();
        tree = Uri.parse(selected);
        root = FolderAccess.label(selected);
    }

    void check(boolean write) throws IOException {
        stop.throwIfCanceled();
        if (!FolderAccess.granted(app, tree, write)) {
            throw new IOException(write ? "Write access is unavailable. Select the folder again in Settings."
                    : "Access ended. Check the folder in Settings.");
        }
    }

    Uri uri(String id) {
        if (!id.equals(root) && (!id.startsWith(root + "/") || !FolderRules.validRoot(id)))
            throw new SecurityException("Outside selected folder.");
        return DocumentsContract.buildDocumentUriUsingTree(tree, id);
    }

    private Cursor children(String parent) throws IOException {
        uri(parent);
        Uri list = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent);
        Cursor c = resolver.query(list, COLUMNS, null, null, null, stop);
        if (c == null) throw new IOException("Folder unavailable.");
        return c;
    }

    private Doc row(Cursor c, String parent) {
        String id = c.getString(0), name = c.getString(1);
        if (id == null || !FolderRules.child(root, parent, id, name)) return null;
        return new Doc(id, name, c.getString(2), c.isNull(3) ? -1 : c.getLong(3),
                c.isNull(4) ? -1 : c.getLong(4), c.getInt(5));
    }

    /** One projection per directory. Never open a document while listing it. */
    Catalog scan() throws IOException {
        List<Doc> files = new ArrayList<>();
        boolean partial = walk(new Budget(), files, null);
        return Catalog.snapshot(root, files, partial);
    }

    /** One budget across all requested trees. No repeated queries to service LIST commands. */
    static final class Budget {
        final long deadline = SystemClock.elapsedRealtime() + 20000;
        int rows, dirs, pathChars;
        // Bound aggregate path storage too, for very deeply nested folders on low-RAM devices.
        boolean expired() {
            return SystemClock.elapsedRealtime() > deadline || rows >= MAX_ROWS || pathChars > 2_000_000;
        }
    }

    boolean walk(Budget budget, List<Doc> files, List<String> directories) throws IOException {
        check(false);
        ArrayDeque<String> queue = new ArrayDeque<>();
        queue.add(root);
        Set<String> seen = new HashSet<>();
        if (directories != null) directories.add(root);
        budget.dirs++;
        boolean partial = false;
        outer: while (!queue.isEmpty()) {
            stop.throwIfCanceled();
            if (budget.expired()) { partial = true; break; }
            String parent = queue.removeFirst();
            try (Cursor c = children(parent)) {
                if (c.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING)) partial = true;
                while (c.moveToNext()) {
                    stop.throwIfCanceled();
                    if (budget.expired()) {
                        partial = true;
                        break outer;
                    }
                    budget.rows++;
                    Doc d = row(c, parent);
                    if (d == null || !seen.add(d.id)) continue;
                    budget.pathChars += d.id.length();
                    if (d.directory()) {
                        if (++budget.dirs <= MAX_DIRS) {
                            queue.addLast(d.id);
                            if (directories != null) directories.add(d.id);
                        } else partial = true;
                    } else if (directories != null || FolderRules.supported(d.name)) files.add(d);
                }
            } catch (IOException | SecurityException e) {
                if (parent.equals(root)) throw new IOException("Can't list this folder. Select it again in Settings.");
                partial = true;
            }
        }
        return partial;
    }

    Doc current(String id, String parent) throws IOException {
        try (Cursor c = resolver.query(uri(id), COLUMNS, null, null, null, stop)) {
            if (c != null && c.moveToFirst()) {
                Doc d = row(c, parent);
                if (d != null && d.id.equals(id) && !d.directory()) return d;
            }
        }
        throw new IOException("This file is no longer there.");
    }

    void unchanged(Doc d) throws IOException {
        if (!FolderRules.child(root, d.parent(), d.id, d.name)
                || !d.equals(current(d.id, d.parent()))) {
            throw new IOException(d.name + " changed since the last scan. Try again.");
        }
    }

    static boolean confirmedRelocation(Doc before, Set<String> oldFolder, Doc after, String expectedId) {
        return !oldFolder.contains(FolderRules.key(before.name)) && !before.id.equals(expectedId)
                && after.id.equals(expectedId) && !after.directory()
                && before.size >= 0 && before.size == after.size
                && before.modified > 0 && before.modified == after.modified;
    }

    /** One provider call, never retried. The caller has already checked the source and reserved next. */
    String relocate(Doc before, StudyTree dest, String parent, String next) throws IOException {
        boolean rename = before.parent().equals(parent);
        if (rename ? dest != this : !next.equals(before.name)) throw new IOException("Invalid destination.");
        String expected = parent + "/" + next;
        dest.uri(expected);
        Uri result;
        try {
            result = rename
                    ? DocumentsContract.renameDocument(resolver, uri(before.id), next)
                    : DocumentsContract.moveDocument(resolver, uri(before.id), uri(before.parent()), dest.uri(parent));
        } catch (FileNotFoundException missing) {
            // Android 9 can look up the old path AFTER the filesystem rename succeeded.
            // Only accept a verifiable change in our two grants. Never repeat the operation.
            check(true);
            dest.check(true);
            Set<String> oldNames = occupied(before.parent());
            if (confirmedRelocation(before, oldNames, dest.current(expected, parent), expected)) return expected;
            throw new IOException("Couldn't verify the file change. Check both locations.", missing);
        }
        if (result == null) throw new IOException("Android didn't confirm the operation.");
        return DocumentsContract.getDocumentId(result);
    }

    void requireDestination(String id) throws IOException {
        check(true);
        try (Cursor c = resolver.query(uri(id), COLUMNS, null, null, null, stop)) {
            if (c != null && c.moveToFirst() && id.equals(c.getString(0))
                    && Document.MIME_TYPE_DIR.equals(c.getString(2))
                    && (c.getInt(5) & Document.FLAG_DIR_SUPPORTS_CREATE) != 0) return;
        }
        throw new IOException("Destination missing or read only. Check the folder in Settings.");
    }

    ParcelFileDescriptor open(Doc d) throws IOException {
        check(false);
        unchanged(d);
        ParcelFileDescriptor fd = resolver.openFileDescriptor(uri(d.id), "r", stop);
        if (fd == null) throw new IOException("Can't read this document.");
        return fd;
    }

    Set<String> occupied(String parent) throws IOException {
        Set<String> names = new HashSet<>();
        try (Cursor c = children(parent)) {
            if (c.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING))
                throw new IOException("Directory is still loading.");
            while (c.moveToNext()) {
                stop.throwIfCanceled();
                if (c.getPosition() >= MAX_ROWS || c.isNull(1)) throw new IOException("Can't check all names.");
                names.add(FolderRules.key(c.getString(1)));
            }
        }
        return names;
    }

    /** Preflight the whole selection before any edit. No delete, replace, raw paths or moves. */
    Result rename(List<Change> changes) throws IOException {
        check(true);
        if (changes.isEmpty() || changes.size() > FolderRules.MAX_FILES) throw new IOException("Invalid batch.");
        preflight(changes);
        return apply(changes);
    }

    private void preflight(List<Change> changes) throws IOException {
        Map<String, Set<String>> dirs = new HashMap<>();
        Set<String> sources = new HashSet<>();
        for (Change ch : changes) {
            Doc d = ch.doc;
            FolderRules.checkName(d.name, ch.next);
            if (!sources.add(d.id) || !d.canRename()) throw new IOException("Can't rename " + d.name);
            unchanged(d);
            String parent = d.parent();
            if (!dirs.containsKey(parent)) dirs.put(parent, occupied(parent));
            FolderRules.reserve(dirs.get(parent), ch.next);
        }
    }

    private Result apply(List<Change> changes) {
        List<Change> undo = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        for (Change ch : changes) {
            Doc d = ch.doc;
            try {
                unchanged(d);
                check(true);
                String newId = relocate(d, this, d.parent(), ch.next);
                if (!newId.startsWith(d.parent() + "/") || newId.equals(d.id)) throw new IOException();
                Doc actual = current(newId, d.parent());
                undo.add(new Change(actual, d.name));
                if (!actual.name.equals(ch.next)) {
                    notes.add("Android used " + actual.name + " instead. Stopped.");
                    break;
                }
            } catch (Exception e) {
                notes.add("Stopped at " + d.name + ". Check its name on the tablet. Later files were skipped.");
                break;
            }
        }
        return new Result(undo, notes);
    }
}
