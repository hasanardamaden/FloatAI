package com.floatai.app;

/**
 * The AI sites Float AI can show: Gemini and Claude. Each has its own page (kept open when you
 * switch, so it can keep answering) and the bits of its page the scripts need ({@link #js}).
 */
final class Site {
    static final String GEMINI = "gemini", CLAUDE = "claude";

    /** For the page scripts: message box, attachment previews, Send / Stop buttons, answers. */
    static final String GEMINI_JS = "{\"host\":\"gemini.google.com\",\"ed\":[\"rich-textarea .ql-editor\",\"div[contenteditable=\\\"true\\\"]\",\"textarea\"],\"prev\":\"img[src^=\\\"blob:\\\"],img[src^=\\\"data:image\\\"],uploader-file-preview,.file-preview-container > *\",\"box\":\"input-area-v2,input-container,.input-area,.input-area-container,fieldset,form\",\"send\":[\"button.send-button\",\"button[aria-label*=\\\"Send\\\" i]\",\"button[aria-label*=\\\"Gönder\\\" i]\"],\"stop\":\"button[aria-label*=\\\"Stop\\\" i],button.stop,.send-button.stop,mat-icon[fonticon=\\\"stop\\\"],[data-mat-icon-name=\\\"stop\\\"]\",\"resp\":\"model-response\",\"answer\":\"message-content\",\"thoughts\":\"model-thoughts,[class*=\\\"thought\\\"]\"}";
    static final String CLAUDE_JS = "{\"host\":\"claude.ai\",\"ed\":[\"div.ProseMirror[contenteditable=\\\"true\\\"]\",\"div[contenteditable=\\\"true\\\"]\",\"textarea\"],\"prev\":\"img[src^=\\\"blob:\\\"],[data-testid*=\\\"file-thumbnail\\\"],[data-testid*=\\\"attachment\\\"]\",\"box\":\"fieldset,form\",\"send\":[\"button[aria-label=\\\"Send message\\\"]\",\"button[aria-label*=\\\"Send\\\" i]\",\"fieldset button[type=\\\"submit\\\"]\"],\"stop\":\"button[aria-label*=\\\"Stop\\\" i],[data-is-streaming=\\\"true\\\"]\",\"resp\":\"[data-is-streaming],.font-claude-response\",\"answer\":\".font-claude-response,.font-claude-message,.standard-markdown\",\"thoughts\":\"[class*=\\\"thinking\\\"],[data-testid*=\\\"thinking\\\"]\"}";

    static final Site[] ALL = {
            new Site(GEMINI, "Gemini", "https://gemini.google.com/app", "gemini.google.com", GEMINI_JS),
            new Site(CLAUDE, "Claude", "https://claude.ai/new", "claude.ai", CLAUDE_JS),
    };

    final String key, name, url, host, js;

    private Site(String key, String name, String url, String host, String js) {
        this.key = key; this.name = name; this.url = url; this.host = host; this.js = js;
    }

    static Site get(String key) {
        for (Site s : ALL) if (s.key.equals(key)) return s;
        return ALL[0];
    }

    /** The site a page address belongs to (null: neither). */
    static Site forUrl(String url) {
        if (url == null) return null;
        try {
            String h = android.net.Uri.parse(url).getHost();
            if (h == null) return null;
            for (Site s : ALL) if (h.equals(s.host) || h.endsWith("." + s.host)) return s;
        } catch (Exception ignored) { }
        return null;
    }

    /** Hosts that stay inside the window (sign-in included); other links open in the browser. */
    static boolean inside(String host) {
        return WebSetup.isGoogleHost(host)
                || host.equals("claude.ai") || host.endsWith(".claude.ai")
                || host.equals("anthropic.com") || host.endsWith(".anthropic.com")
                || host.endsWith(".cloudflare.com") || host.equals("appleid.apple.com");
    }
}
