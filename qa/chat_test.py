from pathlib import Path
import json
import shutil
from playwright.sync_api import sync_playwright
job = Path('qa/job.js').read_text()
status = Path('qa/status.js').read_text()
with sync_playwright() as p:
    chrome = shutil.which('google-chrome') or shutil.which('chromium')
    browser = p.chromium.launch(executable_path=chrome)
    ctx = browser.new_context(offline=True, service_workers="block", viewport={'width':820,'height':1000})
    page = ctx.new_page()
    # Fully synthetic pages. Browser requests are intercepted before reaching any network.
    ctx.route('**/*',lambda route:route.fulfill(status=200,content_type='text/html',body='<html><body></body></html>'))
    errors = []
    page.on('pageerror',lambda error:errors.append(str(error)))
    def setup(textarea=False, upload=True, draft='', action='stop', url='https://chatgpt.com/', partial=False):
        page.goto(url)
        tag = '<textarea id="prompt-textarea">'+draft+'</textarea>' if textarea else '<div id="prompt-textarea" contenteditable="true">'+draft+'</div>'
        # Model shadow inputs left behind when a web editor switches to rich text.
        tag = '<textarea name="prompt-textarea" hidden>do not send</textarea>' + tag
        file = '<input type="file" multiple id="upload-files" />' if upload else ''
        page.set_content('<form>'+tag+file+'<button type="button" data-testid="send-button">Send</button></form>')
        page.evaluate("""opts=>{
          window.clicks=0; window.log=[]; window.files=[]; window.FloatAIChat={postMessage:m=>log.push(m)};
          const timer=window.setTimeout.bind(window);
          window.setTimeout=(f,t)=>timer(f,Math.max(t/25,1));
          const add=fs=>{for (let f of fs){window.files.push(f.name);
             if(opts.partial && window.files.length===2) break;
             const chip = document.createElement("div");
             chip.setAttribute("data-testid","file-thumbnail");
             chip.innerHTML='<button type="button" aria-label="Remove file"></button>';
             document.querySelector('form').appendChild(chip);
          }};
          const input=document.querySelector('input');
          if(input)input.onchange=e=>add(input.files);
          const ed=document.getElementById('prompt-textarea');
          ed.onpaste = e => {e.preventDefault();add(e.clipboardData.files)};
          document.querySelector('button').onclick=e=>{
            window.clicks++;
            if(opts.action==='stop') e.target.setAttribute('data-testid','stop-button');
          }
        }""",{"action":action,"partial":partial})
        page.evaluate(status)
    def run(name, result, n=0, text='Çözümü göster.', send=True, clicks=0, repeat=False,**kwargs):
        setup(**kwargs)
        files=[['eA==','image/png','photo%d.png'%i] for i in range(n)]
        src=job+'({},10,'+json.dumps(files)+','+json.dumps(text)+','+json.dumps(send)+',{slot:"share",cb:"shareResult"})'
        assert page.evaluate(src)
        if repeat: assert page.evaluate(src)
        page.wait_for_function("window.log.some(s=>s.startsWith('shareResult:'))",timeout=5000)
        out=page.evaluate('({clicks,files,log})')
        assert page.evaluate("document.querySelector('textarea[hidden]').value")== 'do not send'
        assert out['clicks']==clicks and [x for x in out['log'] if x.startswith('shareResult:')]==['shareResult:'+result], (name,out)
        if result not in ['draft','unknown']: assert out['files']==[f[-1] for f in files]
        print('PASS',name,flush=True)
    run('Two files, one click even after reinjection','sent',2,clicks=1,repeat=True)
    page.evaluate("document.querySelector('[data-testid=stop-button]').remove();for(let i=0;i<6;i++)window.__floatStatus()")
    assert page.evaluate("log.filter(s=>s.startsWith('state:'))")==['state:start','state:done']
    print('PASS status only, delivered once',flush=True)
    run('Clipboard paste fallback','attached',2,upload=False,text=None,send=False)
    run('Manual prompt with picture','ready',1,send=False,textarea=True)
    run('Text-only prompt','sent',clicks=1,textarea=True)
    run('Existing draft preserved','draft',2,draft='Keep this message')
    assert page.evaluate('document.querySelector("#prompt-textarea").innerText')=='Keep this message'
    run('Partial preview never sends','unknown',2,partial=True)
    run('No retry on unconfirmed click','checksend',1,action='noop',clicks=1)
    run('Text and file with a non-Latin prompt','sent',1,text='元の数式を説明してください',clicks=1)
    setup(url='https://auth.openai.com/')
    assert page.evaluate(job+'({},11,[],"test",true,{slot:"compose",cb:"result"})')==False
    assert page.evaluate('window.clicks===0 && !window.__floatStatus && !window.log.length')
    print('PASS no uploads, typing or status on login pages',flush=True)
    # A full-screen compose must use the other callback, not conclude a pending share.
    setup()
    assert page.evaluate(job+'({},4,[],"hello",false,{slot:"compose",cb:"result"})')
    page.wait_for_function("window.log.includes('result:ready')",timeout=5000)
    assert page.evaluate('window.clicks===0 && window.log.length===1')
    print("PASS manual compose callback",flush=True)
    reply = Path("qa/reply.js").read_text()
    def append(role, command):
        page.evaluate("""([role, command])=>{
            const msg = document.createElement('div')
            msg.dataset.messageAuthorRole=role
            msg.innerHTML='<pre><code></code></pre>'
            msg.querySelector('code').textContent=command
            document.body.appendChild(msg)
        }""", [role,command])
    command = "RENAME ace012345678\n1 Çalışma 02.pdf"
    setup()
    append("user",command)
    assert page.evaluate(reply) is None
    append("assistant",command)
    assert page.evaluate(reply) == command
    page.evaluate("document.querySelector('button').dataset.testid='stop-button'")
    assert page.evaluate(reply) is None
    page.evaluate("document.querySelector('button').dataset.testid='send-button'")
    append("assistant","unrelated answer")
    assert page.evaluate(reply) is None
    append("assistant",command)
    page.evaluate("document.body.lastChild.append(document.querySelector('pre').cloneNode(true))")
    assert page.evaluate(reply) is None
    setup(url="https://auth.openai.com/")
    append("assistant",command)
    assert page.evaluate(reply) is None
    print("PASS single completed assistant command only, no login pages or history",flush=True)
    def draft(path="https://chatgpt.com/", send=False):
        options = {"slot":"compose", "cb":"result", "folderUrl":path}
        return page.evaluate(job+'({},31,[["eA==","image/jpeg","doc-1-p1.jpg"]],"READ test",'
                             +json.dumps(send)+','+json.dumps(options)+')')
    setup()
    assert not draft("https://chatgpt.com/c/other") and not draft(send=True)
    assert not page.evaluate("files.length")
    assert draft()
    page.wait_for_function("log.includes('result:ready')",timeout=5000)
    assert page.evaluate("files.length===1 && clicks===0")
    setup(draft="My existing message")
    assert not draft() and page.evaluate("clicks===0 && !files.length")
    print("PASS folder preview never auto-sends or merges with another draft or chat",flush=True)
    task = Path("qa/task.js").read_text()
    key = '0123456789ab'
    path = 'https://chatgpt.com/'

    def marker(n=1): return 'FloatAI %s %d' % (key, n)

    def auto(jobid=471, n=1, where='/', files=None):
        payload = marker(n) + '\nA question about mathematics α, ӓ and Turkish Çalışma\nSecond line'
        opts = dict(slot='files', cb='result', key=key, marker=marker(n), path=where)
        return page.evaluate(job+'({},'+str(jobid)+','+json.dumps(files or [])+','+json.dumps(payload)
                             +',true,'+json.dumps(opts)+')')

    def poll(n=1, paired=False, where='/', handled=''):
        return page.evaluate(task+'('+','.join(json.dumps(x) for x in (key, marker(n), paired, where, handled))+')')

    def settled(**kw):
        """Answers count once the text has been still for a moment."""
        poll(**kw)
        page.wait_for_timeout(1250)
        return poll(**kw)

    # The page until September 2026, and the one after it.
    def say(gen, role, text='', code=None, final=True):
        page.evaluate("""([gen, role, text, code, final])=>{
            window.seq = (window.seq || 0) + 1;
            const m = document.createElement('div');
            const p = document.createElement('p'); p.style.whiteSpace = 'pre-wrap'; p.textContent = text;
            let body = m;
            if (gen === 'old') { m.dataset.messageAuthorRole = role; m.dataset.messageId = 'm' + seq; }
            else {
                m.innerHTML = '<div><h4 class="sr-only">' + (role === 'user' ? 'You said:' : 'ChatGPT said:') + '</h4><div></div></div>';
                m.firstChild.setAttribute('data-content-search-unit-key', 't' + seq + ':0:' + role);
                body = m.querySelector('div > div');
                body.setAttribute(role === 'user' ? 'data-user-message-bubble' : 'data-chatgpt-selection-message-id', 'm' + seq);
                if (role === 'assistant') { m.setAttribute('data-chatgpt-assistant-response', ''); if (final) m.setAttribute('data-final-response', ''); }
            }
            if (text) body.append(p);
            if (code !== null) {
                const b = document.createElement('div');
                if (gen === 'old') b.innerHTML = '<pre><button>Copy code</button><code style="white-space:pre"></code></pre>', b.querySelector('code').textContent = code;
                else {
                    b.setAttribute('data-code-block', '');
                    b.innerHTML = '<span>text</span><button aria-label="Copy">Copy</button><div class="cm-editor"><div class="cm-content" role="textbox" contenteditable="true"></div></div>';
                    for (const line of code.split('\\n')) { const l = document.createElement('div'); l.className = 'cm-line'; l.textContent = line; b.querySelector('.cm-content').append(l); }
                }
                body.append(b);
            }
            document.body.append(m);
        }""", [gen, role, text, code, final])

    def idle():
        page.evaluate("""()=>{ const e = document.querySelector('#prompt-textarea'); if (e) e.innerText = '';
            const b = document.querySelector('form button'); b.dataset.testid = 'send-button'; }""")

    def sent(n=1): page.wait_for_function("window.__floatTask && window.__floatTask.state==='sent'", timeout=5000)

    listing = 'FILES ' + key + '\nLIST ALL'
    for gen in ('old', 'new'):
        setup()
        assert auto() is True and auto() is True
        assert poll()['s'] in ('sending', 'wait')
        sent()
        say(gen, 'user', marker()+'\nConnect')
        idle()
        assert poll()['s'] == 'wait'
        say(gen, 'assistant', 'Tablet connected.')
        assert poll()['s'] == 'wait' and settled()['s'] == 'done' and page.evaluate('clicks') == 1
        page.evaluate("history.replaceState({}, '', '/c/WEB:1')")
        assert settled()['path'] == '/c/WEB:1'
        say(gen, 'user', 'What is in forprompt?')
        say(gen, 'assistant', 'I will look.', listing)
        got = settled(paired=True, where='/c/WEB:1')
        assert (got['s'], got['key'], got['text']) == ('request', key, 'LIST ALL'), got
        assert settled(paired=True, where='/c/WEB:1', handled=got['id'])['s'] == 'done'
        assert auto(472, 2, '/c/WEB:1', [['eA==','image/jpeg','doc-3-p1.jpg'],['eA==','application/pdf','Notes.pdf']]) is True
        sent()
        assert page.evaluate('clicks===2 && files.length===2')
        say(gen, 'user', marker(2)+'\nResult')
        idle()
        plan = 'FILES '+key+'\nCREATE N1 D1 Uni\nCOPY F3 N1 Notes.pdf'
        say(gen, 'assistant', '', plan)
        assert settled(n=2, paired=True, where='/c/WEB:1')['text'] == 'CREATE N1 D1 Uni\nCOPY F3 N1 Notes.pdf'
        say(gen, 'user', 'Thanks')
        say(gen, 'assistant', 'You can LIST or READ files.')
        assert settled(n=2, paired=True, where='/c/WEB:1')['s'] == 'done'
        print('PASS', gen, 'page: connect, request, two attachments, plan, ordinary answer, one click per message', flush=True)

        for reply, code, want in [
                ('list', None, 'list'), ('READ F2', None, 'READ F2'), ('FILES '+key+'\nREAD F1 2-3\nThat is all.', None, 'READ F1 2-3'),
                ('Example', 'READ F1 1', 'READ F1 1'), ('', 'MOVE F1 D1', 'MOVE F1 D1'),
                ('For example', 'MOVE F1 D1', None), ('', 'rm -rf /', None), ('List of files is above.', None, None),
                ('Copy the text and read it.', None, None)]:
            say(gen, 'user', 'next')
            say(gen, 'assistant', reply, code)
            got = settled(n=2, paired=True, where='/c/WEB:1')
            assert got.get('text') == want, (gen, reply, code, got)
        say(gen, 'user', 'next')
        say(gen, 'assistant', '', 'FILES abcdef123456\nREAD F1')
        assert settled(n=2, paired=True, where='/c/WEB:1')['key'] == 'abcdef123456' # the app answers with the right key
        print('PASS', gen, 'page: loose wording is understood, explanations and sentences are not run', flush=True)

        # Pre-connection history, another chat, login and shared pages, Stop, and a page reload.
        setup(url='https://chatgpt.com/c/abc')
        say(gen, 'user', 'Old prompt')
        say(gen, 'assistant', '', 'LIST ALL')
        assert poll(where='/c/abc')['s'] == 'loading'
        say(gen, 'user', 'FloatAI '+key+' 11\nOther message')
        assert poll(where='/c/abc')['s'] == 'loading'
        say(gen, 'user', marker()+'\nConnect')
        assert poll(where='/c/abc')['s'] == 'wait'
        say(gen, 'assistant', 'Tablet connected')
        assert settled(where='/c/abc')['s'] == 'done'
        page.evaluate("history.pushState({}, '', '/c/other'); document.querySelectorAll('body > div').forEach(n => n.remove())")
        say(gen, 'user', 'hi')
        say(gen, 'assistant', '', 'LIST ALL')
        assert settled(paired=True, where='/c/abc')['s'] == 'away'
        assert auto(480, 2, '/c/abc') == 'away' and page.evaluate('clicks') == 0
        page.evaluate("history.pushState({}, '', '/share/abc')")
        assert poll(paired=True, where='/share/abc')['s'] == 'away'
        page.evaluate("history.pushState({}, '', '/c/abc'); window.__floatTask=null")
        assert poll(paired=True, where='/c/abc')['s'] == 'changed'
        print('PASS', gen, 'page: only the connected chat is served, nothing after Stop', flush=True)

    setup()
    assert auto()
    page.evaluate('window.__floatTask=null')
    page.wait_for_function('!window.__floatBusy', timeout=5000)
    assert page.evaluate('clicks===0')
    setup(draft='Preserve my draft')
    assert auto() == 'draft'
    assert page.evaluate("document.querySelector('#prompt-textarea').innerText==='Preserve my draft'")
    setup()
    assert auto()
    page.wait_for_function("document.querySelector('#prompt-textarea').innerText.startsWith('FloatAI')")
    page.evaluate("document.querySelector('#prompt-textarea').innerText='Changed by user'")
    page.wait_for_function('!window.__floatBusy', timeout=5000)
    assert page.evaluate('clicks===0') and poll()['s'] == 'draft'
    setup(url='https://auth.openai.com/')
    assert not auto() and poll()['s'] == 'away'
    print('PASS auto cancel, login page, draft and concurrent typing guards', flush=True)

    # The page ignores the click: one form submit, then the message stays for the next attempt.
    setup(action='none')
    page.evaluate("window.submits=0; document.querySelector('form').addEventListener('submit', e=>{e.preventDefault(); window.submits++;})")
    assert auto()
    page.wait_for_function("window.__floatTask.state!=='wait'", timeout=6000)
    assert poll()['s'] == 'mine' and page.evaluate('clicks===1 && submits===1')
    say('new', 'user', marker()+'\nConnect')
    page.evaluate("document.querySelector('#prompt-textarea').innerText=''")
    say('new', 'assistant', 'Tablet connected')
    assert settled()['s'] == 'done'
    print('PASS ignored click, one form submit, late confirmation', flush=True)

    # A manual send can clear the box long before the message appears. Never send twice.
    setup()
    page.evaluate("""()=>{ const b = document.querySelector('form button'); b.dataset.testid = 'voice-mode-button'; b.setAttribute('aria-label', 'Start voice mode'); }""")
    assert auto()
    page.wait_for_function("document.querySelector('#prompt-textarea').innerText.startsWith('FloatAI')")
    page.wait_for_timeout(60)
    page.evaluate("document.querySelector('#prompt-textarea').innerText=''")
    page.wait_for_function('!window.__floatBusy', timeout=5000)
    assert poll()['s'] == 'manual' and page.evaluate('clicks===0')
    say('new', 'user', marker()+'\nConnect')
    say('new', 'assistant', 'Tablet connected')
    assert settled()['s'] == 'done'
    print('PASS late message after manual Send, voice button never pressed', flush=True)

    # Newer composer: no ids, a hidden copy, a hidden Stop, four file inputs, code viewers that are text boxes.
    def composer():
        page.goto('https://chatgpt.com/')
        page.set_content("""<main></main>
          <div hidden><form data-chatgpt-composer><div class="ProseMirror" contenteditable="true" role="textbox">hidden copy</div></form><button aria-label="Stop">s</button></div>
          <form data-chatgpt-composer id="real"><div data-composer-attachments></div>
            <div class="ProseMirror" contenteditable="true" role="textbox" data-composer-markdown></div>
            <input type="file" accept="image/*" capture="environment"><input type="file" accept="image/*,video/*" multiple>
            <input type="file" accept="image/*" multiple><input type="file" multiple id="any">
            <button type="button" aria-label="Start dictation">d</button><button type="button" aria-label="Send">^</button></form>""")
        page.evaluate("""()=>{
          window.clicks=0; window.got=[];
          const timer=window.setTimeout.bind(window); window.setTimeout=(f,t)=>timer(f,Math.max(t/25,1));
          const form=document.querySelector('#real'), box=form.querySelector('[data-composer-attachments]');
          for (const i of form.querySelectorAll('input')) i.onchange=()=>{ for (const f of i.files) { got.push([i.id, f.name]);
              const c=document.createElement('div'); c.innerHTML='<img src="blob:x"><button type="button"></button>'; c.querySelector('button').setAttribute('aria-label','Remove '+f.name);
              c.querySelector('button').onclick=()=>c.remove(); if (!window.reject) box.append(c); } };
          form.querySelector('[aria-label=Send]').onclick=e=>{ window.clicks++; e.target.setAttribute('aria-label','Stop'); };
        }""")
    composer()
    say('new', 'assistant', '', 'x = 1')
    assert auto(490, 1, '/', [['eA==','image/jpeg','p1.jpg'],['eA==','application/pdf','Notes.pdf']]) is True
    page.wait_for_function("window.__floatTask.state==='sent'", timeout=5000)
    assert page.evaluate("got")==[['any','p1.jpg'],['any','Notes.pdf']] and page.evaluate('clicks')==1
    assert page.evaluate("document.querySelector('#real .ProseMirror').innerText").startswith(marker())
    composer()
    page.evaluate('window.reject=true')
    assert auto(491, 1, '/', [['eA==','application/pdf','Notes.pdf']]) is True
    page.wait_for_function("window.__floatTask.state!=='wait'", timeout=5000)
    assert poll()['s'] == 'pagecheck' and page.evaluate('clicks')==0
    print('PASS newer composer: right box, right file input, refused upload is not sent', flush=True)

    # No known message markers at all: only the visible session key can be used.
    setup()
    page.evaluate("""m=>{ const n=document.createElement('main'); n.innerText=m+'\\nConnect\\nTablet connected'; document.body.append(n); }""", marker())
    assert poll()['s'] == 'wait'
    page.evaluate("""k=>{ document.querySelector('main').innerText+='\\nlist\\nFILES '+k+'\\nLIST ALL\\nDone'; }""", key)
    poll()
    page.wait_for_timeout(6200)
    got = poll()
    assert (got['s'], got['text']) == ('request', 'LIST ALL'), got
    print('PASS unknown page markup: request found by its session key', flush=True)
    assert not errors,errors
    browser.close()
