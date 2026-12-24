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

## ChatGPT folders (3.24)

ChatGPT can work with folders on the tablet that you pick: list and search them, read pages, get whole files, and propose new folders, moves, copies and renames. You approve every change on the tablet first.

### Connect a chat

1. In **Settings → ChatGPT folders**, enable folder commands and tap **Add folder**. A folder includes its subfolders.
2. Open ChatGPT in Float AI with an empty message box. Tap **Folders → Connect this chat**, check the folders, and tap **Connect**. Float AI posts the instructions and folder names in the chat. **Connect and ask** does the same, starting with your question.
3. Wait for **Stop · Connected**, then ask in the normal message box. For example "List my notes from this week", "Read the first page of the scans and suggest better names" or "Get the Word file about circuits and summarize it".

ChatGPT answers with a small code block, Float AI runs it and posts the result as the next message in your name:

| Command | What it does |
| --- | --- |
| `LIST ALL`, `LIST D1`, `LIST ALL circuits` | Folders and files with size and date, or a search in names |
| `MORE`, `RECENT` | The rest of the last list, the newest files |
| `READ F1`, `READ F1 2-5` | Pages as pictures, including handwriting and highlights saved in the PDF, or text. Up to 6 pages at once, 60 per connection |
| `GET F1 F2` | The original files as attachments. Up to 4 at once, 10 MB each. Word, Excel, PowerPoint, PDF, text and pictures |
| `CREATE N1 D1 Name`, `MOVE F1 D2`, `COPY F1 D2`, `RENAME F1 Name.pdf` | Proposed changes. Up to 30 at once. There is no delete and nothing is overwritten |

If ChatGPT gets a command wrong, Float AI tells it why and it can try again. The connection stays open after changes, and new or moved files show up without reconnecting.

### What the toolbar button says

- **Stop · Connected**: ask in the chat. Tap the button to disconnect.
- **Stop · Paused**: the window was closed, or another AI or another chat is open. Nothing is read or sent. It goes on when you return to the connected chat.
- **Stop · Clear draft**: a result is ready, but there is text in the message box. Send or clear it.
- **Stop · Review**: a dialog shows the proposed changes. Uncheck what you don't want. Closing it changes nothing and keeps the connection.
- **Stop · Tap Send** or **Check chat**: ChatGPT didn't react to Send. If the message is still in the box, tap Send once.

If the message box can't be found, Float AI offers the message for you to copy, paste and send.

The connection ends with Stop, New chat, a change of the saved folders, or after 30 minutes without a file request.

### Handwriting in PDFs

NeoReader writes your notes into the PDF when you close the document, or with **Embed PDF** in its handwriting toolbar. ChatGPT sees them after that. Android's own PDF renderer leaves such notes out, so Float AI draws them onto the page picture. If some can't be drawn, the page says so and ChatGPT is told to get the whole file.

### What is shared

- Everything ChatGPT requests goes to chatgpt.com as messages from your account: the instructions, folder names, names and paths below the checked folders, and, if **Send requested pages and files automatically** is checked, pages and files. Paths outside the checked folders are never shown. Choose only folders you are comfortable sharing.
- Float AI serves only the latest reply in the connected chat, and only while that chat is on screen. Each connection has its own key.
- **Undo moves and renames** (in Folders, after Stop) reverses the last batch. Copies and new folders stay. A batch can stop halfway if storage changes. ChatGPT and you both see how far it got.
- Moves need the same storage volume. To transfer to an SD card, ask for a copy.

### ChatGPT's page

There is no official interface for this, so Float AI works with the chatgpt.com page itself. In late September 2026 that page was rebuilt, which stopped 3.17–3.22 from seeing any reply. 3.23 supports both page versions, and falls back to the visible text if the page changes again.

### Manual selection

To see every page before it is shared, choose the files yourself. This works in the ChatGPT tab, both full-screen and floating. It adds no server, API key or background file monitor.

1. In **Settings → ChatGPT folders**, enable folder commands and use **Add folder**. Choose a study folder in Android's local storage picker. Add more folders separately. Each includes its subfolders. Overlapping roots are rejected so revoking one is unambiguous.
2. In ChatGPT, wait for an empty draft, then tap **Folders → Suggest names**. Choose one saved folder. Likely generic names appear first. Check up to four files, then tap **Preview**. Changing the filter resets the selection. Check all the previews, including any files selected for you.
3. **Add to ChatGPT** exposes the shown data to chatgpt.com. Attachments can upload immediately. The app prepares a draft with instructions. Review it, add preferences such as “Use Turkish titles” and press **Send** yourself.
4. After the answer finishes, tap **Folders → Review ChatGPT reply** in the same window. If the site layout changed, paste the contents of the command block when prompted. Uncheck any unwanted changes, then tap **Rename checked files**. This manual action only renames files in place. **Folders → Undo last rename** can restore the last confirmed batch in this window. A new rename replaces the previous undo list. A storage error or interruption may leave a partially applied batch. Check the names before retrying.
5. For questions, use **Folders → Ask about files**. Select up to 30 relative filenames, or include the first pages of up to four files. Add your question at the end of the draft. If ChatGPT requests more pages or a filename search, review its reply as above. This mode cannot rename anything.

### Scope and limits

- **Switch off** to end sessions in both windows, discard in-memory results and hide the button. **Remove** releases the saved Android permission. Switching off preserves the folder choices. Neither action recalls data already added to a website or rolls back an edit already in progress. Normal manual attachments and the separate Document button are unaffected.
- The local picker uses Android's external storage provider for internal storage or an SD card. The folder feature never uses the older all-files browser. Each scan reads metadata only, up to 10,000 entries, about 1,000 directories, two million path characters or roughly 20 seconds. A partial scan is flagged. Choose a narrower root if needed. Hidden files and unsafe names are skipped. No permanent content index is built.
- Supported previews are PDF pages, JPEG/PNG/WebP images and text files. Images and PDF pages are rendered in an isolated process, resized and sent as JPEGs. Text blocks are 3,000 characters each. Scans, small print, rotated images, or locked files may give poor results. Only share material you are comfortable uploading.
- In manual mode, a tap on **Review ChatGPT reply** looks for one command block in the latest assistant message. FIND filters the current scan locally. READ uses IDs from the reviewed selection and requests up to four pages. RENAME is available in naming mode only. Folder commands never run arbitrary code. Each command carries a temporary session ID. Manual mode never auto-sends.
- Sessions expire after 30 minutes of inactivity. Using New chat, changing folder permissions or closing the app clears the session and undo. Stay in the same ChatGPT conversation and window. ChatGPT may answer in ordinary text or decline a command. Review every suggestion.

## Install

1. On the tablet, download `FloatAI-3.24.apk` from this repo's **Releases** page and open it. Allow "install unknown apps" if Android asks.
2. Open Float AI and sign in on the website you want. ChatGPT starts at the left of the toolbar. For Claude, tap **Claude** in the window's toolbar and sign in there with your email (a code is sent to you; Google sign-in may not work inside the app).
3. Tap **Open overlay permission** and turn it on.
4. Tap **START**. When Android asks to share the screen, choose **Entire screen** (with Capture Core installed, Capture Core asks instead, once).
5. Boox: long-press the app icon → App optimization, and stop it from being frozen.

## Build

On the boox-improvements branch, download the APK from the GitHub Actions run under Artifacts. These test builds leave the public release untouched.
Every build is signed with the same key (`app/floatai.jks`), so a new version installs over the old one.
