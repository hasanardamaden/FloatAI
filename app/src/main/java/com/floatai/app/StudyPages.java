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

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** A single short-lived renderer connection, reused across one approved preview batch. */
final class StudyPages implements AutoCloseable, ServiceConnection {
    private final Context app;
    private final CompletableFuture<Messenger> service = new CompletableFuture<>();
    private boolean bound;
    private volatile CompletableFuture<Bundle> pending;
    private static final int BLOCK = 3000;

    record Page(String label, String text, String[] file, Bitmap thumbnail) {}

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

    Page read(StudyTree tree, StudyTree.Doc doc, int id, int page) throws IOException {
        return read(tree, doc, id, page, true);
    }

    Page read(StudyTree tree, StudyTree.Doc doc, int id, int page, boolean thumbnail) throws IOException {
        if (!FolderRules.supported(doc.name())) throw new IOException("No page preview for this type.");
        String ext = FolderRules.extension(doc.name()).toLowerCase(Locale.ROOT);
        String label = "ID " + id + " • " + doc.name();
        if (ext.equals(".txt") || ext.equals(".md") || ext.equals(".csv") || ext.equals(".log") || ext.equals(".tsv")) {
            try (InputStreamReader in = new InputStreamReader(
                    new ParcelFileDescriptor.AutoCloseInputStream(tree.open(doc)), StandardCharsets.UTF_8)) {
                if (page > 1000) throw new IOException("Text block limit reached.");
                long skip = (long)(page - 1) * BLOCK;
                while (skip > 0) {
                    tree.stop.throwIfCanceled();
                    long n = in.skip(skip);
                    if (n <= 0) throw new IOException("No such text block.");
                    skip -= n;
                }
                char[] chars = new char[BLOCK];
                int total = 0;
                while (total < BLOCK) {
                    int n = in.read(chars, total, BLOCK - total);
                    if (n <= 0) break;
                    total += n;
                }
                if (total == 0) throw new IOException("Empty text block.");
                String text = new String(chars, 0, total).replace('\0', ' ');
                return new Page(label + " • block " + page, text, null, null);
            }
        }
        Bundle result;
        try (ParcelFileDescriptor fd = tree.open(doc)) {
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
            input.putBoolean("pdf", ext.equals(".pdf"));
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
        return new Page(label + " • page " + page + "/" + count + " • " + file, "",
                new String[]{Base64.encodeToString(jpeg, Base64.NO_WRAP), "image/jpeg", file}, thumb);
    }
}
