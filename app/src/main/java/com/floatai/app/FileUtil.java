package com.floatai.app;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** Picking, copying and encoding files; shared by the floating window and the full-screen app. */
final class FileUtil {

    /** Files bigger than this aren't pasted (too heavy for the page); use Gemini's + → Upload instead. */
    static final long MAX_PASTE = 15L * 1024 * 1024;
    private static final long PENDING_MS = 5 * 60 * 1000;

    static final String[] DOC_TYPES = {
            "application/pdf", "text/*", "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-powerpoint",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/rtf", "application/epub+zip"};

    private static Uri pending;
    private static Site pendingSite;
    private static long pendingTime;

    static class Picked {
        final File file; final String mime; final String name;
        Picked(File f, String m, String n) { file = f; mime = m; name = n; }
    }

    private FileUtil() { }

    // ---------------------------------------------------------------- "last file" for Gemini's upload button

    static void setPending(Context c, File f, Site site) {
        pendingSite = site;
        pending = FilesProvider.uriFor(c, f);
        pendingTime = SystemClock.elapsedRealtime();
    }

    /** The last screenshot/file, if it's recent; used once. */
    static Uri takePending(Site site) {
        if (site != pendingSite || pending == null || SystemClock.elapsedRealtime() - pendingTime > PENDING_MS) return null;
        Uri u = pending;
        pending = null;
        return u;
    }

    static void clearScreenshot(Site site) {
        if (pendingSite == site && pending != null && "screenshot.jpg".equals(pending.getLastPathSegment())) {
            pending = null;
        }
    }

    // ---------------------------------------------------------------- picker intents

    /** Photo pickers in order of preference: system photo picker, gallery app, generic picker. */
    static Intent[] photoIntents() {
        Intent pickImages = null;
        if (Build.VERSION.SDK_INT >= 33) {
            pickImages = new Intent(MediaStore.ACTION_PICK_IMAGES);
            try {
                pickImages.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, Math.min(20, MediaStore.getPickImagesMaxLimit()));
            } catch (Exception ignored) { }
        }
        Intent any = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
        any.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        Intent gallery = new Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
        gallery.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        return pickImages != null ? new Intent[]{pickImages, any, gallery} : new Intent[]{any, gallery};
    }

    static Intent[] docIntents() {
        Intent open = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        open.putExtra(Intent.EXTRA_MIME_TYPES, DOC_TYPES);
        open.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        Intent any = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        any.putExtra(Intent.EXTRA_MIME_TYPES, DOC_TYPES);
        any.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        return new Intent[]{open, any};
    }

    /** For Gemini's own upload button: photos and documents. */
    static Intent[] anyFileIntents() {
        String[] types = new String[DOC_TYPES.length + 1];
        types[0] = "image/*";
        System.arraycopy(DOC_TYPES, 0, types, 1, DOC_TYPES.length);
        Intent open = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        open.putExtra(Intent.EXTRA_MIME_TYPES, types);
        open.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        Intent any = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        any.putExtra(Intent.EXTRA_MIME_TYPES, types);
        any.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        return new Intent[]{open, any};
    }

    /** Starts the first picker that exists. */
    static boolean startFirst(Activity a, Intent[] intents, int req) {
        for (Intent i : intents) {
            try {
                a.startActivityForResult(i, req);
                return true;
            } catch (ActivityNotFoundException | SecurityException ignored) { }
        }
        return false;
    }

    /** All URIs returned by a picker (one or several). */
    static List<Uri> resultUris(Intent data) {
        List<Uri> out = new ArrayList<>();
        if (data == null) return out;
        if (data.getClipData() != null) {
            for (int k = 0; k < data.getClipData().getItemCount(); k++) {
                Uri u = data.getClipData().getItemAt(k).getUri();
                if (u != null) out.add(u);
            }
        }
        if (out.isEmpty() && data.getData() != null) out.add(data.getData());
        return out;
    }

    // ---------------------------------------------------------------- copy / encode

    /** Give each job its own files. A second share must not replace a file still in use. */
    static List<Picked> copyAll(Context c, List<Uri> uris) {
        final long cutoff = System.currentTimeMillis() - 30 * 60 * 1000L;
        File[] old = shareDir(c).listFiles(f -> f.getName().startsWith("picked_") && f.lastModified() < cutoff);
        if (old != null) for (File f : old) f.delete();
        List<Picked> out = new ArrayList<>();
        for (int i = 0; i < uris.size(); i++) {
            try { out.add(copy(c, uris.get(i), i)); } catch (Exception ignored) { }
        }
        return out;
    }

    static File shareDir(Context c) {
        File d = new File(c.getCacheDir(), "share");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** Copies a picked file into the app (photos are shrunk to 2400 px JPEG). Call off the main thread. */
    static Picked copy(Context c, Uri uri, int index) throws Exception {
        String mime = c.getContentResolver().getType(uri);
        String name = displayName(c, uri);
        if (mime == null && name != null && name.lastIndexOf('.') >= 0) {
            mime = android.webkit.MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(name.substring(name.lastIndexOf('.') + 1).toLowerCase());
        }
        if (mime == null) mime = "application/octet-stream";
        File dir = shareDir(c);
        String prefix = "picked_" + java.util.UUID.randomUUID() + "_" + index + "_";

        if (mime.startsWith("image/")) {
            String shown = "photo" + (index + 1) + ".jpg";
            File out = new File(dir, prefix + shown);
            byte[] jpg = shrinkImage(c, uri);
            try (FileOutputStream fos = new FileOutputStream(out)) { fos.write(jpg); }
            return new Picked(out, "image/jpeg", shown);
        }
        if (name == null || name.isEmpty()) name = "document";
        String safe = name.replaceAll("[^\\p{L}\\p{N}._ -]", "_");
        File out = new File(dir, prefix + safe);
        try (InputStream in = c.getContentResolver().openInputStream(uri);
             FileOutputStream fos = new FileOutputStream(out)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
        }
        return new Picked(out, mime, name);
    }

    static String displayName(Context c, Uri uri) {
        try (Cursor cur = c.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) return cur.getString(0);
        } catch (Exception ignored) { }
        String last = uri.getLastPathSegment();
        return last != null ? last : null;
    }

    private static byte[] shrinkImage(Context c, Uri uri) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = c.getContentResolver().openInputStream(uri)) { BitmapFactory.decodeStream(in, null, o); }
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= 2400) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        Bitmap bmp;
        try (InputStream in = c.getContentResolver().openInputStream(uri)) { bmp = BitmapFactory.decodeStream(in, null, o2); }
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

    /** Base64 of a file, or null if it's too big to paste. */
    static String readBase64(File f) {
        if (f == null || f.length() <= 0 || f.length() > MAX_PASTE) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] bytes = new byte[(int) f.length()];
            int off = 0, n;
            while (off < bytes.length && (n = in.read(bytes, off, bytes.length - off)) > 0) off += n;
            return off == bytes.length ? Base64.encodeToString(bytes, Base64.NO_WRAP) : null;
        } catch (Exception e) {
            return null;
        }
    }
}
