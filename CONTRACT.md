# opdapk — shared contract

This file is the authority for every route, DTO and rule in the repository. Changes land together with
the code they describe.

## What we are building

One polished Android app ("OPD Studio", `applicationId com.opdapk`) that reaches every surface already
mapped on this host, through one host-side service:

| Mapped surface | Where it was mapped | Reached by |
| --- | --- | --- |
| AMR native media generation and text models (catalog with schemas, reference uploads, async tasks) | `trndsttr_media` (`clients/amr.py`, `GENERATION.md`, `research/opendesign/`) | gateway `/v1/amr/*` |
| Cover composition (local HTML templates + headless Chromium) | `trndsttr_media.compose` | gateway `/v1/compose/*` |
| Media pipeline `probe → plan → render → verify → loudness → metadata → upload` for YouTube, Vimeo, TikTok, X, Pornhub | `trndsttr_media` (`docs/TOPOLOGY.md`, `docs/FALLBACKS.md`, `platforms/*.json`) | gateway `/v1/media/*`, `/v1/platforms` |
| Open Design daemon (projects, runs, exports, design systems, skills, plugins, templates, brands, live artifacts, clip, previews, project media, service settings, integrations, memory, marketplace, automations, project files/tabs/events, conversations/messages, run feedback/steer/notices, critique interrupt, Figma import) | daemon route inventory `docs/reference/od-daemon-routes.tsv`; Appendix A below | gateway `/v1/od/*` |
| Android share-intent handoff to platform apps | APK `ACTION_SEND` | gated by the disclosure rule below |

Bridges that make it one flow (not five apps in one): an AMR image becomes a cover background; an Open
Design export (mp4/image/pdf) becomes a gateway asset that enters the media pipeline; any gateway asset
can be pushed into an Open Design project.

## Topology

```
APK (Kotlin/Compose)  ──HTTPS (pinned self-signed) or loopback HTTP──►  opdgw gateway (Python, host)
                                                                          ├─ AMR native HTTP (key stays on host)
                                                                          ├─ trndsttr_media (ytchan) library + ffmpeg/chromium
                                                                          └─ Open Design daemon (allowlisted proxy)
```

Secrets never reach the device: `AMR_API_KEY`, `OD_API_TOKEN`, platform tokens (`VIMEO_ACCESS_TOKEN`, …)
live only in the gateway's environment. The device holds one per-device bearer token.

## Gateway (`gateway/`, Python ≥3.11, uv project, package `opdgw`, console script `opdgw`)

- Depends on `trndsttr-media` in a sibling checkout as a uv path source
  (`[tool.uv.sources] trndsttr-media = { path = "../../trndsttr-media", editable = true }`) and
  calls its library functions; it does not shell out to the `media` CLI and does not re-implement AMR,
  compose, or pipeline logic that already exists there.
- Runtime deps allowed: `starlette`, `uvicorn`, `httpx`, `cryptography`, `segno` (terminal QR),
  `python-multipart` (streamed multipart; the 4 GiB cap is enforced while spooling). Anything else is out of scope.
- Install from the repository root: `uv tool install ./gateway` (uv resolves the path source).
- `opdgw serve [--host 127.0.0.1] [--port 8790] [--data-dir ~/.local/share/opdgw] [--tls auto|off] [--od-url URL]`.
  `--tls auto` (default whenever host is not loopback) generates a self-signed cert once into the data dir.
  Loopback binds serve plain HTTP (used with `adb reverse tcp:8790 tcp:8790`).
- `opdgw pair` prints a one-time pairing code (8 digits, 10-minute TTL, single use) and a terminal QR of
  `opdapk://pair?url=<urlencoded base>&code=<code>&fp=<sha256 hex of cert DER, or "none" for http>`.
- Discovery: `OD_DAEMON_URL` (default `http://127.0.0.1:7456`; a non-loopback host must use `https://`,
  otherwise the URL is refused with `not_configured`), `OD_API_TOKEN`, `AMR_API_KEY`, `AMR_BASE_URL`;
  never logged or echoed.

### Conventions

- Base path `/v1`. JSON bodies, `camelCase` fields, UTC ISO-8601 timestamps, ids are opaque strings.
- Auth: `Authorization: Bearer <token>` on every route except `GET /v1/health`, `POST /v1/pair` and the
  scoped preview capability `GET /v1/od/preview/{scope}/…` (the unguessable scope is the authorization).
  Tokens are 32 random bytes base64url, stored hashed (SHA-256) server-side.
- Error envelope (any non-2xx): `{"error": {"code": "<snake_case>", "message": "<human>", "retryable": <bool>, "detail": {…}?}}`.
  Codes: `unauthorized` 401, `forbidden` 403, `not_found` 404, `invalid_request` 400, `confirmation_required` 409,
  `budget_exceeded` 429, `conflict` 409, `payload_too_large` 413, `not_configured` 503, `upstream_unreachable` 502,
  `upstream_error` 502, `auth_failed` 502, `quota_exceeded` 402, `rate_limited` 429, `model_not_found` 404,
  `disclosure_unacknowledged` 409, `internal` 500. AMR codes are the ones `trndsttr_media` already raises.
- Pagination: `?limit=` (default 50, max 200) and `?cursor=` → `{"items": [...], "nextCursor": string|null}`.
- Long work is a **Job** (202 + Job body). Short reads are synchronous.

### Core DTOs

```jsonc
Job   { "id", "kind", "status": "queued|running|succeeded|failed|canceled", "createdAt", "updatedAt",
        "progress": {"phase": string, "fraction": number|null} | null,
        "input": {…sanitized request…}, "result": {…}|null, "error": ErrorBody|null,
        "assetIds": [string], "providerTaskId": string|null }
// kind ∈ amr.image | amr.video | amr.audio | compose.cover | media.probe | media.plan | media.render | media.verify
//        | media.loudness | media.metadata | media.upload | od.export | od.push | od.media
Asset { "id", "kind": "image|video|audio|document|other", "mime", "bytes", "sha256", "name",
        "width": int|null, "height": int|null, "durationSec": number|null, "createdAt",
        "origin": "upload|amr|compose|render|metadata|od-export|od-media",
        "synthetic": bool, "provenance": {…the <asset>.generation.json…}|null, "jobId": string|null }
```

