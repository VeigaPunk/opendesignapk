# Open Design Cloud fixtures

| File | Capture |
| --- | --- |
| `catalog.json` | `GET https://amr-api.open-design.ai/api/v1/public/media/catalog`, no credential, 2026-12-23 (`environment_observed`). |

The live answer listed 36 models. Twelve are kept, one or more for each shape the app has to handle:
two image models, four video models, speech, music, sound effects, and three it leaves out
(`seed-audio-1.5`, 3D and worlds). `llm_description` is cut to 160 characters, and the request schemas
of the three models without a form are removed. Everything else is as published. Descriptions and
prices are the vendor's; they change, and the vendor's page is authoritative.

No authenticated answer was captured, because no key was available. What the app expects of those is
taken from the public documentation, and where that is silent it is an assumption (`[INFERENCE]`):

- the model list is `{"models": [...]}` with rows shaped like the catalogue's;
- a task answers `task_id`, `status`, `assets[].url`, and on failure `error.code` and `error.message`;
- a status word the documentation does not name means "not finished yet".
