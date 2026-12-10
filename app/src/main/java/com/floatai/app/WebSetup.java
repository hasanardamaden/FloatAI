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
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import java.util.Collections;

/** Shared WebView setup + the scripts we run inside the Gemini and Claude pages. */
public final class WebSetup {


    public interface PageListener { void onPageFinished(WebView view, String url); }

    /** CSS for e-ink, AI pages only: animations/transitions finish instantly (1 ms, so pages that
     *  wait for "animation finished" events still work), no smooth scrolling. */
    private static final String EINK_CSS =
            "*,*::before,*::after{animation-duration:1ms!important;animation-delay:0s!important;"
          + "animation-iteration-count:1!important;transition-duration:1ms!important;"
          + "transition-delay:0s!important;scroll-behavior:auto!important;caret-color:#000!important}"
          + "::-webkit-scrollbar{width:10px}::-webkit-scrollbar-thumb{background:#000}";

    private static final String INJECT_CSS_JS =
            "(function(){var h=location.hostname;if(h!=='gemini.google.com'&&h!=='claude.ai')return;"
          + "if(document.getElementById('floatai-eink'))return;"
          + "var s=document.createElement('style');s.id='floatai-eink';"
          + "s.textContent=" + jsString(EINK_CSS) + ";"
          + "(document.head||document.documentElement).appendChild(s);})();";

    /**
     * Keeps the Claude page working while its window is closed: the page is told it's still on
     * screen, and screen-update callbacks (requestAnimationFrame) also run without a screen. A fully
     * hidden page stops those, and Claude's sending waits for them (it sent only once you looked).
     */
    static final String AWAKE_JS =
            "(function(){if(location.hostname!=='claude.ai'||window.__floataiAwake)return;window.__floataiAwake=1;"
            + "try{var hd=Object.getOwnPropertyDescriptor(Document.prototype,'hidden');"
            + "function hidden(){try{return hd.get.call(document);}catch(e){return false;}}"
            + "Object.defineProperty(document,'hidden',{configurable:true,get:function(){return false;}});"
            + "Object.defineProperty(document,'visibilityState',{configurable:true,get:function(){return 'visible';}});"
            + "function stop(e){e.stopImmediatePropagation();}"
            + "window.addEventListener('visibilitychange',stop,true);document.addEventListener('visibilitychange',stop,true);"
            + "var raf=window.requestAnimationFrame.bind(window),caf=window.cancelAnimationFrame.bind(window),n=0,map={};"
            + "window.requestAnimationFrame=function(cb){var id=++n,e={};map[id]=e;"
            + "e.r=raf(function(ts){if(map[id]===e){delete map[id];clearTimeout(e.t);cb(ts);}});"
            + "e.t=setTimeout(function(){if(map[id]===e){delete map[id];caf(e.r);cb(performance.now());}},hidden()?50:250);"
            + "return id;};"
            + "window.cancelAnimationFrame=function(id){var e=map[id];if(e){delete map[id];caf(e.r);clearTimeout(e.t);}};"
            + "}catch(x){}})();";

