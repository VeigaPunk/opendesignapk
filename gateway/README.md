# opdgw — OPD Studio host gateway

`opdgw` is the small host-side service behind the OPD Studio Android app. It keeps every
credential on the host and gives the phone one bearer-authenticated JSON/SSE API for:

- AMR native media generation (image, video and audio) and AMR text models for metadata/prompt
  drafts,
- cover composition with local HTML templates and headless Chromium,
- the media pipeline `probe → plan → render → verify → loudness → metadata → upload` for
  YouTube, Vimeo, TikTok, X and Pornhub,
- an allowlisted proxy to a local Open Design daemon, including preview capabilities, export
  capture, project media generation and pushing a gateway asset into a project.

Open Design executes its own project media requests. Other media, composition and publishing
work is executed by the `trndsttr_media` library from the
local trndsttr-media toolchain; the gateway adds transport, job management, an asset store,
authorization and the phone-facing contract.

## Requirements

- Python 3.11 or newer, `uv`
- FFmpeg and ffprobe on `PATH`
- Chromium for cover composition (`chromium`, `chromium-browser` or `google-chrome-stable`)
- Optional: a local Open Design daemon (default `http://127.0.0.1:7456`)

## Install

From this directory (`gateway/`):

```sh
uv tool install .
```

`trndsttr-media` is a path source in `[tool.uv.sources]` (`pyproject.toml`,
`../../trndsttr-media` from this directory) and `uv` installs it editable, so the tool environment
links that checkout and library fixes are picked up without reinstalling the gateway. The checkout
must be present as a sibling of this repository.

For development:

```sh
uv sync
uv run pytest -q
uv run opdgw serve --data-dir ./opdgw-data --port 8790
```

## Run

```sh
opdgw serve                       # 127.0.0.1:8790, plain HTTP, data in ~/.local/share/opdgw
opdgw serve --port 8790 --data-dir ~/.local/share/opdgw
opdgw serve --host 0.0.0.0        # LAN bind, self-signed TLS generated on first start
```

| Flag | Default | Meaning |
| --- | --- | --- |
| `--host` | `127.0.0.1` | Bind address. Anything that is not loopback turns TLS on. |
| `--port` | `8790` | Listen port. |
| `--data-dir` | `~/.local/share/opdgw` | Database, assets, certificates. Created on first start. |
| `--tls` | `auto` | `auto` or `off`. `auto` is plain HTTP on a loopback bind and self-signed TLS otherwise; `off` forces plain HTTP and warns. |
| `--od-url` | `$OD_DAEMON_URL` or `http://127.0.0.1:7456` | Open Design daemon base URL. Plain `http://` is accepted only for a loopback host; a remote daemon must use `https://`, because proxied requests carry `OD_API_TOKEN`. |
| `--paid-per-day` | `20` | Shared cap on AMR and Open Design media submissions per UTC day. |
| `--draft-model` | `deepseek-v4.1-flash` | Text model behind `POST /v1/amr/draft`; unavailable models fall back through `gpt-6-luna` and `claude-haiku-5.5`. |

Environment variables:

| Variable | Used for |
| --- | --- |
| `AMR_API_KEY` | AMR bearer token. Never sent to the device, never logged. |
| `AMR_BASE_URL` | AMR API origin (default `https://amr-link.open-design.ai/v1`). |
| `OD_DAEMON_URL` | Open Design daemon base URL, when `--od-url` is absent. Plain `http://` is accepted only for a loopback host; a remote daemon must use `https://`. |
| `OD_API_TOKEN` | Daemon credential: Bearer except for media waits, which use HTTP Basic (`open-design` and the same token). |
| `VIMEO_ACCESS_TOKEN` | Vimeo OAuth token. An API dry run reports `token_env_present` and succeeds without it. |
| `YOUTUBE_ACCESS_TOKEN` | YouTube OAuth token with `youtube.upload` scope; the optional API client needs it even for a dry run. |

Provider settings and keys are read when a request uses them. `OD_DAEMON_URL` and `OD_API_TOKEN` are
captured at start.

## Pair a phone

Pairing mints one device token. Codes are 8 digits, valid for 10 minutes and single use. Five wrong
attempts per client address in a minute answer `401` and the sixth `429`; after 20 failed attempts
in a minute across all addresses, every attempt (a valid code included) answers `429` until the
window clears.

### Over USB (loopback HTTP)

```sh
adb reverse tcp:8790 tcp:8790
opdgw pair --url http://127.0.0.1:8790            # prints the code and a QR for the app
```

The app then talks to `http://127.0.0.1:8790` through the reverse tunnel: no TLS, no certificate
pinning, nothing exposed to the network.

