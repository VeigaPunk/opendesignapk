# Open Design daemon fixtures

Captured responses from a local Open Design daemon 0.27.4 on loopback, 2026-12-11, by driving the
daemon's own HTTP API. Each file is the response envelope the daemon returned, with the redactions
below; nothing is hand-written except the `<…>` placeholders.

| File | Capture |
| --- | --- |
| `projects.json` | Create, read, duplicate and delete on disposable `OPD Recon *` projects. |
| `run.json` | One short design run: submit, poll, terminal detail. |
| `run-events.json` | The same run's SSE stream, 1,242 events to the terminal `end`. |
| `catalogs.json` | The catalog endpoints: design systems, skills, plugins, templates, brands, prompt templates, routines, media models, conformance. |
| `agents.json` | The agent list, including AMR's model options. |
| `exports.json` | Export answers for `html`, `zip` and an existing `mp4`. |
| `mutations.json` | Error envelopes from rejected mutations. |
| `proxy-adapters.json` | Preview-scope and clip envelopes as the gateway re-emits them. |

## Redactions

- `<local-path>`, `<redacted-id>`, `<redacted-input>` and `<redacted-content>` replace host
  filesystem values, tool-call IDs, tool input and user-supplied text. `run-events.json` keeps event
  names, IDs and schema; prompts, tool input, tool output, stderr and `done_key` were removed.
- No credential, bearer token, cookie or signed URL appears in any file. The captured daemon ran
  without authentication on loopback.
- Project, run, conversation, snapshot and task IDs (the `opd-recon-*` names, the daemon's UUIDs and
  its `odnext_…` task execution IDs) are kept as the daemon issued them; they belong to disposable
  test objects and none of them reached a real project.

## Third-party content

The Open Design catalogue includes user-contributed prompt templates, and two of them are reproduced
inside `catalogs.json` because that is the daemon's own response:

| Entry | Author | Source | Licence |
| --- | --- | --- | --- |
| `video-template-3d-animated-boy-building-lego` | Alex Zhang | <https://x.com/jojogh_007/status/2049123558102810714> | CC-BY-4.0 |
| `YouMind-OpenLab/awesome-gpt-image-2` prompt entry | 知识猫图解 | <https://x.com/GeekCatX/status/2045792240044511277#reversed-1> | CC-BY-4.0 |

Licence: Creative Commons Attribution 4.0 International, <https://creativecommons.org/licenses/by/4.0/>.
The two entries are unmodified apart from the redactions above (no prompt text was edited). Their
attached demo media URLs are the authors' own assets, not this project's.

Everything else in these files is Open Design's API output (Apache-2.0) or this project's own test
data.
