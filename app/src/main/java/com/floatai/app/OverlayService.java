package com.floatai.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.util.List;

/**
 * Floating window + bubble, and the screen capture used by both the floating window
 * and the full-screen / split-screen app.
 */
public class OverlayService extends Service {

    static final String ACTION_RUN = "run";
    static final String ACTION_STOP = "stop";
    static final String EXTRA_ACT = "act";
    static final String EXTRA_URL = "url";
    static final String EXTRA_SITE = "site";
    static final String EXTRA_OWN_CAPTURE = "own_capture";
    static final String EXTRA_PROMPT = "prompt";
    static final String EXTRA_CODE = "code";
    static final String EXTRA_DATA = "data";
    /** Where a screenshot goes: the floating window (default) or the full-screen app. */
    static final String EXTRA_TO_SCREEN = "to_screen";
    /** Screen area to leave out of a screenshot (the app's own half in split view): int[l,t,r,b]. */
    static final String EXTRA_EXCLUDE = "exclude";
    /** Full-screen app stepped aside for the screenshot; bring it back afterwards. */
    static final String EXTRA_RETURN = "return";
    static final String ACT_SHOW = "show", ACT_TOGGLE = "toggle", ACT_SHOT = "shot", ACT_CROP = "crop";
    /** Pictures shared to Float AI (see ShareActivity). */
    static final String ACT_SHARE = "share";
    static final String EXTRA_FILES = "files", EXTRA_MIMES = "mimes", EXTRA_NAMES = "names", EXTRA_QUICK = "quick";

    private static final String CHANNEL = "floatai";
    private static final int NOTIF_ID = 1;
    private static final int BIG = 0, MEDIUM = 1, SMALL = 2;

    static OverlayService instance;

    private WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Context ui;

    // windows (created only when the floating window is used)
    private TextView bubble;
    private WindowManager.LayoutParams bubbleLp;
    private TouchLayout panel;
    private WindowManager.LayoutParams panelLp;
    private LinearLayout toolbarRow;
    /** The AI page shown now. Each provider has its own page, created when first
     *  needed and kept open when you switch, so an answer keeps coming in the other one. */
    private WebView web;
    private FolderTools folders;
    private Site site;
    private final java.util.Map<String, WebView> webs = new java.util.HashMap<>();
    private TextView popup;
    /** Which AI the note next to the bubble is about (tapping it opens that one). */
    private Site popupSite;
    /** The note says the AI is still working (not that the answer is ready). */
    private boolean popupWorking;
    /** You tapped the "working" note away: no more of them until the answer is ready. */
    private boolean progressDismissed;
    /** When the window was last closed, and which AI it was showing. */
    private long hiddenAt;
    private Site hiddenSite;
    private View cropWindow;
    private boolean panelShown = false;
    private boolean panelFocusable = false;
    private int sizeStep = BIG;

    // screen capture
    private MediaProjection projection;
    private VirtualDisplay vdisplay;
    private ImageReader reader;
    private HandlerThread captureThread;
    private final Object imgLock = new Object();
    private Image latestImage;
    private boolean capturing = false;

    private ValueCallback<Uri[]> chooserCb;

    /**
     * Quick (background) sharing: while pictures are pasted and sent, the window is "shown" fully
     * transparent and untouchable, so the AI page runs at full speed but nobody sees it.
     * Ends when the page reports back (or after 90 s); then it's hidden as usual.
     */
    private boolean ghost = false;

    /**
     * A share waiting for its AI page. A freshly started window's page loads in steps (and may pass
     * through Google's sign-in check), so the script is sent again on every page load and every
     * 3 s until it reports back; it runs only once per page.
     */
    private String shareJs;
    private boolean preparingShare;
    /** The AI the current share goes to (Settings → "Shared pictures go to"). */
    private Site shareSite;
    /** Sites whose page has finished loading at least once (before that, scripts wait for it). */
    private final java.util.Set<String> pageDone = new java.util.HashSet<>();
    private final Runnable shareRetry = new Runnable() {
        @Override public void run() {
            if (shareJs == null) return;
            WebView w = shareSite != null ? webs.get(shareSite.key) : null;
            // Only send file bytes to the chosen origin. A navigation during sign-in can
            // deliver a page-finished callback for an older page.
            if (w == null || Site.forUrl(w.getUrl()) != shareSite) return;
            if (shareSite.isChatGpt()) {
                w.evaluateJavascript(shareJs, null);
                // Do not inject a second copy after navigation. Release the large image
                // payload while shareSite tracks this job until acknowledgement.
                shareJs = null;
            } else {
                w.evaluateJavascript(shareJs, null);
                main.postDelayed(this, 3000);
            }
        }
    };
    private final Runnable shareTimeout = () -> {
        if (shareSite == null) return;
        Site target = shareSite;
        stopShare();
        endGhost();
        quickShown = false;
        quickJob = false;
        showPanel();
        applyPageVisibility();
        toast(name(target) + " hasn't confirmed sending. Check the window before trying again.");
    };

    /**
     * Sites whose page has loaded while the window was on screen at least once. Until then, a
     * quick share shows the window: a page that starts loading hidden may never get ready.
     */
    private final java.util.Set<String> ready = new java.util.HashSet<>();
    /** The current share is a quick (background) one. */
    private boolean quickJob = false;
    /** The window was shown only for a quick share; hide it again once the question is sent. */
    private boolean quickShown = false;
    /** A background share that takes too long: show the window until it's sent. */
    private final Runnable ghostFallback = () -> {
        if (!ghost || shareJs == null) return;
        showQuickWindow();
        toast(name(shareSite) + " is slow: showing it until your question is sent.");
    };

    // photo grid inside the window; system pickers hide the window while open
    private FrameLayout content;
    private PhotoGrid photoGrid;
    private DocBrowser docBrowser;
    private boolean returnAfterPicker = false;

    /** Where the window was dragged, per size. Only for this session: every start uses the default spots. */
    private final int[][] sessionPos = {{-1, -1}, {-1, -1}, {-1, -1}};

    /** One screenshot request. */
    private static class Job {
        boolean crop;
        int prompt = -1;
        boolean toScreen;
        int[] exclude;
        boolean ret;
        boolean wasPanel;
        Site target;
    }

    @Override public IBinder onBind(Intent i) { return null; }

    // ---------------------------------------------------------------- Snap Note's fast pen

