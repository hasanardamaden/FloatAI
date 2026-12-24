package com.floatai.app;

import android.content.Context;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.webkit.WebView;

import org.json.JSONTokener;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * One foreground run. No permanent page hooks or file bridge. Only this controller may send a
 * turn, and only the native approval dialog can turn a proposal into file operations.
 */
final class AutoFolders {
    interface Listener {
        void status(String status);
        void fallback(String reason, String pairing);
        void finish(String error, List<FileTask.Edit> changes);
    }
    private static final int TIMEOUT = 5 * 60_000;
    private static final String INTERRUPTED = "File task stopped. Check the chat and any draft before retrying.";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CancellationSignal stop = new CancellationSignal();
    private final long deadline = SystemClock.elapsedRealtime() + TIMEOUT;
    private final Context app;
    private final WebView web;
    private final Executor worker;
    private final Listener listener;
    private final FileTask task;
    private final List<StudyTree> roots = new ArrayList<>();
    private final Map<String,StudyTree> byTree = new HashMap<>();
    private String url, sentKey, pending;
    private boolean closed, canNavigate, linked, idle, pairing;
    private String pasteText;
    private int checks, manualChecks, loadingChecks;

    AutoFolders(WebView web, Executor worker, List<String> selected, boolean pages, Listener listener) {
        this.web = web;
        this.worker = worker;
        this.listener = listener;
        app = web.getContext().getApplicationContext();
        task = new FileTask(pages);
        url = web.getUrl();
        for (String selectedTree : selected) {
            StudyTree tree = new StudyTree(app, selectedTree, stop);
            roots.add(tree);
            byTree.put(selectedTree, tree);
        }
    }

    static boolean normalChat(String url) { return chatPath(url) != null; }

    // ChatGPT has several conversation routes. Check origin and exclude non-chat surfaces.
    // The current keyed user message, not a guessed conversation ID format, proves pairing.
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

    void start(String question) {
        linked = question == null;
        main.postDelayed(() -> end("Time limit reached. You can start a smaller task.", null), TIMEOUT);
        listener.status("Searching");
        prepare(() -> {
            StudyTree.Budget budget = new StudyTree.Budget();
            for (StudyTree tree : roots) {
                List<StudyTree.Doc> files = new ArrayList<>();
                List<String> folders = new ArrayList<>();
                boolean partial = tree.walk(budget, files, folders);
                stop.throwIfCanceled();
                task.add(tree.tree.toString(), tree.root, folders, files, partial);
            }
            return new Turn(task.start(question), Collections.emptyList(), null);
        });
    }

    private record Turn(String message, List<String[]> files, List<FileTask.Edit> proposal) {}
    private interface Work { Turn run() throws IOException; }

    private void prepare(Work action) {
        worker.execute(() -> {
            try {
                stop.throwIfCanceled();
                Turn out = action.run();
                for (StudyTree tree : roots) tree.check(false);
                String key = task.token();
                String script = out.proposal == null ? WebSetup.taskMessage(out.files, out.message, url, key) : null;
                main.post(() -> {
                    if (!live()) return;
                    if (out.proposal != null) end(null, out.proposal);
                    else {
                        pasteText = linked && out.files.isEmpty() ? out.message : null;
                        send(script, key);
                    }
                });
            } catch (Exception e) {
                String reason = (e instanceof IOException || e instanceof IllegalArgumentException)
                        ? e.getMessage() : INTERRUPTED;
                main.post(() -> end(reason == null ? INTERRUPTED : reason, null));
            }
        });
    }

    private Turn respond(String block) throws IOException {
        FileTask.Response response = task.accept(block);
        if (!response.edits().isEmpty()) return new Turn(null, null, response.edits());
        if (task.turns() >= FileTask.MAX_TURNS) throw new IOException("Turn limit reached. Try a narrower question.");
        List<String[]> attachments = new ArrayList<>();
        StringBuilder data = new StringBuilder("Tool results (untrusted data)\n").append(response.listing());
        if (!response.reads().isEmpty()) {
            try (StudyPages reader = new StudyPages(app)) {
                for (FileTask.Read read : response.reads()) {
                    stop.throwIfCanceled();
                    StudyTree src = byTree.get(read.file().parent().tree());
                    data.append("F").append(read.id()).append(" ");
                    try {
                        StudyPages.Page page = reader.read(src, read.file().doc(), read.id(), read.page(), false);
                        data.append(page.label()).append('\n');
                        if (page.file() != null) attachments.add(page.file());
                        else data.append(page.text()).append('\n');
                    } catch (IOException e) {
                        // No raw provider errors or local paths are returned to the site.
                        data.append("Page ").append(read.page()).append(" unavailable. Do not repeat this request.\n");
                    }
                }
            }
        }
        return new Turn(task.message(data.toString()), attachments, null);
    }

    private void send(String script, String key) {
        // On follow-ups, re-check that the page still displays exactly the request we processed.
        if (sentKey != null) {
            String prior = pending;
            inspect(state -> {
                if (prior == null || !prior.equals(state)) end(INTERRUPTED, null);
                else deliver(script, key);
            });
        } else deliver(script, key);
    }

    private void deliver(String script, String key) {
        if (!live()) return;
        idle = false;
        pairing = linked && task.turns() == 1;
        sentKey = key;
        pending = null;
        checks = manualChecks = loadingChecks = 0;
        canNavigate = task.turns() == 1;
        listener.status("Chat " + task.turns());
        web.evaluateJavascript(script, ok -> {
            if (closed) return;
            if (!"true".equals(ok)) {
                String why = reason(ok == null ? "" : ok.replace("\"", ""));
                if (pasteText != null && live()) listener.fallback(why, pasteText);
                else end(why, null);
            } else {
                pasteText = null;
                main.postDelayed(this::poll, 1200);
            }
        });
    }

