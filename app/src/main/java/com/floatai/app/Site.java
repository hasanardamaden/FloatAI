package com.floatai.app;

/**
 * The AI sites Float AI can show. Each has its own page (kept open when you
 * switch, so it can keep answering) and the bits of its page the scripts need ({@link #js}).
 */
final class Site {
    static final String GEMINI = "gemini", CLAUDE = "claude", CHATGPT = "chatgpt";

    /** For the page scripts: message box, attachment previews, Send / Stop buttons, answers. */
    static final String GEMINI_JS = "{\"host\":\"gemini.google.com\",\"ed\":[\"rich-textarea .ql-editor\",\"div[contenteditable=\\\"true\\\"]\",\"textarea\"],\"prev\":\"img[src^=\\\"blob:\\\"],img[src^=\\\"data:image\\\"],uploader-file-preview,.file-preview-container > *\",\"box\":\"input-area-v2,input-container,.input-area,.input-area-container,fieldset,form\",\"send\":[\"button.send-button\",\"button[aria-label*=\\\"Send\\\" i]\",\"button[aria-label*=\\\"Gönder\\\" i]\"],\"stop\":\"button[aria-label*=\\\"Stop\\\" i],button.stop,.send-button.stop,mat-icon[fonticon=\\\"stop\\\"],[data-mat-icon-name=\\\"stop\\\"]\",\"resp\":\"model-response\",\"answer\":\"message-content\",\"thoughts\":\"model-thoughts,[class*=\\\"thought\\\"]\"}";
    static final String CLAUDE_JS = "{\"host\":\"claude.ai\",\"ed\":[\"div.ProseMirror[contenteditable=\\\"true\\\"]\",\"div[contenteditable=\\\"true\\\"]\",\"textarea\"],\"prev\":\"img[src^=\\\"blob:\\\"],img[src^=\\\"data:image\\\"],[data-testid*=\\\"file-thumbnail\\\"],[data-testid*=\\\"attachment\\\"],[data-testid*=\\\"file-preview\\\"]\",\"box\":\"fieldset,form\",\"attach\":\"all\",\"visible\":true,\"verify\":true,\"input\":[\"input[data-testid=\\\"file-upload\\\"]\",\"fieldset input[type=\\\"file\\\"]\",\"input[type=\\\"file\\\"]\"],\"msgs\":\"[data-testid=\\\"user-message\\\"]\",\"send\":[\"button[aria-label=\\\"Send message\\\"]\",\"button[aria-label*=\\\"Send\\\" i]\",\"fieldset button[type=\\\"submit\\\"]\"],\"stop\":\"button[aria-label*=\\\"Stop\\\" i],[data-is-streaming=\\\"true\\\"]\",\"resp\":\"[data-is-streaming],.font-claude-response\",\"answer\":\".font-claude-response,.font-claude-message,.standard-markdown\",\"thoughts\":\"[class*=\\\"thinking\\\"],[data-testid*=\\\"thinking\\\"]\"}";

    static final Site[] ALL = {
            new Site(GEMINI, "Gemini", "https://gemini.google.com/app", "gemini.google.com", GEMINI_JS, true),
            new Site(CLAUDE, "Claude", "https://claude.ai/new", "claude.ai", CLAUDE_JS, false),
            new Site(CHATGPT, "ChatGPT", "https://chatgpt.com/", "chatgpt.com", "{}", false),
    };

    final String key, name, url, host, js;
    /**
     * Sends while its window is closed. Gemini does; Claude's page doesn't (it waits until it's
     * on screen), so for Claude the window is shown while sending and closes by itself after.
     */
    final boolean worksHidden;

    private Site(String key, String name, String url, String host, String js, boolean worksHidden) {
        this.key = key; this.name = name; this.url = url; this.host = host; this.js = js;
        this.worksHidden = worksHidden;
    }

    static Site get(String key) {
        for (Site s : ALL) if (s.key.equals(key)) return s;
        return ALL[0];
    }

    boolean isChatGpt() { return CHATGPT.equals(key); }

    /** Only the provider itself can receive a file or be handed off between windows. */
    static Site forUrl(String url) {
        if (url == null) return null;
        try {
            java.net.URI u = new java.net.URI(url);
            if (!"https".equalsIgnoreCase(u.getScheme()) || u.getRawUserInfo() != null
                    || (u.getPort() != -1 && u.getPort() != 443)) return null;
            for (Site s : ALL) if (s.host.equalsIgnoreCase(u.getHost())) return s;
        } catch (Exception ignored) { }
        return null;
    }

    /** Hosts that stay inside the window (sign-in included); other links open in the browser. */
    boolean inside(String host) {
        if (isChatGpt()) {
            return host.equals("chatgpt.com") || host.equals("auth.openai.com")
                    || host.equals("auth0.openai.com") || host.equals("accounts.google.com")
                    || host.equals("appleid.apple.com") || host.equals("login.live.com")
                    || host.equals("login.microsoftonline.com") || host.equals("challenges.cloudflare.com");
        }
        return WebSetup.isGoogleHost(host)
                || host.equals("claude.ai") || host.endsWith(".claude.ai")
                || host.equals("anthropic.com") || host.endsWith(".anthropic.com")
                || host.endsWith(".cloudflare.com") || host.equals("appleid.apple.com");
    }
}
