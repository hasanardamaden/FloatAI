package com.floatai.app;

import android.content.Context;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.OperationCanceledException;
import android.os.SystemClock;
import android.webkit.WebView;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * One folder session with one ChatGPT conversation. It runs until Stop, a new chat, or 30 minutes
 * without a file request. While the window is closed or another chat is open it only waits, so
 * nothing is read or sent unseen. No permanent page hooks or file bridge. Only this controller may
 * send a message, and only the native approval dialog can turn a proposal into file operations.
 */
final class AutoFolders {
    interface Listener {
        void status(String status);
        void notice(String text);
        /** The page can't be operated. The person can paste this message instead. */
        void fallback(String reason, String message);
        void review(List<FileTask.Edit> changes);
        void finish(String error);
    }

    /** One message on its way into the chat. */
    private record Outgoing(String marker, String text, List<String[]> files) {}
    /** Either a message, or changes that need approval first. */
    private record Turn(Outgoing message, List<FileTask.Edit> changes) {}
    private interface Work { Turn run() throws IOException; }

    private static final long IDLE = 30 * 60_000L;
    private static final int MAX_FILE = 10_000_000, MAX_TOTAL = 15_000_000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final CancellationSignal stop = new CancellationSignal();
    private final Context app;
    private final WebView web;
    private final Executor worker;
    private final Listener listener;
    private final FileTask task;
    private final List<StudyTree> roots = new ArrayList<>();
    private final Map<String,StudyTree> byTree = new HashMap<>();
    private final Runnable tick = this::tick;

    // Main thread only.
    private boolean closed, suspended, working, sending, paired, resent;
    private String path, marker, handled = "", label;
    private Outgoing outgoing;
    private List<FileTask.Edit> review;
    private boolean asked;
    private int unseen, missing, attempts, manual, noEditor, rejected;
    private boolean draftNotice;
    private long until;
    // Worker only.
    private long scanned, scanCost;

    AutoFolders(WebView web, Executor worker, List<String> selected, boolean pages, Listener listener) {
        this.web = web;
        this.worker = worker;
        this.listener = listener;
        app = web.getContext().getApplicationContext();
        path = rawPath(web.getUrl()); // the chat you connected, not one you open meanwhile
        task = new FileTask(pages);
        for (String tree : selected) {
            StudyTree root = new StudyTree(app, tree, stop);
            roots.add(root);
            byTree.put(tree, root);
        }
    }

    // ---------------------------------------------------------------- which page is a private chat

    static boolean normalChat(String url) { return chatPath(url) != null; }

