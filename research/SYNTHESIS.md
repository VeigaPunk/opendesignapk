# OPD Studio reconnaissance synthesis

2026-12-11. Decisions for Android and the gateway; proofs and sanitized fixtures are in the sibling
files. Labels: `documented`, `environment_observed`, `empirically_tested`, `unavailable`,
`operator_required`. Recommendations are `[INFERENCE]`.

## Decisions

1. **Use native POST schemas for Studio forms.** Live: 10 image, 5 video, 2 speech, 1 music, 1 SFX
   entry. Use exact image aspect/resolution pairs and committed references; video has no `seed`.
   Require explicit MAGI/HappyWan durations (never HappyWan `-1`); Flare/Sunburst widescreen/portrait
   start at 2K. Prefer schema defaults, otherwise omit optional values. `environment_observed`
   (`amr-forms.md`; `amr-fixtures/models.json`). Keep audio outside the current contract `[INFERENCE]`.

2. **Guard drafting and cost.** Default text drafting to `deepseek-v4.1-flash`, with `gpt-6-luna` or
   `claude-haiku-5.5` as fallbacks. No JSON mode is advertised, so validate/repair on the gateway.
   `environment_observed`; JSON reliability `unavailable` (`amr-forms.md` §8). Drafting is absent from
   `trndsttr_media` (`pipeline-api.md` M3). Prices are prose only: return fixed/range/unknown estimates,
   never zero for unknown. `environment_observed` / `unavailable` (§3).

3. **Run library calls in workers.** Reuse the mapped generation, compose, and `media.*` functions;
   all block. Resolve IDs to files, retain sidecars and synthetic lineage, write metadata in the
   gateway, branch on `render`’s `(exit_code, report)`, and pass `clip:{start,duration}`. Existing
   wrappers do not forward arbitrary `params`; never silently drop them. `documented`
   (`pipeline-api.md` §§2–8, M4).

4. **Prioritize Projects, Runs, Preview, Export, Clip, and ZIP import**, with design-system/template
   pickers; keep other catalogs list/detail or secondary `[INFERENCE]`. URL-only clip saves a
   reference, not a fetched clone. `documented` + `empirically_tested` (`od-mobile.md`). Create returns
   202 with `runId`; detail returns a Run directly. SSE uses numeric IDs, 25-second keepalives,
   pipeline events that may precede `start`, an `agent` envelope with many subtypes, and terminal
   `end`. Coalesce deltas, bound tool content, resume with `Last-Event-ID`, then refetch detail. One
   AMR run succeeded in 42,133 ms and emitted 1,242 events. `empirically_tested`
   (`od-fixtures/run-events.json`). Only `amr` and `vibe` reported available; only AMR was run-tested.
   Select model IDs from `GET /agents`; AMR rejects custom IDs. `environment_observed` + `documented`.

5. **Sandbox previews and gate exports.** Scoped HTML and sibling SVG worked with sandbox CSP,
   `no-store`, `nosniff`, and `no-referrer`; use credential-free preview-scope URLs. Headless HTML,
   ZIP, and existing MP4 work. PDF, PPTX, and image return 501 without the desktop renderer; MP4 only
   downloads an existing file. `empirically_tested` (`od-fixtures/proxy-adapters.json`, `exports.json`).

6. **Verify share targets and disclose in the receiving app.** Use `content://` + `EXTRA_STREAM` +
   `ClipData` + read grant; query handlers, then pin a verified package or show the chooser. Only
   TikTok documents this contract (both package variants); YouTube/X/Vimeo need runtime probing.
   `documented` / `unavailable` (`android-handoff.md`). Sheet paths: YouTube **Attributes → AI use**;
   TikTok **More options … → AI-generated content**; X **Content disclosure → Made with AI** (reported
   UI); Vimeo **Content → Includes AI-generated content that appears real → Audio/Visuals**; Pornhub
   web self-declaration. X’s path and Pornhub’s exact label need confirmation. `documented` /
   `operator_required`. Native share proves neither metadata prefill, publication, nor disclosure.

7. **Reuse small licensed assets, not branded clients.** Adapt Apache-2.0 `magazine-poster` first with
   fixed canvas/system fonts. Use MIT `html-ppt` for preview/theme tokens, not unchanged under compose
   CSP. Curate attributed prompts; skip the 2 unclear-license entries. Reuse token semantics, not brand
   identities; no native mobile client exists. `documented` + `environment_observed`
   (`od-repos-for-apk.md`).

8. **Apply the telemetry opt-out deliberately.** Observed: `kind:"vela"` to
   `amr-api.open-design.ai`, task `mode:"send"`. Launch with `OPEN_DESIGN_VELA_TELEMETRY=0`
   (`false`/`off`/`no` also work); applying the environment requires restart and was not performed.
   `documented` + `environment_observed`. No fallback is configured here; local checks resolve this to
   `kind:"none"`. `empirically_tested`. For a transport-independent stop, set
   `telemetry.metrics:false` (or `content:false`) through `/api/app-config`, re-read per event without
   restart. `OD_NEXT_TASK_OBSERVABILITY_MODE=off` alone leaves single-Run fallback telemetry.
   `documented` (`od-telemetry.md`).

## CONTRACT.md change requests (not applied)

1. **AMR:** add/publicly map text catalog + drafting, full native schemas, and `params` forwarding;
   clarify plural `pipeline_roles` and fixed/range/unknown estimate DTOs (`pipeline-api.md` M1–M6,M21).
2. **Capabilities:** add `/v1/status.openDesign.renderer=desktop|headless|none`; document desktop-only
   PDF/PPTX/image and existing-file-only MP4. `empirically_tested`.
3. **OD queries:** allow `projectId`, `conversationId`, `status` on `/v1/od/runs`; require `projectId`
   on live-artifact list/preview/refresh, with optional `variant` and no refresh body.
   `documented` + `empirically_tested`.
4. **OD sanitization:** strip host paths (`baseDir`, `localPath`, `resolvedSource`, `fsPath`, `cwd`,
   `skillRoot`, `eventsLogPath`) and secrets (`done_key.key`, token metadata) from JSON/SSE while
   preserving IDs/types and safe status/artifact fields. `empirically_tested`.
5. **Wire clarity:** specify raw ZIP bytes (not multipart), accepted content types, and 100 MiB limit;
   document the headless/desktop export split. `documented` + `empirically_tested`.
6. **Preset access:** allowlist prompt-template detail and design-template detail/example routes, or
   approve a versioned gateway/bundled attributed catalog; list responses omit prompt bodies.
   `documented` (`od-repos-for-apk.md` §4.3).
7. **Optional projection:** define a plugin summary DTO if caps must be below 4 MiB; live plugins are
   3,518,520 bytes / 478 records without pagination. `environment_observed` `[INFERENCE]`.
8. **Pipeline fidelity:** document gateway-owned template/platform display metadata, render synthetic
   propagation, metadata writing/trim flags, and disclosure gating independent of metadata files.
   Preserve unmatched library codes in error detail (`pipeline-api.md` M7–M20).
   `disclosure.operatorStep` needs no schema change `[INFERENCE]`.

## Gates

Video remains `operator_required` (`tier_limit_exceeded`); none was submitted here. Device/account
checks remain for YouTube/X/Vimeo handlers and exact disclosure controls. Cloud deploy, real plugin
install/uninstall, brand extraction, routines, and critique were not started. Telemetry remains active
until the integrating owner applies the environment or consent setting. Flagged brand, font, and
remote-image licensing remains `operator_required`.