### Routes

| Route | Behaviour |
| --- | --- |
| `GET /v1/health` | `{ok, name, version, tls}` (no auth) |
| `POST /v1/pair` `{code, deviceName}` | `{token, deviceId, gateway:{name, version}}`; wrong/expired code → 401; 5 failures/min → 429 |
| `GET /v1/devices`, `DELETE /v1/devices/{id}` | list / revoke paired devices |
| `GET /v1/status` | `{gateway:{name,version}, amr:{configured, baseUrl}, openDesign:{reachable, daemonUrl, version}, pipeline:{ffmpeg, ffprobe, chromium, mediaVersion}, budget:{paidPerDay, usedToday}}` |
| `GET /v1/events` | SSE. `event: job` / `event: asset` (data = DTO JSON), `event: ping` every 15 s. Clients refetch lists on (re)connect. |
| `GET /v1/jobs?kind=&status=` · `GET /v1/jobs/{id}` · `POST /v1/jobs/{id}/cancel` | job list/detail/cancel. Cancelling stops the gateway's work and polling only; the provider task may still finish and charge. A newly canceled Job carries `result:{cancelNote, providerCanceled:false}` |
| `GET /v1/assets?kind=&origin=&synthetic=` · `GET /v1/assets/{id}` · `DELETE /v1/assets/{id}` | asset store |
| `POST /v1/assets` multipart `file` (+`name`) | streamed to disk, ≤ 4 GiB → `Asset` |
| `GET /v1/assets/{id}/content` | bytes, `Range` supported, correct `Content-Type` |
| `GET /v1/assets/{id}/thumbnail` | JPEG, longest side ≤ 512 (image scaled, video frame at 10%, audio/other 404) |
| `GET /v1/amr/models?kind=image\|video\|audio\|text` | `{items:[{id, kind, enabled, inputModalities, outputModalities, roles, notes, estimate, native:{endpoints, inputSchema, capabilities, limits}\|null}]}`; merged from both AMR catalogs + `catalog/generation.json` roles; cached 10 min |
| `POST /v1/amr/images` `{model, prompt, platform?, refAssetIds?, seed?, params?, confirm}` | paid → Job `amr.image`; `confirm` must be `true` else 409 `confirmation_required` with `detail:{model, kind, estimate}`; daily cap → 429 `budget_exceeded` |
| `POST /v1/amr/videos` `{model, prompt, platform?, durationSec, refAssetIds?, params?, confirm}` | paid → Job `amr.video`; same gates |
| `POST /v1/amr/draft` `{task:"metadata"\|"prompt", platform?, model?, context:{title?, notes?, assetId?}}` | sync, text model; `{model, text, fields?:{title, description, tags}}` with fields validated against the platform limits (over-limit fields are trimmed and flagged, never silently passed) |
| `GET /v1/compose/templates` | `[{id, name, description}]` |
| `POST /v1/compose/cover` `{backgroundAssetId, title, subtitle?, template?, platform}` | Job `compose.cover` → image asset with provenance pointing at the background |
| `GET /v1/platforms` | `[{id, name, profile:{…platforms/<id>.json…}, disclosure:{field\|null, operatorStep\|null}, transports:[…]}]` |
| `POST /v1/media/probe` `{assetId}` | Job `media.probe`, `result` = probe JSON |
| `POST /v1/media/plan` `{assetId, platform, frame?, fit?, clip?, posterAt?}` | Job `media.plan` |
| `POST /v1/media/render` `{…plan body…}` | Job `media.render` → rendered asset (+ poster asset when `posterAt`) and manifest in `result` |
| `POST /v1/media/verify` `{assetId, platform}` · `POST /v1/media/loudness` `{assetId}` | Jobs |
| `POST /v1/media/metadata` `{assetId, platform, title, description?, tags?, chapters?, generatedAssetIds?}` | Job `media.metadata` → `document` asset (origin `metadata`); disclosure fields set from provenance exactly as `media metadata --generated` |
| `POST /v1/media/upload` `{surface:"api"\|"webbridge"\|"agent-browser", action, platform, assetId, metadataAssetId?, execute, ackDisclosure, privacy?, title?, description?}` | Job `media.upload`, mirrors `media upload`; dry-run unless `execute:true`; a synthetic asset without `ackDisclosure:true` fails `disclosure_unacknowledged` |
| `/v1/od/**` | Open Design proxy, appendix A table with prefix `/api/open-design` → `/v1/od`; same allowlist, header stripping, CSP and preview-scope rules |
| `POST /v1/od/projects/{id}/export` | additionally records the export as a Job `od.export` and stores the file as an asset (origin `od-export`) |
| `POST /v1/od/projects/{id}/push` `{assetId, name?}` | Job `od.push`: uploads a gateway asset into the project's files |
| `GET /v1/od/media/models?cloud=true&projectId=…` · `GET /v1/od/projects/{id}/media/tasks?includeDone=true` | Open Design model and task catalogs (query parameters optional; `cloud=true` requires `projectId`) |
| `POST /v1/od/projects/{id}/media/generate` `{surface, model, prompt?, …, confirm}` | `409 confirmation_required` unless `confirm:true`; shared paid cap `429 budget_exceeded`; `202 {job, taskId}` with Job `od.media` and `providerTaskId = taskId`; see Project media below |
| `POST /v1/od/media/tasks/{id}/wait` `{since?, timeoutMs?}` | One scrubbed daemon media-task snapshot (`{taskId,status,startedAt,endedAt,progress,nextSince,file?,error?}`); no new submission or paid charge |

Preview scopes: `url` returned by `POST /v1/od/projects/{id}/preview-scope` is absolute to the gateway
(`<base>/v1/od/preview/<scope>/<entry>`) and needs no bearer. The APK does not let the WebView fetch it
directly on a self-signed gateway: every request to the gateway origin is served through the pinned
client, and a minted URL that is not same-origin with the configured endpoint is refused.

