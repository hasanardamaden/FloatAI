package com.floatai.app;

/**
 * ChatGPT web. Only user-initiated jobs touch the composer. Status uses the Stop control,
 * never the contents of a conversation. Sign-in pages receive neither script nor files.
 */
final class ChatGpt {
    private ChatGpt() {}

    private static final String CHAT_PAGE = """
            function privatePage() {
                if (window !== window.top || location.origin !== 'https://chatgpt.com') return false;
                try {
                    const path = decodeURIComponent(location.pathname);
                    return !path.includes('//') && !path.includes('\\\\') &&
                        !path.split('/').some(s => /^(?:[.]|[.][.]|share|shared|auth|login|logout|signup|oauth|signin|backend-api|api|settings)$/i.test(s));
                } catch (_) { return false; }
            }
            """;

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
            function(key, linked, pairing, recover) {
            """ + CHAT_PAGE + """
                if (!privatePage()) return 'changed';
                if (document.visibilityState !== 'visible') return recover ? 'loading' : 'changed';
                let task = window.__floatTask;
                // Reloads lose JS state. Only native foreground polling can recover, and
                // only from this turn's exact marker on the latest user message.
                if (recover && typeof task === 'undefined') {
                    const users = document.querySelectorAll('[data-message-author-role="user"]');
                    const user = users[users.length-1];
                    if (!user || !user.getClientRects().length || user.closest('[inert],[aria-hidden="true"]') ||
                        !user.innerText.split('\\n').some(line => line.trim() === 'FloatAI ' + key)) return 'loading';
                    task = {key, state:'sent'};
                    window.__floatTask = task;
                }
                if (!task || task.key !== key) return 'changed';
            """ + STOP + """
                if (task.state === 'manual') {
                    const users = document.querySelectorAll('[data-message-author-role="user"]');
                    const user = users[users.length - 1];
                    if (!user || !user.innerText.split('\\n').some(line => line.trim() === 'FloatAI ' + key))
                        return 'manual';
                    task.state = 'sent';
                }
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
                if (body.length > 8192) return 'done';
                const lines = body.split(/\\r?\\n/).map(line => line.trim()).filter(Boolean);
                const header = /^FILES(?:\\s|$)/i.test(lines[0]);
                if (header && lines.shift().toLowerCase() !== 'files ' + key) return 'invalid';
                // A headerless request must be a complete standalone file command in an
                // explicitly connected chat. Never extract snippets from explanatory text.
                if (!header) {
                    if (!linked || !/^(LIST|READ|MOVE|COPY|CREATE|RENAME)\\b/i.test(lines[0])) return 'done';
                    if (blocks.length) {
                        const outside = last.cloneNode(true);
                        outside.querySelectorAll('pre,button,[role="button"],[aria-hidden="true"]').forEach(n => n.remove());
                        if (outside.textContent.trim()) return 'done';
                    }
                }
                const commands = [];
                for (const line of lines) {
                    const match = /^(LIST|READ|CREATE|MOVE|COPY|RENAME)(?:\\s+(.*))?$/i.exec(line);
                    if (!match) return header ? 'invalid' : 'done';
                    const op = match[1].toUpperCase();
                    let args = match[2] || '';
                    if (op === 'LIST') {
                        const parts = /^(ALL|D[1-9][0-9]*)(?:\\s+(.*))?$/i.exec(args || 'ALL');
                        if (!parts) return 'done';
                        const rest = parts[2] || '';
                        args = parts[1].toUpperCase() + ' ' + (/^[0-9]+( |$)/.test(rest) ? rest : '0' + (rest ? ' '+rest : ''));
                    } else if (op === 'READ') {
                        const parts = /^(F[1-9][0-9]*)(?:\\s+([1-9][0-9]*))?$/i.exec(args);
                        if (!parts) return 'done';
                        args = parts[1].toUpperCase() + ' ' + (parts[2] || '1');
                    } else if (!/^[FN][1-9][0-9]* .+/.test(args)) return 'done';
                    commands.push(op + ' ' + args);
                }
                return commands.length ? 'FILES ' + key + '\\n' + commands.join('\\n') : 'done';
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
            """ + CHAT_PAGE + """
                function samePage() {
                    if (!auto) return location.href === options.folderUrl;
                    const expected = new URL(options.folderUrl);
                    const path = p => p.replace(/[/]$/, '');
                    return location.origin === expected.origin &&
                        privatePage() &&
                        path(location.pathname) === path(expected.pathname);
                }
                if (folder && (!samePage() || send !== auto || window !== window.top)) return false;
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
                    document.visibilityState !== 'visible' || !samePage());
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
                function submit(e) {
                    const root = e.closest('form,[data-testid="composer"],#thread-bottom') || e.parentElement;
                    const matches = [];
                    for (const button of root.querySelectorAll('button')) {
                        if (!button.getClientRects().length || button.closest('[inert],[aria-hidden="true"]') ||
                            getComputedStyle(button).visibility !== 'visible') continue;
                        const label = clean(button.getAttribute('aria-label') || button.title || button.innerText);
                        const test = button.dataset.testid || '';
                        if (/voice|audio|dictat|microphone|stop|sesli|durdur/i.test(test+' '+label)) continue;
                        if (/^(send-button|send-message-button|composer-send-button)$/.test(test) ||
                            /^(send( message| prompt)?|gönder|mesaj gönder|mesajı gönder|istem gönder)$/i.test(label) ||
                            (button.id === 'composer-submit-button' && button.getAttribute('type') === 'submit' && !label && !test))
                            matches.push(button);
                    }
                    return matches.length === 1 ? matches[0] : null;
                }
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
                // Avoid requesting the IME for automatic insertion. Restore the user's keyboard
                // mode synchronously, even if the editor is replaced or insertion fails.
                function focusEditor(e) {
                    if (!auto) { e.focus(); return; }
                    const mode = e.getAttribute('inputmode');
                    try {
                        e.setAttribute('inputmode', 'none');
                        e.focus({preventScroll:true});
                    } finally {
                        if (mode === null) e.removeAttribute('inputmode');
                        else e.setAttribute('inputmode', mode);
                    }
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
                        focusEditor(e);
                        e.dispatchEvent(new ClipboardEvent('paste', {clipboardData: data, bubbles: true, cancelable: true}));
                    }
                }
                function type(e) {
                    focusEditor(e);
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
                            if (!e || !visible() || !samePage())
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
                    if (interrupted() || !e.isConnected || (!auto && location.pathname !== path) || (folder && (!visible() || !samePage()))) return 'changed';
                    if (text) {
                        if ((send || folder) && read(e)) return 'draft';
                        if (auto) task.inserting = true;
                        type(e);
                        await delay(450);
                        // A viewport resize can briefly unmount the editor. Never type twice.
                        for (let n = 0; auto && !editor() && n < 8; n++) {
                            if (interrupted()) return 'changed';
                            await delay(150);
                        }
                        if (!editor() || !read(editor()).includes(clean(text))) return 'notext';
                    }
                    if (!send) return text ? 'ready' : 'attached';
                    for (let i = 0; i < 160; i++) {
                        await delay(350);
                        e = editor();
                        // A BOOX freeze may suspend the timer far beyond the job's lifetime.
                        if (interrupted() || Date.now() - start >= 110000 || (!auto && location.pathname !== path) || running()) return 'changed';
                        if (!e || !visible()) continue;
                        if (read(e) !== clean(text) || previews(e) !== target) return 'changed';
                        const button = submit(e);
                        if (auto && !button && i >= 10) return 'nosend';
                        if (!button || button.disabled || button.getAttribute('aria-disabled') === 'true' ||
                            scope(e).querySelector('[role="progressbar"],[aria-busy="true"]')) continue;
                        if (auto) task.clicked = true;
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
                    if (auto && task === window.__floatTask &&
                            ['changed','notext','checksend','nosend'].includes(result)) {
                        // A manual send or a keyboard transition can race the Send check.
                        // Only observe the current keyed turn, never click or type again.
                        const users = document.querySelectorAll('[data-message-author-role="user"]');
                        const lastUser = users[users.length - 1];
                        const marker = 'FloatAI ' + task.key;
                        const field = editor();
                        if (lastUser && lastUser.innerText.split('\\n').some(line => line.trim() === marker))
                            result = 'sent';
                        // On manual Send the editor can clear long before the user bubble mounts.
                        // Wait for the keyed user message without touching the editor again.
                        else if (task.clicked || (task.inserting && (!field || !read(field) ||
                                read(field).startsWith(marker) || running()))) result = 'manual';
                        else if (result === 'changed' && field && read(field)) result = 'draft';
                    }
                    report(result);
                });
                return true;
            }
            """;
}
