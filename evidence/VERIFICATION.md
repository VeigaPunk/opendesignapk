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
| Release APK contents | `META-INF/LICENSE.txt` (checker-qual MIT, 1,126 B) and `META-INF/NOTICE.md` (jakarta.inject, 1,074 B) present, plus `assets/licenses/{apache-2.0,bsd-3-clause,checker-framework-mit,jakarta-inject-notice}` and `PublicSuffixDatabase.list` |
| Open Design daemon | shared `b71d8cfad`; the local fix (magi-2 audio flag + failure verdict): `vitest tests/media/vela.test.ts` 46/46 |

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
