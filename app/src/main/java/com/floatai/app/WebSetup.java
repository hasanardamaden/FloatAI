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

    /**
     * Watches the last answer and tells the app: start; progress (what Gemini is doing, e.g. its
     * thinking line, at most every 4 s); done (the start of the answer itself, without the thinking).
     * Done only once Gemini has stopped (its Stop button is gone) and nothing new came for a moment,
     * so a pause while thinking isn't taken for the answer.
     */
    static final String WATCH_JS =
            "(function(){"
            + "if(location.hostname!=='gemini.google.com'||window.__floataiWatch2)return;"
            + "window.__floataiWatch2=1;"
            + "var B=FloatAIBridge,last=-1,active=false,changed=0,sawStop=false,said='',saidAt=0;"
            + "function clean(t){return (t||'').replace(/\\s+/g,' ').trim();}"
            + "function resp(){var r=document.querySelectorAll('model-response');return r.length?r[r.length-1]:null;}"
            + "function answer(el){if(!el)return '';var m=el.querySelectorAll('message-content');var c=(m.length?m[m.length-1]:el).cloneNode(true);"
            + "var th=c.querySelectorAll('model-thoughts,[class*=\"thought\"]');for(var i=0;i<th.length;i++)th[i].remove();return clean(c.textContent);}"
            + "function stopShown(){return !!document.querySelector('button[aria-label*=\"Stop\" i],button.stop,.send-button.stop,mat-icon[fonticon=\"stop\"],[data-mat-icon-name=\"stop\"]');}"
            + "setInterval(function(){"
            + "var el=resp(),len=el?el.textContent.length:0,now=Date.now(),stop=stopShown();"
            + "if(stop)sawStop=true;"
            + "if(last<0){last=len;return;}"
            + "if(len!==last){if(len>last||active){changed=now;if(!active){active=true;B.state('start','');}}last=len;}"
            + "if(stop){changed=now;if(!active){active=true;B.state('start','');}}"
            + "if(!active)return;"
            + "var ans=answer(el),quiet=now-changed;"
            + "if(!stop&&((ans&&quiet>(sawStop?2500:6000))||quiet>90000)){active=false;said='';"
            + "B.state('done',(ans||clean(el?el.textContent:'')).slice(0,220));return;}"
            + "if(now-saidAt>=4000){var p=ans?'Writing the answer…':clean(el?el.textContent:'').replace(/\\b(Show|Hide) thinking\\b/ig,'').trim();"
            + "if(p.length>110)p='…'+p.slice(-110);"
            + "if(p&&p!==said){said=p;saidAt=now;B.state('progress',p);}}"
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
     * 3. Puts [text] (optional) in the message box and checks it's there (typing, else pasting it,
     *    else writing it in directly).
     * 4. If [send] and every picture showed up: presses Send as soon as Gemini allows it (it waits
     *    for uploads; up to 90 s), first putting the prompt back if the box lost it meanwhile.
     * Reports through FloatAIBridge.shareResult(...): sent / ready / attached / unknown / notext / nosend / noeditor.
     */
    private static final String SHARE_FN =
            "function(id,files,text,send){"
            + "if(location.hostname!=='gemini.google.com'||window.__floataiShare===id)return;"
            + "window.__floataiShare=id;var B=FloatAIBridge;"
            + "function live(){return window.__floataiShare===id;}"
            + "function clean(t){return (t||'').replace(/\\s+/g,' ').trim();}"
            + "function ed(){return document.querySelector('rich-textarea .ql-editor')||document.querySelector('div[contenteditable=\"true\"]')||document.querySelector('textarea');}"
            + "function prev(){var n=document.querySelectorAll('img[src^=\"blob:\"],img[src^=\"data:image\"],uploader-file-preview,.file-preview-container > *').length;var e=ed();"
            + "var box=e&&e.closest('input-area-v2,input-container,.input-area,.input-area-container,fieldset,form');"
            + "if(box)n+=box.querySelectorAll('img,[class*=\"file-preview\"],[class*=\"attachment\"]').length;return n;}"
            + "function sendBtn(){return document.querySelector('button.send-button')||document.querySelector('button[aria-label*=\"Send\" i]')||document.querySelector('button[aria-label*=\"Gönder\" i]');}"
            + "function blob(f){var bin=atob(f[0]),a=new Uint8Array(bin.length);for(var k=0;k<bin.length;k++)a[k]=bin.charCodeAt(k);return new File([a],f[2],{type:f[1],lastModified:Date.now()});}"
            + "function hasText(){var e=ed();if(!e)return false;var v=e.value!==undefined&&e.tagName==='TEXTAREA'?e.value:(e.innerText||e.textContent);return clean(v).indexOf(clean(text).slice(0,24))>=0;}"
            + "function type(k,cb){if(!live())return;if(!text||hasText()){cb(true);return;}var e=ed();if(!e){cb(false);return;}"
            + "try{e.focus();var s=window.getSelection();s.selectAllChildren(e);s.collapseToEnd();"
            + "if(k===0){document.execCommand('insertText',false,text);}"
            + "else if(k===1){var dt=new DataTransfer();dt.setData('text/plain',text);e.dispatchEvent(new ClipboardEvent('paste',{clipboardData:dt,bubbles:true,cancelable:true}));}"
            + "else{text.split('\\n').forEach(function(l){var p=document.createElement('p');if(l)p.textContent=l;else p.appendChild(document.createElement('br'));e.appendChild(p);});"
            + "e.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:text}));}}catch(x){}"
            + "setTimeout(function(){if(hasText())cb(true);else if(k<2)type(k+1,cb);else cb(false);},400);}"
            + "var tries=0,last=null,stable=0;"
            + "(function wait(){if(!live())return;var e=ed();"
            + "if(e&&e===last&&document.readyState==='complete')stable++;else{stable=0;last=e;}"
            + "if(stable<3){if(++tries>120){B.shareResult('noeditor');return;}setTimeout(wait,500);return;}"
            + "var i=0,ok=0;"
            + "function next(){if(!live())return;if(i>=files.length){setTimeout(finish,600);return;}var file;try{file=blob(files[i++]);}catch(err){next();return;}paste(file,1);}"
            + "function paste(file,attempt){if(!live())return;var e=ed();if(!e){setTimeout(function(){paste(file,attempt);},500);return;}"
            + "var before=prev();"
            + "try{var dt=new DataTransfer();dt.items.add(file);e.focus();e.dispatchEvent(new ClipboardEvent('paste',{clipboardData:dt,bubbles:true,cancelable:true}));}catch(err){next();return;}"
            + "var n=0;(function c(){if(!live())return;if(prev()>before){ok++;setTimeout(next,400);return;}"
            + "if(++n>32){if(attempt<3)paste(file,attempt+1);else setTimeout(next,300);return;}setTimeout(c,250);})();}"
            + "function finish(){if(!live())return;var all=ok===files.length;"
            + "type(0,function(typed){if(!live())return;"
            + "if(!all){B.shareResult('unknown');return;}"
            + "if(text&&!typed){B.shareResult('notext');return;}"
            + "if(!send){B.shareResult(text?'ready':'attached');return;}"
            + "var n=0,fixes=0;(function w(){if(!live())return;var b=sendBtn();"
            + "if(b&&!b.disabled&&b.getAttribute('aria-disabled')!=='true'){"
            + "if(text&&!hasText()){if(++fixes>3){B.shareResult('notext');return;}type(0,function(){setTimeout(w,300);});return;}"
            + "b.click();B.shareResult('sent');return;}"
            + "if(++n>300){B.shareResult('nosend');return;}setTimeout(w,300);})();});}"
            + "next();})();}";

    static String shareJs(int id, java.util.List<String[]> files, String text, boolean send) {
        StringBuilder arr = new StringBuilder("[");
        for (int i = 0; i < files.size(); i++) {
            String[] f = files.get(i);
            if (i > 0) arr.append(',');
            arr.append("[\"").append(f[0]).append("\",").append(jsString(f[1])).append(',')
               .append(jsString(f[2])).append(']');
        }
        arr.append(']');
        return "(" + SHARE_FN + ")(" + id + "," + arr + "," + (text == null ? "null" : jsString(text)) + "," + send + ");";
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
