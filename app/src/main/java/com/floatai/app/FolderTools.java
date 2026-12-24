package com.floatai.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONTokener;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One per ChatGPT WebView. Only native taps can start a run or approve a change. */
final class FolderTools implements SharedPreferences.OnSharedPreferenceChangeListener {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context ui;
    private final boolean overlay;
    private final WebView web;
    private final LinearLayout toolbar;
    private AutoFolders auto;
    private List<FileTask.Edit> reverse = Collections.emptyList();
    /** The approved part of a proposal while it runs. */
    private List<FileTask.Edit> applying;
    private AlertDialog dialog;
    private Runnable closing;
    private StudyTree active;
    private FolderSession session;
    private List<StudyTree.Change> undo = Collections.emptyList();
    private String undoRoot;
    private int generation, permissionsVersion;
    private String address;
    private long expires;

    FolderTools(Context ui, boolean overlay, WebView web, LinearLayout toolbar) {
        this.toolbar = toolbar;
        this.ui = ui;
        this.overlay = overlay;
        this.web = web;
        Prefs.get(ui).registerOnSharedPreferenceChangeListener(this);
    }

    @Override public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
        if (key == null || FolderAccess.ENABLED.equals(key) || FolderAccess.ROOTS.equals(key)) reset();
    }

    /** The window is closed or shows another AI. A connected chat waits until it's back. */
    void pause() {
        quiet();
        if (auto != null) auto.suspend(true);
    }

    /** The ChatGPT window is on screen again. */
    void resume() {
        if (auto == null) return;
        auto.suspend(false);
        relabel();
    }

    /** The toolbar was rebuilt. */
    void relabel() { taskLabel(auto == null ? null : auto.label()); }

    private void quiet() {
        generation++;
        if (active != null) active.stop.cancel();
        active = null;
        closing = null;
        if (dialog != null) dialog.dismiss();
        dialog = null;
        if (auto != null && applying == null) auto.askAgain();
    }

    void reset() {
        permissionsVersion++;
        quiet();
        stopTask();
        session = null;
        undo = Collections.emptyList();
        reverse = Collections.emptyList();
        main.removeCallbacks(expire);
    }

    void destroy() {
        reset();
        Prefs.get(ui).unregisterOnSharedPreferenceChangeListener(this);
    }

    private final Runnable expire = () -> {
        if (auto != null) extend(); // a connected chat has its own limit
        else reset();
    };
    private void extend() {
        expires = SystemClock.elapsedRealtime() + 30 * 60_000L;
        main.removeCallbacks(expire);
        main.postDelayed(expire, 30 * 60_000L);
    }

    private boolean available() {
        return FolderAccess.enabled(ui) && web.isShown() && web.isAttachedToWindow()
                && AutoFolders.normalChat(web.getUrl());
    }

    private boolean live() {
        String here = web.getUrl();
        if (!available() || SystemClock.elapsedRealtime() >= expires
                || !(AutoFolders.sameChat(address, here) || newConversation(address, here))) {
            quiet();
            toast("Chat or folder access changed. Open Folders again.");
            return false;
        }
        address = here;
        return true;
    }

    void open() {
        if (auto != null) {
            quiet();
            stopTask();
            toast("Disconnected. ChatGPT can't use your folders any more.");
            return;
        }
        if (!available()) { toast("Enable folders in Settings and open ChatGPT."); return; }
        if (FolderAccess.roots(ui).isEmpty()) {
            toast("Choose a folder in Settings → ChatGPT folders → Add folder.");
            return;
        }
        if (SystemClock.elapsedRealtime() >= expires) reset();
        quiet();
        extend();
        address = web.getUrl();
        if (session != null && !AutoFolders.sameChat(session.chat, address) && !newConversation(session.chat, address))
            session = null;
        LinearLayout body = column();
        button(body, "Connect this chat", () -> taskSetup(true));
        text(body, "Then just ask in the chat. ChatGPT can list, search, read and get files, and propose changes.", false);
        button(body, "Connect and ask", () -> taskSetup(false));
        text(body, "The same, starting with a question about your files.", false);
        if (!reverse.isEmpty()) button(body, "Undo moves and renames…", () -> reviewEdits(reverse, true));
        if (session != null && !session.shared.isEmpty()) {
            text(body, "Current folder\n" + FolderAccess.label(session.root), true);
            button(body, "Review ChatGPT reply", this::reviewReply);
            button(body, "Choose more files", () -> choose(session, ""));
        }
        if (!undo.isEmpty()) button(body, "Undo last rename…", () -> reviewChanges(undoRoot, undo, true));
        text(body, "Or choose files manually", true);
        button(body, "Suggest names", () -> selectRoot(true));
        button(body, "Ask about files", () -> selectRoot(false));
        if (session != null || !undo.isEmpty() || !reverse.isEmpty()) button(body, "End session and clear undo", this::reset);
        show("ChatGPT folders", body);
    }

    private void taskLabel(String status) {
        TextView button = toolbar.findViewWithTag(Toolbar.FOLDER_TAG);
        if (button != null) {
            button.setText(status == null ? "Folders" : "Stop · " + status);
            button.setContentDescription(status == null ? "Folders" : "Stop file task. " + status);
        }
    }

    private void stopTask() {
        if (auto != null) auto.cancel();
        auto = null;
        taskLabel(null);
    }

    private void taskSetup(boolean connect) {
        if (!AutoFolders.normalChat(address)) {
            info("Open a normal chat", "Start a new ChatGPT chat or open an existing conversation.");
            return;
        }
        LinearLayout body = column();
        EditText question = input("Find my circuit notes and move them to Courses", 1200);
        question.setMinLines(2);
        question.setMaxLines(5);
        question.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        if (!connect) body.addView(question);
        text(body, "Search these folders and subfolders", true);
        List<String> roots = FolderAccess.roots(ui);
        List<CheckBox> boxes = new ArrayList<>();
        for (String root : roots) {
            CheckBox box = check(FolderAccess.label(root), roots.size() <= FileTask.MAX_ROOTS);
            boxes.add(box);
            body.addView(box);
        }
        text(body, (connect ? "Connecting posts the folder names and instructions in this chat. "
                : "This posts your question, the folder names and matching filenames in this chat. ")
                + "ChatGPT can then request names and paths in these folders and their subfolders. "
                + "Choose only folders you are fine with sharing.", false);
        CheckBox read = check("Send requested pages and files automatically", true);
        body.addView(read);
        text(body, "You approve every change first. The connection waits while this window is closed. "
                + "It ends when you tap Stop on the toolbar, start a new chat, or after 30 minutes without a file request.", false);
        button(body, connect ? "Connect" : "Start and send", () -> {
            String prompt = question.getText().toString().trim();
            if (!connect && prompt.isEmpty()) { toast("Enter your question or instruction."); return; }
            List<String> selected = new ArrayList<>();
            for (int i = 0; i < boxes.size(); i++) if (boxes.get(i).isChecked()) selected.add(roots.get(i));
            if (selected.isEmpty() || selected.size() > FileTask.MAX_ROOTS) {
                toast("Choose 1 to " + FileTask.MAX_ROOTS + " folders.");
                return;
            }
            dialog.dismiss();
            session = null;
            extend();
            auto = new AutoFolders(web, IO, selected, read.isChecked(), new AutoFolders.Listener() {
                @Override public void status(String status) { taskLabel(status); }
                @Override public void notice(String text) { toast(text); }
                @Override public void review(List<FileTask.Edit> changes) {
                    extend();
                    address = web.getUrl();
                    reviewEdits(changes, false);
                }
                @Override public void fallback(String reason, String pairing) {
                    extend();
                    address = web.getUrl();
                    LinearLayout help = column();
                    text(help, reason + " You can copy the outgoing text, which may contain folder names or document text, "
                            + "then paste and send it in this same chat. Keep your existing draft safe first.", false);
                    button(help, "Copy message", () -> {
                        if (auto == null) return;
                        android.content.ClipboardManager clipboard = ui.getSystemService(android.content.ClipboardManager.class);
                        if (clipboard == null) { toast("Clipboard unavailable."); return; }
                        android.content.ClipData data = android.content.ClipData.newPlainText("Float AI", pairing);
                        android.os.PersistableBundle flags = new android.os.PersistableBundle();
                        flags.putBoolean("android.content.extra.IS_SENSITIVE", true);
                        data.getDescription().setExtras(flags);
                        clipboard.setPrimaryClip(data);
                        closing = null;
                        dialog.dismiss();
                        auto.waitForPaste();
                    });
                    show("Send this message yourself", help);
                    closing = () -> { stopTask(); toast("Disconnected."); };
                }
                @Override public void finish(String error) {
                    auto = null;
                    taskLabel(null);
                    if (error == null) return;
                    if (!available()) { toast(error); return; }
                    address = web.getUrl();
                    extend();
                    info("Folders disconnected", error);
                }
            });
            auto.start(connect ? null : prompt);
        });
        show(connect ? "Connect this chat" : "Automatic task", body);
    }

    private void reviewEdits(List<FileTask.Edit> edits, boolean restoring) {
        LinearLayout body = column();
        text(body, "Only checked actions will run. Keep any new folders their files need. "
                + "You can undo the last batch of moves and renames in this window. Copies and new folders stay.", false);
        List<CheckBox> boxes = new ArrayList<>();
        for (FileTask.Edit edit : edits) {
            CheckBox box = check(edit.description(), true);
            boxes.add(box);
            body.addView(box);
        }
        button(body, restoring ? "Undo checked changes" : "Apply checked changes", () -> {
            List<FileTask.Edit> approved = new ArrayList<>();
            for (int i = 0; i < edits.size(); i++) if (boxes.get(i).isChecked()) approved.add(edits.get(i));
            if (approved.isEmpty()) { toast("No actions selected."); return; }
            boolean chat = auto != null && !restoring;
            closing = null;
            applying = chat ? approved : null;
            work(approved.get(0).target().tree(), "Applying changes…",
                    tree -> new FileEdits(ui, tree.stop).apply(approved),
                    result -> {
                        if (chat && result.completed() == approved.size()) {
                            toast(result.completed() == 1 ? "Change done." : result.completed() + " changes done.");
                            return;
                        }
                        info("File results", result.report() + (result.undo().isEmpty() ? ""
                            : "\n\nTo reverse this, use Folders → Undo moves and renames."));
                    });
        });
        show(restoring ? "Review undo" : "Review file changes", body);
        if (auto != null && !restoring) closing = auto::declined;
    }

    // A newly submitted chat changes from / to /c/<id>. Pin once a *valid* reply has been seen.
    private static boolean newConversation(String before, String after) {
        String now = AutoFolders.chatPath(after);
        return "/".equals(AutoFolders.chatPath(before)) && now != null && now.contains("/c/");
    }

    private void selectRoot(boolean naming) {
        List<String> roots = FolderAccess.roots(ui);
        if (roots.size() == 1) { scan(roots.get(0), naming); return; }
        LinearLayout body = column();
        for (String root : roots) button(body, FolderAccess.label(root), () -> scan(root, naming));
        show("Choose one folder", body);
    }

    private interface Work<T> { T run(StudyTree tree) throws IOException; }
    private interface Done<T> { void finish(T result); }

    private <T> void work(String root, String message, Work<T> job, Done<T> done) {
        if (!live()) return;
        StudyTree tree = new StudyTree(ui, root);
        active = tree;
        int ticket = ++generation, version = permissionsVersion;
        LinearLayout body = column();
        text(body, FolderAccess.label(root), false);
        show(message, body);
        if (dialog == null) return;
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setText("Stop");
        IO.execute(() -> {
            try {
                T result = job.run(tree);
                main.post(() -> {
                    // A pause can interrupt an approved batch between files. Keep confirmed undo
                    // entries even then, but never resurrect a session after access was disabled.
                    if (result instanceof StudyTree.Result edits && version == permissionsVersion) {
                        session = null;
                        if (!edits.undo().isEmpty()) {
                            reverse = Collections.emptyList();
                            undo = edits.undo();
                            undoRoot = root;
                        }
                    }
                    if (result instanceof FileEdits.Result edits && version == permissionsVersion) {
                        session = null;
                        if (!edits.undo().isEmpty()) {
                            reverse = edits.undo();
                            undo = Collections.emptyList();
                        }
                        // Also when the window was closed meanwhile. The chat hears about it later.
                        if (auto != null && applying != null) auto.applied(edits, applying);
                        applying = null;
                    }
                    if (ticket != generation || !live()) return;
                    active = null;
                    if (dialog == null || !dialog.isShowing()) return;
                    dialog.dismiss();
                    done.finish(result);
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (auto != null && applying != null)
                        auto.refused(e instanceof IOException || e instanceof IllegalArgumentException ? e.getMessage() : null);
                    applying = null;
                    if (ticket != generation || !live()) return;
                    active = null;
                    info("Folder action stopped", e instanceof IOException || e instanceof IllegalArgumentException
                            ? e.getMessage() : "Check folder access in Settings and try again.");
                });
            }
        });
    }

    private void scan(String root, boolean naming) {
        work(root, "Looking for documents…", tree -> {
            tree.check(naming);
            return tree.scan();
        }, result -> {
            FolderSession next = new FolderSession(root, result, naming, address);
            if (next.filter("").isEmpty()) {
                info("No matching files", "Choose a local folder with " + (naming ? "renamable " : "")
                        + "PDF, TXT, MD, JPG, PNG or WebP files.");
                return;
            }
            choose(next, "");
        });
    }

    /** Bounded view count even with large trees. Paging preserves selection. Changing the filter resets it. */
    private void choose(FolderSession next, String query) {
        new Selection(next, query).open();
    }

    private final class Selection {
        final FolderSession next;
        final Set<Integer> ids = new LinkedHashSet<>();
        final LinearLayout body = column(), rows = column();
        final EditText search = input("Filter by file or subfolder", 100);
        final CheckBox pages = check("Include first pages (up to 4 files)", false);
        final TextView count;
        final int limit;
        List<Integer> matches;
        int offset;

        Selection(FolderSession next, String query) {
            this.next = next;
            limit = next.naming ? FolderRules.MAX_PAGES : FolderRules.MAX_FILES;
            text(body, FolderAccess.label(next.root), true);
            if (next.catalog.partial()) text(body, "Partial scan. For missing files, choose a smaller folder.", true);
            text(body, next.naming ? "Review up to 4 first pages. Likely unnamed files are checked first."
                    : "Select up to 30 names. Add your question in the ChatGPT draft.", false);
            search.setText(query);
            body.addView(search);
            if (!next.naming) body.addView(pages);
            count = text(body, "", true);
            LinearLayout actions = new LinearLayout(ui);
            button(actions, "Clear", () -> { ids.clear(); render(); });
            button(actions, "Preview", this::preview);
            body.addView(actions);
            body.addView(rows);
            matches = next.filter(query);
            checkLikelyNames();
        }

        void checkLikelyNames() {
            if (next.naming) {
                for (int id : matches) {
                    if (ids.size() == limit || !FolderRules.generic(next.doc(id).name())) break;
                    if (!next.shared.contains(id)) ids.add(id);
                }
            }
        }

        void open() {
            search.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
                @Override public void afterTextChanged(Editable s) {
                    matches = next.filter(s.toString());
                    ids.clear();
                    checkLikelyNames();
                    offset = 0;
                    render();
                }
            });
            render();
            show(next.naming ? "Suggest names" : "Ask about files", body);
        }

        void count() {
            count.setText(ids.size() + " selected   •   " + matches.size() + " matches");
        }

        void render() {
            count();
            rows.removeAllViews();
            int end = Math.min(offset + 20, matches.size());
            if (offset != 0 || end < matches.size()) {
                LinearLayout nav = new LinearLayout(ui);
                if (offset != 0) button(nav, "Previous", () -> { offset -= 20; render(); });
                if (end < matches.size()) button(nav, "Next 20", () -> { offset += 20; render(); });
                rows.addView(nav);
            }
            for (int n = offset; n < end; n++) {
                int id = matches.get(n);
                CheckBox box = check(next.path(id), ids.contains(id));
                box.setOnCheckedChangeListener((v, checked) -> {
                    if (!checked) ids.remove(id);
                    else if (ids.size() < limit) ids.add(id);
                    else { v.setChecked(false); toast("Choose up to " + limit + " files."); }
                    count();
                });
                rows.addView(box);
            }
        }

        void preview() {
            if (ids.isEmpty()) { toast("Select at least one file."); return; }
            if (next.naming || pages.isChecked()) {
                if (ids.size() > FolderRules.MAX_PAGES) { toast("Choose up to 4 first pages."); return; }
                List<FolderRules.Item> wanted = new ArrayList<>();
                for (int id : ids) wanted.add(new FolderRules.Item(id, 1, ""));
                prepare(next, wanted);
            } else {
                List<StudyPages.Page> names = new ArrayList<>();
                for (int id : ids) names.add(new StudyPages.Page("ID " + id + " • " + next.path(id), "", null, null));
                share(next, ids, names, "");
            }
        }
    }

    private record Batch(Set<Integer> ids, List<StudyPages.Page> pages, String errors) {}

    private void prepare(FolderSession next, List<FolderRules.Item> wanted) {
        work(next.root, "Preparing previews…", tree -> {
            List<StudyPages.Page> pages = new ArrayList<>();
            Set<Integer> ids = new LinkedHashSet<>();
            StringBuilder errors = new StringBuilder();
            try (StudyPages reader = new StudyPages(ui)) {
                for (FolderRules.Item i : wanted) {
                    tree.stop.throwIfCanceled();
                    StudyTree.Doc doc = next.doc(i.id());
                    try {
                        pages.add(reader.read(tree, doc, i.id(), i.page()));
                        ids.add(i.id());
                    } catch (IOException e) {
                        errors.append(doc.name()).append(" — ").append(e.getMessage()).append('\n');
                    }
                }
            }
            return new Batch(ids, pages, errors.toString());
        }, batch -> {
            if (batch.pages.isEmpty()) info("No previews available", batch.errors);
            else share(next, batch.ids, batch.pages, batch.errors);
        });
    }

    private void share(FolderSession next, Set<Integer> ids, List<StudyPages.Page> pages, String errors) {
        LinearLayout body = column();
        StringBuilder data = new StringBuilder();
        List<String[]> files = new ArrayList<>();
        text(body, "Adding these items puts them on chatgpt.com and can start an upload immediately. "
                + "Check the draft, then press Send. For commands, return to Folders → Review ChatGPT reply.", false);
        if (!errors.isEmpty()) text(body, "Skipped\n" + errors, true);
        for (StudyPages.Page page : pages) {
            text(body, page.label(), true);
            data.append(page.label()).append('\n');
            if (page.file() != null) {
                ImageView image = new ImageView(ui);
                image.setImageBitmap(page.thumbnail());
                image.setAdjustViewBounds(true);
                image.setMaxHeight(dp(340));
                body.addView(image, new LinearLayout.LayoutParams(-1, -2));
                files.add(page.file());
            } else if (!page.text().isEmpty()) {
                text(body, page.text(), false);
                data.append(page.text()).append('\n');
            }
        }
        button(body, "Add to ChatGPT", () -> {
            if (!live() || !FolderAccess.granted(ui, Uri.parse(next.root), false)) {
                toast("Access ended. Check your folders in Settings.");
                return;
            }
            String script = WebSetup.folderDraft(files, next.prompt(data.toString()), address);
            dialog.dismiss();
            int ticket = generation;
            web.evaluateJavascript(script, ok -> {
                if (ticket != generation || !live()) return;
                if (!"true".equals(ok)) {
                    toast("Check the current chat and clear any draft before trying again.");
                    return;
                }
                session = next;
                next.shared.addAll(ids);
                next.chat = address;
                extend();
            });
        });
        show("Review before sharing", body);
    }

    private void reviewReply() {
        if (!live()) return;
        int ticket = generation;
        dialog.dismiss();
        web.evaluateJavascript(ChatGpt.FOLDER_REPLY, result -> {
            if (ticket != generation || !live()) return;
            try {
                Object block = new JSONTokener(result == null ? "null" : result).nextValue();
                if (block instanceof String) { handle((String) block); return; }
            } catch (org.json.JSONException ignored) { }
            paste("Wait for ChatGPT to finish. If the command wasn't detected, paste its code block below.");
        });
    }

    private void paste(String message) {
        LinearLayout body = column();
        text(body, message, false);
        EditText input = input("Paste command without code fences", FolderRules.MAX_REPLY + 1);
        input.setMinLines(3);
        body.addView(input);
        button(body, "Review command", () -> handle(input.getText().toString()));
        show("Review reply", body);
    }

    private void handle(String block) {
        if (!live() || session == null) return;
        try {
            FolderRules.Reply reply = FolderRules.parse(block, session.token, session.shared);
            session.chat = address;
            switch (reply.action()) {
                case FIND -> choose(session, reply.search());
                case RENAME -> reviewChanges(session.root, session.changes(reply), false);
                case READ -> {
                    LinearLayout body = column();
                    text(body, "ChatGPT requested these pages. Review them locally first.", false);
                    for (FolderRules.Item item : reply.items())
                        text(body, session.path(item.id()) + "  •  page " + item.page(), true);
                    button(body, "Preview requested pages", () -> prepare(session, reply.items()));
                    show("Read request", body);
                }
            }
        } catch (IllegalArgumentException e) { paste(e.getMessage()); }
    }

    private void reviewChanges(String root, List<StudyTree.Change> changes, boolean restoring) {
        LinearLayout body = column();
        text(body, FolderAccess.label(root), true);
        text(body, "Only checked files will change. No moves or deletions. Undo is available in this window "
                + "until the next rename or the session ends.", false);
        List<CheckBox> boxes = new ArrayList<>();
        for (StudyTree.Change change : changes) {
            String relative = change.doc().id().substring(FolderAccess.label(root).length() + 1);
            CheckBox box = check(relative + "\n→ " + change.next(), true);
            boxes.add(box);
            body.addView(box);
        }
        button(body, restoring ? "Restore checked names" : "Rename checked files", () -> {
            List<StudyTree.Change> approved = new ArrayList<>();
            for (int i = 0; i < boxes.size(); i++) if (boxes.get(i).isChecked()) approved.add(changes.get(i));
            if (approved.isEmpty()) { toast("No files selected."); return; }
            work(root, "Renaming…", tree -> tree.rename(approved), result -> {
                StringBuilder report = new StringBuilder(result.undo().size() + " of " + approved.size() + " changed.\n");
                for (String note : result.notes()) report.append(note).append('\n');
                for (StudyTree.Change c : result.undo()) report.append("\n").append(c.next())
                        .append("\n→ ").append(c.doc().name()).append('\n');
                if (!result.undo().isEmpty()) report.append("\nUndo in Folders before ending this session.");
                info("Rename results", report.toString());
            });
        });
        show(restoring ? "Review undo" : "Review names", body);
    }

    // Same native dialogs in the activity and the overlay. The web page cannot click these controls.
    private int dp(int value) { return Toolbar.dp(ui, value); }

    private LinearLayout column() {
        LinearLayout body = new LinearLayout(ui);
        body.setOrientation(LinearLayout.VERTICAL);
        return body;
    }

    private TextView text(LinearLayout body, String label, boolean bold) {
        TextView view = new TextView(ui);
        view.setText(label);
        view.setTextSize(16);
        view.setTextColor(Color.BLACK);
        view.setPadding(0, dp(8), 0, dp(6));
        if (bold) view.setTypeface(null, Typeface.BOLD);
        body.addView(view);
        return view;
    }

    private CheckBox check(String label, boolean checked) {
        CheckBox box = new CheckBox(ui);
        box.setText(label);
        box.setTextSize(16);
        box.setMinHeight(dp(50));
        box.setTextColor(Color.BLACK);
        box.setButtonTintList(android.content.res.ColorStateList.valueOf(Color.BLACK));
        box.setChecked(checked);
        box.setFilterTouchesWhenObscured(true);
        return box;
    }

    private EditText input(String hint, int max) {
        EditText input = new EditText(ui);
        input.setHint(hint);
        input.setTextSize(16);
        input.setTextColor(Color.BLACK);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});
        return input;
    }

    private void button(LinearLayout body, String label, Runnable action) {
        Button button = new Button(ui);
        button.setText(label);
        button.setTextColor(Color.BLACK);
        button.setAllCaps(false);
        button.setMinHeight(dp(50));
        button.setFilterTouchesWhenObscured(true);
        button.setOnClickListener(v -> { if (live()) action.run(); });
        body.addView(button);
    }

    private void show(String title, LinearLayout body) {
        closing = null;
        if (dialog != null) dialog.dismiss();
        ScrollView scroll = new ScrollView(ui);
        body.setPadding(dp(20), dp(6), dp(20), dp(8));
        scroll.addView(body);
        dialog = new AlertDialog.Builder(ui).setTitle(title).setView(scroll)
                .setNegativeButton("Close", null).create();
        if (overlay) dialog.getWindow().setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(closed -> {
            if (closed != dialog) return;
            dialog = null;
            Runnable then = closing;
            closing = null;
            if (active != null) quiet();
            else if (then != null) then.run();
        });
        try { dialog.show(); }
        catch (WindowManager.BadTokenException | SecurityException e) {
            quiet();
            toast("Open Folders in the full-screen app.");
        }
    }

    private void info(String title, String message) {
        LinearLayout body = column();
        text(body, message, false);
        show(title, body);
    }

    private void toast(String message) { Toast.makeText(ui, message, Toast.LENGTH_LONG).show(); }
}
