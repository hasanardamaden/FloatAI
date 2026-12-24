package com.floatai.app;

/**
 * ChatGPT web. Only user-initiated jobs touch the composer. Status uses the Stop control,
 * never the contents of a conversation. Sign-in pages receive neither script nor files.
 *
 * ChatGPT serves two page generations. Until September 2026 every message carried
 * data-message-author-role and code sat in pre > code. The newer signed-in page has neither:
 * messages are data-user-message-bubble / data-chatgpt-assistant-response (and search-unit keys
 * ending in :user / :assistant) and code blocks are CodeMirror viewers. Everything below goes
 * through {@link #PAGE}, so a future change needs one edit. If no known marker is on the page,
 * folder sessions fall back to the session key in the visible text.
 */
final class ChatGpt {
    private ChatGpt() {}

    private static final String STOP = """
            const seen = n => n.getClientRects().length > 0 || Array.from(n.children).some(seen);
            const shown = n => seen(n) && !n.closest('[inert],[aria-hidden="true"]') &&
                getComputedStyle(n).visibility === 'visible';
            // The page also keeps a hidden Stop button. Dictation and read-aloud have their own.
            function running() {
                return Array.from(document.querySelectorAll('button[data-testid="stop-button"],button[aria-label^="stop" i],button[aria-label*="durdur" i]'))
                    .some(b => !/dictat|record|voice|audio|aloud|listen|sesli|dikte|kay[ıi]t|okuma/i.test(b.getAttribute('aria-label') || '') && shown(b));
            }
            """;

    /** Message, code block and message box lookup for both page generations. */
    private static final String PAGE = STOP + """
            function privatePage() {
                if (window !== window.top || location.origin !== 'https://chatgpt.com') return false;
                try {
                    const path = decodeURIComponent(location.pathname);
                    return !path.includes('//') && !path.includes('\\\\') &&
                        !path.split('/').some(s => /^(?:[.]|[.][.]|share|shared|auth|login|logout|signup|oauth|signin|backend-api|api|settings)$/i.test(s));
                } catch (_) { return false; }
            }
            const here = () => location.pathname.replace(/(.)[/]$/, '$1');
            const ROLE = '[data-message-author-role="user"],[data-message-author-role="assistant"]';
            const USER = '[data-user-message-bubble],[data-chatgpt-search-unit-key$=":user"],[data-content-search-unit-key$=":user"]';
            const REPLY = '[data-chatgpt-assistant-response],[data-chatgpt-search-unit-key$=":assistant"],[data-content-search-unit-key$=":assistant"],[data-chatgpt-selection-message-id],[data-dil-message-id],[data-response-body],[data-markdown-text-style="assistant-message"]';
            const BLOCK = 'pre,[data-code-block],[data-markdown-copy="code-block"],[class*="CodeBlock"],.cm-editor';
            const outer = (root, selector) => Array.from(root.querySelectorAll(selector))
                .filter(n => { const up = n.parentElement && n.parentElement.closest(selector); return !up || !root.contains(up) || up === root; });
            // One generation per look, so a page in transition never counts a message twice.
            function turns() {
                const open = list => list.filter(t => seen(t.node) && !t.node.closest('[inert],[aria-hidden="true"]'));
                const sets = [open(outer(document, USER + ',' + REPLY).map(node => ({node, user: node.matches(USER)}))),
                    open(outer(document, ROLE).map(node => ({node, user: node.dataset.messageAuthorRole === 'user'})))];
                return sets.find(l => l.some(t => t.user) && l.some(t => !t.user)) || sets.find(l => l.some(t => t.user)) ||
                    sets.find(l => l.length) || [];
            }
            function codeText(block) {
                const cm = block.matches('.cm-content') ? block : block.querySelector('.cm-content');
                if (cm) {
                    try {
                        const tile = cm.cmTile || cm.cmView;
                        const view = tile.view || (tile.root && tile.root.view) || (tile.rootView && tile.rootView.view);
                        const all = view.state.doc.toString();
                        if (all) return all;
                    } catch (_) { }
                    // Long blocks are only partly in the page. Half a request must never run.
                    if (cm.querySelector('.cm-gap')) return null;
                    const lines = Array.from(cm.querySelectorAll('.cm-line'));
                    return lines.length ? lines.map(l => l.textContent).join('\\n') : cm.innerText;
                }
                const code = block.matches('code') ? block : block.querySelector('code');
                return (code || block).innerText || (code || block).textContent;
            }
            function editor() {
                for (const selector of [
                    '#prompt-textarea[contenteditable="true"]',
                    'textarea#prompt-textarea,textarea[name="prompt-textarea"]',
                    'form[data-chatgpt-composer] [contenteditable="true"][role="textbox"],[data-composer-input][contenteditable="true"],[data-composer-input] [contenteditable="true"],[data-composer-markdown][contenteditable="true"]',
                    '[data-testid="composer"] [contenteditable="true"][role="textbox"],#thread-bottom .ProseMirror[contenteditable="true"],form .ProseMirror[contenteditable="true"],[data-testid="composer"] textarea',
                    'main [contenteditable="true"][role="textbox"]']) {
                    for (const node of document.querySelectorAll(selector)) {
                        // Code viewers and "edit message" boxes are text boxes too.
                        if (shown(node) && !node.closest(BLOCK) && !node.closest(ROLE + ',' + USER + ',' + REPLY)) return node;
                    }
                }
                return null;
            }
            const clean = s => (s || '').replace(/\\s+/g, ' ').trim();
            const read = e => clean(e.tagName === 'TEXTAREA' ? e.value : e.innerText);
            // The editor may restyle punctuation. Compare what was written, not how it is drawn.
            const letters = s => (s || '').normalize('NFC').replace(/[^\\p{L}\\p{N}]+/gu, '');
            const has = (text, wanted) => letters(wanted) ? letters(text).includes(letters(wanted)) : clean(text).includes(clean(wanted));
            const same = (text, wanted) => letters(wanted) ? letters(text) === letters(wanted) : clean(text) === clean(wanted);
            // "FloatAI <key> 3" must not match message 31.
            const marks = (text, marker) => {
                const i = (text || '').lastIndexOf(marker);
                return i >= 0 && !/^[0-9]/.test(text.slice(i + marker.length));
            };
            """;

