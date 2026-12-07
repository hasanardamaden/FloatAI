package com.floatai.app;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.webkit.CookieManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    static final String PREFS = "floatai";
    static final String K_ZOOM = "text_zoom";

    private static final int REQ_CAPTURE = 11;
    private static final int REQ_NOTIF = 12;

    private EditText zoomEdit;
    private TextView status;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        int pad = dp(16);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(Color.WHITE);

        root.addView(text("Float AI", 26, true));
        root.addView(text("Gemini (your own account and subscription) in a floating window over your book. "
                + "Tap outside the window and your book gets the touches and the keyboard back.", 16, false));

        root.addView(label("1. Sign in to Gemini (only once)"));
        Button signIn = button("Sign in to Gemini");
        signIn.setOnClickListener(v -> startActivity(new Intent(this, SignInActivity.class)));
        root.addView(signIn);

        root.addView(label("2. Allow \"Display over other apps\""));
        Button overlay = button("Open overlay permission");
        overlay.setOnClickListener(v -> startActivity(new Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))));
        root.addView(overlay);

        root.addView(label("3. Start. When Android asks to share your screen, choose \"Entire screen\" "
                + "(that's what lets the Shot button see your page)."));
        Button start = button("START FLOATING GEMINI");
        start.setTypeface(null, Typeface.BOLD);
        start.setOnClickListener(v -> startAssistant());
        root.addView(start);

        Button stop = button("Stop");
        stop.setOnClickListener(v -> {
            Intent i = new Intent(this, OverlayService.class);
            i.setAction(OverlayService.ACTION_STOP);
            startService(i);
        });
        root.addView(stop);

        status = text("", 15, false);
        root.addView(status);

        root.addView(label("Text size in the window (%)"));
        LinearLayout zoomRow = new LinearLayout(this);
        zoomEdit = new EditText(this);
        zoomEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        zoomEdit.setText(String.valueOf(prefs(this).getInt(K_ZOOM, 100)));
        zoomRow.addView(zoomEdit, new LinearLayout.LayoutParams(0, -2, 1));
        Button save = button("Save");
        save.setOnClickListener(v -> {
            int z = 100;
            try { z = Math.max(50, Math.min(250, Integer.parseInt(zoomEdit.getText().toString().trim()))); }
            catch (Exception ignored) { }
            prefs(this).edit().putInt(K_ZOOM, z).apply();
            toast("Saved. Restart the floating window to apply.");
        });
        zoomRow.addView(save);
        root.addView(zoomRow);

        root.addView(label("How to use"));
        root.addView(text(
                "• Tap the round AI bubble to show/hide Gemini. Drag the bubble or the window's top bar to move them.\n"
              + "• Shot (or long-press the bubble): hides the window, captures your screen and puts the picture "
              + "into Gemini's message box. Type your question and send.\n"
              + "• If the picture doesn't appear, tap Gemini's + / upload button: the screenshot is picked automatically.\n"
              + "• Size: window height. New: new chat. —: back to bubble. ✕: quit.\n"
              + "• Choose your model (e.g. Neon) in Gemini's own model menu, like on the website.", 15, false));

        root.addView(label("Boox tips"));
        root.addView(text(
                "• Long-press the Float AI icon → App optimization (or Freeze settings): don't freeze it, "
              + "or the bubble disappears.\n"
              + "• In App optimization you can also set the refresh mode for Float AI: Balanced or Fast "
              + "makes scrolling the answer smoother; tap the screen's refresh button to clear ghosting.", 15, false));

        Button signOut = button("Sign out (clear Google cookies)");
        signOut.setOnClickListener(v -> {
            CookieManager.getInstance().removeAllCookies(null);
            CookieManager.getInstance().flush();
            toast("Signed out");
        });
        root.addView(signOut);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.WHITE);
        sv.addView(root);
        setContentView(sv);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (status != null) {
            status.setText(Settings.canDrawOverlays(this)
                    ? "Overlay permission: OK" : "Overlay permission: NOT granted yet (step 2)");
        }
    }

    private void startAssistant() {
        if (!Settings.canDrawOverlays(this)) { toast("Allow \"Display over other apps\" first (step 2)"); return; }
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != REQ_CAPTURE) return;
        if (result != RESULT_OK || data == null) {
            toast("Screen sharing was refused, so Shot can't work. Tap Start again and allow it.");
            return;
        }
        Intent i = new Intent(this, OverlayService.class);
        i.setAction(OverlayService.ACTION_START);
        i.putExtra(OverlayService.EXTRA_CODE, result);
        i.putExtra(OverlayService.EXTRA_DATA, data);
        startForegroundService(i);
        moveTaskToBack(true);
    }

    // --- small UI helpers ---
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView text(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(Color.BLACK);
        if (bold) t.setTypeface(null, Typeface.BOLD);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    private TextView label(String s) {
        TextView t = text(s, 16, true);
        t.setPadding(0, dp(18), 0, dp(2));
        return t;
    }

    private Button button(String s) {
        Button btn = new Button(this);
        btn.setText(s);
        btn.setAllCaps(false);
        return btn;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