### Disclosure rule (shared by gateway and APK)

Assets from `amr` and `od-media` are synthetic, as are covers composed from a synthetic background,
renders of synthetic assets and assets with `synthetic:true` provenance. Before any upload or Android share of a
synthetic asset the user must acknowledge the platform's disclosure step (`/v1/platforms` →
`disclosure`). The gateway enforces it on `/v1/media/upload`; the APK enforces it before ACTION_SEND.

## Android app (repo root Gradle build)

Toolchain (AGP 9.5.2, Kotlin 2.4.21, Gradle 9.9.4, compileSdk/targetSdk 36,
minSdk 29, JDK 21 shell default, Compose BOM 2026.06.01, OkHttp 5.4.0 + okhttp-sse, kotlinx-serialization,
Coil 3.5.0, navigation-compose 2.9.8, DataStore 1.3.0). Also allowed: Media3 (exoplayer/ui), androidx.webkit,
WorkManager, CameraX + `com.google.zxing:core` for QR (no Play Services: the app must build F-Droid clean).

### Modules

| Module | Exposes |
| --- | --- |
| `:app` | `MainActivity`, adaptive `NavigationSuiteScaffold` shell (Studio, Design, Pipeline, Library; Settings from the top bar), onboarding/pairing flow, deep link `opdapk://pair`, share target (`text/plain` URL → Design clip, `image/*`/`video/*` → upload to Library) |
| `:core:model` | `@Serializable` DTOs for every route above (names = JSON names) |
| `:core:network` | `GatewayClient` (one suspend fun per route, typed `GatewayException(code, message, retryable, httpStatus)`), `events(): Flow<GatewayEvent>` with backoff reconnect, upload with progress, pinned-cert `OkHttpClient` (SHA-256 of leaf DER from pairing; redirects off; no cleartext except loopback) |
| `:core:data` | `GatewayRepository` (connection state, token in Android Keystore-wrapped DataStore), `JobsRepository` (live job/asset cache fed by SSE), `SettingsRepository` |
| `:core:designsystem` | default-dark brand theme (Dark/System/Light modes, dynamic color option), typography on three bundled OFL-1.1 families (reading, headings, code), spacing tokens, shared components: `JobProgressCard`, `AssetThumbnail`, `ErrorState`, `EmptyState`, `ConfirmCostSheet`, `DisclosureAckSheet`, `SchemaForm` contract (`@Composable fun SchemaForm(schema: JsonObject, values, onChange)`), skeleton loaders with semantics |
| `:feature:studio` | AMR generate (image/video/audio), schema-driven params, references from Library, cost confirm, cover compose |
| `:feature:design` | Open Design projects, runs (live events), previews (sandboxed WebView), exports, design systems / templates / skills / plugins / brands, clip |
| `:feature:pipeline` | platform picker, probe → plan → render → verify → loudness → metadata (with AMR draft) → upload / Android share, disclosure gate |
| `:feature:library` | assets grid, filters, detail (image zoom, Media3 player), provenance, jobs list, push to Design / send to Pipeline / use as Studio reference |

Each feature module exposes exactly `fun NavGraphBuilder.<feature>Graph(nav: NavHostController)` and a
`@Serializable object <Feature>Route` start destination; cross-feature navigation goes through
`:core:navigation`-style route objects declared in `:core:model` (`StudioRoute(refAssetId?)`,
`PipelineRoute(assetId?)`, `DesignRoute(projectId?)`, `LibraryRoute(assetId?)`). Features depend only on
`:core:*`, never on each other. New library versions go into `gradle/libs.versions.toml` only.

### Polish bar

These rules are requirements: http(s)-only external links with
CATEGORY_BROWSABLE, no auto-loaded remote images in untrusted content, redirects off for credentialed
clients, capped SSE/body reads, `usesCleartextTraffic=false` (loopback allowed via network security config),
`dropUnlessResumed` back, `heightIn(min=…)` not fixed heights, 48 dp targets, font scale 2.0 and landscape
usable, insets applied before scroll, SavedStateHandle for user selections, loading semantics for TalkBack,
`vcsInfo { include = false }`, licences screen listing every bundled component, and no internal process
wording in user-visible text or public docs.

## Local development

Node, when needed, comes from fnm. Build output and scratch work stay out of version control.

## Appendix A — Open Design proxy table (adapted from the omp integration contract)

Source: the Open Design integration contract in the omp repository (branch `feat/open-design`),
OD daemon pinned at `nexu-io/open-design@5898d2fe` (v0.27.4). Prefix `/api/open-design` there is `/v1/od`
here; "the host's auth" there is the gateway bearer here. This table plus the preview capabilities, asset
push, the extra template reads, the service surface routes in Amendment 17, the project workspace routes
in Amendment 18 and the file/conversation/run-UX routes in Amendment 19 is the complete allowlist — 115
method/path registrations.

### Proxy routes (all under `/api/open-design`)

Reads are open to the local surface; writes require `POST`/`PUT`/`DELETE` plus the host server's own
auth/CSRF rule. The router refuses any path not in this table (no generic passthrough).

