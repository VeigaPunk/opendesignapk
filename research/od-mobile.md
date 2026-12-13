# Open Design on mobile: live routes, run stream, and screen priorities

Captured 2026-12-11 against the dedicated daemon at `http://127.0.0.1:7476`, running Open Design
0.27.4 from `nexu-io/open-design@5898d2fe`. The daemon reported `channel:"development"`,
`packaged:false`, and `capabilities.slideRenderer:false`. No credentials were configured or used.
`environment_observed`

## Method, source roots, and evidence

- The allowlist is `OMP-OD/src/contract.ts:72-125`; daemon forwarding is
  `OMP-OD/src/client.ts:51-102`. `OMP-OD` is the omp Open Design package
  (`packages/open-design` in the oh-my-pi checkout). `documented`
- Daemon behavior was checked in `OD/apps/daemon/src`, where `OD` is the pinned Open Design
  checkout (`nexu-io/open-design@5898d2fe`). The proxy-only adapters were exercised in process through
  the real `OpenDesignClient` and `createOpenDesignRouter`, connected to the same live daemon. This
  covers status composition, HTML file previews, clip, and preview scopes without requiring the
  Android gateway to exist first. `empirically_tested`
- A disposable three-file folder and ZIP were imported. A tiny locally rendered MP4 was added solely
  to test raw-file delivery; no paid media generation or video submission occurred. Duplicate and
  imported projects were used for isolation. `empirically_tested`
- Exactly one short design run was started, using the AMR agent and `deepseek-v4.1-flash`, with a
  request to write one static `index.html` and avoid media generation, external services, and
  installs. It succeeded in 42,133 ms and produced `index.html`. Its complete stream was recorded,
  then a `Last-Event-ID` resume was checked. `empirically_tested`
- No cloud deployment, real plugin uninstall/install, brand extraction, routine execution, critique
  run, or additional agent run was attempted. Those could mutate global catalogs, consume account
  resources, or start background work. Safe validation and missing-resource responses are recorded
  instead; successful shapes for those routes are source-derived and marked accordingly.
  `operator_required`

Evidence labels used below are `documented` (pinned source), `environment_observed` (host/catalog
state), `empirically_tested` (the stated live request was executed), `unavailable` (no daemon route or
no success evidence), and `operator_required` (a configured account, device, or explicitly authorized
side effect is needed). A row can carry more than one label.

### Sanitized fixture index

All fixtures contain disposable IDs only; credentials, session keys, and host filesystem values were
removed or replaced.

| File | Contents |
| --- | --- |
| `od-fixtures/agents.json` | All agent availability states; full safe fields for the two available agents |
| `od-fixtures/catalogs.json` | Design systems, skills, plugins, all three template catalogs, brands, routines, OD media models, and conformance |
| `od-fixtures/projects.json` | Create/import/detail/files/conversations/preview/manifest/deploy-preflight/duplicate/delete responses |
| `od-fixtures/exports.json` | Every export format, status, media type, byte count, and error/body shape |
| `od-fixtures/mutations.json` | Non-destructive mutation and missing-resource responses |
| `od-fixtures/proxy-adapters.json` | Real proxy status, HTML preview, clip, scope mint, scoped HTML, and scoped SVG |
| `od-fixtures/run.json` | Run create/detail/list/cancel/result-file shapes |
| `od-fixtures/run-events.json` | All 1,242 event IDs/types, per-type field sets, redacted examples, terminal event, and resume proof |

## Contract facts the client must not miss

1. **Run creation is not the Run DTO.** `POST /runs` returns 202 with `runId`, not `{id}` or a nested
   `run`. `GET /runs/:id` returns the Run object directly; cancel returns `{ok,run}`. Project create
   and delete both return 200, not 201/204. `empirically_tested`
2. **HTML preview needs the proxy adapter.** Direct daemon `GET
   /api/projects/:id/files/index.html/preview` answered 415; the proxy correctly uses
   `/api/projects/:id/raw/index.html` and answered 200 `text/html` with `Content-Security-Policy:
   sandbox allow-scripts`. Use the Appendix A route, never a hand-built direct daemon URL.
   `empirically_tested` (`OMP-OD/src/client.ts:385-420`)
