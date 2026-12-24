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
import androidx.webkit.WebViewCompat;

import java.util.Collections;

/** Shared WebView setup + the scripts we run inside AI pages. */
public final class WebSetup {


    public interface PageListener { void onPageFinished(WebView view, String url); }

    interface Bridge {
        void result(String result);
        default void shareResult(String result) {}
        void state(String kind, String snippet);
    }

    static void connect(WebView web, Site site, Bridge bridge) {
        if (!site.isChatGpt()) {
            web.addJavascriptInterface(bridge, "FloatAIBridge");
            return;
        }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            android.widget.Toast.makeText(web.getContext(),
                    "Update Android System WebView for ChatGPT attachments and prompt buttons.",
                    android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        WebViewCompat.addWebMessageListener(web, "FloatAIChat", Collections.singleton("https://chatgpt.com"),
                (view, message, origin, mainFrame, reply) -> {
                    if (!mainFrame || Site.forUrl(origin.toString()) != site) return;
                    if (message.getType() != androidx.webkit.WebMessageCompat.TYPE_STRING) return;
                    String event = message.getData();
                    if (event == null || event.length() > 48) return;
                    if (event.equals("state:start")) bridge.state("start", "");
                    else if (event.equals("state:done")) bridge.state("done", "");
                    else if (event.startsWith("result:")) bridge.result(event.substring(7));
                    else if (event.startsWith("shareResult:")) bridge.shareResult(event.substring(12));
                });
    }

    /** CSS for e-ink, AI pages only: animations/transitions finish instantly (1 ms, so pages that
     *  wait for "animation finished" events still work), no smooth scrolling. */
    private static final String EINK_CSS =
            "*,*::before,*::after{animation-duration:1ms!important;animation-delay:0s!important;"
          + "animation-iteration-count:1!important;transition-duration:1ms!important;"
          + "transition-delay:0s!important;scroll-behavior:auto!important;caret-color:#000!important}"
          + "::-webkit-scrollbar{width:10px}::-webkit-scrollbar-thumb{background:#000}";

    private static final String INJECT_CSS_JS =
            "(function(){var h=location.hostname;if(h!=='gemini.google.com'&&h!=='claude.ai'&&h!=='chatgpt.com')return;"
          + "if(document.getElementById('floatai-eink'))return;"
          + "var s=document.createElement('style');s.id='floatai-eink';"
          + "s.textContent=" + jsString(EINK_CSS) + ";"
          + "(document.head||document.documentElement).appendChild(s);})();";

    /** Shared-pictures / prompt job, run in the page: see {@link #jobJs}. */
    private static final String JOB_FN =
            "function(S,id,files,text,send,o){"
            + "var slot='__floataiJob_'+o.slot;"
            + "if(location.origin!=='https://'+S.host||window[slot]===id)return;"
            + "window[slot]=id;var B=FloatAIBridge;"
            + "function report(r){if(live())B[o.cb](r);}"
            + "function live(){return window[slot]===id;}"
            + "function later(f,ms){setTimeout(function(){if(live())f();},ms);}"
            + "function clean(t){return (t||'').replace(/\\s+/g,' ').trim();}"
            + "function ed(){for(var i=0;i<S.ed.length;i++){var e=document.querySelector(S.ed[i]);if(e)return e;}return null;}"
            + "function prev(){var n=document.querySelectorAll(S.prev).length;var e=ed();var box=e&&e.closest(S.box);"
            + "if(box)n+=box.querySelectorAll('img,[class*=\"file-preview\"],[class*=\"attachment\"],[data-testid*=\"thumbnail\"]').length;return n;}"
            + "function pics(){var e=ed(),box=e&&(e.closest(S.box)||e.parentElement);"
            + "return document.images.length+document.querySelectorAll(S.prev).length+(box?box.querySelectorAll('[style*=\"background-image\"],canvas').length:0);}"
            + "function sendBtn(){for(var i=0;i<S.send.length;i++){var b=document.querySelector(S.send[i]);if(b)return b;}return null;}"
            + "function usable(b){return !!b&&!b.disabled&&b.getAttribute('aria-disabled')!=='true';}"
            + "function blob(f){var bin=atob(f[0]),a=new Uint8Array(bin.length);for(var k=0;k<bin.length;k++)a[k]=bin.charCodeAt(k);return new File([a],f[2],{type:f[1],lastModified:Date.now()});}"
            + "function boxText(){var e=ed();return e?clean(e.tagName==='TEXTAREA'?e.value:(e.innerText||e.textContent)):'';}"
            + "function hasText(){return !!ed()&&boxText().indexOf(clean(text).slice(0,24))>=0;}"
            + "function nMsgs(){return S.msgs?document.querySelectorAll(S.msgs).length:0;}"
            + "function type(k,cb){if(!text||hasText()){cb(true);return;}var e=ed();if(!e){cb(false);return;}"
            + "try{e.focus();var s=window.getSelection();s.selectAllChildren(e);s.collapseToEnd();"
            + "if(k===0){document.execCommand('insertText',false,text);}"
            + "else if(k===1){var dt=new DataTransfer();dt.setData('text/plain',text);e.dispatchEvent(new ClipboardEvent('paste',{clipboardData:dt,bubbles:true,cancelable:true}));}"
            + "else{text.split('\\n').forEach(function(l){var p=document.createElement('p');if(l)p.textContent=l;else p.appendChild(document.createElement('br'));e.appendChild(p);});"
            + "e.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:text}));}}catch(x){}"
            + "later(function(){if(hasText())cb(true);else if(k<2)type(k+1,cb);else cb(false);},400);}"
            + "var list=[];for(var f=0;f<files.length;f++){try{list.push(blob(files[f]));}catch(x){}}"
            + "var i=0,ok=0,presses=0,fixes=0;"
            + "var tries=0,last=null,stable=0,need=o.wait?3:(S.visible?2:0);"
            + "(function wait(){var e=ed();"
            + "if(e&&e===last&&document.readyState==='complete'&&(!S.visible||document.visibilityState==='visible'))stable++;else{stable=0;last=e;}"
            + "if(!e||stable<need){if(++tries>(S.visible?720:120)){report('noeditor');return;}later(wait,500);return;}"
            + "if(S.attach==='all')attachAll();else next();})();"
            + "function next(){if(i>=list.length){later(function(){finish(ok===files.length);},list.length?600:0);return;}paste(list[i++],1);}"
            + "function paste(file,attempt){var e=ed();if(!e){later(function(){paste(file,attempt);},500);return;}"
            + "var before=prev();"
            + "try{var dt=new DataTransfer();dt.items.add(file);e.focus();e.dispatchEvent(new ClipboardEvent('paste',{clipboardData:dt,bubbles:true,cancelable:true}));}catch(err){next();return;}"
            + "var n=0;(function c(){if(prev()>before){ok++;later(next,400);return;}"
            + "if(++n>32){if(attempt<3)paste(file,attempt+1);else later(next,300);return;}later(c,250);})();}"
            + "function attachAll(){if(!list.length){finish(files.length===0);return;}"
            + "var before=pics(),how=0;"
            + "function put(){var inp=null;if(how===0)for(var k=0;k<S.input.length&&!inp;k++)inp=document.querySelector(S.input[k]);"
            + "try{var dt=new DataTransfer();list.forEach(function(x){dt.items.add(x);});"
            + "if(inp){inp.files=dt.files;inp.dispatchEvent(new Event('change',{bubbles:true}));}"
            + "else{how=1;var e=ed();e.focus();e.dispatchEvent(new ClipboardEvent('paste',{clipboardData:dt,bubbles:true,cancelable:true}));}}catch(x){}"
            + "var n=0;(function c(){if(pics()>before){later(function(){finish(list.length===files.length);},1500);return;}"
            + "if(++n<48){later(c,250);return;}"
            + "if(how===0){how=1;put();return;}"
            + "finish(false);})();}"
            + "put();}"
            + "function finish(all){type(0,function(typed){"
            + "if(!all){report('unknown');return;}"
            + "if(text&&!typed){report('notext');return;}"
            + "if(!send){report(text?'ready':(files.length?'attached':'typed'));return;}"
            + "press();});}"
            + "function press(){var b=sendBtn();"
            + "if(usable(b)){"
            + "if(text&&!hasText()){if(++fixes>3){report('notext');return;}type(0,function(){later(press,300);});return;}"
            + "var msgs=nMsgs(),path=location.pathname;b.click();"
            + "if(!S.verify){report('sent');return;}"
            + "var k=0,entered=false;(function v(){"
            + "if(document.querySelector(S.stop)||!boxText()||nMsgs()>msgs||location.pathname!==path){report('sent');return;}"
            + "if(++k===27&&!entered&&usable(sendBtn())&&hasText()){entered=true;var e=ed();"
            + "try{e.focus();e.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true}));}catch(x){}}"
            + "if(k<150){later(v,300);return;}"
            + "report('nosend');})();return;}"
            + "if(++presses>300){report('nosend');return;}later(press,300);}"
            + "}";

    /** Answer watcher, run in the page: see {@link #watchJs}. */
    private static final String WATCH_FN =
            "function(S){"
            + "if(location.hostname!==S.host||window.__floataiWatch4)return;"
            + "window.__floataiWatch4=1;"
            + "var B=FloatAIBridge,last=-1,active=false,changed=0,textAt=0,sawStop=false,stuck=false,said='',saidAt=0,doneKey=null;"
            + "function clean(t){return (t||'').replace(/\\s+/g,' ').trim();}"
            + "function resp(){var r=document.querySelectorAll(S.resp);return r.length?r[r.length-1]:null;}"
            + "function answer(el){if(!el)return '';var m=el.querySelectorAll(S.answer);var c=(m.length?m[m.length-1]:el).cloneNode(true);"
            + "var th=c.querySelectorAll(S.thoughts);for(var i=0;i<th.length;i++)th[i].remove();return clean(c.textContent);}"
            + "function stopShown(){return !!document.querySelector(S.stop);}"
            + "function key(a){return (a||'').slice(0,120);}"
            + "setInterval(function(){"
            + "var el=resp(),len=el?el.textContent.length:0,now=Date.now(),stop=stopShown(),ans=answer(el);"
            + "if(last<0){last=len;doneKey=key(ans);return;}"
            + "if(!stop)stuck=false;"
            + "if(len!==last){if(active||(len>last&&key(ans)!==doneKey)){changed=now;textAt=now;if(!active){active=true;B.state('start','');}}last=len;}"
            + "if(stop&&!stuck){sawStop=true;changed=now;if(!active){active=true;textAt=now;B.state('start','');}}"
            + "if(!active)return;"
            + "var quiet=now-changed;"
            + "if((!stop&&((ans&&quiet>(sawStop?2500:6000))||quiet>90000))||(ans&&now-textAt>45000)){if(stop)stuck=true;active=false;said='';var was=sawStop;sawStop=false;"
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
        if (site.isChatGpt()) return ChatGpt.WATCH;
        return "(" + WATCH_FN + ")(" + site.js + ");";
    }

