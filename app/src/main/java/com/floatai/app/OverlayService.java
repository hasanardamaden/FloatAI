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
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

public class OverlayService extends Service {

    static final String ACTION_START = "start";
    static final String ACTION_STOP = "stop";
    static final String EXTRA_CODE = "code";
    static final String EXTRA_DATA = "data";
    private static final String CHANNEL = "floatai";
    private static final int NOTIF_ID = 1;
    private static final int MAX_HISTORY = 24;

    private WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());

    // windows
    private View bubble;
    private WindowManager.LayoutParams bubbleLp;
    private LinearLayout panel;
    private WindowManager.LayoutParams panelLp;
    private boolean panelShown = false;
    private boolean panelFocusable = false;
    private int sizeStep = 1; // 0 small, 1 medium, 2 large

    // panel widgets
    private TextView chatView;
    private ScrollView chatScroll;
    private EditText input;
    private TextView attachLabel;
    private Button sendBtn;

    // screen capture
    private MediaProjection projection;
    private VirtualDisplay vdisplay;
    private ImageReader reader;
    private HandlerThread captureThread;
    private final Object imgLock = new Object();
    private Image latestImage;
    private int capW, capH;

    // chat state
    private final List<GeminiClient.Turn> history = new ArrayList<>();
    private final SpannableStringBuilder transcript = new SpannableStringBuilder();
    private String pendingImage; // base64 JPEG waiting to be sent
    private boolean busy = false;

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
            @Override public void onStop() {
                main.post(() -> releaseCapture());
            }
        }, main);

        DisplayMetrics dm = getResources().getDisplayMetrics();
        android.graphics.Point size = new android.graphics.Point();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        wm.getDefaultDisplay().getRealSize(size);
        capW = size.x;
        capH = size.y;

        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 3);
        reader.setOnImageAvailableListener(r -> {
            Image img;
            try { img = r.acquireLatestImage(); } catch (Exception e) { return; }
            if (img == null) return;
            synchronized (imgLock) {
                if (latestImage != null) latestImage.close();
                latestImage = img;
            }
        }, capHandler);

        vdisplay = projection.createVirtualDisplay("floatai", capW, capH, dm.densityDpi,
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
        if (vdisplay == null) {
            toast("Screen capture is off. Stop and start again from the app, and choose Entire screen.");
            return;
        }
        final boolean wasPanel = panelShown;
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
            // The virtual display only produces frames when the screen changes; wait a little more.
            main.postDelayed(() -> grabFrame(wasPanel, attempt + 1), 250);
            return;
        }
        bubble.setVisibility(View.VISIBLE);
        if (wasPanel) panel.setVisibility(View.VISIBLE);
        if (bmp == null) {
            toast("Couldn't capture the screen. Try again.");
            return;
        }
        final Bitmap full = bmp;
        new Thread(() -> {
            String b64 = encode(full);
            main.post(() -> {
                pendingImage = b64;
                attachLabel.setText("[Screenshot attached] Type a question or just tap Send. (Tap here to remove it.)");
                attachLabel.setVisibility(View.VISIBLE);
                if (!panelShown) showPanel(true);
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

    private String encode(Bitmap bmp) {
        int maxSide = 1800;
        int w = bmp.getWidth(), h = bmp.getHeight();
        float scale = Math.min(1f, (float) maxSide / Math.max(w, h));
        Bitmap out = bmp;
        if (scale < 1f) {
            out = Bitmap.createScaledBitmap(bmp, Math.round(w * scale), Math.round(h * scale), true);
            bmp.recycle();
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        out.compress(Bitmap.CompressFormat.JPEG, 85, bos);
        out.recycle();
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
    }

    // ---------------------------------------------------------------- windows

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private static int overlayType() {
        return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
    }

    private GradientDrawable box(int fill, int strokeDp, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setStroke(dp(strokeDp), Color.BLACK);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private void createWindows() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        createBubble();
        createPanel();
    }

    private void createBubble() {
        TextView b = new TextView(this);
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
        bubbleLp = new WindowManager.LayoutParams(size, size, overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        bubbleLp.gravity = Gravity.TOP | Gravity.START;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        bubbleLp.x = dm.widthPixels - size - dp(8);
        bubbleLp.y = dm.heightPixels / 3;

        bubble.setOnTouchListener(new DragListener(bubbleLp, bubble, () -> {
            if (panelShown) hidePanel(); else showPanel(false);
        }));
        wm.addView(bubble, bubbleLp);
    }

    private Button headerButton(String label) {
        Button btn = new Button(this);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextSize(15);
        btn.setTextColor(Color.BLACK);
        btn.setBackground(box(Color.WHITE, 2, 6));
        btn.setMinWidth(0);
        btn.setMinimumWidth(0);
        btn.setMinHeight(0);
        btn.setMinimumHeight(0);
        btn.setPadding(dp(10), dp(6), dp(10), dp(6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(dp(3), 0, dp(3), 0);
        btn.setLayoutParams(lp);
        return btn;
    }

    private void createPanel() {
        int textSize = MainActivity.prefs(this).getInt(MainActivity.K_TEXT, 17);

        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(box(Color.WHITE, 3, 10));
        panel.setPadding(dp(6), dp(6), dp(6), dp(6));

        // header: drag area + buttons
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView grip = new TextView(this);
        grip.setText("≡ Gemini");
        grip.setTextSize(16);
        grip.setTypeface(null, Typeface.BOLD);
        grip.setTextColor(Color.BLACK);
        grip.setPadding(dp(6), dp(8), dp(6), dp(8));
        header.addView(grip, new LinearLayout.LayoutParams(0, -2, 1));
        Button shot = headerButton("Shot");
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

        View divider = new View(this);
        divider.setBackgroundColor(Color.BLACK);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, dp(2));
        dlp.setMargins(0, dp(4), 0, dp(4));
        panel.addView(divider, dlp);

        // chat transcript
        chatScroll = new ScrollView(this);
        chatScroll.setVerticalScrollBarEnabled(true);
        chatView = new TextView(this);
        chatView.setTextSize(textSize);
        chatView.setTextColor(Color.BLACK);
        chatView.setTextIsSelectable(true);
        chatView.setLineSpacing(0, 1.15f);
        chatView.setPadding(dp(4), dp(2), dp(4), dp(8));
        chatView.setText("Ask anything, or tap Shot to send what's on your screen.\n\n"
                + "Tap outside this window to go back to typing in your book.");
        chatScroll.addView(chatView);
        panel.addView(chatScroll, new LinearLayout.LayoutParams(-1, 0, 1));

        attachLabel = new TextView(this);
        attachLabel.setTextSize(14);
        attachLabel.setTextColor(Color.BLACK);
        attachLabel.setTypeface(null, Typeface.ITALIC);
        attachLabel.setPadding(dp(4), dp(4), dp(4), dp(4));
        attachLabel.setVisibility(View.GONE);
        attachLabel.setOnClickListener(v -> {
            pendingImage = null;
            attachLabel.setVisibility(View.GONE);
            toast("Screenshot removed");
        });
        panel.addView(attachLabel);

        // input row
        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        input = new EditText(this);
        input.setHint("Type your question…");
        input.setTextSize(textSize);
        input.setTextColor(Color.BLACK);
        input.setHintTextColor(Color.DKGRAY);
        input.setBackground(box(Color.WHITE, 2, 6));
        input.setPadding(dp(8), dp(8), dp(8), dp(8));
        input.setMaxLines(4);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setOnEditorActionListener((v, id, ev) -> {
            if (id == EditorInfo.IME_ACTION_SEND) { send(); return true; }
            return false;
        });
        // Become focusable only when the user taps the text box.
        input.setOnTouchListener((v, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_DOWN) setPanelFocusable(true);
            return false;
        });
        inputRow.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
        sendBtn = headerButton("Send");
        inputRow.addView(sendBtn);
        LinearLayout.LayoutParams irlp = new LinearLayout.LayoutParams(-1, -2);
        irlp.setMargins(0, dp(4), 0, 0);
        panel.addView(inputRow, irlp);

        // Touch outside the panel → give focus/keyboard back to the app underneath.
        panel.setOnTouchListener((v, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_OUTSIDE) setPanelFocusable(false);
            return false;
        });

        DisplayMetrics dm = getResources().getDisplayMetrics();
        panelLp = new WindowManager.LayoutParams(
                Math.round(dm.widthPixels * 0.9f), panelHeight(), overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;
        panelLp.x = Math.round(dm.widthPixels * 0.05f);
        panelLp.y = dp(40);
        panelLp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;

        header.setOnTouchListener(new DragListener(panelLp, panel, null));
        grip.setOnTouchListener(new DragListener(panelLp, panel, null));

        shot.setOnClickListener(v -> takeScreenshot());
        newChat.setOnClickListener(v -> {
            history.clear();
            transcript.clear();
            pendingImage = null;
            attachLabel.setVisibility(View.GONE);
            chatView.setText("New chat. Ask anything, or tap Shot.");
        });
        sizeBtn.setOnClickListener(v -> {
            sizeStep = (sizeStep + 1) % 3;
            panelLp.height = panelHeight();
            if (panelShown) wm.updateViewLayout(panel, panelLp);
        });
        minimize.setOnClickListener(v -> hidePanel());
        close.setOnClickListener(v -> stopSelf());
        sendBtn.setOnClickListener(v -> send());
    }

    private int panelHeight() {
        int h = getResources().getDisplayMetrics().heightPixels;
        float[] f = {0.28f, 0.42f, 0.62f};
        return Math.round(h * f[sizeStep]);
    }

    private void showPanel(boolean keepUnfocused) {
        if (panelShown) return;
        panelLp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        panelFocusable = false;
        wm.addView(panel, panelLp);
        panelShown = true;
        scrollToBottom();
    }

    private void hidePanel() {
        if (!panelShown) return;
        hideKeyboard();
        wm.removeView(panel);
        panelShown = false;
        panelFocusable = false;
    }

    private void setPanelFocusable(boolean focusable) {
        if (!panelShown || panelFocusable == focusable) return;
        panelFocusable = focusable;
        if (focusable) {
            panelLp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            wm.updateViewLayout(panel, panelLp);
            input.requestFocus();
            main.postDelayed(() -> {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
            }, 150);
        } else {
            hideKeyboard();
            input.clearFocus();
            panelLp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            wm.updateViewLayout(panel, panelLp);
        }
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (input != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
    }

    // ---------------------------------------------------------------- chat

    private void send() {
        if (busy) { toast("Still waiting for the answer…"); return; }
        String q = input.getText().toString().trim();
        String img = pendingImage;
        if (q.isEmpty() && img == null) return;
        if (q.isEmpty()) q = "Explain what is on this page. If there is a question or exercise, help me solve it step by step.";

        String key = MainActivity.prefs(this).getString(MainActivity.K_KEY, "");
        String model = MainActivity.prefs(this).getString(MainActivity.K_MODEL, MainActivity.DEFAULT_MODEL);

        if (history.isEmpty()) transcript.clear();
        appendBold("You" + (img != null ? " [screenshot]" : "") + ": ");
        transcript.append(q).append("\n\n");
        appendBold("Gemini: ");
        int thinkingStart = transcript.length();
        transcript.append("thinking…");
        chatView.setText(transcript);
        scrollToBottom();

        input.setText("");
        pendingImage = null;
        attachLabel.setVisibility(View.GONE);
        setPanelFocusable(false); // let the user keep studying while it answers
        busy = true;
        sendBtn.setText("…");

        history.add(new GeminiClient.Turn("user", q, img));
        while (history.size() > MAX_HISTORY) history.remove(0);
        // history must start with a user turn
        while (!history.isEmpty() && !"user".equals(history.get(0).role)) history.remove(0);
        final List<GeminiClient.Turn> snapshot = new ArrayList<>(history);

        new Thread(() -> {
            String answer;
            boolean ok;
            try {
                answer = GeminiClient.generate(key, model, snapshot);
                ok = true;
            } catch (Exception e) {
                answer = "Error: " + e.getMessage();
                ok = false;
            }
            final String a = answer;
            final boolean success = ok;
            main.post(() -> {
                busy = false;
                sendBtn.setText("Send");
                if (success) {
                    history.add(new GeminiClient.Turn("model", a, null));
                } else if (!history.isEmpty()) {
                    history.remove(history.size() - 1); // drop failed question
                }
                transcript.replace(thinkingStart, transcript.length(), a + "\n\n");
                chatView.setText(transcript);
                scrollToBottom();
            });
        }).start();
    }

    private void appendBold(String s) {
        int start = transcript.length();
        transcript.append(s);
        transcript.setSpan(new StyleSpan(Typeface.BOLD), start, transcript.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private void scrollToBottom() {
        if (chatScroll != null) chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void toast(String s) {
        main.post(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show());
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    public void onDestroy() {
        try { if (panelShown) wm.removeView(panel); } catch (Exception ignored) { }
        try { if (bubble != null) wm.removeView(bubble); } catch (Exception ignored) { }
        panelShown = false;
        bubble = null;
        releaseCapture();
        super.onDestroy();
    }

    /** Drags a window; treats a short touch without movement as a tap. */
    private class DragListener implements View.OnTouchListener {
        private final WindowManager.LayoutParams lp;
        private final View window;
        private final Runnable onTap;
        private int startX, startY;
        private float downX, downY;
        private boolean moved;

        DragListener(WindowManager.LayoutParams lp, View window, Runnable onTap) {
            this.lp = lp; this.window = window; this.onTap = onTap;
        }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startX = lp.x; startY = lp.y;
                    downX = e.getRawX(); downY = e.getRawY();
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
                    if (!moved && onTap != null) onTap.run();
                    return true;
                case MotionEvent.ACTION_OUTSIDE:
                    return false;
            }
            return false;
        }
    }
}
