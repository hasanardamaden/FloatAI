package com.floatai.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.webkit.CookieManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

public class SettingsActivity extends Activity {

    private static final int PICK_TREE = 35;
    private LinearLayout promptList, aiList, folderList;
    private Button addFolder;
    private List<Prefs.Prompt> prompts;
    private Button shareButton, shareAiButton;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        int pad = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(Color.WHITE);

        // top bar: back + title
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        View back = Toolbar.button(this, IconDrawable.BACK, "Back", false);
        back.setOnClickListener(v -> finish());
        bar.addView(back);
        String version = "";
        try { version = "  ·  " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (android.content.pm.PackageManager.NameNotFoundException ignored) { }
        TextView title = text("Settings" + version, 24, true);
        title.setPadding(dp(14), 0, 0, 0);
        bar.addView(title);
        root.addView(bar);

        root.addView(label("AI buttons"));
        root.addView(text("Check a name to show it. The first row is the leftmost button. "
                + "Hiding a button keeps its chat open and leaves your shared-picture choice unchanged.", 15, false));
        aiList = new LinearLayout(this);
        aiList.setOrientation(LinearLayout.VERTICAL);
        root.addView(aiList);
        renderAiButtons();

        root.addView(label("ChatGPT folders"));
        CheckBox folders = new CheckBox(this);
        folders.setText("Enable folder commands");
        folders.setTextColor(Color.BLACK);
        folders.setTextSize(17);
        folders.setMinHeight(dp(48));
        folders.setButtonTintList(android.content.res.ColorStateList.valueOf(Color.BLACK));
        folders.setChecked(FolderAccess.enabled(this));
        root.addView(folders);
        root.addView(text("In ChatGPT, tap Folders → Connect this chat, then ask in the chat. ChatGPT can list and search these "
                + "folders and subfolders and, if you allow it, read pages and get whole files. "
                + "You approve changes first. Switching off disconnects. Remove releases saved access.", 15, false));
        folderList = new LinearLayout(this);
        folderList.setOrientation(LinearLayout.VERTICAL);
        root.addView(folderList);
        addFolder = button("+ Add folder");
        addFolder.setOnClickListener(v -> {
            try {
                startActivityForResult(FolderAccess.picker(), PICK_TREE);
            } catch (android.content.ActivityNotFoundException e) {
                toast("Android's folder picker is unavailable.");
            }
        });
        root.addView(addFolder);
        folders.setOnCheckedChangeListener((v, on) -> {
            Prefs.get(this).edit().putBoolean(FolderAccess.ENABLED, on).apply();
            renderFolders();
        });
        renderFolders();

        // --- custom prompts ---
        root.addView(label("My prompt buttons"));
        root.addView(text("Shown on the floating toolbar. One tap can take a screenshot (or crop), "
                + "type your prompt and send it.", 14, false));
        promptList = new LinearLayout(this);
        promptList.setOrientation(LinearLayout.VERTICAL);
        root.addView(promptList);
        prompts = Prefs.prompts(this);
        renderPrompts();
        Button add = button("+ Add prompt button");
        add.setOnClickListener(v -> editPrompt(-1));
        root.addView(add);

        // --- pictures shared to Float AI ---
        root.addView(label("Pictures shared to Float AI"));
        root.addView(text("When another app shares pictures to Float AI (Share → Float AI, or Snap Note's "
                + "\"Ask AI\"), they open in the floating window, in the AI chosen here, with this prompt. "
                + "If the prompt is set to send automatically, it's sent right away. Snap Note's \"Quick AI\" "
                + "sends the selected prompt. Claude and ChatGPT may briefly show the window while sending. "
                + "ChatGPT shows status only in the bubble.", 14, false));
        shareAiButton = button("");
        shareAiButton.setOnClickListener(v -> chooseShareAi());
        root.addView(shareAiButton);
        shareButton = button("");
        shareButton.setOnClickListener(v -> chooseSharePrompt());
        root.addView(shareButton);
        updateShareButton();

        // --- toolbar buttons ---
        root.addView(label("Toolbar buttons"));
        for (String[] t : Prefs.TOOLBAR) {
            CheckBox cb = new CheckBox(this);
            cb.setText(t[1]);
            cb.setTextSize(16);
            cb.setTextColor(Color.BLACK);
            cb.setChecked(Prefs.showButton(this, t[0]));
            cb.setButtonTintList(android.content.res.ColorStateList.valueOf(Color.BLACK));
            cb.setOnCheckedChangeListener((x, on) -> Prefs.setShowButton(this, t[0], on));
            cb.setCompoundDrawablePadding(dp(8));
            root.addView(cb);
        }
        root.addView(text("These apply to the floating window and to the full-screen / split-screen view. "
                + "Hide and close are always shown.", 14, false));

        // --- other ---
        root.addView(label("Other"));
        CheckBox popup = new CheckBox(this);
        popup.setText("Pop-up on the bubble when an answer is ready");
        popup.setTextSize(16);
        popup.setTextColor(Color.BLACK);
        popup.setButtonTintList(android.content.res.ColorStateList.valueOf(Color.BLACK));
        popup.setChecked(Prefs.popup(this));
        popup.setOnCheckedChangeListener((x, on) -> Prefs.get(this).edit().putBoolean(Prefs.K_POPUP, on).apply());
        root.addView(popup);

        LinearLayout zoomRow = new LinearLayout(this);
        zoomRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView zl = text("Text size (%)", 16, false);
        zoomRow.addView(zl, new LinearLayout.LayoutParams(0, -2, 1));
        EditText zoom = new EditText(this);
        zoom.setInputType(InputType.TYPE_CLASS_NUMBER);
        zoom.setText(String.valueOf(Prefs.zoom(this)));
        zoom.setEms(4);
        zoomRow.addView(zoom);
        Button zs = button("Save");
        zs.setOnClickListener(v -> {
            int z = 100;
            try { z = Math.max(50, Math.min(250, Integer.parseInt(zoom.getText().toString().trim()))); }
            catch (Exception ignored) { }
            Prefs.get(this).edit().putInt(Prefs.K_ZOOM, z).apply();
            toast("Saved");
        });
        zoomRow.addView(zs);
        root.addView(zoomRow);

        Button overlay = button("\"Display over other apps\" permission");
        overlay.setOnClickListener(v -> startActivity(new Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))));
        root.addView(overlay);

        Button signOut = button("Sign out (Gemini, Claude, ChatGPT)");
        signOut.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage("Sign out of Gemini, Claude and ChatGPT in Float AI?")
                .setPositiveButton("Sign out", (d, w) -> {
                    CookieManager.getInstance().removeAllCookies(null);
                    CookieManager.getInstance().flush();
                    toast("Signed out. Restart Float AI.");
                })
                .setNegativeButton("Cancel", null).show());
        root.addView(signOut);

        root.addView(label("Tips"));
        root.addView(text(
                "• Quick Settings: pull down the panel, tap the pencil/edit icon and drag the "
              + "\"Gemini\", \"Gemini shot\" and \"Gemini crop\" tiles in.\n"
              + "• Bubble: tap = show/hide, long-press = screenshot, drag = move.\n"
              + "• Use AI buttons above to choose the shortcuts and their order in both views.\n"
              + "• For ChatGPT, sign in at chatgpt.com inside Float AI. If sign-in fails, update Android System WebView.\n"
              + "• Claude: sign in with your email (a code is sent to you). Google sign-in may not work inside the app.\n"
              + "• Capture Core installed: screenshots go through it, so \"Start now?\" is asked once for Float AI "
              + "and Snap Note together.\n"
              + "• Split view (Boox): open Float AI in one half. Screenshot then captures only the other half.\n"
              + "• The first screenshot after starting asks to share the screen: choose \"Entire screen\".\n"
              + "• Boox: long-press the Float AI icon → App optimization: don't freeze it in the background. "
              + "Refresh mode Balanced/Fast makes scrolling answers smoother.", 15, false));

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.WHITE);
        sv.addView(root);
        setContentView(sv);
    }

    @Override
    protected void onPause() {
        super.onPause();
        OverlayService s = OverlayService.instance;
        if (s != null) s.reloadSettings();
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != PICK_TREE || result != RESULT_OK || data == null) return;
        try {
            FolderAccess.add(this, data);
        } catch (IllegalArgumentException e) {
            toast(e.getMessage());
        } catch (SecurityException e) {
            toast("Couldn't save access. Choose a local folder again.");
        }
        renderFolders();
    }

    private void renderFolders() {
        folderList.removeAllViews();
        addFolder.setEnabled(FolderAccess.enabled(this));
        for (String tree : FolderAccess.roots(this)) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            String suffix = !FolderAccess.enabled(this) ? " (off)"
                    : !FolderAccess.granted(this, Uri.parse(tree), false) ? " (add again)"
                    : !FolderAccess.granted(this, Uri.parse(tree), true) ? " (read only)" : "";
            row.addView(text(FolderAccess.label(tree) + suffix, 16, false),
                    new LinearLayout.LayoutParams(0, -2, 1));
            Button remove = button("Remove");
            remove.setOnClickListener(v -> {
                FolderAccess.remove(this, tree);
                renderFolders();
            });
            row.addView(remove);
            folderList.addView(row);
        }
        if (OverlayService.instance != null) OverlayService.instance.reloadSettings();
    }

    private void renderAiButtons() {
        aiList.removeAllViews();
        List<Site> sites = Prefs.aiOrder(this);
        for (int i = 0; i < sites.size(); i++) {
            Site site = sites.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            CheckBox show = new CheckBox(this);
            show.setText(site.name);
            show.setTextSize(17);
            show.setTextColor(Color.BLACK);
            show.setMinHeight(dp(50));
            show.setButtonTintList(android.content.res.ColorStateList.valueOf(Color.BLACK));
            show.setChecked(Prefs.showButton(this, site.key));
            show.setOnCheckedChangeListener((v, checked) -> Prefs.setShowButton(this, site.key, checked));
            row.addView(show, new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(moveButton(site, i, -1, i > 0));
            row.addView(moveButton(site, i, 1, i + 1 < sites.size()));
            aiList.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private Button moveButton(Site site, int index, int delta, boolean enabled) {
        String direction = delta < 0 ? "Up" : "Down";
        Button b = button(direction);
        b.setContentDescription("Move " + site.name + (delta < 0 ? " left" : " right"));
        b.setMinHeight(dp(48));
        b.setMinWidth(dp(70));
        b.setTextColor(enabled ? Color.BLACK : Color.GRAY);
        b.setEnabled(enabled);
        b.setOnClickListener(v -> {
            Prefs.moveAi(this, index, delta);
            renderAiButtons();
        });
        return b;
    }

    // ---------------------------------------------------------------- prompt for shared pictures

    private void updateShareAiButton() {
        if (shareAiButton != null) shareAiButton.setText("Answered by: " + Site.get(Prefs.shareAi(this)).name);
    }

    private void chooseShareAi() {
        String[] items = new String[Site.ALL.length];
        int checked = 0;
        for (int i = 0; i < Site.ALL.length; i++) {
            items[i] = Site.ALL[i].name;
            if (Site.ALL[i].key.equals(Prefs.shareAi(this))) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("Which AI answers shared pictures?")
                .setSingleChoiceItems(items, checked, (d, which) -> {
                    Prefs.setShareAi(this, Site.ALL[which].key);
                    updateShareAiButton();
                    d.dismiss();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void updateShareButton() {
        updateShareAiButton();
        if (shareButton == null) return;
        Prefs.Prompt p = Prefs.sharePrompt(this);
        shareButton.setText(p == null ? "Prompt: none (just attach the pictures)"
                : "Prompt: " + p.name + (p.autoSend ? " · sends automatically" : " · you press send"));
    }

    private void chooseSharePrompt() {
        String[] items = new String[prompts.size() + 1];
        items[0] = "None (just attach the pictures)";
        String current = Prefs.sharePromptName(this);
        int checked = 0;
        for (int i = 0; i < prompts.size(); i++) {
            items[i + 1] = prompts.get(i).name;
            if (prompts.get(i).name.equals(current)) checked = i + 1;
        }
        new AlertDialog.Builder(this)
                .setTitle("Prompt for shared pictures")
                .setSingleChoiceItems(items, checked, (d, which) -> {
                    Prefs.setSharePromptName(this, which == 0 ? "" : prompts.get(which - 1).name);
                    updateShareButton();
                    d.dismiss();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ---------------------------------------------------------------- prompts

    private void renderPrompts() {
        updateShareButton();
        promptList.removeAllViews();
        if (prompts.isEmpty()) promptList.addView(text("(none yet)", 15, false));
        for (int i = 0; i < prompts.size(); i++) {
            final int idx = i;
            Prefs.Prompt p = prompts.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(8), dp(8), dp(4), dp(8));
            row.setBackground(box());
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(new IconDrawable(p.icon));
            row.addView(iv, new LinearLayout.LayoutParams(dp(28), dp(28)));
            String attach = p.attach == Prefs.ATTACH_SHOT ? "screenshot" : p.attach == Prefs.ATTACH_CROP ? "crop" : "no picture";
            TextView t = text(p.name + "\n" + attach + (p.autoSend ? " · sends automatically" : " · you press send"), 15, false);
            t.setPadding(dp(10), 0, 0, 0);
            row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
            Button edit = button("Edit");
            edit.setOnClickListener(v -> editPrompt(idx));
            row.addView(edit);
            Button del = button("Delete");
            del.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setMessage("Delete \"" + p.name + "\"?")
                    .setPositiveButton("Delete", (d, w) -> {
                        if (p.name.equals(Prefs.sharePromptName(this))) Prefs.setSharePromptName(this, "");
                        prompts.remove(idx);
                        Prefs.savePrompts(this, prompts);
                        renderPrompts();
                    })
                    .setNegativeButton("Cancel", null).show());
            row.addView(del);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, dp(4), 0, dp(4));
            promptList.addView(row, lp);
        }
    }

    private void editPrompt(int idx) {
        Prefs.Prompt existing = idx >= 0 ? prompts.get(idx) : null;
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(dp(18), dp(8), dp(18), 0);

        f.addView(text("Button name (short)", 14, true));
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint("e.g. Translate");
        f.addView(name);

        f.addView(text("Prompt", 14, true));
        EditText prompt = new EditText(this);
        prompt.setMinLines(2);
        prompt.setHint("e.g. Translate this into Turkish.");
        f.addView(prompt);

        f.addView(text("Icon", 14, true));
        final String[] icon = {existing != null ? existing.icon : IconDrawable.CUSTOM[0]};
        LinearLayout icons = new LinearLayout(this);
        View[] cells = new View[IconDrawable.CUSTOM.length];
        for (int i = 0; i < IconDrawable.CUSTOM.length; i++) {
            final String ic = IconDrawable.CUSTOM[i];
            FrameLayout cell = new FrameLayout(this);
            cell.setPadding(dp(6), dp(6), dp(6), dp(6));
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(new IconDrawable(ic));
            cell.addView(iv, new FrameLayout.LayoutParams(dp(28), dp(28)));
            cells[i] = cell;
            cell.setOnClickListener(v -> {
                icon[0] = ic;
                for (View c : cells) c.setBackground(null);
                v.setBackground(box());
            });
            if (ic.equals(icon[0])) cell.setBackground(box());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMargins(dp(2), 0, dp(2), 0);
            icons.addView(cell, lp);
        }
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.addView(icons);
        f.addView(hs);

        f.addView(text("Attach", 14, true));
        RadioGroup rg = new RadioGroup(this);
        String[] opts = {"Nothing", "Screenshot", "Crop (choose an area)"};
        for (int i = 0; i < opts.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setText(opts[i]);
            rb.setId(1000 + i);
            rb.setButtonTintList(android.content.res.ColorStateList.valueOf(Color.BLACK));
            rg.addView(rb);
        }
        f.addView(rg);

        CheckBox auto = new CheckBox(this);
        auto.setText("Send automatically");
        auto.setButtonTintList(android.content.res.ColorStateList.valueOf(Color.BLACK));
        f.addView(auto);

        if (existing != null) {
            name.setText(existing.name);
            prompt.setText(existing.text);
            rg.check(1000 + existing.attach);
            auto.setChecked(existing.autoSend);
        } else {
            rg.check(1000 + Prefs.ATTACH_SHOT);
            auto.setChecked(true);
        }

        ScrollView sv = new ScrollView(this);
        sv.addView(f);
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(existing == null ? "New prompt button" : "Edit prompt button")
                .setView(sv)
                .setPositiveButton("Save", null)
                .setNegativeButton("Cancel", null)
                .create();
        d.setOnShowListener(x -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String n = name.getText().toString().trim();
            String t = prompt.getText().toString().trim();
            if (n.isEmpty() || t.isEmpty()) { toast("Enter a name and a prompt"); return; }
            int attach = Math.max(0, rg.getCheckedRadioButtonId() - 1000);
            Prefs.Prompt p = new Prefs.Prompt(n, t, icon[0], attach, auto.isChecked());
            if (existing != null && existing.name.equals(Prefs.sharePromptName(this))) Prefs.setSharePromptName(this, n);
            if (idx >= 0) prompts.set(idx, p); else prompts.add(p);
            Prefs.savePrompts(this, prompts);
            renderPrompts();
            d.dismiss();
        }));
        d.show();
    }

    // ---------------------------------------------------------------- helpers

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private GradientDrawable box() {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.WHITE);
        g.setStroke(dp(2), Color.BLACK);
        g.setCornerRadius(dp(8));
        return g;
    }

    private TextView text(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(Color.BLACK);
        if (bold) t.setTypeface(null, Typeface.BOLD);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    private TextView label(String s) {
        TextView t = text(s, 18, true);
        t.setPadding(0, dp(20), 0, dp(4));
        return t;
    }

    private Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        return b;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
