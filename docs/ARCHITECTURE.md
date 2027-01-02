# Architecture

This repository builds two Android apps. OPD Studio (`:app`) is described first; OPD Code (`:coder`), which
shares only `:core:designsystem`, `:core:connect` and `:core:voice` with it, has [its own section](#opd-code-coder) at the end.

OPD Studio is one Android app over a host-side gateway. With a gateway the app never holds a provider
secret: it holds one per-device bearer token for `opdgw`, and every AMR call, Open Design call and
step of the Pipeline happens on the host. What the person connects on the phone itself, to publish from Library or to
use GitHub and Google Drive, is [apart from that](#connections-to-other-services). [Standalone mode](#standalone-mode) replaces the gateway for image,
video and audio generation only, and then the phone holds the person's Open Design key.

```
:app ──► :feature:{studio,design,pipeline,library} ──► :core:{designsystem,data,network,model}
                                                            :core:data ──► :core:network ──► :core:model
                                                                     └──► :core:connect ──► :core:designsystem
```

Features never depend on each other. Everything they share travels through `:core:model` (DTOs and
route objects) and `:core:data` (state). `:core:designsystem`, `:core:network` and `:core:data`
depend on `:core:model`. `:core:data` also depends on `:core:network` and `:core:connect`, and `:core:connect` on
`:core:designsystem` for its screens.

## Modules

| Module | Contains | Depends on |
| --- | --- | --- |
| `:core:model` | `@Serializable` DTOs named after the JSON (`Job`, `Asset`, `Platform`, `AmrModel`, AMR/compose/media request bodies, `ErrorBody`), JsonObject-backed Open Design wrappers (`OdProject`, `OdRun`, `OdDesignSystem`, `OdCatalog`), `GatewayEvent`, cross-feature route objects (`StudioRoute`, `DesignRoute`, `PipelineRoute`, `LibraryRoute`), and `OpdJson` | kotlinx-serialization only |
| `:core:network` | `GatewayApi` (typed calls: one function per concrete route, generic helpers for the Open Design proxy), `GatewayClient` (pinned OkHttp, SSE with backoff), `GatewayException`, `UploadSource`; package `cloud`: `CloudGateway`, the same interface answered on the phone | `:core:model`, OkHttp |
| `:core:data` | `PairingStore` (the saved connections in DataStore, each with its own Android Keystore-wrapped token or key), `GatewayRepository` (which connection is in use, and its state machine), `JobsRepository` (SSE-fed job/asset cache), `ChatDesk` (the chats outside any project: with a key the phone asks Open Design Cloud itself, with a gateway each question is a run without a `projectId` in the daemon's chat mode, which the daemon does not keep), `SettingsRepository`, `AppGraph` + `LocalAppGraph` | `:core:network`, DataStore, Compose runtime |
| `:core:designsystem` | Default-dark brand theme (dark/light/system modes, dynamic color option), typography (Instrument Sans for text, Bricolage Grotesque for headings, JetBrains Mono for code, or for everything with `mono`), one hue per kind of media (`KindHues`), spacing, shapes, and the shared components (`JobProgressCard`, `AssetThumbnail`, `ErrorState`, `EmptyState`, `SchemaForm`, `ConfirmCostSheet`, `DisclosureAckSheet`, `NeedsGatewayState`, skeletons) | `:core:model`, Compose, Coil |
| `:core:connect` | Sign-ins to other services and what the apps do with them: GitHub, Google Drive and twelve platforms; see [Connections to other services](#connections-to-other-services) | `:core:designsystem`, OkHttp, kotlinx-serialization |
| `:core:voice` | Voice typing in the prompts of both apps; see [Voice typing](#voice-typing) | `:core:designsystem`, OkHttp, kotlinx-serialization |
| `:feature:studio` | AMR image, video and audio generation, schema-driven parameters, references, cost confirmation, cover composition | `:core:*` |
| `:feature:design` | Open Design projects, runs, project media generation (`od.media` jobs over the daemon's media routes), sandboxed previews, exports, design systems (with import) / skills / plugins / templates / brands, clip, the Automations hub (routines, templates, proposals), and the Open Design service screens (service settings, integrations, memory, marketplace) | `:core:*` |
| `:feature:pipeline` | Platform picker, probe → plan → render → verify → loudness → metadata → upload/share with the disclosure gate; a real upload needs a passing verify of the file being sent | `:core:*` |
| `:feature:library` | Asset grid, filters, detail (zoom, Media3 player), provenance, jobs, push/send/reference actions, and the pages that publish a file, commit it to GitHub, save it to Drive or bring one in | `:core:*` |
| `:app` | `MainActivity`, the shell frame (`NavigationSuiteScaffold`, connection and account line, activity sheet, the frame's snackbar), start gate and transitions, onboarding and pairing (QR camera or manual entry, deep link `opdapk://pair`), saved accounts (package `accounts`), settings and paired devices, licences, share targets | all of the above |

## App shell

`:app` owns the frame and the navigation spine; it composes each feature through
`NavGraphBuilder.<feature>Graph(nav)` alone. Design also leaves `previewDestinations`,
`catalogDestinations` and `brandRoutineClipDestinations` public, though `designGraph` already
registers them.

- **Frame.** `OpdShell` hosts Studio, Design, Pipeline and Library in one
  `NavigationSuiteScaffold` under a single top bar. `CONNECTING` draws a thin progress line;
  `OFFLINE`, `UNAUTHORIZED` and `UNPAIRED` draw a banner with exactly one action — `Reconnect`, or
  `Pair` for the two states that need a new code (`New key` for a refused Open Design key). With more than
  one saved account a line names the one in use and opens the switcher; with one it is not there. The shell owns the frame's `SnackbarHost`,
  including on the full-screen destinations; Design and Library keep a local host of their own
  inside their own scaffolds.
- **Activity.** A top-bar action with a badge counting queued and running jobs opens a sheet of
  running and recent jobs from every area (active first, then newest; at most 25). Cancelling is
  offered only while a job is queued or running, and goes through a confirmation that says the
  gateway stops its work and its status checks while the provider may still finish the job and
  charge for it.
- **Transitions and start.** `AppTransitions` fades between the four areas and slides settings,
  licences, devices and pairing in from the right; Back reverses the slide, and no transition is a
  size transform. `StartRoute` keeps a quiet `OPD Studio` gate until the stored pairing has been
  read. A launch request that opens a screen sets a hold, so the gate does not navigate over it.
- **Launch requests and Back.** `MainActivity` reads its launch intent once and saves that fact in
  the instance state, so a configuration change does not replay the attached VIEW/SEND intent;
  `onNewIntent` replaces the pending request instead of queueing it, and the navigation graph
  clears a request before it acts. Every in-app Back goes through `dropUnlessResumed`, so a tap
  cannot pop a destination while the screen is paused. Routes are `StartRoute`, `OnboardingRoute`,
  `PairingRoute(url, code, fingerprint, scan, fromLink)`, `CloudKeyRoute(replacing)`, `SettingsAppRoute`, `DevicesRoute` and
  `LicensesRoute`.
- **Pairing.** `PairingScreen` offers the QR camera path and an always-present manual form. The
  exchange runs in a `PairingViewModel`, so a rotation mid-pairing keeps the button state and the
  reply still lands. A missing camera or a camera that cannot be bound stops the scanner and shows
  a plain notice over the form; a denied camera permission shows an explanation with
  `Allow camera` (or `Open app settings` once Android has stopped asking) and
  `Type the details instead`. Pasting the whole link into the address field fills the form. An `opdapk://pair` link missing its URL or code
  opens the form with an explanation, never as an empty form. `QrDecoder` is pure JVM code with no
  Android types, so the frame-to-text path is unit-testable.
- **Settings and devices.** `SettingsScreen` shows the gateway address and certificate state, the
  live AMR / Open Design / media-tool / paid-allowance details from `/v1/status` and reconnect, the saved
  accounts (switch, rename, remove, add a key, pair a gateway), an Open Design section linking to the service settings, integrations, memory and
  marketplace screens, theme (Dark is the default; System and Light are optional), dynamic colour,
  the paid-call confirmation default, version and licences. `DevicesScreen` lists `/v1/devices`, marks this phone, and revokes
  a device behind a confirmation; revoking this phone also removes that gateway locally and moves
  to the next saved account, or to onboarding when none is left. `SettingsViewModel` keeps the device list across rotation.
- **Licences.** `LicensesScreen` groups the entries into Kotlin, Compose, AndroidX, Media,
  Networking, and Google and other. The list is checked against the artifact list `:app` resolves
  rather than the declared dependencies. All entries are Apache-2.0 except the Checker Framework
  qualifiers (MIT), the Protocol Buffers runtime shaded into DataStore's preferences artifact
  (BSD-3-Clause), and the three bundled font families (OFL-1.1); those
  notices are carried in the app. Project links go through `openWebLink`.
- **Shared helpers.** `Snackbar.kt` holds the one `showMessage` path: whitespace is collapsed, the
  text is capped at 160 characters, and an action is offered only when a handler exists.
  `ExternalLinks.kt` holds `openWebLink`: only an `http`/`https` URI with a host and no embedded
  credentials is opened, in a Custom Tab whose intent carries `CATEGORY_BROWSABLE` and pins no
  browser; anything else is refused. It is the only Custom Tab path: Design (`externalWebLink`)
  and Pipeline (`safeExternalUrl`) validate their links to the same rule and open them with a
  plain `ACTION_VIEW` intent. `Timestamps.kt` holds `readableTimestamp`, which turns a gateway UTC
  ISO-8601 timestamp into the device's local date and time (or a fallback, never a raw server
  string).
- **Share targets.** A shared `text/plain` URL opens the clip screen with the address and title
  filled in; nothing reaches the gateway or the daemon until the reader confirms the clip, which
  then opens the resulting project; a failed clip is reported inline on the clip screen. Shared
  `image/*` / `video/*` media is uploaded into the library, at most 10 items from one intent, and
  its result goes to the shell snackbar, counting an unreadable or refused item instead of
  crashing. Neither sends anything while the app has no gateway API; the snackbar says so and
  pairing opens.

## Saved connections

`PairingStore` holds a list of `SavedConnection`s, Open Design keys and gateways alike, and the id of the one in
use. `GatewayRepository` turns that into the single `ConnectionSnapshot` and `api` the rest of the app has always
seen, so a feature does not know how many there are.

- **Stored layout.** The `gateway` preferences file has two keys: `connections`, a JSON list with one row each
  (random id, name, mode, address, pin, device and gateway labels, `sealed`, and for a key its last four
  characters and fingerprint), and `active_connection`. `SingleSlotMigration` turns the eight flat keys of 0.1.x
  into the first row. It copies the sealed secret unopened; a migrated key gets its characters and fingerprint
  when it is first opened.
- **The same account is one row.** A key is recognised by `keyFingerprint` (eight hex digits of its SHA-256), a
  gateway by host and port. Saving it again updates the row and keeps its name.
- **One client per connection.** Each client asks for its secret by connection id. `GatewayRepository` keeps the
  opened secret of the connection in use only. Changes to the store and to what is in use happen together under
  one mutex, and an epoch drops answers that belong to the connection before.
- **A secret that cannot be opened** removes its own row only, and `notices` tells the shell to say so.
- **Work under other keys.** `Job.account` and `Asset.account` hold the fingerprint of the key that made them
  (never set by a gateway). `CloudWork`, implemented by `CloudStore`, counts unfinished jobs per fingerprint.
  While a key that is not in use has any, the repository keeps its client listening, which resumes and polls
  them; `ownWork` counts them for `GenerationService`. A job is worked by one client at a time. Jobs whose key
  is no longer saved fall to the key in use, which may ask after them but never submits them.
- **Lists follow the source.** `JobsRepository` empties its lists when the gateway changes, or between a gateway
  and the phone's own store, and ignores late answers from before. Two keys share the phone's store, so
  switching between them keeps the lists. `LocalAccountNames` gives screens the name for a fingerprint.
- **Navigation.** `accountChanged()` leaves Studio and Library where they are, with a half-written prompt, and
  starts Design and Pipeline over, since those show one gateway's projects.

## Standalone mode

`Pairing.mode` says who answers: `GATEWAY` or `CLOUD`. `GatewayRepository.connectCloud(key)` tries the key
with a free call, saves it beside the other connections and swaps the client; everything above keeps talking to `GatewayApi`.
`ConnectionSnapshot.isCloud` is the one flag a view model branches on, and `LocalStandaloneMode` (non-null
only in this mode) the one a composable reads for its wording and for the two ways forward.

`CloudGateway` (`:core:network`, package `cloud`) reproduces on the phone what the gateway does for media:

| Part | Does |
| --- | --- |
| `CloudCatalogue`, `CloudPricing` | Merge the entitled list with the public catalogue's schemas and prices into `AmrModel`. A price that depends on something unknown stays `unknown` |
| `CloudRequests` | Checks a request against the model's schema and builds the body, before anything is sent |
| `CloudJobRunner` | Uploads references, submits, polls with backoff, downloads, hashes, records provenance, cancels |
| `CloudHttp` | The only class that sees the key: one host, no redirects, errors as `GatewayException` |
| `CloudStore`, `LocalAssets` | Jobs and assets as two JSON lists and one file each, written atomically; served to Coil and Media3 by a client that has no network, with `Range` support |
| `GatewayOnlyRoutes` | Every other route: `GatewayException.needsGateway()`, code `needs_gateway` |

Decisions worth knowing before changing something:

- **A paid request is saved before it is sent**, with its `Idempotency-Key`. An answer that got lost is
  asked for again with the same body and key for up to 15 minutes, also after a restart. It waits
  for its own key, whatever is in use. After that time, or once its key was removed, the job fails and says to check the usage instead of risking a second charge.
- **Being offline never fails a job that was accepted.** The task runs at the provider; the phone waits for
  the network and asks again. It gives up after three hours if the provider still says "not finished".
- **`GenerationService`** (`:app`, foreground type `dataSync`) runs while such a job is active, so Android
  does not cut the connection when another app is open. The app does not ask for the notification
  permission; without it Android 13 and later show the service in the task manager only. The work itself
  lives in `CloudJobRunner` and resumes at the next start if the process ends.
- **Events are local.** `events()` emits what `CloudStore` changes, so `JobsRepository` is the same in both
  modes.
- **Areas that need a gateway say so** with `NeedsGatewayState` instead of an empty list, and offer pairing
  and Open Design on the web.
- A debug build made with `-PopdCloudUrl=http://127.0.0.1:8899` talks to `tools/mock-cloud.py`.
  `CloudEndpoints.loopback` refuses any other host, and a release build has the constant `""`.
  `MockCloudScriptTest` runs the client against that script.

## Connections to other services

`:core:connect` is shared by both apps. The root package is plain Kotlin and tested on the JVM against a scripted server;
`android` holds what needs a `Context`, `ui` the Compose screens.

| Part | Does |
| --- | --- |
| `Service`, `Registration` | Every service with what its sign-in asks for; the app registrations some of them want first, with their steps |
| `Connections` | Signs in and out, and hands out an account whose token still works: `fresh` renews it first, one renewal at a time |
| `OAuth`, `Loopback`, `SignInPage` | The browser sign-in with PKCE, and the port on `127.0.0.1` it comes back to |
| `SignInDesk` | One sign-in at a time for the whole app, so that it survives a rotation and the trip to the browser |
| `Vault` | All sign-ins in one sealed file, written atomically |
| `ServiceHttp` (`Caller`) | The only way out: no redirects with a token, answers capped, errors as `ServiceException` in plain words, secrets cleaned from them |
| `GitHub` | Commits files through the git data API, so no git is needed: only what changed is sent, on top of the branch as it is now |
| `Drive` | Lists, fetches and uploads in pieces that can be resumed |
| `Gh`, `GhCli`, `GhRules` | GitHub's own tool as a program: the device sign-in, its renewal, and the commands a model may run |
| `publish` | One `Channel` per platform behind `Publisher`; `Limits` are checked before anything is sent |
| `Transfers`, `TransferService` | Work that outlives a screen, with its progress, behind a `dataSync` foreground service |

Decisions worth knowing before changing something:

- **No client IDs in the repository.** Google, X and TikTok give each app its own review state, quota and bill, and TikTok
  forbids publishing its secret. The person registers an app once. A build of your own can carry Google's and X's:
  `google.id`, `google.secret` and `x.id` in `connect.properties` at the root, which git ignores.
- **GitHub needs no registration**, because the device sign-in is the one of `gh`. That is why the tool travels in the APK as
  `libgh.so`: the native library folder is the only place Android lets an app start a program from.
- **An upload is never repeated blindly.** `Publisher` saves how far each one got under the content of the post. A retry goes on
  from there, and a request whose answer was lost ends with the advice to look at the platform.
- **The AI step comes first.** A file a model made cannot be published or committed before the acknowledgement
  (`AssetCourier`), and the label goes into the request where the platform has a field for it.

## Voice typing

`:core:voice` puts a microphone into the prompts of both apps. A screen only adds `VoiceButton(text, onText)` to its field;
the app provides one `Voice` through `LocalVoice`, and without one nothing is shown.

| Part | What it does |
| --- | --- |
| `Packs` | The files of all languages with their size and SHA-256, at one fixed commit; written by `tools/tinyasr/packs.py` |
| `LanguageStore` | Which languages the person added, and their files: downloaded one at a time, resumed, checked, then unpacked |
| `Voice` | One dictation at a time: the microphone, the recognition on a thread of its own, the text so far |
| `LanguageGuess` | With more than one language: listens to the first words, decides, and reads them again in the other language if needed |
| `Transcript` | What TinyASR reports (fixed, provisional and replaced text) as one text |
| `Speech`, `tools/tinyasr/voice.c` | The door to the library, `libopdvoice.so` |

- **The library comes with the APK, the languages do not.** It takes 1 MB; each file of languages about 30 MB.
- **A language is added before it is asked for the microphone**, so the first tap explains itself.
- **The field stays the person's.** Typing or sending ends the dictation, and so do leaving the app and half a minute without words.
- A language takes about 120 MB of memory while it is open. It is closed a minute after the last dictation.

## Conventions

- **One codec.** `OpdJson` ignores unknown fields and coerces unknown enum values to a declared
  default, so a gateway that adds a field or a state cannot break a live screen.
- **One error type.** Every failed call throws `GatewayException(code, message, retryable,
  httpStatus, detail)`. `confirmation`, `isUnauthorized`, `isDisclosureUnacknowledged` and
  `isTransport` are derived, so screens branch on meaning, not on strings.
- **Routes are relative strings.** `GatewayApi` takes contract paths (`/projects`, not
  `/v1/od/projects`); the client owns the base URL, the bearer and pinning.
- **Open Design payloads are raw-first.** Daemon DTOs drift, so each wrapper keeps the original
  `JsonObject` and exposes typed accessors. Nothing throws when a field moves.
- **State lives in `:core:data`.** Screens observe `StateFlow`s; the originals come from the
  gateway, are updated by `/v1/events`, and are refetched on every reconnect. No screen invents
  server state.
- **Feature entry points** are `NavGraphBuilder.<feature>Graph(nav: NavHostController)` with the
  matching `@Serializable` route object as the start destination, so `:app` composes the graph
  without knowing feature internals.

## Security posture

- Cleartext HTTP is allowed only to loopback (`127.0.0.1`, `localhost`, `10.0.2.2`) through the
  network security config; a network gateway must present TLS.
- When the pairing QR carries a certificate fingerprint, the gateway's leaf SHA-256 is pinned; the
  client trusts exactly that leaf and no other, and never follows a redirect.
- Every device token and Open Design key is AES-GCM sealed on its own by a key that never leaves the Android
  Keystore, stored base64 in DataStore. If that Keystore key is lost, each gateway must be paired and each key
  pasted again. `SECURITY.md` covers Open Design keys in full.
- SSE frames, JSON bodies and asset downloads are size-capped. A capability preview loads in a
  WebView sandboxed by the gateway's CSP, without `allow-same-origin`; its requests to the gateway's
  own origin are fetched through the pinned client rather than the WebView's own TLS stack, and
  requests to any other origin are left to the WebView. A fetched HTML preview is read through the
  pinned client and rendered with every network load blocked.
- The disclosure rule is enforced in the app as well as the gateway: uploading, publishing or sharing a
  synthetic asset requires an explicit acknowledgement of the platform's AI-generated step.
- Sign-ins to other services are sealed under a Keystore key of their own; `SECURITY.md` covers them in full.
- External links are opened only for plain `http`/`https` URIs with a host and no embedded
  credentials; the intent carries `CATEGORY_BROWSABLE` and pins no browser. Licence links open in a
  Custom Tab; Design and Pipeline links open in the browser. `file:`, `tel:`, `intent:` and
  `javascript:` URIs are refused, and the caller can say so.
- A launch request is cleared before it navigates, and the activity restores its one-read flag from
  the saved instance state, so a configuration change does not replay an attached intent; a new
  intent from `onNewIntent` replaces the pending request.
- `GET /v1/devices` and device revoke are authenticated gateway calls. Revoking this phone removes
  that gateway locally after the gateway confirms; a token revoked elsewhere surfaces as
  `UNAUTHORIZED` and offers pairing again.
- The licence list is checked against the resolved artifact list of `:app`, not the declared
  dependencies, so a transitive component cannot ship without a row. The five texts a distribution
  must carry travel under `assets/licenses/` for the licence screen: Apache-2.0, the Checker
  Framework MIT text, the BSD-3-Clause protobuf text, the Jakarta `NOTICE`, and the OFL-1.1 text
  for the bundled fonts. Four of those dependency texts also
  travel under `META-INF/` — the MIT text as `META-INF/LICENSE.txt`, the Jakarta one as
  `META-INF/NOTICE.md`, and the Apache and BSD texts in each AndroidX artifact's own
  `META-INF/androidx/.../LICENSE.txt`; outside the APK all five are in `NOTICE`.

## OPD Code (`:coder`)

A standalone app in one module. It depends on `:core:designsystem` for the theme and shared components, on
`:core:connect` for GitHub and Google Drive, and on nothing else of OPD Studio: no gateway, no pairing, no shared storage.

```
ui ──► run ──► engine.agent ──► engine.protocol ──► engine.net
 │      │           ├──► engine.files
 └──► data          ├──► engine.assets (bundled Open Design content)
                    └──► engine.preview
```

| Package | Contains |
| --- | --- |
| `engine.provider` | The presets with each provider's documented differences (`Quirks`), `HostRule` (where a key may go), `ModelInfo` |
| `engine.protocol` | The four wire formats behind `ChatProtocol`: Messages, Responses, Gemini and chat completions. Each turns a `ChatRequest` into HTTP and a stream into `ChatEvent`s |
| `engine.net` | `ProviderClient`, the only class that opens a connection; errors as `ApiError` with a plain explanation; redaction |
| `engine.agent` | `AgentLoop` (ask, run tools, repeat), the ten tools, `HistoryView` (what one model may see of the chat), context compaction, file blocks for models without tools, `SubagentTool` (`run_subagents`) |
| `engine.files` | Path rules, the project's files, versions stored by content, zip import and export, `Worktree` (a branch: a copy of the files that remembers where it started) and `Lines` (comparing and three-way merging of text) |
| `engine.preview` | `PreviewServer`: a project under its own `https://….opdcode.invalid` origin, with its content policy; `Runner`: the page below `/.opd/` that runs a program |
| `engine.usage` | `UsageReader` (each provider's own usage address), `LimitHeaders` (limits printed on answers) |
| `engine.search` | `SearchQuery` (operators such as `site:`), `SearchClient` (the format of each search service), `WebSearch` (the first service that answers, and a rest for one that refused), `SearchTool` (`web_search` for the model, queries side by side) |
| `engine.skills` | `Skill` and `SkillFile` (the `SKILL.md` format), `SlashCommands` (skills called at the start of a message, kept with that message as they were), `SkillTool` (`use_skill`: lists what each skill is for, so the model picks by meaning), `SkillShop` (skills.sh and public GitHub repositories, by any form of link; when GitHub's limit for anonymous questions is used up, it downloads the repository as a zip of at most 15 MB instead) |
| `connect` | `Cloud` (push a project, bring one in, Drive) and `ConnectTools` (the same for the model, plus `gh`), over [`:core:connect`](#connections-to-other-services) |
| `own` | The app's own source as a project, its build on GitHub, the signature made on the phone and the hand-over to Android's installer; see [OWN_CODE.md](OWN_CODE.md) |
| `data` | Keys, settings, skills, model lists, usage and projects, each a JSON file written atomically |
| `run` | `ProjectSession` (one project's chat and its one run), `Threads` (starting, merging and ending the threads of a project) and `ThreadTools` (the same for the project's chat), `BuildService`, notifications, the WebView set-up and the hidden page checker and program runner |
| `ui` | Compose screens over the state above; navigation is a saved list of screens |

`engine` is plain Kotlin and tested on the JVM against a scripted HTTP server.

Decisions worth knowing before changing something:

- **Four formats, no SDKs.** The app needs the same stream of events from every provider and full control
  over redirects and addresses, so each format is about 200 lines over OkHttp.
- **A provider's own answer is replayed only to the model that wrote it.** Tool-call ids, reasoning and
  signatures do not carry over. For another model, and for turns that were compacted, the history becomes
  the words plus a note of which files changed; the files themselves can always be read again.
- **Signed reasoning** is valid only while everything before it is unchanged. It is sent back for the last
  unbroken run of answers under one system prompt and dropped elsewhere. The system prompt therefore
  contains no time and no file state.
- **An answer is not proof of a change.** A model can say it built the page and write nothing. The chat counts what
  the tools did, not what the words claim, and says "No files were changed" under a finished request that left the
  project as it was. A model list that does not mention tools does not turn them off either, except OpenRouter's,
  which is documented as complete; a model that refuses them falls back to file blocks.
- **Everything is saved before it is shown as done.** A tool result is on disk before the next request, so a
  run that was stopped, failed or killed continues with the same chat file.
- **Foreground service type `dataSync`.** An answer is a transfer over the network that the person started,
  can see and can stop, and it can take longer than the three minutes of `shortService`. `specialUse` is
  meant for work no other type covers. Android 15 limits `dataSync` to six hours a day in the background;
  `onTimeout` pauses the run and the app says so. Without the notification permission the work still runs.
- **`check_preview` is a real page load** in a WebView nobody sees, with the same server and content policy
  as the visible preview. It reports script errors, missing files, blocked requests and sideways overflow.

- **Gateways speak each model's own format.** `Preset.wire` or the provider's model list names the format, and
  `Target.forModel` switches to it for the request. The model list itself is always read in the preset's format.
- **Usage is reported or counted, never estimated.** `UsageBoard` keeps what a provider said, `UsageLedger` what
  arrived on this phone. A price is the one the provider sent with the answer, or its published price; without
  either the answer is counted as "without a price".
- **Programs run in a Web Worker of a page of the project's own origin** (`coder/src/main/resources/opdrun`):
  Python with Pyodide, JavaScript directly with small stand-ins for `fs`, `readline` and `process`. A worker can
  be stopped in the middle of an endless loop, and the same request filter applies as for any page. The visible
  page starts a program only when the person presses Run; `run_code` does it in a hidden WebView, stops it after
  60 seconds and saves the files it wrote.

- **A thread is a project inside a project.** It has the same session, chat, versions and screens; `Project.thread` adds
  the parent, the branch and the state. So several threads run at the same time the way several projects always could.
  A project's own run and its threads never write to the same folder: only a merge moves files between them.
- **Worktrees without git.** A phone has no `git`, and its history would only be a second one next to the versions. A
  worktree is a plain folder whose `Versions` also keep the files it started from. That start, the project's files and the
  thread's files are the three sides of a merge, line by line as `git merge-file` does it. A merge into the project is all
  or nothing: with a conflict it writes no file, and the thread takes in the project's files, with both sides marked, and
  settles it. The copy is made when a run starts and put away after a merge, so a resolved thread costs only its chat.
- **Chats talk through an inbox.** `ProjectSession.tell` adds words from another chat as an automatic turn with its
  `sender`: at the next step of a run, or at once when none is going on. A report wakes the project's chat only when that
  chat asked for the work and did not stop itself, so a thread the person started never spends tokens elsewhere.
- **Subagents are not threads.** They live inside one tool call: a fresh `AgentLoop` with a log nobody keeps, of which the
  last words are the result. They cannot start subagents or threads, and do not get GitHub or Drive.

- **The app is built on GitHub and signed on the phone.** A phone has no Android SDK, and a key on GitHub could be read
  by any workflow the model writes. So `own-code.yml` makes an unsigned APK without any secret, and `SigningKey` signs it
  with a key that the Android Keystore lets nobody read. Android's own question is the last step and cannot be skipped.

The bundled content under `coder/src/main/assets/od` is generated. Change `tools/sync-open-design.py`, not
the files; `CatalogueTest` checks that every entry is complete and has a licence that allows shipping it.