    // Native "Review reply" only. No listener, clipboard access, generic script execution or history dump.
    static final String FOLDER_REPLY = """
            (function() {
            """ + PAGE + """
                if (!privatePage() || document.visibilityState !== 'visible' || running()) return null;
                const all = turns(), last = all[all.length - 1];
                if (!last || last.user) return null;
                const blocks = outer(last.node, BLOCK).filter(seen);
                if (blocks.length !== 1) return null;
                const body = (codeText(blocks[0]) || '').trim();
                return body.length <= 8192 && /^(READ|RENAME|FIND) [0-9a-f]{12}\\r?\\n/.test(body) ? body : null;
            })()
            """;

    // Only an explicit, visible file session polls this. It returns a request addressed to the
    // session, never ordinary answers or the rest of the conversation.
    // marker: first line of our latest message. path: the chat it was sent in. handled: the reply already served.
    static final String TASK_STATUS = """
            function(key, marker, paired, path, handled) {
            """ + PAGE + """
                if (!privatePage()) return {s:'away'};
                if (document.visibilityState !== 'visible') return {s:'hidden'};
                let task = window.__floatTask;
                if (task === null) return {s:'changed'};
                const all = turns();
                const text = n => n.textContent || '';
                const sent = all.some(t => t.user && marks(text(t.node), marker));
                // A chat is ours by its own address, or by a message of this session in it.
                const ours = sent || (paired && here() === path && path !== '/') ||
                    all.some(t => t.user && text(t.node).includes('FloatAI ' + key));

                // Unknown page markup: use the visible text after our latest message instead.
                let tail = null;
                if (!sent && !all.some(t => t.user)) {
                    const box = editor(), draft = box ? (box.value || box.innerText || '').trim() : '';
                    let page = (document.querySelector('main') || document.body).innerText;
                    if (draft) page = page.split(draft).join('');
                    if (marks(page, marker)) tail = page.slice(page.lastIndexOf(marker) + marker.length);
                }
                const found = sent || tail !== null;
                // Reloads lose JS state. Only the exact marker or this very chat can restore it.
                if (task === undefined) {
                    if (!found && !(paired && ours)) return {s:'loading'};
                    task = window.__floatTask = {marker, state:'sent'};
                }
                if (task.marker !== marker) return {s:'changed'};
                if (task.state === 'wait') return {s:'sending'};
                if (task.state !== 'sent') {
                    if (!found) return {s: task.state};
                    task.state = 'sent';
                }
                if (!found && !ours) return {s: paired ? 'away' : 'loading'};
                const out = (s, more) => Object.assign({s, path: here()}, more);
                if (running()) return out('wait');

                const split = s => (s || '').split(/\\r?\\n/).map(l => l.replace(/[\\u200b\\u00a0]/g, ' ').trim())
                    .filter(l => l && !/^(copy|copy code|kopyala|kodu kopyala|```[a-z]*)$/i.test(l));
                const header = /^[`*]*FILES[\\s:]+[<"'`]?([0-9a-f]{10,14})[>"'`]?[`*]*(?:\\s+(.*))?$/i;
                const verb = /^(?:[-*•]\\s+|[0-9]+[.)]\\s+)?`?(?:LIST|FIND|SEARCH|RECENT|MORE|READ|GET|OPEN|CREATE|MKDIR|MOVE|COPY|RENAME|DELETE)(?:\\s|$)/i;
                // Without a header only a line that cannot be an ordinary sentence counts.
                const strict = /^(?:LIST(?:\\s+(?:ALL|D[0-9]+)(?:\\s.*)?)?|RECENT(?:\\s+D[0-9]+)?|MORE|(?:READ|GET|OPEN)\\s+F[0-9]+(?:[\\s,].*)?|CREATE\\s+N[0-9]+\\s+[DN][0-9]+\\s+.+|(?:MOVE|COPY)\\s+F[0-9]+\\s.+|RENAME\\s+F[0-9]+\\s.+)$/i;
                const harmless = /^(?:LIST|RECENT|MORE|READ|GET|OPEN)(?:\\s|$)/i;
                function take(lines, exact) {
                    const at = lines.findIndex(l => { const m = header.exec(l); return m && (!exact || m[1].toLowerCase() === key); });
                    if (at < 0) return null;
                    const m = header.exec(lines[at]);
                    let rest = lines.slice(at + 1);
                    if (exact) { const end = rest.findIndex(l => !verb.test(l)); if (end >= 0) rest = rest.slice(0, end); }
                    if (m[2]) rest.unshift(m[2]);
                    return {key: m[1].toLowerCase(), lines: rest};
                }
                function request(node) {
                    // One reply can hold several messages, such as a progress note first. Then use all of it.
                    const root = ['[data-response-body]', '[data-markdown-text-style="assistant-message"]', '[data-chatgpt-selection-message-id]', '[data-dil-message-id]']
                        .map(q => node.querySelectorAll(q)).filter(l => l.length === 1).map(l => l[0])[0] || node;
                    const blocks = outer(root, BLOCK).filter(seen).map(codeText);
                    if (blocks.some(b => b === null)) return {partial: true};
                    const coded = blocks.map(split), tagged = coded.map(l => take(l, false)).filter(Boolean);
                    if (tagged.length) return {key: tagged[0].key, lines: [].concat(...tagged.map(t => t.lines))};
                    // "ChatGPT said:" is there for screen readers only.
                    const spoken = Array.from(root.querySelectorAll('.sr-only')).map(n => clean(n.textContent));
                    const plain = split(root.innerText).filter(l => !spoken.includes(clean(l))), typed = take(plain, true);
                    if (typed) return typed;
                    const bare = coded.map(l => l.filter(x => !/^FILES:?$/i.test(x))).filter(l => l.length && l.every(x => strict.test(x)));
                    if (bare.length) {
                        const copy = root.cloneNode(true);
                        copy.querySelectorAll(BLOCK + ',button,[role="button"],[aria-hidden="true"],.sr-only').forEach(n => n.remove());
                        const lines = [].concat(...bare);
                        // Inside an explanation only requests that change nothing are accepted.
                        if (!copy.textContent.trim() || lines.every(l => harmless.test(l))) return {key: '', lines};
                        return null;
                    }
                    return !blocks.length && plain.length && plain.every(l => strict.test(l)) ? {key: '', lines: plain} : null;
                }
                const hash = s => { let h = 5381; for (let i = 0; i < s.length; i++) h = (h * 33 ^ s.charCodeAt(i)) >>> 0; return h.toString(36) + '.' + s.length; };

                let body, cut = false, asked = null, id;
                if (tail !== null) {
                    asked = take(split(tail), true);
                    body = asked ? asked.lines.join('|') : split(tail).join('|');
                    id = 'text.' + marker + '.' + (asked ? hash(asked.lines.join('|')) : '');
                    cut = true;
                } else {
                    let u = all.length - 1;
                    while (u >= 0 && !all[u].user) u--;
                    const replies = all.slice(u + 1).map(t => t.node);
                    if (!replies.length) return out('wait');
                    body = replies.map(text).join('|');
                    // Finished answers are flagged on the newer page. Without the flag, wait for silence.
                    const open = '.result-streaming,[data-is-streaming="true"],[data-chatgpt-assistant-response]:not([data-final-response])';
                    cut = replies.some(n => n.matches(open) || n.querySelector(open));
                    for (let r = replies.length - 1; r >= 0 && !asked; r--) asked = request(replies[r]);
                    const idOf = n => { const a = ['data-chatgpt-selection-message-id','data-message-id','data-dil-message-id'];
                        for (const k of a) { const m = n.hasAttribute(k) ? n : n.querySelector('[' + k + ']'); if (m && m.getAttribute(k)) return m.getAttribute(k); }
                        return ''; };
                    const own = replies.map(idOf);
                    id = own.every(Boolean) ? own.join('.') : hash((u < 0 ? '' : text(all[u].node)) + '|' + (asked && asked.lines ? asked.lines.join('|') : body));
                }
                if (id === handled) return out('done', {id});
                const now = Date.now();
                if (task.body !== body) { task.body = body; task.since = now; }
                if (now - task.since < (cut ? 6000 : 1100)) return out('wait');
                if (!body.trim()) return out('wait');
                if (!asked) return out('done', {id});
                if (asked.partial) return out('partial', {id});
                return out('request', {id, key: asked.key, text: asked.lines.join('\\n').slice(0, 9000)});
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

    // Function signature matches WebSetup.jobJs. A click is never repeated. If the page ignored it
    // and the whole message is still in the box, the form's own submit is tried once.
    static final String JOB = """
            function(unused, id, files, text, send, options) {
                if (location.origin !== 'https://chatgpt.com') return false;
            """ + PAGE + """
                const auto = typeof options.marker === 'string';
                const folder = auto || typeof options.folderUrl === 'string';
                if (!auto && !window.FloatAIChat) return false;
                function samePage() {
                    if (!auto) return location.href === options.folderUrl;
                    return privatePage() && (here() === options.path ||
                        turns().some(t => t.user && (t.node.textContent || '').includes('FloatAI ' + options.key)));
                }
                if (folder && send !== auto) return false;
                if (auto && (!/^[0-9a-f]{12}$/.test(options.key) || !text || !text.startsWith(options.marker))) return false;
                if (folder && !samePage()) return auto ? 'away' : false;
                const slot = '__floatJob_' + options.slot;
                if (window[slot] === id) return true;
                const delivered = () => auto && turns().some(t => t.user && marks(t.node.textContent, options.marker));
                if (delivered()) {
                    window.__floatTask = {marker: options.marker, state:'sent'};
                    return true;
                }
                if (window.__floatBusy) {
                    if (auto) return 'busy';
                    window[slot] = id;
                    FloatAIChat.postMessage(options.cb + ':busy');
                    return !folder;
                }
                const visible = () => document.visibilityState === 'visible';
                const mine = e => auto && !!e && same(read(e), text);
                const scope = e => e.closest('form,[data-testid="composer"],#thread-bottom') || e.parentElement;
                const label = b => clean(b.getAttribute('aria-label') || b.title || b.innerText);
                const chips = e => scope(e).querySelector('[data-composer-attachments]') || scope(e);
                const removers = e => Array.from(chips(e).querySelectorAll('button'))
                    .filter(b => /^(?:remove|delete)(?:\\s|$)|kald[ıi]r|(?:^|\\s)sil$|削除|移除|删除/i.test(b.getAttribute('aria-label') || b.title || ''));
                function previews(e) {
                    const root = scope(e);
                    // One chip may have an image AND a remove control. Never count it twice.
                    return Math.max(removers(e).length,
                        root.querySelectorAll('[data-testid="file-thumbnail"],[data-testid="attachment-preview"]').length,
                        root.querySelectorAll('img[src^="blob:"],img[src^="data:image/png"],img[src^="data:image/jpeg"],img[src*="/backend-api/files/"],img[src*=".oaiusercontent.com/"]').length);
                }
                if (folder) {
                    const field = editor();
                    const reason = !visible() ? 'hidden' : !field ? 'noeditor' : running() ? 'running' :
                        mine(field) ? '' : read(field) ? 'draft' : previews(field) ? 'attachments' : '';
                    if (reason) return auto ? reason : false;
                }
                window[slot] = id;
                const task = auto ? {marker: options.marker, state:'wait'} : null;
                const report = result => {
                    if (auto) task.state = result;
                    else FloatAIChat.postMessage(options.cb + ':' + result);
                };
                window.__floatBusy = id;
                if (auto) window.__floatTask = task;
                const interrupted = () => auto && (window.__floatTask !== task || !samePage());
                const delay = ms => new Promise(resolve => setTimeout(resolve, ms));
                // A closed window pauses a folder message instead of losing it.
                async function pause(ms) {
                    await delay(ms);
                    while (auto && !visible() && !interrupted()) await delay(500);
                }
                function sendButton(e) {
                    const free = Array.from(scope(e).querySelectorAll('button')).filter(b => shown(b) &&
                        !/voice|audio|dictat|microphone|stop|sesli|dikte|durdur/i.test((b.dataset.testid || '') + ' ' + label(b)));
                    for (const fits of [
                        b => /^(?:send-button|send-message-button|composer-send-button)$/.test(b.dataset.testid || ''),
                        b => /^(?:send(?: message| prompt| now)?|(?:[iİ]stem |mesaj[ıi]? )?gönder)$/i.test(label(b)),
                        b => b.id === 'composer-submit-button' || (b.getAttribute('type') === 'submit' && !label(b))]) {
                        const hits = free.filter(fits);
                        if (hits.length) return hits.length === 1 ? hits[0] : null;
                    }
                    return null;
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
                // The composer has separate inputs for the camera, photos and any file.
                function fileInput(e) {
                    const takes = (input, [, mime, name]) => !input.accept || input.accept.toLowerCase().split(',').map(a => a.trim())
                        .some(a => a === '*/*' || a === mime || (a.endsWith('/*') && mime.startsWith(a.slice(0, -1))) ||
                            (a.startsWith('.') && name.toLowerCase().endsWith(a)));
                    const inputs = Array.from(document.querySelectorAll('input#upload-files[type=file]'))
                        .concat(Array.from(scope(e).querySelectorAll('input[type=file]')))
                        .filter(i => !i.disabled && !i.hasAttribute('webkitdirectory') && !i.hasAttribute('capture') &&
                            (i.multiple || files.length === 1) && files.every(f => takes(i, f)));
                    return inputs.find(i => i.id === 'upload-files') || inputs.find(i => !i.accept) || inputs[0];
                }
                function attach(e) {
                    const data = new DataTransfer();
                    for (const [b64, mime, name] of files) {
                        const bin = atob(b64), bytes = new Uint8Array(bin.length);
                        for (let k = 0; k < bin.length; k++) bytes[k] = bin.charCodeAt(k);
                        data.items.add(new File([bytes], name, {type: mime}));
                    }
                    const input = fileInput(e);
                    if (input) {
                        input.files = data.files;
                        input.dispatchEvent(new Event('change', {bubbles: true}));
                    } else {
                        focusEditor(e);
                        e.dispatchEvent(new ClipboardEvent('paste', {clipboardData: data, bubbles: true, cancelable: true}));
                    }
                }
                function type(e, way) {
                    focusEditor(e);
                    if (e.tagName === 'TEXTAREA') {
                        const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set;
                        setter.call(e, e.value + text);
                        e.dispatchEvent(new Event('input', {bubbles: true}));
                        return;
                    }
                    const sel = getSelection();
                    sel.selectAllChildren(e);
                    sel.collapseToEnd();
                    if (way === 0) document.execCommand('insertText', false, text);
                    else if (way === 1) {
                        const data = new DataTransfer();
                        data.setData('text/plain', text);
                        e.dispatchEvent(new ClipboardEvent('paste', {clipboardData: data, bubbles: true, cancelable: true}));
                    } else document.execCommand('insertText', false, text.replace(/\\s*\\n\\s*/g, ' | '));
                }
                async function run() {
                    let e, last;
                    const start = Date.now();
                    while (Date.now() - start < 45000) {
                        e = editor();
                        if (folder) {
                            if (!e || !visible() || !samePage()) return 'moved';
                            break;
                        }
                        if (e && e === last && visible() && document.readyState === 'complete') break;
                        last = e;
                        e = null;
                        await delay(400);
                    }
                    if (!e) return 'noeditor';
                    const resumed = mine(e), before = resumed ? 0 : previews(e);
                    // Auto-send must never include an unrelated draft or interrupt a previous turn.
                    if ((send || folder) && ((read(e) && !resumed) || before || running())) return 'draft';
                    const path = location.pathname;
                    const target = before + files.length;
                    if (resumed && files.length && previews(e) && previews(e) !== target) return 'pagecheck';
                    if (files.length && !(resumed && previews(e) === target)) {
                        attach(e);
                        for (let i = 0; i < 60; i++) {
                            await pause(300);
                            if (interrupted()) return 'moved';
                            e = editor();
                            if (e && previews(e) >= target) break;
                        }
                        if (!e || previews(e) < target) {
                            // Leave a clean box, so the reason can be sent instead.
                            if (auto && e && !resumed) for (let i = 0; i < files.length && removers(e).length; i++) {
                                removers(e)[0].click();
                                await delay(200);
                                e = editor() || e;
                            }
                            return folder ? 'pagecheck' : 'unknown';
                        }
                    }
                    if (interrupted() || !e.isConnected || (!auto && location.pathname !== path) || (folder && !auto && (!visible() || !samePage()))) return 'moved';
                    if (text && !resumed) {
                        if ((send || folder) && read(e)) return 'draft';
                        if (auto) task.inserting = true;
                        for (let way = 0; way < 3; way++) {
                            type(e, way);
                            await pause(450);
                            // A viewport resize can briefly unmount the editor. Never type twice.
                            for (let n = 0; auto && !editor() && n < 8; n++) {
                                if (interrupted()) return 'moved';
                                await delay(150);
                            }
                            e = editor();
                            if (!e || read(e) || e.tagName === 'TEXTAREA' || interrupted() || delivered() || running()) break;
                        }
                        if (!e || !has(read(e), text)) return 'notext';
                    }
                    if (!send) return text ? 'ready' : 'attached';
                    let missing = 0;
                    for (let i = 0; i < 160; i++) {
                        await pause(350);
                        e = editor();
                        // A BOOX freeze may suspend the timer far beyond the job's lifetime.
                        if (interrupted() || Date.now() - start >= 110000 || (!auto && location.pathname !== path) || running()) return 'moved';
                        if (!e || !visible()) continue;
                        if (!(text ? same(read(e), text) : !read(e)) || previews(e) !== target) return 'moved';
                        if (scope(e).querySelector('[role="progressbar"],[aria-busy="true"]')) continue;
                        const button = sendButton(e), form = e.closest('form');
                        const submit = () => form.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
                        let submitted = false;
                        if (!button) {
                            if (++missing < 10) continue;
                            if (!form) return 'nosend';
                            submitted = true;
                            submit();
                        } else if (button.disabled || button.getAttribute('aria-disabled') === 'true') continue;
                        else button.click();
                        if (auto) task.clicked = true;
                        for (let k = 0; k < 40; k++) {
                            await delay(250);
                            if (running()) {
                                if (window.__floatStatus && window.FloatAIChat) window.__floatStatus();
                                return 'sent';
                            }
                            if (delivered()) return 'sent';
                            const box = editor();
                            if (box && !read(box) && location.pathname !== path) return 'sent';
                            if (auto && window.__floatTask !== task) return 'moved';
                            if (k === 11 && !submitted && form && box && visible() && previews(box) === target &&
                                    (text ? same(read(box), text) : target > 0)) {
                                submitted = true;
                                submit();
                            }
                        }
                        return submitted && !button ? 'nosend' : 'checksend';
                    }
                    return 'nosend';
                }
                run().catch(() => 'unknown').then(result => {
                    window.__floatBusy = 0;
                    if (!auto && result === 'moved') result = 'changed';
                    if (auto && task === window.__floatTask && ['moved','notext','checksend','nosend','unknown'].includes(result)) {
                        // A manual send or a keyboard transition can race the Send check.
                        // Only observe the current keyed turn here, never click or type again.
                        const field = editor();
                        if (delivered()) result = 'sent';
                        else if (mine(field)) result = 'mine';
                        // On manual Send the editor can clear long before the user bubble mounts.
                        else if (task.clicked || (task.inserting && (!field || !read(field) || running()))) result = 'manual';
                        else if (field && read(field)) result = 'draft';
                    }
                    report(result);
                });
                return true;
            }
            """;
}