3. **Exports are heterogeneous.** HTML/PDF/PPTX/image use `POST /export`; ZIP is `GET /archive`;
   MP4 is only a raw, already-rendered project file. MP4 does not render video. `documented`
   (`OMP-OD/src/exports.ts:15-90`) and `empirically_tested`
4. **Live-artifact project scope is mandatory.** List, preview, and refresh require `projectId` in the
   query. An unscoped list returned 400 `BAD_REQUEST: projectId query parameter is required`.
   `empirically_tested`; refresh takes no JSON body. `documented`
   (`OD/apps/daemon/src/routes/live-artifact.ts:31-76,342-385`)
5. **The OD catalogs are not paginated like the gateway's own asset/job lists.** At capture, plugins
   alone were 478 records / 3,518,520 bytes. Fetch once, cache, and render lazily; do not invent
   `items/nextCursor` for these proxy responses. `environment_observed`
6. **Daemon JSON and SSE contain host-local fields.** Project/file/plugin responses can contain
   `resolvedDir`, `metadata.baseDir`, `localPath`, `source`, `resolvedSource`, and `fsPath`; run
   events can contain `cwd`, `skillRoot`, `eventsLogPath`, tool input, and a `done_key`. These are
   redacted in fixtures. The gateway should strip filesystem values and session keys before device
   delivery, and the app should not persist raw tool input. `empirically_tested`
7. **Raw Claude ZIP versus multipart matters.** Appendix A accepts raw ZIP bytes with a ZIP content
   type and the proxy wraps them as multipart field `file` for the daemon. The successful daemon
   probe below used multipart directly; an Android client of the gateway must send raw ZIP bytes, not
   multipart to `/v1/od/import/claude-design`. The limit is 100 MiB. `documented`
   (`OMP-OD/src/router.ts`, `OMP-OD/src/client.ts:493-517`; daemon
   `OD/apps/daemon/src/import-export-routes.ts:117-205`)

## Appendix A route-by-route live shapes

Paths below are relative to `/v1/od` (the source proxy uses `/api/open-design`). “Direct 404” means
the daemon has no such route and the proxy adapter is mandatory, not that the Appendix A route is
missing.

### Status and agents

| Route and request | Live response / exact shape | Evidence and source |
| --- | --- | --- |
| `GET /status` | 200 `{reachable:true, daemonUrl:"http://127.0.0.1:7476", version:"0.27.4", auth:false}`. Composed from `/api/health` + `/api/version`; health also has `ok` and AMR reporter state, while version has platform/arch/capabilities. | `empirically_tested`; `OMP-OD/src/client.ts:267-299` |
| `GET /agents` → `/api/agents` | 200 `{agents:[Agent]}`. 27 entries; `amr` and `vibe` had `available:true`, version `0.1.8` and `vibe-acp 3.2.1`, respectively, with no diagnostics. AMR exposes model options and per-million-token prices (`modelsSource:"live"`); Vibe exposes only `default` (`modelsSource:"fallback"`). Only AMR was run-tested. | `environment_observed` for both; `empirically_tested` for AMR; `OD/apps/daemon/src/routes/static-resource.ts:444` |

For the model picker, filter `available:true`, then `models[].enabled !== false`; prefer `default:true`,
otherwise the first enabled entry. AMR has `supportsCustomModel:false` and no static fallback catalog, so
never send a model ID absent from this response. Reuse `conversationId` across turns; daemon-managed ACP
session restoration does not require the app to store an OpenCode session ID. `documented`
(`OD/apps/daemon/src/runtimes/defs/amr.ts:671-705`); the selected default was also observed live.
`environment_observed`

### Projects, files, conversations, and previews

