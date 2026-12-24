package com.floatai.app;

/**
 * ChatGPT web. Only user-initiated jobs touch the composer. Status uses the Stop control,
 * never the contents of a conversation. Sign-in pages receive neither script nor files.
 */
final class ChatGpt {
    private ChatGpt() {}

    private static final String STOP = """
            function running() {
                return Array.from(document.querySelectorAll('button[data-testid="stop-button"],button[aria-label="Stop generating"],button[aria-label="Yanıt oluşturmayı durdur"]'))
                        .some(b => b.getClientRects().length && !b.closest('[inert],[aria-hidden="true"]') &&
                            getComputedStyle(b).visibility === 'visible');
            }
            """;

    // Native "Review reply" only. No listener, clipboard access, generic script execution or history dump.
    static final String FOLDER_REPLY = """
            (function() {
                if (window !== window.top || location.origin !== 'https://chatgpt.com' ||
                    document.visibilityState !== 'visible') return null;
            """ + STOP + """
                if (running()) return null;
                const messages = document.querySelectorAll('[data-message-author-role]');
                const last = messages[messages.length - 1];
                if (!last || last.dataset.messageAuthorRole !== 'assistant' ||
                    !last.getClientRects().length || last.closest('[inert],[aria-hidden="true"]')) return null;
                const blocks = last.querySelectorAll('pre code');
                if (blocks.length !== 1 || !blocks[0].getClientRects().length) return null;
                const body = blocks[0].innerText.trim();
                return body.length <= 8192 && /^(READ|RENAME|FIND) [0-9a-f]{12}\\r?\\n/.test(body) ? body : null;
            })()
            """;

    // Only an explicit, visible file task polls this. Match the newest user turn before returning
    // one tool block. Ordinary answers and the rest of the conversation never leave the WebView.
    static final String TASK_STATUS = """
            function(key, linked, pairing) {
                if (window !== window.top || location.origin !== 'https://chatgpt.com' ||
                    document.visibilityState !== 'visible') return 'changed';
                const task = window.__floatTask;
                if (!task || task.key !== key) return 'changed';
            """ + STOP + """
                if (task.state !== 'sent') return task.state;
                if (running()) return 'wait';
                const messages = document.querySelectorAll('[data-message-author-role]');
                const last = messages[messages.length-1];
                if (!last || last.dataset.messageAuthorRole !== 'assistant' || !last.getClientRects().length ||
                    last.closest('[inert],[aria-hidden="true"],[data-is-streaming="true"]') ||
                    last.matches('.result-streaming') || last.querySelector('.result-streaming,[data-is-streaming="true"]'))
                    return 'wait';
                let u = messages.length - 2;
                while (u >= 0 && messages[u].dataset.messageAuthorRole !== 'user') u--;
                // A picture chip may precede the actual message in the same author container.
                const marked = m => m.dataset.messageAuthorRole === 'user' &&
                    m.innerText.split('\\n').some(line => line.trim() === 'FloatAI ' + key);
                if (u < 0) return 'wait';
                if (!marked(messages[u])) {
                    if (!linked) return 'wait';
                    // Only later turns in this same conversation can reuse the current session key.
                    let anchor = u-1;
                    while (anchor >= 0 && !marked(messages[anchor])) anchor--;
                    if (anchor < 0) return 'wait';
                } else if (pairing) return 'done';
                const blocks = last.querySelectorAll('pre code');
                if (blocks.length > 1) return 'done';
                const node = blocks.length === 1 ? blocks[0] : last;
                if (!node.getClientRects().length) return 'wait';
                const body = node.innerText.trim();
                if (!body) return 'wait';
                if (!body.startsWith('FILES ')) return 'done';
                if (body.length > 8192 || !body.startsWith('FILES ' + key + '\\n')) return 'invalid';
                return body;
            }
            """;

