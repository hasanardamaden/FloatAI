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
    def auto(jobid=471, token=key, path='https://chatgpt.com/', files=None):
        payload = 'FloatAI '+token+'\nA question about mathematics α, ӓ and Turkish Çalışma'
        opts = dict(slot='files',cb='result',taskKey=token,folderUrl=path)
        return page.evaluate(job+'({},'+str(jobid)+','+json.dumps(files or [])+','+json.dumps(payload)
                            +',true,'+json.dumps(opts)+')')
    def poll(token=key):
        return page.evaluate(task+'('+json.dumps(token)+')')
    def answer(token,reply):
        page.wait_for_function("window.__floatTask.state==='sent'",timeout=4500)
        assert poll(token)=='wait'
        append("user","FloatAI "+token+"\nTask")
        append("assistant",reply)
        page.evaluate("""()=>{
            document.querySelector('#prompt-textarea').innerText='';
            document.querySelector('button').dataset.testid='send-button';
        }""")
    setup()
    assert auto() and auto()
    listing = "FILES "+key+"\nLIST ALL 0 notes"
    answer(key,listing)
    assert poll()==listing and page.evaluate('clicks')==1
    path='https://chatgpt.com/c/new'
    page.evaluate("history.pushState({}, '', '/c/new')")
    assert poll()==listing
    token2='100000aa0000'
    assert auto(472,token2,path)
    request="FILES "+token2+"\nREAD F3 1\nREAD F3 2"
    answer(token2,request)
    assert poll(token2)==request and poll(key)=='changed'
    token3='1111aaaabbbb'
    assert auto(473,token3,path,[['eA==','image/jpeg','doc-3-p1.jpg'],['eA==','image/jpeg','doc-3-p2.jpg']])
    plan="FILES "+token3+"\nCREATE N1 D1 Uni\nCOPY F3 N1 Notes.pdf"
    answer(token3,plan)
    assert poll(token3)==plan
    assert page.evaluate('clicks===3 && files.length===2 && !log.some(x=>x.startsWith("result:"))')
    print("PASS foreground automatic LIST, READ, two attachments and one plan without repeated sends",flush=True)
    setup()
    assert auto()
    answer(key,"The answer is in the notes.")
    assert poll()=='done'
    append('user','Other question')
    append('assistant',listing)
    assert poll()=='wait'
    setup()
    assert auto()
    answer(key,"FILES abcdef123456\nREAD F3 1")
    assert poll()=='invalid'
    print('PASS ignores stale or unrelated turns, stops on ordinary answer',flush=True)
    setup()
    assert auto()
    page.evaluate('window.__floatTask=null')
    page.wait_for_function('!window.__floatBusy',timeout=5000)
    assert page.evaluate('clicks===0') and poll()=='changed'
    setup(draft='Preserve my draft')
    assert auto() == 'draft'
    assert page.evaluate("document.querySelector('#prompt-textarea').innerText==='Preserve my draft'")
    setup()
    assert auto()
    page.evaluate("document.querySelector('#prompt-textarea').innerText='Changed by user'")
    page.wait_for_function('!window.__floatBusy',timeout=5000)
    assert page.evaluate('clicks===0')
    setup()
    assert auto()
    page.evaluate("history.pushState({}, '', '/c/another')")
    page.wait_for_function('!window.__floatBusy',timeout=5000)
    assert page.evaluate('clicks===0')
    setup(url='https://auth.openai.com/')
    assert not auto() and poll()=='changed'
    print('PASS auto cancel, login page, draft, concurrent typing and navigation guards',flush=True)
    setup()
    page.evaluate("""()=>{
        delete window.FloatAIChat;
        const editor=document.querySelector('#prompt-textarea');
        editor.removeAttribute('id'); editor.className='ProseMirror';
        const hidden=document.createElement('button');
        hidden.dataset.testid='stop-button';hidden.hidden=true;
        document.body.appendChild(hidden);
    }""")
    assert auto() is True
    page.wait_for_function("window.__floatTask.state==='sent'",timeout=4500)
    page.evaluate("document.querySelector('button').dataset.testid='send-button'")
    def connected(pairing=True):
        return page.evaluate(task+'('+json.dumps(key)+',true,'+json.dumps(pairing)+')')
    append('user','Old prompt')
    append('assistant',listing)
    assert connected()=='wait'
    append('user','FloatAI '+key+'\nConnect')
    append('assistant',listing)
    assert connected()=='done'
    append('user','What is in forprompt?')
    append('assistant',listing)
    assert connected()==listing and poll()=='wait'
    append('user','Another question')
    append('assistant','FILES aabbccddeeff\nREAD F1 1')
    assert connected()=='invalid'
    print('PASS linked chat, alternate editor without bridge, hidden stop button, stale key and pre-connection history',flush=True)
    setup()
    page.evaluate("document.querySelector('#prompt-textarea').remove()")
    assert auto()=='noeditor'
    page.evaluate("window.__floatTask={key:'0123456789ab',state:'sent'}")
    append('user','FloatAI '+key+'\nManual pairing')
    append('assistant','Tablet connected')
    assert connected()=='done'
    append('user','List my files')
    append('assistant',listing)
    assert connected()==listing
    print('PASS manual connection and chat command',flush=True)
    setup()
    page.evaluate("""()=>{
        const e=document.querySelector('#prompt-textarea');
        e.setAttribute('inputmode','text');
        e.onfocus=()=>window.modeAtFocus=e.inputMode;
        e.oninput=()=>{
            const newEditor=e.cloneNode(true);
            e.remove();
            window.dispatchEvent(new Event('resize'));
            setTimeout(()=>document.querySelector('form').prepend(newEditor),620);
        };
    }""")
    assert auto()
    page.wait_for_function("window.__floatTask.state==='sent'",timeout=4500)
    assert page.evaluate("modeAtFocus==='none' && document.querySelector('#prompt-textarea').inputMode==='text' && clicks===1")
    print('PASS editor replacement on resize, keyboard mode restored, single send',flush=True)
    setup(action='none')
    assert auto()
    page.wait_for_function("window.__floatTask.state==='manual'",timeout=5500)
    assert connected()=='manual'
    append('user','FloatAI abcdef123456')
    append('assistant','Tablet connected')
    assert connected()=='manual'
    append('user','FloatAI '+key+'\nConnect')
    append('assistant','Tablet connected')
    assert connected()=='done'
    append('user','List my files')
    append('assistant',listing)
    assert connected()==listing and page.evaluate('clicks')==1
    print('PASS delayed message confirmation, wrong key rejected, no retry',flush=True)
    setup()
    page.evaluate("""()=>{
        const editor=document.querySelector('#prompt-textarea');
        editor.oninput=e=>{
            editor.oninput=null;
            setTimeout(()=>{
            const u=document.createElement('div');
            u.dataset.messageAuthorRole='user';
            u.style.whiteSpace='pre-wrap';
            u.innerText=e.target.innerText;
            document.body.appendChild(u);
            editor.innerText='';
            }, 1);
        };
    }""")
    assert auto()
    page.wait_for_function("window.__floatTask.state==='sent'",timeout=4500)
    append('assistant','Tablet connected')
    assert connected()=='done' and page.evaluate('clicks')==0
    print('PASS manual send racing automatic confirmation',flush=True)
    setup()
    page.evaluate("""()=>{
        const button=document.querySelector('button');
        button.removeAttribute('data-testid');
        button.setAttribute('aria-label','Send message');
        window.outside=0;
        const other=button.cloneNode(true);
        other.onclick=()=>window.outside++;
        document.body.prepend(other);
    }""")
    assert auto()
    page.wait_for_function("window.__floatTask.state!=='wait'", timeout=5500)
    assert page.evaluate("clicks===1 && outside===0 && window.__floatTask.state==='sent'")
    print('PASS composer Send message control, unrelated button ignored',flush=True)
    setup()
    page.evaluate("""()=>{
        const b=document.querySelector('button');
        b.id='composer-submit-button';
        b.dataset.testid='voice-mode-button';
        b.setAttribute('aria-label','Start voice mode');
    }""")
    assert auto()
    page.wait_for_function("document.querySelector('#prompt-textarea').innerText.startsWith('FloatAI')")
    page.wait_for_timeout(90)
    # Manual send clears the draft before ChatGPT renders the matching user message.
    page.evaluate("document.querySelector('#prompt-textarea').innerText=''")
    page.wait_for_function("!window.__floatBusy",timeout=4500)
    assert connected()=='manual',connected()
    append('user','FloatAI '+key+'\nConnect')
    append('assistant','Tablet connected')
    assert connected()=='done'
    append('user','What is in forprompt?')
    append('assistant',listing)
    assert connected()==listing and page.evaluate("clicks===0")
    print('PASS late user bubble after manual Send, no duplicate clicks or voice activation',flush=True)
    def recovering():
        return page.evaluate(task+'('+json.dumps(key)+',true,true,true)')
    setup(url="https://chatgpt.com/?model=x")
    assert auto(path='https://chatgpt.com/')
    page.wait_for_function("window.__floatTask.state==='sent'",timeout=4500)
    page.evaluate("history.replaceState({},'', '/c/abc?model=x')")
    assert recovering()=='wait'
    page.evaluate("history.replaceState({},'', '/c/abc/#latest')")
    assert recovering()=='wait' and page.evaluate("clicks===1")
    setup(url="https://chatgpt.com/c/abc")
    assert recovering()=='loading'
    append('user','FloatAI abcdef123456')
    append('assistant','Tablet connected')
    assert recovering()=='loading'
    append('user','FloatAI '+key+'\nConnect')
    assert recovering()=='wait'
    append('assistant','Tablet connected')
    assert recovering()=='done'
    append('user','List files')
    append('assistant',listing)
    assert recovering()==listing and page.evaluate('clicks')==0
    page.evaluate('window.__floatTask=null')
    assert recovering()=='changed'
    setup(url="https://chatgpt.com/share/abc")
    append('user','FloatAI '+key+'\nConnect')
    assert recovering()=='changed'
    print('PASS new chat address changes, reload before reply, keyed recovery, no resend or revival after Stop',flush=True)
    setup()
    assert auto()
    answer(key,'Tablet connected')
    page.evaluate("history.pushState({}, '', '/work/threads/abc:123?mode=work')")
    assert recovering()=='done'
    append('user','Show my tablet files')
    append('assistant','list')
    assert recovering()=='FILES '+key+'\nLIST ALL 0'
    for cmd, normalized in [('list d2 books','LIST D2 0 books'),('read f2','READ F2 1'),
            ('READ F3 4','READ F3 4'), ('RENAME F1 Study.pdf','RENAME F1 Study.pdf'),
            ('CREATE N1 D1 Notes','CREATE N1 D1 Notes'), ('MOVE F1 D1','MOVE F1 D1'),
            ('COPY F1 D1','COPY F1 D1')]:
        append('assistant',cmd)
        assert recovering()=='FILES '+key+chr(10)+normalized
    append('assistant','READ F1 1')
    page.evaluate("document.body.lastChild.insertAdjacentHTML('afterbegin','<button>Copy code</button>')")
    assert recovering()=='FILES '+key+chr(10)+'READ F1 1'
    page.evaluate("document.body.lastChild.prepend('Example only')")
    assert recovering()=='done'
    append('assistant','Run arbitrary shell commands')
    assert recovering()=='done'
    page.evaluate("history.pushState({}, '', '/workspace/share/secret')")
    assert recovering()=='changed'
    print('PASS private work route, all six short commands, quoted example and shared page ignored',flush=True)
    assert not errors,errors
    browser.close()
