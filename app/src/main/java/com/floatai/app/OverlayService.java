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
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.util.List;

public class OverlayService extends Service {

    static final String ACTION_RUN = "run";
    static final String ACTION_STOP = "stop";
    static final String EXTRA_ACT = "act";
    static final String EXTRA_URL = "url";
    static final String EXTRA_PROMPT = "prompt";
    static final String EXTRA_CODE = "code";
    static final String EXTRA_DATA = "data";
    static final String ACT_SHOW = "show", ACT_TOGGLE = "toggle", ACT_SHOT = "shot", ACT_CROP = "crop";

    private static final String CHANNEL = "floatai";
    private static final int NOTIF_ID = 1;
    private static final long SHOT_VALID_MS = 5 * 60 * 1000;
    private static final int BIG = 0, MEDIUM = 1, SMALL = 2;

    static OverlayService instance;

    private WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Context ui;

    // windows
    private TextView bubble;
    private WindowManager.LayoutParams bubbleLp;
    private TouchLayout panel;
    private WindowManager.LayoutParams panelLp;
    private LinearLayout toolbarRow;
    private WebView web;
    private TextView popup;
    private WindowManager.LayoutParams popupLp;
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

    // file handling
    private Uri pendingShot;
    private long pendingShotTime;
    private ValueCallback<Uri[]> chooserCb;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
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
            if (bubble == null) stopSelf();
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
        if (bubble == null) createWindows();