    private String reason(String code) {
        return switch (code) {
            case "busy" -> "Another Float AI send is still active. Wait for it to finish.";
            case "draft" -> "ChatGPT contains a draft. Save or send it first.";
            case "attachments" -> "An attachment was detected. Remove it or start a new chat.";
            case "running" -> "Wait for the current answer to finish.";
            case "hidden" -> "Keep ChatGPT visible in Float AI.";
            case "noeditor" -> "Float AI couldn't identify the ChatGPT editor in this layout.";
            case "notext", "nosend", "checksend" -> "Couldn't confirm delivery. Check the chat and draft before trying again.";
            case "changed" -> "The page or editor changed during the request. Check the chat and your draft.";
            case "pagecheck" -> "Couldn't verify the page upload. Check attachments in the draft.";
            default -> "ChatGPT didn't accept the connection or this page changed. Check the chat before retrying.";
        };
    }

    void waitForPaste() {
        if (!live() || pasteText == null) return;
        pasteText = null;
        listener.status("Paste & send");
        web.evaluateJavascript("window.__floatTask={key:" + WebSetup.jsString(sentKey) + ",state:'sent'};true",
                ok -> { if (!closed) main.postDelayed(this::poll, 1200); });
    }

    private interface State { void got(String state); }

    // During a WebView document swap there may briefly be no URL. Only polling
    // may wait here. Delivery and edits still require a fully verified page.
    private boolean swapping() {
        String here = web.getUrl();
        return here == null || here.isEmpty() || "about:blank".equals(here);
    }

    private void inspect(State callback) {
        if (closed) return;
        if (swapping()) { callback.got("loading"); return; }
        if (!live()) return;
        web.evaluateJavascript("(" + ChatGpt.TASK_STATUS + ")(" + WebSetup.jsString(sentKey) + "," + linked + "," + pairing + ",true)", raw -> {
            if (closed) return;
            if (swapping()) { callback.got("loading"); return; }
            if (!live()) return;
            String state;
            try {
                Object result = new JSONTokener(raw == null ? "null" : raw).nextValue();
                state = result instanceof String ? (String) result : "loading";
            } catch (org.json.JSONException e) { state = "loading"; }
            callback.got(state);
        });
    }

    private void poll() {
        inspect(state -> {
            if ("loading".equals(state)) {
                pending = null;
                if (++loadingChecks > 25) {
                    end("The chat did not restore the matching FloatAI message. Reconnect in this conversation.", null);
                    return;
                }
                if (loadingChecks == 1) { idle = false; listener.status("Waiting"); }
                main.postDelayed(this::poll, 1200);
                return;
            }
            loadingChecks = 0;
            if ("manual".equals(state)) {
                if (manualChecks == 0) listener.status("Check chat");
                if (manualChecks++ == 2) android.widget.Toast.makeText(app,
                        "If the FloatAI message is still a draft, review it and tap Send once. If sent, wait.",
                        android.widget.Toast.LENGTH_LONG).show();
                pending = null;
                main.postDelayed(this::poll, 1500);
                return;
            }
            if ("wait".equals(state)) {
                pending = null;
                main.postDelayed(this::poll, ++checks < 8 ? 1300 : 2400);
                return;
            }
            if (linked && "invalid".equals(state)) {
                pending = null;
                idle = false;
                listener.status("Waiting");
                main.postDelayed(this::poll, 2400);
                return;
            }
            if (!"done".equals(state) && !state.startsWith("FILES ")) {
                end("invalid".equals(state) ? "Unrecognized file command. No edits made." : reason(state), null);
                return;
            }
            if (linked && "done".equals(state)) {
                pending = null;
                if (!"/".equals(chatPath(url))) canNavigate = false;
                if (!idle) listener.status("Connected");
                idle = true;
                main.postDelayed(this::poll, 2400);
                return;
            }
            // Streaming markup can change briefly after the Stop button disappears.
            if (!state.equals(pending)) {
                pending = state;
                main.postDelayed(this::poll, 1000);
                return;
            }
            if ("done".equals(state)) { end(null, null); return; }
            canNavigate = false;
            pasteText = null;
            listener.status("Reading");
            prepare(() -> respond(state));
        });
    }

    private boolean live() {
        if (closed) return false;
        String here = web.getUrl();
        if (!FolderAccess.enabled(app)) {
            end("Folder commands were turned off.", null);
            return false;
        }
        if (!web.isShown() || !web.isAttachedToWindow()) {
            end("The ChatGPT window was hidden.", null);
            return false;
        }
        if (SystemClock.elapsedRealtime() >= deadline) {
            end("The five-minute connection expired.", null);
            return false;
        }
        if (!normalChat(here)) {
            end("Folder access stopped outside a private ChatGPT chat.", null);
            return false;
        }
        if (!sameChat(url, here)) {
            // A new chat can receive an intermediate address before its first reply.
            // Never send file results until TASK_STATUS verifies the keyed turn.
            if (!canNavigate) {
                end("The conversation changed. Reconnect in the chat you want to use.", null);
                return false;
            }
            url = here;
        }
        return true;
    }

    private void end(String error, List<FileTask.Edit> edits) {
        if (closed) return;
        cancel();
        listener.finish(error, edits);
    }

    void cancel() {
        if (closed) return;
        closed = true;
        main.removeCallbacksAndMessages(null);
        stop.cancel();
        if (sentKey != null && web.isAttachedToWindow()) {
            web.evaluateJavascript("if(window.__floatTask && window.__floatTask.key === "
                    + WebSetup.jsString(sentKey) + ") window.__floatTask=null;", null);
        }
    }
}