    static final String IS_TYPING_JS =
            "(function(){var a=document.activeElement;return !!a&&(a.isContentEditable"
          + "||a.tagName==='TEXTAREA'||(a.tagName==='INPUT'&&a.type!=='file'));})()";

    private WebSetup() { }

    /**
     * The job script: waits for the message box ([wait]: a page that may still be starting must
     * have finished loading and kept the same box for 1.5 s; Claude: also until it's on screen).
     * Gemini: pastes the files one after another (one that doesn't show up within 8 s is pasted
     * again, 3 tries). Claude: all files in one go through its file input (else one paste holding
     * all), the other way once if nothing shows up. Then puts [text] in and checks it's there
     * (typing, else pasting, else writing it in), and if [send] and the pictures showed up, presses
     * Send as soon as allowed (waits for uploads, up to 90 s), putting the prompt back first if the
     * box lost it meanwhile. Claude: 'sent' only once it really went (up to 45 s; Enter once if the
     * press didn't take; never pressed twice). Safe to run again and again: it runs once per page
     * for [id], in its [slot] ("share" / "compose"), and stops if a newer job started there.
     * files: {base64, mime, name}. Reports through FloatAIBridge.[cb](...):
     * sent / ready / attached / typed / unknown / notext / nosend / noeditor.
     */
    static String jobJs(Site site, int id, java.util.List<String[]> files, String text, boolean send,
                        String slot, String cb, boolean wait) {
        return jobJs(site, id, files, text, send, slot, cb, wait, "");
    }

