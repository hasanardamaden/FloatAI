package com.floatai.app;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.floatai.app.FileTask.Action;
import com.floatai.app.FileTask.Dir;
import com.floatai.app.FileTask.Edit;
import com.floatai.app.FileTask.File;

/** Executes a native, user-approved list. No path from the model is ever opened. */
final class FileEdits {
    record Result(int completed, List<Edit> undo, String report) {}
    private record Step(Edit edit, boolean renameFirst) {}

    private final Context app;
    private final ContentResolver resolver;
    private final CancellationSignal stop;
    private final Map<String,StudyTree> trees = new HashMap<>();
    private final Map<Dir,Set<String>> names = new HashMap<>();
    private final List<Edit> undo = new ArrayList<>();
    private final StringBuilder report = new StringBuilder();
    private byte[] buffer;

    FileEdits(Context ctx, CancellationSignal stop) {
        app = ctx.getApplicationContext();
        this.stop = stop;
        resolver = app.getContentResolver();
    }

    private StudyTree tree(Dir dir) {
        return trees.computeIfAbsent(dir.tree(), key -> new StudyTree(app, key, stop));
    }

    private Set<String> names(Dir dir) throws IOException {
        if (!names.containsKey(dir)) {
            if (dir.planned()) throw new IOException("Select the proposed parent folder too.");
            StudyTree t = tree(dir);
            t.requireDestination(dir.id());
            names.put(dir, t.occupied(dir.id()));
        }
        return names.get(dir);
    }

    private static String volume(Dir d) { return d.id().substring(0, d.id().indexOf(':')); }

    private List<Step> preflight(List<Edit> approved) throws IOException {
        if (approved.isEmpty() || approved.size() > FolderRules.MAX_FILES) throw new IOException("Invalid selection.");
        List<Step> steps = new ArrayList<>();
        Set<String> sources = new HashSet<>();
        for (Edit e : approved) {
            stop.throwIfCanceled();
            Set<String> target = names(e.target());
            FolderRules.reserve(target, e.name());
            boolean renameFirst = false;
            if (e.action() == Action.CREATE) {
                names.put(e.target().child(e.name()), new HashSet<>());
            } else {
                StudyTree.Doc d = e.file().doc();
                Dir from = e.file().parent();
                StudyTree src = tree(from);
                src.check(e.action() != Action.COPY);
                src.unchanged(d);
                if (!from.id().equals(d.parent())) throw new IOException("Unexpected source folder.");
                if (e.rename()) FolderRules.checkFileName(d.name(), e.name());
                if (e.action() != Action.COPY) {
                    if (!sources.add(d.id())) throw new IOException("Duplicate change to " + d.name());
                    if (e.rename() && !d.canRename()) throw new IOException("Can't rename " + d.name());
                }
                if (e.action() == Action.MOVE) {
                    if (!volume(from).equals(volume(e.target())))
                        throw new IOException("For different storage volumes, request a copy. Originals stay in place.");
                    if ((d.flags() & Document.FLAG_SUPPORTS_MOVE) == 0)
                        throw new IOException("Android can't move " + d.name() + ". Try a copy.");
                    // A combined move and rename needs one free intermediate filename.
                    if (e.rename() && !target.add(FolderRules.key(d.name()))) {
                        FolderRules.reserve(names(from), e.name());
                        renameFirst = true;
                    }
                } else if (e.action() == Action.RENAME && (!e.rename() || !from.equals(e.target()))) {
                    throw new IOException("Invalid rename.");
                }
            }
            steps.add(new Step(e, renameFirst));
        }
        return steps;
    }

    Result apply(List<Edit> approved) throws IOException {
        List<Step> steps = preflight(approved);
        names.clear();
        int completed = 0;
        for (Step step : steps) {
            Edit edit = step.edit();
            try {
                stop.throwIfCanceled();
                StudyTree dest = tree(edit.target());
                dest.requireDestination(edit.target().id());
                switch (edit.action()) {
                    case CREATE -> createFolder(edit, dest);
                    case COPY -> copy(edit, dest);
                    case RENAME, MOVE -> relocate(step);
                }
                completed++;
                report.append("\n\n").append(edit.description());
            } catch (Exception ex) {
                report.append("\n\nStopped at ").append(edit.description()).append("\n")
                        .append(ex instanceof IOException ? ex.getMessage() : "Access interrupted.")
                        .append(" Check this item. Later operations were skipped.");
                break;
            }
        }
        Collections.reverse(undo);
        return new Result(completed, undo, completed + " of " + approved.size() + " completed." + report);
    }

