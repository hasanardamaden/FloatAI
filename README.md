# Float AI

Puts the Gemini website, signed in with **your own Google account and subscription**, in a floating window on Android e-ink tablets (Boox).

- The round **AI** bubble stays on top of every app. Tap it to show or hide Gemini, and drag it to move it.
- **You can keep typing in your book.** The window only takes the keyboard after you touch it. Tap outside it and the app underneath gets the touches and the keyboard back.
- **Shot** (or a long press on the bubble) hides the window, captures the screen and puts the picture into Gemini's message box.
  - If the picture doesn't appear, tap Gemini's **+ → Upload** and the screenshot is picked automatically.
- **New** starts a new chat, **Size** changes the window height, **—** hides the window and **✕** quits.
- **Share pictures to Float AI** from any app (Share → Float AI): they open in the floating window. In Settings → *Pictures shared to Float AI*, choose one of your prompt buttons to be added (and sent, if it sends automatically) with them. Snap Note's **Ask AI** button uses this to send your cut-out and your written note; its **Quick AI** button does it in the background (the window stays hidden, the bubble starts if needed and shows ✓ when the answer is ready). If Float AI has just started, the window is shown while Gemini loads and closes by itself once the question is sent. While the window is closed, a note next to the bubble shows what Gemini is doing (its thinking), then the start of the answer once it is really finished. Other apps can do the same by adding the boolean extra `com.floatai.app.extra.QUICK`.
- Pick the model (for example Neon) in Gemini's own model menu.
- E-ink tweaks: animations and transitions are turned off, the page stays in light mode, and the window is black and white.

## Install

1. On the tablet, download `FloatAI.apk` from this repo's **Releases** page and open it. Allow "install unknown apps" if Android asks.
2. Open Float AI → **Sign in to Gemini** and sign in, then tap **Done**.
3. Tap **Open overlay permission** and turn it on.
4. Tap **START**. When Android asks to share the screen, choose **Entire screen**.
5. Boox: long-press the app icon → App optimization, and stop it from being frozen.

## Build

GitHub Actions builds the APK on every push and publishes it as the `latest` release.
Every build is signed with the same key (`app/floatai.jks`), so a new version installs over the old one.