    static String folderDraft(java.util.List<String[]> files, String text, String url) {
        return jobJs(Site.get(Site.CHATGPT), nextId(), files, text, false, "compose", "result", false,
                ",folderUrl:" + jsString(url));
    }

    /** One message of a folder session. path: the chat it belongs to. text starts with marker. */
    static String taskMessage(java.util.List<String[]> files, String text, String path, String key, String marker) {
        return jobJs(Site.get(Site.CHATGPT), nextId(), files, text, true, "files", "result", false,
                ",path:" + jsString(path) + ",key:" + jsString(key) + ",marker:" + jsString(marker));
    }

    static String taskStatus(String key, String marker, boolean paired, String path, String handled) {
        return "(" + ChatGpt.TASK_STATUS + ")(" + jsString(key) + "," + jsString(marker) + "," + paired + ","
                + jsString(path) + "," + jsString(handled) + ")";
    }

    private static String jobJs(Site site, int id, java.util.List<String[]> files, String text, boolean send,
                                String slot, String cb, boolean wait, String more) {
        String job = site.isChatGpt() ? ChatGpt.JOB : JOB_FN;
        // Files are large. Reserve the space once instead of growing and copying.
        int room = job.length() + site.js.length() + (text == null ? 0 : text.length() * 2) + 1000;
        for (String[] f : files) room += f[0].length() + f[1].length() + f[2].length() * 2 + 20;
        StringBuilder arr = new StringBuilder(room);
        arr.append('(').append(job).append(")(").append(site.js).append(',').append(id).append(",[");
        for (int i = 0; i < files.size(); i++) {
            String[] f = files.get(i);
            if (i > 0) arr.append(',');
            arr.append("[\"").append(f[0]).append("\",").append(jsString(f[1])).append(',')
               .append(jsString(f[2])).append(']');
        }
        return arr.append("],").append(text == null ? "null" : jsString(text)).append(',').append(send)
                .append(",{slot:").append(jsString(slot)).append(",cb:").append(jsString(cb)).append(",wait:").append(wait)
                .append(more).append("});").toString();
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
    static void configure(WebView w, Context ctx, Site site, PageListener listener) {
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
        // ChatGPT uses the device's unchanged WebView identity and normal verification flow.
        if (!site.isChatGpt()) s.setUserAgentString(chromeLikeUserAgent(s.getUserAgentString()));

        // Light theme only: dark mode on e-ink is slower and ghosts more.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, false);
        }
        if (Build.VERSION.SDK_INT < 33 && WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
            //noinspection deprecation
            WebSettingsCompat.setForceDark(s, WebSettingsCompat.FORCE_DARK_OFF);
        }
        // Don't announce "this is an embedded app" to Google's sign-in page.
        if (!site.isChatGpt() && WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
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
                if (!req.isForMainFrame()) return false;
                if (scheme.equals("https") && site.inside(host)) return false;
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
                if (Site.forUrl(url) == site) view.evaluateJavascript(INJECT_CSS_JS, null);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (Site.forUrl(url) == site) view.evaluateJavascript(INJECT_CSS_JS, null);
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
