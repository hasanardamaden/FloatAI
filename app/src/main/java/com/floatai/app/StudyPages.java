package com.floatai.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.ParcelFileDescriptor;
import android.util.Base64;

import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** A single short-lived renderer connection, reused across one approved preview batch. */
final class StudyPages implements AutoCloseable, ServiceConnection {
    private final Context app;
    private final CompletableFuture<Messenger> service = new CompletableFuture<>();
    private boolean bound;
    private volatile CompletableFuture<Bundle> pending;
    private static final int BLOCK = 3000, MAX_TEXT = 3_000_000;

    /** lost: the picture lacks some handwriting or notes of the page. */
    record Page(String label, String text, String[] file, Bitmap thumbnail, boolean lost) {
        Page(String label, String text, String[] file, Bitmap thumbnail) { this(label, text, file, thumbnail, false); }
    }

    StudyPages(Context c) { app = c.getApplicationContext(); }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        service.complete(new Messenger(binder));
    }

    @Override public void onServiceDisconnected(ComponentName name) {
        service.completeExceptionally(new IOException());
        CompletableFuture<Bundle> wait = pending;
        if (wait != null) wait.completeExceptionally(new IOException());
    }

    @Override public void close() {
        if (bound) app.unbindService(this);
    }

    /** A document's bytes. Longer ones are cut only for text pages, otherwise refused. */
    private static byte[] bytes(StudyTree tree, StudyTree.Doc doc, int limit, boolean cut) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream((int) Math.max(1024, Math.min(doc.size(), limit)));
        try (java.io.InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(tree.open(doc))) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) {
                tree.stop.throwIfCanceled();
                if (out.size() + n > limit) {
                    if (!cut) throw new IOException("Too large to attach. The limit is " + FileTask.size(limit) + ".");
                    out.write(buffer, 0, limit - out.size());
                    break;
                }
                out.write(buffer, 0, n);
            }
        }
        return out.toByteArray();
    }

    /** The unchanged original as an attachment, {base64, mime, name}. */
    static String[] original(StudyTree tree, StudyTree.Doc doc, int limit) throws IOException {
        byte[] data = bytes(tree, doc, limit, false);
        if (data.length == 0) throw new IOException("This file is empty.");
        return new String[]{Base64.encodeToString(data, Base64.NO_WRAP), FolderRules.mime(doc.name()), doc.name()};
    }

    Page read(StudyTree tree, StudyTree.Doc doc, int id, int page) throws IOException {
        return read(tree, doc, id, page, true);
    }

    Page read(StudyTree tree, StudyTree.Doc doc, int id, int page, boolean thumbnail) throws IOException {
        if (!FolderRules.supported(doc.name())) throw new IOException("No page preview for this type.");
        String ext = FolderRules.extension(doc.name()).toLowerCase(Locale.ROOT);
        String label = "ID " + id + " • " + doc.name();
        if (FolderRules.text(doc.name())) {
            String all = FolderRules.decode(bytes(tree, doc, MAX_TEXT, true), Locale.getDefault().getLanguage()).replace('\0', ' ');
            int blocks = (all.length() + BLOCK - 1) / BLOCK;
            if (blocks == 0) throw new IOException("This text file is empty.");
            if (page > blocks) throw new IOException("Only " + blocks + " page(s).");
            String text = all.substring((page - 1) * BLOCK, Math.min(all.length(), page * BLOCK));
            return new Page(label + " • page " + page + "/" + blocks, text, null, null);
        }
        Bundle result;
        boolean pdf = ext.equals(".pdf");
        try (ParcelFileDescriptor fd = tree.open(doc); ParcelFileDescriptor scratch = pdf ? scratch() : null) {
            if (!bound) {
                bound = app.bindService(new Intent(app, PageService.class), this, Context.BIND_AUTO_CREATE);
                if (!bound) throw new IOException("Page renderer unavailable.");
            }
            CompletableFuture<Bundle> reply = new CompletableFuture<>();
            pending = reply;
            Message request = Message.obtain();
            Bundle input = new Bundle();
            input.putParcelable("file", fd);
            input.putInt("page", page);
            input.putBoolean("pdf", pdf);
            if (scratch != null) input.putParcelable("scratch", scratch);
            request.setData(input);
            request.replyTo = new Messenger(new Handler(Looper.getMainLooper(), msg -> {
                reply.complete(msg.getData());
                return true;
            }));
            tree.stop.setOnCancelListener(() -> reply.cancel(false));
            tree.stop.throwIfCanceled();
            Messenger remote = service.get(5, TimeUnit.SECONDS);
            tree.stop.throwIfCanceled();
            remote.send(request);
            result = reply.get(15, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IOException("Page renderer unavailable or timed out.");
        } finally {
            tree.stop.setOnCancelListener(null);
            pending = null;
        }
        int count = result.getInt("pages");
        byte[] jpeg = result.getByteArray("jpeg");
        if (count > 0 && page > count) throw new IOException("Only " + count + " page(s).");
        if (jpeg == null || jpeg.length > PageService.MAX_JPEG)
            throw new IOException("Can't render this page. It may be locked, damaged or too large.");
        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inSampleSize = 4;
        Bitmap thumb = thumbnail ? BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, opt) : null;
        if (thumbnail && thumb == null) throw new IOException("Invalid preview.");
        String file = "doc-" + id + "-p" + page + ".jpg";
        boolean lost = result.getBoolean("lost");
        return new Page(label + " • page " + page + "/" + count + " • " + file
                + (lost ? " • some handwriting or notes may be missing" : ""), "",
                new String[]{Base64.encodeToString(jpeg, Base64.NO_WRAP), "image/jpeg", file}, thumb, lost);
    }

    /** An already deleted cache file, where the renderer puts the handwriting layer of one page. */
    private ParcelFileDescriptor scratch() {
        try {
            File file = File.createTempFile("page", null, app.getCacheDir());
            try { return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE); }
            finally { file.delete(); }
        } catch (IOException e) { return null; }
    }
}
