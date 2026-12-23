package com.floatai.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/** The icon toolbar, shared by the floating window and the full-screen / split-screen app. */
final class Toolbar {

    static final int FLOATING = 0, SCREEN = 1;

    interface Actions {
        void shot();
        void crop();
        void gallery();
        void doc();
        void prompt(int index);
        void newChat();
        /** Show this AI's page. */
        void ai(String key);
        /** The AI shown now. */
        String currentAi();
        void size();      // floating only
        void full();      // floating only
        void hide();      // floating only
        void close();     // floating only
        void floatMode(); // screen only
        void settings();  // screen only
    }

    private Toolbar() { }

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static GradientDrawable box(Context c, int fill, int strokeDp, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setStroke(dp(c, strokeDp), Color.BLACK);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    /** A button: icon (+ optional label), 50 dp tall so it's easy to hit. */
    static View button(Context c, String icon, String label, boolean bold) {
        LinearLayout b = new LinearLayout(c);
        b.setGravity(Gravity.CENTER);
        b.setBackground(box(c, Color.WHITE, 2, 10));
        int padH = dp(c, label == null ? 9 : 10);
        b.setPadding(padH, dp(c, 6), label == null ? padH : dp(c, 12), dp(c, 6));
        ImageView iv = new ImageView(c);
        iv.setImageDrawable(new IconDrawable(icon));
        b.addView(iv, new LinearLayout.LayoutParams(dp(c, 30), dp(c, 30)));
        if (label != null) {
            TextView t = new TextView(c);
            t.setText(label);
            t.setTextColor(Color.BLACK);
            t.setTextSize(16);
            t.setMaxLines(1);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setMaxWidth(dp(c, 130));
            if (bold) t.setTypeface(null, Typeface.BOLD);
            t.setPadding(dp(c, 6), 0, 0, 0);
            b.addView(t);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(c, 50));
        lp.setMargins(dp(c, 3), 0, dp(c, 3), 0);
        b.setLayoutParams(lp);
        return b;
    }

    /** Changes the text of a button made by {@link #button}. */
    static void setLabel(View button, String label) {
        if (button instanceof LinearLayout && ((LinearLayout) button).getChildCount() > 1) {
            ((TextView) ((LinearLayout) button).getChildAt(1)).setText(label);
        }
    }

    /** Text button for the AI switch: the one shown now is black with white text. */
    private static View aiButton(Context c, String label, boolean on) {
        TextView t = new TextView(c);
        t.setText(label);
        t.setTextSize(16);
        t.setTypeface(null, Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(on ? Color.WHITE : Color.BLACK);
        t.setBackground(box(c, on ? Color.BLACK : Color.WHITE, 2, 10));
        t.setPadding(dp(c, 12), 0, dp(c, 12), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(c, 50));
        lp.setMargins(dp(c, 3), 0, dp(c, 3), 0);
        t.setLayoutParams(lp);
        return t;
    }

    private static void add(Context c, LinearLayout row, String icon, String label, View.OnClickListener l) {
        View v = button(c, icon, label, label != null);
        v.setOnClickListener(l);
        row.addView(v);
    }

    static void build(Context c, LinearLayout row, int mode, Actions a) {
        row.removeAllViews();
        // Keep the original two providers and every existing action in place.
        String now = a.currentAi();
        for (Site s : Site.ALL) {
            if (s.isChatGpt()) continue;
            View b = aiButton(c, s.name, s.key.equals(now));
            b.setOnClickListener(v -> { if (!s.key.equals(a.currentAi())) a.ai(s.key); });
            row.addView(b);
        }
        row.addView(new View(c), new LinearLayout.LayoutParams(dp(c, 10), 1));
        if (Prefs.showButton(c, IconDrawable.SHOT)) add(c, row, IconDrawable.SHOT, null, v -> a.shot());
        if (Prefs.showButton(c, IconDrawable.CROP)) add(c, row, IconDrawable.CROP, null, v -> a.crop());
        if (Prefs.showButton(c, IconDrawable.GALLERY)) add(c, row, IconDrawable.GALLERY, null, v -> a.gallery());
        if (Prefs.showButton(c, IconDrawable.DOC)) add(c, row, IconDrawable.DOC, null, v -> a.doc());
        List<Prefs.Prompt> ps = Prefs.prompts(c);
        for (int i = 0; i < ps.size(); i++) {
            final int idx = i;
            add(c, row, ps.get(i).icon, ps.get(i).name, v -> a.prompt(idx));
        }
        row.addView(new View(c), new LinearLayout.LayoutParams(dp(c, 10), 1));
        if (Prefs.showButton(c, IconDrawable.NEW)) add(c, row, IconDrawable.NEW, null, v -> a.newChat());
        if (mode == FLOATING) {
            if (Prefs.showButton(c, IconDrawable.SIZE)) add(c, row, IconDrawable.SIZE, null, v -> a.size());
            if (Prefs.showButton(c, IconDrawable.FULL)) add(c, row, IconDrawable.FULL, null, v -> a.full());
            add(c, row, IconDrawable.MIN, null, v -> a.hide());
            add(c, row, IconDrawable.CLOSE, null, v -> a.close());
        } else {
            add(c, row, IconDrawable.FLOAT, null, v -> a.floatMode());
            add(c, row, IconDrawable.SETTINGS, null, v -> a.settings());
        }
        // Appending here preserves the touch positions in both modes, including custom prompts.
        Site chat = Site.get(Site.CHATGPT);
        if (Prefs.showButton(c, chat.key) || chat.key.equals(now)) {
            View b = aiButton(c, chat.name, chat.key.equals(now));
            b.setOnClickListener(v -> { if (!chat.key.equals(a.currentAi())) a.ai(chat.key); });
            row.addView(b);
        }
    }
}
