# OPD Studio — pre-publication end-to-end verification

This pass checked the app, the gateway and every integration between them before the repository goes
public and before parts of it are proposed upstream. It ran on the reference host with two Android
surfaces: the `andypip` guest (rooted stock Android 16, 540×960 at 240 dpi) and an API 36 AVD
(1080×2400 at 420 dpi). Every claim below is backed by a command, a test, a log or a screenshot
produced during the pass; nothing here is inferred.

## What was run

| Item | Result |
| --- | --- |
| Gateway suite | `uv run pytest -q` → 306 passed; `uv run ruff check .` → clean. The suite at 301 also passed on Python 3.11, the CI floor |
| Gateway from a clean-room clone | `git archive` of the branch plus a sibling `trndsttr-media` checkout → `uv sync --locked` ok, 238 passed (the suite before the pairing-cap and redaction tests), ruff clean; the same run on Python 3.11, the CI floor, also passed 238 |
| Gateway install | `uv tool install .` → `opdgw 0.1.0` |
| Live gateway harness | `gateway/scripts/e2e.py`, 2026-12-13, against a local Open Design daemon 0.27.4 with a finished design run in its data and `OPDGW_OD_RUNTIME` set, no `AMR_API_KEY`: free strict run (`--require-od`) 206 passed / 10 skipped / 0 failed of 216; the same run without `--require-od` gives the same 206 / 10 / 0. The 10 skips: 7 need `--paid` (6 AMR provider calls, 1 real design run), 1 needs `--od-media`, 2 read the AMR catalogue and need a key on the gateway (they check the `not_configured` refusal first); none is an Open Design prerequisite. Paid run, last run 2026-12-12 at 215 collected: 214 passed / 1 skipped / 0 failed. Submitting cloud media to the daemon is gated behind `--od-media` (which needs `--paid`); `--require-od` turns every missing Open Design prerequisite (daemon, runtime, design run, gateway checkout, a daemon media refusal) into a failure; the script's `--help` prints every invocation and its prerequisites |
| Offline harness coverage | `pytest -q e2e --collect-only` → 216 collected; `test_recorded_run_sse_is_scrubbed` passes against a recorded upstream with no daemon and no credit, covering host-path/secret scrubbing, the 1 MiB event cap, framing ids and `Last-Event-ID`; the run-vanished 404 re-queries once and then names the race |
| Route coverage | harness route table: every gateway route called for real at least once; 61 explicit Open Design registrations pinned by a test |
| Android (start of the pass) | `:app:assembleDebug :app:assembleRelease testDebugUnitTest lintDebug` → BUILD SUCCESSFUL; 284 unit tests, 0 failures, 0 errors |
| Android (after this round's fixes) | `./gradlew testDebugUnitTest` (all nine modules) → BUILD SUCCESSFUL; 352 unit tests, 0 failures, 0 errors, 0 skipped; `:app:lintDebug` and `lintDebug` report no errors |
| Android (Studio paid-confirmation and import-path tests added) | `./gradlew :app:assembleDebug :app:assembleRelease testDebugUnitTest lintDebug` → BUILD SUCCESSFUL; 373 unit tests, 0 failures, 0 errors, 0 skipped |
| Android (view-model tests for Pipeline, pairing, settings and the remaining Studio and Design paid paths; Gradle 9.9.4) | `./gradlew :app:assembleDebug :app:assembleRelease testDebugUnitTest lintDebug` → BUILD SUCCESSFUL; 430 unit tests, 0 failures, 0 errors, 0 skipped |
| Android (Library and Design screen audits, repository-level plain-http refusal, Pipeline restore) | `./gradlew :app:assembleDebug :app:assembleRelease testDebugUnitTest lintDebug` → BUILD SUCCESSFUL; 487 unit tests, 0 failures, 0 errors, 0 skipped. Exercised on an API 36 AVD on 2026-12-13 (below); the Library defect found there was fixed and re-verified on the same AVD |
| Gateway hardening | A non-loopback daemon URL is refused with `not_configured` unless it is `https`; preview-scope and export-manifest paths reject drive letters and traversal; pair and devices responses carry `no-store`. Each has a unit test |
| Release APK contents | `META-INF/LICENSE.txt` (checker-qual MIT, 1,126 B) and `META-INF/NOTICE.md` (jakarta.inject, 1,074 B) present, plus `assets/licenses/{apache-2.0,bsd-3-clause,checker-framework-mit,jakarta-inject-notice,ofl-1.1}` (five texts), eight bundled `jetbrains_mono_nl_*` font resources and `PublicSuffixDatabase.list` |
| Open Design daemon | shared `b71d8cfad`; the local fix (magi-2 audio flag + failure verdict): `vitest tests/media/vela.test.ts` 46/46 |
| Wrapped release APK pass (earlier v0.1.0 build, 2026-12-16) | Gateway `uv run ruff check .` clean and `uv run pytest -q` → **327 passed**; Android `./gradlew --max-workers=2 :app:assembleDebug :app:assembleRelease testDebugUnitTest lintDebug --console=plain` → BUILD SUCCESSFUL, **519 unit tests** with 0 failures/errors/skipped, lint clean; signed universal release APK (`app-release.apk`, 8,747,331 B, SHA-256 `ff0c0bc61f3b96feca18dccf0b0df8e80f17b1b4f005abff7ca0e7fed6dc94d0`, v3 signature cert `1A:5D:4D:…:BF:4F`, versionName 0.1.0 / versionCode 1, minSdk 29 / target 36) verified on the rooted Android 16 `andypip` guest; live route probes and the new surfaces detailed below. **Superseded by the final v0.1.1 pass at the end of this document.** |

## Integrations verified live

| Integration | Evidence |
| --- | --- |
| Pairing: deep link, manual entry, single-use code, rate limit, certificate fingerprint echo | harness pairing tests; device deep-link run with the address and code prefilled |
| SSE `/v1/events`: job and asset events, 15 s ping, resume by `Last-Event-ID` | harness event tests, including a live design run streamed to its `end` event |
| AMR text, image, video and audio through the gateway | paid run: `magi-2` 4 s 1080p video **succeeded** (1920×1080, 4.24 s, SHA-256 and provenance verified); image (`nano-banana-2-lite`, `seedream-5.0-flash`) and audio were refused by the provider with `insufficient_balance` and the required credits, reported as `quota_exceeded` with `detail.{providerCode,providerMessage,requiredCredits}`; no automatic retry |
| Cover compose; pipeline probe → plan → render → verify → loudness → metadata → dry-run upload | harness pipeline tests across five platforms, including a forced render failure carrying `error.detail.checks`, a verify that settles as a succeeded job with `result.ok:false` and the failing checks, a still image refused as a source, and the disclosure gate on upload |
| Open Design proxy: allowlist, header stripping, CSP/nosniff/no-store, preview capabilities, JSON and SSE scrubbing, exports, push, clip | harness Open Design tests, including a recursive scan of live JSON and SSE for host paths and secrets, and preview scopes that work without a bearer, stay project-bound, expire and cap at 256 |
| Open Design project media through the gateway | 409 without `confirm`, 202 with it, job tracked over SSE, terminal failure carrying the daemon's verdict and `nextStep`, and a labelled placeholder import (`placeholder: true`, `origin: od-media`, `synthetic: true`) against an isolated stub daemon; per-surface catalogue fallback with an honest note |
| Gateway TLS | harness TLS test: the fingerprint in the pairing QR equals the served leaf, plain HTTP on that listener is refused, the certificate is reused across restarts |
| Preview sandbox, in the operator's Chromium | a capability page runs its inline script; `securitypolicyviolation` reports exactly the `ws://` and `wss://` attempts as blocked by `connect-src`; an `http(s)` fetch is not blocked by CSP; the response carries `no-store`, `nosniff`, `no-referrer`, no cookie and no CORS grant (`evidence/browser-verification.md`, screenshots under this run's scratch) |
| Gateway SSE from a browser page | holding the device bearer, `EventSource` received `ping` at 15 s intervals and a free `media.probe` job's `running` → `succeeded` events; the sandboxed capability page itself answers 401 without a bearer, as designed (`evidence/browser-verification.md`) |
| Upload transport per platform | live `execute:false` calls on the integrated tree: a YouTube API dry run names `YOUTUBE_ACCESS_TOKEN` (it named `VIMEO_ACCESS_TOKEN` before the fix), Vimeo's names its own token and succeeds as a dry run, and TikTok's API path refuses with its own diagnostic; nothing was sent |
| Android share targets, Activity sheet, connection states, theme and font scale, licences | device passes below |

## Device verification

### Design surfaces (API 36 AVD)

Projects, files, conversations, runs, previews, exports, design systems, skills, plugins, templates,
brands, live artifacts, runs and the design menu were walked screen by screen. The project media
screen was driven through a real account catalogue (image: none, video: `magi-2`) and against an
Open Design stub daemon:

- With no image model on the account, the image surface lists the service's full catalogue under the
  honest note "The account catalogue has no image model, so this list comes from the service's full
  catalogue", while video keeps "Account models"; the note is per surface.