| Area | Routes | OD daemon routes used |
| --- | --- | --- |
| status | `GET /status` → `{ reachable, daemonUrl, version, auth }` | `/api/health`, `/api/version` |
| agents | `GET /agents` | `/api/agents` |
| projects | `GET /projects`, `POST /projects`, `GET/PATCH/DELETE /projects/:id`, `GET /projects/:id/files`, `GET /projects/:id/files/:name/preview`, `POST /projects/:id/files/rename`, `DELETE /projects/:id/files/:name`, `GET/POST/DELETE /projects/:id/folders`, `GET /projects/:id/conversations`, `GET /projects/:id/preview-url`, `POST /projects/:id/duplicate` | `/api/projects*` |
| runs | `GET /runs`, `POST /runs`, `GET /runs/:id`, `POST /runs/:id/cancel`, `GET /runs/:id/events` (SSE passthrough) | `/api/runs*`, `/api/chat` |
| export | `GET /projects/:id/export/manifest`, `POST /projects/:id/export` body `{ format: "html" \| "pdf" \| "pptx" \| "mp4" \| "zip" \| "image" }` | `/api/projects/:id/export*`, deck/pdf export |
| deploy | `POST /projects/:id/deploy/preflight`, `POST /projects/:id/deploy`, `GET /projects/:id/deployments` | `/api/projects/:id/deploy*` |
| design systems | `GET /design-systems`, `GET /design-systems/:id`, `GET /design-systems/:id/preview`, `GET /design-systems/:id/showcase`, `POST /design-systems/import` body `{ source: "github" \| "local" \| "shadcn", … }` | `/api/design-systems*` |
| skills | `GET /skills`, `GET /skills/:id`, `GET /skills/:id/example` | `/api/skills*` |
| plugins | `GET /plugins`, `GET /plugins/:id`, `POST /plugins/install`, `POST /plugins/:id/apply`, `POST /plugins/:id/uninstall` | `/api/plugins*` |
| templates | `GET /templates`, `GET /design-templates`, `GET /prompt-templates` | same names |
| brands | `GET /brands`, `GET /brands/:id`, `POST /brands/extract` body `{ url? , html? , name }` | `/api/brands*` |
| live artifacts | `GET /live-artifacts`, `GET /live-artifacts/:id/preview`, `POST /live-artifacts/:id/refresh` | `/api/live-artifacts*` |
| media | `GET /media/models` (optional `cloud=true&projectId=…`), `GET /projects/:id/media/tasks` (optional `includeDone=true`) | `/api/media/models`, `/api/projects/:id/media/tasks` |
| media generation | `POST /projects/:id/media/generate` body `{surface, model, prompt?, …}` with `confirm: true` → gateway 202 `{job, taskId}` | `/api/projects/:id/media/generate` (the daemon reads the body; confirmation is consumed here) |
| media wait | `POST /media/tasks/:id/wait` body `{ since?, timeoutMs? }` → daemon snapshot | `/api/media/tasks/:id/wait` |
| import | `POST /import/claude-design` (zip body), `POST /import/folder` | `/api/import*` |
| critique | `POST /projects/:id/critique`, `GET /critique/conformance` | `/api/critique*` |
| automations | `GET /routines`, `POST /routines`, `GET/PATCH/DELETE /routines/:id`, `GET /routines/:id/runs` (`limit` 1..100), `POST /routines/:id/run`, `GET /automation-templates`, `GET /automation-templates/:id`, `GET /automation-proposals` (`status`), `GET /automation-proposals/:id`, `POST /automation-proposals/:id/apply`, `POST /automation-proposals/:id/reject` | `/api/routines*`, `/api/automation-*` |
| service settings | `GET/PUT /app-config`, `GET /vela/status` (`refresh=1\|true`), `GET /media/config`, `GET /orbit/status` | `/api/app-config`, `/api/integrations/vela/status`, `/api/media/config`, `/api/orbit/status` |
| integrations | `GET /connectors`, `GET /connectors/status`, `GET /connectors/composio/config`, `GET /mcp/servers` | `/api/connectors*`, `/api/mcp/servers` |
| memory | `GET /memory`, `GET /memory/tree`, `GET /memory/:id`, `PUT /memory/:id` | `/api/memory*` |
| marketplace | `GET /marketplaces`, `GET /marketplaces/:id`, `GET /marketplaces/:id/plugins` | `/api/marketplaces*` |
| clip | `POST /clip` body `{ url, title, html?, selectionHtml?, screenshotPng?, target: { projectId? , newProjectName? , asBrand? } }` | brands extract-from-html or project create + upload |
| project files (Amendment 19) | `POST /projects/:id/files` (JSON or multipart), `GET /projects/:id/files/:name` (raw), `GET /projects/:id/text-preview/:name`, `POST /projects/:id/upload`, `POST /projects/:id/archive/batch`, `GET /projects/:id/files/:name/versions`, `GET /projects/:id/files/:name/versions/:versionId`, `POST /projects/:id/files/:name/versions/:versionId/restore`, `GET/PUT /projects/:id/tabs`, `GET /projects/:id/events` (SSE) | `/api/projects/:id/{files,text-preview,upload,archive/batch,tabs,events}`, `/api/projects/:id/files/:name/versions*` |
| conversations (Amendment 19) | `POST /projects/:id/conversations`, `PATCH/DELETE /projects/:id/conversations/:cid`, `GET /projects/:id/conversations/:cid/messages` (JSON or NDJSON), `PUT /projects/:id/conversations/:cid/messages/:mid` | `/api/projects/:id/conversations*` |
| run UX (Amendment 19) | `POST /runs/:id/feedback`, `POST /runs/:id/steer`, `GET /run-notices`, `POST /projects/:id/critique/:runId/interrupt`, `POST /projects/:id/figma/import` | `/api/runs/:id/{feedback,steer}`, `/api/run-notices`, `/api/projects/:id/critique/:runId/interrupt`, `/api/projects/:id/figma/import` |
| preview scope | `POST /projects/:id/preview-scope` body `{ entry? }` → `{ scope, url, expiresAt }` | none (capability minted by the proxy) |
| preview files | `GET /preview/:scope/*path` → one project file, read-only | `/api/projects/:id/raw/*` through the scope's project |

Preview bodies (`…/preview`, export downloads) stream through unchanged with their content type; the
surfaces render HTML previews only in `<iframe sandbox="allow-scripts">` without `allow-same-origin`.

Design-system ids may carry one safe namespace colon (`user:untitled-design-system`); other ids stay
`[A-Za-z0-9._-]{1,128}` and every path segment is quoted.

### Project media

