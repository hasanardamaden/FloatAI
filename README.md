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

## Install

1. On the tablet, download `FloatAI.apk` from this repo's **Releases** page and open it. Allow "install unknown apps" if Android asks.
2. Open Float AI and sign in on the website you want. ChatGPT starts at the left of the toolbar. For Claude, tap **Claude** in the window's toolbar and sign in there with your email (a code is sent to you; Google sign-in may not work inside the app).
3. Tap **Open overlay permission** and turn it on.
4. Tap **START**. When Android asks to share the screen, choose **Entire screen** (with Capture Core installed, Capture Core asks instead, once).
5. Boox: long-press the app icon → App optimization, and stop it from being frozen.

## Build

On the boox-improvements branch, download the APK from the GitHub Actions run under Artifacts. These test builds leave the public release untouched.
Every build is signed with the same key (`app/floatai.jks`), so a new version installs over the old one.