### Over the LAN (self-signed TLS)

```sh
opdgw serve --host 0.0.0.0 --port 8790
opdgw pair --url https://192.0.2.10:8790           # use the host's LAN address
```

The QR carries `opdapk://pair?url=…&code=…&fp=<sha256 of the certificate DER>`. The app pins that
fingerprint, so a changed certificate is a changed fingerprint and pairing is required again.
`fp=none` marks a plain-HTTP pairing. Point the app at the address the phone can reach; the
self-signed certificate includes the host's LAN addresses as subject alternative names.

`opdgw pair` writes the code into the data directory named by `--data-dir`, so pass the same value
to `serve` when you moved it.

### Devices

`POST /v1/pair` accepts an optional `pinSha256` (the 64 hex digits from the QR) and echoes it back.
This is not a substitute for checking the certificate when connecting. `GET /v1/devices` lists
each device's name, ID, pairing time, most recent activity (`lastSeenAt`, updated at most once
per minute) and whether it made the request (`current`). `DELETE /v1/devices/{id}` revokes one.
A revoked token stops working immediately.

## API

Base path `/v1`. JSON bodies, `camelCase`, UTC ISO-8601 timestamps, opaque string ids,
`Authorization: Bearer <token>` everywhere except `GET /v1/health`, `POST /v1/pair` and the scoped
preview capability `GET /v1/od/preview/{scope}/…` (its unguessable scope is the authorization). Long work
answers `202` with a Job; progress, results and new assets stream over `GET /v1/events` (SSE).
Errors are `{"error": {"code", "message", "retryable", "detail"?}}`.

Route groups: `health`, `pair`, `devices`, `status`, `events`, `jobs`, `assets`, `amr`, `compose`,
`platforms`, `media`, `od`. The phone's client library mirrors them; see the repository's
`CONTRACT.md` for the exact DTOs.

`GET /v1/status` reports what the host can actually do: AMR configuration, the Open Design daemon
and its renderer (`desktop`, `headless` or `none`), the FFmpeg/ffprobe/Chromium presence and the
paid budget. A headless daemon exports `html`, `zip` and `mp4`; `pdf`, `pptx` and `image` need the
desktop renderer and answer `not_configured` with the requested `format` and detected `renderer`.

Add `?summary=1` to `/v1/od/plugins`, `/v1/od/skills` or `/v1/od/design-systems` for a compact
`{items, total}` list. Omit it to fetch the full catalog. A web clip saved to a project through
`POST /v1/od/clip` returns `{project}` with the project's ID, name, timestamps and optional
skill and design system IDs.

The allowlist also serves the phone's Open Design service surfaces (`CONTRACT.md` Amendment 17):
`/v1/od/app-config` (GET/PUT, safe keys only), `/vela/status`, `/media/config`, `/orbit/status`,
`/connectors` (summary projection), `/connectors/status`, `/connectors/composio/config`,
`/mcp/servers` (no credentials), `/memory*`, `/marketplaces*`, `/automation-templates*`,
`/automation-proposals*` and routine create/read/update/delete/runs. Every response is projected
or scrubbed of host paths and secrets; caller workspace headers are never forwarded.
Amendment 18 adds the project workspace routes: `PATCH /v1/od/projects/{id}` (rename or bind a
design system/skill), `POST /v1/od/projects/{id}/files/rename`, `DELETE /v1/od/projects/{id}/files/{name}`
and `GET/POST/DELETE /v1/od/projects/{id}/folders`, with strict field and project-relative path checks.
Amendment 19 adds the project file workspace (`POST /files` JSON or multipart up to 20 MiB, raw
`GET /files/{name}` sandboxed up to 256 MiB, `GET /text-preview/{name}`, `POST /upload` with up to 12
files of 200 MiB and a 512 MiB total, `POST /archive/batch` ZIP streaming up to 2 GiB, file versions and
restore, `GET/PUT /tabs`, and the `GET /events` SSE stream), conversations and messages (`POST/PATCH/DELETE
/conversations`, JSON or streaming NDJSON `GET .../messages`, and allowlisted `PUT .../messages/{mid}`),
and run UX (`POST /runs/{id}/feedback`, `POST /runs/{id}/steer`, `GET /run-notices`,
`POST /projects/{id}/critique/{runId}/interrupt` and multipart `.fig` `POST /projects/{id}/figma/import`
up to 64 MiB). Multipart bodies are spooled under the data directory's `tmp/`, bounded while streaming and
removed as they finish; JSON bodies keep the 1 MiB cap.