| Route and request | Live response / exact shape | Evidence and source |
| --- | --- | --- |
| `GET /projects` | 200 `{projects:[]}` before fixtures were created. Optional proxy query keys are `view`, `owner`, `visibility`. | `empirically_tested`; `OMP-OD/src/client.ts:133-156` |
| `POST /projects` `{id?,name,metadata?,skillId?,designSystemId?,…}` | Proxy supplies a UUID when `id` is absent. 200 `{project,conversationId,appliedPluginSnapshotId?}`; `project` includes id/name/metadata/timestamps. `name` is required; `metadata.baseDir` is forbidden here. | `empirically_tested`; `OD/apps/daemon/src/routes/project/index.ts:3936-4010,4582-4620` |
| `GET /projects/:id` | 200 `{project,resolvedDir}`. The latter is host-local and should not cross the device boundary. | `empirically_tested`; daemon project route |
| `DELETE /projects/:id` | 200 `{ok:true}` for the duplicate; optional `shareResiduals` are documented. Delete cancels project runs and removes the project. | `empirically_tested`; `OD/apps/daemon/src/routes/project/index.ts:5626-5696` |
| `GET /projects/:id/files` | 200 `{files:[{name,path,localPath,type,size,mtime,kind,mime,artifactKind?,artifactManifest?}]}`. `localPath` was redacted in the fixture. | `empirically_tested`; `OMP-OD/src/workspace.ts` `ProjectFile` |
| `GET /projects/:id/files/:name/preview` | Direct HTML document-preview URL: 415 `{error:{code:"UNSUPPORTED_MEDIA_TYPE",…}}`. Real proxy route: 200 HTML bytes, sandbox CSP. SVG/raw sibling: 200 `image/svg+xml`. Non-media documents use structured preview JSON. | `empirically_tested`; `OMP-OD/src/client.ts:385-420` |
| `GET /projects/:id/conversations` | 200 `{conversations:[{id,projectId,title,sessionMode,messageCount,createdAt,updatedAt}]}`; import created a zero-message design conversation. | `empirically_tested`; daemon conversations route |
| `GET /projects/:id/preview-url` | Daemon 200 `{url,file,csp,iframeSandbox,opaqueOrigin,expiresAt}`. Proxy preserves metadata but rewrites `url` to its own file-preview route so the daemon scope is not exposed. Optional `?file=`. | `empirically_tested`; `OMP-OD/src/client.ts:422-437` |
| `POST /projects/:id/duplicate` `{name?}` | 200 `{project,conversationId,copiedFiles:string[]}`. Files, artifact manifests, and tab state are copied. | `empirically_tested`; `OD/apps/daemon/src/routes/project/index.ts:4826-4948` |

### Runs and the live event stream

Minimal mobile create body: `{projectId,message,agentId?,model?,conversationId?,clientRequestId?}`.
Additional source-supported fields include `designSystemId`, `skillId`, `skillIds`, `effort`,
`serviceTier`, `mediaExecution`, and plugin snapshot/input fields. `documented`
(`OD/apps/daemon/src/routes/runs.ts:1412-1930`)

| Route and request | Live response / exact shape | Evidence and source |
| --- | --- | --- |
| `GET /runs` | 200 `{runs:[Run],awaitingInputProjectIds:[],awaitingInputConversationIds:[]}`. Daemon supports `projectId`, `conversationId`, `status`; the tested filter was `?projectId=opd-recon-run&status=succeeded`. | `empirically_tested`; `OD/apps/daemon/src/routes/runs.ts:2986-3068` |
| `POST /runs` | 202 `{userSubmission?,runId,conversationId,assistantMessageId,clientRequestId,reused,resumed,appliedPluginSnapshotId?,pluginId?,taskExecutionId?,strategyTask?}`. The test returned `reused:false,resumed:false`. | `empirically_tested`; `OD/apps/daemon/src/routes/runs.ts:2790-2920` |
| `GET /runs/:id` | 200 Run directly: `id,status,projectId,conversationId,assistantMessageId,agentId,createdAt,updatedAt,startedAt,terminalAt,cancelRequested,exitCode,signal,error,errorCode,artifactCount,artifactPaths,…`. Terminal detail adds `deliverableValid`, `deliverableValidation`, and entry/kind when valid. Test: `status:"succeeded"`, `exitCode:0`, `deliverableValidation:"valid"`. | `empirically_tested`; `OD/apps/daemon/src/routes/runs.ts:3214-3269` |
| `POST /runs/:id/cancel` | Empty body is sufficient. On the already-succeeded run, 200 `{ok:true,run:{…}}` with unchanged status. Active cancellation is source-documented but was not destructively tested. | `empirically_tested` for terminal behavior; `documented` for active cancellation |
| `GET /runs/:id/events` | 200 `text/event-stream`, `Cache-Control:no-cache,no-transform`, `X-Accel-Buffering:no`. Numeric SSE `id`, named `event`, one JSON `data` line, blank-line framing. One `: keepalive` comment was observed; source sets the interval to 25 seconds. Full stream ended after `end`; resume with `Last-Event-ID:1240` replayed only IDs 1241 and 1242 and closed. | `empirically_tested`; `OD/apps/daemon/src/routes/runs.ts:3271-3282`, `OD/apps/daemon/src/server.ts:1861,3117` |

