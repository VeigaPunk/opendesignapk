# OPD Studio

**[Download the APK (0.5.1)](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-studio-0.5.1-release.apk)** · Android 10 or newer · [checksum and install steps](https://github.com/VeigaPunk/opendesignapk/tree/downloads)

**[See it working on the showcase page](https://veigapunk.github.io/opendesignapk/)**

<a href="https://veigapunk.github.io/opendesignapk/"><img src="https://github.com/VeigaPunk/opendesignapk/raw/gh-pages/shots/demo.gif" width="240" alt="OPD Studio walkthrough: add an Open Design key, pick a model, confirm the price, see the finished image in the Library, switch between two accounts"></a>

The walkthrough was captured on an Android emulator with `tools/mock-cloud.py` standing in for Open Design Cloud, so nothing was charged and the picture in it is a test gradient, not a model's output.

**[Subscribe to Open Design here](https://go.open-design.ai/?utm_source=affiliate&utm_medium=creator&utm_campaign=affiliate_evergreen&utm_content=aff_043&ref=88c238593f8e430784a0777a6ea27868)** (affiliate link, I earn a commission). The app works the same whichever way you sign up, and it is an independent project, not an official Open Design app.

OPD Studio is an Android app for generating media with AMR models, working with [Open Design](https://github.com/nexu-io/open-design) projects, and preparing video for YouTube, Vimeo, TikTok, X and others, and publishing it under your own accounts — plus the small host-side gateway, `opdgw`, that does the work. For images, video and audio it also works [on its own, without a gateway](#standalone-an-open-design-key-instead-of-a-gateway).

This repository also holds **OPD Code** (`:coder`), a second, standalone app that builds websites, scripts and any other code on the phone with your own model keys. [Download it here](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-code-0.6.9.apk), or read [its own section below](#opd-code); everything else on this page is about OPD Studio.

Paired with a gateway, OPD Studio holds no secret of the host: AMR keys, Open Design tokens and the host's platform tokens stay there, and the phone holds one per-device token for each gateway you pair. What you connect on the phone itself, such as YouTube or GitHub, is kept [encrypted on the phone](SECURITY.md#sign-ins-to-other-services). In standalone mode it holds the Open Design keys you paste, [each encrypted on the phone](SECURITY.md#standalone-mode). It starts in the dark palette, with System and Light in Settings, and sets its text in Instrument Sans with headings in Bricolage Grotesque; Settings can switch every word back to the code font, JetBrains Mono.

```mermaid
flowchart LR
    apk["OPD Studio (com.opdapk)<br/>Kotlin · Jetpack Compose"] -->|"HTTPS pinned, or loopback HTTP<br/>/v1 JSON + SSE, one bearer token"| gw["opdgw (gateway/, Python)<br/>Starlette · uvicorn · SQLite"]
    gw --> amr["AMR native media API<br/>image · video · audio · text"]
    gw --> od["Open Design daemon<br/>allowlisted proxy"]
    gw --> media["trndsttr-media + FFmpeg/Chromium<br/>probe → plan → render → verify"]
```

## What it does

| Area | In the app | Behind it |
| --- | --- | --- |
| **Studio** | Generate images, video and audio from AMR models with a form built from each model's published schema; each model shows its price and curated use-case highlights, with an output tag where it adds something (Speech, Music, Sound effects); confirm cost before every paid call; fill the form again from a finished job; compose a text cover on a generated background | AMR native `/api/v1/media/*`, local HTML templates rendered by headless Chromium |
| **Design** | Open Design projects (including clip a page into an existing project), live design runs with a streaming transcript, project media generation (`od.media` jobs), sandboxed previews, exports, design systems (including import), templates, skills, plugins, brands, clips; an Automations hub (routines create/pause/resume/delete and run history, automation templates with detail, proposals apply/reject); and Open Design service surfaces: privacy and custom instructions, Vela account status, media providers, Orbit, Integrations (connectors and MCP servers), Memory (list, tree and edit) and Marketplace (catalogues and plugin install) | `opdgw` proxy to the Open Design daemon (the explicit allowlist in `CONTRACT.md` — Appendix A and Amendments 17–18 — header stripping, response projections/scrubbing, preview capabilities) |
| **Pipeline** | Probe → plan → render → verify → loudness → metadata → upload or Android share, per platform profile, with the AI-disclosure gate | `trndsttr_media` library, FFmpeg/ffprobe, platform upload transports |
| **Library** | Assets and jobs: thumbnails, playback, provenance, uploads, history; publish a file to your accounts, commit it to GitHub, save it to Google Drive or bring one in from there | Gateway asset store with Range reads and provenance sidecars; [the phone itself](#publish-github-and-google-drive) for the last four |
| **Host gateway** | Pairing, devices, status, settings | `opdgw serve` / `opdgw pair` |

## Publish, GitHub and Google Drive

Open a file in Library and tap **Publish**, **Save to Google Drive** or **Save to GitHub**. The phone sends it straight to the service under your own sign-in, with or without a gateway. You connect a service the first time you need it, or in **Settings → Connections**.

| Service | How you sign in | What you need once |
| --- | --- | --- |
| Google Drive, YouTube | Google's page in the browser | An OAuth client of type "Desktop app" in your own Google Cloud project, with the Drive API and the YouTube Data API v3 turned on |
| X | X's page in the browser | An app of type "Native App" in the X developer console. X charges your developer account for every post |
| TikTok | TikTok's page in the browser | An app with Login Kit for Desktop and the Content Posting API |
| Mastodon | Your server's page in the browser | Nothing; the app registers itself at your server |
| Instagram, Facebook Page | An access token | A token from Meta's Graph API Explorer. With the App ID and secret beside it, it is exchanged for one that lasts longer |
| LinkedIn | An access token | A token from LinkedIn's token generator; it lasts 60 days |
| Vimeo | An access token | A personal access token with the scopes `public`, `private`, `upload` and `edit` |
| Bluesky | Handle and app password | An app password from Bluesky's settings |
| Telegram | Bot token and chat | A bot from @BotFather that may post in the chat or channel |
| Dailymotion | API key and secret | A private API key from Dailymotion Studio |
| PeerTube | Server, user name and password | An account on the server |
| GitHub | A code on GitHub's page, through GitHub's own `gh` | Nothing. A token works too |

The form in the app lists the exact steps and addresses for each registration. This project ships no client of its own: Google, X and TikTok review such apps and set limits per app, so you use yours. A Google client that stays in "Testing" signs you out after seven days; set its publishing status to "In production". TikTok shows videos of an app it has not audited to you alone, or keeps them as drafts, and a new Google project may be limited to private videos in the same way.

- Videos go to all twelve platforms, pictures to Mastodon and Telegram. For a picture on another platform, use **Share to another app**.
- One form goes to several platforms at once. Title, text and tags are checked against each platform's limits before anything is sent, and each platform reports its own result and link.
- A generated file asks for the AI step first. The app then sets the platform's own AI label where its interface has one (YouTube, TikTok, X, Instagram, Facebook and Dailymotion). For the others it asks you to say it in your text.
- **Save to GitHub** commits to a repository and branch you choose. If a different file is already there, it asks before it replaces it.
- With Google Drive the app can read your files, to list them and bring them in, and can change only files it made itself.
- Uploads go on behind a notification when you leave the app. If Android stops the app, look at the platform before you send again.

## Standalone: an Open Design key instead of a gateway

The app can call the [OpenDesign Cloud API](https://open-design.ai/cloud/dashboard) itself, with your own workspace key. No computer has to run.

1. In the app choose **Use an Open Design key** on the first screen, or **Settings → Accounts → Add an Open Design key**.
2. **Open the Cloud Console** opens your browser. Sign in there and create a key under **API keys**. The app never asks for your Open Design password.
3. Come back and tap **Paste the key**, then connect. The app checks the key with a free call and stores it encrypted; a refused key is not stored.

What you generate is charged to that Open Design account. Every paid call still shows its price and waits for your confirmation; a price the catalogue does not state for the whole request is shown as unavailable, never as zero.

| | Standalone | With a gateway |
| --- | --- | --- |
| Images, video, audio, reference images | yes, billed to your Open Design account | yes, through the host's AMR key, with a daily cap |
| Activity, Library, playback, provenance, download | yes, files live on this phone | yes, files live on the host |
| Share to another app, with the AI-disclosure step | yes, from Library | yes, from Library and Pipeline |
| Prompt suggestions, platform sizes, covers | no | yes |
| Chat that belongs to no project, at the top of Design | yes, billed to your Open Design account | yes, through the agent on the host |
| Design projects, runs, previews, exports | no: pair a gateway, or use Open Design on the web | yes |
| Publish to your accounts, GitHub, Google Drive | yes, from Library | yes, from Library |
| Pipeline, uploads by the host, paired devices | no | yes |

- Leave the app while it generates and the work goes on, behind a quiet notification. If Android stops the app, it picks up the unfinished generations at the next start; the result waits at Open Design.
- An image or a video can be cancelled only while it is still queued. Audio cannot be cancelled.
- 3D and world models, and `seed-audio-1.5`, are left out because the app has no form for them.
- This mode is built from the public API documentation and catalogue and tested against a pretend cloud. It has not been run against the real service with a real key yet.

### Several accounts

You can save any number of Open Design keys and paired gateways, and use one at a time. Accounts from an earlier version are kept; there is nothing to pair or paste again.

- **Switch** in **Settings → Accounts**, or by tapping the account name under the top bar. That line shows only when you have more than one account.
- **Rename** an account from its menu. Until then a key is called "Open Design key …" with its last four characters, and a gateway by its own name.
- **A running generation keeps its key.** You can switch while something generates; it finishes, and is charged, under the account it started with. A request is never sent again under another key.
- **Library shows the files of every key on this phone**, whichever key is in use. A file's or job's details name the account that made it. With a gateway in use, Library shows that gateway's files instead.
- **A key you already saved** is not saved twice; the app switches to it.
- **Remove** deletes the key or device token from this phone and nothing else. Your files stay, and the key keeps working elsewhere until you delete it in the Cloud Console. If you remove the account in use, the app moves to another one, or to the first screen when none is left.

### Try it without a key

On an emulator or a phone over USB:

```sh
python3 tools/mock-cloud.py --key pretend-key-1234
adb reverse tcp:8899 tcp:8899
./gradlew :app:installDebug -PopdCloudUrl=http://127.0.0.1:8899
```

Then paste `pretend-key-1234`. The property works in debug builds only and accepts loopback addresses only.

## Repository layout

```
app/                 :app — activity, adaptive shell, onboarding, pairing, settings, licences
core/model/          DTOs for every gateway route, cross-feature route objects
core/network/        GatewayApi/GatewayClient: pinned OkHttp, SSE, uploads with progress; cloud/ answers the same interface on the phone
core/data/           Saved accounts with Keystore-wrapped tokens and keys, connection state, SSE-fed job and asset cache
core/connect/        GitHub, Google Drive and the platforms, for both apps: sign-in, sealed storage, uploads, their screens
core/voice/          Voice typing for both apps: the microphone in the prompts, the languages and their downloads
core/designsystem/   Theme, tokens, shared components (schema form, cost and disclosure sheets)
feature/studio/      :feature:studio
feature/design/      :feature:design
feature/pipeline/    :feature:pipeline
feature/library/     :feature:library
coder/               :coder — OPD Code, the standalone app (needs no gateway)
gateway/             opdgw: the host service (Python, uv project) — see gateway/README.md
tools/               Pretend services for trying both apps without a key, the content sync for OPD Code, the builds of `gh` and of TinyASR
research/            Reconnaissance that the design is based on, with sanitized fixtures
docs/                ARCHITECTURE.md, the Open Design route inventory, the release checklist
CONTRACT.md          The gateway API, DTOs and rules both sides implement
SECURITY.md          How to report a vulnerability, and the threat model
CONTRIBUTING.md      Build and test commands, module boundaries, change rules
NOTICE               Third-party components and their licences
```

Features depend only on `:core:*`, never on each other. `docs/ARCHITECTURE.md` explains the module boundaries and conventions.

## OPD Code

**[Download the APK (0.6.9)](https://github.com/VeigaPunk/opendesignapk/raw/downloads/opd-code-0.6.9.apk)** · Android 10 or newer · [checksum and install steps](https://github.com/VeigaPunk/opendesignapk/tree/downloads)

The input bar starts as a plain chat that belongs to no project: ask anything, or pick **Website** or **Any code** to start from scratch. When you ask a chat to make something, it becomes a project by itself and keeps the conversation.

Describe something on your phone and watch a model write it: a website with a live preview, a Python or JavaScript program that runs on the phone, or a project in any other language to take to a computer. You get the real files and a way back to every earlier version. The app talks straight to the model provider with your own key. There is no gateway, no account and no server of ours in between.

**[Subscribe to Open Design here](https://go.open-design.ai/?utm_source=affiliate&utm_medium=creator&utm_campaign=affiliate_evergreen&utm_content=aff_043&ref=88c238593f8e430784a0777a6ea27868)** (affiliate link, I earn a commission). It is one of many providers, and the app works the same with any of them.

- **Keys.** omp pass, Vercel (AI Gateway and Token Pass), Open Design, Anthropic, OpenAI, Google Gemini, OpenRouter, xAI, DeepSeek, Mistral, Groq, Moonshot, Z.ai and its Coding Plan, OpenCode Go, MiniMax Token Plan, Together, Hugging Face, NVIDIA, Ollama on your network, and any server that speaks one of these formats. Copy a key and press Paste: the app recognises the provider, checks the key and saves it. A whole `.env` file works too.
- **Usage.** Every key shows what its provider reports: how full the five-hour, weekly or monthly allowance is and when it resets, or the credit left. Next to it stands what this phone counted per day and model. omp pass, Vercel, OpenRouter, DeepSeek, Moonshot, Mistral, Z.ai Coding Plan, OpenCode Go and MiniMax answer such a question; for the others the app shows the limits printed on the last answer, when there are any, and its own count.
- **Models.** The live list of every key, with context size, output limit, price and abilities where the provider publishes them. A name the list leaves out can be typed. On omp pass, Vercel, Open Design and OpenCode Go each model is asked in its own format, so Claude and GPT models keep their reasoning and caching.
- **Effort.** A chip next to the model sets how long it thinks: Low, High or Max, or those of the three that the model takes. It is there on every provider, for each model whose list or documentation names effort levels, and on your own server for the models the app knows. Automatic sends nothing and leaves the choice to the provider. The app remembers it per model.
- **GitHub.** Connect once with a code on GitHub's page; the app runs GitHub's own `gh` for it. Push a project to a new or existing repository, open a pull request with it, or bring a repository in as a project. While GitHub is connected the model can use `gh` too, for issues, pull requests, workflow runs and releases. It runs them without asking, unless you turn off **Always allow everything** in Settings: then it asks before every command that changes something. Commands that could show your sign-in or reach outside the project are refused.
- **Google Drive.** Save a project as a zip, take files from your Drive into a project, or let the model look something up there when you ask for it. With **Always allow everything** on, it does not ask first. It needs [an OAuth client of your own](#publish-github-and-google-drive).
- **Building.** The model works with ten tools: list, read, write, edit, delete, rename and search files, check a page in a hidden browser, run a program, and ask you. Web search and skills are two more, and GitHub and Google Drive add their own while they are connected. A model that cannot call tools writes whole files instead. Work goes on when you leave the app, and a request that stopped can be continued.
- **Threads.** Ask a project for several things at once and its chat starts a thread for each: a chat of its own that works at the same time as the others, on its own copy of the files and its own branch, so none writes over another. You can also start one yourself in the **Threads** tab, with its own model if you like. The tab groups them by what they need: ready for review, waiting on you, working, in a pull request, idle and resolved. **Review** shows every changed line; **Merge** puts the changes into the project, which one undo or an earlier version takes back. When both sides changed the same lines nothing is merged, and the thread can settle it first. A thread reports to the project's chat when it is done, and when that chat started it, the chat goes on from there. In a project that is on GitHub, a thread pushes to its own branch and can open a pull request.
- **Subagents.** Within one answer the model can hand parts of the work to up to eight helpers, four at a time. Each starts fresh with its own task, and only its result comes back, so a long search does not fill the chat. Those that edit work on copies, which are merged when they are done. What they used counts in the line under the answer and in Usage. **Threads and subagents** in Settings keeps the model from starting either.
- **Web search.** The model looks things up while it works, up to ten questions at the same time and as often as it needs, and can link its sources. With an omp pass in Keys it searches the way omp does: through Parallel, which every pass includes. Your own Parallel, Exa, Brave or Tavily key works too, and without any the app uses the free search of Parallel, then Exa's. Both free ones can also be picked. By default the next service answers when one cannot; you can also pick one, try it, or switch searching off under Web search in Settings. Every query goes to the service that answers it.
- **Skills.** A skill is a set of instructions for one kind of work, in the common `SKILL.md` format. Type `/` and its name at the start of a message to use it, or several of them, or pick one behind the **Skills** chip. The model also picks one by itself when what you ask for fits what the skill says it is for, in whatever words; each skill has a switch for that. Write, edit, rename and delete them under Settings > Skills, with further text files when the instructions need them. The **Store** there searches the public directory [skills.sh](https://skills.sh) by meaning, or reads a public GitHub repository whose link you paste, and shows all of a skill's text before you add it. The quickest way to add one you know is **New skill**: paste its link there, such as `github.com/owner/repo`, a link to a folder or file in it, a skills.sh page, or just `owner/repo`. When the repository holds several skills, a folder called `opdcode` marks the one made for this app, which then opens by itself. Your skills stay on the phone. A model that cannot call tools uses only those you call by name.
- **Voice typing.** Press the microphone in a prompt and speak: the text appears while you talk, and you can change it before you send it. It is turned into text on the phone by [TinyASR](https://github.com/dkaraush/tinyasr); the sound is neither stored nor sent, and it works without a connection. The first time you choose your languages, of about 30 MB each, downloaded from Hugging Face; some share a file. With two or more, the app finds out which one you speak. Hold the microphone down to change them, or open Voice typing in Settings. The prompts of OPD Studio have the same microphone.
- **Changing itself.** Ask in any chat for a change to OPD Code. The model edits the app's own source, GitHub compiles and tests it, the phone signs the result, and an Install button puts it over the running app with everything in it kept. It needs push access to this repository and the key that signs the app; [docs/OWN_CODE.md](docs/OWN_CODE.md) has the set-up, which also works for a fork.
- **Running.** Python 3 (with numpy, pandas, matplotlib and many other packages) and JavaScript (with npm packages that work in a browser) run in a closed sandbox on the phone, for you in the Run tab and for the model while it works. Python is a download of about 12 MB the first time. Other languages are written and exported, not run.
- **Design.** 29 design systems, 21 templates, from landing pages to slide decks, posters, motion titles and live 3D scenes, and 11 craft guides from [Open Design](https://github.com/nexu-io/open-design), chosen by licence. Templates and projects are shown as pictures of the page, and design systems as a small specimen of their colours. The ones named after a company are aesthetic inspiration, not official or affiliated.
- **Next steps.** After each answer the app offers a few requests in two words, such as "Refine the design" or "Perfect it on phones". A tap writes the request; you can change it before you send it.
- **Copying.** Every message, answer and list of steps has a copy button. The button at the top selects the whole chat, where you can untick parts before you copy, and the project menu copies all of it in one go.
- **Yours.** Pin, rename and duplicate projects, and look at a page full screen. Import a project as a zip; save or share it as a zip or one file at a time.

```sh
./gradlew :coder:assembleDebug
adb install -r coder/build/outputs/apk/debug/coder-debug.apk
```

`tools/mock-provider.py` is a pretend provider for trying the whole app without a key, and `tools/sync-open-design.py` regenerates the bundled content from an Open Design checkout; run `tools/template-covers.cjs` after it to take the template pictures again. How the app is built is in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md#opd-code-coder), what protects the keys in [SECURITY.md](SECURITY.md#opd-code).

## Requirements

**App build**
- JDK 21
- Android SDK with platform 36 and build-tools (`compileSdk`/`targetSdk` 36, `minSdk` 29)
- Gradle 9.9.4 through the wrapper; AGP 9.5.2, Kotlin 2.4.21, Compose BOM 2026.06.01
- For `gh` in the APK: Go 1.21 or newer and an Android NDK, for `tools/gh/build.sh`
- For voice typing in the APK: [rustup](https://rustup.rs) and an Android NDK, for `tools/tinyasr/build.sh`

**Gateway host**
- Python 3.11 or newer and [uv](https://docs.astral.sh/uv/)
- FFmpeg and ffprobe on `PATH`
- Chromium (for cover composition)
- A `trndsttr-media` checkout (`https://github.com/VeigaPunk/trndsttr-media`, not on PyPI yet), cloned next to this repository as `../trndsttr-media`. `gateway/pyproject.toml` sources it from there; an existing checkout elsewhere can be linked with `ln -s /path/to/trndsttr-media ../trndsttr-media`
- Optional: a local Open Design daemon
- Optional: `AMR_API_KEY` for generation and drafting

## Quick start

### 1. Start the gateway

```sh
git clone https://github.com/VeigaPunk/trndsttr-media.git ../trndsttr-media   # from the repository root, once
cd gateway
uv sync
export AMR_API_KEY=…                       # only for generation and drafting; never on a command line in the repo
uv run opdgw serve --od-url http://127.0.0.1:7456 # 127.0.0.1:8790, plain HTTP on loopback
```

`uv tool install .` additionally puts a global `opdgw` on `PATH`; `uv sync` alone is enough for development. `gateway/README.md` covers every flag, the environment variables, the security model and the data directory.

### 2. Build and install the app

```sh
printf 'sdk.dir=%s/Android/Sdk\n' "$HOME" > local.properties   # gitignored
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 3. Pair

Over USB (no TLS, nothing exposed to the network):

```sh
adb reverse tcp:8790 tcp:8790
opdgw pair --url http://127.0.0.1:8790     # prints an 8-digit code and a QR
```

Scan the QR, open the `opdapk://pair?…` link, paste that link into the address field, or type the address and code. Codes last 10 minutes and work once.

Over the LAN the gateway serves self-signed TLS and the app pins the certificate fingerprint carried in the QR:

```sh
opdgw serve --host 0.0.0.0
opdgw pair --url https://192.0.2.10:8790
```

## Building and testing

```sh
tools/gh/build.sh                          # GitHub's command line tool, from its published source; once
tools/tinyasr/build.sh                     # the speech recognition, from its published source; once
./gradlew :app:assembleDebug :app:assembleRelease :coder:assembleDebug :coder:assembleRelease testDebugUnitTest lintDebug
```

`tools/gh/build.sh` builds one fixed version of [GitHub CLI](https://github.com/cli/cli) and checks the source against a checksum. Add `x86_64` to its arguments to have `gh` in a debug build on an emulator. A debug build without it works, and signs in to GitHub with a token. A release build stops without it, unless you pass `-Popd.gh=off`.

`tools/tinyasr/build.sh` does the same for voice typing, from one fixed commit of TinyASR, and also takes `x86_64`. A debug build without it has no microphone in the prompts. A release build stops without it, unless you pass `-Popd.voice=off`. `tools/tinyasr/packs.py` writes the list of languages.

`assembleRelease` runs R8 code shrinking and produces `app-release-unsigned.apk` unless a `keystore.properties` exists at the repository root:

```properties
storeFile=/absolute/path/to/release.jks
storePassword=…
keyAlias=…
keyPassword=…
```

`keystore.properties`, `*.jks` and `*.apk` are gitignored.

A debug-signed and a release-signed build cannot replace each other: `adb install -r` fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. Run `adb uninstall com.opdapk` first; the device then has to pair again, because the token is sealed by a key that is removed with the app.

Gateway:

```sh
cd gateway
uv sync
uv run pytest -q            # offline suite
uv run ruff check .
uv run opdgw serve --port 18791 --data-dir "$HOME/.local/state/opdgw-smoke" --od-url http://127.0.0.1:7476 &   # smoke.py refuses any other daemon port
uv run python scripts/smoke.py --base-url http://127.0.0.1:18791 --data-dir "$HOME/.local/state/opdgw-smoke"
```

## How it is put together

### Gateway contract

`CONTRACT.md` is the authority for every route, DTO and rule. In short: base path `/v1`, JSON with camelCase fields, UTC timestamps, a bearer token on everything except `GET /v1/health`, `POST /v1/pair` and the scoped preview files under `GET /v1/od/preview/<scope>/<path>` (the capability in the URL is the authorization). Long work answers `202` with a job; progress, results and new assets arrive over `GET /v1/events` (SSE). Errors are `{"error": {"code", "message", "retryable", "detail"?}}`.

### Generation

`GET /v1/amr/models?kind=image|video|audio|text` merges both AMR catalogues, the published request schema and the local role list, so the app renders a form per model instead of a fixed set of fields. Fields the gateway cannot forward are refused with `detail.unsupported` rather than dropped.

Every paid submission needs `confirm: true` (otherwise `409 confirmation_required` with the estimate and nothing is sent) and counts against a daily cap (`429 budget_exceeded`). Estimates are `{kind: fixed|range|unknown, currency, min?, max?, unit?, basis}`; an unknown price is shown as unknown, never as zero.

Each generated asset is stored with a provenance sidecar: model, request, provider task id, output SHA-256, dimensions or duration, and `synthetic: true`.

### Open Design

The daemon answers `403` to foreign origins, so the app never calls it directly. The gateway proxies an allowlist of routes, strips `Authorization`, `Cookie` and `Origin`, adds `Content-Security-Policy: sandbox allow-scripts; connect-src http: https:`, `X-Content-Type-Options: nosniff` and `Cache-Control: no-store`, scrubs host paths and session secrets from JSON and event streams, and refuses unknown paths with `404`.

Previews use short-lived capabilities (32 random bytes, project-bound, 30 minutes, 256 live at most) so a sandboxed WebView can load a project without sending a bearer.

A headless daemon exports `html`, `zip` and an existing `mp4`; `pdf`, `pptx` and `image` need the desktop renderer and answer `not_configured` with the detected renderer.

### Disclosure

An asset is synthetic when it came from a generative model, was composed from one, or was rendered from one. Uploading or sharing a synthetic asset requires an explicit acknowledgement of the platform's AI-generated step, in the app and again at the gateway. The gateway records the acknowledgement; it never sets a platform field on your behalf and never reports an upload as published. **Publish** in Library follows the same rule on the phone: it sends nothing before the acknowledgement, and then does set the platform's AI label where the platform's interface has one. A commit to GitHub carries "Made with AI" in its message.

### Security

- Loopback bind by default; a LAN bind is an explicit choice and comes with TLS.
- One token per device: 32 random bytes, stored only as a SHA-256 hash, compared in constant time.
- The app pins the gateway's leaf certificate from the pairing QR, never follows redirects, and allows cleartext only to loopback.
- Every device token and Open Design key is AES-GCM sealed on its own by an Android Keystore key. The sign-ins to other services are sealed the same way, under a key of their own, and each goes to its own service only.
- Bodies, uploads and streams are size-capped; asset and preview paths are traversal-proofed.

Please report a vulnerability privately, not in a public issue: see [`SECURITY.md`](SECURITY.md) for the process and the threat model.

## Verified on the reference host

Checked against a live gateway (Python 3.13, `uv`), a local Open Design daemon 0.27.4, real AMR
account calls, and Android 16: a rooted `andypip` guest at 540×960 and an API 36 emulator at
1080×2400. Every row is backed by a test, a log or a screenshot from the pass.

| What | Result |
| --- | --- |
| Gateway suite | 378 tests pass (2026-12-17, offline suite at commit `7fa5bea`, 106.46 s); `ruff check` clean; `uv sync --frozen --offline` succeeds; the same suite passes from a clean clone with a sibling `trndsttr-media` checkout |
| Gateway live harness (`gateway/scripts/e2e.py`) | Free strict run (`--require-od`, 2026-12-13, 216 collected) 206 pass / 10 skip / 0 fail — the skips are 7 `--paid` tests, 1 `--od-media` test and 2 AMR-catalogue tests that need `AMR_API_KEY`; paid run (2026-12-12, 215 collected) 214 pass / 1 skip / 0 fail; every gateway route called for real; the 94-route Open Design allowlist is pinned by a test and the new routes were exercised against a live daemon 0.27.4. Cloud media submission is gated behind `--od-media` (with `--paid`), `--require-od` turns every missing Open Design prerequisite into a failure, and the SSE scrubbing test also runs offline against a recorded upstream |
| AMR video through the gateway | Paid `magi-2` 4 s 1080p succeeded — 1920×1080 H.264, 4.24 s, SHA-256 and provenance verified; a later submission failed on the provider side and is recorded as such |
| AMR image and audio refusal | `nano-banana-2-lite` and `seedream-5.0-flash` refused with the provider's `insufficient_balance` and required credits, now reported as `quota_exceeded` with the provider's own message |
| Open Design run, export, proxy | A design run streamed to its `end` event and resumed by `Last-Event-ID`; `html` and `zip` exports delivered; `pdf`/`pptx`/`image` refused as desktop-only; every allowlisted route exercised with header stripping, sandbox CSP and host-path/secret scrubbing verified on live JSON and SSE |
| Open Design project media | 409 without confirmation, 202 with it, job progress over SSE, the daemon's failure verdict with `nextStep`, and a labelled placeholder import (`origin: od-media`, `synthetic: true`, `placeholder: true`) against a stub daemon |
| Gateway TLS | The pairing fingerprint equals the served leaf, plain HTTP on that listener is refused, the certificate survives a restart |
| Preview sandbox | A capability page in Chrome runs its inline script, is refused a `ws://` or `wss://` handshake by `connect-src`, is allowed an `http(s)` fetch, and arrives with `no-store`, `nosniff`, `no-referrer`, no cookie and no CORS grant |
| App build and tests | Debug and release builds, 567 unit tests across 67 test classes (0 failures, including `LicensesTest` 10, `NoticeTest` 2 and 44 in `:core:network`), lint across all modules; the release APK carries the checker-qual MIT text, the jakarta.inject notice, the OFL-1.1 font licence and the eight bundled JetBrains Mono Nerd Font Mono NL weights |
| Wrapped release APK (2026-12-17, v0.1.4) | One universal release-signed APK (`opd-studio-0.1.4-release.apk`, 8,607,364 B, SHA-256 `9f279fb82f3fa00ca6a857379cd8e83f04b4be741a8b9594121da1d8dca6e62f`, R8, v3 signature, `versionName 0.1.4` / `versionCode 5`, minSdk 29 / target 36, four ABIs) built from `7fa5bea`, which merges the 0.1.4 feature work and the raw-response main-thread fix. Adds the project files workspace (list, open/edit/save, new/rename/delete, HTML versions view/restore, upload, tabs, project-events refresh hook), conversations create/rename/delete and message history/edit, run feedback/steer/notices, critique interrupt and offline `.fig` Figma import, backed by 21 new Open Design workspace proxy routes (allowlist 94→115); also carries the resource optimizations (locale filters, resource excludes, removed unused `androidx.webkit`/redundant AndroidX declarations, deterministic JetBrains Mono subsets) and gateway optimizations. 8,623,748 B / `ea4cf2be…` was the `f69e9a2` build; the on-device pass found that reading raw response bodies on the main thread broke file open and message history, fixed in `7fa5bea` (`withContext(Dispatchers.IO)` in `OdWorkspace.rawCall`), and the APK was rebuilt and re-verified on device: pairing, README open/edit/save, Versions view + Restore of Version 1, conversation create/rename/delete, Messages view + message edit/save, and Run feedback reaching its sent state. 567 unit tests pass (0 failures); zipalign, apksigner v3 and aapt2 badging verified; the device run's project-event live refresh did not update the open Files list within 8 s even after the stream settled, and active-run steering/critique, upload/Figma pickers, new/rename/delete files, Run notices, Settings/Catalogues/Memory navigation and font-scale-2.0 layout were timeboxed out; see `evidence/VERIFICATION.md`. |
| Wrapped release APK (2026-12-17, v0.1.3) | One universal release-signed APK (`opd-studio-0.1.3-release.apk`, 19,972,196 B, SHA-256 `75c24d2b7e5d55b5d070c8801ee26bfe2fa32d352fc2bf05b4972dcd4a102539`, R8, v3 signature, `versionName 0.1.3` / `versionCode 4`, minSdk 29 / target 36) built from `main` at tag `v0.1.3`. Adds the Memory tree view, Automation template detail, Project→Clip flow and six Open Design workspace proxy routes (allowlist 88→94), plus AMR draft model fallback. 525 unit tests pass (0 failures); zipalign, apksigner v3 and aapt2 badging verified. The earlier 0.1.2 APK on the rooted Android 16 `andypip` guest carried the launcher/splash artwork adapted from the official Open Design app icon/logo mark (`nexu-io/open-design` at `5898d2fe6`, Apache-2.0; see `docs/ICON.md`), dark default, bundled JetBrains Mono Nerd Font Mono NL (eight weights, OFL-1.1), Studio model card output tags/use-cases, and the 21/21 AMR model sweep (5 succeeded, 16 provider HTTP 402), plus Automations, Open Design service, Integrations, Memory, Marketplace, design-system import, routine CRUD and proposal reject surfaces |
| App on the Android 16 guest | Pairing by deep link, manual entry, expired code and a wrong TLS fingerprint; Studio catalogue and schema forms; one real paid `magi-2` video; the full Pipeline over a generated clip (probe, plan, render, verify, loudness, draft, metadata trim, dry runs for Vimeo, YouTube, TikTok and X) and a deliberately failing render reporting `error.detail.checks` |
| Disclosure gate on device | A synthetic asset's dry run and upload open the acknowledgement sheet with Acknowledge disabled and send nothing until ticked; sharing the asset opens the same sheet and leaves the chooser closed until acknowledged |
| Shell and offline behaviour | Offline banner with Reconnect and the cached list; reconnect refetches by itself; revoking this phone shows the unauthorized banner and re-pairs through onboarding; process death keeps the pairing; a rotated screen does not replay an intent; the Activity sheet follows a job started while it is open without closing or jumping |
| Share targets | A shared URL opens the Design clip screen prefilled; shared images and videos are uploaded into Library; a warm share used to be dropped and is fixed |
| Release build | The signed release APK installs, pairs, renders Studio's catalogue, holds a synthetic upload behind the acknowledgement sheet and receives live job events over SSE (R8 keeps serialization and the client wiring) |
| Design surfaces | Projects, files, conversations, runs, previews, exports, design systems, skills, plugins, templates, brands, live artifacts and the media screen, including the per-surface catalogue fallback and a placeholder generation saved to Library |
| Display modes | Font scale 2.0, light and dark, portrait and landscape across Studio, Design (including its media screen), Pipeline, Library and Settings; the navigation, segmented choices, app bars and project rows were rebuilt so no label breaks or clips, and everything returns to its 1.0 shape |

Not verified here: uploading to any platform (only dry runs were executed), the Android share
handlers of YouTube, X and Vimeo on a signed-in device, Open Design's desktop renderer, and a
successful Open Design Cloud render (the account has no credits and no image entitlement).

## Known limits

- Video, image and audio generation are paid; the account's tier decides which models answer. The gateway stops at the first refusal instead of falling back to another model, and keeps what the provider said: `error.code` is `quota_exceeded` for a payment refusal and `job_failed` otherwise, and `error.detail` carries `providerCode`, `providerMessage` and `requiredCredits` when the provider states an amount. An empty media wallet therefore reads `quota_exceeded` with `detail.providerCode: "insufficient_balance"` and the credits it wanted, not a bare "job failed". Text models and the paid cap are independent of that balance.
- The Open Design Cloud (Vela) models need a funded workspace wallet and an entitled image tier: an empty wallet answers HTTP `402` `quota_exceeded` carrying the daemon's own `insufficient_balance` message, and a model the account may not use surfaces `tier_request_kind_not_entitled`.
- Uploads through the gateway are dry-run by default. Vimeo has a native upload client there; the other platforms go through a browser surface or the Android share sheet. Pornhub has no upload API.
- **Publish** on the phone, GitHub and Google Drive are built from each service's public documentation and tested against a pretend server. No upload has been made to a real account yet. Spotify and Threads are left out: the first has no upload interface, and the second needs the file on a public web address.
- The iPhone apps have no `gh`, because iOS lets no app start another program; GitHub is connected with a token there.
- Open Design's `pdf`, `pptx` and `image` exports need its desktop runtime.
- With a gateway, a job can be cancelled in the app, which stops waiting for it; the gateway does not cancel the provider task.
- Brand, font and template licences for anything taken from the Open Design catalogues are not reviewed by this project.
- The gateway builds against a `trndsttr-media` checkout and is not installable from this repository alone; `trndsttr-media` is not on PyPI, and the checkout must contain the modules the gateway imports (`generate.py`, `compose.py`, `clients/amr.py`, `clients/vimeo.py`, `clients/webbridge.py`, `upload.py`) and `DEFAULT_TOKEN_ENV` in `upload.py` — the published `trndsttr-media` `main` is older than that, so CI says so explicitly rather than failing on an import.
- This repository ships no provider credentials. The gateway reads `AMR_API_KEY` and the other upstream tokens from its own environment; anyone running a gateway brings their own.
- Without a gateway, the first-run screen and every Design screen offer **Use Open Design on the web**: it opens Open Design's hosted web app (`https://open-design.ai/`) in a browser tab, where you sign in with your own Open Design account. That sign-in stays in the browser. The standalone key makes media only; the native Design screens still need a paired gateway.
- The Open Design service is exposed as native screens over the allowlisted gateway proxy, not as a WebView wrapper around the desktop web app. Host-side operations the web app performs through privileged local routes stay on the host: connector and MCP OAuth/configuration, Vela sign-in, plugin marketplace edits, OD Library (hidden in the web build), team/workspace and collaboration/comment flows, and git/agent publishing commands. Routine resources are Personal-only because the gateway does not forward workspace identity headers.
- The v0.1.4 on-device pass on the isolated `andypip` guest was timeboxed after the raw-response fix rebuild: pairing, opening/editing/saving a project file, Versions view and Version 1 restore, conversation create/rename/delete, Messages view and message edit/save, and Run feedback reaching its sent state were confirmed on the release APK; the open Files list did not refresh from a project event within 8 s even after the SSE stream was given 2.5 s to settle, and active-run steering/critique interrupt, Run notices, file new/rename/delete, upload and Figma pickers, Settings/Catalogues/Memory navigation and font-scale-2.0 layout were recorded as SKIP rather than re-run. The affected routes remain covered by JVM/gateway tests; see `evidence/VERIFICATION.md`.

## Licences

The app's **Settings → Licences** screen lists every bundled component family with its licence and project page. The app ships Apache-2.0 AndroidX, Compose, Media3, Coil, OkHttp, kotlinx and ZXing components, with these exceptions: the Checker Framework qualifiers are MIT, the Protocol Buffers runtime shaded into AndroidX DataStore is BSD-3-Clause, and the bundled fonts (JetBrains Mono Nerd Font Mono NL, Bricolage Grotesque and Instrument Sans) are OFL-1.1. Both apps also carry GitHub CLI, built from its published source (MIT), with the Go libraries in it; the app shows all their licence texts from `assets/gh-licences.txt`. One asset travels with it from a dependency — the Public Suffix List from OkHttp; both builds also carry Media3 UI's Roboto numerals, which the release build stores under an optimized resource name.

The gateway is a separate program and resolves Starlette, uvicorn, httpx, cryptography, segno and python-multipart with their transitive dependencies (BSD, MIT and Apache-2.0, plus `certifi` under MPL-2.0 and `cffi` under MIT-0), and the separate `trndsttr-media` checkout (MIT), which is not vendored. `NOTICE` lists every component, the gateway packages and the full licence texts. Open Design is Apache-2.0 and runs as a separate daemon; nothing from it is bundled in the APK. Generated media and third-party design assets carry their own terms.

There is no `LICENSE` file: the owner has not chosen one, so the first-party code is all rights reserved for now. `NOTICE` is not a licence.
