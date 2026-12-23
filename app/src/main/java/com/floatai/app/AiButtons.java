package com.floatai.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** Shortcut order is independent of the current page and the Snap Note destination. */
final class AiButtons {
    private AiButtons() {}

    static List<Site> order(String saved) {
        List<Site> result = new ArrayList<>();
        if (saved != null) {
            for (String key : saved.split(",")) {
                for (Site site : Site.ALL) {
                    if (site.key.equals(key) && !result.contains(site)) result.add(site);
                }
            }
        }
        // Keep old installations and incomplete settings usable.
        Site chat = Site.get(Site.CHATGPT);
        if (!result.contains(chat)) result.add(chat);
        for (Site site : Site.ALL) if (!result.contains(site)) result.add(site);
        return result;
    }

    static String move(List<Site> current, int index, int delta) {
        List<Site> result = new ArrayList<>(current);
        int target = index + delta;
        if (index >= 0 && index < result.size() && target >= 0 && target < result.size()) {
            Collections.swap(result, index, target);
        }
        List<String> keys = new ArrayList<>();
        for (Site s : result) keys.add(s.key);
        return String.join(",", keys);
    }

    static List<Site> visible(List<Site> ordered, Set<String> hidden) {
        List<Site> result = new ArrayList<>();
        for (Site s : ordered) if (!hidden.contains(s.key)) result.add(s);
        return result;
    }
}
