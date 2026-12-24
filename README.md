# Float AI

Puts the Gemini, Claude and ChatGPT websites, signed in with **your own accounts and subscriptions**, in a floating window on Android e-ink tablets (Boox).

- **ChatGPT | Gemini | Claude** now appear together on the left. In **Settings → AI buttons**, check or uncheck each shortcut. Use **Up** to move one left or **Down** to move it right. The same layout applies in floating, full-screen and split-screen views. Hidden shortcuts can be restored here. Your open pages, custom prompts and Snap Note sharing destination stay unchanged.
- **ChatGPT** opens chatgpt.com. Sign in there using your normal account. No API key is required. For Snap Note, select **Settings → Pictures shared to Float AI → Answered by → ChatGPT**. Choose a prompt for Quick AI. The window stays visible during submission, as for Claude. The bubble uses the Stop control for status only. Read the answer in the window.
- Web login and composer controls depend on the site and your version of Android System WebView. If a sign-in method is unavailable, update WebView and try the original login method in full screen. If a file or delivery cannot be confirmed, check the draft and chat before trying again. ChatGPT does not repeat a Send click or auto-send over an existing draft.
- Closing the window while a question is still being sent to Gemini doesn't stop it: the page keeps running invisibly until it's sent. Claude's page only sends while it's on screen, so for Claude (Quick AI included) the window shows while the pictures and prompt go in, and closes by itself once Claude has really taken the message (checked for up to 45 s: Stop shows, the box empties, your message appears or the chat gets its address; if the press didn't take, Enter once; never pressed twice). Pictures go into Claude all in one go, through its file input like its own file picker (else one paste holding all), and only once its page is on screen.
- The note next to the bubble: "working…" while the window is closed, "✓ answer ready" for 10 s. A tap anywhere else puts it away.

- The round **AI** bubble stays on top of every app. Tap it to show or hide the window, and drag it to move it.
- **Works with Snap Note's fast pen.** Float AI tells Snap Note where its bubble and answer note are, so pen taps on them reach Float AI, and Snap Note pauses its pen while Float AI's window or crop screen is open.
- **You can keep typing in your book.** The window only takes the keyboard after you touch it. Tap outside it and the app underneath gets the touches and the keyboard back.
- **Shot** (or a long press on the bubble) hides the window, captures the screen and puts the picture into the AI's message box.
  - If the picture doesn't appear, use the site's own attach button (Gemini **+ → Upload**, Claude **+**): the screenshot is picked automatically.
  - With **[Capture Core](https://github.com/hasanardamaden/core-app)** installed, screenshots come from it: Float AI and Snap Note share one screen capture, so "Start now?" is asked once instead of each app stopping the other's capture.
- **New** starts a new chat, **Size** changes the window height, **—** hides the window and **✕** quits.
- **Share pictures to Float AI** from any app (Share → Float AI): they open in the floating window. In Settings → *Pictures shared to Float AI*, choose which AI answers them (Gemini, Claude or ChatGPT) and one of your prompt buttons to be added (and sent, if it sends automatically) with them. Snap Note's **Ask AI** button uses this to send your cut-out and your written note; its **Quick AI** button starts the bubble if needed and sends the selected prompt. Gemini can send in the background, while Claude and ChatGPT briefly open during submission. If Float AI has just started, the window is shown while the page loads and closes by itself once the question is sent. Gemini and Claude can show a preview next to the bubble. ChatGPT indicates readiness without copying the answer. Other apps can do the same by adding the boolean extra `com.floatai.app.extra.QUICK`.
- Pick the model in the site's own model menu.
- E-ink tweaks: animations and transitions are turned off, the page stays in light mode, and the window is black and white.

## ChatGPT folders (3.22)

### Connect this chat

Enable **Settings → ChatGPT folders**, add a local folder, then open ChatGPT in Float AI. Tap **Folders → Connect this chat**, check only the folders you want, choose whether to share requested pages, then tap **Connect**. The first message shares instructions and the selected folder names. Wait for **Stop · Connected**. Type your requests directly into the normal ChatGPT message box, including follow-up questions. For example, “List the files in forprompt, read the first page of two scans and suggest descriptive filenames.”

Float AI watches this open conversation for a limited set of file requests carrying the current connection key. Names, relative paths and permitted pages can be sent automatically. Review any changes in the tablet dialog. Stop, switching chats, hiding the window, five minutes, or an edit proposal ends the connection. The same page and turn limits below apply. There is no remote access when the chat is closed.

The connection accepts standalone LIST, READ, MOVE, COPY, RENAME and CREATE replies in the active chat. The app can supply the header and defaults to the first page for READ. Only connect chats where you intend to share documents.

If the toolbar says **Stop · Waiting**, leave this conversation open while Float AI checks for the matching message after a page reload. It waits up to 30 seconds without sending again.

If the toolbar says **Stop · Check chat**, check whether the FloatAI message is already in the conversation. If it is still in the editor, review it and tap Send once. Float AI waits for the matching message without resending it.

If **Connect manually** appears, save any draft first. **Copy message** places the outgoing text on the system clipboard. Paste it and send it in the same chat. This fallback supports text only. Image and PDF delivery still require a compatible ChatGPT editor. The assistant may reply in ordinary prose if it does not recognize the command format.

### Automatic task

1. In **Settings · 3.22 → ChatGPT folders**, enable folder commands and add local folders. A saved folder includes its subfolders.
2. Open a normal ChatGPT conversation with an empty message box in Float AI. Tap **Folders → Automatic task**, type a question or instruction, and check the folders this task can use.
3. **Start and send** shares the question, folder names and matching relative paths with chatgpt.com. The page option starts checked. Uncheck it for names only. When checked, ChatGPT can also request pages from listed files without another confirmation. Choose only folders whose content you’re comfortable sharing.
4. Stay in the same window. Float AI sends requested results automatically. Tap **Stop** on the toolbar to stop further requests. A chat change, hidden window, interrupted send or timeout can also end the task. Check the draft and chat before retrying. Anything already sent or attached may remain on the website.
5. Answers appear in the chat. If ChatGPT proposes file changes, review the full paths in the Android dialog, uncheck unwanted actions and tap **Apply checked changes**. Keep the parent folders needed by the checked actions. The results dialog reports what Android completed.

Try “Find my differential equations notes, read the first page of each, and move the relevant ones into a new Exam review folder under Mathematics. Rename the scans using their titles.” For a question, try “Find the circuits handout and explain the example on page 4.”

- **Discovery** scans metadata once per task across up to eight checked roots. Local keyword matching ignores case and accents. Folders, names and page requests use temporary IDs. The app returns up to 12 initial matches and 24 results per search page, with a 120-row task budget. Search covers filenames and subfolders. There is no full-text or handwriting index.
- **Reading** is limited to four pages per turn and eight pages per task. Requests can include specific PDF pages, JPEG/PNG/WebP images and blocks from UTF-8 TXT, MD, CSV, TSV or LOG files. Other visible files with supported names can be listed, moved or copied without reading their contents into the chat.
- **Changes** support creating folders including nested folders, copying, moving, and renaming, including a new name in a move or copy. Up to 30 changes can be reviewed together. The app checks permissions, metadata, extensions, parent folders and collisions before starting. It streams copies through a temporary file and verifies the byte count. Moves require support from Android and the same storage volume. To transfer to an SD card, ask for a copy. There is no delete or overwrite command.
- **Undo moves and renames** is available for the most recent such batch until the session ends. It leaves new copies and folders intact. A batch can partially complete if storage changes or you stop it. Check the results and affected files before repeating a request.
- **Boundaries** apply to a single foreground task with a five-minute and seven-message limit. Only the latest reply paired with the current request key can ask for more data. Regular chats, sign-in screens, shared links and other AI tabs do not start file tasks. The site may change its markup, or ChatGPT may respond in prose instead of using a command. Use the manual controls if that happens.

### Manual selection

Folder commands start **off**. It works in the ChatGPT tab in Float AI, both full-screen and floating. It adds no server, API key or background file monitor.

1. In **Settings → ChatGPT folders**, enable folder commands and use **Add folder**. Choose a study folder in Android's local storage picker. Add more folders separately. Each includes its subfolders. Overlapping roots are rejected so revoking one is unambiguous.
2. In ChatGPT, wait for an empty draft, then tap **Folders → Suggest names**. Choose one saved folder. Likely generic names appear first. Check up to four files, then tap **Preview**. Changing the filter resets the selection. Check all the previews, including any files selected for you.
3. **Add to ChatGPT** exposes the shown data to chatgpt.com. Attachments can upload immediately. The app prepares a draft with instructions. Review it, add preferences such as “Use Turkish titles” and press **Send** yourself.
4. After the answer finishes, tap **Folders → Review ChatGPT reply** in the same window. If the site layout changed, paste the contents of the command block when prompted. Uncheck any unwanted changes, then tap **Rename checked files**. This manual action only renames files in place. **Folders → Undo last rename** can restore the last confirmed batch in this window. A new rename replaces the previous undo list. A storage error or interruption may leave a partially applied batch. Check the names before retrying.
5. For questions, use **Folders → Ask about files**. Select up to 30 relative filenames, or include the first pages of up to four files. Add your question at the end of the draft. If ChatGPT requests more pages or a filename search, review its reply as above. This mode cannot rename anything.

### Scope and limits

- **Switch off** to end sessions in both windows, discard in-memory results and hide the button. **Remove** releases the saved Android permission. Switching off preserves the folder choices. Neither action recalls data already added to a website or rolls back an edit already in progress. Normal manual attachments and the separate Document button are unaffected.
- The local picker uses Android's external storage provider for internal storage or an SD card. The folder feature never uses the older all-files browser. Each scan reads metadata only, up to 10,000 entries, about 1,000 directories, two million path characters or roughly 20 seconds. A partial scan is flagged. Choose a narrower root if needed. Hidden files and unsafe names are skipped. No permanent content index is built.
- Supported previews are PDF pages, JPEG/PNG/WebP images and UTF-8 text excerpts. Images and PDF pages are rendered in an isolated process, resized and sent as JPEGs. Text blocks are 3,000 characters each. Scans, small print, rotated images, locked files or unusual encodings may give poor results. Only share material you are comfortable uploading.
- In manual mode, a tap on **Review ChatGPT reply** looks for one command block in the latest assistant message. FIND filters the current scan locally. READ uses IDs from the reviewed selection and requests up to four pages. RENAME is available in naming mode only. Folder commands never run arbitrary code. Each command carries a temporary session ID. Manual mode never auto-sends.
- Sessions expire after 30 minutes of inactivity. Changing provider, using New chat, changing folder permissions or closing the app clears the session and undo. Stay in the same ChatGPT conversation and window. ChatGPT may answer in ordinary text or decline a command. Review every suggestion.

## Install

1. On the tablet, download `FloatAI-3.22.apk` from this repo's **Releases** page and open it. Allow "install unknown apps" if Android asks.
2. Open Float AI and sign in on the website you want. ChatGPT starts at the left of the toolbar. For Claude, tap **Claude** in the window's toolbar and sign in there with your email (a code is sent to you; Google sign-in may not work inside the app).
3. Tap **Open overlay permission** and turn it on.
4. Tap **START**. When Android asks to share the screen, choose **Entire screen** (with Capture Core installed, Capture Core asks instead, once).
5. Boox: long-press the app icon → App optimization, and stop it from being frozen.

## Build

On the boox-improvements branch, download the APK from the GitHub Actions run under Artifacts. These test builds leave the public release untouched.
Every build is signed with the same key (`app/floatai.jks`), so a new version installs over the old one.