**Observed event order and fields.** `empirically_tested`; complete schemas and redacted examples are
in `od-fixtures/run-events.json`.

| SSE `event` | Observed count | `data` contract and mobile treatment |
| --- | ---: | --- |
| `pipeline_stage_started` | 3 | `{kind,runId,snapshotId,stageId,iteration,startedAt}`; stages were discovery, plan, generate. These arrived **before** `start`. |
| `pipeline_stage_completed` | 3 | `{kind,runId,snapshotId,stageId,iteration,completedAt,converged}`. |
| `diagnostic` | 5 | Envelope with `type`; observed `native_session_recovery`, `skill_discovery_policy`, `deliverable_syntax_validation`, and `runtime_close`. `runtime_close` carried `status:"succeeded",exit_code:0`. |
| `start` | 1 | `runId,agentId,bin,streamFormat,projectId,cwd,model,reasoning,serviceTier,toolTokenExpiresAt,strategyTask`. Do not assume it is the first event; strip `cwd` and token-related metadata at the gateway. |
| `agent` | 1,228 | Envelope discriminated by `type`; see below. |
| `stderr` | 1 | `{chunk:string}`; render as bounded diagnostic text, not as a terminal failure by itself. |
| `end` | 1 | Terminal event: `status,code,signal,terminalAt,artifactCount,artifactPaths,endedWithUnfinishedWork,resumable,retryable,failureCategory,failureDetail,failureAction,deliverableSyntaxValidation,strategyTask`. Test values included `status:"succeeded",code:0,artifactCount:1,artifactPaths:["index.html"]`. |

Observed `agent.type` values and fields:

- `thinking_start` (1), `thinking_delta` (1,145; `{type,delta}`), `text_delta` (1; `{type,delta}`).
  Coalesce deltas and cap retained text; reasoning is not a final answer. `empirically_tested`
- `status` (18; `{type,label,model?,elapsedMs?,ttftMs?}`), `usage` (1; `{type,usage,durationMs}`).
  `empirically_tested`
- `tool_use` (5), `tool_in_flight` (6), and `tool_result` (5). Tool starts carry `id,name,input,
  startedAt`; results carry `toolUseId,content,isError,completedAt`. Correlate by ID but tolerate the
  extra in-flight event; never display unbounded raw input/content. `empirically_tested`
- `diagnostic` (45) with `name`, lifecycle `phase/status`, model/provider, usage, timeout, and raw ACP
  shape metadata; `done_key` (1) with a session-like `key` that must be redacted; and singleton
  `native_session_recovery`, `skill_discovery_policy`, `deliverable_syntax_validation` envelopes in
  this stream. Unknown subtypes must be ignored safely. `empirically_tested`

For reconnect, refetch `GET /runs/:id`, then resume SSE with the largest numeric ID already processed.
Treat `end` as the stream terminal, not as a replacement for the detail DTO. `Run.status` remains the
authoritative `queued|running|succeeded|failed|canceled` state for restoration. `documented` and
`empirically_tested`

### Export and deploy

`POST /projects/:id/export` accepts `{format:"html"|"pdf"|"pptx"|"mp4"|"zip"|"image",fileName?,
title?,deck?,imageFormat?,width?,height?,versionId?}`. If `fileName` is absent, the proxy reads the
manifest and chooses `entryFile` (or the first `.mp4` for MP4). `documented`
(`OMP-OD/src/exports.ts:15-90`)

