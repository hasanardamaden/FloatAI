package com.floatai.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.Toast;

/**
 * AI websites full screen (also what you see in Boox split view), with the same toolbar as the
 * floating window. In split view, Shot captures the other half of the screen (your book).
 * Each AI has its own page; switching keeps the other one open.
 */
public class MainActivity extends Activity {

    static final String EXTRA_URL = "url";
    private static final int REQ_FILE = 21, REQ_NOTIF = 22, REQ_PHOTO = 23, REQ_DOC = 24;

    static MainActivity current;

    private WebView web;
    private FolderTools folders;
    private Site site;
    private final java.util.Map<String, WebView> webs = new java.util.HashMap<>();
    private android.widget.FrameLayout pages;
    private LinearLayout toolbarRow;
    private ValueCallback<Uri[]> fileCallback;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        current = this;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(View.OVER_SCROLL_NEVER);
        hs.setPadding(Toolbar.dp(this, 4), Toolbar.dp(this, 5), Toolbar.dp(this, 4), Toolbar.dp(this, 5));
        toolbarRow = new LinearLayout(this);
        toolbarRow.setOrientation(LinearLayout.HORIZONTAL);
        toolbarRow.setGravity(Gravity.CENTER_VERTICAL);
        hs.addView(toolbarRow, new ViewGroup.LayoutParams(-2, -2));
        root.addView(hs);
        Toolbar.build(this, toolbarRow, Toolbar.SCREEN, actions);

        View line = new View(this);
        line.setBackgroundColor(Color.BLACK);
        root.addView(line, new LinearLayout.LayoutParams(-1, Toolbar.dp(this, 2)));

        pages = new android.widget.FrameLayout(this);
        root.addView(pages, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);