These routes follow the Open Design project media API at `b71d8cfad`. Both POSTs require the gateway
bearer **before** body reads and accept at most 1 MiB of JSON. `surface` (`image`, `video`, `audio`)
and `model` are required. Optional fields are `prompt`, `output`, `aspect`, `quality`, `resolution`,
`length` (video seconds), `duration` (audio seconds), `voice`, `audioKind` (`music`, `speech`, `sfx`),
`language`, `loop`, `promptInfluence`, `compositionDir`, `image` and `images`. Paths are project-relative.
`image` and `images` name PNG/JPEG/WebP/GIF files, at most 16 references combined; models may allow fewer.
The static model list is not an entitlement check. For cloud image/video availability use
`?cloud=true&projectId=…`; an unavailable model may fail with the daemon's `error.nextStep`.

Open Design cloud media needs an **entitled, funded OD workspace**. On the reference account the image
list was empty (`tier_request_kind_not_entitled`); the listed `vela/magi-2` video returned
`invalid_request` (HTTP 400) via the daemon with Vela 0.1.8, while a separate CLI-only probe with
`--generate-audio` returned `insufficient_balance` (HTTP 402). Neither is a successful paid output.
A test daemon with `OD_MEDIA_ALLOW_STUBS=1` can exercise import with a non-cloud placeholder; a
labelled stub does not establish entitlement, and Vela failures do not fall back to stubs.

Unlike the omp proxy, the gateway returns `409 confirmation_required` with `detail:{model, kind, estimate}`
for missing, false or non-boolean confirmation, with **no** daemon request. Here `kind` is `surface`;
the catalog does not publish USD prices, so `estimate` is `{kind:"unknown", currency:"USD", basis}`.
Only literal `confirm:true` authorizes one submission. The gateway removes `confirm`, forwards the other
fields unchanged and reserves one shared AMR/Open Design daily slot **before** dispatch (429 at the cap).
A definite refusal such as a missing project (404) releases the slot; an ambiguous submission failure
does not. The daemon owns credentials and execution. The gateway never automatically resubmits.

The daemon receipt `{taskId, status, startedAt}` is acceptance, not completion. The gateway answers
`202 {job, taskId}` and waits in the background, reporting progress via `event: job` on `/v1/events`.
The Job input includes `projectId` and sanitized generation fields without `confirm`. The separate wait
route returns `{taskId,status,startedAt,endedAt,progress:string[],nextSince,file?,error?}` once with
a non-negative `since` cursor and `timeoutMs` clamped to 0–25000 ms (default 25000). Its snapshot contains
new `progress` and `nextSince`, unlike a task-list row's `progressCount`. Pass `nextSince` as the
following wait's `since`. Stopping a wait does not cancel the provider task. Use the returned project
`file` metadata for completed outputs; `intentionalStub` and `usedStubFallback` identify placeholders.
On failure or interruption preserve `error.nextStep`; never automatically resubmit, even for
`confirm-paid-resubmission`.

A `done` snapshot has one `file`; its `name` is the actual project-relative path (including any
extension change). The gateway imports it (2 GiB limit) as a synthetic `od-media` Asset with provenance
`{source:"open-design",projectId,taskId,model,kind,prompt,file:{name,kind?,mime?,size?,mtime?},intentionalStub,usedStubFallback}`.
Job result: `{taskId,projectId,files:[{name,path,mime,bytes}],assetIds:[…],placeholder}`. `name` is
the display basename and `path` the project-relative name. `placeholder` is true if either stub flag is
true. `failed` and `interrupted` become `failed` Jobs with `upstream_error` and `detail.nextStep` when
provided. Cancel ends the gateway wait only (`result.providerCanceled:false`); on restart unfinished
Jobs become failed with their task ID retained and no automatic retry. Check the task before resubmitting.

The daemon reserves `Bearer` on the wait route for run-scoped tool grants, so the omp server client sends
HTTP Basic with username `open-design` and the same API token there, server-side only, and never retries
or downgrades to an anonymous call. The gateway does the same for **both** background and explicit
waits. Without a configured daemon token it sends no Authorization header.

### Preview scopes (multi-file previews)

A single-file preview cannot carry its sibling assets, and a sandboxed iframe sends no `Origin`, no
`Authorization` and no other header. Multi-file previews therefore use a capability:

- `POST /projects/:id/preview-scope` is a write (it goes through the host's `authorizeWrite`, the relay's
  paired-extension bearer, and the stats action header like every other write). It mints
  `{ scope, url, expiresAt }`: `scope` is 32 random bytes as base64url, bound to that one project, valid for
  30 minutes, minted in the router's memory (256 live scopes, LRU eviction), and `url` addresses the entry
  file (`{ entry }`, default `index.html`) as `<prefix>/preview/<scope>/<entry>`.
- `GET /preview/:scope/*path` is read-only and exempt from the host's bearer/`Origin`/CSRF rules — the
  unguessable scope is the authorization — but never from loopback binding. It serves the scope's project
  file at the project-relative path from the daemon's raw file route, preserving content type, with
  `Content-Security-Policy: sandbox allow-scripts` on HTML/SVG, `X-Content-Type-Options: nosniff`,
  `Cache-Control: no-store` and `Referrer-Policy: no-referrer`. Unknown, expired or malformed scopes and
  any unsafe path answer a bare `404` that confirms nothing.
- Browser code mints with `createOpenDesignBrowserClient().createPreviewScope(projectId, entry?)` and uses
  the returned `url` (or `previewScopeUrl(scope, path)`) as the iframe `src`. The agent tool keeps
  thumbnails and exports; it does not mint scopes.

DTO field names follow the OD daemon responses at the pinned commit; `contract.ts` cites the OD source.

## Amendments (2026-12-11; Amendment 17 added 2026-12-16; Amendment 18 added 2026-12-17; Amendment 19 added 2026-12-17; Amendment 20 added 2026-12-21)

Normative; they resolve the gaps listed in `research/pipeline-api.md` §7 and `research/SYNTHESIS.md`.

