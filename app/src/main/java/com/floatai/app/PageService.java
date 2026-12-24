package com.floatai.app;

import android.app.Service;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

/** Isolated process with no storage or network permission. Receives only an already open read FD. */
public final class PageService extends Service {
    static final int MAX_JPEG = 300_000;
    private final HandlerThread worker = new HandlerThread("Page renderer");

    @Override public IBinder onBind(Intent intent) {
        if (!worker.isAlive()) worker.start();
        return new Messenger(new Handler(worker.getLooper(), request -> {
            Bundle input = request.getData();
            Message answer = Message.obtain();
            Bundle data = new Bundle();
            try (ParcelFileDescriptor fd = input.getParcelable("file");
                 ParcelFileDescriptor scratch = input.getParcelable("scratch")) {
                int page = input.getInt("page");
                if (input.getBoolean("pdf")) {
                    try (PdfRenderer reader = new PdfRenderer(fd)) {
                        data.putInt("pages", reader.getPageCount());
                        if (page > 0 && page <= reader.getPageCount()) {
                            try (PdfRenderer.Page p = reader.openPage(page - 1)) {
                                double factor = 1440.0 / Math.max(1, Math.max(p.getWidth(), p.getHeight()));
                                Bitmap b = Bitmap.createBitmap(Math.max(1, (int)(p.getWidth() * factor)),
                                        Math.max(1, (int)(p.getHeight() * factor)), Bitmap.Config.ARGB_8888);
                                try {
                                    b.eraseColor(Color.WHITE);
                                    p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                                    data.putBoolean("lost", !annotations(fd, scratch, page - 1, reader.getPageCount(), p, b));
                                    data.putByteArray("jpeg", jpeg(b));
                                } finally { b.recycle(); }
                            }
                        }
                    }
                } else {
                    data.putInt("pages", 1);
                    if (page == 1) data.putByteArray("jpeg", image(fd));
                }
            } catch (Exception | OutOfMemoryError ignored) {
                data.remove("jpeg");
            }
            answer.setData(data);
            try { request.replyTo.send(answer); } catch (android.os.RemoteException ignored) { }
            return true;
        })).getBinder();
    }

    /** PdfRenderer leaves out handwriting and highlights. Draw them on top. False if some are missing. */
    private static boolean annotations(ParcelFileDescriptor fd, ParcelFileDescriptor scratch, int index, int count,
                                       PdfRenderer.Page page, Bitmap picture) {
        try {
            long size = Os.fstat(fd.getFileDescriptor()).st_size;
            PdfInk.Overlay ink = PdfInk.overlay(new PdfInk.Source() {
                @Override public long size() { return size; }
                @Override public int read(long at, byte[] into, int length) throws IOException {
                    try { return Os.pread(fd.getFileDescriptor(), into, 0, length, at); }
                    catch (ErrnoException e) { throw new IOException(e); }
                }
            }, index, count);
            if (ink.pdf() == null) return ink.missing() == 0;
            // The renderer needs a real file. This one was deleted before it was passed here.
            for (int done = 0; done < ink.pdf().length; )
                done += Os.pwrite(scratch.getFileDescriptor(), ink.pdf(), done, ink.pdf().length - done, done);
            try (PdfRenderer reader = new PdfRenderer(scratch.dup()); PdfRenderer.Page over = reader.openPage(0)) {
                if (over.getWidth() != page.getWidth() || over.getHeight() != page.getHeight()) return false;
                over.render(picture, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            }
            return ink.missing() == 0;
        } catch (Exception | OutOfMemoryError | StackOverflowError e) {
            return false; // the printed page is still worth sending
        }
    }

    private static byte[] image(ParcelFileDescriptor fd) throws IOException {
        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inJustDecodeBounds = true;
        BitmapFactory.decodeFileDescriptor(fd.getFileDescriptor(), null, opt);
        int side = Math.max(opt.outWidth, opt.outHeight);
        if (opt.outWidth <= 0 || opt.outHeight <= 0 || side > 65536) throw new IOException();
        opt.inJustDecodeBounds = false;
        opt.inSampleSize = 1;
        while (side / opt.inSampleSize > 1800) opt.inSampleSize *= 2;
        Bitmap b = BitmapFactory.decodeFileDescriptor(fd.getFileDescriptor(), null, opt);
        if (b == null) throw new IOException();
        try { return jpeg(b); } finally { b.recycle(); }
    }

    private static byte[] jpeg(Bitmap bitmap) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int quality : new int[]{84, 65, 44, 25}) {
            bytes.reset();
            if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, bytes) && bytes.size() <= MAX_JPEG)
                return bytes.toByteArray();
        }
        throw new IOException();
    }

    @Override public void onDestroy() {
        worker.quitSafely();
        super.onDestroy();
    }
}