    /**
     * Snap Note's fast pen (Onyx) takes the pen over its whole note area, even where our windows
     * are on top: a pen tap on the bubble never arrives. So we tell Snap Note where the bubble and
     * the answer note are (it leaves those spots to us) and when the window or crop screen is open
     * (it pauses the pen). Snap Note asks with ACTION_WINDOWS_REQUEST when its note opens.
     */
    static final String ACTION_WINDOWS = "com.floatai.app.action.WINDOWS";
    static final String ACTION_WINDOWS_REQUEST = "com.floatai.app.action.WINDOWS_REQUEST";
    private static final String SNAP_NOTE = "com.snapnote.boox";
    private String sentWindows;
    private final Runnable sendWindows = () -> publishWindows(false);
    private final android.content.BroadcastReceiver windowsAsked = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { publishWindows(true); }
    };

    /** Our windows moved, opened or closed: tell Snap Note shortly (after the layout settles). */
    private void windowsChanged() {
        main.removeCallbacks(sendWindows);
        main.postDelayed(sendWindows, 150);
    }

    private void publishWindows(boolean always) {
        List<Integer> r = new java.util.ArrayList<>();
        addRect(r, bubble);
        addRect(r, popup);
        boolean covering = cropWindow != null
                || (panelShown && !ghost && panel != null && panel.getVisibility() == View.VISIBLE);
        int[] a = new int[r.size()];
        for (int k = 0; k < a.length; k++) a[k] = r.get(k);
        String state = java.util.Arrays.toString(a) + covering;
        if (!always && state.equals(sentWindows)) return;
        sentWindows = state;
        try {
            sendBroadcast(new Intent(ACTION_WINDOWS).setPackage(SNAP_NOTE)
                    .putExtra("rects", a).putExtra("covering", covering));
        } catch (Exception ignored) { }
    }

    private static void addRect(List<Integer> out, View v) {
        if (v == null || v.getVisibility() != View.VISIBLE || !v.isAttachedToWindow() || v.getWidth() <= 0) return;
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        out.add(loc[0]); out.add(loc[1]); out.add(loc[0] + v.getWidth()); out.add(loc[1] + v.getHeight());
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        ui = new ContextThemeWrapper(this, android.R.style.Theme_Material_Light_NoActionBar);
        android.content.IntentFilter f = new android.content.IntentFilter(ACTION_WINDOWS_REQUEST);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(windowsAsked, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(windowsAsked, f);
    }

    boolean hasCapture() { return vdisplay != null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!ACTION_RUN.equals(action)) {
            if (bubble == null && projection == null) stopSelf();
            return START_NOT_STICKY;
        }
        Intent data = intent.getParcelableExtra(EXTRA_DATA);
        int code = intent.getIntExtra(EXTRA_CODE, 0);
        goForeground(data != null || projection != null);
        if (data != null && projection == null) {
            try {
                setupCapture(code, data);
            } catch (Exception e) {
                toast("Screen capture unavailable: " + e.getMessage());
            }
        }

        String act = intent.getStringExtra(EXTRA_ACT);
        if (ACT_SHOT.equals(act) || ACT_CROP.equals(act)) {
            Job j = new Job();
            j.crop = ACT_CROP.equals(act);
            j.prompt = intent.getIntExtra(EXTRA_PROMPT, -1);
            j.toScreen = intent.getBooleanExtra(EXTRA_TO_SCREEN, false);
            j.exclude = intent.getIntArrayExtra(EXTRA_EXCLUDE);
            j.ret = intent.getBooleanExtra(EXTRA_RETURN, false);
            if (!j.toScreen) ensureWindows();
            String requested = intent.getStringExtra(EXTRA_SITE);
            j.target = requested == null ? site : Site.get(requested);
            capture(j);
        } else if (ACT_SHARE.equals(act)) {
            if (preparingShare || shareSite != null) {
                toast("Still attaching the previous note. Try this one again in a moment.");
                return START_NOT_STICKY;
            }
            main.removeCallbacks(hideQuick);
            ensureWindows();
            boolean quick = intent.getBooleanExtra(EXTRA_QUICK, false);
            if (quick && Prefs.sharePrompt(this) == null) {
                quick = false;
                toast("To ask in the background, choose a prompt in Float AI Settings → Pictures shared to Float AI.");
            }
            quickJob = quick;
            quickShown = false;
            // Shared pictures go to the AI chosen in Settings; its page comes to the front.
            String recipient = intent.getStringExtra(EXTRA_SITE);
            Site target = Site.get(recipient != null ? recipient : Prefs.shareAi(this));
            switchTo(target, null);
            if (quick && !panelShown) {
                if (ready.contains(target.key) && target.worksHidden) {
                    // The page is loaded (and works hidden): work invisibly.
                    startGhost();
                    if (bubble != null) bubble.setText("…");
                    main.postDelayed(ghostFallback, 20_000);
                } else {
                    // Fresh start, or Claude (it sends only while on screen): show the page while
                    // it attaches and sends, hide it once the question is sent.
                    showQuickWindow();
                    toast((ready.contains(target.key) ? "Sending to " : "Starting ") + target.name
                            + "… the window closes by itself once your question is sent.");
                }
            } else {
                showPanel();
            }
            shareFiles(intent.getStringArrayListExtra(EXTRA_FILES),
                    intent.getStringArrayListExtra(EXTRA_MIMES), intent.getStringArrayListExtra(EXTRA_NAMES), quick, target);
        } else if (ACT_TOGGLE.equals(act)) {
            ensureWindows();
            if (panelShown) hidePanel(); else showPanel();
        } else {
            ensureWindows();
            String url = intent.getStringExtra(EXTRA_URL);
            Site s = Site.forUrl(url);
            if (s != null) switchTo(s, url);
            showPanel();
            if (url != null && s == site && !url.equals(web.getUrl())) web.loadUrl(url);
        }
        return START_NOT_STICKY;
    }

    // ---------------------------------------------------------------- foreground

    private void goForeground(boolean withCapture) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Float AI", NotificationManager.IMPORTANCE_LOW));
        Intent stop = new Intent(this, OverlayService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE);
        Intent open = new Intent(this, SettingsActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(this, 2, open, PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_tile_gemini)
                .setContentTitle("Float AI is running")
                .setContentText("Tap for settings")
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(null, "Stop", stopPi).build())
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
            if (withCapture) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
            startForeground(NOTIF_ID, n, type);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    // ---------------------------------------------------------------- capture

    private void setupCapture(int code, Intent data) {
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(code, data);
        if (projection == null) throw new IllegalStateException("no projection");

        captureThread = new HandlerThread("capture");
        captureThread.start();
        Handler capHandler = new Handler(captureThread.getLooper());

        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(() -> releaseCapture()); }
        }, main);

        DisplayMetrics dm = getResources().getDisplayMetrics();
        Point size = new Point();
        wm.getDefaultDisplay().getRealSize(size);

        reader = ImageReader.newInstance(size.x, size.y, PixelFormat.RGBA_8888, 3);
        reader.setOnImageAvailableListener(r -> {
            Image img;
            try { img = r.acquireLatestImage(); } catch (Exception e) { return; }
            if (img == null) return;
            synchronized (imgLock) {
                if (latestImage != null) latestImage.close();
                latestImage = img;
            }
        }, capHandler);

        vdisplay = projection.createVirtualDisplay("floatai", size.x, size.y, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, null);
    }

    private void releaseCapture() {
        if (vdisplay != null) { vdisplay.release(); vdisplay = null; }
        synchronized (imgLock) {
            if (latestImage != null) { latestImage.close(); latestImage = null; }
        }
        if (reader != null) { reader.close(); reader = null; }
        if (captureThread != null) { captureThread.quitSafely(); captureThread = null; }
        if (projection != null) {
            MediaProjection p = projection;
            projection = null;
            try { p.stop(); } catch (Exception ignored) { }
        }
    }

    /** Asks for screen-sharing permission (once per session) through the invisible LaunchActivity. */
    private void requestCapture(Job j, boolean own) {
        Intent i = new Intent(this, LaunchActivity.class);
        i.putExtra(EXTRA_ACT, j.crop ? ACT_CROP : ACT_SHOT);
        i.putExtra(EXTRA_PROMPT, j.prompt);
        if (j.target != null) i.putExtra(EXTRA_SITE, j.target.key);
        i.putExtra(EXTRA_OWN_CAPTURE, own);
        i.putExtra(EXTRA_TO_SCREEN, j.toScreen);
        i.putExtra(EXTRA_EXCLUDE, j.exclude);
        i.putExtra(EXTRA_RETURN, j.ret);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
    }

    /** Hide our own windows, wait for the e-ink screen to redraw, grab the frame. */
    private void capture(Job j) {
        if (capturing) return;
        if (j.target == null) j.target = site != null ? site : Site.get(Prefs.ai(this));
        // Capture Core holds the one screen capture for Float AI and Snap Note: no "Start now?" each time.
        boolean core = vdisplay == null && CoreClient.installed(this);
        if (vdisplay == null && !core) { requestCapture(j, false); return; }
        capturing = true;
        long since = SystemClock.uptimeMillis();
        boolean hid = false;
        j.wasPanel = panelShown;
        hidePopup();
        if (panelShown) {
            setPanelFocusable(false);
            panel.setVisibility(View.INVISIBLE);
            hid = true;
        }
        if (bubble != null && bubble.getVisibility() == View.VISIBLE) {
            bubble.setVisibility(View.INVISIBLE);
            hid = true;
            windowsChanged();
        }
        // If something on screen changes (we hid a window, or the app stepped aside),
        // wait for a fresh frame; otherwise the latest frame is already the current screen.
        boolean expectChange = hid || j.ret;
        if (core) {
            CoreClient.capture(this, expectChange ? since : 0, expectChange ? 700 : 100, (bmp, err) -> {
                if (instance != this) return;
                if (bmp != null) { handleFrame(j, bmp); return; }
                if (bubble != null) bubble.setVisibility(View.VISIBLE);
                windowsChanged();
                capturing = false;
                restorePanel(j);
                if ("nocore".equals(err)) {
                    requestCapture(j, true); // Capture Core can't be reached: ask for our own capture
                    return;
                }
                if (j.ret) bringAppBack();
                toast("refused".equals(err) ? "Screen capture wasn't allowed." : "Couldn't capture the screen. Try again.");
            });
            return;
        }
        if (expectChange) {
            synchronized (imgLock) {
                if (latestImage != null) { latestImage.close(); latestImage = null; }
            }
        }
        main.postDelayed(() -> grabFrame(j, 0), expectChange ? 900 : 200);
    }

    private void grabFrame(Job j, int attempt) {
        Bitmap bmp = null;
        synchronized (imgLock) {
            if (latestImage != null) {
                try { bmp = imageToBitmap(latestImage); } catch (Exception ignored) { }
            }
        }
        if (bmp == null && attempt < 8) {
            main.postDelayed(() -> grabFrame(j, attempt + 1), 250);
            return;
        }
        handleFrame(j, bmp);
    }

    /** The screenshot (null: failed): crop screen, or straight to the AI. */
    private void handleFrame(Job j, Bitmap bmp) {
        if (bubble != null) bubble.setVisibility(View.VISIBLE);
        windowsChanged();
        if (bmp == null) {
            capturing = false;
            restorePanel(j);
            if (j.ret) bringAppBack();
            toast("Couldn't capture the screen. Try again.");
            return;
        }
        if (j.crop) {
            showCrop(bmp, j);
        } else {
            restorePanel(j);
            if (j.exclude != null) bmp = leaveOut(bmp, j.exclude);
            process(bmp, j);
        }
    }

    private void restorePanel(Job j) {
        if (j.wasPanel && panel != null) panel.setVisibility(View.VISIBLE);
        windowsChanged();
    }

    /** Keeps the biggest part of the screen outside the given rectangle (split view: the other app). */
    private static Bitmap leaveOut(Bitmap bmp, int[] ex) {
        int W = bmp.getWidth(), H = bmp.getHeight();
        Rect[] parts = {
                new Rect(0, 0, W, Math.max(0, Math.min(H, ex[1]))),          // above
                new Rect(0, Math.max(0, Math.min(H, ex[3])), W, H),          // below
                new Rect(0, 0, Math.max(0, Math.min(W, ex[0])), H),          // left
                new Rect(Math.max(0, Math.min(W, ex[2])), 0, W, H)};         // right
        Rect best = null;
        for (Rect r : parts) {
            if (r.width() < 50 || r.height() < 50) continue;
            if (best == null || (long) r.width() * r.height() > (long) best.width() * best.height()) best = r;
        }
        if (best == null) return bmp;
        Bitmap out = Bitmap.createBitmap(bmp, best.left, best.top, best.width(), best.height());
        bmp.recycle();
        return out;
    }

    /** Encodes, then pastes into the AI page (with the prompt, if a prompt button was used). */
    private void process(Bitmap bmp, Job j) {
        new Thread(() -> {
            String b64 = null;
            File f = new File(FileUtil.shareDir(this), "screenshot.jpg");
            try {
                byte[] jpg = encodeJpeg(bmp);
                try (FileOutputStream fos = new FileOutputStream(f)) { fos.write(jpg); }
                b64 = Base64.encodeToString(jpg, Base64.NO_WRAP);
            } catch (Exception ignored) { }
            final String data = b64;
            main.post(() -> {
                capturing = false;
                if (data == null) { toast("Couldn't save the screenshot."); if (j.ret) bringAppBack(); return; }
                FileUtil.setPending(this, f, j.target);
                Prefs.Prompt p = promptAt(j.prompt);
                deliver(j, data, "image/jpeg", "screenshot.jpg",
                        p != null ? p.text : null, p != null && p.autoSend);
            });
        }).start();
    }

    /** Sends to the full-screen app or the floating window. */
    private void deliver(Job j, String b64, String mime, String name, String text, boolean send) {
        if (j.toScreen) {
            if (j.ret) bringAppBack();
            main.postDelayed(() -> {
                MainActivity a = MainActivity.current;
                if (a != null) a.composeFor(j.target, b64, mime, name, text, send);
                else { ensureWindows(); switchTo(j.target, null); showPanel(); compose(b64, mime, name, text, send); }
            }, j.ret ? 700 : 0);
        } else {
            ensureWindows();
            switchTo(j.target, null);
            showPanel();
            compose(b64, mime, name, text, send);
        }
    }

    private void bringAppBack() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        startActivity(i);
    }

    private Bitmap imageToBitmap(Image img) {
        Image.Plane plane = img.getPlanes()[0];
        ByteBuffer buf = plane.getBuffer();
        int pixelStride = plane.getPixelStride();
        int rowStride = plane.getRowStride();
        int w = img.getWidth(), h = img.getHeight();
        int rowPadding = rowStride - pixelStride * w;
        Bitmap padded = Bitmap.createBitmap(w + rowPadding / pixelStride, h, Bitmap.Config.ARGB_8888);
        buf.rewind();
        padded.copyPixelsFromBuffer(buf);
        if (padded.getWidth() == w) return padded;
        Bitmap cropped = Bitmap.createBitmap(padded, 0, 0, w, h);
        padded.recycle();
        return cropped;
    }

    private byte[] encodeJpeg(Bitmap bmp) {
        int maxSide = 2000;
        int w = bmp.getWidth(), h = bmp.getHeight();
        float scale = Math.min(1f, (float) maxSide / Math.max(w, h));
        Bitmap out = bmp;
        if (scale < 1f) {
            out = Bitmap.createScaledBitmap(bmp, Math.round(w * scale), Math.round(h * scale), true);
            bmp.recycle();
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        out.compress(Bitmap.CompressFormat.JPEG, 88, bos);
        out.recycle();
        return bos.toByteArray();
    }

    // ---------------------------------------------------------------- crop

    private void showCrop(Bitmap bmp, Job j) {
        FrameLayout root = new FrameLayout(ui);
        CropView cv = new CropView(ui, bmp);
        root.addView(cv, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout bar = new LinearLayout(ui);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(dp(8), dp(8), dp(8), dp(8));
        bar.setBackground(box(Color.WHITE, 3, 12));
        View cancel = Toolbar.button(ui, IconDrawable.CLOSE, "Cancel", false);
        View whole = Toolbar.button(ui, IconDrawable.FULL, "Whole screen", false);
        View send = Toolbar.button(ui, "check", "Send", true);
        bar.addView(cancel);
        bar.addView(whole);
        bar.addView(send);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        blp.bottomMargin = dp(40);
        root.addView(bar, blp);

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_FULLSCREEN,
                PixelFormat.OPAQUE);
        cropWindow = root;
        wm.addView(root, lp);
        windowsChanged();

        cancel.setOnClickListener(v -> {
            closeCrop();
            bmp.recycle();
            capturing = false;
            restorePanel(j);
            if (j.ret) bringAppBack();
        });
        whole.setOnClickListener(v -> {
            closeCrop();
            restorePanel(j);
            process(j.exclude != null ? leaveOut(bmp, j.exclude) : bmp, j);
        });
        send.setOnClickListener(v -> {
            Bitmap part = cv.cropped();
            if (part == null) { toast("Drag a box over the part you want first."); return; }
            closeCrop();
            bmp.recycle();
            restorePanel(j);
            process(part, j);
        });
    }

    private void closeCrop() {
        if (cropWindow != null) {
            try { wm.removeView(cropWindow); } catch (Exception ignored) { }
            cropWindow = null;
            windowsChanged();
        }
    }

    // ---------------------------------------------------------------- talking to the page

    private void compose(String b64, String mime, String name, String text, boolean send) {
        if (web == null) return;
        if (Site.forUrl(web.getUrl()) != site) {
            toast("Open " + site.name + " and finish signing in before attaching.");
            return;
        }
        startSending();
        web.evaluateJavascript(WebSetup.composeJs(site, b64, mime, name, text, send), null);
    }

    // ---------------------------------------------------------------- pages that are sending

    /**
     * A page that's pasting pictures or sending a prompt stays "on screen" until it's done: closing
     * the window then leaves it running invisibly (see hidePanel), and if you switch to the other AI
     * it keeps running behind it. A fully hidden page stops updating, and Claude never pressed Send.
     */
    private Site composeSite;
    private final Runnable composeTimeout = () -> { composeSite = null; pagesSettled(); };
    /** When Send was last pressed: the page keeps running a few seconds more, to finish sending. */
    private long sentAt = -10_000;
    private final Runnable settle = this::pagesSettled;

    private boolean justSent() { return SystemClock.uptimeMillis() - sentAt < 3000; }

    private void startSending() {
        composeSite = site;
        main.removeCallbacks(composeTimeout);
        main.postDelayed(composeTimeout, 120_000);
    }

    private boolean sending(Site s) {
        return s != null && (shareSite == s || composeSite == s);
    }

    private boolean sendingAny() {
        for (Site s : Site.ALL) if (sending(s)) return true;
        return false;
    }

    /** A send finished or gave up: pages nobody looks at can be hidden again (3 s after Send). */
    private void pagesSettled() {
        applyPageVisibility();
        if (!ghost || sendingAny()) return;
        long wait = sentAt + 3000 - SystemClock.uptimeMillis();
        main.removeCallbacks(settle);
        if (wait > 0) main.postDelayed(settle, wait);
        else endGhost();
    }

    /** The page you're looking at is shown on top; another one that's still sending runs behind it. */
    private void applyPageVisibility() {
        boolean grid = gridShown();
        boolean behind = false;
        for (java.util.Map.Entry<String, WebView> e : webs.entrySet()) {
            WebView o = e.getValue();
            boolean show = o == web ? !grid : sending(Site.get(e.getKey()));
            if (show && o != web) behind = true;
            o.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
        }
        if (behind && web != null) web.bringToFront();
    }

    private Prefs.Prompt promptAt(int i) {
        List<Prefs.Prompt> ps = Prefs.prompts(this);
        return (i >= 0 && i < ps.size()) ? ps.get(i) : null;
    }

    private void runPrompt(int i) {
        Prefs.Prompt p = promptAt(i);
        if (p == null) return;
        if (p.attach == Prefs.ATTACH_NONE) { compose(null, null, null, p.text, p.autoSend); return; }
        Job j = new Job();
        j.crop = p.attach == Prefs.ATTACH_CROP;
        j.prompt = i;
        capture(j);
    }

    private void shot(boolean crop) {
        Job j = new Job();
        j.crop = crop;
        capture(j);
    }

    /** Opens a system screen (file picker / permission question) with the floating window out of the way. */
    private void openSystemPicker(String kind) {
        returnAfterPicker = returnAfterPicker || panelShown;
        hidePanel();
        Intent i = new Intent(this, PickerActivity.class);
        i.putExtra(PickerActivity.EXTRA_KIND, kind);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
    }

    private void comeBackAfterPicker() {
        if (returnAfterPicker) {
            returnAfterPicker = false;
            showPanel();
        }
    }

    /** Photo button: the photo grid inside the window (asks for photo access the first time). */
    private void openPhotos() {
        if (!PhotoGrid.hasPermission(this)) {
            openSystemPicker(PickerActivity.KIND_PERMISSION);
            return;
        }
        showGrid();
    }

    /** Called by PickerActivity after the photo-access question. */
    void onPhotoPermission(boolean granted) {
        comeBackAfterPicker();
        if (granted) {
            showGrid();
        } else {
            toast("Without photo access, the system photo picker is used.");
            openSystemPicker(PickerActivity.KIND_PHOTO);
        }
    }

    private void showGrid() {
        ensureWindows();
        showPanel();
        if (photoGrid == null) {
            photoGrid = new PhotoGrid(ui, new PhotoGrid.Listener() {
                @Override public void onPhotos(List<Uri> uris) { hideGrid(); attachUris(uris); }
                @Override public void onMore() { hideGrid(); openSystemPicker(PickerActivity.KIND_PHOTO); }
                @Override public void onClose() { hideGrid(); }
            });
            content.addView(photoGrid, new FrameLayout.LayoutParams(-1, -1));
        }
        if (docBrowser != null) docBrowser.setVisibility(View.GONE);
        photoGrid.load();
        photoGrid.setVisibility(View.VISIBLE);
        web.setVisibility(View.INVISIBLE);
    }

    private boolean gridShown() {
        return (photoGrid != null && photoGrid.getVisibility() == View.VISIBLE)
                || (docBrowser != null && docBrowser.getVisibility() == View.VISIBLE);
    }

    /** Closes the photo grid / file list and shows the AI page again. */
    private void hideGrid() {
        if (photoGrid != null) photoGrid.setVisibility(View.GONE);
        if (docBrowser != null) docBrowser.setVisibility(View.GONE);
        if (web != null) web.setVisibility(View.VISIBLE);
    }

    /** Document button: file list inside the window (needs "All files access" once). */
    private void openDocs() {
        if (!DocBrowser.hasAccess(this)) {
            openSystemPicker(PickerActivity.KIND_FILES_PERMISSION);
            return;
        }
        showDocs();
    }

    /** Called by PickerActivity after the file-access screen. */
    void onFilesPermission(boolean granted) {
        comeBackAfterPicker();
        if (granted) {
            showDocs();
        } else {
            toast("Without file access, the system file picker is used.");
            openSystemPicker(PickerActivity.KIND_DOC);
        }
    }

    private void showDocs() {
        ensureWindows();
        showPanel();
        hideGrid();
        if (docBrowser == null) {
            docBrowser = new DocBrowser(ui, new DocBrowser.Listener() {
                @Override public void onFiles(List<File> files) {
                    hideGrid();
                    List<Uri> uris = new java.util.ArrayList<>();
                    for (File f : files) uris.add(Uri.fromFile(f));
                    attachUris(uris);
                }
                @Override public void onSystemPicker() { hideGrid(); openSystemPicker(PickerActivity.KIND_DOC); }
                @Override public void onClose() { hideGrid(); }
            });
            content.addView(docBrowser, new FrameLayout.LayoutParams(-1, -1));
        }
        docBrowser.reset();
        docBrowser.setVisibility(View.VISIBLE);
        web.setVisibility(View.INVISIBLE);
    }

    /** Copies the chosen photos/files and attaches them. */
    private void attachUris(List<Uri> uris) {
        if (uris.isEmpty()) return;
        Site target = site;
        toast(uris.size() == 1 ? "Attaching…" : "Attaching " + uris.size() + " files…");
        new Thread(() -> {
            List<FileUtil.Picked> ps = FileUtil.copyAll(this, uris);
            main.post(() -> {
                if (site != target) { toast("AI changed. Select your files again."); return; }
                if (ps.isEmpty()) toast("Couldn't open that file.");
                else onPicked(ps, PickerActivity.KIND_PHOTO);
            });
        }).start();
    }

    /** Called by PickerActivity. */
    void onPicked(List<FileUtil.Picked> picked, String kind) {
        comeBackAfterPicker();
        if (PickerActivity.KIND_CHOOSER.equals(kind)) {
            if (chooserCb != null) {
                Uri[] uris = null;
                if (picked != null && !picked.isEmpty()) {
                    uris = new Uri[picked.size()];
                    for (int k = 0; k < uris.length; k++) uris[k] = FilesProvider.uriFor(this, picked.get(k).file);
                }
                chooserCb.onReceiveValue(uris);
                chooserCb = null;
            }
            return;
        }
        if (picked == null || picked.isEmpty()) return;
        Site target = site;
        new Thread(() -> {
            List<String[]> files = new java.util.ArrayList<>();
            List<String> tooBig = new java.util.ArrayList<>();
            File firstBig = null;
            long total = 0;
            for (FileUtil.Picked p : picked) {
                String b64 = total + p.file.length() <= 40L * 1024 * 1024 ? FileUtil.readBase64(p.file) : null;
                if (b64 == null) {
                    tooBig.add(p.name);
                    if (firstBig == null) firstBig = p.file;
                    continue;
                }
                total += p.file.length();
                files.add(new String[]{b64, p.mime, p.name});
            }
            final File big = firstBig;
            main.post(() -> {
                if (instance != this) return;
                if (site != target || web == null || Site.forUrl(web.getUrl()) != target) {
                    toast("Open the intended AI and select your files again.");
                    return;
                }
                ensureWindows();
                showPanel();
                if (big != null) {
                    FileUtil.setPending(this, big, site);
                    toast("Too large to paste: " + TextUtils.join(", ", tooBig)
                            + ". Use " + site.name + "'s own attach button: it's picked automatically.");
                }
                if (!files.isEmpty() && web != null) {
                    startSending();
                    web.evaluateJavascript(WebSetup.attachFilesJs(site, files), null);
                }
            });
        }).start();
    }

    /**
     * Pictures shared to Float AI: pasted into [target]'s page, then the prompt chosen in Settings
     * (if any) is typed and, if that prompt sends automatically, sent.
     */
    private void shareFiles(List<String> paths, List<String> mimes, List<String> names, boolean quick, Site target) {
        if (paths == null || paths.isEmpty()) return;
        preparingShare = true;
        Prefs.Prompt p = Prefs.sharePrompt(this);
        new Thread(() -> {
            List<String[]> files = new java.util.ArrayList<>();
            long total = 0;
            for (int k = 0; k < paths.size(); k++) {
                File f = new File(paths.get(k));
                if (total + f.length() > 40L * 1024 * 1024) break;
                String b64 = FileUtil.readBase64(f);
                if (b64 == null) continue;
                total += f.length();
                String mime = mimes != null && k < mimes.size() ? mimes.get(k) : "image/jpeg";
                String name = names != null && k < names.size() ? names.get(k) : f.getName();
                files.add(new String[]{b64, mime, name});
            }
            main.post(() -> {
                preparingShare = false;
                if (instance != this) return;
                if (files.size() != paths.size()) {
                    quickShown = quickJob = false;
                    toast("Couldn't read all the pictures within the size limit. Nothing sent.");
                    if (ghost) { endGhost(); showPanel(); }
                    return;
                }
                // Quick: always send (that's the point); otherwise as the prompt is set up.
                shareSite = target;
                shareJs = WebSetup.shareJs(target, WebSetup.nextId(), files, p != null ? p.text : null,
                        p != null && (quick || p.autoSend));
                // A page that's still loading gets the script when it finishes (see makeWeb).
                if (pageDone.contains(target.key)) main.post(shareRetry);
                // Window closed meanwhile: keep the page running invisibly until it's sent.
                if (!panelShown && target.worksHidden) startGhost();
                main.postDelayed(shareTimeout, 180_000);
            });
        }).start();
    }

    private void stopShare() {
        shareJs = null;
        shareSite = null;
        main.removeCallbacks(shareRetry);
        main.removeCallbacks(shareTimeout);
        main.removeCallbacks(ghostFallback);
    }

    /** Hides the quick-share window after sending, unless you started using it meanwhile. */
    private final Runnable hideQuick = () -> {
        if (!quickShown) return;
        quickShown = false;
        hidePanel();
    };

    /** Shows the window for a quick share; it hides again by itself once the question is sent. */
    private void showQuickWindow() {
        showPanel();
        quickShown = true;
    }

    /** Messages from the scripts running in one AI page. */
    private class Bridge implements WebSetup.Bridge {
        private final Site from;
        Bridge(Site from) { this.from = from; }

        /** The shared-pictures script finished. */
        @JavascriptInterface
        public void shareResult(String r) {
            main.post(() -> {
                if (shareSite != from) return;
                stopShare();
                boolean sent = "sent".equals(r);
                if (sent) sentAt = SystemClock.uptimeMillis();
                if ("sent".equals(r) || "ready".equals(r) || "attached".equals(r)) ready.add(from.key);
                if (ghost) {
                    // Background share finished: if it was sent, it stays hidden (pagesSettled
                    // below ends the invisible running a moment later); otherwise show why.
                    if (!sent) { endGhost(); showPanel(); }
                } else if (quickShown) {
                    // Shown only while the page loaded / sent: hide it again (unless it failed).
                    // Claude: a moment later, so its page finishes sending while on screen.
                    if (!sent) quickShown = false;
                    else if (from.worksHidden) { quickShown = false; hidePanel(); }
                    else main.postDelayed(hideQuick, 1500);
                }
                if (sent && quickJob && bubble != null) {
                    bubble.setText("…");
                    toast("Sent. The bubble shows ✓ when the answer is ready.");
                }
                quickJob = false;
                if ("unknown".equals(r)) toast("Check the pictures in " + from.name
                        + " before sending. Some attachments could not be confirmed.");
                else showResult(OverlayService.this, from, r);
                pagesSettled();
            });
        }

        @JavascriptInterface
        public void result(String r) {
            main.post(() -> {
                if (composeSite == from) {
                    composeSite = null;
                    main.removeCallbacks(composeTimeout);
                }
                if ("sent".equals(r)) sentAt = SystemClock.uptimeMillis();
                showResult(OverlayService.this, from, r);
                pagesSettled();
            });
        }

        @JavascriptInterface
        public void state(String kind, String snippet) { main.post(() -> onAnswerState(from, kind, snippet)); }
    }

    /** Short feedback after pasting/sending; shared with the full-screen app. */
    static void showResult(Context c, Site s, String r) {
        String msg = null;
        if (s.isChatGpt() && ("attached".equals(r) || "sent".equals(r) || "ready".equals(r))) {
            FileUtil.clearScreenshot(s);
        }
        if ("attached".equals(r)) msg = "Added. Type your question and send.";
        else if ("draft".equals(r)) msg = "Finish the current draft or reply in ChatGPT, then try again.";
        else if ("pagecheck".equals(r)) msg = "Check which pages attached. The folder prompt was held back.";
        else if ("changed".equals(r)) msg = "The draft changed. Review it before sending.";
        else if ("checksend".equals(r)) msg = "Check ChatGPT before trying again. Delivery wasn't confirmed.";
        else if ("busy".equals(r)) msg = "ChatGPT is still handling the previous request.";
        else if ("ready".equals(r)) msg = "Added with your prompt. Press Send.";
        else if ("noeditor".equals(r)) msg = s.name + " isn't ready yet. Try again in a second.";
        else if ("nosend".equals(r)) msg = "Couldn't press Send. Tap it yourself.";
        else if ("notext".equals(r)) msg = "Couldn't put the prompt in. Type it and press Send.";
        else if (r != null && (r.equals("unknown") || r.startsWith("error")))
            msg = "If you don't see it attached, use " + s.name + "'s attach button: it's picked automatically.";
        if (msg != null) Toast.makeText(c, msg, Toast.LENGTH_SHORT).show();
    }

    private static String name(Site s) { return s != null ? s.name : "The AI"; }

    private void onAnswerState(Site from, String kind, String snippet) {
        if (bubble == null) return;
        // In the window you're looking at, you see the answer yourself. Also when you closed the
        // window only after the answer had finished (it's reported 2.5 s after the last word).
        boolean seen = (panelShown && from == site)
                || (from == hiddenSite && SystemClock.uptimeMillis() - hiddenAt < 2500);
        if ("idle".equals(kind)) {
            // False alarm (a finished answer was only redrawn): take back the "working" note.
            if (popupSite == from && popupWorking) hidePopup();
            if ("…".contentEquals(bubble.getText()) && !panelShown) bubble.setText("AI");
            return;
        }
        if ("start".equals(kind)) {
            progressDismissed = false;
            if (!panelShown) bubble.setText("…");
        } else if ("progress".equals(kind)) {
            // Window closed: show what the AI is doing (e.g. its thinking line) next to the bubble.
            if (panelShown) return;
            bubble.setText("…");
            // (Not again for this answer if you tapped the note away.)
            if (Prefs.popup(this) && !progressDismissed) {
                showPopup(from, from.name + " is working…", snippet, 0);
                popupWorking = true;
            }
        } else if ("done".equals(kind)) {
            if (seen) {
                bubble.setText("AI");
                if (popupSite == from) hidePopup();
                return;
            }
            if (panelShown) { toast(from.name + "'s answer is ready: tap " + from.name + " above."); return; }
            bubble.setText("✓");
            progressDismissed = false;
            if (Prefs.popup(this)) showPopup(from, "✓ " + from.name + "'s answer is ready", snippet, 10_000);
            else hidePopup();
        }
    }

    // ---------------------------------------------------------------- windows

    private int dp(float v) { return Toolbar.dp(this, v); }

    private GradientDrawable box(int fill, int strokeDp, float radiusDp) {
        return Toolbar.box(this, fill, strokeDp, radiusDp);
    }

    private void ensureWindows() {
        if (bubble != null) return;
        sizeStep = Prefs.get(this).getInt(Prefs.K_SIZE, BIG);
        Prefs.get(this).edit().remove("px_0").remove("py_0").remove("px_1").remove("py_1")
                .remove("px_2").remove("py_2").apply(); // positions are no longer saved
        createPanel();
        createBubble();
    }

    private void createBubble() {
        TextView b = new TextView(ui);
        b.setText("AI");
        b.setTextSize(18);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextColor(Color.BLACK);
        b.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(Color.WHITE);
        circle.setStroke(dp(3), Color.BLACK);
        b.setBackground(circle);
        bubble = b;

        int size = dp(58);
        bubbleLp = new WindowManager.LayoutParams(size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        bubbleLp.gravity = Gravity.TOP | Gravity.START;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        bubbleLp.x = Prefs.get(this).getInt(Prefs.K_BUBBLE_X, dm.widthPixels - size - dp(8));
        bubbleLp.y = Prefs.get(this).getInt(Prefs.K_BUBBLE_Y, Math.round(dm.heightPixels * 0.55f));
        bubbleLp.x = Math.max(0, Math.min(dm.widthPixels - size, bubbleLp.x));
        bubbleLp.y = Math.max(0, Math.min(dm.heightPixels - size, bubbleLp.y));

        bubble.setOnTouchListener(new DragListener(bubbleLp, bubble,
                // Open only if it's really on screen; otherwise (shown but hidden) bring it back.
                () -> { if (panelShown && panel.getVisibility() == View.VISIBLE) hidePanel(); else showPanel(); },
                () -> shot(false),
                () -> { windowsChanged(); Prefs.get(this).edit().putInt(Prefs.K_BUBBLE_X, bubbleLp.x)
                        .putInt(Prefs.K_BUBBLE_Y, bubbleLp.y).apply(); }));
        wm.addView(bubble, bubbleLp);
        windowsChanged();
    }

    private final Toolbar.Actions actions = new Toolbar.Actions() {
        @Override public void shot() { OverlayService.this.shot(false); }
        @Override public void crop() { OverlayService.this.shot(true); }
        @Override public void gallery() { openPhotos(); }
        @Override public void doc() { openDocs(); }
        @Override public void folders() {
            if (site == null || !site.isChatGpt()) return;
            if (folders == null) folders = new FolderTools(ui, true, web, toolbarRow);
            folders.open();
        }
        @Override public void prompt(int index) { runPrompt(index); }
        @Override public void newChat() {
            if (folders != null) folders.reset();
            web.loadUrl(site.url);
        }
        @Override public void ai(String key) { switchTo(Site.get(key), null); }
        @Override public String currentAi() { return site != null ? site.key : Prefs.ai(OverlayService.this); }
        @Override public void size() { cycleSize(); }
        @Override public void full() { openFullScreen(); }
        @Override public void hide() { hidePanel(); }
        @Override public void close() { stopSelf(); }
        @Override public void floatMode() { }
        @Override public void settings() { }
    };

    private void createPanel() {
        panel = new TouchLayout(ui);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(box(Color.WHITE, 3, 12));
        panel.setPadding(dp(5), dp(5), dp(5), dp(5));

        // header: drag handle + scrollable toolbar
        LinearLayout header = new LinearLayout(ui);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView grip = new ImageView(ui);
        grip.setImageDrawable(new IconDrawable(IconDrawable.GRIP));
        grip.setPadding(dp(8), dp(10), dp(8), dp(10));
        header.addView(grip, new LinearLayout.LayoutParams(dp(46), dp(50)));
        HorizontalScrollView hs = new HorizontalScrollView(ui);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(View.OVER_SCROLL_NEVER);
        toolbarRow = new LinearLayout(ui);
        toolbarRow.setOrientation(LinearLayout.HORIZONTAL);
        toolbarRow.setGravity(Gravity.CENTER_VERTICAL);
        hs.addView(toolbarRow, new ViewGroup.LayoutParams(-2, -2));
        header.addView(hs, new LinearLayout.LayoutParams(0, -2, 1));
        panel.addView(header);
        Toolbar.build(ui, toolbarRow, Toolbar.FLOATING, actions);

        View divider = new View(ui);
        divider.setBackgroundColor(Color.BLACK);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, dp(2));
        dlp.setMargins(0, dp(5), 0, dp(2));
        panel.addView(divider, dlp);

        content = new FrameLayout(ui);
        panel.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        switchTo(Site.get(Prefs.ai(this)), null);

        panel.setListener(new TouchLayout.Listener() {
            @Override public void onInsideTouch() {
                quickShown = false; // you're using the window: it stays open
                setPanelFocusable(true);
                // If the tap landed in a text field, make sure the keyboard comes up.
                main.postDelayed(() -> maybeShowKeyboard(), 350);
            }
            @Override public void onOutsideTouch() { setPanelFocusable(false); }
            @Override public boolean onBack() {
                if (docBrowser != null && docBrowser.getVisibility() == View.VISIBLE && docBrowser.goUp()) return true;
                if (gridShown()) hideGrid();
                else if (panelFocusable) setPanelFocusable(false);
                else hidePanel();
                return true;
            }
        });

        panelLp = new WindowManager.LayoutParams(100, 100,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;
        panelLp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        applySizeTo(panelLp);

        grip.setOnTouchListener(new DragListener(panelLp, panel, null, null, () -> {
            sessionPos[sizeStep][0] = panelLp.x;
            sessionPos[sizeStep][1] = panelLp.y;
        }));

        // The window always exists (so the AI keeps answering while hidden);
        // hiding just makes it invisible and lets touches pass through.
        panel.setVisibility(View.GONE);
        wm.addView(panel, panelLp);
    }

    /**
     * Shows [s]'s page in the window, creating it the first time ([url]: the page to open then).
     * The other AI's page stays open, just hidden, so an answer there keeps coming in.
     */
    private void switchTo(Site s, String url) {
        if (content == null) return;
        WebView w = webs.get(s.key);
        if (w == null) {
            w = makeWeb(s);
            webs.put(s.key, w);
            content.addView(w, 0, new FrameLayout.LayoutParams(-1, -1)); // below the photo grid / file list
            w.loadUrl(url != null ? url : s.url);
        }
        boolean changed = s != site;
        if (changed && folders != null) folders.pause();
        site = s;
        web = w;
        applyPageVisibility();
        if (changed) {
            Prefs.setAi(this, s.key);
            if (toolbarRow != null) Toolbar.build(ui, toolbarRow, Toolbar.FLOATING, actions);
            if (folders != null && s.isChatGpt() && panelShown) folders.resume();
            if (popupSite == s && panelShown) hidePopup();
        }
    }

    /** A page for one AI site, with the scripts that watch answers and send shared pictures. */
    private WebView makeWeb(Site s) {
        WebView w = new WebView(ui);
        WebSetup.configure(w, this, s, (v, url) -> {
            if (Site.forUrl(url) != s || Site.forUrl(v.getUrl()) != s) return;
            v.evaluateJavascript(WebSetup.watchJs(s), null);
            if (panelShown && !ghost && site == s) ready.add(s.key);
            pageDone.add(s.key);
            if (shareJs != null && shareSite == s) {
                main.removeCallbacks(shareRetry);
                main.post(shareRetry);
            }
        });
        WebSetup.connect(w, s, new Bridge(s));
        w.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                Uri pending = Site.forUrl(v.getUrl()) == s ? FileUtil.takePending(s) : null;
                if (pending != null) {
                    cb.onReceiveValue(new Uri[]{pending});
                    return true;
                }
                if (chooserCb != null) chooserCb.onReceiveValue(null);
                chooserCb = cb;
                openSystemPicker(PickerActivity.KIND_CHOOSER);
                return true;
            }
        });
        return w;
    }

    /** Big (wide), Medium (centered), Small (top-right corner). Each remembers where you dragged it until the app closes. */
    private void applySizeTo(WindowManager.LayoutParams lp) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int W = dm.widthPixels, H = dm.heightPixels;
        int w, h, x, y;
        switch (sizeStep) {
            case SMALL:
                w = Math.round(W * 0.50f); h = Math.round(H * 0.36f);
                x = W - w - dp(8); y = dp(30);
                break;
            case MEDIUM:
                w = Math.round(W * 0.72f); h = Math.round(H * 0.44f);
                x = (W - w) / 2; y = dp(30);
                break;
            default:
                w = Math.round(W * 0.92f); h = Math.round(H * 0.52f);
                x = Math.round(W * 0.04f); y = dp(30);
        }
        lp.width = w;
        lp.height = h;
        int sx = sessionPos[sizeStep][0], sy = sessionPos[sizeStep][1];
        lp.x = Math.max(0, Math.min(W - w, sx >= 0 ? sx : x));
        lp.y = Math.max(0, Math.min(H - dp(80), sy >= 0 ? sy : y));
    }

    private void cycleSize() {
        sizeStep = (sizeStep + 1) % 3;
        Prefs.get(this).edit().putInt(Prefs.K_SIZE, sizeStep).apply();
        applySizeTo(panelLp);
        wm.updateViewLayout(panel, panelLp);
        String[] names = {"Big", "Medium", "Small"};
        toast(names[sizeStep]);
    }

    private void openFullScreen() {
        String url = web.getUrl();
        hidePanel();
        Intent i = new Intent(this, MainActivity.class);
        i.putExtra(MainActivity.EXTRA_URL, url);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
    }

    private void startGhost() {
        if (panel == null || panelShown || ghost) return;
        ghost = true;
        panel.setVisibility(View.VISIBLE);
        panelLp.alpha = 0f;
        panelLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        wm.updateViewLayout(panel, panelLp);
    }

    private void endGhost() {
        if (!ghost) return;
        ghost = false;
        panelLp.alpha = 1f;
        if (panel != null && !panelShown) {
            panel.setVisibility(View.GONE);
            wm.updateViewLayout(panel, panelLp);
        }
    }

    private void showPanel() {
        if (ghost) {
            ghost = false;
            panelLp.alpha = 1f;
        }
        hidePopup();
        if (bubble != null) bubble.setText("AI");
        if (panel == null) return;
        if (panelShown) { panel.setVisibility(View.VISIBLE); windowsChanged(); return; }
        panelShown = true;
        panelFocusable = false;
        panel.setVisibility(View.VISIBLE);
        windowsChanged();
        panelLp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        panelLp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        wm.updateViewLayout(panel, panelLp);
        if (folders != null && site != null && site.isChatGpt()) folders.resume();
    }

    private void hidePanel() {
        if (folders != null) folders.pause();
        quickShown = false;
        if (!panelShown) return;
        hiddenAt = SystemClock.uptimeMillis();
        hiddenSite = site;
        hideKeyboard();
        panelShown = false;
        panelFocusable = false;
        panel.setVisibility(View.GONE);
        windowsChanged();
        panelLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        wm.updateViewLayout(panel, panelLp);
        CookieManager.getInstance().flush();
        // Still sending (or Send just pressed)? The page keeps running, invisibly, until it's sent.
        // Claude's page doesn't send while hidden: it goes on when you open the window again.
        Site visibleSender = null;
        for (Site s : Site.ALL) if (sending(s) && !s.worksHidden) visibleSender = s;
        if (visibleSender != null) {
            toast(visibleSender.name + " resumes sending when you reopen the window.");
        } else if (sendingAny() || justSent()) {
            startGhost();
            pagesSettled();
        }
    }

    /** Focusable = our window gets the keyboard. Not focusable = the app underneath gets it. */
    private void setPanelFocusable(boolean focusable) {
        if (!panelShown || panelFocusable == focusable) return;
        panelFocusable = focusable;
        if (focusable) {
            panelLp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        } else {
            hideKeyboard();
            panelLp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        }
        wm.updateViewLayout(panel, panelLp);
    }

    private void maybeShowKeyboard() {
        if (!panelShown || !panelFocusable || web == null) return;
        web.requestFocus();
        web.evaluateJavascript(WebSetup.IS_TYPING_JS, r -> {
            if ("true".equals(r)) {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                imm.showSoftInput(web, InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (panel != null) imm.hideSoftInputFromWindow(panel.getWindowToken(), 0);
    }

    // ---------------------------------------------------------------- answer-ready pop-up

    private final Runnable autoHidePopup = this::hidePopup;

    /** Note next to the bubble about [from]'s answer; updated in place if already shown.
     *  autoHideMs 0 = stays until replaced. Tapping it opens that AI's page. */
    private void showPopup(Site from, String header, String snippet, long autoHideMs) {
        popupSite = from;
        popupWorking = false;
        String text = header + (snippet == null || snippet.isEmpty() ? "" : "\n" + snippet);
        main.removeCallbacks(autoHidePopup);
        if (autoHideMs > 0) main.postDelayed(autoHidePopup, autoHideMs);
        if (popup != null) {
            popup.setText(text);
            return;
        }
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = Math.min(Math.round(dm.widthPixels * 0.6f), dp(420));
        popup = new TextView(ui);
        popup.setText(text);
        popup.setTextColor(Color.BLACK);
        popup.setTextSize(15);
        popup.setMaxLines(5);
        popup.setEllipsize(TextUtils.TruncateAt.END);
        popup.setPadding(dp(12), dp(10), dp(12), dp(10));
        popup.setBackground(box(Color.WHITE, 3, 12));
        // A tap anywhere else puts the note away (the tap still goes where you tapped).
        popup.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() != MotionEvent.ACTION_OUTSIDE) return false;
            if (popupWorking) progressDismissed = true;
            main.post(this::hidePopup);
            return true;
        });
        popup.setOnClickListener(v -> {
            if (popupSite != null) switchTo(popupSite, null);
            showPanel();
        });
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        boolean bubbleOnRight = bubbleLp.x > dm.widthPixels / 2;
        lp.x = bubbleOnRight ? Math.max(0, bubbleLp.x - w - dp(8)) : bubbleLp.x + bubbleLp.width + dp(8);
        lp.y = bubbleLp.y;
        wm.addView(popup, lp);
        windowsChanged();
    }

    private void hidePopup() {
        main.removeCallbacks(autoHidePopup);
        if (popup != null) {
            try { wm.removeView(popup); } catch (Exception ignored) { }
            popup = null;
            popupWorking = false;
            windowsChanged();
        }
    }

    // ---------------------------------------------------------------- settings / lifecycle

    /** Called when Settings closes: rebuild the toolbar and apply text size. */
    void reloadSettings() {
        if (toolbarRow != null) Toolbar.build(ui, toolbarRow, Toolbar.FLOATING, actions);
        if (folders != null) folders.relabel();
        for (WebView w : webs.values()) w.getSettings().setTextZoom(Prefs.zoom(this));
    }

    private void toast(String s) {
        main.post(() -> Toast.makeText(this, s, Toast.LENGTH_SHORT).show());
    }

    @Override
    public void onDestroy() {
        instance = null;
        try { unregisterReceiver(windowsAsked); } catch (Exception ignored) { }
        main.removeCallbacks(sendWindows);
        CookieManager.getInstance().flush();
        hidePopup();
        closeCrop();
        try { if (panel != null) wm.removeView(panel); } catch (Exception ignored) { }
        try { if (bubble != null) wm.removeView(bubble); } catch (Exception ignored) { }
        if (chooserCb != null) { chooserCb.onReceiveValue(null); chooserCb = null; }
        if (photoGrid != null) { photoGrid.release(); photoGrid = null; }
        if (docBrowser != null) { docBrowser.release(); docBrowser = null; }
        if (folders != null) folders.destroy();
        for (WebView w : webs.values()) w.destroy();
        webs.clear();
        web = null;
        stopShare();
        main.removeCallbacks(composeTimeout);
        main.removeCallbacks(settle);
        main.removeCallbacks(hideQuick);
        composeSite = null;
        ghost = false;
        ready.clear();
        pageDone.clear();
        quickShown = false;
        quickJob = false;
        panel = null;
        bubble = null;
        panelShown = false;
        main.removeCallbacks(sendWindows);
        publishWindows(true); // no windows any more: Snap Note's pen gets the whole note back
        releaseCapture();
        super.onDestroy();
    }

    /** Drags a window; short touch = tap, still press ≥ 0.6 s = long press; onDrop after a drag. */
    private class DragListener implements View.OnTouchListener {
        private final WindowManager.LayoutParams lp;
        private final View window;
        private final Runnable onTap, onLongPress, onDrop;
        private int startX, startY;
        private float downX, downY;
        private long downTime;
        private boolean moved;

        DragListener(WindowManager.LayoutParams lp, View window, Runnable onTap, Runnable onLongPress, Runnable onDrop) {
            this.lp = lp; this.window = window; this.onTap = onTap; this.onLongPress = onLongPress; this.onDrop = onDrop;
        }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startX = lp.x; startY = lp.y;
                    downX = e.getRawX(); downY = e.getRawY();
                    downTime = SystemClock.uptimeMillis();
                    moved = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                    if (Math.abs(dx) > dp(8) || Math.abs(dy) > dp(8)) moved = true;
                    if (moved) {
                        DisplayMetrics dm = getResources().getDisplayMetrics();
                        lp.x = Math.max(0, Math.min(dm.widthPixels - dp(40), startX + Math.round(dx)));
                        lp.y = Math.max(0, Math.min(dm.heightPixels - dp(40), startY + Math.round(dy)));
                        try { wm.updateViewLayout(window, lp); } catch (Exception ignored) { }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (moved) {
                        if (onDrop != null) onDrop.run();
                    } else {
                        boolean longPress = SystemClock.uptimeMillis() - downTime >= 600;
                        if (longPress && onLongPress != null) onLongPress.run();
                        else if (onTap != null) onTap.run();
                    }
                    return true;
            }
            return false;
        }
    }
}
