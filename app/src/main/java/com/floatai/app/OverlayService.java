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
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;

public class OverlayService extends Service {

    static final String ACTION_START = "start";
    static final String ACTION_STOP = "stop";
    static final String EXTRA_CODE = "code";
    static final String EXTRA_DATA = "data";
    private static final String CHANNEL = "floatai";
    private static final int NOTIF_ID = 1;
    private static final long SHOT_VALID_MS = 5 * 60 * 1000;

    private WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Context ui;

    // windows
    private View bubble;
    private WindowManager.LayoutParams bubbleLp;
    private TouchLayout panel;
    private WindowManager.LayoutParams panelLp;
    private boolean panelShown = false;
    private boolean panelFocusable = false;
    private int sizeStep = 1; // 0 small, 1 medium, 2 large
    private WebView web;

    // screen capture
    private MediaProjection projection;
    private VirtualDisplay vdisplay;
    private ImageReader reader;
    private HandlerThread captureThread;
    private final Object imgLock = new Object();
    private Image latestImage;
    private boolean capturing = false;

    // last screenshot, offered to Gemini's upload button as a fallback
    private Uri pendingShot;
    private long pendingShotTime;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action)) {
            startInForeground();
            if (projection == null) {
                int code = intent.getIntExtra(EXTRA_CODE, 0);
                Intent data = intent.getParcelableExtra(EXTRA_DATA);
                try {
                    setupCapture(code, data);
                } catch (Exception e) {
                    toast("Screen capture unavailable: " + e.getMessage());
                }
            }
            if (bubble == null) createWindows();
        }
        return START_NOT_STICKY;
    }

    // ---------------------------------------------------------------- foreground

    private void startInForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Float AI", NotificationManager.IMPORTANCE_LOW));
        Intent stop = new Intent(this, OverlayService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE);
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(this, 2, open, PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("Float AI is running")
                .setContentText("Tap for settings")
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(null, "Stop", stopPi).build())
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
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

    /** Hide our windows, wait for the e-ink screen to redraw, grab the frame, show windows again. */
    private void takeScreenshot() {
        if (capturing) return;
        if (vdisplay == null) {
            toast("Screen capture is off. Stop, then Start again from the app and choose Entire screen.");
            return;
        }
        capturing = true;
        final boolean wasPanel = panelShown;
        setPanelFocusable(false);
        bubble.setVisibility(View.INVISIBLE);
        if (panelShown) panel.setVisibility(View.INVISIBLE);
        synchronized (imgLock) {
            if (latestImage != null) { latestImage.close(); latestImage = null; }
        }
        main.postDelayed(() -> grabFrame(wasPanel, 0), 900);
    }

    private void grabFrame(boolean wasPanel, int attempt) {
        Bitmap bmp = null;
        synchronized (imgLock) {
            if (latestImage != null) {
                try { bmp = imageToBitmap(latestImage); } catch (Exception ignored) { }
            }
        }
        if (bmp == null && attempt < 8) {
            // The capture only produces frames when the screen changes; give e-ink a bit longer.
            main.postDelayed(() -> grabFrame(wasPanel, attempt + 1), 250);
            return;
        }
        bubble.setVisibility(View.VISIBLE);
        if (wasPanel) panel.setVisibility(View.VISIBLE);
        if (bmp == null) {
            capturing = false;
            toast("Couldn't capture the screen. Try again.");
            return;
        }
        final Bitmap full = bmp;
        new Thread(() -> {
            String b64 = null;
            File f = new File(getCacheDir(), "screenshot.jpg");
            try {
                byte[] jpg = encodeJpeg(full);
                try (FileOutputStream fos = new FileOutputStream(f)) { fos.write(jpg); }
                b64 = Base64.encodeToString(jpg, Base64.NO_WRAP);
            } catch (Exception ignored) { }
            final String data = b64;
            main.post(() -> {
                capturing = false;
                if (data == null) { toast("Couldn't save the screenshot."); return; }
                pendingShot = Uri.fromFile(f);
                pendingShotTime = SystemClock.elapsedRealtime();
                if (!panelShown) showPanel();
                injectScreenshot(data);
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

    /** Puts the screenshot into Gemini's message box by simulating a paste of an image file. */
    private void injectScreenshot(String b64) {
        String js = "(function(b64){"
                + "function prev(){return document.querySelectorAll('img[src^=\"blob:\"],img[src^=\"data:image\"]').length;}"
                + "try{"
                + "var bin=atob(b64),arr=new Uint8Array(bin.length);"
                + "for(var i=0;i<bin.length;i++)arr[i]=bin.charCodeAt(i);"
                + "var file=new File([arr],'screenshot.jpg',{type:'image/jpeg',lastModified:Date.now()});"
                + "var dt=new DataTransfer();dt.items.add(file);"
                + "var ed=document.querySelector('rich-textarea .ql-editor')"
                + "||document.querySelector('[contenteditable=\"true\"]')||document.querySelector('textarea');"
                + "if(!ed){FloatAIBridge.result('noeditor');return;}"
                + "var before=prev();ed.focus();"
                + "ed.dispatchEvent(new ClipboardEvent('paste',{clipboardData:dt,bubbles:true,cancelable:true}));"
                + "var n=0;(function check(){"
                + "if(prev()>before){FloatAIBridge.result('ok');return;}"
                + "if(++n>16){FloatAIBridge.result('unknown');return;}"
                + "setTimeout(check,250);})();"
                + "}catch(e){FloatAIBridge.result('error:'+e.message);}"
                + "})(\"" + b64 + "\");";
        web.evaluateJavascript(js, null);
    }

    /** Receives the result of injectScreenshot from the page. */
    private class Bridge {
        @JavascriptInterface
        public void result(String r) {
            main.post(() -> {
                if ("ok".equals(r)) {
                    toast("Screenshot added. Type your question and send.");
                } else if ("noeditor".equals(r)) {
                    toast("Open a Gemini chat first, then tap Shot again (or tap Gemini's + → Upload).");
                } else {
                    toast("If you don't see the screenshot in the message box, tap Gemini's + → Upload: "
                            + "it will be picked automatically.");
                }
            });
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

        int size = dp(56);
        bubbleLp = new WindowManager.LayoutParams(size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        bubbleLp.gravity = Gravity.TOP | Gravity.START;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        bubbleLp.x = dm.widthPixels - size - dp(8);
        bubbleLp.y = dm.heightPixels / 3;

        bubble.setOnTouchListener(new DragListener(bubbleLp, bubble,
                () -> { if (panelShown) hidePanel(); else showPanel(); },
                this::takeScreenshot));
        wm.addView(bubble, bubbleLp);
    }

    private Button headerButton(String label) {
        Button btn = new Button(ui);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextSize(15);
        btn.setTextColor(Color.BLACK);
        btn.setBackground(box(Color.WHITE, 2, 6));
        btn.setMinWidth(0);
        btn.setMinimumWidth(0);
        btn.setMinHeight(0);
        btn.setMinimumHeight(0);
        btn.setStateListAnimator(null);
        btn.setPadding(dp(10), dp(6), dp(10), dp(6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(dp(3), 0, dp(3), 0);
        btn.setLayoutParams(lp);
        return btn;
    }

    private void createPanel() {
        panel = new TouchLayout(ui);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(box(Color.WHITE, 3, 10));
        panel.setPadding(dp(5), dp(5), dp(5), dp(5));

        LinearLayout header = new LinearLayout(ui);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView grip = new TextView(ui);
        grip.setText("≡ Gemini");
        grip.setTextSize(16);
        grip.setTypeface(null, Typeface.BOLD);
        grip.setTextColor(Color.BLACK);
        grip.setPadding(dp(6), dp(8), dp(6), dp(8));
        header.addView(grip, new LinearLayout.LayoutParams(0, -2, 1));
        Button shot = headerButton("Shot");
        shot.setTypeface(null, Typeface.BOLD);
        Button newChat = headerButton("New");
        Button sizeBtn = headerButton("Size");
        Button minimize = headerButton("—");
        Button close = headerButton("✕");
        header.addView(shot);
        header.addView(newChat);
        header.addView(sizeBtn);
        header.addView(minimize);
        header.addView(close);
        panel.addView(header);

        View divider = new View(ui);
        divider.setBackgroundColor(Color.BLACK);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, dp(2));
        dlp.setMargins(0, dp(4), 0, dp(2));
        panel.addView(divider, dlp);

        web = new WebView(ui);
        WebSetup.configure(web, this);
        web.addJavascriptInterface(new Bridge(), "FloatAIBridge");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                boolean fresh = pendingShot != null
                        && SystemClock.elapsedRealtime() - pendingShotTime < SHOT_VALID_MS;
                if (fresh) {
                    cb.onReceiveValue(new Uri[]{pendingShot});
                    pendingShot = null;
                } else {
                    cb.onReceiveValue(null);
                    toast("Tap Shot first: the screenshot is then uploaded here.");
                }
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

        DisplayMetrics dm = getResources().getDisplayMetrics();
        panelLp = new WindowManager.LayoutParams(
                Math.round(dm.widthPixels * 0.92f), panelHeight(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;
        panelLp.x = Math.round(dm.widthPixels * 0.04f);
        panelLp.y = dp(30);
        panelLp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;

        DragListener drag = new DragListener(panelLp, panel, null, null);
        header.setOnTouchListener(drag);
        grip.setOnTouchListener(drag);

        shot.setOnClickListener(v -> takeScreenshot());
        newChat.setOnClickListener(v -> web.loadUrl(WebSetup.GEMINI_URL));
        sizeBtn.setOnClickListener(v -> {
            sizeStep = (sizeStep + 1) % 3;
            panelLp.height = panelHeight();
            wm.updateViewLayout(panel, panelLp);
        });
        minimize.setOnClickListener(v -> hidePanel());
        close.setOnClickListener(v -> stopSelf());

        // The window always exists (so Gemini keeps answering while hidden);
        // hiding just makes it invisible and lets touches pass through.
        panel.setVisibility(View.GONE);
        wm.addView(panel, panelLp);
    }

    private int panelHeight() {
        int h = getResources().getDisplayMetrics().heightPixels;
        float[] f = {0.35f, 0.5f, 0.72f};
        return Math.round(h * f[sizeStep]);
    }

    private void showPanel() {
        if (panelShown) return;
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
        web.evaluateJavascript(
                "(function(){var a=document.activeElement;return !!a&&(a.isContentEditable"
              + "||a.tagName==='TEXTAREA'||(a.tagName==='INPUT'&&a.type!=='file'));})()",
                r -> {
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

    private void toast(String s) {
        main.post(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show());
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    public void onDestroy() {
        CookieManager.getInstance().flush();
        try { if (panel != null) wm.removeView(panel); } catch (Exception ignored) { }
        try { if (bubble != null) wm.removeView(bubble); } catch (Exception ignored) { }
        if (web != null) { web.destroy(); web = null; }
        panel = null;
        bubble = null;
        panelShown = false;
        releaseCapture();
        super.onDestroy();
    }

    /** Drags a window; a short touch is a tap, a still press of 0.6 s is a long press. */
    private class DragListener implements View.OnTouchListener {
        private final WindowManager.LayoutParams lp;
        private final View window;
        private final Runnable onTap, onLongPress;
        private int startX, startY;
        private float downX, downY;
        private long downTime;
        private boolean moved;

        DragListener(WindowManager.LayoutParams lp, View window, Runnable onTap, Runnable onLongPress) {
            this.lp = lp; this.window = window; this.onTap = onTap; this.onLongPress = onLongPress;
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
                        lp.x = Math.max(0, startX + Math.round(dx));
                        lp.y = Math.max(0, startY + Math.round(dy));
                        try { wm.updateViewLayout(window, lp); } catch (Exception ignored) { }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moved) {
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