| Route / format | Headless live result | Evidence |
| --- | --- | --- |
| `GET /projects/:id/export/manifest` | 200 `{schema:"open-design.project-export-manifest.v1",projectId,projectName,generatedAt,entryFile,files:[ProjectFile+included/role/reasons],artifacts:[…]}`. | `empirically_tested` |
| `POST …/export`, `html` | **Works:** 200 `text/html`, 1,010 bytes; same-project CSS was inlined. Remote dependencies remain external by source design. | `empirically_tested`; `OD/apps/daemon/src/import-export-routes.ts:1564-1600` |
| `POST …/export`, `zip` | **Works:** 200 `application/zip`, 6,324 bytes; entries included the three source files, MP4, `DESIGN-HANDOFF.md`, and `DESIGN-MANIFEST.json`. Proxy maps this to `GET /archive`. | `empirically_tested` |
| `POST …/export`, `mp4` | **Works only for an existing file:** 200 `video/mp4`, 960 bytes from `/raw/fixture.mp4`. No export/render occurred; no MP4 means proxy 404. | `empirically_tested`; `documented` |
| `POST …/export`, `pdf` | **Not available on this daemon:** 501 `{error:{code:"UPSTREAM_UNAVAILABLE",message:"screenshot export is only available in the desktop runtime"}}`. | `empirically_tested`; `environment_observed` (`slideRenderer:false`) |
| `POST …/export`, `pptx` | Same 501. It requires the desktop screenshot renderer and a deck; editable PPTX is not forwarded by this proxy route. | `empirically_tested`; `documented` |
| `POST …/export`, `image` | Same 501. No headless raster export was available. | `empirically_tested`; `environment_observed` |

| Deploy route | Request / response | Evidence and source |
| --- | --- | --- |
| `POST /projects/:id/deploy/preflight` `{fileName,providerId?}` | 200 `{providerId,entry,files:[{path,size,mime,sourcePath}],totalFiles,totalBytes,warnings}`. Fixture: 3 files, 896 bytes, no warnings. No provider token needed. | `empirically_tested`; `OD/apps/daemon/src/routes/deploy.ts:228-270` |
| `POST /projects/:id/deploy` `{fileName,providerId?,target?,cloudflarePages?}` | Explicit Vercel `target:"production"` safely returned 400; real preview deployment was not attempted. Source success is 200 `DeploymentInfo`; missing tokens produce provider-specific codes. | `empirically_tested` for guard; `documented` for success; `operator_required` for deployment |
| `GET /projects/:id/deployments` | 200 `{deployments:[]}`. | `empirically_tested` |

### Design systems, skills, plugins, and templates

| Route | Live response / request shape | Evidence and source |
| --- | --- | --- |
| `GET /design-systems` | 200 `{designSystems:[…]}`, 152 entries; summaries include id/title/category/summary/swatches/surface/source/status/isEditable. | `environment_observed`, `empirically_tested` |
| `GET /design-systems/:id` | 200 detail spreads fields at top level **and** repeats `designSystem`; includes Markdown `body` and `packageInfo`. | `empirically_tested`; `OMP-OD/src/catalog.ts` |
| `GET /design-systems/:id/preview` | 200 `text/html`, 12,061 bytes for `agentic`; raw response through proxy with sandbox CSP. | `empirically_tested` |
| `GET /design-systems/:id/showcase` | 200 `text/html`, 6,381 bytes for `agentic`. | `empirically_tested` |
| `POST /design-systems/import` `{source:"local",baseDir,…}` | Missing test folder returned 400 `{error:{code:"BAD_REQUEST",message:"local project path was not found"}}`. Source success is 201 `{designSystem,tokenContractRebuild?}`. GitHub uses `{source:"github",githubUrl,branch?,…}`; shadcn uses `{source:"shadcn",reference,…}`; local path is on the daemon host. | `empirically_tested` for error; `documented` for success; `operator_required` for a real import |
| `GET /skills` | 200 `{skills:[…]}`, 169 entries. | `environment_observed`, `empirically_tested` |
| `GET /skills/:id` | 200 skill fields plus `body` (the full `SKILL.md`). | `empirically_tested`; `OD/apps/daemon/src/routes/static-resource.ts:526` |
| `GET /skills/:id/example` | Optional per skill: `motion-design` returned 404 text; `magazine-poster` returned 200 `text/html`, 8,538 bytes. Handle 404 as “no example,” not catalog failure. | `empirically_tested`; `OD/apps/daemon/src/routes/static-resource.ts:900-1057` |
| `GET /plugins` | 200 `{plugins:[…]}`, 478 entries / 3.52 MB. Records include manifest, trust, capabilities, source, and install timestamps. Host source paths need stripping. | `environment_observed`, `empirically_tested` |
| `GET /plugins/:id` | 200 the plugin record directly, not `{plugin:…}`. | `empirically_tested` |
| `POST /plugins/install` `{source}` | Empty body returned 400 `{error:"source is required"}`. A successful install is raw SSE: `progress`, then `success` or `error`, with `kind`, plugin/warnings/message fields; early failures are JSON. | `empirically_tested` for validation; `documented` for SSE; `operator_required` for install |
| `POST /plugins/:id/apply` `{inputs?,grantCaps?,locale?}` | 200 `{ok:true,query,trust,capabilitiesGranted,capabilitiesRequired,appliedPlugin,projectMetadata,warnings,manifestSourceDigest,…}`. This computes an apply package; it does not itself run an agent. Missing required inputs can be 422 `{error:"missing_inputs",fields}`. | `empirically_tested`; `OD/apps/daemon/src/routes/plugins/index.ts:426-451,668-700` |
| `POST /plugins/:id/uninstall` | Missing ID returned 404 `{error:"plugin not found"}`. Source success is `{ok,removedFolder?,warning?}`; no real uninstall was attempted. | `empirically_tested` for error; `documented` for success; `operator_required` |
| `GET /templates` | 200 `{templates:[]}`; empty is a valid catalog, not an error. | `empirically_tested` |
| `GET /design-templates` | 200 `{designTemplates:[…]}`, 126 entries, using skill-shaped records. | `environment_observed`, `empirically_tested` |
| `GET /prompt-templates` | 200 `{promptTemplates:[…]}`, 106 entries. The list strips full `prompt`; entries include id/surface/title/summary/category/tags/source/model/aspect/previewImageUrl. | `empirically_tested`; `documented` (`OMP-OD/src/catalog.ts`) |

