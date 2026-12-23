# Research

The reconnaissance behind this project. It is not user documentation: it records what the Open
Design daemon, the AMR catalogue and the target platforms actually answered, with the evidence
label for each claim, so a reader can tell a measured fact from an inference.

| File | What it covers |
| --- | --- |
| `SYNTHESIS.md` | The decisions the recon led to, and the alternatives that were rejected. |
| `amr-forms.md` | The AMR native model catalogue, request schemas and published prices; how a form and an estimate are derived. |
| `pipeline-api.md` | The `trndsttr_media` Python surface the gateway calls: probe, plan, render, verify, metadata, upload. |
| `android-handoff.md` | Android-side constraints: share targets, intents, storage, per-platform upload surfaces. |
| `od-mobile.md` | The Open Design daemon routes a phone needs: projects, runs, previews, exports, catalogs, and the screen priorities that follow. |
| `od-repos-for-apk.md` | The Open Design organisation inventory, licence review and what is worth adopting. |
| `od-telemetry.md` | Open Design's telemetry: what leaves the machine, the opt-out, and why the app requires an opted-out daemon. |
| `amr-fixtures/models.json` | The AMR catalogue response, credential removed. |
| `cloud-fixtures/catalog.json` | Twelve models from the public OpenDesign Cloud catalogue, with their schemas and prices; what standalone mode is tested against. Its own `README.md` says how it was trimmed. |
| `od-fixtures/*.json` | Captured daemon responses: project, run, run events, catalogs, agents, exports, mutations, preview scopes. |
| `../docs/reference/od-daemon-routes.tsv` | The daemon's route inventory (403 rows on the pinned build). |

## How it was captured

Between 2026-12-11 and 2026-12-12, against a local Open Design daemon 0.27.4 bound to loopback and
the AMR native API with a developer-held credential. Reconnaissance did not submit paid generation
tasks except where a document says a call was made and records its result; the media-generation
sections name the one image, video and audio model that was exercised when the gateway was built.

Evidence labels follow `trndsttr-media/docs/POSTURE.md`: `documented` (stated by a source or a
vendor document), `environment_observed` (seen in a live response or log), `empirically_tested` (we
drove the path end to end), `[INFERENCE]` (reasoned, not observed) and `unavailable` (asked for,
not obtainable). A claim without a label is narrative context, not evidence.

## Sanitization

The fixtures and notes are sanitized for publication:

- No credential, bearer token, cookie, pairing code, session key or signed URL.
- IDs belong to disposable test objects only: the `opd-recon-*` names this project chose, and the
  UUIDs (project, run, conversation, snapshot, message) and `odnext_…` task execution IDs the local
  daemon generated for those objects; none names an account or a real project. A private host path
  appears as `<local-path>` and a user-supplied prompt as `<short static HTML brief>` or
  `<redacted-content>`.
- No host paths, usernames, emails, physical device serials, MAC addresses or public IPs; the one
  device label is an emulator's adb name (`emulator-5590`) inside a quoted recorded observation.
  Where a document cites the private recon notes that are not part of this repository, it calls
  them `OD-RECON`.
- Event streams keep the event schema and IDs; prompts, tool output and stderr were removed.

`amr-fixtures/models.json` is the vendor's own catalogue: descriptions and prices are theirs,
captured on 2026-12-11, shown here because the app renders them. They are not a quote, they change,
and the vendor's page is authoritative.

## Third-party content

- `od-fixtures/catalogs.json` carries two prompt-template entries from the Open Design catalogue
  that are licensed CC-BY-4.0 by their authors; see `od-fixtures/README.md` for the attribution.
- Open Design is Apache-2.0 and runs as a separate daemon. No Open Design source is copied into this
  repository; the route table and captured responses are facts about its API.
- Everything else here is the project's own writing.

## What is not here

The Open Design recon notes (`OD-RECON`: `synthesis.md`, `wire.md`, `org-repos.md`, evidence JSON)
live with the `trndsttr-media` work and are not published. Android screenshots and the UI driver that
produced the verification evidence are kept outside the repository; `evidence/VERIFICATION.md`
records the claims and the commands, not the images.
