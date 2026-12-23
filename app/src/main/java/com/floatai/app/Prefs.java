package com.floatai.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** All saved settings. */
public final class Prefs {

    static final String K_ZOOM = "text_zoom";
    static final String K_POPUP = "answer_popup";
    static final String K_SIZE = "size_step";
    static final String K_PROMPTS = "prompts";
    static final String K_BUBBLE_X = "bubble_x", K_BUBBLE_Y = "bubble_y";
    /** Name of the prompt used for pictures shared to Float AI ("" = none, just attach). */
    static final String K_SHARE_PROMPT = "share_prompt";
    /** The AI shown in the window (Site key). */
    static final String K_AI = "ai";
    /** The AI that pictures shared from other apps (e.g. Snap Note) go to (Site key). */
    static final String K_SHARE_AI = "share_ai";

    /** Built-in toolbar buttons that can be hidden: key → label. */
    static final String[][] TOOLBAR = {
            {IconDrawable.SHOT, "Screenshot"},
            {IconDrawable.CROP, "Crop screenshot"},
            {IconDrawable.GALLERY, "Photo from gallery"},
            {IconDrawable.DOC, "Document (PDF, Word, …)"},
            {IconDrawable.NEW, "New chat"},
            {IconDrawable.SIZE, "Change size (floating window)"},
            {IconDrawable.FULL, "Full screen (floating window)"},
    };

    static final int ATTACH_NONE = 0, ATTACH_SHOT = 1, ATTACH_CROP = 2;

    public static class Prompt {
        public String name, text, icon;
        public int attach;
        public boolean autoSend;

        Prompt(String name, String text, String icon, int attach, boolean autoSend) {
            this.name = name; this.text = text; this.icon = icon; this.attach = attach; this.autoSend = autoSend;
        }
    }

    private Prefs() { }

    static SharedPreferences get(Context c) {
        return c.getSharedPreferences("floatai", Context.MODE_PRIVATE);
    }

    static int zoom(Context c) { return get(c).getInt(K_ZOOM, 100); }
    static boolean popup(Context c) { return get(c).getBoolean(K_POPUP, true); }

    /** Every toolbar button is on by default, except Document. */
    static boolean showButton(Context c, String key) {
        return get(c).getBoolean("btn_" + key, !IconDrawable.DOC.equals(key));
    }
    static void setShowButton(Context c, String key, boolean on) { get(c).edit().putBoolean("btn_" + key, on).apply(); }

    private static final String K_AI_ORDER = "ai_button_order";

    static List<Site> aiOrder(Context c) {
        return AiButtons.order(get(c).getString(K_AI_ORDER, null));
    }

    static List<Site> visibleAis(Context c) {
        java.util.Set<String> hidden = new java.util.HashSet<>();
        // Reuse btn_chatgpt from 3.15 and the same preference pattern for all providers.
        for (Site s : Site.ALL) if (!showButton(c, s.key)) hidden.add(s.key);
        return AiButtons.visible(aiOrder(c), hidden);
    }

    static void moveAi(Context c, int index, int delta) {
        get(c).edit().putString(K_AI_ORDER, AiButtons.move(aiOrder(c), index, delta)).apply();
    }

    static List<Prompt> prompts(Context c) {
        List<Prompt> out = new ArrayList<>();
        String json = get(c).getString(K_PROMPTS, null);
        if (json == null) {
            out.add(new Prompt("Explain", "Explain this clearly and briefly.", "bulb", ATTACH_SHOT, true));
            out.add(new Prompt("Solve", "Solve this step by step and give the final answer.", "sigma", ATTACH_CROP, true));
            return out;
        }
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new Prompt(o.optString("name"), o.optString("text"), o.optString("icon", "star"),
                        o.optInt("attach", ATTACH_NONE), o.optBoolean("auto", true)));
            }
        } catch (Exception ignored) { }
        return out;
    }

    static String ai(Context c) { return Site.get(get(c).getString(K_AI, Site.GEMINI)).key; }
    static void setAi(Context c, String key) { get(c).edit().putString(K_AI, key).apply(); }
    static String shareAi(Context c) { return Site.get(get(c).getString(K_SHARE_AI, Site.GEMINI)).key; }
    static void setShareAi(Context c, String key) { get(c).edit().putString(K_SHARE_AI, key).apply(); }

    static String sharePromptName(Context c) { return get(c).getString(K_SHARE_PROMPT, ""); }
    static void setSharePromptName(Context c, String name) {
        get(c).edit().putString(K_SHARE_PROMPT, name == null ? "" : name).apply();
    }

    /** The prompt chosen for shared pictures, or null (just attach them). */
    static Prompt sharePrompt(Context c) {
        String name = sharePromptName(c);
        if (name.isEmpty()) return null;
        for (Prompt p : prompts(c)) if (name.equals(p.name)) return p;
        return null;
    }

    static void savePrompts(Context c, List<Prompt> list) {
        JSONArray a = new JSONArray();
        try {
            for (Prompt p : list) {
                JSONObject o = new JSONObject();
                o.put("name", p.name); o.put("text", p.text); o.put("icon", p.icon);
                o.put("attach", p.attach); o.put("auto", p.autoSend);
                a.put(o);
            }
        } catch (Exception ignored) { }
        get(c).edit().putString(K_PROMPTS, a.toString()).apply();
    }
}
