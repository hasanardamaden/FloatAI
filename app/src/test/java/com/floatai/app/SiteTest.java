package com.floatai.app;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class SiteTest {
    @Test public void oldPreferencesAndProviderOrderSurvive() {
        assertEquals("gemini", Site.ALL[0].key);
        assertEquals("claude", Site.ALL[1].key);
        assertEquals("chatgpt", Site.ALL[2].key);
        assertSame(Site.ALL[0], Site.get(null));
        for (Site site : Site.ALL) {
            assertSame(site, Site.get(site.key));
            assertSame(site, Site.forUrl(site.url));
        }
    }

    @Test public void loginAndUnrelatedPagesAreNotUploadDestinations() {
        Site chat = Site.get(Site.CHATGPT);
        assertTrue(chat.inside("auth.openai.com"));
        assertFalse(chat.inside("example.com"));
        assertFalse(chat.inside("chatgpt.com.example.com"));
        assertSame(chat, Site.forUrl("https://chatgpt.com/c/123?model=auto"));
        for (String u : new String[]{"https://auth.openai.com/", "https://example.com/",
                "http://chatgpt.com/", "https://chatgpt.com.example.com/", "https://chatgpt.com:88/",
                "https://test.chatgpt.com/", "https://account@chatgpt.com/", null}) {
            assertNull(Site.forUrl(u));
        }
    }

    @Test public void chatUsesStatusOnlyAndKeepsItsOwnPromptHandler() {
        Site chat = Site.get(Site.CHATGPT);
        String status = WebSetup.watchJs(chat);
        assertTrue(status.contains("stop-button"));
        assertFalse(status.contains("textContent"));
        assertFalse(status.contains("innerText"));
        String job = WebSetup.shareJs(chat, 10, List.of(), "What is x?", true);
        assertTrue(job.contains("shareResult"));
        assertTrue(job.contains("https://chatgpt.com"));
        assertTrue(job.contains("What is x?"));
        assertTrue(job.contains("send-button"));
        assertFalse(WebSetup.watchJs(Site.ALL[0]).contains("FloatAIChat"));
        assertFalse(WebSetup.watchJs(Site.ALL[1]).contains("FloatAIChat"));
    }
}
