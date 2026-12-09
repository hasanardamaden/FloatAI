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

/** Shared WebView setup + the scripts we run inside the Gemini page. */
public final class WebSetup {

    public static final String GEMINI_URL = "https://gemini.google.com/app";

    public interface PageListener { void onPageFinished(WebView view, String url); }

    /** CSS for e-ink, Gemini page only: animations/transitions finish instantly (1 ms, so pages that
     *  wait for "animation finished" events still work), no smooth scrolling. */
    private static final String EINK_CSS =
            "*,*::before,*::after{animation-duration:1ms!important;animation-delay:0s!important;"
          + "animation-iteration-count:1!important;transition-duration:1ms!important;"
          + "transition-delay:0s!important;scroll-behavior:auto!important;caret-color:#000!important}"
          + "::-webkit-scrollbar{width:10px}::-webkit-scrollbar-thumb{background:#000}";

    private static final String INJECT_CSS_JS =
            "(function(){if(location.hostname!=='gemini.google.com')return;"
          + "if(document.getElementById('floatai-eink'))return;"
          + "var s=document.createElement('style');s.id='floatai-eink';"
          + "s.textContent=" + jsString(EINK_CSS) + ";"
          + "(document.head||document.documentElement).appendChild(s);})();";

    /** Watches the last answer; tells the app when Gemini starts and finishes writing. */
    static final String WATCH_JS =
            "(function(){if(location.hostname!=='gemini.google.com'||window.__floataiWatch)return;"
          + "window.__floataiWatch=1;var last=-1,gen=false,changed=0;"
          + "setInterval(function(){"
          + "var r=document.querySelectorAll('model-response');var el=r[r.length-1];"
          + "var len=el?el.textContent.length:0,now=Date.now();"
          + "if(len!==last){if(last>=0&&len>last){changed=now;if(!gen){gen=true;FloatAIBridge.state('start','');}}last=len;}"
          + "else if(gen&&now-changed>2500){gen=false;"
          + "FloatAIBridge.state('done',(el?el.textContent:'').replace(/\\s+/g,' ').trim().slice(0,90));}"
          + "},1000);})();";

    static final String IS_TYPING_JS =
            "(function(){var a=document.activeElement;return !!a&&(a.isContentEditable"
          + "||a.tagName==='TEXTAREA'||(a.tagName==='INPUT'&&a.type!=='file'));})()";

    private WebSetup() { }

    /**
     * Builds the script that pastes an attachment (optional), types the prompt (optional)
     * and presses Send (optional). Reports back through FloatAIBridge.result(...).
     */
    static String composeJs(String b64, String mime, String name, String text, boolean send) {
        return "(function(b64,mime,name,text,send){var B=FloatAIBridge;"
             + "function ed(){return document.querySelector('rich-textarea .ql-editor')"
             + "||document.querySelector('div[contenteditable=\"true\"]')||document.querySelector('textarea');}"
             + "function prev(){return document.querySelectorAll('img[src^=\"blob:\"],img[src^=\"data:image\"],"
             + "uploader-file-preview,.file-preview-container > *').length;}"
             + "function sendBtn(){return document.querySelector('button.send-button')"
             + "||document.querySelector('button[aria-label*=\"Send\" i]')"
             + "||document.querySelector('button[aria-label*=\"G\\u00f6nder\" i]');}"
             + "var e=ed();if(!e){B.result('noeditor');return;}"
             + "function step2(okSend){"
             + "if(text){e.focus();var s=window.getSelection();s.selectAllChildren(e);s.collapseToEnd();"
             + "document.execCommand('insertText',false,text);}"
             + "if(!send||!okSend){B.result(b64?(okSend?'attached':'unknown'):'typed');return;}"
             + "var n=0;(function w(){var b=sendBtn();"
             + "if(b&&!b.disabled&&b.getAttribute('aria-disabled')!=='true'){b.click();B.result('sent');return;}"
             + "if(++n>60){B.result('nosend');return;}setTimeout(w,300);})();}"
             + "if(!b64){step2(true);return;}"
             + "try{var bin=atob(b64),arr=new Uint8Array(bin.length);"
             + "for(var i=0;i<bin.length;i++)arr[i]=bin.charCodeAt(i);"
             + "var f=new File([arr],name,{type:mime,lastModified:Date.now()});"
             + "var dt=new DataTransfer();dt.items.add(f);var before=prev();e.focus();"
             + "e.dispatchEvent(new ClipboardEvent('paste',{clipboardData:dt,bubbles:true,cancelable:true}));"
             + "var n=0;(function c(){if(prev()>before){setTimeout(function(){step2(true);},500);return;}"
             + "if(++n>20){step2(false);return;}setTimeout(c,250);})();"
             + "}catch(err){B.result('error:'+err.message);}"
             + "})(" + (b64 == null ? "null" : "\"" + b64 + "\"") + ","
             + jsString(mime == null ? "image/jpeg" : mime) + ","
             + jsString(name == null ? "screenshot.jpg" : name) + ","
             + (text == null ? "null" : jsString(text)) + "," + send + ");";
    }