### Brands and live artifacts

| Route | Live response / request shape | Evidence and source |
| --- | --- | --- |
| `GET /brands` | 200 `{brands:[]}` at capture. | `empirically_tested` |
| `GET /brands/:id` | Missing ID returned 404 `{error:"brand not found"}`. Source detail is brand + metadata/extraction state; see `BrandDetailResponse`. | `empirically_tested` for error; `documented` (`OMP-OD/src/catalog.ts`) |
| `POST /brands/extract` `{name,url?,html?}` | Direct daemon `/api/brands/extract` is 404: this is a proxy adapter. URL-only returns extraction-start `{id,projectId,conversationId,sourceUrl,status:"extracting",…}`; with HTML it can return finalized `{id,brand,designSystemId,projectId,files}`. The underlying empty brand start returned 400; missing-brand HTML finalization returned 404. No extraction was started. | `documented` (`OMP-OD/src/clip.ts:78-117`); `empirically_tested` for underlying errors; `operator_required` for background work |
| `GET /live-artifacts?projectId=…` | 200 `{artifacts:[]}` for the imported project. No query → 400 `BAD_REQUEST`. | `empirically_tested` |
| `GET /live-artifacts/:id/preview?projectId=…&variant=…` | Missing artifact returned 404 `{error:{code:"LIVE_ARTIFACT_NOT_FOUND",message:"live artifact not found"}}`. Success is raw rendered HTML (or template/rendered source), with sandbox CSP. | `empirically_tested` for error; `documented` for success |
| `POST /live-artifacts/:id/refresh?projectId=…` | No body. Missing artifact returned the same 404 code. Source success: `{artifact,refresh:{id,status:"succeeded",refreshedSourceCount}}`; refresh permission and source type can make it unavailable. | `empirically_tested` for error; `documented`; `operator_required` for a real refresh |

### OD media, imports, critique, routines, clip, and preview scopes