1. **AMR model DTO.** `GET /v1/amr/models?kind=image|video|audio|text` serves every kind. Item:
   `{id, kind, enabled, inputModalities, outputModalities, roles:[string], notes?:string, native:{endpoints, inputSchema, capabilities, limits}|null}`.
   `roles` comes from `catalog/generation.json` `pipeline_roles` (array — never invent one role); `native`
   comes from the expanded native catalog, cached 10 min, and is `null` for text models. Text models are
   those from `/v1/models` whose output modalities include text and whose architecture accepts the
   needed input; audio entries come from the native catalog (`audio_speech`, `audio_music`,
   `audio_sound_effects`).
2. **`params` forwarding.** `POST /v1/amr/images|videos` may carry `params` (schema field names).
   The gateway forwards a field only through a real library/`AMRClient` request path; a field with no
   such path is rejected `invalid_request` with `detail:{unsupported:[…]}` — never silently dropped.
   Image requests use exact published `aspect_ratio`/`resolution` pairs; video has no `seed`; `magi-2`
   takes `generate_audio:true` only; HappyWan/MAGI durations are always explicit from the published
   enum, never `-1`. Validate the platform clip `max_seconds` before a paid submit.
3. **Audio generation.** `POST /v1/amr/audio` `{model, params, voice?, confirm}` → Job `amr.audio`
   (asset kind `audio`); native routes `POST /api/v1/media/audio/{speech|music|sound-effects}` + poll
   `/api/v1/media/audio/tasks/{id}`; same `confirm`, budget and provenance rules. Speech takes
   `voice` + `parameters.text`; music/sound-effects take `parameters.{prompt|text}`.
4. **Drafting.** Default model `deepseek-v4.1-flash`, fallbacks `gpt-6-luna`, `claude-haiku-5.5`
   (all AMR text models; configurable by `--draft-model`). No JSON mode: the gateway validates and
   repairs the JSON, and over-limit fields are trimmed and reported in `fields.trimmed:[…]`.
5. **Estimates.** `estimate = {kind:"fixed"|"range"|"unknown", currency:"USD", min?, max?, unit?, basis}`
   from the models' published price prose; `unknown` is never rendered as 0. `confirmation_required` and
   `/v1/amr/models` both carry it.
5b. **Provider task failures.** A failed AMR task keeps what the provider said instead of a generic
   text. `error.detail` carries `{providerCode, providerMessage?, requiredCredits?}` with the message
   scrubbed of host paths and credentials. A provider code meaning the account cannot pay
   (`insufficient_balance`, `insufficient_quota`, `quota_exceeded`, `tier_limit_exceeded`,
   `payment_required`) becomes gateway `quota_exceeded`; any other provider code becomes `job_failed`.
   A submit-time refusal keeps the HTTP mapping (`402` → `quota_exceeded`, `429` → `rate_limited`) and
   does not echo the provider body. Jobs are never resubmitted automatically.

6. **Cancellation.** `POST /v1/jobs/{id}/cancel` stops the gateway's work and polling only; the provider
   task is not cancelled. A newly canceled Job has `result:{cancelNote:string,providerCanceled:false}`.
   A terminal Job is returned unchanged.
7. **OD capabilities and queries.** `/v1/status.openDesign.renderer ∈ {"desktop","headless","none"}`;
   headless export delivers `html`, `zip`, `mp4` (existing file only); `pdf`, `pptx`, `image` need the
   desktop renderer and answer `not_configured` without it. `/v1/od/runs` accepts `projectId`,
   `conversationId`, `status`; live-artifact list/preview/refresh require `projectId` (refresh takes no body).
   `/v1/od/runs/:id/events` passes SSE through with numeric ids, keepalives and `Last-Event-ID` support.
8. **OD sanitization.** Every proxied JSON body and SSE event is scrubbed of host paths (`baseDir`,
   `localPath`, `resolvedSource`, `fsPath`, `cwd`, `skillRoot`, `eventsLogPath`) and secrets
   (`done_key.key`, token metadata) while keeping ids, types and status/artifact fields.
9. **ZIP import** (`/v1/od/import/claude-design`) takes raw ZIP bytes (not multipart), accepted content
   types `application/zip` (or `application/octet-stream`), cap 100 MiB.
10. **Template details.** Allowlisted in addition: `GET /v1/od/prompt-templates/:id` and
    `GET /v1/od/design-templates/:id` (+ `/example`); list responses omit prompt bodies.
11. **Pipeline fidelity.** `plan`/`render` take `clip:{start,duration}` (never a string) and a profile
    `frame`; `render` returns `(exitCode, report)` and a failing report is a failed Job with
    `error.detail.checks`; render provenance is the library manifest plus `generatedFrom:[assetId]` and
    `synthetic` propagated from the inputs; metadata over-limit fields are trimmed and flagged in
    `result.trimmed`; error `message`/`detail` are scrubbed of absolute paths; the disclosure gate reads
    asset provenance, not the metadata file. Gateway-owned display metadata: template `name`/`description`,
    platform `name`, `transports`, and a public `disclosure.operatorStep` (from the operator recon and
    `trndsttr_media.clients.common`). `media.verify` reports its verdict in a succeeded Job's
    `result` as `{kind:"media-verify",schema_version:1,platform,input,ok,checks}`: a violated check
    sets `ok:false` and does not fail the Job, which fails only when the probe or storage fails and
    then carries no `checks`.
12. **Upload.** `surface:"api"` accepts `action:null|"upload"` (the library dispatches on `platform`).
    Vimeo uses `VIMEO_ACCESS_TOKEN` and supports a dry run without it. The optional YouTube API
    client uses `YOUTUBE_ACCESS_TOKEN` and requires it even for a dry run; without it a YouTube API
    request fails with a `not_configured` Job error. The gateway declares
    `status.containsSyntheticMedia` only for assets whose provenance is synthetic, so a YouTube API
    request for any other asset fails `disclosure_unacknowledged`. `webbridge`/`agent-browser`
    require an action (`upload`, `status` or `inspect`); only uploads may execute.
