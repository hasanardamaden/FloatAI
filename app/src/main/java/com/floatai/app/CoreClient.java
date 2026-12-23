package com.floatai.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.SharedMemory;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Screenshots from Capture Core (when it's installed): one screen-capture permission shared by
 * Float AI and Snap Note, so starting one doesn't stop the other's capture and "Start now?" is
 * asked once. Same protocol as Capture Core's CaptureService (and Snap Note's CoreClient).
 */
final class CoreClient {

    interface Callback {
        /** On the main thread: the picture, or null and why ("nocore": Capture Core missing or
         *  unreachable, "refused": "Start now?" was declined, anything else: failed). */
        void done(Bitmap bmp, String error);
    }

    static final String PKG = "com.capturecore.app";
    private static final int MSG_CAPTURE = 1, MSG_RESULT = 2, MSG_WAIT_READY = 3, MSG_READY = 4;

    private CoreClient() { }

    static boolean installed(Context c) {
        if (Build.VERSION.SDK_INT < 27) return false; // shared memory needs Android 8.1
        try {
            c.getPackageManager().getPackageInfo(PKG, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private interface WithService { void run(Messenger m); }

    private static final class Job {
        final Callback cb;
        long since, delay;
        boolean askedConsent, retried, decoding;
        Job(long since, long delay, Callback cb) { this.since = since; this.delay = delay; this.cb = cb; }
    }

    private static final Executor decoder = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Context app;
    private static Messenger service;
    private static boolean binding;
    private static final List<WithService> queue = new ArrayList<>();
    private static final Map<Integer, Job> jobs = new HashMap<>();
    private static int nextId = 1;

    private static final Messenger incoming = new Messenger(new Handler(Looper.getMainLooper(), m -> {
        onReply(m);
        return true;
    }));

    private static final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder b) {
            binding = false;
            service = b != null ? new Messenger(b) : null;
            flush();
        }
        @Override public void onServiceDisconnected(ComponentName n) { lost(); }
        @Override public void onBindingDied(ComponentName n) { lost(); }
        @Override public void onNullBinding(ComponentName n) { binding = false; flush(); }
    };

    /** Capture Core was closed (e.g. by BOOX): connect again and repeat what was waiting, once. */
    private static void lost() {
        service = null;
        binding = false;
        try { app.unbindService(conn); } catch (Throwable ignored) { }
        for (Integer id : new ArrayList<>(jobs.keySet())) {
            Job j = jobs.get(id);
            if (j == null || j.decoding) continue;
            if (j.retried) finish(id, null, "gone");
            else { j.retried = true; j.askedConsent = false; request(id); }
        }
    }

    private static void withService(WithService f) {
        if (service != null) { f.run(service); return; }
        queue.add(f);
        if (binding) return;
        binding = true;
        boolean ok;
        try {
            ok = app.bindService(new Intent().setComponent(new ComponentName(PKG, PKG + ".CaptureService")),
                    conn, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT);
        } catch (Throwable t) {
            ok = false;
        }
        if (!ok) {
            binding = false;
            try { app.unbindService(conn); } catch (Throwable ignored) { }
            flush();
        } else {
            main.postDelayed(() -> { if (binding) { binding = false; flush(); } }, 8000);
        }
    }

    private static void flush() {
        List<WithService> q = new ArrayList<>(queue);
        queue.clear();
        Messenger s = service;
        for (WithService f : q) f.run(s);
    }

    /**
     * A screenshot of the whole screen, to [cb] on the main thread.
     * since: uptime when your windows started to hide (only a newer frame is taken; 0 = any);
     * delayMs: wait this long first.
     */
    static void capture(Context c, long since, long delayMs, Callback cb) {
        app = c.getApplicationContext();
        int id = nextId++;
        jobs.put(id, new Job(since, delayMs, cb));
        main.postDelayed(() -> finish(id, null, "timeout"), 120_000);
        request(id);
    }

    private static void request(int id) {
        Job job = jobs.get(id);
        if (job == null) return;
        withService(m -> {
            if (jobs.get(id) != job) return;
            if (m == null) { finish(id, null, "nocore"); return; }
            Message msg = Message.obtain(null, MSG_CAPTURE, id, 0);
            Bundle b = new Bundle();
            b.putLong("since", job.since);
            b.putLong("delay", job.delay);
            msg.setData(b);
            msg.replyTo = incoming;
            try { m.send(msg); } catch (Throwable t) { lost(); }
        });
    }

    private static void onReply(Message m) {
        int id = m.arg1;
        Job job = jobs.get(id);
        Bundle d = m.getData();
        d.setClassLoader(SharedMemory.class.getClassLoader());
        if (m.what == MSG_RESULT && d.getBoolean("ok")) {
            SharedMemory mem = d.getParcelable("mem");
            if (job == null || job.decoding) {
                if (mem != null) mem.close();
                return;
            }
            if (mem == null) { finish(id, null, "failed"); return; }
            job.decoding = true;
            decoder.execute(() -> {
                Bitmap bmp = toBitmap(mem, d.getInt("w"), d.getInt("h"));
                main.post(() -> finish(id, bmp, bmp == null ? "failed" : null));
            });
            return;
        }
        if (job == null || job.decoding) return;
        if (m.what == MSG_RESULT) {
            String err = d.getString("error");
            if ("consent".equals(err)) {
                if (!job.askedConsent) askConsent(id); else finish(id, null, "refused");
            } else {
                finish(id, null, err != null ? err : "failed");
            }
        } else if (m.what == MSG_READY) {
            if (d.getBoolean("ok")) {
                // Capture just started: wait until the question has left the screen.
                // Keep the original cutoff. The first new frame can arrive before MSG_READY.
                job.delay = 700;
                request(id);
            } else {
                finish(id, null, "refused");
            }
        }
    }

    /** Capture is off: Capture Core asks "Start now?"; the screenshot follows once it's on. */
    private static void askConsent(int id) {
        Job job = jobs.get(id);
        if (job == null) return;
        job.askedConsent = true;
        try {
            app.startActivity(new Intent().setComponent(new ComponentName(PKG, PKG + ".ConsentActivity"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t) {
            finish(id, null, "nocore");
            return;
        }
        withService(m -> {
            if (jobs.get(id) != job) return;
            if (m == null) { finish(id, null, "nocore"); return; }
            Message msg = Message.obtain(null, MSG_WAIT_READY, id, 0);
            msg.replyTo = incoming;
            try { m.send(msg); } catch (Throwable t) { lost(); }
        });
    }

    /** Copy large BOOX frames off the UI thread. Always release the map and descriptor. */
    private static Bitmap toBitmap(SharedMemory mem, int w, int h) {
        try (mem) {
            if (w <= 0 || h <= 0 || (long) w * h > mem.getSize() / 4) return null;
            ByteBuffer buf = mem.mapReadOnly();
            try {
                Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                bmp.copyPixelsFromBuffer(buf);
                return bmp;
            } finally {
                SharedMemory.unmap(buf);
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static void finish(int id, Bitmap bmp, String err) {
        Job job = jobs.remove(id);
        if (job == null) return;
        try { job.cb.done(bmp, err); } catch (Throwable ignored) { }
    }
}