    /** Shared-pictures / prompt job, run in the page: see {@link #jobJs}. */
    private static final String JOB_FN =
            "function(S,id,files,text,send,o){"
            + "var slot='__floataiJob_'+o.slot;"
            + "if(location.hostname!==S.host||window[slot]===id)return;"
            + "window[slot]=id;var B=FloatAIBridge;"
            + "function report(r){if(live())B[o.cb](r);}"
            + "function live(){return window[slot]===id;}"
            + "function clean(t){return (t||'').replace(/\\s+/g,' ').trim();}"
            + "function ed(){for(var i=0;i<S.ed.length;i++){var e=document.querySelector(S.ed[i]);if(e)return e;}return null;}"
            + "function prev(){var n=document.querySelectorAll(S.prev).length;var e=ed();var box=e&&e.closest(S.box);"
            + "if(box)n+=box.querySelectorAll('img,[class*=\"file-preview\"],[class*=\"attachment\"],[data-testid*=\"thumbnail\"]').length;return n;}"
            + "function sendBtn(){for(var i=0;i<S.send.length;i++){var b=document.querySelector(S.send[i]);if(b)return b;}return null;}"
            + "function blob(f){var bin=atob(f[0]),a=new Uint8Array(bin.length);for(var k=0;k<bin.length;k++)a[k]=bin.charCodeAt(k);return new File([a],f[2],{type:f[1],lastModified:Date.now()});}"
            + "function hasText(){var e=ed();if(!e)return false;var v=e.tagName==='TEXTAREA'?e.value:(e.innerText||e.textContent);return clean(v).indexOf(clean(text).slice(0,24))>=0;}"
            + "function type(k,cb){if(!live())return;if(!text||hasText()){cb(true);return;}var e=ed();if(!e){cb(false);return;}"
            + "try{e.focus();var s=window.getSelection();s.selectAllChildren(e);s.collapseToEnd();"
            + "if(k===0){document.execCommand('insertText',false,text);}"
            + "else if(k===1){var dt=new DataTransfer();dt.setData('text/plain',text);e.dispatchEvent(new ClipboardEvent('paste',{clipboardData:dt,bubbles:true,cancelable:true}));}"
            + "else{text.split('\\n').forEach(function(l){var p=document.createElement('p');if(l)p.textContent=l;else p.appendChild(document.createElement('br'));e.appendChild(p);});"
            + "e.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:text}));}}catch(x){}"
            + "setTimeout(function(){if(hasText())cb(true);else if(k<2)type(k+1,cb);else cb(false);},400);}"
            + "var tries=0,last=null,stable=0,need=o.wait?3:0;"
            + "(function wait(){if(!live())return;var e=ed();"
            + "if(e&&e===last&&document.readyState==='complete')stable++;else{stable=0;last=e;}"
            + "if(!e||stable<need){if(++tries>120){report('noeditor');return;}setTimeout(wait,500);return;}"
            + "var i=0,ok=0;"
            + "function next(){if(!live())return;if(i>=files.length){setTimeout(finish,files.length?600:0);return;}var file;try{file=blob(files[i++]);}catch(err){next();return;}paste(file,1);}"
            + "function paste(file,attempt){if(!live())return;var e=ed();if(!e){setTimeout(function(){paste(file,attempt);},500);return;}"
            + "var before=prev();"
            + "try{var dt=new DataTransfer();dt.items.add(file);e.focus();e.dispatchEvent(new ClipboardEvent('paste',{clipboardData:dt,bubbles:true,cancelable:true}));}catch(err){next();return;}"
            + "var n=0;(function c(){if(!live())return;if(prev()>before){ok++;setTimeout(next,400);return;}"
            + "if(++n>32){if(attempt<3)paste(file,attempt+1);else setTimeout(next,300);return;}setTimeout(c,250);})();}"
            + "function finish(){if(!live())return;var all=ok===files.length;"
            + "type(0,function(typed){if(!live())return;"
            + "if(!all){report('unknown');return;}"
            + "if(text&&!typed){report('notext');return;}"
            + "if(!send){report(text?'ready':(files.length?'attached':'typed'));return;}"
            + "var n=0,fixes=0;(function w(){if(!live())return;var b=sendBtn();"
            + "if(b&&!b.disabled&&b.getAttribute('aria-disabled')!=='true'){"
            + "if(text&&!hasText()){if(++fixes>3){report('notext');return;}type(0,function(){setTimeout(w,300);});return;}"
            + "b.click();report('sent');return;}"
            + "if(++n>300){report('nosend');return;}setTimeout(w,300);})();});}"
            + "next();})();}";

    /** Answer watcher, run in the page: see {@link #watchJs}. */
    private static final String WATCH_FN =
            "function(S){"
            + "if(location.hostname!==S.host||window.__floataiWatch4)return;"
            + "window.__floataiWatch4=1;"
            + "var B=FloatAIBridge,last=-1,active=false,changed=0,sawStop=false,said='',saidAt=0,doneKey=null;"
            + "function clean(t){return (t||'').replace(/\\s+/g,' ').trim();}"
            + "function resp(){var r=document.querySelectorAll(S.resp);return r.length?r[r.length-1]:null;}"
            + "function answer(el){if(!el)return '';var m=el.querySelectorAll(S.answer);var c=(m.length?m[m.length-1]:el).cloneNode(true);"
            + "var th=c.querySelectorAll(S.thoughts);for(var i=0;i<th.length;i++)th[i].remove();return clean(c.textContent);}"
            + "function stopShown(){return !!document.querySelector(S.stop);}"
            + "function key(a){return (a||'').slice(0,120);}"
            + "setInterval(function(){"
            + "var el=resp(),len=el?el.textContent.length:0,now=Date.now(),stop=stopShown(),ans=answer(el);"
            + "if(last<0){last=len;doneKey=key(ans);return;}"
            + "if(len!==last){if(active||(len>last&&key(ans)!==doneKey)){changed=now;if(!active){active=true;B.state('start','');}}last=len;}"
            + "if(stop){sawStop=true;changed=now;if(!active){active=true;B.state('start','');}}"
            + "if(!active)return;"
            + "var quiet=now-changed;"
            + "if(!stop&&((ans&&quiet>(sawStop?2500:6000))||quiet>90000)){active=false;said='';var was=sawStop;sawStop=false;"
            + "if(ans&&key(ans)===doneKey&&!was){B.state('idle','');return;}"
            + "doneKey=key(ans);B.state('done',(ans||clean(el?el.textContent:'')).slice(0,220));return;}"
            + "if(now-saidAt>=4000){var p=ans&&key(ans)!==doneKey?'Writing the answer…':clean(el?el.textContent:'').replace(/\\b(Show|Hide) thinking\\b|Thought process/ig,'').trim();"
            + "if(p.length>110)p='…'+p.slice(-110);"
            + "if(p&&p!==said){said=p;saidAt=now;B.state('progress',p);}}"
            + "},1000);}";

