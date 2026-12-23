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
            try (ParcelFileDescriptor fd = input.getParcelable("file")) {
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