13. **Devices.** `GET /v1/devices` items are `{id, name, createdAt, lastSeenAt, current}` (`current` is true
    for the calling device). `POST /v1/pair` accepts an optional `pinSha256` (the leaf-cert SHA-256 the app
    read from the QR) and echoes it back in the response so a later session can re-pin.
14. **Transports.** `GET /v1/platforms` `transports` is a list of objects
    `{id:"api"|"webbridge"|"agent-browser", available:bool, entryUrl?, docs?, note?}`, not strings.
15. **OD clip / export.** `POST /v1/od/clip` answers `{project:{id,name,skillId?,designSystemId?,createdAt,updatedAt}}`.
    An export format that needs the desktop renderer answers `not_configured` with
    `detail:{format, renderer}`; it never creates an empty asset.
16. **Large catalogs.** `GET /v1/od/plugins` (and `/skills`, `/design-systems`) accept `?summary=1` and answer
    `{items:[{id,name?,title?,summary?,category?,source?,installed?}], total}`; without it the full daemon
    array passes through unchanged.
17. **Open Design service surfaces.** Added routes are device-bearer protected like the rest of `/v1/od`,
    strip caller headers, honor only the query keys named above, and never forward `x-od-workspace-*`
    (workspace-bound routines and resources stay host-side; the app is Personal-only).
    - `GET/PUT /v1/od/app-config` projects only `config.{telemetry{metrics,content},privacyDecisionAt,agentId,
      customInstructions,odNextStrategyMode}`; the PUT accepts only `telemetry{metrics?,content?}`,
      `customInstructions` (≤16,000 chars) and `privacyDecisionAt` (string/number ≤64), refusing unknown keys.
    - `GET /v1/od/vela/status` projects `{loggedIn,loginInFlight,sessionState,profile,user{plan,balanceUsd},
      account{plan,balanceUsd},authStages,loginError}`; it never returns host paths, console URLs,
      login codes or account identity fields. `GET /v1/od/media/config` keeps provider
      `{configured,source,apiKeyTail,baseUrl,model}` (URLs stripped of userinfo and secret query values) and
      `aliases{effective,env,stored}`. `GET /v1/od/orbit/status` keeps `config.{enabled,time,templateSkillId}`
      and run fields.
    - `GET /v1/od/connectors` projects each connector to `{id,name,provider,category,description?,status,
      toolCount,accountLabel?,lastError?}` (no tool schemas); `/connectors/status` and
      `/connectors/composio/config` are scrubbed. `GET /v1/od/mcp/servers` returns only
      `{servers:[{id,label,templateId,transport,enabled,authMode,url}]}` — never command, args, env, headers,
      credentials or templates. Connector/MCP OAuth and configuration remain host-side.
    - Memory responses drop `rootDir` and pass through scrub; `/memory/:id` requires `[a-z0-9_]{1,96}` and
      `PUT` accepts `{type,name,description?,body?}` with the daemon's six entry types, a non-blank name
      ≤200 chars and description ≤2,000 chars.
    - Marketplaces are projected to `{id,url,specVersion,version,trust,addedAt,refreshedAt,pluginCount,
      manifest:{name,title?,description?}}` (the single row and list omit the embedded plugin array);
      `/marketplaces/:id/plugins` returns the daemon `{plugins}` scrubbed.
    - Routine create/update bodies and automation proposal apply/reject bodies follow the daemon rules;
      reject accepts only an optional `reason` ≤2,000 chars. Proposals/templates are scrubbed like every
      other proxy response.
18. **Open Design project workspace routes.** These routes follow the website's project file panel and
    rename/list flows; they stay device-bearer protected, strip caller headers, accept no query parameters
    and are scrubbed like every other proxy response.
    - `PATCH /v1/od/projects/:id` accepts only `name`, `designSystemId` and `skillId`. `name` is a non-blank
      string of at most 200 characters after trimming (forwarded trimmed); `designSystemId` may carry one
      safe namespace colon (e.g. `user:untitled-design-system`) and `skillId` is a safe id
      (`[A-Za-z0-9._-]{1,128}`); both bindings accept `null` or `""` to clear and are forwarded as `null`.
      Unknown fields are refused before any daemon call.
    - `POST /v1/od/projects/:id/files/rename` accepts `{from, to}`, both project-relative paths without `.`
      or `..` segments, absolute prefixes, backslashes, control characters or a second percent-encoding
      layer; unknown fields are refused.
    - `DELETE /v1/od/projects/:id/files/:name` (nested relative paths allowed) deletes one project file
      through the daemon's `DELETE /api/projects/:id/raw/*` route with the same path validation.
    - `GET /v1/od/projects/:id/folders` lists folders; `POST` accepts `{name}` and `DELETE` accepts `{path}`
      (a JSON body on DELETE), both validated as project-relative paths; unknown fields are refused.
