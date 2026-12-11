# Open Design daemon run/task telemetry: source audit and opt-out contract

Status: research complete; no runtime setting was changed. The daemon at `127.0.0.1:7476` was
read-only inspected and was not restarted, stopped, or reconfigured.

Pinned source: `nexu-io/open-design@5898d2fe6b4fe3696dac5b813a52a2ddeabbff45` (reported app version
`0.27.4`). All source paths below are relative to that checkout. The live daemon runs that source
tree from `apps/daemon` via `node dist/cli.js --port 7476 --host 127.0.0.1 --no-open`.

Source aliases used below: `ROLLOUT` is the pinned [task observation rollout implementation](https://github.com/nexu-io/open-design/blob/5898d2fe6b4fe3696dac5b813a52a2ddeabbff45/apps/daemon/src/observability/task%2Dobservation-rollout.ts);
`AGGREGATE` is the pinned [task observation aggregation implementation](https://github.com/nexu-io/open-design/blob/5898d2fe6b4fe3696dac5b813a52a2ddeabbff45/apps/daemon/src/observability/task%2Dobservation-aggregation.ts).

## Evidence labels

Every material claim is tagged with one of these labels:

- **documented** — stated by a repository document shipped with the pinned source, or by an
  unambiguous source-code contract at the pinned commit. Where the distinction matters I write
  **documented (source)**.
- **environment_observed** — read from the live daemon or its files without changing state.
- **empirically_tested** — executed locally against the built daemon modules, with no network send.
- **unavailable** — no source or documentation support was found; stated as a gap.
- **operator_required** — an action the integrating owner must take; this audit did not perform it.

## Answer for the integrating owner

### Short version

The exact transport switch that removes the `kind: "vela"` sink to
`https://amr-api.open-design.ai` is:

```text
OPEN_DESIGN_VELA_TELEMETRY=0
```

Accepted off values are `0`, `false`, `off`, and `no`, case-insensitive and trimmed
(`apps/daemon/src/langfuse-trace.ts:504-507`). Any other value, including an empty string or an
unset variable, leaves the Vela sink enabled.

This is an internal, undocumented operator flag. It is not described in `PRIVACY.md`, `README.md`,
`QUICKSTART.md`, `apps/daemon/DIAGNOSTICS.md`, or the changelog. Its behavior is established by source
reading and by the tests that use it as an offline default
(`apps/daemon/tests/setup.ts:49`, `apps/daemon/tests/langfuse-trace.test.ts:246-321`). Treat it as
**documented (source)**, not as a public compatibility promise.

On this specific daemon, `OPEN_DESIGN_VELA_TELEMETRY=0` is sufficient to stop run/task telemetry to
`amr-api.open-design.ai` because the process has no relay URL, no Langfuse credentials, and no
PostHog key in its environment (see “Live daemon observation”). With no Vela and no fallback, the
resolved sink becomes `{ kind: "none", host: null, protocol: null }` and the exporter makes no
network call (**empirically_tested**; see “Local checks”).

### Important distinction: this disables a transport, not necessarily all telemetry

`OPEN_DESIGN_VELA_TELEMETRY=0` disables the Vela sink branch. If `OPEN_DESIGN_TELEMETRY_RELAY_URL` is
set, completed-run, task, and feedback batches fall back to that relay instead
(`apps/daemon/src/langfuse-trace.ts:469-490`, `515-552`). Packaged builds can bake a relay URL into
the sidecar environment (`apps/packaged/src/config.ts:42`, `apps/packaged/src/sidecars.ts:727`), so
“Vela off” can mean “telemetry moved to `telemetry.open-design.ai`”, not “telemetry off”.

For a hard stop independent of transport configuration, use the product consent gate:

```jsonc
// PUT /api/app-config body; persisted in <data-dir>/app-config.json
{ "telemetry": { "metrics": false } }
```

`metrics: false` is the master switch; `content: false` also blocks the run-quality trace because
both must be `true` for this channel (`apps/daemon/src/observability/run-exporter.ts:33-59`,
`apps/daemon/src/langfuse-bridge.ts:1569-1573`, `apps/daemon/src/langfuse-trace.ts:3073-3079`).
This is the same control documented as **Settings → Privacy → Anonymous metrics** and
**Conversation and tool content** (`PRIVACY.md:24-35`, `51-56`). It takes effect on the next event
without a daemon restart because the daemon re-reads `app-config.json` per report
(`apps/daemon/src/langfuse-bridge.ts:1569-1575`).

### Do not confuse these with the task observation mode

`OD_NEXT_TASK_OBSERVABILITY_MODE` controls task aggregation, not run telemetry as a whole
(`ROLLOUT:249-278`):

- unset, empty, or `auto` → `send` (default);
- `send` → task hierarchy delivery enabled;
- `observe` → local task observation only, no network delivery;
- `off` → task hierarchy disabled, with reason `mode_not_send`;
- any other value → `off`.

`off` is **not sufficient** to stop `amr-api` traffic. When task mode is not `send`, the finalized
message reporter falls through to the single-Run compatibility exporter
(`apps/daemon/src/server.ts:2470-2517`), which still selects the `vela` sink and sends an
`open-design-turn` trace. Use `OPEN_DESIGN_VELA_TELEMETRY=0` (plus no fallback) or the consent gate
for a real stop.

## Live daemon observation

These facts were read from the running process and its HTTP surface. Nothing was mutated.

- The listener on `127.0.0.1:7476` is a Node daemon (`node dist/cli.js --port 7476 --host
  127.0.0.1 --no-open`) with `OD_DATA_DIR` pointing at its data directory. **environment_observed**
- The process environment contains `OD_DATA_DIR` but no `OPEN_DESIGN_TELEMETRY_RELAY_URL`,
  `OPEN_DESIGN_TELEMETRY_*`, `OPEN_DESIGN_VELA_TELEMETRY`, `VELA_CONTROL_KEY`, `VELA_API_URL`,
  `LANGFUSE_*`, or `POSTHOG_*` variables. **environment_observed**
- The daemon startup logs contain the two independent facts that are often quoted together:
  - `[telemetry] effective run sink { kind: 'vela', host: 'amr-api.open-design.ai', protocol: 'https' }`
  - `[telemetry] effective task observation rollout { requestedMode: 'auto', mode: 'send',
    effectiveMode: 'send', environment: 'development',
    effectiveSink: { kind: 'vela', host: 'amr-api.open-design.ai', protocol: 'https' },
    taskProtocol: 'legacy-v1', readyToSend: true, schemaReady: true, blockedReason: null }`

  **environment_observed.** The rollout's internal tag field is omitted because it is not
  contract-relevant. “`kind vela`” is the sink; “`mode send`” is the task observation
  rollout mode. They are separate log lines and separate concepts, not one enum.
- `GET /api/app-config` on the live daemon returned
  `{"config":{"telemetry":{"metrics":true,"content":true}}}`. **environment_observed.** No
  `app-config.json` existed in the data directory at observation time, so these are the fresh-install
  defaults from `apps/daemon/src/app-config.ts:722-740`.
- The daemon user's AMR profile store exists at `~/.amr/config.json` and contains a `prod` profile
  entry. Keys and values were not read. This is why a Vela control key is available even though
  `VELA_CONTROL_KEY` is absent from the process environment: `readVelaControlApiContext` falls back
  to the stored profile (`apps/daemon/src/integrations/vela.ts:859-889`), whose default config path is
  `~/.amr/config.json` (`apps/daemon/src/integrations/vela.ts:445-455`). **environment_observed.**

## Exact sink-selection path

The daemon resolves the single-run, task, and feedback sinks through one function family
(`apps/daemon/src/langfuse-trace.ts`):

1. `readTaskTelemetrySinkConfig` and `readFeedbackTelemetrySinkConfig` delegate to
   `readRunTelemetrySinkConfig` (`:497-501`, `:548-552`).
2. `readRunTelemetrySinkConfig` first checks `isVelaTelemetryEnabled(env)` (`:504-507`, `:519`).
3. If Vela is enabled and `readVelaControlApiContext` yields a non-empty control key, the sink is
   `kind: "vela"`, with `apiUrl` defaulting to `https://amr-api.open-design.ai`, a 20-second default
   timeout, and one default retry (`:519-539`; defaults at `:71-79`).
4. The control key comes from `VELA_CONTROL_KEY` (environment or the daemon's configured AMR env) or
   from the selected stored AMR profile. The endpoint comes from `VELA_API_URL`, the stored profile
   `apiUrl`, or the default (`apps/daemon/src/integrations/vela.ts:859-905`).
5. If Vela is disabled, empty, or has no control key, resolution falls through to
   `readTelemetrySinkConfig`: `OPEN_DESIGN_TELEMETRY_RELAY_URL` first, then direct
   `LANGFUSE_PUBLIC_KEY` + `LANGFUSE_SECRET_KEY`, otherwise `null` (`:469-490`).
6. A `null` sink produces `not_expected / missing_sink_config`, not a failed product operation
   (`apps/daemon/src/observability/run-exporter.ts:51-57`;
   `apps/daemon/src/langfuse-trace.ts:3082-3096`).

The flag is read from `process.env` each time a sink is resolved, but a running Node process cannot
change its own environment. Applying a new value therefore requires starting the daemon with that
value in its launch environment. **operator_required.** On this host the live daemon was not started
with it, which is why the observed sink is still Vela.

## What is sent, where, and when

### Destination and wire shape

For the Vela branch, the daemon sends:

```text
POST https://amr-api.open-design.ai/api/v1/open-design/telemetry
Authorization: Bearer <AMR control key>
Content-Type: application/json
Idempotency-Key: <durable run/task delivery key, or sha256 of the canonical envelope>
```

The endpoint is assembled at `apps/daemon/src/langfuse-trace.ts:2744-2755`. The idempotency header
uses the durable run/task key when supplied, otherwise `velaIdempotencyKey(envelope)` (`:2732`,
`:2694-2704`; durable key at `apps/daemon/src/observability/delivery-state.ts:31-35`). The body is a
versioned envelope (`:2642-2651`, `:2678-2692`):

```jsonc
{
  "version": 1,
  "installationId": "<random installation id>",
  "events": [
    { "id": "od-<sha256>", "kind": "trace|span|generation|event|score",
      "timestamp": "<ISO-8601>", "data": { /* Langfuse-shaped body */ } }
  ]
}
```

`kind` mapping is `trace-create → trace`, `span-create → span`, `generation-create → generation`,
`event-create → event`, `score-create → score` (`:2626-2632`). A `202` response is success; a
`receipt.clientTraceId`/`receipt.scopedTraceId` may be persisted as the accepted trace identity
(`:2757-2769`).

### Single-Run trace

Trigger: a Run reaches a terminal state and its final assistant message is finalized, or the
15-second terminal fallback fires (`apps/daemon/src/server.ts:2041-2042`, `:8610-8640`). The
single-Run reporter is `reportRunCompletedFromDaemon` (`apps/daemon/src/langfuse-bridge.ts:1564`) and
then `reportRunCompleted` (`apps/daemon/src/langfuse-trace.ts:3206-3212`).

Trace identity and top-level fields (`apps/daemon/src/langfuse-trace.ts:2192-2209`):

- trace name `open-design-turn`;
- `id` = Run id; `sessionId` = conversation id; `userId` = installation id;
- tags `open-design`, `project:<id>`, and conditionally `agent:<id>`, `model:<id>`, `skill:<id>`;
- environment, app release, start time;
- input/output text when both consent flags are true.

Metadata includes run status, error/error code, failure classification, timings, stderr/stdout tails
on failed/canceled runs, diagnostics, event/tool/error counts, token usage, cost and pricing source,
retry facts, runtime and OS facts, client type, app/CLI versions, prompt-stack hashes and
section-level diagnostics, skill discovery facts, strategy rollout facts, deliverable syntax
results, and artifact/attachment
manifests (`apps/daemon/src/langfuse-trace.ts:2048-2172`). The full trace batch also contains spans,
generation observations, tool observations, events, and timing spans
(`apps/daemon/src/langfuse-trace.ts:2192-2400`). When task mode is `send` and the Task delivery
row owns the Run, the Task aggregate suppresses this single-Run trace
(`apps/daemon/src/server.ts:2484-2515`); the single-Run path is the fallback when task mode is
`off`/`observe`, when the Task is not eligible, or when a claim fails.

### Task hierarchy trace

Trigger: the strategy task reaches a terminal outcome (`completed`, `blocked`, or `canceled`) and its
durable delivery row is pending; finalization builds an aggregate and sends it through the same sink
(`ROLLOUT:1139-1310`). The trace name is
`open-design-strategy-task` (`AGGREGATE:1109-1123`).
It contains the task root, stage observations, model calls, tool calls, usage/timing, task and run
identities, project/conversation ids, strategy/snapshot hashes, agent/runtime versions, rollout
admission facts, coverage and stage totals, and quality projections. When content consent is on, it
can also include the prompt/output projection, tool input/output, and the conversation title
(`ROLLOUT:659-669`; `AGGREGATE:1040-1075`).

The same payload builder is gated by `deriveRunTelemetryExportExpectation`
(`AGGREGATE:1246-1262`), so metrics/content
opt-out produces `not_expected` before any network call.

### Feedback scores

Trigger: the user submits thumbs-up/down feedback on a Run. Feedback builds `user_rating` and
`user_rating_reason` score events (`apps/daemon/src/langfuse-trace.ts:3230-3280`) and uses the same
sink. It is gated by both metrics and content (`:3281-3287`). For Vela, feedback deliberately never
falls back to the anonymous relay, because scores must stay attached to the account-scoped trace
(`:3308-3325`).

### Vela object-registration preflight

When the effective sink is Vela, trace-safe object manifests exist, and an object relay is
configured, the daemon sends a content-free `object-registration` trace before the final run trace
(`apps/daemon/src/langfuse-bridge.ts:1817-1839`). It then uploads the corresponding object payloads
to the object relay. Those payloads can include attachment/artifact bytes, an oversized prompt
snapshot, and run evidence, subject to object-size caps
(`apps/daemon/src/trace-object-manifest.ts:429-650`). This is part of the Vela telemetry/evidence
path, not a user-facing artifact feature. With Vela disabled this preflight and upload are skipped.
Object upload additionally requires an object relay and both consent flags
(`apps/daemon/src/trace-object-manifest.ts:148-200`, `685-696`). The live daemon has no object relay
configured, so it uploads no object bytes.

### Content limits and redaction

The exporter limits and scrubs content before sending:

- prompt input: 64 KiB; assistant output: 64 KiB; each tool input/output: 8 KiB; at most 50 artifact
  entries; hard batch cap 1 MiB (`apps/daemon/src/langfuse-trace.ts:71-77`).
- prompt and output are passed through `redactSecrets` before building the trace
  (`apps/daemon/src/langfuse-bridge.ts:1762-1769`), which replaces API-key shapes, JWTs, bearer
  tokens, email addresses, IPv4 addresses, phone numbers, API-key query/header values, and
  Luhn-valid card numbers with `[REDACTED:<kind>]` (`apps/daemon/src/redact.ts:1-228`).
- local filesystem paths are scrubbed separately (`apps/daemon/src/langfuse-bridge.ts:589-619`).
- the Vela trace itself carries object manifests with ids, sizes, hashes, and status, not file bytes
  (`apps/daemon/src/trace-object-manifest.ts:702-742`). Byte upload is a separate object-relay path;
  when that relay is configured and both consent flags are true, attachment/artifact bytes,
  oversized prompt snapshots, and run evidence can be uploaded, subject to size caps
  (`apps/daemon/src/trace-object-manifest.ts:429-650`). This contradicts a plain reading of
  `PRIVACY.md:67-72` (“the contents of your generated artifact files” are never collected); treat
  the privacy statement and the object-relay implementation as an unresolved privacy ambiguity.
  The live daemon has no object relay, so it performs no byte upload.
- when content consent is off, prompt/output/tool text and content-bearing manifest sections are
  not sent: this exporter does not send a metrics-only subset. The run-quality trace is all-or-nothing
  for content consent: `exportLegacyLangfuseRun` returns `not_expected` before transport selection
  (`apps/daemon/src/langfuse-trace.ts:3073-3079`).
- `metrics: false` stops the trace before payload assembly; `content: false` does the same at the
  export gate.

This is a best-effort scrubber, not a semantic data-loss-prevention system. It explicitly does not
detect names, postal addresses, business secrets, or arbitrary sensitive prose
(`apps/daemon/src/redact.ts:1-10`). **documented** in code comments; the privacy page describes the
same limitation for free-form content (`PRIVACY.md:74-79`).

## Failure, retry, and fallback behavior

- The run/task reporter is best-effort: exceptions are caught and converted to a failed delivery
  state; a telemetry fault does not fail the Run (`apps/daemon/src/langfuse-bridge.ts:1858-1865`).
- Default timeout is 20 seconds; default retries is 1, i.e. at most 2 attempts
  (`apps/daemon/src/langfuse-trace.ts:71-79`, `2733-2737`). `OPEN_DESIGN_TELEMETRY_TIMEOUT_MS` and
  `OPEN_DESIGN_TELEMETRY_RETRIES` (or `LANGFUSE_TIMEOUT_MS`/`LANGFUSE_RETRIES`) override them
  (`:477-484`, `:530-537`).
- Retries happen for `429`, `5xx`, and network exceptions with backoff (`:2804-2833`). `400`, `401`,
  `403`, and `413` return a failed delivery with a transport-specific drop reason
  (`:2811-2821`, `:2961-2978`).
- On `401`/`403`, a completed-run batch may fall back to the anonymous relay/direct Langfuse sink if
  one is configured; feedback does not use that fallback (`:2784-2802`, `:3308-3325`).
- Task delivery caps the total attempts at 2 (`ROLLOUT:1106-1117`).
- A missing sink produces `not_expected` with `missing_sink_config`, not a retry loop. The daemon logs
  one process-level warning when metrics are enabled but no sink exists
  (`apps/daemon/src/langfuse-trace.ts:3082-3096`).
- With Vela disabled and no fallback, there is no queue growth from run/task traces; the exporters
  return before payload construction. Vela task delivery does have a durable delivery row and a
  startup crash-window reconciliation (`ROLLOUT:713-719`),
  but it is only claimed when a sink and send mode exist.

## What disabling the Vela sink does not affect

Source search over the pinned tree found `OPEN_DESIGN_VELA_TELEMETRY` used only in
`apps/daemon/src/langfuse-trace.ts` (sink selection). It does not gate:

- AMR login/status/logout, the AMR model catalog, wallet/balance, media generation, or chat runs;
- project, export, preview, design-system, skill, plugin, template, or brand routes;
- team/collaboration or workspace features;
- artifact generation or file storage.

When the flag is off, the telemetry-related behavior changes are:

- completed-run traces, task traces, and feedback scores are not sent to Vela;
- if a relay/Langfuse fallback is configured, those batches go there instead;
- Vela object-registration preflight and object-manifest upload are skipped;
- feedback ratings still work in the UI but their scores are not delivered unless another sink exists.

These are **documented (source)** claims. The AMR account control key itself is not deleted or rotated by
this flag; account/control-plane requests continue to use it.

With the consent gate (`metrics: false` or `content: false`), additionally:

- PostHog product analytics are suppressed (`apps/daemon/src/analytics.ts:208-218`);
- automatic diagnostic upload is suppressed or cancelled, because it requires the same consent
  (`apps/daemon/DIAGNOSTICS.md:31-35`, `49-55`; `apps/daemon/src/app-config.ts:892-904`);
- the installation id is no longer injected into the AMR CLI's environment
  (`apps/daemon/src/runtimes/env.ts:52-68`);
- AMR entry/profile analytics mirrors return `{mirrored:false}` (`apps/daemon/src/routes/vela.ts:1617-1660`);
- attribution claims return `pending_consent` instead of minting a bridge URL
  (`apps/daemon/src/routes/attribution.ts:94-120`).

None of those gates is on the run execution, model call, file, preview, or export path.

## Other telemetry channels that are not the run/task sink

These matter when deciding how broad the opt-out must be. They are distinct from the daemon's Vela
run/task traces.

### 1. Product analytics and quality traces (PostHog + relay/Langfuse)

`PRIVACY.md:12-35` documents two classes: optional product analytics/quality traces, and
safety/reliability telemetry. Product analytics are on by default and opt-out through Settings →
Privacy. Quality traces go through the telemetry relay to Langfuse when metrics and content are both
on (`PRIVACY.md:81-96`). The Vela sink is the account-authenticated alternative to that relay for the
same run-quality payloads (`apps/daemon/src/langfuse-trace.ts:509-514`). Disabling only Vela does not
disable PostHog or a configured relay.

PostHog is independently gated: the daemon requires `POSTHOG_KEY` and checks `telemetry.metrics`
before capture (`apps/daemon/src/analytics.ts:188-220`, `440-450`, `570-605`). No PostHog key is
present in the live daemon environment, so this channel is inactive there. **environment_observed.**

### 2. AMR entry/onboarding analytics mirror

`apps/daemon/src/integrations/vela.ts:158-160` defines a second AMR endpoint,
`https://amr-api.open-design.ai/api/v1/analytics/events`, used for login/entry and onboarding-profile
analytics. It is a web-triggered, best-effort mirror:

- `POST /api/integrations/vela/analytics-entry` and `/analytics-profile` are gated only by
  `telemetry.metrics === true` (`apps/daemon/src/routes/vela.ts:1617-1660`);
- the send is a 1.5-second best-effort POST (`apps/daemon/src/integrations/vela.ts:1947-1985`);
- there is no dedicated off flag; `OPEN_DESIGN_AMR_ANALYTICS_URL` only overrides the endpoint
  (`apps/daemon/src/integrations/vela.ts:2067-2069`), and an empty value falls back to the default.

`OPEN_DESIGN_VELA_TELEMETRY=0` does **not** disable this mirror. A headless daemon use that never
loads the web client and never calls these two routes will not emit them, but an operator who wants
a hard guarantee must use `telemetry.metrics: false`. **documented (source).**

### 3. Safety/reliability diagnostics

Automatic fault diagnostics use an independent SQLite outbox and the object/telemetry relay; they
need no Run registration, login, Vela token, or Langfuse trace
(`apps/daemon/DIAGNOSTICS.md:31-35`, `71-77`). The relay origin is derived from
`OPEN_DESIGN_OBJECT_RELAY_URL` or `OPEN_DESIGN_TELEMETRY_RELAY_URL`
(`apps/daemon/src/integrations/diagnostic-relay.ts:11-23`). This channel does not use the Vela sink,
so `OPEN_DESIGN_VELA_TELEMETRY=0` does not address it. `DIAGNOSTICS.md` says it follows the same
metrics/content consent and cancels pending transport on opt-out
(`apps/daemon/DIAGNOSTICS.md:31-35`, `49-55`); `PRIVACY.md` describes a safety exception that the
general analytics toggle does not disable (`PRIVACY.md:16-19`, `58-65`). The source-visible daemon
gate is `metrics && content` (`apps/daemon/src/app-config.ts:892-904`), so setting either false is
the safe way to stop it in this build. Note that `PRIVACY.md` and `DIAGNOSTICS.md` are not perfectly
aligned on the “always enabled” wording; do not rely on the privacy page alone for a headless
deployment.

### 4. Media stock telemetry and client-side web analytics

The media stock provider telemetry is a separate module gated by `telemetry.metrics` and delivered
through the analytics service, not the Vela sink (`apps/daemon/src/media/stock-telemetry.ts:90-110`).
Browser-side PostHog, session replay, and web performance events are also separate
(`apps/web/src/analytics/client.ts`); they are not emitted by a headless daemon. **documented (source).**

## Recommended operator configuration (not applied)

For this daemon, the smallest change that stops the observed `kind: "vela"` sink is to launch it with:

```text
OPEN_DESIGN_VELA_TELEMETRY=0
```

and to keep all of these unset or empty:

```text
OPEN_DESIGN_TELEMETRY_RELAY_URL
LANGFUSE_PUBLIC_KEY
LANGFUSE_SECRET_KEY
```

Because the live daemon already has no relay or Langfuse credentials, this yields `kind: "none"` and
no `amr-api` telemetry request. The daemon must be restarted with that environment for the change to
take effect; **operator_required**, and this audit did not restart it.

If the deployment cannot guarantee the absence of a relay (for example, a packaged build with a
baked relay URL), add the product consent gate:

```jsonc
// PUT /api/app-config
{ "telemetry": { "metrics": false } }
```

or edit `<data-dir>/app-config.json`:

```jsonc
{ "telemetry": { "metrics": false, "content": false } }
```

The live daemon serves `GET /api/app-config` and `PUT /api/app-config` on the loopback interface
(`apps/daemon/src/routes/media.ts:857-889`). The effective defaults are `metrics: true, content: true`
when the field is absent (`apps/daemon/src/app-config.ts:722-740`). The config gate is read per
event, so no restart is needed for that part.

`OD_NEXT_TASK_OBSERVABILITY_MODE=off` can be added to reduce task aggregation work, but it is not a
substitute for either control above. **operator_required.**

### Expected verification after applying

With `OPEN_DESIGN_VELA_TELEMETRY=0` and no fallback, a restarted daemon should log:

```text
[telemetry] effective run sink { kind: 'none', host: null, protocol: null }
[telemetry] effective task observation rollout { ..., mode: 'send',
  effectiveSink: { kind: 'none', host: null, protocol: null },
  readyToSend: false, blockedReason: 'missing_sink' }
```

The task diagnostic keeps `mode: "send"` because that is the requested rollout mode; its
`effectiveMode` becomes `off` and `blockedReason` becomes `missing_sink`. Do not interpret a remaining
`mode: "send"` as evidence that telemetry is still being sent. With the consent gate instead, the
sink may still be `vela`, but delivery state becomes `not_expected` with `metrics_consent_off` or
`content_consent_off` (`apps/daemon/src/observability/run-exporter.ts:33-50`).

## Local checks performed

No daemon restart, no network requests, and no live configuration writes were performed.

1. Imported the built `dist/langfuse-trace.js` and resolved sinks with synthetic inputs:
   - `OPEN_DESIGN_VELA_TELEMETRY=0`, configured Vela key, no relay → `{ kind: 'none', host: null,
     protocol: null }`;
   - same flag, relay URL present → `{ kind: 'relay', host: 'telemetry.open-design.ai',
     protocol: 'https' }`;
   - no flag, configured Vela key → `{ kind: 'vela', host: 'amr-api.open-design.ai',
     protocol: 'https' }`.
   **empirically_tested.**
2. Called `readTaskTelemetrySinkConfig({ OPEN_DESIGN_VELA_TELEMETRY: 'off' }, { VELA_CONTROL_KEY:
   'synthetic', VELA_API_URL: 'https://amr-api.open-design.ai' })` → `{ kind: 'none', ... }`;
   without the flag → `{ kind: 'vela', ... }`. **empirically_tested.**
3. Called `readTaskObservationRolloutConfig` for unset, empty, `auto`, `send`, `observe`, `off`, and
   an invalid value → mode `send`, `send`, `send`, `send`, `observe`, `off`, `off`.
   **empirically_tested.**
4. Called `deriveRunTelemetryExportExpectation` with:
   - `{metrics:true,content:true}` → `{expected:true,status:'queued'}`;
   - `{metrics:false,content:true}` → `{expected:false,reason:'metrics_consent_off'}`;
   - `{metrics:true,content:false}` → `{expected:false,reason:'content_consent_off'}`.
   **empirically_tested.**

## Evidence ledger

| Claim | Label | Source |
| --- | --- | --- |
| Vela sink is selected by default and can be disabled with `OPEN_DESIGN_VELA_TELEMETRY` | documented (source) | `apps/daemon/src/langfuse-trace.ts:504-539`; `apps/daemon/tests/langfuse-trace.test.ts:246-321` |
| Off values are `0`, `false`, `off`, `no` | documented (source) | `apps/daemon/src/langfuse-trace.ts:504-507` |
| `OPEN_DESIGN_VELA_TELEMETRY` is undocumented | unavailable | no occurrence in `README.md`, `QUICKSTART.md`, `PRIVACY.md`, `CHANGELOG.md`, `apps/daemon/DIAGNOSTICS.md` |
| Task mode defaults to `send`; `off` only disables task aggregate | documented (source) | `ROLLOUT:249-278`; `apps/daemon/src/server.ts:2470-2517` |
| Consent gate requires both metrics and content | documented (docs + source) | `PRIVACY.md:24-56`, `81-96`; `apps/daemon/src/observability/run-exporter.ts:33-59`; `apps/daemon/src/langfuse-trace.ts:3073-3079` |
| Live sink is `kind: vela` to `amr-api.open-design.ai`; task mode is `send` | environment_observed | daemon startup log on `127.0.0.1:7476` |
| Live consent is `metrics:true, content:true` | environment_observed | `GET /api/app-config`; defaults at `apps/daemon/src/app-config.ts:722-740` |
| Vela endpoint and envelope | documented (source) | `apps/daemon/src/langfuse-trace.ts:2642-2692`, `2744-2755` |
| Data fields, limits, and redaction | documented (docs + source) | `PRIVACY.md:37-79`; `apps/daemon/src/langfuse-trace.ts:71-79`, `1897-2400`; `apps/daemon/src/redact.ts`; `apps/daemon/src/langfuse-bridge.ts:1762-1769` |
| Object relay can upload attachment/artifact bytes despite privacy wording | documented (source); intent unavailable | `apps/daemon/src/trace-object-manifest.ts:429-650`; `PRIVACY.md:67-72` |
| Retry/failure behavior | documented (source) | `apps/daemon/src/langfuse-trace.ts:71-79`, `2733-2833`, `3082-3096`; `apps/daemon/src/langfuse-bridge.ts:1858-1865` |
| Vela sink is the only user of the flag | documented (source) | repository search for `OPEN_DESIGN_VELA_TELEMETRY` |
| Separate AMR analytics mirror exists | documented (source) | `apps/daemon/src/integrations/vela.ts:158-160`, `1929-1985`; `apps/daemon/src/routes/vela.ts:1617-1660` |
| Diagnostic relay is separate from Vela | documented (docs + source) | `apps/daemon/DIAGNOSTICS.md:31-35`, `71-77`; `apps/daemon/src/integrations/diagnostic-relay.ts:11-23` |
| No single public “disable all telemetry” flag was found | unavailable | source and documentation search |

## Gaps and honest limitations

- **No public documentation** for `OPEN_DESIGN_VELA_TELEMETRY` or
  `OD_NEXT_TASK_OBSERVABILITY_MODE` exists in the pinned tree. They are source-level operator
  controls, and their names/semantics may change without a privacy-page update.
- **No global environment kill switch** was found. The closest are the undocumented Vela transport
  flag, the documented consent gate, and removing both fallback sinks. There is no `DO_NOT_TRACK`,
  `DISABLE_TELEMETRY`, or `--no-telemetry` handling in the daemon (`unavailable`).
- **Applying the Vela flag requires a daemon restart**, which this audit did not perform. The live
  daemon therefore remains in the observed `kind: vela`, `mode: send` state.
- **Server-side retention and downstream processing** at `amr-api.open-design.ai` could not be
  audited from this repository. The payload contract and client behavior are source-visible; the
  receiver's storage policy is not (`unavailable`).
- **Artifact-content privacy wording is inconsistent with the object-relay code.** `PRIVACY.md`
  says generated artifact file contents are never collected, while the object-relay path can
  upload produced artifact bytes when a relay and both consent flags are configured
  (`apps/daemon/src/trace-object-manifest.ts:429-650`). The live daemon has no relay, so this audit
  did not observe a byte upload; the discrepancy remains unresolved (`unavailable` for intent).
- **The AMR control key** is a bearer credential stored in the user's AMR profile. This document
  intentionally does not print it, read it, or include the profile values. Do not add it to an
  Android client; it remains host-side.
- **Packaged versus source launch**: the live daemon is a source-tree run with no baked relay. A
  packaged build may have different fallback endpoints, so the “flag alone is enough” conclusion is
  specific to this daemon's environment. For packaged deployments, use the consent gate or
  explicitly verify the effective sink log after launch.