    /**
     * Watches the last answer and tells the app (FloatAIBridge.state): start; progress (what the AI
     * is doing, e.g. its thinking line, at most every 4 s); done (the start of the answer itself,
     * without the thinking). Done only once it has stopped (its Stop button is gone) and nothing new
     * came for a moment, so a pause while thinking isn't taken for the answer.
     */
    static String watchJs(Site site) {
        return "(" + WATCH_FN + ")(" + site.js + ");";
    }

    static final String IS_TYPING_JS =
            "(function(){var a=document.activeElement;return !!a&&(a.isContentEditable"
          + "||a.tagName==='TEXTAREA'||(a.tagName==='INPUT'&&a.type!=='file'));})()";

    private WebSetup() { }

    /**
     * The job script: waits for the message box ([wait]: a page that may still be starting must
     * have finished loading and kept the same box for 1.5 s), pastes the files one after another
     * (a picture that doesn't show up within 8 s is pasted again, 3 tries), puts [text] in and checks
     * it's there (typing, else pasting, else writing it in), and if [send] and every picture showed up,
     * presses Send as soon as allowed (waits for uploads, up to 90 s), putting the prompt back first
     * if the box lost it meanwhile. Safe to run again and again: it runs once per page for [id], in
     * its [slot] ("share" / "compose"), and stops if a newer job started there.
     * files: {base64, mime, name}. Reports through FloatAIBridge.[cb](...):
     * sent / ready / attached / typed / unknown / notext / nosend / noeditor.
     */
    static String jobJs(Site site, int id, java.util.List<String[]> files, String text, boolean send,
                        String slot, String cb, boolean wait) {
        StringBuilder arr = new StringBuilder("[");
        for (int i = 0; i < files.size(); i++) {
            String[] f = files.get(i);
            if (i > 0) arr.append(',');
            arr.append("[\"").append(f[0]).append("\",").append(jsString(f[1])).append(',')
               .append(jsString(f[2])).append(']');
        }
        arr.append(']');
        return "(" + JOB_FN + ")(" + site.js + "," + id + "," + arr + "," + (text == null ? "null" : jsString(text))
                + "," + send + ",{slot:" + jsString(slot) + ",cb:" + jsString(cb) + ",wait:" + wait + "});";
    }

    /** Pictures shared to Float AI (re-run until it reports through shareResult). */
    static String shareJs(Site site, int id, java.util.List<String[]> files, String text, boolean send) {
        return jobJs(site, id, files, text, send, "share", "shareResult", true);
    }

    /** A screenshot (optional) with a prompt (optional), sent (optional); reports through result. */
    static String composeJs(Site site, String b64, String mime, String name, String text, boolean send) {
        java.util.List<String[]> files = new java.util.ArrayList<>();
        if (b64 != null) files.add(new String[]{b64, mime == null ? "image/jpeg" : mime, name == null ? "screenshot.jpg" : name});
        return jobJs(site, nextId(), files, text, send, "compose", "result", false);
    }

    /** Pastes picked files; reports 'attached' or 'unknown' through result. */
    static String attachFilesJs(Site site, java.util.List<String[]> files) {
        return jobJs(site, nextId(), files, null, false, "compose", "result", false);
    }

    private static int lastId = 0;
    /** A new job number (a page runs each job number once). */
    static synchronized int nextId() { return ++lastId; }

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

        // Claude: keep working when the window is closed (before the page's own scripts, where
        // supported; also at every page start below).
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                WebViewCompat.addDocumentStartJavaScript(w, AWAKE_JS, Collections.singleton("https://claude.ai"));
            } catch (Exception ignored) { }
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
                if (Site.inside(host)) return false; // stay inside (the AI sites and their sign-in)
                // Other links (sources the AI cites) open in the normal browser.
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW, u);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    view.getContext().startActivity(i);
                } catch (Exception ignored) { }
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                view.evaluateJavascript(AWAKE_JS, null);
                view.evaluateJavascript(INJECT_CSS_JS, null);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript(AWAKE_JS, null);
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
