package com.floatai.app;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class AiButtonsTest {
    @Test public void firstInstallAndOldPreferences() {
        List<Site> expected = List.of(Site.get("chatgpt"), Site.get("gemini"), Site.get("claude"));
        assertEquals(expected, AiButtons.order(null));
        assertEquals(expected, AiButtons.order(""));
        assertEquals(expected, AiButtons.order("unknown,chatgpt,chatgpt"));
        assertEquals(expected.subList(1, 3), AiButtons.visible(expected, Set.of("chatgpt")));
    }

    @Test public void sixOrdersAndAllVisibilityCombinations() {
        for (String saved : List.of("gemini,chatgpt,claude", "gemini,claude,chatgpt",
                "chatgpt,claude,gemini", "chatgpt,gemini,claude",
                "claude,gemini,chatgpt", "claude,chatgpt,gemini")) {
            List<Site> order = AiButtons.order(saved);
            assertEquals(saved, AiButtons.move(order, 0, -1));
            assertEquals(saved, AiButtons.move(order, 2, 1));
            for (int mask = 0; mask < 8; mask++) {
                List<Site> expected = new ArrayList<>();
                Set<String> hidden = new HashSet<>();
                String[] keys = saved.split(",");
                for (int i = 0; i < 3; i++) {
                    if ((mask & (1 << i)) == 0) expected.add(Site.get(keys[i]));
                    else hidden.add(keys[i]);
                }
                assertEquals(expected, AiButtons.visible(order, hidden));
                assertEquals(order, AiButtons.visible(order, Set.of()));
            }
        }
    }

    @Test public void moveAndRestore() {
        List<Site> original = AiButtons.order(null);
        String moved = AiButtons.move(original, 2, -1);
        assertEquals("chatgpt,claude,gemini", moved);
        assertEquals(original, AiButtons.order(AiButtons.move(AiButtons.order(moved), 1, 1)));
    }
}