    // ChatGPT has several conversation routes. Check origin and exclude non-chat surfaces.
    // The page script proves which conversation it is, not a guessed conversation ID format.
    static String chatPath(String address) {
        if (address == null) return null;
        int end = address.length();
        for (char delimiter : new char[]{'?', '#'}) {
            int i = address.indexOf(delimiter);
            if (i >= 0) end = Math.min(end, i);
        }
        String base = address.substring(0, end);
        if (Site.forUrl(base) != Site.get(Site.CHATGPT)) return null;
        String path = java.net.URI.create(base).getPath();
        if (path == null || path.isEmpty()) return "/";
        if (path.contains("//") || path.contains("\\") || path.matches(".*[\\p{Cntrl}].*")) return null;
        for (String segment : path.split("/")) {
            switch (segment.toLowerCase(java.util.Locale.ROOT)) {
                case ".", "..", "share", "shared", "auth", "login", "logout", "signup",
                        "oauth", "signin", "backend-api", "api", "settings" -> { return null; }
            }
        }
        return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length()-1) : path;
    }

    static boolean sameChat(String expected, String here) {
        String path = chatPath(expected);
        return path != null && path.equals(chatPath(here));
    }

    /** The page compares its raw location, so don't decode anything here. */
    private static String rawPath(String address) {
        String path = java.net.URI.create(address.split("[?#]", 2)[0]).getRawPath();
        if (path == null || path.isEmpty()) return "/";
        return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }

    // ---------------------------------------------------------------- lifecycle

    /** question null: connect only. */
    void start(String question) {
        until = SystemClock.elapsedRealtime() + IDLE;
        show("Searching");
        run(() -> {
            scan();
            return new Turn(outgoing(task.start(question), Collections.emptyList()), null);
        }, true);
    }

    /** The window was closed or another AI is shown. Nothing is read or sent until it's back. */
    void suspend(boolean on) {
        if (closed) return;
        suspended = on;
        if (on) show("Paused");
        next(on ? 3000 : 300);
    }

    /** The review dialog went away without an answer, so show it again when the chat is visible. */
    void askAgain() { asked = false; }

    String label() { return label; }

    void cancel() {
        if (closed) return;
        closed = true;
        main.removeCallbacksAndMessages(null);
        stop.cancel();
        if (marker != null && web.isAttachedToWindow() && normalChat(web.getUrl())) {
            web.evaluateJavascript("if(window.__floatTask && window.__floatTask.marker === "
                    + WebSetup.jsString(marker) + ") window.__floatTask=null;", null);
        }
    }

    private void end(String error) {
        if (closed) return;
        cancel();
        listener.finish(error);
    }

    private void show(String status) {
        if (status.equals(label)) return; // every change redraws the e-ink toolbar
        label = status;
        listener.status(status);
    }

    private void next(long ms) {
        main.removeCallbacks(tick);
        if (!closed) main.postDelayed(tick, ms);
    }

    // ---------------------------------------------------------------- worker

    private void scan() throws IOException {
        long start = SystemClock.elapsedRealtime();
        StudyTree.Budget budget = new StudyTree.Budget();
        task.clear();
        for (StudyTree tree : roots) {
            List<StudyTree.Doc> files = new ArrayList<>();
            List<String> folders = new ArrayList<>();
            boolean partial = tree.walk(budget, files, folders);
            stop.throwIfCanceled();
            task.add(tree.tree.toString(), tree.root, folders, files, partial);
        }
        scanned = SystemClock.elapsedRealtime();
        scanCost = scanned - start;
    }

    private Outgoing outgoing(String text, List<String[]> files) {
        return new Outgoing(task.marker(), text, files);
    }

    private void run(Work action, boolean first) {
        working = true;
        worker.execute(() -> {
            Turn turn = null;
            String error = null;
            boolean refused = false;
            try {
                stop.throwIfCanceled();
                for (StudyTree tree : roots) tree.check(false);
                turn = action.run();
            } catch (FileTask.Rejected e) {
                // The model gets the reason and can correct itself.
                refused = true;
                try { turn = new Turn(outgoing(task.message("Request not run. Nothing was changed.\n" + e.getMessage()), Collections.emptyList()), null); }
                catch (IllegalStateException limit) { error = limit.getMessage(); }
            } catch (OperationCanceledException e) {
                return;
            } catch (IOException | IllegalStateException e) {
                error = e.getMessage() == null ? "The folder couldn't be read. Check folder access in Settings." : e.getMessage();
            } catch (Exception | OutOfMemoryError e) {
                error = e instanceof OutOfMemoryError ? "The tablet ran out of memory. Request smaller files."
                        : "Folder access was interrupted. Connect again.";
            }
            Turn done = turn;
            String failed = error;
            boolean wrong = refused;
            main.post(() -> {
                if (closed) return;
                working = false;
                if (failed != null) { end(failed); return; }
                rejected = wrong ? rejected + 1 : 0;
                if (rejected > 4) {
                    rejected = 0;
                    listener.notice("ChatGPT keeps sending requests Float AI can't run. Try asking in other words.");
                    show("Connected");
                } else if (done.changes != null) {
                    review = done.changes;
                    asked = false;
                } else {
                    outgoing = done.message;
                    marker = done.message.marker;
                    attempts = missing = noEditor = manual = 0;
                    draftNotice = resent = false;
                }
                next(first ? 50 : 300);
            });
        });
    }

    private Turn respond(String key, String body) throws IOException {
        // New notes should show up without reconnecting, but don't rescan a big folder every time.
        if (FileTask.needsScan(body) && SystemClock.elapsedRealtime() - scanned > Math.max(10_000, scanCost * 10)) scan();
        FileTask.Response response = task.accept(key, body);
        if (!response.edits().isEmpty()) return new Turn(null, response.edits());
        List<String[]> attachments = new ArrayList<>();
        StringBuilder data = new StringBuilder("Result\n").append(response.listing());
        List<FileTask.Get> gets = new ArrayList<>(response.gets());
        if (!response.reads().isEmpty()) {
            try (StudyPages reader = new StudyPages(app)) {
                for (FileTask.Read read : response.reads()) {
                    stop.throwIfCanceled();
                    StudyTree.Doc doc = read.file().doc();
                    if (!FolderRules.supported(doc.name()) && FolderRules.attachable(doc.name())) {
                        // Word and Excel have no page preview. The original answers the request.
                        if (gets.stream().noneMatch(g -> g.id() == read.id())) gets.add(new FileTask.Get(read.id(), read.file()));
                        continue;
                    }
                    data.append("F").append(read.id()).append(" ");
                    try {
                        StudyTree src = byTree.get(read.file().parent().tree());
                        StudyPages.Page page = reader.read(src, src.current(doc.id(), doc.parent()), read.id(), read.page(), false);
                        data.append(page.label()).append('\n');
                        if (page.lost()) data.append("Use GET F").append(read.id()).append(" to see everything on it.\n");
                        if (page.file() != null) attachments.add(page.file());
                        else data.append(page.text()).append("\nEnd of ").append(doc.name()).append(" page ").append(read.page()).append('\n');
                    } catch (IOException e) {
                        data.append(doc.name()).append(" page ").append(read.page()).append(" not available. ").append(reason(e)).append('\n');
                    }
                }
            }
        }
        long total = 0;
        for (FileTask.Get get : gets) {
            stop.throwIfCanceled();
            StudyTree.Doc doc = get.file().doc();
            data.append("F").append(get.id()).append(" ");
            try {
                if (doc.size() > MAX_FILE) throw new IOException("Too large to attach. The limit is " + FileTask.size(MAX_FILE) + ". Use READ for single pages.");
                if (total + Math.max(0, doc.size()) > MAX_TOTAL) throw new IOException("Too much for one message. Request it on its own.");
                StudyTree src = byTree.get(get.file().parent().tree());
                String[] file = StudyPages.original(src, src.current(doc.id(), doc.parent()), MAX_FILE);
                total += file[0].length() * 3L / 4;
                for (String[] other : attachments) if (other[2].equalsIgnoreCase(file[2])) { file[2] = "F" + get.id() + " " + file[2]; break; }
                attachments.add(file);
                data.append("attached as ").append(file[2]).append('\n');
            } catch (IOException e) {
                data.append(doc.name()).append(" not attached. ").append(reason(e)).append('\n');
            }
        }
        return new Turn(outgoing(task.message(data.toString().trim()), attachments), null);
    }

    private static String reason(IOException e) {
        // Provider errors can contain local paths. Only our own short sentences go to the site.
        String text = e.getMessage();
        return text == null || text.contains("/") || text.contains(":") || text.length() > 160 ? "It couldn't be read." : text;
    }

    // ---------------------------------------------------------------- approval

    /** Called with the approved part of the proposal after it ran. */
    void applied(FileEdits.Result result, List<FileTask.Edit> approved) {
        if (closed || review == null) return;
        int declined = review.size() - approved.size();
        review = null;
        show("Reading");
        run(() -> {
            for (FileTask.Edit back : result.undo()) task.moved(back.target().tree(), back.target().id() + "/" + back.name(),
                    back.file().parent().tree(), back.file().doc().id());
            scan();
            return new Turn(outgoing(task.message(task.outcome(approved, result.completed(), declined)), Collections.emptyList()), null);
        }, false);
    }

    /** The checks before the first change failed, so nothing ran. */
    void refused(String why) {
        if (closed || review == null) return;
        review = null;
        show("Reading");
        run(() -> {
            scan();
            throw new FileTask.Rejected(why == null ? "Android refused the change." : why.replace('\n', ' '));
        }, false);
    }

    /** The dialog was closed. The person says in the chat what should be different. */
    void declined() {
        if (closed || review == null) return;
        review = null;
        show("Connected");
        listener.notice("No changes made. Still connected, so you can tell ChatGPT what to change.");
        next(1000);
    }

    // ---------------------------------------------------------------- the chat page

    private void tick() {
        if (closed || working) return;
        long now = SystemClock.elapsedRealtime();
        if (!FolderAccess.enabled(app)) { end("Folder commands were turned off."); return; }
        if (now >= until) { end("Disconnected after 30 minutes without a file request. Connect again when you need your files."); return; }
        if (suspended || !web.isAttachedToWindow() || !web.isShown() || !normalChat(web.getUrl())) {
            // Taking a screenshot hides the window for a second. Don't flicker the label for that.
            if (suspended || ++unseen > 1) show("Paused");
            next(suspended ? 5000 : 1500);
            return;
        }
        unseen = 0;
        if (review != null) {
            show("Review");
            if (!asked) {
                asked = true;
                until = now + IDLE;
                listener.review(review);
            }
            next(2000);
            return;
        }
        if (outgoing != null && !sending) { deliver(); return; }
        if (marker == null) { next(1000); return; }
        web.evaluateJavascript(WebSetup.taskStatus(task.key(), marker, paired, path, handled), raw -> {
            if (closed || working) return;
            String state = "loading", at = null, id = "", key = "", text = "";
            try {
                if (new JSONTokener(raw == null ? "null" : raw).nextValue() instanceof JSONObject o) {
                    state = o.optString("s", "loading");
                    at = o.optString("path", null);
                    id = o.optString("id");
                    key = o.optString("key");
                    text = o.optString("text");
                }
            } catch (org.json.JSONException ignored) { /* The page is being replaced. */ }
            seen(state, at, id, key, text);
        });
    }

    private void deliver() {
        Outgoing out = outgoing;
        String script;
        try { script = WebSetup.taskMessage(out.files, out.text, path, task.key(), out.marker); }
        catch (OutOfMemoryError e) {
            if (out.files.isEmpty()) { end("The tablet ran out of memory. Connect again."); return; }
            withoutFiles("The tablet ran out of memory for the attachments");
            return;
        }
        sending = true;
        web.evaluateJavascript(script, raw -> {
            if (closed || outgoing != out) return;
            String code = raw == null ? "" : raw.replace("\"", "");
            if (code.equals("true")) {
                show(paired ? "Sending" : "Connecting");
                next(1000);
            } else {
                sending = false;
                retry(code.equals("false") || code.equals("null") || code.isEmpty() ? "away" : code);
            }
        });
    }

    /** Tell the model what is missing instead of leaving it waiting. */
    private void withoutFiles(String why) {
        List<String> names = new ArrayList<>();
        for (String[] file : outgoing.files) names.add(file[2]);
        outgoing = new Outgoing(outgoing.marker, outgoing.text + "\n" + why + " " + String.join(", ", names)
                + ". They are not in this message.", Collections.emptyList());
        sending = false;
        next(800);
    }

    /** The message is still ours to send. Wait for the reason to go away instead of ending. */
    private void retry(String code) {
        sending = false;
        switch (code) {
            case "draft", "attachments" -> {
                show("Clear draft");
                if (!draftNotice) {
                    draftNotice = true;
                    listener.notice("Float AI is waiting to post to this chat. Send or clear your draft first.");
                }
                next(2500);
            }
            case "running", "busy", "hidden" -> next(2000);
            case "away" -> {
                if (!paired && missing > 15) { end("Another chat was opened. Connect again in the chat you want to use."); return; }
                if (++missing > 1) show("Paused");
                next(2000);
            }
            case "noeditor" -> {
                if (++noEditor < 12) { next(2000); return; }
                noEditor = 0;
                if (outgoing.files.isEmpty()) listener.fallback("Float AI couldn't find ChatGPT's message box.", outgoing.text);
                else end("Float AI couldn't find ChatGPT's message box, so the files weren't sent.");
            }
            default -> {
                if (++attempts < 4) { next(1500); return; }
                attempts = 0;
                if (outgoing.files.isEmpty()) listener.fallback("ChatGPT didn't take the message.", outgoing.text);
                else end("ChatGPT didn't take the files. Check the draft in the chat, then connect again.");
            }
        }
    }

    private void seen(String state, String at, String id, String key, String text) {
        switch (state) {
            case "wait", "done", "request", "partial" -> {
                // The page proved that this is our chat, also after it moved to its final address.
                if (at != null && !at.isEmpty()) path = at;
                outgoing = null;
                sending = false;
                missing = attempts = manual = 0;
            }
            default -> { }
        }
        switch (state) {
            case "wait" -> {
                show(paired ? "Connected" : "Waiting");
                next(1300);
            }
            case "done" -> {
                paired = true;
                show("Connected");
                next(2200);
            }
            case "request", "partial" -> {
                paired = true;
                handled = id;
                until = SystemClock.elapsedRealtime() + IDLE;
                show("Reading");
                if (state.equals("partial")) run(() -> { throw new FileTask.Rejected("The code block is too long. Send fewer lines at once."); }, false);
                else run(() -> respond(key, text), false);
            }
            case "sending" -> next(800);
            case "hidden" -> {
                if (++unseen > 1) show("Paused");
                next(1500);
            }
            case "away" -> {
                if (++missing > 1) show("Paused");
                next(2000);
            }
            case "loading", "changed" -> {
                if (++missing == 3) show("Waiting");
                if (missing > 25) {
                    missing = 0;
                    if (outgoing != null && !resent) { resent = true; sending = false; }
                    else { end("The chat no longer shows Float AI's message. Connect again in the chat you want to use."); return; }
                }
                next(1200);
            }
            case "manual" -> {
                show("Check chat");
                if (++manual == 4) listener.notice("If Float AI's message is still in the box, tap Send. If it was sent, just wait.");
                next(1500);
            }
            case "mine" -> {
                // The whole message is still in the box. Press Send again a few times, then ask.
                if (++attempts < 3) { sending = false; next(1200); return; }
                show("Tap Send");
                if (attempts == 3) listener.notice("ChatGPT didn't react to Send. Please tap Send yourself.");
                next(1800);
            }
            case "pagecheck" -> {
                if (outgoing == null) next(1500);
                else if (outgoing.files.isEmpty()) retry("unknown");
                else withoutFiles("ChatGPT did not accept the attachments");
            }
            default -> {
                if (outgoing == null) next(1500);
                else retry(state);
            }
        }
    }

    /** The person pastes and sends the message. Only watch for it. */
    void waitForPaste() {
        if (closed || outgoing == null) return;
        sending = true;
        manual = 0;
        show("Paste & send");
        web.evaluateJavascript("window.__floatTask={marker:" + WebSetup.jsString(marker) + ",state:'manual'};true",
                ok -> next(1200));
    }
}