`GET /v1/amr/models?kind=image|video|audio|text` merges both AMR catalogues with the local
generation roles, so the app can render a form per model: `roles` lists every pipeline role, `native`
carries the published schema for image/video/audio models and `estimate` carries the published
price range when the provider's description states one.

### Generate media in an Open Design project

Use an Open Design daemon with project media support. `GET /v1/od/media/models` lists the static
catalog. Check `GET /v1/od/media/models?cloud=true&projectId=…` for cloud image and video models
available to this account and workspace. A listed static model can still be unavailable. The
daemon uses **its own** provider credentials, not the gateway's `AMR_API_KEY`.

Cloud generation needs an **entitled, funded Open Design workspace**. The reference account
illustrates three different refusals:

| Request | Observed response |
| --- | --- |
| Cloud image, no image entitlement | `tier_request_kind_not_entitled` |
| Listed `vela/magi-2` video through the daemon with Vela 0.1.8 | `invalid_request` (HTTP 400) |
| Separate Vela CLI diagnostic with `--generate-audio` | `insufficient_balance` (HTTP 402) |

For testing without an entitled account, an **isolated** daemon with `OD_MEDIA_ALLOW_STUBS=1`
can produce a labelled placeholder for an unconfigured non-cloud model such as `custom-image`
(`usedStubFallback:true`). This exercises the import, not a paid generation. The daemon does
not turn Vela failures into placeholders.

Send `POST /v1/od/projects/{id}/media/generate` with the daemon request, for example
`{"surface":"image","model":"vela/nano-banana-2-lite","prompt":"Paper boat","output":"assets/boat.png"}`.
Without literal `confirm:true`, this returns `409 confirmation_required` without contacting the
daemon. The estimate is unknown because the daemon catalog has no USD prices. After user approval
add `"confirm":true` to submit once. This consumes a shared daily slot (429 at the cap); a definite
refusal such as 404 releases it, but an uncertain submission, cancellation or failed task does not.

The `202 {job, taskId}` receipt identifies a new `od.media` Job. Watch `/v1/events` or fetch
`/v1/jobs/{job.id}`. The gateway waits for the daemon, downloads the completed project file
(up to 2 GiB) and records a synthetic `od-media` Asset with project, task, model, prompt, file
metadata and both stub flags in its provenance. The result has `assetIds`, `files` and
`placeholder` — **true means a placeholder, not genuine generated media**. If generation failed,
check `error.detail.nextStep`, including when a model is not entitled. Never retry automatically.

Stopping the wait does not cancel the provider or rule out charges (`result.cancelNote` and
`result.providerCanceled:false` on canceled Jobs). After a restart an unfinished
Job is marked failed; its `providerTaskId` remains available. Inspect the project with
`GET /v1/od/projects/{id}/media/tasks?includeDone=true`, or poll a task with
`POST /v1/od/media/tasks/{taskId}/wait` and `{"since":0,"timeoutMs":25000}`. Use `nextSince`
for the next wait. The timeout is clamped to 0–25000 ms. Neither form of wait sends the phone's
credentials to the daemon or retries authentication anonymously.

### When a provider refuses

A failed AMR generation keeps the provider's own reason instead of a generic sentence. The Job's
`error.code` is `quota_exceeded` when the provider says the account cannot pay
(`insufficient_balance`, `insufficient_quota`, `quota_exceeded`, `tier_limit_exceeded`,
`payment_required`) and `job_failed` otherwise. `error.detail` carries
`{providerCode, providerMessage?, requiredCredits?}` with host paths and credentials scrubbed, for
example `{"providerCode":"insufficient_balance","providerMessage":"Required credits: 400.","requiredCredits":400}`.
A provider that reports only a code yields only `providerCode`; nothing is invented. A submit-time
refusal keeps its HTTP mapping (`402` → `quota_exceeded`, `429` → `rate_limited`) and never echoes the
provider's body. The gateway never resubmits a failed generation.

Measured on the reference host: a paid image (`gpt-image-2.6-flare`, 3840×2160 PNG) and a paid
4 s video (`magi-2`, 1920×1080 H.264 + AAC) both completed with hashed provenance; an audio task and
later media submissions failed with `insufficient_balance` ("Required credits: N.") and were reported
as `quota_exceeded` with that provider detail. AMR text models kept working while the media balance
was empty.

### Cost and disclosure gates

Paid AMR submissions (`/v1/amr/images`, `/v1/amr/videos`, `/v1/amr/audio`) need
`"confirm": true`; without it the gateway answers `409 confirmation_required` with the model, kind
and estimate and sends nothing. Estimates are `{kind: fixed|range|unknown, currency, min?, max?,
unit?, basis}` and never a fabricated zero. A second gate counts paid submissions per UTC day and
answers `429 budget_exceeded` at the cap. Both gates are server-side, so a misbehaving client cannot
spend past them.