19. **Open Design project files, conversations and run UX.** Added routes are device-bearer protected,
     strip caller headers (no workspace headers, `Host`, `Origin`, `Cookie` or `Last-Event-ID` forwarding),
     honor only the query keys named here and are scrubbed like every other proxy response. All JSON
     request bodies keep the global 1 MiB cap (a larger save-message body is refused `413
     payload_too_large`; messages are limited to 1 MiB of content and 5,000 events). Multipart bodies are
     spooled under `<data_dir>/tmp`, bounded while streaming and always removed; the daemon response is
     read capped at 16 MiB. Multipart form fields are forwarded before files, preserving `dir` ordering.
     - `POST /v1/od/projects/:id/files` accepts JSON `{name, content, encoding?:"base64", overwrite?,
       artifact?, artifactManifest?, versionLabel?, versionPrompt?, parentVersionId?, versionSource?|source?}`
       (name validated as a project-relative path; `versionSource`/`source` in `ai|manual|restore`;
       `parentVersionId` `[A-Za-z0-9_-]{1,128}`; unknown fields refused) or multipart `file` (≤20 MiB) plus
       optional `name`, `versionSource`/`source`, `versionPrompt`, `versionLabel`, `parentVersionId` fields.
     - `GET /v1/od/projects/:id/files/:name` streams raw project bytes sandboxed (`Content-Security-Policy`,
       `Referrer-Policy: no-referrer`, `Cache-Control: no-store`, `nosniff`, preserved `Content-Disposition`)
       with a 256 MiB cap; literal `/preview` and `/versions` routes win over the file name. `GET
       /v1/od/projects/:id/text-preview/:name` accepts `limit` (1024..524288, forwarded) and `cacheBust`
       (non-negative integer, validated and stripped).
     - `POST /v1/od/projects/:id/upload` accepts multipart `files` (1..12 files, ≤200 MiB each, ≤512 MiB
       total) and optional project-relative `dir`; returns `{files}` scrubbed.
     - `POST /v1/od/projects/:id/archive/batch` accepts `{files:[project-relative path]}` (1..512 entries,
       unknown fields refused) and streams the daemon ZIP with its `Content-Disposition`, no sandbox CSP,
       capped at 2 GiB.
     - File versions: `GET /v1/od/projects/:id/files/:name/versions` accepts optional `bootstrap=0|1`;
       `GET .../versions/:versionId` requires `versionId` matching `[A-Za-z0-9_-]{1,128}`; `POST
       .../versions/:versionId/restore` accepts an optional `{prompt?}` (trimmed, ≤2048 bytes) and forwards
       `{}` when empty.
     - `GET/PUT /v1/od/projects/:id/tabs` accept no query. The PUT body accepts only `{tabs?:
       string[] (≤64 × ≤512 chars), active?: string|null, browserTabs?: object[] (≤32)}`; tab strings may not
       be absolute or host paths (leading `/`, `~`, drive letter, backslash, `://`, `..` segments or encoded
       separators) and `browserTabs` entries accept only `{id, label, title?, url?, iconUrl?, insertAfter?}`
       with `url`/`iconUrl` absolute http(s) URLs and bounded strings. The daemon's legacy plain `{error}`
       bodies for tabs are rendered into the gateway error envelope and scrubbed.
     - `GET /v1/od/projects/:id/events` is an SSE stream (no query, no body, no resume cursor) reusing the
       event scrubber and the 1 MiB per-event bound; `Last-Event-ID` is never forwarded.
     - `POST /v1/od/projects/:id/conversations` accepts only `{title? (≤400), sessionMode? in
       design|chat|plan, seedFromConversationId?, forkAfterMessageId?, seedMessages? (≤200 objects),
       forkFallbackMessage? {id, role, content}, forkFallbackPredecessorMessageId?}`; ids are safe ids.
       `PATCH /v1/od/projects/:id/conversations/:cid` accepts `{title? string|null ≤400, sessionMode?}` and
       requires one of them; `DELETE /v1/od/projects/:id/conversations/:cid` takes no body or query.
     - `GET /v1/od/projects/:id/conversations/:cid/messages` forwards `Accept` so the daemon may answer JSON
       (`≤16 MiB`, each message scrubbed) or `application/x-ndjson`; NDJSON is streamed with a 2 MiB
       per-record clip and a 64 MiB total cap, every record scrubbed, and a truncated/oversized/unparseable
       record ends the stream without an `end` frame. `PUT /v1/od/projects/:id/conversations/:cid/messages/:mid`
       accepts a `ChatMessage` allowlist (`id` absent or equal to `:mid`; role `user|assistant`; content
       string ≤1 MiB; events ≤5,000 objects; known fields type-checked) and rejects unknown keys and
       absolute/traversal paths in `producedFiles`/`traceObjectFiles`/`preTurnFileNames`.
     - `POST /v1/od/runs/:id/feedback` accepts `{rating: positive|negative, reasonCodes? (≤16, each ≤64,
       unique, from the daemon's 13-code allowlist), hasCustomReason?: bool, customReason? (≤2000)}`;
       presence of `projectId`, `conversationId` or `assistantMessageId` is refused before any daemon call
       with `400 invalid_request`, `detail.daemonCode = "INVALID_FEEDBACK_CONTEXT"`. `POST
       /v1/od/runs/:id/steer` accepts `{text}` (trimmed, ≤16 KiB) and passes daemon 409 refusals through as
       `409 conflict` with `detail.daemonCode` (`RUN_STEERING_UNSUPPORTED`/`RUN_STEERING_CLOSED`, or the
       daemon's code for any other 409). `GET /v1/od/run-notices` accepts `after` (non-negative integer
       ≤2^53−1) and is sent to the daemon over its loopback URL so the daemon's local-only guard passes;
       caller `Host`/`Origin` are never forwarded.
     - `POST /v1/od/projects/:id/critique/:runId/interrupt` takes no body or query, validates both ids, and
       passes daemon `202`/`404`/`409` statuses through. Any daemon `409` answer maps to `409 conflict` and
       preserves the daemon code in `detail.daemonCode`.
     - `POST /v1/od/projects/:id/figma/import` accepts multipart `file` (`.fig`, ≤64 MiB) with optional
       `notes` (≤8,192 chars); `subdir` is accepted and ignored (the daemon ignores it too); a non-empty
       `figmaUrl` is refused `409 conflict` with `detail.daemonCode = "FIGMA_URL_NEEDS_MIGRATION"` without a
       daemon call. The response is scrubbed and truncated (`files` ≤2000, `suggestedPrompt` ≤16,000 chars,
       `inventory.warnings` ≤200, `inventory.colors` ≤500, `inventory.fonts` ≤200).
     - Content-bearing fields (`text-preview` `text`, file-version `content`, conversation message
       `content`/`events`, and the saved-message response `content`/`events`) keep path-like prose intact
       (for example `/home/user/project/index.html`) while still redacting gateway credentials, daemon-host
       URLs and credential-shaped keys.
20. **JSON compression.** A complete `application/json` answer of 1 KiB or more is gzip-encoded when the
    request's `Accept-Encoding` allows it (OkHttp asks for it and decodes it by itself). `POST /v1/pair`, event
    streams, NDJSON, stored asset bytes and ranges are never encoded. The decoded body is unchanged, and the
    app's response caps apply to the decoded size.