    /**
     * Pastes several files into the message box, one after another (each waits for the previous
     * one to show up). files: {base64, mime, name}. Reports 'attached' or 'unknown'.
     */
    static String attachFilesJs(java.util.List<String[]> files) {
        StringBuilder arr = new StringBuilder("[");
        for (int i = 0; i < files.size(); i++) {
            String[] f = files.get(i);
            if (i > 0) arr.append(',');
            arr.append("[\"").append(f[0]).append("\",").append(jsString(f[1])).append(',')
               .append(jsString(f[2])).append(']');
        }
        arr.append(']');
        return "(function(files){var B=FloatAIBridge;"
             + "function ed(){return document.querySelector('rich-textarea .ql-editor')"
             + "||document.querySelector('div[contenteditable=\"true\"]')||document.querySelector('textarea');}"
             + "function prev(){return document.querySelectorAll('img[src^=\"blob:\"],img[src^=\"data:image\"],"
             + "uploader-file-preview,.file-preview-container > *').length;}"
             + "var e=ed();if(!e){B.result('noeditor');return;}"
             + "var i=0,ok=0;"
             + "function next(){if(i>=files.length){B.result(ok===files.length?'attached':'unknown');return;}"
             + "var f=files[i++];try{var bin=atob(f[0]),a=new Uint8Array(bin.length);"
             + "for(var k=0;k<bin.length;k++)a[k]=bin.charCodeAt(k);"
             + "var file=new File([a],f[2],{type:f[1],lastModified:Date.now()});"
             + "var dt=new DataTransfer();dt.items.add(file);var before=prev();e.focus();"
             + "e.dispatchEvent(new ClipboardEvent('paste',{clipboardData:dt,bubbles:true,cancelable:true}));"
             + "var n=0;(function c(){if(prev()>before){ok++;setTimeout(next,300);return;}"
             + "if(++n>16){setTimeout(next,300);return;}setTimeout(c,250);})();"
             + "}catch(err){next();}}"
             + "next();})(" + arr + ");";
    }