Model parameters are forwarded only where the generation client really sends them; a field the
provider path cannot carry is refused with `invalid_request` and `detail.unsupported` instead of
being dropped.

An asset that came from a generative model, or a cover composed from one, is `synthetic`. Uploading
one over a surface with a documented disclosure control requires `"ackDisclosure": true`; without
it the request fails `409 disclosure_unacknowledged`. The gateway records that the operator
acknowledged the step; it never sets the platform field for you and never claims a publication.

## Security model

- The server binds `127.0.0.1` by default. A LAN bind is an explicit choice and comes with TLS by
  default; `--tls off` only warns and still serves plain HTTP.
- Pairing is rate limited per client address (five wrong codes a minute answer `401`, the sixth
  `429`) and globally (20 failures a minute from all addresses answer `429`).
- One bearer token per device, 32 random bytes, base64url, stored only as a SHA-256 hash. Token
  comparison is constant time.
- Upstream credentials (`AMR_API_KEY`, `OD_API_TOKEN`, `VIMEO_ACCESS_TOKEN`,
  `YOUTUBE_ACCESS_TOKEN`) exist only in the gateway's environment and are never forwarded to the
  device, written to logs or embedded in job input, asset provenance or Open Design preview URLs.
  A token value an upstream echoes back is replaced with `[redacted]` before it reaches a job, a
  proxied answer, the AMR model catalogue or a drafted text.
- A daemon URL that is not loopback must use `https://`, because proxied requests carry
  `OD_API_TOKEN`.
- Request bodies are capped (1 MiB JSON; 4 GiB streamed uploads, aborted and deleted past the cap). Open
  Design multipart writes are capped per route (20 MiB single file, 200 MiB/512 MiB batch project upload,
  64 MiB Figma import), spooled under `<data-dir>/tmp` and deleted when the request finishes. Daemon JSON
  and error reads are capped, and a relayed SSE event is capped at 1 MiB. A truncated event is never
  emitted: clients resume from the last complete id.
- The gateway reuses one HTTP connection pool per event loop for the daemon (and one shared synchronous
  upload client), so proxied requests do not open a fresh connection each time; job workers close their
  loop's client when they finish. `cryptography` is imported only when TLS identity is read or generated,
  keeping plain loopback startup light.
- The Open Design proxy forwards only the routes in the published allowlist. It never forwards
  `Authorization`, `Cookie`, `Origin`, `Range` or other browser headers upstream, and refuses unknown
  paths with `404`. Every proxied answer gets `X-Content-Type-Options: nosniff` and
  `Cache-Control: no-store`; HTML/SVG bodies and sandboxed previews additionally get
  `Content-Security-Policy: sandbox allow-scripts; connect-src http: https:`.
- Preview capabilities are 32 random bytes, project-bound, valid for 30 minutes, capped at 256 live
  scopes with LRU eviction. They are the only authorization for preview file reads, which is what a
  sandboxed `iframe` or `WebView` can send. Unknown, expired or malformed scopes and any unsafe
  path answer a bare `404`.
- Asset paths are resolved against the data directory and refused when they escape it, are
  symlinks, or contain `.`/`..`, encoded separators or NUL bytes.
- Preview paths and export-manifest names are checked, not resolved: absolute paths, drive letters,
  backslashes, `.`/`..`, encoded bytes and NUL are refused, and the rest is forwarded to the daemon.
  Resolving it on disk, symlinks included, is the daemon's job.
- Folder and local design-system imports take an absolute host path. A leading `//` or any
  backslash is refused with `400`, because a Windows daemon reads those as network shares. A
  plugin install whose `source` is a folder (`/`, `./`, `../` or `~`) follows the same rule.
- Pairing and device answers (`/v1/pair`, `/v1/devices`) carry `Cache-Control: no-store` and
  `X-Content-Type-Options: nosniff`.
- Access logs are off: the server keeps no per-request log of paths, query strings or bodies.

## Data directory

```
~/.local/share/opdgw/
├── auth.json           # paired devices (token hashes) and the live pairing code
├── gateway.db          # job index and the daily paid-call ledger
├── assets.sqlite3      # asset index
├── assets/<id>/        # stored bytes (content) + content.generation.json provenance + thumbnail
├── jobs/<id>/          # scratch space for a running job, removed when it settles
├── settings.json       # the last base URL printed by `opdgw serve`
├── tls/                # self-signed certificate and key (0600)
└── tmp/                # streamed uploads and imports, removed as they finish
```

Back the directory up to keep the library; delete it to start over (paired devices must pair again).