| Route | Live response / request shape | Evidence and source |
| --- | --- | --- |
| `GET /media/models` | 200 `{providers,image,video,audio:{music,speech,sfx},aspects,videoLengthsSec,audioDurationsSec}`. Counts: 26 providers, 54 image, 34 video, 4 music, 8 speech, 2 sfx. This static OD catalog is distinct from the AMR native schema catalog. | `environment_observed`, `empirically_tested`; `OD/apps/daemon/src/routes/media.ts:691` |
| `GET /projects/:id/media/tasks` | 200 `{tasks:[]}`. Optional `includeDone` query is proxy-allowlisted. | `empirically_tested` |
| `POST /import/claude-design` | Direct daemon multipart `file=<ZIP>` returned 200 `{project,conversationId,entryFile:"index.html",files:["index.html","styles.css","asset.svg"]}`. Through Appendix A, send raw ZIP bytes. HTML entry is required. | `empirically_tested`; `OD/apps/daemon/src/import-export-routes.ts:117-205` |
| `POST /import/folder` `{path}` or `{baseDir}` | 200 `{project,conversationId,entryFile:"index.html"}`. The path must be absolute on the daemon host; the project references the folder rather than copying it. | `empirically_tested`; `OD/apps/daemon/src/import-export-routes.ts:371-640` |
| `POST /projects/:id/critique` | Direct daemon route returned 404. The proxy instead starts a normal run with a five-dimension critique prompt and returns the same 202 run-create shape. It was not started because only one run was authorized. `CRITIQUE_THEATER_RETIRED=true` means no separate critique orchestrator. | `documented` (`OMP-OD/src/client.ts:439-456`, `OD/apps/daemon/src/critique/rollout.ts`); `empirically_tested` for direct 404 |
| `GET /critique/conformance` | 200 `{window:{days:14,history:[]},decision:{kind:"hold",current:"M0",reason:"insufficient data: 0 / 14 days observed",passingDays:0,observedDays:0}}`. | `empirically_tested` |
| `GET /routines` | 200 `{routines:[]}`. | `empirically_tested` |
| `POST /routines/:id/run` | Missing routine returned 404 `{error:"routine not found"}`. Source success is 202 `{routine,run,projectId,conversationId,agentRunId}`; it starts asynchronous work and is not completion. | `empirically_tested` for error; `documented`; `operator_required` for execution |
| `POST /clip` | Real proxy 200 `{project:{id,name,skillId,designSystemId,createdAt,updatedAt,lastUserQueryAt}}` for `{url,title,html,selectionHtml,target:{newProjectName}}`. Direct daemon `/api/clip` returned 404. Existing-project and `asBrand` targets are source-documented. | `empirically_tested`; `OMP-OD/src/clip.ts:120-197` |
| `POST /projects/:id/preview-scope` `{entry?}` | Real proxy 200 `{scope:<43-char base64url>,url:"/api/open-design/preview/<scope>/index.html",expiresAt:<epoch-ms>}`. Scope is 32 random bytes, 30-minute TTL, in-memory, project-bound. Direct daemon route returned 404. The gateway must rebase `url` to `/v1/od/preview/…`. | `empirically_tested`; `OMP-OD/src/preview-scope.ts`, `router.ts:207-330` |
| `GET /preview/:scope/*path` | Scoped `index.html` and sibling `asset.svg` both returned 200 with correct media types, `Cache-Control:no-store`, `X-Content-Type-Options:nosniff`, `Referrer-Policy:no-referrer`, and `Content-Security-Policy:sandbox allow-scripts`. No bearer/Origin is required; unknown/expired/unsafe paths are bare 404 by source. | `empirically_tested`; `documented` |

### Clip behavior for Android share

The clip adapter does not fetch a page, render a screenshot, or invoke an agent. With supplied HTML it
uploads that HTML; without HTML it creates a small reference page containing title/URL and optional
selection. A plain shared URL is therefore a link reference, not a web clone. Screenshot PNG must be
base64 with a real PNG signature and ≤10 MiB; HTML/selection are each capped at 16 MiB. `documented`
(`OMP-OD/src/clip.ts:143-197,277-365`). The supplied-HTML project flow succeeded headlessly.
`empirically_tested`

## Recommended mobile information architecture

### First-class screens or guided flows

