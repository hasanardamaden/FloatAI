package com.floatai.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Collections;
import java.util.List;

public class MainActivity extends Activity {

    static final String PREFS = "floatai";
    static final String K_KEY = "api_key";
    static final String K_MODEL = "model";
    static final String K_TEXT = "text_size";
    static final String DEFAULT_MODEL = "gemini-flash-latest";

    private static final int REQ_CAPTURE = 11;
    private static final int REQ_NOTIF = 12;

    private EditText keyEdit, modelEdit, sizeEdit;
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

        TextView title = text("Float AI", 26, true);
        root.addView(title);
        root.addView(text("A floating Gemini window that stays on top of your book. "
                + "Tap outside it and your book/notes app gets the touches and the keyboard again.", 16, false));

        root.addView(label("1. Gemini API key (free at aistudio.google.com → Get API key)"));
        keyEdit = new EditText(this);
        keyEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        keyEdit.setSingleLine(true);
        keyEdit.setText(prefs(this).getString(K_KEY, ""));
        root.addView(keyEdit);

        root.addView(label("2. Model"));
        LinearLayout modelRow = new LinearLayout(this);
        modelEdit = new EditText(this);
        modelEdit.setSingleLine(true);
        modelEdit.setText(prefs(this).getString(K_MODEL, DEFAULT_MODEL));
        modelRow.addView(modelEdit, new LinearLayout.LayoutParams(0, -2, 1));
        Button pick = button("Pick…");
        pick.setOnClickListener(v -> pickModel());
        modelRow.addView(pick);
        root.addView(modelRow);

        root.addView(label("Text size in the floating window"));
        sizeEdit = new EditText(this);
        sizeEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        sizeEdit.setText(String.valueOf(prefs(this).getInt(K_TEXT, 17)));
        root.addView(sizeEdit);

        Button save = button("Save");
        save.setOnClickListener(v -> { saveSettings(); toast("Saved"); });
        root.addView(save);

        root.addView(label("3. Allow \"Display over other apps\""));
        Button overlay = button("Open overlay permission");
        overlay.setOnClickListener(v -> startActivity(new Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))));
        root.addView(overlay);

        root.addView(label("4. Start. Android asks to share your screen: choose \"Entire screen\". "
                + "That is what lets the Shot button capture the page."));
        Button start = button("START FLOATING ASSISTANT");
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

        root.addView(label("Tips"));
        root.addView(text(
                "• Tap the round AI bubble to open/close the window. Drag the bubble or the window's top bar to move it.\n"
              + "• Shot: hides the window, captures the screen, attaches it to your next question. Send with an empty box to just get an explanation.\n"
              + "• Size: cycles window height. New: starts a fresh chat. —: shrink to bubble. ✕: quit.\n"
              + "• Boox: in the Boox app settings for Float AI, allow it to run in background / don't freeze it, "
              + "otherwise the bubble may disappear.", 15, false));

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
                    ? "Overlay permission: OK" : "Overlay permission: NOT granted yet (step 3)");
        }
    }

    private void saveSettings() {
        int size = 17;
        try { size = Math.max(10, Math.min(40, Integer.parseInt(sizeEdit.getText().toString().trim()))); }
        catch (Exception ignored) { }
        String model = modelEdit.getText().toString().trim();
        if (model.startsWith("models/")) model = model.substring(7);
        if (model.isEmpty()) model = DEFAULT_MODEL;
        prefs(this).edit()
                .putString(K_KEY, keyEdit.getText().toString().trim())
                .putString(K_MODEL, model)
                .putInt(K_TEXT, size)
                .apply();
    }

    private void pickModel() {
        saveSettings();
        String key = prefs(this).getString(K_KEY, "");
        if (key.isEmpty()) { toast("Enter your API key first"); return; }
        toast("Loading models…");
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                List<String> models = GeminiClient.listModels(key);
                Collections.sort(models, Collections.reverseOrder());
                main.post(() -> {
                    if (models.isEmpty()) { toast("No models returned"); return; }
                    String[] arr = models.toArray(new String[0]);
                    new AlertDialog.Builder(this)
                            .setTitle("Choose a model (\"flash\" = fast & cheap)")
                            .setItems(arr, (d, which) -> {
                                modelEdit.setText(arr[which]);
                                saveSettings();
                            })
                            .show();
                });
            } catch (Exception e) {
                main.post(() -> toast("Error: " + e.getMessage()));
            }
        }).start();
    }

    private void startAssistant() {
        saveSettings();
        if (prefs(this).getString(K_KEY, "").isEmpty()) { toast("Enter your Gemini API key first"); return; }
        if (!Settings.canDrawOverlays(this)) { toast("Allow \"Display over other apps\" first (step 3)"); return; }
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != REQ_CAPTURE) return;
        if (result != RESULT_OK || data == null) {
            toast("Screen sharing was refused, so the assistant can't take screenshots. Tap Start again.");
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
        if (bold) t.setTypeface(null, android.graphics.Typeface.BOLD);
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
        btn.setGravity(Gravity.CENTER);
        return btn;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