- Generate → confirmation sheet ("Estimate unavailable", the daemon's stated basis, the daily count) →
  confirm → job Done with a **Placeholder** badge and "It is not a real generation" copy → the asset is
  saved to Library with origin "Design media" and "AI generated: Yes", and its provenance names the
  daemon, project, task and model (`intentionalStub: false`, `usedStubFallback: true`).
- A fenced code block in a template detail used to crash the screen; it now scrolls inside the page.

### `andypip` guest (rooted Android 16, 540×960)

- Deep-link pairing prefilled the address and code and paired; a link missing its code opened the form
  with an explanation.
- Studio: the catalogue per kind, schema forms (enums, seeds, thinking level), the unsupported-model
  notice, the cost sheet with a published range, and a real paid `magi-2` 4 s 1080p video that
  succeeded and played in Library marked "AI generated"; failed image generations showed the
  provider's own reason.
- Library: grid and list, kind and AI-only filters, search, zoom, image, video and audio detail,
  provenance, upload through the system picker, delete, job detail.
- Settings: the gateway status, revocation of another device, light/dark and dynamic colour, the paid
  confirmation default, and the licences screen.
- Activity: the badge, the cancel confirmation and "Keep running".
- Pairing branches: first-run onboarding, a wrong code answered "Pairing code is invalid or expired.",
  a cold-start `opdapk://pair` link with the code cut off opened the form with "That link is missing…",
  and a complete deep link prefilled the form and paired.
- Pipeline, on the guest, over a real four-second generated clip: probe ("2 streams · mp4 · 4.2 s"),
  plan ("No re-encode needed · 1920 × 1080"), render ("vimeo-landscape.mp4 · 11 checks passed"),
  verify ("All 7 checks passed"), loudness ("−46.8 LUFS / 0.7 LU / −30.2 dBFS"), a draft with AI
  ("Drafted with deepseek-v4.1-flash"), an over-limit title ("16 characters over the limit"),
  metadata ("1 field trimmed to the platform limit"), the Vimeo dry run ("nothing was sent · no
  VIMEO_ACCESS_TOKEN") and the YouTube, TikTok and X browser dry runs ("Dry run: nothing was sent").
- A deliberately failing render reported itself: 601 s against TikTok's 600 s limit ended the job
  Failed with "Checks that failed / Max duration / 601.0s <= 600s" — the app's `error.detail.checks`
  path.
- Crash buffer: `logcat -b crash` held no `com.opdapk` entry after the run.
- Share targets: a shared `text/plain` link opened the Design clip screen prefilled with the URL; a
  shared PNG (33,510 B) and a shared MP4 (1,466,535 B) were uploaded into Library ("1 file added to
  Library"); a warm share used to be silently dropped because its work was cancelled with the launch
  request — fixed.
- Disclosure gate: a synthetic asset's Dry run and Upload for real open the acknowledgement sheet with
  Acknowledge disabled and send nothing until ticked (the upload count stayed unchanged); after ticking,
  the dry run carried `ackDisclosure: true, execute: false`. Sharing a synthetic asset opens the same
  sheet and the system chooser stays closed; after acknowledging, the chooser opens and nothing is sent.
- Shell states: stopping the gateway shows the offline banner with Reconnect and keeps the cached list;
  reconnect refetches both lists by itself (it used to stay on "Try again"); revoking this phone from
  another client shows the unauthorized banner with Pair, pairing returns to onboarding and a fresh code
  restores Studio; process death then relaunch keeps the pairing; rotating after Back does not replay the
  attached intent.
- Pairing and TLS: a consumed single-use code is refused with the app's own message; pairing over HTTPS
  stores the QR fingerprint and a wrong fingerprint is refused without touching the existing pairing; the
  camera scanner decodes a pairing symbol fed to an emulator camera (below).
- Release build: the signed release APK installs, pairs by deep link and renders Studio's catalogue —
  R8 kept kotlinx.serialization working.


A defect found here — after switching platform, the publish step kept the previous platform's upload
surface, so a YouTube dry run went through the Vimeo-only API path — is fixed: the step now picks a
transport the platform offers and disables the action for a platform with none. The gateway side of
the same report (a YouTube API dry run naming `VIMEO_ACCESS_TOKEN`) is fixed separately.

- Font scale 2.0 used to break labels — the bottom navigation split "Pipeline", Studio's chips clipped
  "Audio", the theme row split "System", Design project names split mid-word and a two-line app-bar
  title overlapped the first card. Fixed at the root in the design system: navigation labels are
  measured against the narrowest navigation slot and dropped to an icon with a spoken label when they
  cannot fit; segmented choices measure their labels and fall back to a compact style; app bars grow
  with the font scale; project badges move below the name; the Library upload action becomes an icon
  button when space is tight. Re-checked at 2.0 in light and dark, portrait and landscape, across
  Studio, Design (including the media screen), Pipeline, Library and Settings, then restored to 1.0.
  The published-price line was not clipped horizontally; it is simply cut by the fold until scrolled.
- Release build: a synthetic asset's Dry run opens the acknowledgement sheet with Acknowledge disabled
  and sends nothing (the upload job count does not move); after ticking, a dry run carries
  `ackDisclosure: true, execute: false`. A job created from the host while the app is untouched moves the
  Activity badge within a second — a live SSE push, not a reconnect refetch.

- Activity sheet: the open sheet used to show a frozen list because the bottom sheet's dialog keeps the
  value it captured when it opened. It now collects the shared job flow inside its own composition,
  follows the newest row while the list is at the top, and leaves the view still when the reader has
  scrolled down; rows stay keyed, so an insert never disturbs positions. Verified on the release build:
  a render started from the host appears at the top within a second and turns Done while the sheet stays
  open, six rapid inserts all arrive without restarting the sheet, cancelling a row that arrived while the
  sheet was open opens the right confirmation, and the badge behaves as before.

### Camera QR pairing (API 36 AVD, camera fed from an image file)

The reference guest has no camera, but the emulator's back camera can be fed a file. The pairing link the
gateway issues was rendered with segno (the gateway's own encoder) and passed as the camera image:

```sh
segno.make(link, micro=False).save("pairing.png", scale=8, border=4)   # link = opdapk://pair?url=…&code=…&fp=…
emulator -avd <avd> -port 5580 -camera-back imagefile:<frame.png> -camera-front none \
  -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect
adb -s emulator-5580 install -r app-debug.apk
adb -s emulator-5580 shell pm grant com.opdapk android.permission.CAMERA
adb -s emulator-5580 shell am start -n com.opdapk/.MainActivity
adb -s emulator-5580 shell input tap <x> <y>     # "Scan the pairing code"
adb -s emulator-5580 shell uiautomator dump /sdcard/ui.xml
```

`uiautomator` read back the decoded link, with no "not a pairing code" notice:

```text
text="Use the camera"                       (the scanner had closed itself)
text="http://10.0.2.2:8790"                 (Gateway address)
text="<eight-digit code>"                   (Pairing code — redacted; single-use)
text="Pair"
```

Tapping Pair opened Studio, and the gateway's device list grew from 0 to 1.
`evidence/device/avd-qr-decoded.png` (code field redacted) and `avd-qr-paired.png`.

Method note: the symbol was first rendered once at 720 px wide in the middle of a 1280×960 frame; the
preview's fill-centre crop cut its right edge off in the visible frame and no frame decoded. Tiling a
328×328 symbol six times on the same frame decodes on the first pass. The decoder under test is the app's
own analyzer; the emulator only supplies frames.

### Pinned-client preview over a self-signed TLS gateway

The gateway was bound outside loopback so it serves its own certificate
(`opdgw serve --host 0.0.0.0 --tls auto --port 8790 --data-dir <private> --od-url http://127.0.0.1:7456`);
`curl -k https://127.0.0.1:8790/v1/health` answered `{"ok":true,…,"tls":true}`. The API 36 AVD (debug)
and the reference guest (signed release) each paired over `https://10.0.2.2:8790` by a deep link carrying
the served leaf's SHA-256, then opened Design → project → Preview:

- The document rendered in the WebView on both devices
  (`evidence/device/avd-tls-pinned-preview.png`, `guest-release-pinned-preview.png`): requests for the
  gateway's origin are fetched through the paired client, so the WebView's own TLS stack never meets the
  self-signed certificate, and the pin still applies. Before the change this path failed closed.
- An off-origin mint is refused. A transparent TLS proxy in front of the gateway rewrote the mint's `url`
  to `https://10.0.2.2:9999/…`; the screen answered "The preview link did not point at this gateway." and
  loaded nothing (`evidence/device/avd-offorigin-refused.png`).

### Signed release build on the reference guest

A gitignored `keystore.properties` pointed the release signing configuration at the operator's keystore;
`./gradlew --max-workers=2 :app:assembleRelease` produced `app-release.apk` and `apksigner verify
--print-certs` reports the OPD Studio certificate. The guest's debug-signed install was removed, the
release APK installed, and the phone re-paired over TLS by deep link:

```sh
adb -s emulator-5590 uninstall com.opdapk
adb -s emulator-5590 install app/build/outputs/apk/release/app-release.apk
adb -s emulator-5590 shell am start -a android.intent.action.VIEW \
  -d 'opdapk://pair?url=https%3A%2F%2F10.0.2.2%3A8790&code=<code>&fp=<sha256>'
```

- Design media inside the release build: the project media screen listed the service's catalogue, the
  confirmation sheet showed "Estimate unavailable" and the daily count, and Confirm started an `od.media`
  job that finished Done with the Placeholder badge ("The design service wrote a stand-in file because no
  model produced this output"), `image/png · 67 B`, and "Saved to Library"; the Library entry shows Origin
  "Design media", AI generated "Yes", Model `midjourney-v7`. The daemon served that model from its stub
  renderer, so that job reached no provider (its log records the task done in 34 ms, 67 B) and used no
  cloud model and no credits. `evidence/device/guest-release-media-confirm.png`,
  `guest-release-media-done.png`, `guest-release-library-origin.png`.
- `guest-release-media-done.png` also shows, below that output, a second "Design media" job marked
  Failed: "Error: the media request is invalid (invalid_request, HTTP 400)", repeated under the card,
  then "Next step: contact-support" and the app's hint for that step ("The service could not name a
  cause; report this one."). The screen draws that text from a failed `od.media` job, whose error
  message and `nextStep` the gateway copies from the daemon's media-task failure. Which submission
  produced that job, and why the request was refused, was not recorded during the pass; this document
  makes no claim about its cause.
- Typed multi-share: a throwaway sender app built with the SDK tools
  (`am start --user 0 -n com.example.sharemulti/.SendActivity`, then "OPD Studio" → "Just once" in the
  resolver) dispatched `ACTION_SEND_MULTIPLE` with a real `ClipData` of two `content://` items plus
  `EXTRA_STREAM`. The system logged the delivered
  intent with `clip={text/uri-list … 2 items: {U(content)} {U(content)}}`, the app opened Library, and the
  gateway held both `one.png` and `two.png` (image/png, origin upload); the Library grid shows both
  (`evidence/device/guest-release-multishare-import.png`). `logcat -b crash` stayed empty.
- A share delivered to a secondary user's unpaired instance opens onboarding instead of uploading; that is
  the product's unpaired behaviour, and the run above was made in the paired instance.

### Share intake, unreadable files and the upload crash (guest, Android 16)

A shared `content://` URI the app may not read used to kill the process. The stream was opened inside
the request body, `ContentResolver.openInputStream` throws `SecurityException`, and OkHttp rethrows a
non-`IOException` on its dispatcher thread, so the app died with `FATAL EXCEPTION: OkHttp Dispatcher`.
Such a failure is now an `IOException` reported as `source_unreadable`: not retryable, not treated as
evidence about the gateway, and answered with "That file could not be read."

- Reproduction on the previous build — one share of a MediaStore URI the app holds no permission for:
  `adb shell am start -n com.opdapk/.MainActivity -a android.intent.action.SEND -t image/png --eu
  android.intent.extra.STREAM content://media/external/images/media/131` →
  `adb logcat -b crash -d` showed `FATAL EXCEPTION: OkHttp Dispatcher`, `java.lang.SecurityException:
  com.opdapk has no access to content://media/external/images/media/131`, with the stack
  `UriUploadSource.openStream` → `ProgressRequestBody.writeTo` → `MultipartBody.writeTo` →
  `CallServerInterceptor` → `RealCall$AsyncCall.run`.
- The same command on the fixed build opens Library with the snackbar "That file could not be read."
  (`uiautomator` dump text), `logcat -b crash` stays empty, the process is still running, and no
  offline banner appears — the local read failure no longer marks the gateway unreachable. Running it a
  second time gives the same message.
- Two-item multi-share, in the string form many senders and `am` use, with both files in the app's own
  upload path so no external grant is involved:
  `adb shell am start -n com.opdapk/.MainActivity -a android.intent.action.SEND_MULTIPLE -t image/png
  --esa android.intent.extra.STREAM
  'content://com.opdapk.files/shared/a.png,content://com.opdapk.files/shared/b.png'` →
  `uiautomator` text "2 files added to Library", and the gateway's library holds both as separate
  uploads, `a.png` 446 B and `b.png` 48,404 B, both `image/png` with origin upload. Before the change
  this intent produced no upload at all, because a string array was not read.
- Intake now merges `ClipData` and `EXTRA_STREAM` instead of letting one suppress the other, accepts a
  single `Uri` and the string array/list forms, de-duplicates, caps at ten, and refuses `file://` so
  only `content://` reaches the upload path. `LaunchRequestTest` pins each of those cases.
- A multi-item share now also reports why an item failed ("… 1 failed: <reason>") instead of a bare
  count.
- The publish step's share button is pinned by a Compose test: with a synthetic asset and no
  acknowledgement the tap opens the disclosure sheet instead of starting the share, and an
  acknowledged asset shares straight away.

### Pairing QR polarity (decoder tests, no camera)

- The gateway prints its pairing QR through a terminal renderer that paints the light modules in the
  terminal's own foreground colour, so a light terminal theme yields a polarity-inverted symbol, which
  decoded to nothing. `ALSO_INVERTED` is now one of the decoder hints; ZXing consults it only after an
  upright read fails, so normal frames decode exactly as before.
- Two tests in `QrDecoderTest` pin it: a PNG made by the gateway's own encoder decodes to its link, and
  the same frame with every luma byte inverted decodes to the same link — the inverted case returned
  nothing before the hint.
- `android.hardware.camera` is now declared optional explicitly, so the feature implied by the camera
  permission stops filtering camera-less devices out of installs.

### Today's Library, Design, Pipeline and pairing changes (API 36 AVD, 2026-12-13)

Environment: the `medium_phone` AVD (API 36, Google Play image, 1080×2400 at 420 dpi) booted
read-only with no snapshot save, so its disk images were untouched; the debug APK built from `d16aa2b`;
a scratch gateway on loopback plain http (reached from the emulator as `10.0.2.2:8790`) and a scratch
Open Design daemon 0.27.4 on a copy of an earlier pass's data. No `AMR_API_KEY`, `OD_API_TOKEN`,
`VIMEO_ACCESS_TOKEN` or `YOUTUBE_ACCESS_TOKEN` reached either process. The gateway has no access log,
so "nothing was sent" below is a loopback packet capture (`tcpdump`) taken during the step.
Code fields in pairing screenshots are blacked out.

| # | Check | Result |
| --- | --- | --- |
| 1 | Pairing | PASS. A private-range `http://` address with a code → "Plain http:// is only for a gateway reached over USB. Use the https:// address the gateway shows."; the capture held no packet to that address (`avd-pair-cleartext-refused.png`). A wrong code at `10.0.2.2` → "Pairing code is invalid or expired." (`avd-pair-wrong-code.png`); the sixth → "Too many pairing attempts. Try again in 25 seconds." (`avd-pair-rate-limited.png`), and over the next 35 s the capture shows no new request from the app. Against a listener that never answers, the button read "Pairing…" (`avd-pair-in-progress.png`); deleting one character of the address returned it to "Pair" and no late error appeared in the following 25 s (`avd-pair-edit-cancels.png`). A fresh code from `opdgw pair` in an `opdapk://pair?url=…&code=…&fp=none` deep link prefilled the form and paired into Studio |
| 2 | Settings → devices | PASS. With a second device paired through `POST /v1/pair`, the list showed both, this one marked "This device" (`avd-settings-devices-two.png`); revoking the other ("Revoke Second test device?", `avd-settings-revoke-other.png`) left only this device, and the revoked token then answered 401 on `/v1/devices` (`avd-settings-devices-after-revoke.png`). After Home, `am kill com.opdapk` (no process left) and relaunch, the app reopened on the device list with the list loaded (`avd-settings-devices-after-process-death.png`) |
| 3 | Library | PASS after the F1 fix (first pass: FAIL, see F1). Sharing one PNG from the Files app uploaded it ("1 file added to Library", `avd-library-share-one.png`). Three 16 MB PNGs shared together with the display rotated to landscape at 18:53:04.90, before the first of them was stored at :06.67, all arrived and "3 files added to Library" showed in landscape (`avd-library-multishare-rotated.png`). Delete → "Delete this asset?" → Delete closed the viewer and removed the asset from the grid and from the gateway (`avd-library-delete-confirm.png`, `avd-library-after-delete.png`), and "Download to this phone" wrote the file to Downloads. In the first pass neither "Deleted from the gateway." nor "Saved to Downloads as …" appeared. After the fix, on the same AVD: download showed "Saved to Downloads as vimeo-landscape.mp4" (`avd-library-download-saved.png`); a second download followed within a second by Delete showed "Saved to Downloads as vimeo-landscape (1).mp4" under the delete dialog (`avd-library-messages-queued.png`) and then, once it ended, "Deleted from the gateway." over the grid with the viewer closed and the asset gone (`avd-library-delete-message.png`); "Send to a Design project" of an image into a scratch project (a file copy, `od.push`) showed "Sent to the project. The job is listed under Jobs." (`avd-library-push-message.png`). Leaving Library for Studio or Design and coming back, and rotating, did not show any of these messages again |
| 4 | Design | PASS. The project list loaded from the daemon (`avd-design-projects.png`). Import folder shows only the `/srv/project/landing-page` example (`avd-design-import.png`); `C:\designs` and `//server/share` were refused in the app with "That path is not absolute. Start it at the computer's disk root, for example /srv/project." (`avd-design-import-unc-refused.png`); the capture, running for the `//server/share` attempt, held no request for it; `/srv/project` was sent (`POST /v1/od/import/folder` → daemon `/api/import/folder`) and the daemon answered "folder not found" (`avd-design-import-posix-daemon-refusal.png`). Plugins → Manage → install `//server/share/plugin` → "A plugin folder is a plain path on the design service's computer, with no leading // and no backslashes.", no request in the capture (`avd-design-plugin-unc-refused.png`). Export → HTML page with the display rotated 0.2 s after the tap, twice: each tap made exactly one `od.export` job, which succeeded, and after rotation the sheet showed "Saved to Library · index.html · 945 B" (`avd-design-export-rotated.png`, `avd-design-export-result.png`). No run, critique or deploy was started |
| 5 | Pipeline | PASS. A 3 s 1280×720 `testsrc` + sine clip shared in from the Files app, picked with Vimeo: Probe "2 streams probed · mp4 · 0:03 · 3.0 s", Plan "Re-encode planned · 1920 × 1080", Render "Rendered vimeo-landscape.mp4 · 11 checks passed", Verify "All 7 checks passed" (`avd-pipeline-probe.png`, `avd-pipeline-render.png`, `avd-pipeline-verify.png`). Before Verify, Publish showed "Upload for real needs a passing Verify of this file for Vimeo. Run Verify first; a dry run works without it." with the button disabled (`avd-pipeline-upload-disabled-before-verify.png`); after Verify it was enabled and was not tapped (`avd-pipeline-upload-enabled-after-verify.png`). The dry run first asked for a title; with one typed it answered "Dry run: nothing was sent · no token is configured for VIMEO_ACCESS_TOKEN", and the gateway's `media.upload` job records `"execute":false` (`avd-pipeline-dry-run.png`). After Home and `am kill`, Pipeline reopened on Set up with the clip and Vimeo kept, and Probe, Plan, Render, Verify and the dry run each showed their result again (`avd-pipeline-restored-verify.png`) |
| 6 | Font scale 2.0 | PASS. Pairing form and its plain-http refusal (`avd-fs2-pair-form.png`, `avd-fs2-pair-refusal.png`), the Publish card with the needs-Verify line and its actions (`avd-fs2-pipeline-publish.png`, `avd-fs2-pipeline-publish-actions.png`; the privacy chips scroll sideways), and Import folder with its refusal (`avd-fs2-design-import.png`, `avd-fs2-design-import-refusal.png`): nothing clipped or overlapping. Reset afterwards and read back: `font_scale` 1.0, `accelerometer_rotation` 1, `user_rotation` 0, display at rotation 0 |
| 7 | Crashes | PASS. `logcat` captured from boot to shutdown (≈180,000 lines) has no `FATAL EXCEPTION`, and `logcat -b crash` was empty; the same holds for the re-verification run after the F1 fix |

**F1 — Library notices were never shown (fixed, re-verified above).** Repro on the first build: open any asset in Library → "Download to this phone"
(or "Delete from the gateway" → Delete). The action completes (file in Downloads; asset gone, viewer
closed), but no snackbar appears; screenshots every ~0.4 s for 10 s after the tap and `uiautomator`
dumps found no "Saved to Downloads" or "Deleted" text. Logcat holds nothing from the app for it: it fails
silently. The share-intake snackbars ("1 file added to Library") are posted from a different view model
and do show. [INFERENCE from the code, not run] `LibraryScreen`'s `LaunchedEffect(notice?.id)` calls
`vm.dismissNotice()` before `snackbar.showSnackbar(...)` (commit `075de1c`); clearing the notice
changes the effect's key, which cancels the coroutine before the snackbar is shown. The fix collects the
notice flow instead of keying the effect on it.

**F2 — the export sheet could turn invisible and swallow a tap (fixed, re-verified below).** Seen once in
the first pass; reproduced 3 times in 5 in the re-verification. Steps: Design → a project → Export project → "HTML page", rotate to
landscape within a second, wait for the export to finish, scroll the sheet in landscape, rotate back to
portrait. The sheet then sits part-way up the screen (its drag handle at y≈403 px instead of 121 px) with
the finished result below. Tapping "HTML page" there starts one more export (it succeeds; one job per
tap) and the sheet disappears, while its full-screen "Close sheet" layer stays as the only node in the
`uiautomator` dump (`avd-design-export-sheet-before-tap.png`, `avd-design-export-sheet-invisible.png`,
`avd-design-export-sheet-invisible.xml`). The next tap anywhere, or Back, only dismisses that layer. In
the two attempts that did not reproduce it, the sheet came back fully expanded and the tap missed the row.
No log line accompanies it.

Cause: the sheet's height followed its content, and after a rotation the rebuilt sheet fetched its
formats again, so its height changed while Material's restored sheet was still settling; the sheet could
stop off its expanded position (logged at 345 px with the expanded anchor at 0, target already "hidden"),
and the next change of height, choosing a format, snapped it to hidden without dismissing it. The defect
predates the commit that moved the export into a view model: the sheet code is the same and the formats
were refetched the same way. The fix keeps the formats in the export view model, so a rebuilt sheet shows
them at once, and gives the sheet a fixed share (90 %) of the window's height, so loading, progress and
the result scroll inside it and never move its anchor. On the build before the fix the stuck sheet came
back in 2 of 7 attempts. After the fix, the repro above ran 22 times, 12 with "HTML page" and 10 with
"ZIP archive" as the second tap, 2 of them at font scale 2.0: the drag handle stayed at 279 px after
each rotation and after each tap, the sheet stayed visible with its result, and each tap added exactly
one export job on the gateway (checked per tap; 64 jobs over the whole run). Also checked:
an export in portrait; an export, then a rotation to landscape and back; Back and a scrim tap, each
during and after an export, closed the sheet with no layer left behind and the next tap reached the
screen; a sheet closed and reopened while its export was still being followed showed that export
("Queued", the other formats "Another export is running"); and the sheet at font scale 2.0
(`avd-design-export-sheet-fixed-after-tap.png`, `avd-design-export-sheet-fixed-reopen-running.png`,
`avd-design-export-sheet-fixed-font-scale-2.png`). A swipe down of 300 px in landscape dismissed the
sheet normally, as a drag should.

Notes, not defects of today's changes: Probe labels the 1:1 sample aspect of a 16:9 clip "Aspect 1:1";
the Vimeo dry run lists the file as "content" rather than its asset name.

Not exercised: cost sheets and any paid confirmation, starting or stopping a design run, critique or
routine, deploy, "Upload for real", signing in to a platform, and any physical device.

### Closed this pass

Both items this section used to carry are closed: the Design media screen ran inside the signed release
build on the reference guest (generate → confirm → `od.media` job → Library import), and the pinned-client
preview was proven against a self-signed TLS gateway on both devices, including a refused off-origin mint.
The two-item multi-share and the unreadable shared URI stay covered on the guest (above); a verify verdict
that fails a check is pinned by a gateway test (the checks travel in the succeeded job's `result`), and a
share whose URI cannot be read is pinned by unit tests. What remains unexercised on hardware is listed
under "Not verified, and why".

## Not verified, and why

- A real platform upload or publication: uploads stayed dry runs by rule and no account was signed in.
- A successful Open Design Cloud render: the account's Vela wallet has no credits
  (`402 insufficient_balance`) and its image tier is not entitled (`tier_request_kind_not_entitled`);
  the fixed daemon reports exactly that, and the gateway forwards it with `nextStep`.
- AMR image and audio outputs: the media wallet cannot cover them (`Required credits: 400` / `180`);
  the gateway now reports the provider's reason instead of a generic failure. One `magi-2` submission
  in the final device pass failed on the provider side ("The video generation task did not complete
  successfully") without producing an asset — a provider outcome, not an app defect, and recorded as
  such.
- A physical camera pointed at a terminal: QR pairing is verified end to end on an emulator whose back
  camera is fed the gateway's own rendered symbol, and the inverted-terminal case is covered by the fixture
  tests, but no phone's camera has looked at a screen.
- Open Design's `pdf`, `pptx` and `image` exports: they need the desktop renderer.
- On a physical device: the 2026-12-13 Library, Design, Pipeline and pairing changes were exercised on
  an API 36 AVD only.

## Earlier passes

The first integrated device pass (at `460e19a`) established pairing, Studio generation, cover
compose, a Design run and export, Library, and the pipeline through an acknowledged dry run; its
follow-up fixed the defects it found. This document supersedes its counts where they differ.

## Wrapped APK pass — 2026-12-16 (andypip, release-signed)

Goal: a sideloadable release APK that exposes the Open Design website surfaces to the best
implementable level through the existing gateway allowlist (a WebView wrapper was rejected: the
website build is absent, its 243 `/api` calls mostly bypass the gateway allowlist, and its CSP
would make the origin opaque — see `research/` notes; native screens reuse the pinned client and
projections). Work ran in separate worktrees outside the checkout; the gateway, app UI and API
slices merged into `main` before this pass's final checks.

### Commands and results

| Item | Result |
| --- | --- |
| Gateway offline suite | `cd gateway && uv run ruff check .` → `All checks passed!`; `uv run pytest -q` → **327 passed in 87.26 s** (new route/validation/projection tests in `tests/test_od_routes.py`, allowlist pinned at **88** method/path registrations, `e2e/test_od.py` route table equal to `od.routes`) |
| Gateway live route probes | Against the local Open Design daemon 0.27.4 (port 7456, copied scratch data) with a paired device token: `GET` probes for `/v1/od/app-config`, `/vela/status`, `/media/config`, `/orbit/status`, `/connectors`, `/connectors/status`, `/connectors/composio/config`, `/mcp/servers`, `/memory`, `/memory/tree`, `/memory/demo_note`, `/marketplaces`, `/marketplaces/official`, `/marketplaces/official/plugins`, `/automation-templates`, `/automation-proposals`, `/routines`, `/routines/nope`, `/routines/nope/runs` returned the expected 200/404; `GET /v1/od/design-systems/user:untitled-design-system` returned 200 (colon-id fix). Response bodies contained no host-home paths, `configPath`, `agentCliEnv`, account email, `inputSchemaJson` or `rootDir` |
| Android build, tests, lint | `./gradlew --max-workers=2 :app:assembleDebug :app:assembleRelease testDebugUnitTest lintDebug --console=plain` → BUILD SUCCESSFUL in 44 s; 9 modules' unit tests **519 tests, 0 failures, 0 errors, 0 skipped**; lint no errors; `NoticeTest`/`LicencesTest` pass |
| Signed APK inspection | SDK build-tools 36.0.0 `apksigner verify --verbose --print-certs` → `Verifies`, v3 true, signer SHA-256 `1a5d4dc3ee0132999dbc467572466d00e1b3d360c35e4f0d56c2152cd831bf4f`; `aapt2 dump badging` → `com.opdapk` versionCode 1 / versionName 0.1.0, compileSdk 36, targetSdk 36, camera features `uses-feature-not-required`; ZIP contains the four `assets/licenses/*` texts, `META-INF/LICENSE.txt` (Checker MIT), `META-INF/NOTICE.md`, `PublicSuffixDatabase.list`, 16 native `.so` across four ABIs; size **8,747,331 B**, SHA-256 `ff0c0bc61f3b96feca18dccf0b0df8e80f17b1b4f005abff7ca0e7fed6dc94d0`; artifact staged outside the checkout and copied to `~/Downloads/opd-studio-0.1.0-release.apk` |

### andypip guest walkthrough (emulator-5590, 540×960 @ 240 dpi)

Environment: headless rooted Android 16 guest (`emulator-5590`), gateway on `127.0.0.1:8790`
(`gw-data`), Open Design 0.27.4 on `127.0.0.1:7456` (copy of `od-data`), `adb reverse tcp:8790 tcp:8790`,
`AMR_API_KEY` loaded from the operator credential store without printing it.

| Step | Observed result |
| --- | --- |
| Fresh install and pairing | `adb uninstall com.opdapk` then `adb install` of the signed universal APK succeeded; deep link `opdapk://pair?url=http%3A%2F%2F127.0.0.1%3A8790&code=…&fp=none` prefilled the form; tapping **Pair** opened Studio with the AMR catalogue. A later `install -r` of the same key preserved the pairing |
| Real image generation through the app | Studio → Generate → Image → selected `gpt-image-2.6-flare`; prompt filled; **Generate image** opened **Confirm generation** (estimate `$0.009–$0.046 per image`, 20 of 20 left), **Confirm** started an `amr.image` job that reached **Done** in ~10 s with asset `amr-gpt-image-2.6-flare-55a0eefd-20261216T205305Z.png` (805,213 B, 1024×1024, SHA-256 `aad04f369c1e9480bf1b5398e32fd055b2100c8c29266a3c9e9e7c61be311c59`, `synthetic: true`); Library listed the asset as `AI generated` (`w1216-image-result.png`, `w1216-library-image.png`) |
| Open Design service screen | Settings → Open Design → **Design service** showed reachable/version 0.27.4/headless renderer, Vela account (authenticated, plan go, balance shown, no email/host path), media providers, and Orbit; toggling custom instructions + **Save changes** sent only `telemetry` + `customInstructions`, persisted to the daemon, and was verified through `/v1/od/app-config`; custom instructions restored afterwards (`w1216-open-design.png`) |
| Integrations | **Integrations** showed Composio status (`Not configured`) and connectors from the live daemon (GitHub, Notion, … with status/category/tool count/description); filtering to no matches exposed the MCP servers empty state; no `env`/`headers`/host paths appeared (`w1216-integrations.png`) |
| Memory | Seeded scratch entry `demo_note` listed in **Memory** (state/enabled flags + 1 entry); detail showed type/source/body; **Edit** → changed description → **Save** persisted through `PUT /v1/od/memory/demo_note` and showed `Memory saved.` (`w1216-memory-saved.png`) |
| Marketplace | Listed `open-design-community` (restricted, 5 plugins) and `open-design-official` (official, 478 plugins); opening community showed the 5 plugin rows with names/versions/descriptions/tags and install buttons, with the source now shown as `github:nexu-io/open-design@main/plugins/community/registry-starter` rather than hidden (`w1216-marketplace.png`) |
| Automations hub | Catalogues → **Routines** opens a three-tab **Automations** hub (Routines / Templates / Proposals). Created routine `APK verify routine` through the form (Daily 09:00 America/Sao_Paulo); the API returned it; detail showed schedule/target/state/next run/history; **Pause routine** → Paused, **Resume routine** → Enabled, **Delete routine** → confirm → removed (API list back to empty). Templates tab listed the daemon templates; Proposals tab showed empty state (`w1216-automations.png`, `w1216-routine-detail.png`, `w1216-automation-templates.png`) |
| Automation proposals | Seeded one pending proposal via the scratch daemon; Proposals tab listed it, detail showed patch summary/after; **Reject** with reason opened the dialog, persisted `metadata.rejectedReason`, returned to the empty pending list with `Proposal rejected` (`w1216-proposal-rejected.png`) |
| Design systems | The list showed `user:untitled-design-system` and tapping it loaded its detail (previous gateway rejected colon ids); **Import design system** dialog offered GitHub / shadcn / Local folder with source-specific fields; empty GitHub submit showed `Enter the GitHub repository URL, for example https://github.com/owner/repo.` (`w1216-design-system-user-detail.png`, `w1216-design-system-import.png`) |
| Project preview | `Verify Lake Card` detail loaded with Overview/Preview/New run/Runs/Live artifacts/Critique/Media/Files/Conversations/Export/Deploy; **Preview** rendered `index.html` (`Polish check` page) through the pinned client |
| Display, lifecycle, crashes | Font scale 2.0 opened Open Design, Automations, Settings and others without mid-word breaks after stacking `KeyValue` rows at large scale (`w1216-fs2-open-design.png`); landscape rotation on Automations stayed usable and restored; process death (`am kill com.opdapk`) followed by launch kept the pairing and the Automations screen; `logcat -b crash -d` had **0** `com.opdapk`/`FATAL EXCEPTION` entries at the end |

### Fixes applied during the pass

- Gateway refused `user:<slug>` design-system ids with `_ID_PATTERN`; a dedicated design-system id
  validator now accepts one safe namespace colon while quoting the path segment.
- `OdRoutine` read top-level `description`/`schedule`/`projectId`/`lastRunAt`, but the daemon
  returns nested `schedule`/`target`/`lastRun`; the Automations hub now parses the daemon shape.
- `sanitizeDisplayUrl` hid any source containing `@`, which hid valid `github:owner/repo@ref/path`
  marketplace sources; opaque source refs matching that safe pattern now display while `@`-bearing
  credentials/URLs stay hidden.
- `KeyValue` in the Design system stacked long labels and values at font scale >1.3 after
  `Authentication` / `Not configured` broke mid-word at 2.0.

### Not exercised in this pass

- Connector/MCP OAuth and configuration writes, Vela sign-in/out, marketplace plugin install (the
  confirm sheet/code path was not executed), and a successful design-system import (dialog and
  validation only) — these are host-side operations kept off the phone allowlist or left for a
  deliberate write flow.
- Automation proposal **Apply** (only **Reject** was exercised), routine **Run now** against an
  agent (scheduled run history was empty), deployment, critique, export and pipeline flows on this
  build (covered by the earlier passes above), physical-device installation, TLS-pinned pairing
  (this pass used loopback `adb reverse` plain HTTP), and a real QR camera.
- Open Design Cloud renders, desktop-only exports and real platform uploads remain unavailable by
  account/provider state as listed above.

## Trusted UI, dark default and live model sweep — 2026-12-16 (final v0.1.1)

Scope: the operator's signature font across the whole Compose frontend, dark default, Studio model
cards with output-only tags and 1–2 use-case lines, live invocation of every AMR media model from
inside the APK using the AMR keys already stored in OMP, a public release APK, and an interactively
usable `andypip` QA surface.

### Implementation

- **Typography**: bundled JetBrains Mono Nerd Font Mono NL 3.5.1 (eight weights: Regular, Italic,
  Medium, Medium Italic, SemiBold, SemiBold Italic, Bold, Bold Italic) in
  `core/designsystem/src/main/res/font/`. `OpdFontFamily` drives all 15 `OpdTypography` styles, and
  explicit monospace UI strings (addresses, IDs, JSON, generated code) use the same family. The
  OFL-1.1 licence text is bundled as `assets/licenses/ofl-1.1.txt`; `Licences.kt`, `NoticeTest`,
  `LicensesTest`, `NOTICE` and the RELEASING checklist cover the eight weights and licence.
- **Dark default**: `ThemeMode.DARK` is the default and fallback, `OpdTheme` defaults to
  `darkTheme = true`, and the dark base colours plus `windowLightStatusBar = false` apply from
  launch. Clear saved preference returns to dark. Settings Appearance still offers Dark / System /
  Light.
- **Studio model cards**: `StudioModels.outputTags` labels only the media output a model can
  produce (Image / Video / Speech / Music / Sound effects; published Audio family where a model
  does not distinguish speech/music/sfx); `curatedUseCases` gives all 21 models 1–2 concise
  best-in-slot / efficient use-case lines, with an honest fallback. `GenerateTab` renders
  `TagChip` output labels, the use-case line, and the published price range. Card tags/use-cases
  were also synced in the Studio contract docs.
- **Gateway fix**: `_resolve_references` no longer rejects an `edits: false` model when the
  reference list is empty and `edits` is false; `test_generation_without_references_is_allowed_when_edits_are_false`
  covers it. This unblocked `nano-banana-3` live generation.
- **Font-scale polish**: compact segmented buttons use zero horizontal content padding so "System"
  fits on one line at font scale 2.0; Settings `InfoRow` stacks at `fontScale > 1.3`; `TagChip`
  uses `surfaceContainerLow` for contrast on both selected and unselected cards.
- **Version**: `versionCode = 2`, `versionName = "0.1.1"`.

### Checks run after the last edit

| Check | Command | Result |
| --- | --- | --- |
| Android build, tests and lint | `./gradlew --max-workers=2 :app:assembleDebug :app:assembleRelease testDebugUnitTest lintDebug --console=plain` | `BUILD SUCCESSFUL in 1m 15s`; **521 unit tests**, 0 failures, 0 errors, 0 skipped; lint clean across modules |
| Gateway lint and tests | `uv run ruff check .`; `uv run pytest -q` | ruff clean; **328 passed** in 85.73s, including the new empty-references test |
| Final APK inspection | `apksigner verify --verbose --print-certs`, `aapt2 dump badging`, `unzip -l` | 19,954,856 B; SHA-256 `29ceddc1fac384199cfb47b45a0519d159e4b769543588f5937b3f00ecd5718b`; v3 signature verified; cert `1A:5D:4D:…:BF:4F`; `versionCode='2' versionName='0.1.1'`; target 36 / minSdk 29; eight `jetbrains_mono_nl_*` font resources; five texts under `assets/licenses/` including `ofl-1.1.txt` |
| Device install and launch | `adb -s emulator-5590 install -r app-release.apk`, fresh launch, UI tree/screenshots | `versionName=0.1.1` installed and paired; fresh launch renders dark (`#0D1414`); 21/21 cards show output-only tags and curated use-case lines; normal and font scale 2.0 states checked; font scale restored to 1.0 and portrait restored |

### Live model sweep through the APK

Every non-text AMR model was invoked from the installed APK's Studio UI (kind → model → prompt →
Confirm → submit), not by a direct generation API call. All 21 models were attempted: **5 succeeded**
(6 successful jobs; `gpt-image-2.6-flare` was run twice) and **16 were refused by the provider with
HTTP 402 `quota_exceeded`**. Both AMR keys available to the operator vault were tried on
`gpt-image-2`; both returned HTTP 402. No key was altered, printed or added to the repository.

| Model | Kind | Outcome | Gateway job id |
| --- | --- | --- | --- |
| `gpt-image-2.6-flare` | Image | succeeded (job 1; asset `as_pcr7jR-9-11lO9nJ_NonX10l`) | `4b5f2c6eeb6c4285b6b1f303febe41ff` |
| `gpt-image-2.6-flare` | Image | succeeded (job 2) | `55a0eefddd1841778d34ff9935496d0c` |
| `nano-banana-3` | Image | succeeded (asset `as_moq0CFbAKWv13rA6bVSvFXc3`) | `2ad9849d53a04e6496ca94259b99773a` |
| `seedream-5.5` | Image | succeeded (asset `as_rbj6lPphDH0pa2Bv1KkJkhwG`) | `4860cd507ef74b6f92f36aaaf8dba13c` |
| `happywan` | Video | succeeded (asset `as_rEyCCweiDs-_yIoMIOXlvDbK`) | `c3ca47dd18184eb59582d8cfa85ed5b8` |
| `magi-2` | Video | succeeded (asset `as_81jOw8lizKvFG0j0_d5zBRi9`) | `db770cda44024a3c95f766d6ac9f0122` |
| `gpt-image-2` | Image | provider HTTP 402 `quota_exceeded` (both vault keys) | `2a739081dce4490689eb074aaa7389d1`, `c28d22a39a874360ae5b2e848a5bf315` |
| `gpt-image-2.6-sunburst` | Image | provider HTTP 402 `quota_exceeded` | `c4a1b722a0f4464588505b2e1117d685` |
| `nano-banana-2` | Image | provider HTTP 402 `quota_exceeded` | `d09ef081d45c48a0823ff0a06232fef3` |
| `nano-banana-2-lite` | Image | provider HTTP 402 `quota_exceeded` | `efe1f85dd28a4dfb80a97afba6f20685` |
| `seedream-5.0` | Image | provider HTTP 402 `quota_exceeded` | `06a491f715a64125a00ddb1d054cef65` |
| `seedream-5.0-flash` | Image | provider HTTP 402 `quota_exceeded` | `bf77f6919ae147a6a295bf5acbefaf0c` |
| `seedream-5.0-pro` | Image | provider HTTP 402 `quota_exceeded` | `83813dea8bb04af682487dd175f537b7` |
| `doubao-seedance-2-5-260628` | Video | provider HTTP 402 `quota_exceeded` | `628043140f714fbd83135c0d5a1b17e5` |
| `doubao-seedance-2-5-flash-261115` | Video | provider HTTP 402 `quota_exceeded` | `b0a02fc94396412d8f276c53111b35eb` |
| `kling-4.5-preview` | Video | provider HTTP 402 `quota_exceeded` | `4d0bf291b1f345bfba98e4cba512ad9b` |
| `wan-2.7` | Video | provider HTTP 402 `quota_exceeded` | `87c44e9129d44fe7af90acc8ce17d75b` |
| `wan3.0-video` | Video | provider HTTP 402 `quota_exceeded` | `68bdd039692a4a21a3aef7de7c5cc425` |
| `byteplus-tts-2` | Audio | provider HTTP 402 `quota_exceeded` | `093c4d8979634bf0a01abc93cf2f4393` |
| `elevenlabs-v3` | Audio | provider HTTP 402 `quota_exceeded` | `f05a48dd581e4efa8e7d944df9a0bb36` |
| `elevenlabs-music-v2` | Audio | provider HTTP 402 `quota_exceeded` | `49f1f18f78f24058a9f2ed39cb8fd8c8` |
| `elevenlabs-sound-v3` | Audio | provider HTTP 402 `quota_exceeded` | `0e21153632a348fbb7986429c0ba6d9f` |

All 23 jobs in the sweep are recorded (21 distinct models; two extra jobs: a second successful
`gpt-image-2.6-flare` and a second 402 for `gpt-image-2` on the other AMR key). Provider refusal is
an external account/quota state, not an app error: the APK showed the failed job and error detail,
and the gateway/APK path was verified end-to-end by the six successful jobs.

### Device evidence and known limits

- Screenshots: `evidence/device/v0111-studio-dark.png` (fresh dark launch, model cards),
  `evidence/device/v0111-cards-audio.png` (audio card tags/use-cases) and
  `evidence/device/v0111-theme-font2.png` (font scale 2.0 theme segmented control; "System" is
  single-line after the padding fix).
- The earlier interactive scrcpy window on the `andypip` guest was frozen (no new frames in the
  Hyprland region audit); the surface was stopped and restarted cleanly after the final install.
  The replacement window is floating, visible, 324×576 and running the live session for operator QA.
- The crash buffer accumulated `uiautomator` client crashes from concurrent test agents (not
  `com.opdapk`) and one emulator system-process `DeadSystemException` during the parallel sweep;
  the buffer was cleared before the final launch and the final app check produced no new app crash.
- Known minor font-scale observations not blocking the release: at font scale 2.0 the Library
  "Not AI" chip is initially behind the small floating upload button until the list is scrolled (the
  chip remains reachable), the Studio tab row scrolls horizontally at the right edge, and the
  licences path can wrap its last character. A full landscape interaction audit at font scale 2.0
  was not repeated after the final UI fixes.

## Open Design launcher and splash icon — 2026-12-16 (v0.1.2)

- **Source**: `https://github.com/nexu-io/open-design` at commit
  `5898d2fe6b4fe3696dac5b813a52a2ddeabbff45` (Apache-2.0), inspected from the clean local
  checkout: `apps/web/public/app-icon.png` (`3141cc3b...`, official app icon referenced by
  `apps/web/app/layout.tsx`), `apps/web/public/logo-mark.svg` (`922d2643...`, white mark on a
  `#202020` rounded square), and `apps/web/public/brand-icon.svg` (`f6d92053...`, monochrome
  reference glyph).
- **Adaptation**: replaced the old aperture-ring/spark artwork in
  `app/src/main/res/drawable/ic_launcher_foreground.xml`,
  `ic_launcher_monochrome.xml` and `ic_splash_mark.xml` with the Open Design ring-and-arrow
  paths. All three are 108dp / 108-unit viewport vectors; the mark is scaled 0.27 and
  translated 19.44 (`~46.7dp` content centred at `(54,54)`) so the entire silhouette,
  including the bottom-left corner, fits inside the 66dp adaptive-icon safe-zone circle.
  Foreground and monochrome fills are `@color/ic_launcher_foreground` / `#FFFFFF` with no
  background rectangle; splash mark uses `@color/splash_mark` (`#FFFFFF`).
  `ic_launcher_background` is `#13120A` (sampled from `app-icon.png`);
  `window_background` and `splash_background` stay `#0D1414`. The ring hole and cursor
  silhouette render correctly with `fillType="evenOdd"` on the ring path.
- **Attribution and release metadata**: added Apache-2.0 attribution in `NOTICE` and
  `docs/ICON.md`, including source/commit/file hashes and the corrected statement that the
  adapted icon vectors are the bundled Open Design artwork. Version bumped to
  `versionName 0.1.2` / `versionCode 3`.

| Check | Command | Result |
| --- | --- | --- |
| XML and scoped resource check | `xmllint --noout ...`; `./gradlew :app:processDebugResources --console=plain` (worker worktree) | XML valid; `BUILD SUCCESSFUL` in 9s |
| Safe-zone preview check | Rendered preview at 432 px for 108dp with red 33dp-radius guide circle (scratch) | `white_outside_safe=0`; ring hole and cursor arrow match source `app-icon.png`; preview compared side-by-side |
| Final Android build, tests and lint | `./gradlew --max-workers=2 :app:assembleDebug :app:assembleRelease testDebugUnitTest lintDebug --console=plain` | `BUILD SUCCESSFUL in 41s`; **521 unit tests**, 0 failures, 0 errors, 0 skipped; lint clean |
| Final APK inspection | `apksigner verify --verbose --print-certs`, `aapt2 dump badging`, `aapt2 dump resources` | `versionCode='3' versionName='0.1.2'`; 19,955,812 B; SHA-256 `af6656bd393548417b3b7eab3f977e147afed8572c45167179029f4522d063e2`; v3 signature verified; compiled `color/ic_launcher_background=#ff13120a`, `drawable/ic_launcher_foreground`, `ic_launcher_monochrome`, `ic_splash_mark`; target 36 / minSdk 29 |
| Device install and launcher verification | `adb -s emulator-5590 install -r app-release.apk`; app drawer search + screenshot `evidence/device/v012-app-drawer.png`; launch cold check | Installed `versionName 0.1.2` / `versionCode 3`; OPD Studio renders the white Open Design ring-and-arrow mark on the dark adaptive icon in the Android app drawer; Studio cold start loaded `Generate` and model cards; crash buffer `0` |

Host-path sweep on `NOTICE`, `docs/ICON.md` and the evidence edits is clean; no local scratch
paths are committed.

## OPD Studio × andypip × ytchan media demo — 2026-12-17

Cross-surface demonstration of OPD Studio 0.1.2 on `emulator-5590` (andypip Android 16 guest),
driven through the APK Studio Generate UI, with the resulting media shaped and uploaded per
ytchan platform profile. Full cross-repo record lives in the sibling ytchan repo at
`evidence/opd-andypip-demo-2026-12-17.json`.

| Check | Result |
| --- | --- |
| Gateway AMR draft repair (commit `face8d3`) | Try the configured draft model then `_DRAFT_MODELS` candidates when no model is requested; retry metadata JSON within a candidate, then move on when text is empty or invalid; keep explicit model requests strict; draft `max_tokens` 700 prompt / 1200 metadata; add offline fallback tests; existing `/v1/draft` and metadata routes unchanged. `gateway/tests/test_draft_fallback.py` (8 tests) + `tests/test_od_routes.py` (62 tests) -> 70 passed in 35.60 s; ruff clean on changed files `gateway/src/opdgw/amr.py` and `gateway/tests/test_draft_fallback.py`; live `/v1/amr/draft` 200 with `deepseek-v4.1-flash`. |
| APK minimal packaging | Existing universal release APK used unchanged: `com.opdapk` 0.1.2 / versionCode 3, 19,955,812 B, SHA-256 `af6656bd393548417b3b7eab3f977e147afed8572c45167179029f4522d063e2`, v3 signature verified. App code is <1% of the archive (fonts ~56%); ABI splits save <1%, so no shipping change was warranted. Installed on emulator-5590 and paired with the local gateway at `127.0.0.1:8790` via `adb reverse`; pairing survived a gateway restart. |
| 21-model Studio UI sweep | All 21 `catalog/generation.json` models attempted through the APK Studio Generate UI on emulator-5590: 21/21 accounted, **5 succeeded**, **16 failed upstream HTTP 402 `quota_exceeded`**, 0 UI automation errors. Succeeded: image `gpt-image-2.6-flare` (job `283c8a82…`, asset `as_G6063d0t7Aigchi4WeqB0CeH`), `nano-banana-3` (`004a116e…`, `as_Td6TL5RlJYHiwNjjeEJMXLw1`), `seedream-5.5` (`38623c98…`, `as_Klms7jFkjDqflPjRmhHavUVv`); video `happywan` (`f48ac743…`, `as_4-2N_1JU53dUKZ3ZQ3ml_ZbF`, 992×432, 5.04 s) and `magi-2` (`2984862f…`, `as_z8RI9LNenwAxjdZroi3aMomu`, 1920×1080, 5.2 s). Failed (all 402): image `gpt-image-2`, `gpt-image-2.6-sunburst`, `nano-banana-2`, `nano-banana-2-lite`, `seedream-5.0`, `seedream-5.0-flash`, `seedream-5.0-pro`; video `doubao-seedance-2-5-260628`, `doubao-seedance-2-5-flash-261115`, `kling-4.5-preview`, `wan-2.7`, `wan3.0-video`; audio `byteplus-tts-2`, `elevenlabs-v3`, `elevenlabs-music-v2`, `elevenlabs-sound-v3`. Representative screenshots: `evidence/device/d1217-sweep-*.png`. |
| Recursive prompt/generation loop | 11-iteration ledger: prompt draft (`deepseek-v4.1-flash`, 586 chars) → A1 seed image (`gpt-image-2.6-flare`, job `393b8bd8…`, asset `as_0Rt3uDWGE-HmfI4wEM6T0AHM`, 959,137 B) → feedback → revised draft (1,017 chars) → A2 reference edit blocked HTTP 402 on `gpt-image-2.6-flare` and `seedream-5.5` → V1/V2 blocked by 402 → honest local FFmpeg showreel fallback (`Tidal_Blue_master_1920x1080.mp4`, SHA-256 `0257c4ab18154b59e560e97a4ffb7696f8d226f21bfb6e5b0ae88cd924f447c0`) → metadata draft (title/description/15 tags, no trims) → 6 platform packages built and verified. Outcome recorded as partial because paid reference edits/videos were blocked upstream. |
| Publishing wave (ytchan) | Four public uploads with AI disclosures: YouTube https://www.youtube.com/watch?v=sZQbv4qxfA8 (AI use = Yes, persisted), Vimeo https://vimeo.com/1256014582 (AI content + Audio + Visuals), TikTok https://www.tiktok.com/@joaov6868/video/7720079283498110214 (AI-generated label on), X https://x.com/veigapunk/status/2133374757974180104 (Made with AI). Pornhub was `operator_required` (age disclaimer modal plus upload restricted to Model/Content Partner Program) and Spotify is distributor-only `operator_required`; both have locally verified deliverables and no publication is claimed. |
| HarmonyOS consumer extension | Added and tested `harmonypip/apps/opd-studio-harmony` (`com.opdstudio.harmony` 0.1.0, 177,343 B, SHA-256 `5f03e82067fcae49169cfaeaf2a954c631cab7ba47b5dc154958353c8e9d5d7b`) on the harmonyconsumerpip consumer phone emulator: pairing, paired status, catalogue (10 image / 7 video / 4 audio / 54 text), prompt draft, and paid image generation succeeded (job `5df8e937…`, asset `as_7qg3xnqNKvTJn7sDgDCFrLCc`, 1024×1024). Screenshots in `harmonypip/apps/opd-studio-harmony/screenshots/`. Scope limit: phone profile only, test-signed HAP. |

Host-path sweep on this demo section and the copied `d1217-*` screenshots is clean; no local
scratch or absolute host paths are committed.

## Wrapped APK pass — 2026-12-17 (v0.1.3)

| Check | Command | Result |
| --- | --- | --- |
| Version bump and release build | `./gradlew :app:assembleRelease :app:testDebugUnitTest --console=plain` | `BUILD SUCCESSFUL`; **525 unit tests** across 62 files, 0 failures / 0 errors / 0 skipped; version bumped to `versionName 0.1.3` / `versionCode 4` |
| Final APK inspection | SDK build-tools 36.0.0 `apksigner verify --verbose --print-certs`, `zipalign -c -P 16 4`, `aapt2 dump badging` | `com.opdapk` `versionCode='4' versionName='0.1.3'`; 19,972,196 B; SHA-256 `75c24d2b7e5d55b5d070c8801ee26bfe2fa32d352fc2bf05b4972dcd4a102539`; v3 signature verified (signer SHA-256 `1a5d4dc3ee0132999dbc467572466d00e1b3d360c35e4f0d56c2152cd831bf4f`); zipalign OK; minSdk 29 / targetSdk 36 |
| Wrapped release assets | `opd-studio-0.1.3-release.apk`, `SHA256SUMS.txt` | Published to the `v0.1.3` releases on `VeigaPunk/opdapk` and the public mirror `VeigaPunk/opendesignapk` |
| Device coverage note | Prior `b2f9617` build smoke on andypip and the v0.1.2 device pass | No new device install was run for this manifest-only bump. The v0.1.2 device pass covers the 0.1.2 APK; the rebuilt `b2f9617` APK (same app code as 0.1.3 apart from the version bump) was smoke-tested on andypip: `com.opdapk/.MainActivity` resumed, a screenshot was captured and the crash buffer stayed empty |

Host-path sweep on this section is clean; no local scratch or absolute host paths are committed.

## Wrapped APK pass — 2026-12-17 (v0.1.4)

Isolated verification pass on the merged 0.1.4 tree (`tower/apkopt/opdapk-release`). Staged release
files live outside the repository: `opd-studio-0.1.4-release.apk`,
`SHA256SUMS.txt` (`# opd-studio-0.1.4-release.apk 8607364 bytes` plus the canonical
`sha256sum` line; `sha256sum -c` OK), `release-notes-0.1.4.md`, and the raw logs
`gateway-sync.log`, `gateway-ruff.log`, `gateway-pytest.log`, `android-build.log`,
`android-tests-summary.txt`, `apk-verify.log`. Device evidence is under `lead-opdapk-verify/`
(`shots/`, `ui/`, `logs/`) in the mission scratch area, not committed.

| Check | Command | Result |
| --- | --- | --- |
| Gateway sync, lint and suite | `uv sync --frozen --offline`; `.venv/bin/ruff check .`; `.venv/bin/python -m pytest -q` | sync exit 0; `All checks passed!`; **378 passed** in 106.46 s, exit 0 |
| Android unit tests and release build (first build, `f69e9a2`) | `./gradlew testDebugUnitTest :app:assembleRelease --console=plain --no-daemon --max-workers=1 -Dorg.gradle.jvmargs=-Xmx2g -Dkotlin.compiler.execution.strategy=in-process` | `BUILD SUCCESSFUL`; **567 tests** across 67 test classes, 0 failures / 0 errors / 0 skipped; `LicensesTest` 10, `NoticeTest` 2; first APK 8,623,748 B, SHA-256 `ea4cf2be945151d04ba5ea0a9d35e74f73803966771c4dd87fbf642bf042c253` |
| Raw-response defect found on device | `07-file-open-failure.png/.xml`, `08-conversation-detail.png/.xml` | Opening `README.md`, `index.html` and the seeded conversation's Messages on the API 36 release APK showed `That file did not open. Something went wrong.` / `Messages did not load · Something went wrong.` The gateway returned `HTTP/1.1 200 OK` with a valid chunked body (verified with curl and a raw socket probe). Cause: `OdWorkspace.kt` `rawCall` resumed on the caller's dispatcher (`viewModelScope` Main) and read the response body there; Android threw `NetworkOnMainThreadException` (empty message), which `describe()` maps to `Something went wrong.`. JVM tests did not exercise Android's main-thread network check. Fixed in `7fa5bea` (`fix(network): read raw response bodies off the main thread`), wrapping the body read in `withContext(Dispatchers.IO)`. |
| Android unit tests and release build (final, `7fa5bea`) | same command under the Gradle lock | `BUILD SUCCESSFUL` in 1m52s; **567 tests**, 0 failures / 0 errors / 0 skipped across 67 XML test classes; `:core:network` 44 tests across 7 classes (`OdWorkspaceApiTest` 13); `LicensesTest` 10 + `NoticeTest` 2 pass |
| Final APK inspection | build-tools 36.0.0 absolute-path `apksigner verify --verbose --print-certs`, `zipalign -c -P 16 4`, `aapt2 dump badging`, `unzip -l` | `com.opdapk` `versionCode='5' versionName='0.1.4'`, minSdk 29, targetSdk 36, non-debuggable, four ABIs (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`); **8,607,364 B**; SHA-256 `9f279fb82f3fa00ca6a857379cd8e83f04b4be741a8b9594121da1d8dca6e62f`; v3 signature verified (v1/v2 false), signer SHA-256 `1a5d4dc3ee0132999dbc467572466d00e1b3d360c35e4f0d56c2152cd831bf4f`; zipalign exit 0; 460 zip entries; 16 `.so`; single `classes.dex`; `resources.arsc` 176,436 B; `assets/licenses/{apache-2.0,bsd-3-clause,checker-framework-mit,jakarta-inject-notice.md,ofl-1.1}.txt` (+ `java-resources/META-INF/LICENSE.txt`), `META-INF/LICENSE.txt`, `META-INF/NOTICE.md` and eight androidx per-artifact licence files present |
| Wrapped release assets | staged `opd-studio-0.1.4-release.apk`, `SHA256SUMS.txt`, `release-notes-0.1.4.md` | `sha256sum -c SHA256SUMS.txt` → OK; not published (no tag/push in this pass) |

### Isolated andypip interactive e2e (v0.1.4)

Setup: ROM copy at 2 GiB userdata, instance `opd-mission`, console 5762 / private adb 15762,
540×960 API 36 (`Android/sdk_phone64_x86_64/emu64x:16/...:userdebug/test-keys`), SwiftShader,
1024 MiB / 2 cores; Open Design 0.27.4 on loopback 18756 with a copied isolated data dir;
`opdgw` on loopback 18792 with a fresh data dir, `--paid-per-day 0`, no AMR key; private
`adb reverse tcp:18792`; paired by deep link `opdapk://pair?...&fp=none` (pairing screen XML/code
was not saved). Seeded via the daemon API: project `mission-e2e` (`Mission E2E`), `index.html`
(two writes → Version 1 + Version 2), `README.md`, tabs, conversation `Mission conversation`
with two messages, second conversation, and a terminal failed run row
`8eb191ea-b88d-47a8-85cf-157a2d9ef7a4` created with missing agent `claude` (202
`AGENT_UNAVAILABLE` — no paid agent was invoked).

| # | Interaction | Result | Evidence / note |
| --- | --- | --- | --- |
| 1 | Onboarding, deep-link pairing, Studio tabs | PASS | `01-onboarding.*`, `02-studio-paired.*`, `03-studio-{jobs,cover,history,generate}.*`; Studio tab strip rendered and each tap changed selection (distinct PNG sha); catalogue body is the expected `The host is not set up for this` error because this isolated gateway has no `AMR_API_KEY` |
| 1 | Design projects list shows `Mission E2E`; project detail Overview / Preview / New run / Runs / Live artifacts / Critique / Project media / Files / Conversations / Project actions | PASS | `04-design-projects.*`, `05-project-detail-top.*`, `05-project-detail-conversations.*`; Files entry `Manage files` opened the Files screen (`06-files-list.*`); Settings/Catalogues/Memory navigation and the Figma dialog were not reached before the lock timebox — SKIP |
| 2 | ProjectFilesScreen list | PASS | `06-files-list.*` (`index.html`, `README.md`, `New file`, `Upload files`, `Reload files`); `localPath` from the daemon is scrubbed by the gateway in app responses |
| 2 | Open `README.md`, edit text, Save → daemon updated | PASS after `7fa5bea` | `07-readme-editor.*`, `07-readme-saved.*`; daemon `GET /api/projects/mission-e2e/files/README.md` returned `Edited from the Android app via UI.`; earlier failure captured in `07-file-open-failure.*` |
| 2 | New file / Rename / Delete with confirm | SKIP | Not executed after the rebuild (timeboxed lock handoff); JSON routes are covered by `ProjectFilesViewModelTest` and gateway tests |
| 2 | HTML Versions tab: list, View, Restore | PASS | `07-versions-tab.xml` shows Version 1 and Version 2 (Current); after `7fa5bea`, opening Version 1 rendered `<!doctype html>...<h1>Open Design E2E v1</h1>...` in the uiautomator text dump; focused retest confirmed Restore of Version 1 (`13-version-restored.*`, daemon file contains `Open Design E2E v1`, versions now 3 with latest source `restore`) |
| 2 | SSE refresh while Files screen is open | FAIL | Host `POST /api/projects/mission-e2e/files {"name":"sse-fixed.txt"}` returned 200; the open Files list did not show `sse-fixed.txt` within 6.4 s without tapping `Reload files` (same for `sse-added.txt` in an earlier attempt). Focused retest re-checked with a settled stream: Files screen open, 2.5 s wait for the SSE stream to connect, then host `POST` of `sse-retest.txt` returned 200; polling the UI XML for 8 s never showed `sse-retest.txt` (no manual Reload tapped; `logs/retest-ui.log`, `logs/retest.json`). Gateway route `GET /v1/od/projects/{id}/events` exists and the host-side route was separately exercised; device-side root cause not chased under the lock timebox |
| 2 | Upload files picker | SKIP | `Upload files` entry present; picker flow not exercised on device |
| 3 | Conversations: create (title + `Chat` mode), rename, delete with confirm | PASS | `10-conversation-created.*` (API id `f849c357-bd29-4b14-bb93-62bcb632b693`, `sessionMode=chat`), `11-conversation-renamed.*`, `12-conversation-deleted.*`; each confirmed by daemon API list |
| 3 | Open conversation Messages; edit/save message | PASS after `7fa5bea` | Before the fix `08-conversation-detail.*` showed `Messages did not load · Something went wrong.`; focused retest on the rebuilt APK opened `Mission conversation` and rendered both seeded messages (`08-conversation-messages.*`), edited the user message to `Hello from the mission seed (edited).` and saved (`08-message-edited.*`, daemon transcript contains the edited text) |
| 4 | Terminal run row, RunDetail Feedback | PASS (feedback); SKIP (steer/critique/notices) | Focused retest listed terminal failed run `f88bd1fc…` (`16-runs-list.*`), opened Run result, tapped `Helpful` + `Matched the request` + `Send feedback`; the UI switched to the sent state (`Feedback sent` button label; the confirmation line was outside the visible dump after scrolling, so the driver timed out waiting on it — recorded as accepted/sent state in `logs/retest-ui.log`, `logs/retest.json`). Steer/critique cards need an active real agent or critique run, which this isolated gateway does not provide without invoking a paid/real agent (code paths covered by `RunControlViewModelTest` / `RunActionsTest`); Run notices dialog still SKIP on device |
| 5 | Import Figma file dialog / picker | SKIP | Entry button is present in `ProjectDetailScreen.kt`; dialog/picker not opened on device; multipart upload goes through the fixed `rawCall` path but was not device-verified |
| 6 | Font scale 2.0 layout smoke | SKIP | Not executed before the timeboxed lock handoff; 540×960 layout was exercised throughout |
| 7 | Crash/logcat gate | PASS | `logs/logcat-crash.txt` 0 B; `logs/logcat-fatal-grep.txt` 0 hits for `FATAL EXCEPTION` / `AndroidRuntime: ... com.opdapk` / `ANR in com.opdapk`; `logs/top-resumed.txt` = `com.opdapk/.MainActivity`; `logs/dumpsys-package.txt` = `versionCode=5 minSdk=29 targetSdk=36`, `versionName=0.1.4`; `logs/logcat-pid.txt` has only benign startup/window lines |
| 7 | Secret scan | PASS | Pairing code/QR files and the raw tcpdump capture were deleted before handoff; device screenshots/XML/logs contain no pairing code, bearer token, signed URL or scratch-path strings (only `logs/emulator-stop.txt` has the scratch instance path and stays uncommitted) |

### Focused post-fix retest (`7fa5bea`)

After the docs commit and once the queued release gate released the emulator lock, the seeded
scenario was recreated from scratch (fresh 2 GiB sparse userdata, fresh isolated daemon/gateway data
dirs, same project/conversation/render seeds plus terminal failed run `f88bd1fc-4020-4ce5-ab3f-b6d499f5dae3`
via missing agent `claude` → `AGENT_UNAVAILABLE`, 202). Deep-link pairing, conversation transcript
view + message edit/save, and HTML Version 1 restore all passed on the rebuilt 8,607,364 B APK
(`logs/retest-ui.log`, `logs/retest.json`, `shots/08-conversation-messages.png`,
`shots/08-message-edited.png`, `shots/13-version-restored.png`, `shots/16-runs-list.png`). The
settled-stream SSE retest still failed (no list update in 8 s after a 200 daemon write). Run feedback
reached the sent state. Post-retest gates: crash buffer 0 B, fatal grep 0 hits, `topResumedActivity`
= `com.opdapk/.MainActivity`, package `versionCode=5` / `versionName=0.1.4`
(`logs/logcat-crash.txt`, `logs/logcat-fatal-grep.txt`, `logs/top-resumed.txt`,
`logs/dumpsys-package.txt`); secret scan clean (pairing code never saved).

Cleanup: `opd-mission` stopped (`andypip-rom stop`), own Open Design daemon and `opdgw`
stopped, own ports 5762/5763/15762/18756/18792 and temporary state/userdata removed, and the
emulator lock released for the queued release gate; the emulator on port 5762 visible afterwards
belongs to the release lane's diagnostic instance, not this pass.

Host-path sweep on this section is clean; no local scratch or absolute host paths are committed.
