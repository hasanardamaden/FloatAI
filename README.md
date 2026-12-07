# Float AI

A floating Gemini assistant for Android e-ink tablets (Boox). It's built for studying.

- A round **AI bubble** stays on top of every app. Tap it to open the chat window, and drag it to move it.
- **You can keep typing in your book.** The chat window only takes the keyboard while you're typing in its own box. Tap anywhere outside it and the app underneath gets touches and the keyboard back.
- **Shot** hides the window, captures the screen and attaches the capture to your next question. If you tap Send with the box empty, you get an explanation of the page.
- **—** shrinks the window back to the bubble. Your conversation is kept.
- **Size** switches between three window heights, **New** starts a new chat, and **✕** quits.
- The design suits e-ink: black and white, with no animations or shadows.

## Install

1. On the tablet, download `FloatAI.apk` from this repo's **Releases** page and open it. Allow "install unknown apps" if Android asks.
2. Get a free API key at https://aistudio.google.com (click "Get API key").
3. Open Float AI, paste the key and tap **Save**.
4. Tap **Open overlay permission** and turn on "Display over other apps" for Float AI.
5. Tap **START**. When Android asks to share your screen, choose **Entire screen**.
6. Boox: in the app's settings (long-press the icon → App Management / Freeze settings), stop the system from freezing Float AI. Otherwise the bubble can disappear.

## Build

Every push makes GitHub Actions build the APK (`.github/workflows/build.yml`) and publish it as the `latest` release.
To build it yourself, open the project in Android Studio, or run `gradle assembleRelease` with the Android SDK and Gradle 8.7+ installed.
