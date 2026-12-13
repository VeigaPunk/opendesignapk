# OPD Studio — pre-publication end-to-end verification

This pass checked the app, the gateway and every integration between them before the repository goes
public and before parts of it are proposed upstream. It ran on the reference host with two Android
surfaces: the `andypip` guest (rooted stock Android 16, 540×960 at 240 dpi) and an API 36 AVD
(1080×2400 at 420 dpi). Every claim below is backed by a command, a test, a log or a screenshot
produced during the pass; nothing here is inferred.

## What was run

| Item | Result |
| --- | --- |
| Gateway suite | `uv run pytest -q` → 216 passed; `uv run ruff check .` → clean |
| Gateway from a clean-room clone | `git archive` of the branch plus a sibling `trndsttr-media` checkout → `uv sync --locked` ok, 216 passed, ruff clean |
| Gateway install | `uv tool install .` → `opdgw 0.1.0` |
| Live gateway harness | `gateway/scripts/e2e.py`: free run 207 passed / 0 failed; paid run 214 passed / 0 failed (one data-dependent skip when no design run exists to stream); the stub-daemon test passes when run with `OPDGW_OD_RUNTIME` set |
| Route coverage | harness route table: every gateway route called for real at least once; 61 explicit Open Design registrations pinned by a test |
| Android | `:app:assembleDebug :app:assembleRelease testDebugUnitTest lintDebug` → BUILD SUCCESSFUL; 284 unit tests, 0 failures, 0 errors |
| Release APK contents | `META-INF/LICENSE.txt` (checker-qual MIT, 1,126 B) and `META-INF/NOTICE.md` (jakarta.inject, 1,074 B) present, plus `assets/licenses/{apache-2.0,bsd-3-clause,checker-framework-mit,jakarta-inject-notice}` and `PublicSuffixDatabase.list` |
| Open Design daemon | shared `b71d8cfad`; fixed `4d7ffdb8f` of `tower/e2e/od` (magi-2 audio flag + failure verdict): `vitest tests/media/vela.test.ts` 46/46 |

## Integrations verified live

| Integration | Evidence |
| --- | --- |
| Pairing: deep link, manual entry, single-use code, rate limit, certificate fingerprint echo | harness pairing tests; device deep-link run with the address and code prefilled |
| SSE `/v1/events`: job and asset events, 15 s ping, resume by `Last-Event-ID` | harness event tests, including a live design run streamed to its `end` event |
| AMR text, image, video and audio through the gateway | paid run: `magi-2` 4 s 1080p video **succeeded** (1920×1080, 4.24 s, SHA-256 and provenance verified); image (`nano-banana-2-lite`, `seedream-5.0-flash`) and audio were refused by the provider with `insufficient_balance` and the required credits, reported as `quota_exceeded` with `detail.{providerCode,providerMessage,requiredCredits}`; no automatic retry |
| Cover compose; pipeline probe → plan → render → verify → loudness → metadata → dry-run upload | harness pipeline tests across five platforms, including a forced render/verify failure carrying `error.detail.checks`, a still image refused as a source, and the disclosure gate on upload |
| Open Design proxy: allowlist, header stripping, CSP/nosniff/no-store, preview capabilities, JSON and SSE scrubbing, exports, push, clip | harness Open Design tests, including a recursive scan of live JSON and SSE for host paths and secrets, and preview scopes that work without a bearer, stay project-bound, expire and cap at 256 |
| Open Design project media through the gateway | 409 without `confirm`, 202 with it, job tracked over SSE, terminal failure carrying the daemon's verdict and `nextStep`, and a labelled placeholder import (`placeholder: true`, `origin: od-media`, `synthetic: true`) against an isolated stub daemon; per-surface catalogue fallback with an honest note |
| Gateway TLS | harness TLS test: the fingerprint in the pairing QR equals the served leaf, plain HTTP on that listener is refused, the certificate is reused across restarts |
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

A defect found here — after switching platform, the publish step kept the previous platform's upload
surface, so a YouTube dry run went through the Vimeo-only API path — is fixed: the step now picks a
transport the platform offers and disables the action for a platform with none. The gateway side of
the same report (a YouTube API dry run naming `VIMEO_ACCESS_TOKEN`) is fixed separately.

### Still to record from the final device pass

The final pass covers the disclosure gate on upload and on the Android share sheet, the offline and
unauthorized shell states, expired and pinned-TLS pairing, the share targets, font scale 2.0 and
landscape, and a signed release smoke; its results are appended here when it finishes.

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
- QR camera pairing: the guest has no camera to point at a code.
- Open Design's `pdf`, `pptx` and `image` exports: they need the desktop renderer.

## Earlier passes

The first integrated device pass (at `460e19a`) established pairing, Studio generation, cover
compose, a Design run and export, Library, and the pipeline through an acknowledged dry run; its
follow-up fixed the defects it found. This document supersedes its counts where they differ.
