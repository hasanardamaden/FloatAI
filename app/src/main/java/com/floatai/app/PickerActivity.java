package com.floatai.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/** Invisible helper: lets the user pick a photo/file, copies it into the app, hands it to the window. */
public class PickerActivity extends Activity {

    static final String EXTRA_FOR_CHOOSER = "for_chooser";
    private static final int REQ = 41;
    private boolean forChooser;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        forChooser = getIntent().getBooleanExtra(EXTRA_FOR_CHOOSER, false);
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        if (forChooser) {
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "application/pdf", "text/*"});
        } else {
            i.setType("image/*");
        }
        try {
            startActivityForResult(Intent.createChooser(i, forChooser ? "Choose a file" : "Choose a photo"), REQ);
        } catch (Exception e) {
            deliver(null, null);
        }
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != REQ) return;
        Uri uri = (result == RESULT_OK && data != null) ? data.getData() : null;
        if (uri == null) { deliver(null, null); return; }
        String mime = getContentResolver().getType(uri);
        if (mime == null) mime = "image/jpeg";
        final String m = mime;
        new Thread(() -> {
            File out = null;
            String outMime = m;
            try {
                if (m.startsWith("image/")) {
                    out = new File(getCacheDir(), "picked.jpg");
                    byte[] jpg = shrink(uri);
                    try (FileOutputStream fos = new FileOutputStream(out)) { fos.write(jpg); }
                    outMime = "image/jpeg";
                } else {
                    String ext = m.equals("application/pdf") ? "pdf" : "txt";
                    out = new File(getCacheDir(), "picked." + ext);
                    try (InputStream in = getContentResolver().openInputStream(uri);
                         FileOutputStream fos = new FileOutputStream(out)) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                    }
                }
            } catch (Exception e) {
                out = null;
            }
            final File f = out;
            final String fm = outMime;
            new Handler(Looper.getMainLooper()).post(() -> deliver(f, fm));
        }).start();
    }

    /** Big camera photos are scaled to 2400 px so pasting stays fast. */
    private byte[] shrink(Uri uri) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(uri)) { BitmapFactory.decodeStream(in, null, o); }
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= 2400) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        Bitmap bmp;
        try (InputStream in = getContentResolver().openInputStream(uri)) { bmp = BitmapFactory.decodeStream(in, null, o2); }
        if (bmp == null) throw new IllegalStateException("not an image");
        float scale = Math.min(1f, 2400f / Math.max(bmp.getWidth(), bmp.getHeight()));
        if (scale < 1f) {
            Bitmap s = Bitmap.createScaledBitmap(bmp, Math.round(bmp.getWidth() * scale),
                    Math.round(bmp.getHeight() * scale), true);
            bmp.recycle();
            bmp = s;
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, 88, bos);
        bmp.recycle();
        return bos.toByteArray();
    }

    private void deliver(File f, String mime) {
        OverlayService s = OverlayService.instance;
        if (s != null) s.onPicked(f, mime, forChooser);
        finish();
        overridePendingTransition(0, 0);
    }
}