        String url = getIntent().getStringExtra(EXTRA_URL);
        Site s = Site.forUrl(url);
        switchTo(s != null ? s : Site.get(Prefs.ai(this)), s != null ? url : null);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
    }

    /** Shows [s]'s page, creating it the first time ([url]: the page to open then); the other stays open. */
    private void switchTo(Site s, String url) {
        WebView w = webs.get(s.key);
        if (w == null) {
            w = makeWeb(s);
            webs.put(s.key, w);
            pages.addView(w, new android.widget.FrameLayout.LayoutParams(-1, -1));
            w.loadUrl(url != null ? url : s.url);
        }
        boolean changed = s != site;
        if (changed && folders != null) folders.pause();
        site = s;
        web = w;
        for (WebView o : webs.values()) o.setVisibility(o == w ? View.VISIBLE : View.INVISIBLE);
        if (changed) {
            Prefs.setAi(this, s.key);
            if (toolbarRow != null) Toolbar.build(this, toolbarRow, Toolbar.SCREEN, actions);
            if (folders != null && s.isChatGpt()) folders.resume();
        }
    }

    private WebView makeWeb(Site s) {
        WebView w = new WebView(this);
        WebSetup.configure(w, this, s, null);
        WebSetup.connect(w, s, new Bridge(s));
        w.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                Uri pending = Site.forUrl(v.getUrl()) == s ? FileUtil.takePending(s) : null;
                if (pending != null) {
                    cb.onReceiveValue(new Uri[]{pending});
                    return true;
                }
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                if (!FileUtil.startFirst(MainActivity.this, FileUtil.anyFileIntents(), REQ_FILE)) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        });
        return w;
    }

    private final Toolbar.Actions actions = new Toolbar.Actions() {
        @Override public void shot() { requestShot(false, -1); }
        @Override public void crop() { requestShot(true, -1); }
        @Override public void gallery() {
            if (!FileUtil.startFirst(MainActivity.this, FileUtil.photoIntents(), REQ_PHOTO)) toast("No photo picker found");
        }
        @Override public void doc() {
            if (!FileUtil.startFirst(MainActivity.this, FileUtil.docIntents(), REQ_DOC)) toast("No file picker found");
        }
        @Override public void folders() {
            if (site == null || !site.isChatGpt()) return;
            if (folders == null) folders = new FolderTools(MainActivity.this, false, web, toolbarRow);
            folders.open();
        }
        @Override public void prompt(int index) { runPrompt(index); }
        @Override public void newChat() {
            if (folders != null) folders.reset();
            web.loadUrl(site.url);
        }
        @Override public void ai(String key) { switchTo(Site.get(key), null); }
        @Override public String currentAi() { return site != null ? site.key : Prefs.ai(MainActivity.this); }
        @Override public void floatMode() { goFloating(); }
        @Override public void settings() { startActivity(new Intent(MainActivity.this, SettingsActivity.class)); }
        @Override public void size() { }
        @Override public void full() { }
        @Override public void hide() { }
        @Override public void close() { }
    };

    // ---------------------------------------------------------------- screenshots

    private boolean needOverlayPermission() {
        if (Settings.canDrawOverlays(this)) return false;
        toast("Allow \"Display over other apps\" for Float AI first.");
        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
        return true;
    }

    /**
     * Split view: capture the screen and leave out our own half.
     * Full screen: step aside, capture what's underneath, come back.
     */
    private void requestShot(boolean crop, int prompt) {
        if (needOverlayPermission()) return;
        boolean split = isInMultiWindowMode();
        Intent i = new Intent(this, LaunchActivity.class);
        i.putExtra(OverlayService.EXTRA_ACT, crop ? OverlayService.ACT_CROP : OverlayService.ACT_SHOT);
        i.putExtra(OverlayService.EXTRA_PROMPT, prompt);
        i.putExtra(OverlayService.EXTRA_TO_SCREEN, true);
        i.putExtra(OverlayService.EXTRA_SITE, site.key);
        i.putExtra(OverlayService.EXTRA_RETURN, !split);
        if (split) {
            View d = getWindow().getDecorView();
            int[] loc = new int[2];
            d.getLocationOnScreen(loc);
            i.putExtra(OverlayService.EXTRA_EXCLUDE,
                    new int[]{loc[0], loc[1], loc[0] + d.getWidth(), loc[1] + d.getHeight()});
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
        if (!split) moveTaskToBack(true);
    }

    private void runPrompt(int idx) {
        java.util.List<Prefs.Prompt> ps = Prefs.prompts(this);
        if (idx < 0 || idx >= ps.size()) return;
        Prefs.Prompt p = ps.get(idx);
        if (p.attach == Prefs.ATTACH_NONE) compose(null, null, null, p.text, p.autoSend);
        else requestShot(p.attach == Prefs.ATTACH_CROP, idx);
    }

    /** Pastes an attachment and/or types + sends a prompt in the AI page shown now. */
    void composeFor(Site target, String b64, String mime, String name, String text, boolean send) {
        if (target != site) { toast("AI changed. Take the screenshot again."); return; }
        compose(b64, mime, name, text, send);
    }

    private void compose(String b64, String mime, String name, String text, boolean send) {
        if (web == null || Site.forUrl(web.getUrl()) != site) {
            toast("Open the AI and finish signing in first.");
            return;
        }
        web.evaluateJavascript(WebSetup.composeJs(site, b64, mime, name, text, send), null);
    }

    private class Bridge implements WebSetup.Bridge {
        private final Site from;
        Bridge(Site from) { this.from = from; }

        @JavascriptInterface
        public void result(String r) { runOnUiThread(() -> OverlayService.showResult(MainActivity.this, from, r)); }

        @JavascriptInterface
        public void state(String kind, String snippet) { }
    }

    // ---------------------------------------------------------------- floating

    private void goFloating() {
        if (needOverlayPermission()) return;
        Intent i = new Intent(this, OverlayService.class);
        i.setAction(OverlayService.ACTION_RUN);
        i.putExtra(OverlayService.EXTRA_ACT, OverlayService.ACT_SHOW);
        i.putExtra(OverlayService.EXTRA_URL, web.getUrl());
        startForegroundService(i);
        moveTaskToBack(true);
    }

    // ---------------------------------------------------------------- results

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req == REQ_FILE) {
            if (fileCallback == null) return;
            Uri[] uris = null;
            if (result == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    uris = new Uri[n];
                    for (int k = 0; k < n; k++) uris[k] = data.getClipData().getItemAt(k).getUri();
                } else if (data.getData() != null) {
                    uris = new Uri[]{data.getData()};
                }
            }
            fileCallback.onReceiveValue(uris);
            fileCallback = null;
            return;
        }
        if ((req == REQ_PHOTO || req == REQ_DOC) && result == RESULT_OK) {
            java.util.List<Uri> uris = FileUtil.resultUris(data);
            if (uris.isEmpty()) return;
            Site target = site;
            new Thread(() -> {
                java.util.List<FileUtil.Picked> ps = FileUtil.copyAll(this, uris);
                java.util.List<String[]> files = new java.util.ArrayList<>();
                java.util.List<String> tooBig = new java.util.ArrayList<>();
                java.io.File firstBig = null;
                long total = 0;
                for (FileUtil.Picked p : ps) {
                    String b64 = total + p.file.length() <= 40L * 1024 * 1024 ? FileUtil.readBase64(p.file) : null;
                    if (b64 == null) { tooBig.add(p.name); if (firstBig == null) firstBig = p.file; continue; }
                    total += p.file.length();
                    files.add(new String[]{b64, p.mime, p.name});
                }
                final java.io.File big = firstBig;
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    if (site != target || Site.forUrl(web.getUrl()) != target) {
                        toast("Open the intended AI and select your files again.");
                        return;
                    }
                    if (ps.isEmpty()) { toast("Couldn't open that file."); return; }
                    if (big != null) {
                        FileUtil.setPending(this, big, site);
                        toast("Too large to paste: " + android.text.TextUtils.join(", ", tooBig)
                                + ". Use " + site.name + "'s own attach button: it's picked automatically.");
                    }
                    if (!files.isEmpty()) web.evaluateJavascript(WebSetup.attachFilesJs(site, files), null);
                });
            }).start();
        }
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String url = intent.getStringExtra(EXTRA_URL);
        Site s = Site.forUrl(url);
        if (s == null || pages == null) return;
        switchTo(s, url);
        if (!url.equals(web.getUrl())) web.loadUrl(url);
    }

    @Override
    protected void onResume() {
        super.onResume();
        current = this;
        for (WebView w : webs.values()) w.getSettings().setTextZoom(Prefs.zoom(this));
        Toolbar.build(this, toolbarRow, Toolbar.SCREEN, actions); // picks up Settings changes
        if (folders != null) folders.relabel();
    }

    // In split view the other app can have the focus while this chat stays on screen, so folders
    // follow onStart/onStop. Android 9 already pauses this half when you touch the other one.
    @Override
    protected void onStart() {
        super.onStart();
        if (folders != null && site != null && site.isChatGpt()) folders.resume();
    }

    @Override
    protected void onStop() {
        if (folders != null) folders.pause();
        super.onStop();
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else moveTaskToBack(true);
    }

    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush();
    }

    @Override
    protected void onDestroy() {
        if (current == this) current = null;
        if (folders != null) folders.destroy();
        for (WebView w : webs.values()) w.destroy();
        webs.clear();
        super.onDestroy();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