        String act = intent.getStringExtra(EXTRA_ACT);
        String url = intent.getStringExtra(EXTRA_URL);
        int prompt = intent.getIntExtra(EXTRA_PROMPT, -1);
        if (ACT_TOGGLE.equals(act)) {
            if (panelShown) hidePanel(); else showPanel();
        } else if (ACT_SHOT.equals(act)) {
            capture(false, prompt);
        } else if (ACT_CROP.equals(act)) {
            capture(true, prompt);
        } else {
            showPanel();
            if (url != null && !url.equals(web.getUrl())) web.loadUrl(url);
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
        WindowManager w = (WindowManager) getSystemService(WINDOW_SERVICE);
        w.getDefaultDisplay().getRealSize(size);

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
    private void requestCapture(String act, int prompt) {
        Intent i = new Intent(this, LaunchActivity.class);
        i.putExtra(EXTRA_ACT, act);
        i.putExtra(EXTRA_PROMPT, prompt);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
    }

    /** Hide our windows, wait for the e-ink screen to redraw, grab the frame. */
    private void capture(boolean crop, int prompt) {
        if (capturing) return;
        if (vdisplay == null) {
            requestCapture(crop ? ACT_CROP : ACT_SHOT, prompt);
            return;
        }
        capturing = true;
        final boolean wasPanel = panelShown;
        setPanelFocusable(false);
        hidePopup();
        bubble.setVisibility(View.INVISIBLE);
        if (panelShown) panel.setVisibility(View.INVISIBLE);
        synchronized (imgLock) {
            if (latestImage != null) { latestImage.close(); latestImage = null; }
        }
        main.postDelayed(() -> grabFrame(crop, prompt, wasPanel, 0), 900);
    }

    private void grabFrame(boolean crop, int prompt, boolean wasPanel, int attempt) {
        Bitmap bmp = null;
        synchronized (imgLock) {
            if (latestImage != null) {
                try { bmp = imageToBitmap(latestImage); } catch (Exception ignored) { }
            }
        }
        if (bmp == null && attempt < 8) {
            // The capture only produces frames when the screen changes; give e-ink a bit longer.
            main.postDelayed(() -> grabFrame(crop, prompt, wasPanel, attempt + 1), 250);
            return;
        }
        bubble.setVisibility(View.VISIBLE);
        if (bmp == null) {
            capturing = false;
            restorePanel(wasPanel);
            toast("Couldn't capture the screen. Try again.");
            return;
        }
        if (crop) {
            showCrop(bmp, prompt, wasPanel);
        } else {
            restorePanel(wasPanel);
            process(bmp, prompt);
        }
    }

    private void restorePanel(boolean wasPanel) {
        if (wasPanel && panel != null) panel.setVisibility(View.VISIBLE);
    }

    /** Encodes, then pastes into Gemini (with the prompt, if a prompt button was used). */
    private void process(Bitmap bmp, int prompt) {
        new Thread(() -> {
            String b64 = null;
            File f = new File(getCacheDir(), "screenshot.jpg");
            try {
                byte[] jpg = encodeJpeg(bmp);
                try (FileOutputStream fos = new FileOutputStream(f)) { fos.write(jpg); }
                b64 = Base64.encodeToString(jpg, Base64.NO_WRAP);
            } catch (Exception ignored) { }
            final String data = b64;
            main.post(() -> {
                capturing = false;
                if (data == null) { toast("Couldn't save the screenshot."); return; }
                pendingShot = Uri.fromFile(f);
                pendingShotTime = SystemClock.elapsedRealtime();
                showPanel();
                Prefs.Prompt p = promptAt(prompt);
                compose(data, "image/jpeg", p != null ? p.text : null, p != null && p.autoSend);
            });
        }).start();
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

    private void showCrop(Bitmap bmp, int prompt, boolean wasPanel) {
        FrameLayout root = new FrameLayout(ui);
        CropView cv = new CropView(ui, bmp);
        root.addView(cv, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout bar = new LinearLayout(ui);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(dp(8), dp(8), dp(8), dp(8));
        bar.setBackground(box(Color.WHITE, 3, 12));
        View cancel = toolButton(IconDrawable.CLOSE, "Cancel", false);
        View whole = toolButton(IconDrawable.FULL, "Whole screen", false);
        View send = toolButton("check", "Send", true);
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

        cancel.setOnClickListener(v -> {
            closeCrop();
            bmp.recycle();
            capturing = false;
            restorePanel(wasPanel);
        });
        whole.setOnClickListener(v -> {
            closeCrop();
            restorePanel(wasPanel);
            process(bmp, prompt);
        });
        send.setOnClickListener(v -> {
            Bitmap part = cv.cropped();
            if (part == null) { toast("Drag a box over the part you want first."); return; }
            closeCrop();
            bmp.recycle();
            restorePanel(wasPanel);
            process(part, prompt);
        });
    }

    private void closeCrop() {
        if (cropWindow != null) {
            try { wm.removeView(cropWindow); } catch (Exception ignored) { }
            cropWindow = null;
        }
    }

    // ---------------------------------------------------------------- talking to the page

    private void compose(String b64, String mime, String text, boolean send) {
        if (web == null) return;
        web.evaluateJavascript(WebSetup.composeJs(b64, mime, text, send), null);
    }

    private Prefs.Prompt promptAt(int i) {
        List<Prefs.Prompt> ps = Prefs.prompts(this);
        return (i >= 0 && i < ps.size()) ? ps.get(i) : null;
    }

    private void runPrompt(int i) {
        Prefs.Prompt p = promptAt(i);
        if (p == null) return;
        if (p.attach == Prefs.ATTACH_SHOT) capture(false, i);
        else if (p.attach == Prefs.ATTACH_CROP) capture(true, i);
        else compose(null, null, p.text, p.autoSend);
    }

    /** Called by PickerActivity. */
    void onPicked(File f, String mime, boolean forChooser) {
        if (forChooser) {
            if (chooserCb != null) {
                chooserCb.onReceiveValue(f != null ? new Uri[]{Uri.fromFile(f)} : null);
                chooserCb = null;
            }
            return;
        }
        if (f == null) return;
        new Thread(() -> {
            String b64 = null;
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] bytes = new byte[(int) f.length()];
                int off = 0, n;
                while (off < bytes.length && (n = in.read(bytes, off, bytes.length - off)) > 0) off += n;
                b64 = Base64.encodeToString(bytes, Base64.NO_WRAP);
            } catch (Exception ignored) { }
            final String data = b64;
            main.post(() -> {
                if (data == null) { toast("Couldn't read that file."); return; }
                showPanel();
                compose(data, mime, null, false);
            });
        }).start();
    }

    private void openPicker(boolean forChooser) {
        Intent i = new Intent(this, PickerActivity.class);
        i.putExtra(PickerActivity.EXTRA_FOR_CHOOSER, forChooser);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
    }

    /** Messages from the scripts running in the Gemini page. */
    private class Bridge {
        @JavascriptInterface
        public void result(String r) {
            main.post(() -> {
                if ("attached".equals(r)) {
                    toast("Added. Type your question and send.");
                } else if ("noeditor".equals(r)) {
                    toast("Gemini isn't ready yet. Try again in a second.");
                } else if ("nosend".equals(r)) {
                    toast("Couldn't press Send. Tap it yourself.");
                } else if (r != null && (r.equals("unknown") || r.startsWith("error"))) {
                    toast("If you don't see the picture, tap Gemini's + → Upload: it's picked automatically.");
                }
            });
        }

        @JavascriptInterface
        public void state(String kind, String snippet) {
            main.post(() -> onAnswerState(kind, snippet));
        }
    }

    private void onAnswerState(String kind, String snippet) {
        if (bubble == null) return;
        if ("start".equals(kind)) {
            if (!panelShown) bubble.setText("…");
        } else if ("done".equals(kind)) {
            if (panelShown) { bubble.setText("AI"); return; }
            bubble.setText("✓");
            if (Prefs.popup(this)) showPopup(snippet);
        }
    }

    // ---------------------------------------------------------------- windows

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private GradientDrawable box(int fill, int strokeDp, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setStroke(dp(strokeDp), Color.BLACK);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private void createWindows() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        ui = new ContextThemeWrapper(this, android.R.style.Theme_Material_Light_NoActionBar);
        sizeStep = Prefs.get(this).getInt(Prefs.K_SIZE, BIG);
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
                () -> { if (panelShown) hidePanel(); else showPanel(); },
                () -> capture(false, -1),
                () -> Prefs.get(this).edit().putInt(Prefs.K_BUBBLE_X, bubbleLp.x)
                        .putInt(Prefs.K_BUBBLE_Y, bubbleLp.y).apply()));
        wm.addView(bubble, bubbleLp);
    }

    /** A toolbar button: icon (+ optional label), large enough to hit easily. */
    private View toolButton(String icon, String label, boolean bold) {
        LinearLayout b = new LinearLayout(ui);
        b.setGravity(Gravity.CENTER);
        b.setBackground(box(Color.WHITE, 2, 10));
        int padH = label == null ? dp(9) : dp(10);
        b.setPadding(padH, dp(6), label == null ? padH : dp(12), dp(6));
        ImageView iv = new ImageView(ui);
        iv.setImageDrawable(new IconDrawable(icon));
        b.addView(iv, new LinearLayout.LayoutParams(dp(30), dp(30)));
        if (label != null) {
            TextView t = new TextView(ui);
            t.setText(label);
            t.setTextColor(Color.BLACK);
            t.setTextSize(16);
            t.setMaxLines(1);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setMaxWidth(dp(130));
            if (bold) t.setTypeface(null, Typeface.BOLD);
            t.setPadding(dp(6), 0, 0, 0);
            b.addView(t);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(50));
        lp.setMargins(dp(3), 0, dp(3), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private void addTool(String icon, String label, boolean bold, View.OnClickListener l) {
        View v = toolButton(icon, label, bold);
        v.setOnClickListener(l);
        toolbarRow.addView(v);
    }

    private void buildToolbar() {
        toolbarRow.removeAllViews();
        if (Prefs.showButton(this, IconDrawable.SHOT)) addTool(IconDrawable.SHOT, null, false, v -> capture(false, -1));
        if (Prefs.showButton(this, IconDrawable.CROP)) addTool(IconDrawable.CROP, null, false, v -> capture(true, -1));
        if (Prefs.showButton(this, IconDrawable.GALLERY)) addTool(IconDrawable.GALLERY, null, false, v -> openPicker(false));
        List<Prefs.Prompt> ps = Prefs.prompts(this);
        for (int i = 0; i < ps.size(); i++) {
            final int idx = i;
            addTool(ps.get(i).icon, ps.get(i).name, true, v -> runPrompt(idx));
        }
        View gap = new View(ui);
        toolbarRow.addView(gap, new LinearLayout.LayoutParams(dp(10), 1));
        if (Prefs.showButton(this, IconDrawable.NEW)) addTool(IconDrawable.NEW, null, false, v -> web.loadUrl(WebSetup.GEMINI_URL));
        if (Prefs.showButton(this, IconDrawable.SIZE)) addTool(IconDrawable.SIZE, null, false, v -> cycleSize());
        if (Prefs.showButton(this, IconDrawable.FULL)) addTool(IconDrawable.FULL, null, false, v -> openFullScreen());
        addTool(IconDrawable.MIN, null, false, v -> hidePanel());
        addTool(IconDrawable.CLOSE, null, false, v -> stopSelf());
    }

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
        buildToolbar();

        View divider = new View(ui);
        divider.setBackgroundColor(Color.BLACK);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, dp(2));
        dlp.setMargins(0, dp(5), 0, dp(2));
        panel.addView(divider, dlp);

        web = new WebView(ui);
        WebSetup.configure(web, this, (v, url) -> v.evaluateJavascript(WebSetup.WATCH_JS, null));
        web.addJavascriptInterface(new Bridge(), "FloatAIBridge");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                boolean fresh = pendingShot != null
                        && SystemClock.elapsedRealtime() - pendingShotTime < SHOT_VALID_MS;
                if (fresh) {
                    cb.onReceiveValue(new Uri[]{pendingShot});
                    pendingShot = null;
                    return true;
                }
                if (chooserCb != null) chooserCb.onReceiveValue(null);
                chooserCb = cb;
                openPicker(true);
                return true;
            }
        });
        panel.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        web.loadUrl(WebSetup.GEMINI_URL);

        panel.setListener(new TouchLayout.Listener() {
            @Override public void onInsideTouch() {
                setPanelFocusable(true);
                // If the tap landed in a text field, make sure the keyboard comes up.
                main.postDelayed(() -> maybeShowKeyboard(), 350);
            }
            @Override public void onOutsideTouch() { setPanelFocusable(false); }
            @Override public boolean onBack() {
                if (panelFocusable) setPanelFocusable(false); else hidePanel();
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

        grip.setOnTouchListener(new DragListener(panelLp, panel, null, null, () ->
                Prefs.get(this).edit().putInt("px_" + sizeStep, panelLp.x).putInt("py_" + sizeStep, panelLp.y).apply()));

        // The window always exists (so Gemini keeps answering while hidden);
        // hiding just makes it invisible and lets touches pass through.
        panel.setVisibility(View.GONE);
        wm.addView(panel, panelLp);
    }

    /** Big (wide), Medium (centered), Small (top-right corner). Each remembers where you dragged it. */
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
        lp.x = Math.max(0, Math.min(W - w, Prefs.get(this).getInt("px_" + sizeStep, x)));
        lp.y = Math.max(0, Math.min(H - dp(80), Prefs.get(this).getInt("py_" + sizeStep, y)));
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

    private void showPanel() {
        hidePopup();
        if (bubble != null) bubble.setText("AI");
        if (panelShown) { panel.setVisibility(View.VISIBLE); return; }
        panelShown = true;
        panelFocusable = false;
        panel.setVisibility(View.VISIBLE);
        panelLp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        panelLp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        wm.updateViewLayout(panel, panelLp);
    }

    private void hidePanel() {
        if (!panelShown) return;
        hideKeyboard();
        panelShown = false;
        panelFocusable = false;
        panel.setVisibility(View.GONE);
        panelLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        wm.updateViewLayout(panel, panelLp);
        CookieManager.getInstance().flush();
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

    private void showPopup(String snippet) {
        hidePopup();
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = Math.min(Math.round(dm.widthPixels * 0.6f), dp(380));
        popup = new TextView(ui);
        popup.setText("✓ Answer ready" + (snippet == null || snippet.isEmpty() ? "" : "\n" + snippet));
        popup.setTextColor(Color.BLACK);
        popup.setTextSize(15);
        popup.setMaxLines(3);
        popup.setEllipsize(TextUtils.TruncateAt.END);
        popup.setPadding(dp(12), dp(10), dp(12), dp(10));
        popup.setBackground(box(Color.WHITE, 3, 12));
        popup.setOnClickListener(v -> showPanel());
        popupLp = new WindowManager.LayoutParams(w, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        popupLp.gravity = Gravity.TOP | Gravity.START;
        boolean bubbleOnRight = bubbleLp.x > dm.widthPixels / 2;
        popupLp.x = bubbleOnRight ? Math.max(0, bubbleLp.x - w - dp(8)) : bubbleLp.x + bubbleLp.width + dp(8);
        popupLp.y = bubbleLp.y;
        wm.addView(popup, popupLp);
        main.postDelayed(autoHidePopup, 12000);
    }

    private void hidePopup() {
        main.removeCallbacks(autoHidePopup);
        if (popup != null) {
            try { wm.removeView(popup); } catch (Exception ignored) { }
            popup = null;
        }
    }

    // ---------------------------------------------------------------- settings / lifecycle

    /** Called when Settings closes: rebuild the toolbar and apply text size. */
    void reloadSettings() {
        if (toolbarRow != null) buildToolbar();
        if (web != null) web.getSettings().setTextZoom(Prefs.zoom(this));
    }

    private void toast(String s) {
        main.post(() -> Toast.makeText(this, s, Toast.LENGTH_SHORT).show());
    }

    @Override
    public void onDestroy() {
        instance = null;
        CookieManager.getInstance().flush();
        hidePopup();
        closeCrop();
        try { if (panel != null) wm.removeView(panel); } catch (Exception ignored) { }
        try { if (bubble != null) wm.removeView(bubble); } catch (Exception ignored) { }
        if (chooserCb != null) { chooserCb.onReceiveValue(null); chooserCb = null; }
        if (web != null) { web.destroy(); web = null; }
        panel = null;
        bubble = null;
        panelShown = false;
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
