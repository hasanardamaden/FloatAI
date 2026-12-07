package com.floatai.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewFeature;

import java.util.Collections;

/** Shared WebView setup for the floating window and the sign-in screen. */
public final class WebSetup {

    public static final String GEMINI_URL = "https://gemini.google.com/app";

    /** CSS for e-ink, Gemini page only: animations/transitions finish instantly (1 ms, so pages that
     *  wait for "animation finished" events still work), no smooth scrolling. */
    private static final String EINK_CSS =
            "*,*::before,*::after{animation-duration:1ms!important;animation-delay:0s!important;"
          + "animation-iteration-count:1!important;transition-duration:1ms!important;"
          + "transition-delay:0s!important;scroll-behavior:auto!important;caret-color:#000!important}"
          + "html,body{-webkit-font-smoothing:antialiased}"
          + "p,li,span,div,td,th,h1,h2,h3,h4{text-shadow:none!important}"
          + "::-webkit-scrollbar{width:10px}::-webkit-scrollbar-thumb{background:#000}";

    private static final String INJECT_CSS_JS =
            "(function(){if(location.hostname!=='gemini.google.com')return;"
          + "if(document.getElementById('floatai-eink'))return;"
          + "var s=document.createElement('style');s.id='floatai-eink';"
          + "s.textContent=" + jsString(EINK_CSS) + ";"
          + "(document.head||document.documentElement).appendChild(s);})();";

    private WebSetup() { }

    @SuppressLint("SetJavaScriptEnabled")
    public static void configure(WebView w, Context ctx) {
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setSupportMultipleWindows(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(false);
        s.setTextZoom(MainActivity.prefs(ctx).getInt(MainActivity.K_ZOOM, 100));
        s.setUserAgentString(chromeLikeUserAgent(s.getUserAgentString()));

        // Light theme only: dark mode on e-ink is slower and ghosts more.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, false);
        }
        if (Build.VERSION.SDK_INT < 33 && WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
            //noinspection deprecation
            WebSettingsCompat.setForceDark(s, WebSettingsCompat.FORCE_DARK_OFF);
        }
        // Don't announce "this is an embedded app" to Google's sign-in page.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, Collections.emptySet());
        }

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(w, true);

        w.setBackgroundColor(Color.WHITE);
        w.setOverScrollMode(View.OVER_SCROLL_NEVER);
        w.setScrollbarFadingEnabled(false);
        w.setVerticalScrollBarEnabled(true);
        w.setHorizontalScrollBarEnabled(false);

        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                String scheme = u.getScheme() == null ? "" : u.getScheme();
                if (!scheme.equals("http") && !scheme.equals("https")) return true; // intent://, etc.
                String host = u.getHost() == null ? "" : u.getHost();
                if (isGoogleHost(host)) return false; // stay inside the window
                // Other links (sources Gemini cites) open in the normal browser.
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW, u);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    view.getContext().startActivity(i);
                } catch (Exception ignored) { }
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                view.evaluateJavascript(INJECT_CSS_JS, null);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript(INJECT_CSS_JS, null);
                CookieManager.getInstance().flush();
            }
        });
    }

    static boolean isGoogleHost(String host) {
        return host.equals("google.com") || host.endsWith(".google.com")
                || host.endsWith(".gstatic.com") || host.endsWith(".googleusercontent.com")
                || host.endsWith(".youtube.com") || host.matches("(.*\\.)?google\\.[a-z.]{2,6}");
    }

    /** Make the WebView look like normal Chrome so Google allows signing in. */
    static String chromeLikeUserAgent(String ua) {
        if (ua == null) return null;
        return ua.replace("; wv)", ")").replaceAll("Version/\\d+(\\.\\d+)* ", "");
    }

    static String jsString(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                default: b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