    /**
     * For pictures shared to Float AI. Safe to run again and again (the app re-runs it on every
     * page load and every few seconds until it reports back): it only works on Gemini's page,
     * runs once per page for job [id], and stops if a newer job started.
     * 1. Waits (up to a minute) until the page has finished loading and the message box has
     *    stayed the same for 1.5 s: pictures pasted while Gemini is still starting are lost.
     * 2. Pastes the files one after another; a picture that doesn't show up within 8 s is pasted
     *    again (up to 3 tries).
     * 3. Types [text] (optional) and, if [send] and every picture showed up, presses Send as soon
     *    as Gemini allows it (it waits for uploads; up to 90 s).
     * Reports through FloatAIBridge.shareResult(...): sent / ready / attached / unknown / nosend / noeditor.
     */
    static String shareJs(int id, java.util.List<String[]> files, String text, boolean send) {
        StringBuilder arr = new StringBuilder("[");
        for (int i = 0; i < files.size(); i++) {
            String[] f = files.get(i);
            if (i > 0) arr.append(',');
            arr.append("[\"").append(f[0]).append("\",").append(jsString(f[1])).append(',')
               .append(jsString(f[2])).append(']');
        }
        arr.append(']');
        return "(function(id,files,text,send){"
             + "if(location.hostname!=='gemini.google.com'||window.__floataiShare===id)return;"
             + "window.__floataiShare=id;var B=FloatAIBridge;"
             + "function live(){return window.__floataiShare===id;}"
             + "function ed(){return document.querySelector('rich-textarea .ql-editor')"
             + "||document.querySelector('div[contenteditable=\"true\"]')||document.querySelector('textarea');}"
             // Attachment previews: the known ones anywhere, plus pictures/previews in the message area.
             + "function prev(){var n=document.querySelectorAll('img[src^=\"blob:\"],img[src^=\"data:image\"],"
             + "uploader-file-preview,.file-preview-container > *').length;var e=ed();"
             + "var box=e&&e.closest('input-area-v2,input-container,.input-area,.input-area-container,fieldset,form');"
             + "if(box)n+=box.querySelectorAll('img,[class*=\"file-preview\"],[class*=\"attachment\"]').length;return n;}"
             + "function sendBtn(){return document.querySelector('button.send-button')"
             + "||document.querySelector('button[aria-label*=\"Send\" i]')"
             + "||document.querySelector('button[aria-label*=\"G\\u00f6nder\" i]');}"
             + "function blob(f){var bin=atob(f[0]),a=new Uint8Array(bin.length);"
             + "for(var k=0;k<bin.length;k++)a[k]=bin.charCodeAt(k);"
             + "return new File([a],f[2],{type:f[1],lastModified:Date.now()});}"
             + "var tries=0,last=null,stable=0;"
             + "(function wait(){if(!live())return;var e=ed();"
             + "if(e&&e===last&&document.readyState==='complete')stable++;else{stable=0;last=e;}"
             + "if(stable<3){if(++tries>120){B.shareResult('noeditor');return;}setTimeout(wait,500);return;}"
             + "var i=0,ok=0;"
             + "function next(){if(!live())return;if(i>=files.length){setTimeout(finish,600);return;}"
             + "var file;try{file=blob(files[i++]);}catch(err){next();return;}paste(file,1);}"
             + "function paste(file,attempt){if(!live())return;var e=ed();"
             + "if(!e){setTimeout(function(){paste(file,attempt);},500);return;}"
             + "var before=prev();"
             + "try{var dt=new DataTransfer();dt.items.add(file);e.focus();"
             + "e.dispatchEvent(new ClipboardEvent('paste',{clipboardData:dt,bubbles:true,cancelable:true}));"
             + "}catch(err){next();return;}"
             + "var n=0;(function c(){if(!live())return;if(prev()>before){ok++;setTimeout(next,400);return;}"
             + "if(++n>32){if(attempt<3)paste(file,attempt+1);else setTimeout(next,300);return;}"
             + "setTimeout(c,250);})();}"
             + "function finish(){if(!live())return;var all=ok===files.length,e=ed();"
             + "if(text&&e){e.focus();var s=window.getSelection();s.selectAllChildren(e);s.collapseToEnd();"
             + "document.execCommand('insertText',false,text);}"
             + "if(!all){B.shareResult('unknown');return;}"
             + "if(!send){B.shareResult(text?'ready':'attached');return;}"
             + "var n=0;(function w(){if(!live())return;var b=sendBtn();"
             + "if(b&&!b.disabled&&b.getAttribute('aria-disabled')!=='true'){b.click();B.shareResult('sent');return;}"
             + "if(++n>300){B.shareResult('nosend');return;}setTimeout(w,300);})();}"
             + "next();})();"
             + "})(" + id + "," + arr + "," + (text == null ? "null" : jsString(text)) + "," + send + ");";
    }
        arr.append(']');
        return "(function(id,files,text,send){"
             + "if(location.hostname!=='gemini.google.com'||window.__floataiShare===id)return;"
             + "window.__floataiShare=id;var B=FloatAIBridge;"
             + "function live(){return window.__floataiShare===id;}"
             + "function ed(){return document.querySelector('rich-textarea .ql-editor')"
             + "||document.querySelector('div[contenteditable=\"true\"]')||document.querySelector('textarea');}"
             + "function prev(){return document.querySelectorAll('img[src^=\"blob:\"],img[src^=\"data:image\"],"
             + "uploader-file-preview,.file-preview-container > *').length;}"
             + "function sendBtn(){return document.querySelector('button.send-button')"
             + "||document.querySelector('button[aria-label*=\"Send\" i]')"
             + "||document.querySelector('button[aria-label*=\"G\\u00f6nder\" i]');}"
             + "var tries=0;(function wait(){if(!live())return;var e=ed();"
             + "if(!e){if(++tries>120){B.shareResult('noeditor');return;}setTimeout(wait,500);return;}"
             + "var i=0,ok=0;"
             + "function next(){if(!live())return;if(i>=files.length){setTimeout(finish,500);return;}"
             + "var f=files[i++];try{var bin=atob(f[0]),a=new Uint8Array(bin.length);"
             + "for(var k=0;k<bin.length;k++)a[k]=bin.charCodeAt(k);"
             + "var file=new File([a],f[2],{type:f[1],lastModified:Date.now()});"
             + "var dt=new DataTransfer();dt.items.add(file);var before=prev();e.focus();"
             + "e.dispatchEvent(new ClipboardEvent('paste',{clipboardData:dt,bubbles:true,cancelable:true}));"
             + "var n=0;(function c(){if(prev()>before){ok++;setTimeout(next,300);return;}"
             + "if(++n>20){setTimeout(next,300);return;}setTimeout(c,250);})();"
             + "}catch(err){next();}}"
             + "function finish(){if(!live())return;var all=ok===files.length;"
             + "if(text){e.focus();var s=window.getSelection();s.selectAllChildren(e);s.collapseToEnd();"
             + "document.execCommand('insertText',false,text);}"
             + "if(!all){B.shareResult('unknown');return;}"
             + "if(!send){B.shareResult(text?'ready':'attached');return;}"
             + "var n=0;(function w(){var b=sendBtn();"
             + "if(b&&!b.disabled&&b.getAttribute('aria-disabled')!=='true'){b.click();B.shareResult('sent');return;}"
             + "if(++n>60){B.shareResult('nosend');return;}setTimeout(w,300);})();}"
             + "next();})();"
             + "})(" + id + "," + arr + "," + (text == null ? "null" : jsString(text)) + "," + send + ");";
    }

    @SuppressLint("SetJavaScriptEnabled")
    public static void configure(WebView w, Context ctx, PageListener listener) {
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
        s.setTextZoom(Prefs.zoom(ctx));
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
                if (isGoogleHost(host)) return false; // stay inside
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
                if (listener != null) listener.onPageFinished(view, url);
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
                case '\r': b.append("\\r"); break;
                case ' ': b.append("\\u2028"); break;
                case ' ': b.append("\\u2029"); break;
                case '<': b.append("\\u003c"); break;
                default: b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