    private static String resultId(Uri result) throws IOException {
        if (result == null) throw new IOException("Android didn't confirm the operation.");
        return DocumentsContract.getDocumentId(result);
    }

    private void createFolder(Edit e, StudyTree dest) throws IOException {
        String id = resultId(DocumentsContract.createDocument(resolver, dest.uri(e.target().id()),
                Document.MIME_TYPE_DIR, e.name()));
        if (!id.equals(e.target().child(e.name()).id())) throw new IOException("Android chose a different name.");
    }

    private File rename(File f, String next) throws IOException {
        StudyTree t = tree(f.parent());
        t.unchanged(f.doc());
        t.check(true);
        String id = resultId(DocumentsContract.renameDocument(resolver, t.uri(f.doc().id()), next));
        return new File(f.parent(), t.current(id, f.parent().id()));
    }

    private File move(File f, Dir destination) throws IOException {
        StudyTree src = tree(f.parent()), dest = tree(destination);
        src.unchanged(f.doc());
        src.check(true);
        dest.check(true);
        String id = resultId(DocumentsContract.moveDocument(resolver, src.uri(f.doc().id()),
                src.uri(f.parent().id()), dest.uri(destination.id())));
        // Resolve the new ID under the destination grant, even when the provider returned a source tree URI.
        return new File(destination.existing(), dest.current(id, destination.id()));
    }

    private void relocate(Step step) throws IOException {
        Edit e = step.edit();
        File original = e.file(), current = original;
        try {
            if (step.renameFirst()) {
                current = rename(current, e.name());
                if (!current.doc().name().equals(e.name())) throw new IOException("Unexpected intermediate filename.");
            }
            if (e.action() == Action.MOVE) {
                String expected = current.doc().name();
                current = move(current, e.target());
                if (!current.doc().name().equals(expected)) throw new IOException("Unexpected name after move.");
            }
            if (!step.renameFirst() && e.rename()) current = rename(current, e.name());
            if (!current.doc().name().equals(e.name())) throw new IOException("Android chose a different name.");
        } finally {
            if (!current.doc().id().equals(original.doc().id())) {
                Action reverse = current.parent().equals(original.parent()) ? Action.RENAME : Action.MOVE;
                undo.add(new Edit(reverse, current, original.parent(), original.doc().name()));
            }
        }
    }

    /** Write a new random staging document, verify length, then rename it. Never truncate a user file. */
    private void copy(Edit e, StudyTree dest) throws IOException {
        File f = e.file();
        StudyTree src = tree(f.parent());
        String parent = e.target().id();
        String tag = "FloatAI-" + UUID.randomUUID() + ".part";
        Uri staged = null;
        boolean finished = false;
        try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(src.open(f.doc()))) {
            dest.check(true);
            String id = resultId(DocumentsContract.createDocument(resolver, dest.uri(parent),
                    "application/octet-stream", tag));
            if (!id.equals(parent + "/" + tag) && !id.equals(parent + "/" + tag + ".bin"))
                throw new IOException("Unexpected name for temporary copy.");
            staged = dest.uri(id);
            if (buffer == null) buffer = new byte[128 * 1024];
            long length = 0;
            try (OutputStream out = resolver.openOutputStream(staged, "w")) {
                if (out == null) throw new IOException("Can't write the copy.");
                int count;
                while ((count = in.read(buffer)) != -1) {
                    stop.throwIfCanceled();
                    out.write(buffer, 0, count);
                    length += count;
                }
            }
            if ((f.doc().size() >= 0 && length != f.doc().size()) || dest.current(id, parent).size() != length)
                throw new IOException("Incomplete copy.");
            src.check(false);
            src.unchanged(f.doc());
            dest.check(true);
            if (dest.occupied(parent).contains(FolderRules.key(e.name())))
                throw new IOException("Destination appeared during copy.");
            stop.throwIfCanceled();
            String actual = resultId(DocumentsContract.renameDocument(resolver, staged, e.name()));
            finished = true;
            if (!actual.equals(parent + "/" + e.name())) throw new IOException("Android chose a different name.");
        } finally {
            if (staged != null && !finished) {
                // Only this operation's freshly created, random temporary file can be cleaned up.
                try {
                    if (!DocumentsContract.deleteDocument(resolver, staged)) report.append("\nCheck temporary file ").append(tag);
                } catch (Exception ignored) { report.append("\nCheck temporary file ").append(tag); }
            }
        }
    }
}
