# Downloads

This branch holds the signed APKs only. The source is on [`main`](https://github.com/VeigaPunk/opendesignapk).

Both apps can run on an Open Design key; OPD Code also takes keys from many other providers. **[Subscribe to Open Design here](https://go.open-design.ai/?utm_source=affiliate&utm_medium=creator&utm_campaign=affiliate_evergreen&utm_content=aff_043&ref=88c238593f8e430784a0777a6ea27868)** (affiliate link, I earn a commission). The apps work the same whichever way you sign up, and they are independent projects, not official Open Design apps.

## OPD Code: build websites and any other code on your phone with your own model keys

**[Download OPD Code 0.6.2](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-code-0.6.2.apk)** (18.8 MB, Android 10 or newer)

- Open the file on your phone and allow your browser to install apps if Android asks.
- It installs over every earlier version and keeps your projects and keys. It installs next to OPD Studio; neither replaces the other.
- New in 0.6.2: **Always allow everything** is on by default, also after an update. The model changes and deletes things on GitHub, and reads and saves in Google Drive, without asking, and projects may use the network. Turn it off in Settings to be asked as before, for example when you work with texts you do not trust: a text on GitHub or in Drive can try to instruct the model. "Block network access" in a project's menu blocks that one project.
- Also in 0.6.2: the dark empty band between the page and the keyboard is gone.
- New in 0.6.1: the **Effort** chip next to the model now shows for Claude, GPT, Gemini, Grok, Kimi, GLM and MiniMax models too, on most keys. Before, it showed only for some models on Open Design and DeepSeek keys. A model offers only the levels it has.
- New in 0.6.0: copy the chat. Every message, answer, list of steps and error has a copy button. The button at the top selects the whole chat, where you can untick parts before you copy, and **Copy the whole chat** in the project menu takes all of it in one go.
- New in 0.5.0: GitHub and Google Drive. Sign in to GitHub with a code through GitHub's own `gh`, which is in the app and makes the file larger. Push a project to a repository, open a pull request, or bring a repository in as a project. Save a project to Google Drive and take files from there. While they are connected the model can use them too, and it asks before it changes anything (since 0.6.2 only when **Always allow everything** is off). Google Drive needs [a one-time setup](https://github.com/VeigaPunk/opendesignapk#publish-github-and-google-drive).
- New in 0.4.0: a chip next to the model sets how long it thinks: Low, High or Max, or the model's own default. It appears for the reasoning models of Open Design and for DeepSeek, and is remembered for each model. Max can use more tokens.
- New in 0.3.1: switching between Chat, Preview and Code keeps the open file and unsaved edits, and many smaller fixes.
- New in 0.3.0: the home screen asks what to make and builds it from there. Templates, design systems and your projects are shown as pictures. After an answer the chat offers the next step in two words. Projects can be pinned, renamed and duplicated, and a page can be looked at full screen. Text is set in a font for reading; Settings has "Code font" for the old look.
- New in 0.2.1: models behind a server address you typed keep their tools when the server's list does not mention them, and the chat says "No files were changed" when a finished request changed nothing.
- New in 0.2.0: copy a key and tap **Paste a copied key**. omp pass, Vercel, Open Design, OpenCode Go, Z.ai Coding Plan and MiniMax are built in. Projects can be any code, Python and JavaScript run on the phone, and every key shows its usage.
- Signing certificate SHA-256: `af6ce2e93ba392de8f0d64d7da5555ed65e31692b11667c2422dd8967114dc49`
- 0.6.2 passes its automated tests. On an Android emulator the signed build installed over 0.6.1, kept a saved key and a project, and the new setting switched off and on. Working on GitHub and in Drive without being asked was tested against a pretend server only, not yet with a real account or on a physical phone.
- 0.6.1 passes its automated tests. On an Android emulator the signed build installed over 0.6.0, kept the saved key, showed the Effort chip for a Claude model and sent the chosen level to a pretend server. It was not yet tried with a real provider or on a physical phone.
- 0.6.0 passes its automated tests, which read the clipboard after each way of copying. On an Android emulator the signed build installed over 0.5.0, kept a project with its chat, and **Select all** copied that chat. It was not yet tried on a physical phone.
- 0.5.0 passes its automated tests. On an Android emulator the signed build installed over 0.4.0 and opened. GitHub and Google Drive were tested against a pretend server only, not yet with a real account or on a physical phone.
- 0.4.0 passes its automated tests. On an Android emulator the signed build installed over 0.3.1, kept the app's data and opened. The effort setting was not tried in the signed build. 0.3.0 was tested on an emulator: it installed over 0.2.1, took a key, built a page against a pretend provider and showed it. 0.2.0 was tested there with a live Open Design key. omp pass and Vercel are tested against a pretend server only. Python is tested in desktop Chromium, not yet on a physical phone.
- Earlier versions are still here: [0.6.1](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-code-0.6.1.apk), [0.6.0](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-code-0.6.0.apk), [0.5.0](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-code-0.5.0.apk), [0.4.0](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-code-0.4.0.apk), [0.3.1](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-code-0.3.1.apk), [0.2.1](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-code-0.2.1.apk), [0.2.0](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-code-0.2.0.apk), [0.1.0](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-code-0.1.0.apk).

## OPD Studio: with your Open Design key, or with your gateway

**[Download OPD Studio 0.4.1](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-studio-0.4.1-release.apk)** (22.7 MB, Android 10 or newer)

- Open the file on your phone and allow your browser to install apps if Android asks.
- It installs over 0.1.5 and every later version and keeps your keys and paired gateways. Coming from 0.1.4 or older: uninstall it first, because the signing key is new, then pair again.
- New in 0.4.1: the dark empty band between the page and the keyboard is gone from the connection and design screens.
- New in 0.4.0: publish from the phone, with or without a gateway. Open a file in Library and tap **Publish**. Videos go to YouTube, Vimeo, TikTok, X, Instagram, Facebook, LinkedIn, Bluesky, Mastodon, Telegram, Dailymotion and PeerTube, pictures to Mastodon and Telegram. You can also save a file to GitHub or Google Drive and bring one in from Drive. You sign in with your own accounts, and most of them need [a one-time setup](https://github.com/VeigaPunk/opendesignapk#publish-github-and-google-drive).
- New in 0.3.2: Library previews that fail have **Try again**, previews of long videos are no longer cut off after two minutes, and video and sound pause when you leave the app.
- New in 0.3.1: a crash is fixed. 0.3.0 closed when **Connect** was pressed with a real Open Design key. If you have 0.3.0, install this one over it.
- New in 0.3.0: the first screen shows what the app makes and offers **Use an Open Design key** first. Generate has example prompts, styles as small drawings that write themselves into your prompt, the model's sizes as shapes, reference pictures as pictures and your latest results. Library is a grid of pictures. Text is set in a font for reading; Settings has "Code font" for the old look.
- New in 0.2.0: it works without a computer. Choose **Use an Open Design key**, create a key in the Open Design Cloud Console and paste it. Images, video and audio are then made on your Open Design account. You can save several keys and gateways and switch between them.
- Design projects and Pipeline still need the gateway from `main` running on your computer.
- 0.4.1 passes its automated tests. On an Android emulator the signed build installed over 0.4.0 and opened.
- 0.4.0 passes its automated tests. On an Android emulator the signed build installed over 0.3.2 and opened. Sign-ins and uploads were tested against a pretend server only, not yet with a real account or on a physical phone.
- 0.3.1 was tested on an Android 14 emulator with a local stand-in for Open Design behind real TLS, so nothing was charged. The signed 0.3.0 build closed with `NetworkOnMainThreadException` when **Connect** was pressed. The signed 0.3.1 build installed over it, accepted the key on **Connect**, and opened the Studio screen with no crash. A debug build of the same fix was checked with a real key on Android 14, 15 and 16 emulators. That signed build was not tried with a live key or on a physical phone.
- Signing certificate SHA-256: `f04ff914a03dcb8da17715f2c0e22cb82f10f48b891d991d5da5639635448a3b`
- Earlier versions are still here: [0.4.0](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-studio-0.4.0-release.apk), [0.3.2](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-studio-0.3.2-release.apk), [0.3.0](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-studio-0.3.0-release.apk), [0.2.0](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-studio-0.2.0-release.apk), [0.1.6](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-studio-0.1.6-release.apk).

File checksums: see `SHA256SUMS.txt`