    static final String WATCH = """
            (function() {
                if (location.origin !== 'https://chatgpt.com' || !window.FloatAIChat || window.__floatStatus) return;
            """ + STOP + """
                let active = false, quiet = 0;
                function check() {
                    if (running()) {
                        if (!active) FloatAIChat.postMessage('state:start');
                        active = true;
                        quiet = 0;
                    } else if (active && ++quiet >= 3) {
                        active = false;
                        FloatAIChat.postMessage('state:done');
                    }
                }
                window.__floatStatus = check;
                check();
                setInterval(check, 1000);
            })();
            """;

    // Function signature matches WebSetup.jobJs. Deliberately never retry a click or a paste.
    static final String JOB = """
            function(unused, id, files, text, send, options) {
                if (location.origin !== 'https://chatgpt.com') return false;
                const folder = typeof options.folderUrl === 'string';
                const auto = folder && typeof options.taskKey === 'string';
                if (!auto && !window.FloatAIChat) return false;
                if (folder && (location.href !== options.folderUrl || send !== auto || window !== window.top)) return false;
                if (auto && (!/^[0-9a-f]{12}$/.test(options.taskKey) ||
                    !text || !text.startsWith('FloatAI ' + options.taskKey))) return false;
                const slot = '__floatJob_' + options.slot;
                if (window[slot] === id) return true;
                window[slot] = id;
                const task = auto ? {key: options.taskKey, state:'wait'} : null;
                const report = result => {
                    if (auto) task.state = result;
                    else FloatAIChat.postMessage(options.cb + ':' + result);
                };
                if (window.__floatBusy) { report('busy'); return auto ? 'busy' : !folder; }
                window.__floatBusy = id;
                if (auto) window.__floatTask = task;
                const interrupted = () => auto && (window.__floatTask !== task ||
                    document.visibilityState !== 'visible' || location.href !== options.folderUrl);
            """ + STOP + """
                const delay = ms => new Promise(resolve => setTimeout(resolve, ms));
                const clean = s => (s || '').replace(/\\s+/g, ' ').trim();
                // During hydration a hidden textarea can precede the live rich-text editor.
                function shown(selector) {
                    for (const node of document.querySelectorAll(selector)) {
                        if (node.getClientRects().length && !node.closest('[inert],[aria-hidden="true"]') &&
                                getComputedStyle(node).visibility === 'visible') return node;
                    }
                    return null;
                }
                const editor = () => shown('#prompt-textarea[contenteditable="true"]') ||
                    shown('textarea#prompt-textarea,textarea[name="prompt-textarea"]') ||
                    shown('[data-testid="composer"] [contenteditable="true"][role="textbox"],#thread-bottom .ProseMirror[contenteditable="true"],form .ProseMirror[contenteditable="true"],[data-testid="composer"] textarea');
                const read = e => clean(e.tagName === 'TEXTAREA' ? e.value : e.innerText);
                const visible = () => document.visibilityState === 'visible';
                const submit = () => shown('button[data-testid="send-button"],button#composer-submit-button:not([data-testid="voice-mode-button"]):not([aria-label*="voice" i]):not([data-testid="stop-button"])[aria-label*="send" i],button[aria-label="Send prompt"],button[aria-label="İstem gönder"]');
                const scope = e => e.closest('form,[data-testid="composer"],#thread-bottom') || e.parentElement;
                function previews(e) {
                    const root = scope(e);
                    // One chip may have an image AND a remove control. Never count it twice.
                    return Math.max(
                        root.querySelectorAll('button[aria-label="remove" i],button[aria-label*="remove file" i],button[aria-label*="remove attachment" i],button[aria-label*="remove image" i],button[aria-label*="kaldır" i]').length,
                        root.querySelectorAll('[data-testid="file-thumbnail"],[data-testid="attachment-preview"]').length,
                        root.querySelectorAll('img[src^="blob:"],img[src^="data:image/png"],img[src^="data:image/jpeg"],img[src*="/backend-api/files/"],img[src*=".oaiusercontent.com/"]').length
                    );
                }
                function attach(e) {
                    const data = new DataTransfer();
                    for (const [b64, mime, name] of files) {
                        const bin = atob(b64), bytes = new Uint8Array(bin.length);
                        for (let k = 0; k < bin.length; k++) bytes[k] = bin.charCodeAt(k);
                        data.items.add(new File([bytes], name, {type: mime}));
                    }
                    const input = document.querySelector('input#upload-files[type=file]') ||
                        scope(e).querySelector('input[type=file][multiple]:not([webkitdirectory])');
                    if (input && (input.multiple || files.length === 1)) {
                        input.files = data.files;
                        input.dispatchEvent(new Event('change', {bubbles: true}));
                    } else {
                        e.focus();
                        e.dispatchEvent(new ClipboardEvent('paste', {clipboardData: data, bubbles: true, cancelable: true}));
                    }
                }
                function type(e) {
                    e.focus();
                    if (e.tagName === 'TEXTAREA') {
                        const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set;
                        setter.call(e, e.value + text);
                        e.dispatchEvent(new Event('input', {bubbles: true}));
                    } else {
                        const sel = getSelection();
                        sel.selectAllChildren(e);
                        sel.collapseToEnd();
                        document.execCommand('insertText', false, text);
                    }
                }
                if (folder) {
                    const field = editor();
                    const reason = !visible() ? 'hidden' : !field ? 'noeditor' :
                        running() ? 'running' : read(field) ? 'draft' : previews(field) ? 'attachments' : '';
                    if (reason) {
                        window.__floatBusy = 0;
                        return auto ? reason : false;
                    }
                }
                async function run() {
                    let e, last;
                    const start = Date.now();
                    while (Date.now() - start < 45000) {
                        e = editor();
                        if (folder) {
                            if (!e || !visible() || location.href !== options.folderUrl)
                                return 'changed';
                            break;
                        }
                        if (e && e === last && visible() && document.readyState === 'complete') break;
                        last = e;
                        e = null;
                        await delay(400);
                    }
                    if (!e) return 'noeditor';
                    const before = previews(e);
                    // Auto-send must never include an unrelated draft or interrupt a previous turn.
                    if ((send || folder) && (read(e) || before || running())) return 'draft';
                    const path = location.pathname;
                    const target = before + files.length;
                    if (files.length) {
                        attach(e);
                        for (let i = 0; i < 60; i++) {
                            await delay(300);
                            if (interrupted()) return 'changed';
                            e = editor();
                            if (e && previews(e) >= target) break;
                        }
                        if (!e || previews(e) < target) return folder ? 'pagecheck' : 'unknown';
                    }
                    if (interrupted() || !e.isConnected || location.pathname !== path || (folder && (!visible() || location.href !== options.folderUrl))) return 'changed';
                    if (text) {
                        if ((send || folder) && read(e)) return 'draft';
                        type(e);
                        await delay(450);
                        if (!editor() || !read(editor()).includes(clean(text))) return 'notext';
                    }
                    if (!send) return text ? 'ready' : 'attached';
                    for (let i = 0; i < 160; i++) {
                        await delay(350);
                        e = editor();
                        // A BOOX freeze may suspend the timer far beyond the job's lifetime.
                        if (interrupted() || Date.now() - start >= 110000 || location.pathname !== path || running()) return 'changed';
                        if (!e || !visible()) continue;
                        if (read(e) !== clean(text) || previews(e) !== target) return 'changed';
                        const button = submit();
                        if (!button || button.disabled || button.getAttribute('aria-disabled') === 'true' ||
                            scope(e).querySelector('[role="progressbar"],[aria-busy="true"]')) continue;
                        button.click();
                        for (let k = 0; k < 40; k++) {
                            await delay(250);
                            if (running()) {
                                if (window.__floatStatus && window.FloatAIChat) window.__floatStatus();
                                return 'sent';
                            }
                            if (editor() && !read(editor()) && location.pathname !== path) return 'sent';
                            if (auto) {
                                if (window.__floatTask !== task) return 'changed';
                                const users = document.querySelectorAll('[data-message-author-role="user"]');
                                if (users.length && users[users.length - 1].innerText.trim().startsWith('FloatAI ' + task.key))
                                    return 'sent';
                            }
                        }
                        return 'checksend';
                    }
                    return 'nosend';
                }
                run().catch(() => 'unknown').then(result => {
                    window.__floatBusy = 0;
                    report(result);
                });
                return true;
            }
            """;
}