| Surface | Recommendation and reason |
| --- | --- |
| Projects + project detail | Primary Design tab: list/create, files, conversations, duplicate, delete, folder/ZIP import entry points. These routes are synchronous, reliable, and fully exercised. |
| Run composer + live run detail | First-class screen with agent/model picker, prompt, design-system/skill selections, reconnecting SSE, bounded coalesced answer/reasoning, tool activity, cancel, and result artifacts. Handle pipeline-before-start and unknown agent subtypes. |
| Sandboxed project preview | First-class project destination using preview-scope URLs in a WebView with no gateway bearer, scripts only as required by the scoped CSP, external HTTP(S) links handed to the browser, and no automatic remote image loading in untrusted lists. |
| Export sheet | Manifest-driven entry/file picker and format capabilities. Offer HTML, ZIP, and existing MP4 here; show PDF/PPTX/image as unavailable on this daemon instead of implying success. Completed gateway exports should appear in Library. |
| Design-system and template pickers | Guided creation/run configuration screens with search, swatches, detail, and optional HTML preview. They need not be top-level tabs, but they deserve more than raw JSON lists. |
| Clip | First-class receive-share destination and project action. Clearly distinguish “save reference” from “clip supplied HTML/screenshot”; do not promise cloning for a URL alone. |
| ZIP import | First-class document-picker action using raw ZIP bytes. Folder import belongs in an advanced host-path flow because an Android content URI is not a daemon path. |

### List/detail or project-secondary surfaces

| Surface | Recommendation |
| --- | --- |
| Skills | Searchable list/detail with Markdown and optional example action; no top-level tab. |
| Plugins | Catalog list/detail, trust/capability badges, apply-input form; install/uninstall in an advanced management screen with SSE progress and explicit confirmation. Avoid loading all 478 rich records into Compose at once. |
| Brands | List/detail with extraction status and design-system link; extraction is a secondary guided action because URL-only starts background work. |
| Live artifacts | Project-scoped list/detail/preview only; no global screen. Refresh appears only when permission/source metadata allows it. |
| OD media models/tasks | Reuse model metadata inside Studio and show generation inside project detail: Appendix A exposes the daemon's `POST /api/projects/:id/media/generate` and `POST /api/media/tasks/:id/wait` through the gateway (`POST /v1/od/projects/{id}/media/generate` answers `202` with an `od.media` job; `POST /v1/od/media/tasks/{id}/wait` answers the task snapshot), so generation is a project action with job progress over `/v1/events`, never a separate media screen. |
| Deployments | Project detail section with preflight and a strongly confirmed external-deploy action; not a primary destination. |
| Routines | List/detail/run action only. There is no Appendix A create/edit route, and 202 means started. |
| Critique/conformance | Critique is a project overflow action that creates a normal run; conformance is a small status/detail view, not a mobile feature screen. |

## Gateway and client change requests

1. **Clarify run-list query forwarding.** The daemon uses `projectId`, `conversationId`, and `status`,
   while `OMP-OD/src/client.ts:139-153` currently allowlists only `after` for `runs`. Add these three
   query keys to the Appendix A/client contract so project-scoped restoration works through `/v1/od`.
   `documented` + `empirically_tested` against the daemon.
2. **Document required live-artifact queries.** Appendix A should show
   `GET /live-artifacts?projectId=…`, preview `?projectId=…&variant=…`, and refresh
   `?projectId=…`; refresh has no body. `empirically_tested`.
3. **Add an OD sanitization rule.** Before forwarding daemon JSON or run SSE to Android, remove or
   redact host paths (`resolvedDir`, `baseDir`, `localPath`, `resolvedSource`, `fsPath`, `cwd`,
   `skillRoot`, `eventsLogPath`), `done_key.key`, and token-related metadata. Preserve event IDs/types
   and user-safe status/artifact fields. `empirically_tested`.
4. **State export capability honestly.** Record that PDF/PPTX/image require the desktop screenshot
   renderer and return 501 on the dedicated headless daemon; MP4 only downloads an existing project
   file. The export Job should surface `not_configured`/upstream detail rather than create a failed
   empty asset. `empirically_tested`.
5. **State raw ZIP request semantics.** Appendix A should explicitly say raw ZIP bytes (not multipart)
   with the accepted ZIP content types and 100 MiB cap. `documented`.
6. **Optional mobile catalog summaries.** If the gateway wants response caps below 4 MiB, add a
   documented summary projection for plugins (and potentially skills) rather than silently truncating
   the daemon array. Until then, clients must accept the full 3.52 MB plugins response and cache it.
   `environment_observed`; this is a design proposal, not an existing route.
