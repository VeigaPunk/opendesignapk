# AMR media catalog: models, schemas and Android form contract

Research note for OPD Studio (`com.opdapk`). It answers what the AMR catalog exposes for image and
video generation, which native audio entries exist, which text models are suitable for metadata and
prompt drafting, whether prices are machine-readable, and how each request field should become a
mobile control.

`OD-RECON` refers to the Open Design reconnaissance notes kept in the `trndsttr-media` repository; that folder is not part of this repository.

Evidence labels follow `docs/POSTURE.md` in the trndsttr-media repository: `documented`,
`environment_observed`, `empirically_tested`, `unavailable`, `operator_required`. Facts observed
through the two read-only catalog requests below are `environment_observed`; prior live generation
results are cited as `empirically_tested` without being repeated here. Statements that prescribe app
or gateway behavior are engineering recommendations and are marked `[INFERENCE]`; catalog facts
carry one of the observed labels.

## 1. Access, timestamp and HTTP evidence

Only the two read-only catalog endpoints were queried. No image or video was generated, no upload
was performed, no paid call was issued, and no video task was submitted. The bearer credential was
developer-held and supplied only inside the request; it was never printed, logged, written to a
file, or placed in the fixture, and it is not part of this repository. Raw response bodies stayed in
a scratch directory outside this repository.

| # | Request | Started (UTC) | Response `Date` (UTC) | Status | Body bytes | `Content-Type` | `Cache-Control` |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | `GET https://amr-link.open-design.ai/v1/models` | 2026-12-11T23:07:46.898Z | 2026-12-11T23:07:47Z | **200** | 27,268 | `application/json` | not sent |
| 2 | `GET https://amr-link.open-design.ai/api/v1/media/models?expand=schema` | 2026-12-11T23:07:47.774Z | 2026-12-11T23:07:48Z | **200** | 229,584 | `application/json` | `no-store` |

- Both documented requests returned HTTP 200; there is no error status to reproduce (`environment_observed`).
- Requests carried `Accept: application/json` and a bearer `Authorization` header. Response request ids
  are deliberately not retained: they are not needed by the app and add no contract value.
- Retrieval timestamp for the fixture: **2026-12-11T23:07:47Z**; the second response arrived at
  **2026-12-11T23:07:48Z** (`environment_observed`).
- The catalog is returned for a bearer credential and should be treated as account-scoped
  (`[INFERENCE]`); this note describes the catalog returned for a developer-held AMR credential at
  the time above. A different credential or account may see a different model set.

## 2. Catalog shape

### 2.1 `GET /v1/models` (OpenAI-shaped list)

Envelope: `{"object":"list","data":[…]}`. Each row has `id`, `object`, `created`, `owned_by`,
`context_length`, `max_completion_tokens`, `supports_reasoning`, `supported_parameters`,
`architecture:{input_modalities,output_modalities}`, `metadata`, `default`, `enabled`
(`environment_observed`).

| Measure | Count |
| --- | --- |
| Rows | **67** |
| `output_modalities = ["text"]` | **50** |
| `output_modalities = ["image"]` | **11** |
| `output_modalities = ["video"]` | **6** |
| `enabled: false` | **0** |
| `default: true` | **1** (`deepseek-v4.1-flash`) |

- No row lists an `audio` output modality; the four native audio entries in §7 are absent here
  (`environment_observed`).
- `metadata` keys observed: `cost`, `capability`, `context_limit`, `context_budget`, `output_budget`,
  `reasoning_effort`. For image/video rows `metadata.cost` is absent; text rows carry a qualitative
  label (`environment_observed`).
- `supported_parameters` contains only `reasoning` and/or `include_reasoning`. No row advertises
  `response_format`, `json_schema`, `json_object` or a structured-output parameter
  (`environment_observed`; the strings do not occur in the response).
- No descriptions, request schemas, prices or generation limits (file bytes, reference count,
  duration) are present in this surface; only context and completion limits are
  (`environment_observed`).

The image/video ids listed here are not all usable for native generation. `nano-banana-3-lite` and
`happywan-lite` have no native entry (§2.3) (`environment_observed`).

### 2.2 `GET /api/v1/media/models?expand=schema` (native catalog)

Envelope: `{"models":[…]}`. Every entry has `model`, `kind`, `display_name`, `description`,
`llm_description`, `recommended_capabilities`, `endpoints`, `limits`, and usually `capabilities`;
image and video entries also duplicate the primary POST schema at the top level as `input_schema`
(`environment_observed`). There is no `enabled` field on these entries.

| Kind | Entries | In app scope |
| --- | --- | --- |
| `image` | **10** | yes |
| `video` | **5** | yes |
| `audio_speech` | **2** | native only, not in the current app contract |
| `audio_music` | **1** | native only |
| `audio_sound_effects` | **1** | native only |
| `3d_generations` | **2** | no |
| `world_generations` | **1** | no |
| **Total** | **22** | |

Shape facts that matter to a form renderer (`environment_observed`):

- Each POST endpoint carries its own `input_schema`; GET poll/content endpoints have no schema.
- Image models expose `POST /api/v1/media/images/generations`, `POST /api/v1/media/images/edits`
  and `GET /api/v1/media/images/tasks/{taskId}`. Video models expose
  `POST /api/v1/media/videos/tasks`, `GET /api/v1/media/videos/tasks/{taskId}` and
  `GET /api/v1/media/videos/tasks/{taskId}/content`.
- For all 10 image and all 5 video entries, the top-level `input_schema` is byte-equal to the primary
  POST schema; the image edit schema is separate and adds the `images` array. Duplicating the
  top-level copy adds no information and is not repeated in the fixture (`environment_observed`).
- Image `output` is an exact-pair `oneOf` of `{aspect_ratio, resolution}` branches. For every model
  and operation, the branch set is equal to `capabilities.profiles[operation].profiles`
  (`environment_observed`; 20 endpoint schemas compared, all equal).
- Image edit `images` is an array of committed asset-id strings, with `minItems: 1` and a
  model-specific `maxItems`. Video `images` is an array of objects
  `{asset_id, role}` with model-specific roles and maxima (`environment_observed`).
- `limits` on image/video entries publishes `max_file_bytes` and allowed MIME types; some models
  publish per-modality limits. `max_prompt_length` is published only for audio entries
  (`environment_observed`).
- `capabilities.parameters` sometimes documents constraints that the input schema does not encode:
  edit-only fields, GIF-only fields, and formats forbidden with `transparent` (§9)
  (`environment_observed`).
- The schemas do not set `additionalProperties: false` on image/video bodies; audio bodies do. The app
  must still send only documented fields (`environment_observed`).

### 2.3 Deltas between the two surfaces

| Observation | Detail | Evidence |
| --- | --- | --- |
| Native image entries | 10; `/v1/models` lists 11 image-output ids | `environment_observed` |
| Native video entries | 5; `/v1/models` lists 6 video-output ids | `environment_observed` |
| Listed but no native schema | `nano-banana-3-lite`, `happywan-lite` | `environment_observed` |
| Native but absent from `/v1/models` | the four audio entries, `hy-3d-3.6`, `tripo-3.0`, `worldlabs-atlas` | `environment_observed` |
| No native entry inferred | Do not construct request bodies for the two missing ids from sibling models | `unavailable` |

A submission for a model without a native entry would fail model lookup; the existing client's
capability lookup raises `model_not_found` before the paid POST (`environment_observed` by source
inspection of `src/trndsttr_media/clients/amr.py`; not executed here).

## 3. Price exposure and cost estimates for the APK

### 3.1 What the catalog actually exposes

There is **no numeric price field** in either response. The native entry key set is `model`, `kind`,
`capabilities`, `display_name`, `description`, `llm_description`, `recommended_capabilities`,
`endpoints`, `input_schema`, `limits`. The `/v1/models` row key set is listed in §2.1. Neither
contains `price`, `pricing`, `cost_per_unit`, `currency` or a resolution/quality price table
(`environment_observed`).

Prices appear only as prose inside `description` (and the duplicate `llm_description`), for example
`($0.0087–$0.046/image)` or `($0.10–$0.15/s)` (`environment_observed`). The only structured cost
signal is `/v1/models` → `data[].metadata.cost`, a qualitative label (`very_high`, `high`, `medium`,
`low`) that appears on text-output rows and is absent on image/video rows (`environment_observed`).

### 3.2 Published amounts observed

| Model | Prose amount | Unit | Estimable from catalog | Evidence |
| --- | --- | --- | --- | --- |
| `gpt-image-2` | `$0.0091–$0.222/image` | image | yes, range only | `environment_observed` |
| `gpt-image-2.6-flare` | `$0.0087–$0.046/image` | image | yes, range only | `environment_observed` |
| `gpt-image-2.6-sunburst` | `$0.0087–$0.046/image` | image | yes, range only | `environment_observed` |
| `nano-banana-2` | `$0.08–$0.12/image` | image | yes, range only | `environment_observed` |
| `nano-banana-2-lite` | `$0.042/image` | image | yes | `environment_observed` |
| `nano-banana-3` | none (empty description) | — | no | `environment_observed` / `unavailable` |
| `seedream-5.0` | `$0.035/image` | image | yes | `environment_observed` |
| `seedream-5.0-flash` | `$0.018/image` | image | yes | `environment_observed` |
| `seedream-5.0-pro` | `$0.0675–$0.135/image` | image | yes, range only | `environment_observed` |
| `seedream-5.5` | `$0.02–$0.035/image` | image | yes, range only | `environment_observed` |
| `doubao-seedance-2-5-260628` | `$6.4–$11.7/1M tokens` | 1M tokens | no | `environment_observed` / `unavailable` |
| `doubao-seedance-2-5-flash-261115` | `$4.3–$7/1M tokens` | 1M tokens | no | `environment_observed` / `unavailable` |
| `happywan` | none (empty description) | — | no | `environment_observed` / `unavailable` |
| `magi-2` | `$0.048–$0.052/s` | second | yes, range only | `environment_observed` |
| `wan-2.7` | `$0.10–$0.15/s` | second | yes, range only | `environment_observed` |
| `byteplus-tts-2` | `$0.03/1K characters` | 1K characters | yes | `environment_observed` |
| `elevenlabs-v3` | `$0.10/1K characters` | 1K characters | yes | `environment_observed` |
| `elevenlabs-music-v2` | `$0.15/minute` | minute | yes | `environment_observed` |
| `elevenlabs-sound-v3` | “credit-billed”; no amount | credits | no | `environment_observed` / `unavailable` |

What the ranges do **not** say (`environment_observed`): which resolution, quality tier, `n`, or
reference count produces the low or high end. The prose ranges are not per-resolution tables. For
image models with `n`, cost scales with `n`; for per-second video, cost scales with chosen duration.
Token-billed video has no published token-count formula, so it cannot be converted to a per-second
estimate from catalog data (`unavailable`).

Prices above are the vendor's own prose captured on 2026-12-11; they are the amounts the catalogue publishes to a developer-held credential, not a quote, and the vendor's page remains authoritative.

### 3.3 Consequence for the app

- The APK must not compute an authoritative price from the catalog. The gateway should own a parsed
  price table (or a curated override) and return an estimate; the app renders a confirmation sheet
  (`ConfirmCostSheet`) from that response (`[INFERENCE]`, engineering recommendation).
- When no amount is published (`nano-banana-3`, `happywan`, sound effects), show “estimate
  unavailable” and still require explicit confirmation. Never substitute `0` and never infer from a
  sibling model (`[INFERENCE]`; the `unavailable` facts above forbid a fact claim).
- The catalog range can be shown as a bound, not a quote: label it “published range” and include the
  retrieved-at date. A range whose low and high ends differ should not be collapsed to a single
  number (`[INFERENCE]`).
- Recommended estimate shape for `/v1/amr/images|videos` confirmation detail (`[INFERENCE]`):

```json
{
  "model": "gpt-image-2.6-flare",
  "kind": "image",
  "currency": "USD",
  "unit": "image",
  "publishedMin": 0.0087,
  "publishedMax": 0.046,
  "quantity": 1,
  "estimatedMin": 0.0087,
  "estimatedMax": 0.046,
  "confidence": "published_range",
  "source": "catalog.description",
  "retrievedAt": "2026-12-11T23:07:47Z"
}
```

`confidence` values should distinguish `published_fixed`, `published_range`, and `unknown`. The
fixture stores the parsed amount plus the original prose substring so a server can re-validate it.

## 4. Mobile form conventions

### 4.1 Control vocabulary

| Schema shape | Recommended Compose control |
| --- | --- |
| `model` (`const`) | Hidden pinned value; not rendered |
| `prompt` (string, `minLength: 1`) | Multiline prompt editor, 4–8 visible lines, character counter; required |
| `images` on image edits (array of ids, `minItems: 1`) | Library asset picker, multi-select, committed ids only, thumbnail strip, live `n/max` badge |
| `images` on video (array of `{asset_id, role}`) | Library image picker with per-item role dropdown (model-specific enum), max badge |
| `videos` / `audios` (array of ids) | Library video/audio picker, max badge; one item per row |
| `size` (enum of K values) | Single-choice chips or segmented control (2–4 options) |
| `output` (exact `{aspect_ratio, resolution}` pairs) | Two-dimensional pair picker: aspect chips × resolution chips, invalid pairs disabled, or a single list of allowed pairs when small |
| `quality` (3-value enum) | Segmented control; show only schema values |
| `output_format` (2–4 values) | Dropdown for 3–4 values, segmented for 2 |
| `background` (2–3 values) | Segmented control; disable formats forbidden by capabilities |
| `complexity`, `moderation` | Segmented control |
| `n` (integer 1–10) | Stepper with bounds |
| `frame_count` (2–16) | Stepper, visible only when `output_format=gif` |
| `frame_duration_ms` (20–2000) | Slider, step 10 ms, visible only when `output_format=gif` |
| `seed` (integer, `-1..2147483647`) | Numeric field plus a “random” affordance; keep `-1` semantics out of copy because they are undocumented |
| `negative_prompt` (string) | Optional multiline field |
| `optimize_prompt`, `watermark`, `web_search`, `image_search`, `loop`, `force_instrumental` | Switch when a default exists; tri-state Unset/On/Off when no default exists |
| `thinking_level` (enum) | Segmented control |
| `temperature`, `top_p` (0..1) | Slider, step 0.01 |
| `prompt_optimization_mode` | Two-option segmented control |
| `ratio` (enum including `adaptive`) | Aspect chips; `adaptive` shown only where published |
| `duration` (finite enum) | Discrete dropdown or slider with tick labels; no free numeric entry; require an explicit choice where defaults conflict |
| `resolution` (enum of p values) | Chips |
| `generate_audio` | Disabled “always on” switch on `magi-2`; tri-state Unset/On/Off elsewhere |
| `omni_reference_task_type` | Advanced dropdown |
| `voice` (opaque enum) | Dropdown; ids are the only labels published |
| Nested audio `parameters` | Collapsible advanced section with typed controls |

Rationale for the pair picker: the schema's `output` is an exact pair list, not two independent
enums; independent dropdowns would let a user select an unpublished combination (`environment_observed`;
`oneOf` branches). The fixture collapses this to enums plus `x-allowed-pairs` for form rendering, and
the collapsed list is verified equal to `capabilities.profiles` (§10). A runtime renderer that reads
the raw schema must consume the `oneOf` pairs instead of the collapsed key (`[INFERENCE]`).

### 4.2 Default precedence

1. If the field's `input_schema` has a `default`, preselect it (`environment_observed`).
2. Else, if `capabilities` publishes a default that is a member of the schema enum and the field is
   not one of the known conflicts (`magi-2` duration, `happywan` duration), preselect it
   (`environment_observed` + engineering rule).
3. Else show “provider default” and omit the field. Sending a guessed value changes behavior
   (`[INFERENCE]`; the catalog does not document provider defaults for bare booleans).
4. Omit optional fields the user did not change; never serialize the whole schema with empty values
   (`[INFERENCE]`).

### 4.3 Requiredness

For every image generation endpoint the required set is exactly `model` and `prompt`; for image edits
it is `model`, `prompt`, `images`. For every video submit endpoint it is `model` and `prompt`. Audio
requires `model`, `voice`, `parameters` for speech, and `model`, `parameters` for music and sound
effects (`environment_observed`).

Because `model` is required and `const`, the app always sends it; it is not a user choice. `prompt`
has no published `maxLength` on image/video entries, only `minLength: 1`; the audio entries publish
`limits.max_prompt_length` (§7) (`environment_observed`).

## 5. Image models

Summary of catalog facts (`environment_observed`):

| Model | Catalog role | Sizes | Generation pairs | Edits pairs | Max refs | Notes |
| --- | --- | --- | --- | --- | --- | --- |
| `gpt-image-2` | high-quality general | 1K/2K/3K/4K | 16 | 16 | 10 | no `n`; quality low/medium/high |
| `gpt-image-2.6-flare` | budget cover / fast | 1K/2K/3K/4K | 15 | 14 | 16 | live-proven at 1:1/1K; 16:9 and 9:16 start at 2K |
| `gpt-image-2.6-sunburst` | high-fidelity | 1K/2K/3K/4K | 15 | 14 | 16 | same parameter surface as Flare |
| `nano-banana-2` | high-detail | 1K/2K/4K | 30 | 30 | 14 | seed, search, temperature, top_p |
| `nano-banana-2-lite` | 1K budget | 1K only | 14 | 14 | 14 | seed; no search/temperature |
| `nano-banana-3` | large format | 1K/2K/4K/8K | 56 | 56 | 14 | no price; 15 MiB refs; edit-only upscale |
| `seedream-5.0` | balanced 2K | 2K/3K | 16 | 16 | 10 | no seed |
| `seedream-5.0-flash` | fast/cheap | 1K/1.5K/2K | 24 | 24 | 10 | seed, negative_prompt, watermark |
| `seedream-5.0-pro` | premium | 1K/1.5K/2K | 14 | 14 | 10 | prompt_optimization_mode |
| `seedream-5.5` | latest cheap | 1K/1.5K/2K | 24 | 24 | 10 | seed, background, watermark |

The 16:9 and 9:16 profiles of `gpt-image-2.6-flare` and `gpt-image-2.6-sunburst` begin at **2K**;
1K offers only 1:1, 4:3, 3:4, 3:2, 2:3 and 4:5, while 2K adds 16:9, 9:16, 21:9 and 9:21 alongside
1:1 (`environment_observed`). This is why a 16:9 cover from the budget model costs at least a 2K
generation: the pair picker must not offer 16:9@1K (`[INFERENCE]`).

### 5.1 `gpt-image-2`

| Field | Endpoint | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- | --- |
| `model` | both | `string`; const `gpt-image-2`; minLength 1 | required on generate + edit | — | Hidden pinned value; never user-editable |
| `prompt` | both | `string`; minLength 1 | required on generate + edit | — | Multiline prompt editor (4–8 lines), live counter; required |
| `images` | edit | `array`; minItems 1; maxItems 10; items `string` | required on edit | — | Library asset picker, multi-select; committed ids only; min 1; thumbnail strip |
| `size` | both | `string`; enum `1K`, `2K`, `3K`, `4K`; minLength 1 | optional | — | Resolution single-choice chips (1K / 2K / 3K / 4K); default none |
| `output` | both | `object` | optional | — | Aspect-ratio × resolution pair picker; only `x-allowed-pairs`; invalid pairs disabled |
| `quality` | both | `string`; enum `high`, `low`, `medium`; minLength 1 | optional | "low" | 3-option segmented control; default low |
| `output_format` | both | `string`; enum `jpeg`, `png`; minLength 1 | optional | "png" | Dropdown/chips (jpeg / png); default png |

Notes:

- The live schema and capabilities expose `quality=high|low|medium` with default `low`
  (`environment_observed`); the wider quality prose conflict recorded in
  `OD-RECON/synthesis.md` §2.3 applies to the two GPT-2.6 models, not to this one.
- The description says up to 5 reference images; the edit schema and capabilities allow 10
  (`environment_observed`). Use the schema maximum.
- `output` and legacy `size` are mutually exclusive per the official guide; the schema does not encode
  the exclusion. The app should send `output` only (`documented`).

### 5.2 `gpt-image-2.6-flare`

| Field | Endpoint | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- | --- |
| `model` | both | `string`; const `gpt-image-2.6-flare`; minLength 1 | required on generate + edit | — | Hidden pinned value; never user-editable |
| `prompt` | both | `string`; minLength 1 | required on generate + edit | — | Multiline prompt editor (4–8 lines), live counter; required |
| `images` | edit | `array`; minItems 1; maxItems 16; items `string` | required on edit | — | Library asset picker, multi-select; committed ids only; min 1; thumbnail strip |
| `size` | both | `string`; enum `1K`, `2K`, `3K`, `4K`; minLength 1 | optional | — | Resolution single-choice chips (1K / 2K / 3K / 4K); default none |
| `output` | both | `object` | optional | — | Aspect-ratio × resolution pair picker; only `x-allowed-pairs`; invalid pairs disabled |
| `quality` | both | `string`; enum `high`, `low`, `medium`; minLength 1 | optional | "low" | 3-option segmented control; default low |
| `output_format` | both | `string`; enum `png`, `jpeg`, `webp`, `gif`; minLength 1 | optional | "png" | Dropdown/chips (png / jpeg / webp / gif); default png |
| `background` | both | `string`; enum `auto`, `opaque`, `transparent`; minLength 1 | optional | "auto" | 3-way segmented (auto / opaque / transparent); gate formats per capabilities |
| `complexity` | both | `string`; enum `low`, `medium`, `high`; minLength 1 | optional | "high" | 3-way segmented; default high |
| `moderation` | both | `string`; enum `auto`, `low`; minLength 1 | optional | "auto" | 2-way segmented; default auto |
| `n` | both | `integer`; min 1; max 10 | optional | 1 | Stepper 1–10; default 1 |
| `frame_count` | both | `integer`; min 2; max 16 | optional | 9 | Stepper 2–16; visible only when `output_format=gif`; default 9 |
| `frame_duration_ms` | both | `integer`; min 20; max 2000 | optional | 200 | Slider 20–2000 ms (step 10 ms); visible only when `output_format=gif`; default 200 |
| `mask_asset_id` | edit | `string`; minLength 1 | optional | — | Advanced: asset picker; edits only |
| `markup_asset_id` | edit | `string`; minLength 1 | optional | — | Advanced: asset picker; edits only |

Notes:

- Live-proven path: 1:1/1K, quality low, complexity low, PNG, `n=1` succeeded; submit 202, polled to
  `succeeded`, 1024×1024 PNG, 782,132 bytes (`empirically_tested`; captured in
  `OD-RECON/evidence/native-image-gpt-image-flare-2026-12-11.json`). This note did not
  repeat the paid generation.
- 16:9 and 9:16 exist only at 2K and 4K, so a platform cover needs 2K followed by local scaling
  (`environment_observed`).
- `frame_count` and `frame_duration_ms` are meaningful only with `output_format=gif`; the gate lives
  in `capabilities.parameters`, not in the schema (`environment_observed`).
- `background=transparent` disallows `jpeg` and `gif` (`environment_observed`).
- `mask_asset_id` and `markup_asset_id` are edit-only (`environment_observed`).

### 5.3 `gpt-image-2.6-sunburst`

| Field | Endpoint | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- | --- |
| `model` | both | `string`; const `gpt-image-2.6-sunburst`; minLength 1 | required on generate + edit | — | Hidden pinned value; never user-editable |
| `prompt` | both | `string`; minLength 1 | required on generate + edit | — | Multiline prompt editor (4–8 lines), live counter; required |
| `images` | edit | `array`; minItems 1; maxItems 16; items `string` | required on edit | — | Library asset picker, multi-select; committed ids only; min 1; thumbnail strip |
| `size` | both | `string`; enum `1K`, `2K`, `3K`, `4K`; minLength 1 | optional | — | Resolution single-choice chips (1K / 2K / 3K / 4K); default none |
| `output` | both | `object` | optional | — | Aspect-ratio × resolution pair picker; only `x-allowed-pairs`; invalid pairs disabled |
| `quality` | both | `string`; enum `high`, `low`, `medium`; minLength 1 | optional | "low" | 3-option segmented control; default low |
| `output_format` | both | `string`; enum `png`, `jpeg`, `webp`, `gif`; minLength 1 | optional | "png" | Dropdown/chips (png / jpeg / webp / gif); default png |
| `background` | both | `string`; enum `auto`, `opaque`, `transparent`; minLength 1 | optional | "auto" | 3-way segmented (auto / opaque / transparent); gate formats per capabilities |
| `complexity` | both | `string`; enum `low`, `medium`, `high`; minLength 1 | optional | "high" | 3-way segmented; default high |
| `moderation` | both | `string`; enum `auto`, `low`; minLength 1 | optional | "auto" | 2-way segmented; default auto |
| `n` | both | `integer`; min 1; max 10 | optional | 1 | Stepper 1–10; default 1 |
| `frame_count` | both | `integer`; min 2; max 16 | optional | 9 | Stepper 2–16; visible only when `output_format=gif`; default 9 |
| `frame_duration_ms` | both | `integer`; min 20; max 2000 | optional | 200 | Slider 20–2000 ms (step 10 ms); visible only when `output_format=gif`; default 200 |
| `mask_asset_id` | edit | `string`; minLength 1 | optional | — | Advanced: asset picker; edits only |
| `markup_asset_id` | edit | `string`; minLength 1 | optional | — | Advanced: asset picker; edits only |

Notes: same parameter surface and gates as Flare; the difference is catalog positioning (high
fidelity) and price range, not request fields (`environment_observed`).

### 5.4 `nano-banana-2`

| Field | Endpoint | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- | --- |
| `model` | both | `string`; const `nano-banana-2`; minLength 1 | required on generate + edit | — | Hidden pinned value; never user-editable |
| `prompt` | both | `string`; minLength 1 | required on generate + edit | — | Multiline prompt editor (4–8 lines), live counter; required |
| `images` | edit | `array`; minItems 1; maxItems 14; items `string` | required on edit | — | Library asset picker, multi-select; committed ids only; min 1; thumbnail strip |
| `size` | both | `string`; enum `1K`, `2K`, `4K`; minLength 1 | optional | — | Resolution single-choice chips (1K / 2K / 4K); default none |
| `output` | both | `object` | optional | — | Aspect-ratio × resolution pair picker; only `x-allowed-pairs`; invalid pairs disabled |
| `seed` | both | `integer`; min -1; max 2147483647 | optional | — | Numeric field + random toggle; Long range; `-1` semantics undocumented |
| `thinking_level` | both | `string`; enum `minimal`, `high`; minLength 1 | optional | "minimal" | Segmented (minimal / high); default minimal |
| `web_search` | both | `boolean` | optional | false | Switch; default false |
| `image_search` | both | `boolean` | optional | false | Switch; default false |
| `temperature` | both | `number`; min 0; max 1 | optional | — | Slider 0.0–1.0 (step 0.01); no default |
| `top_p` | both | `number`; min 0; max 1 | optional | — | Slider 0.0–1.0 (step 0.01); no default |

Notes: description says up to 5 references, while schema/capabilities allow 14; use 14
(`environment_observed`). Seed is model-specific; do not show it on models that lack the field.
The meaning of `seed=-1` is not documented (`unavailable`).

### 5.5 `nano-banana-2-lite`

| Field | Endpoint | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- | --- |
| `model` | both | `string`; const `nano-banana-2-lite`; minLength 1 | required on generate + edit | — | Hidden pinned value; never user-editable |
| `prompt` | both | `string`; minLength 1 | required on generate + edit | — | Multiline prompt editor (4–8 lines), live counter; required |
| `images` | edit | `array`; minItems 1; maxItems 14; items `string` | required on edit | — | Library asset picker, multi-select; committed ids only; min 1; thumbnail strip |
| `size` | both | `string`; enum `1K`; minLength 1 | optional | — | Resolution single-choice chips (1K); default none |
| `output` | both | `object` | optional | — | Aspect-ratio × resolution pair picker; only `x-allowed-pairs`; invalid pairs disabled |
| `seed` | both | `integer`; min -1; max 2147483647 | optional | — | Numeric field + random toggle; Long range; `-1` semantics undocumented |
| `thinking_level` | both | `string`; enum `minimal`, `high`; minLength 1 | optional | "minimal" | Segmented (minimal / high); default minimal |

Notes: 1K only; 14 pairs cover standard ratios plus 4:1, 1:4, 8:1 and 1:8
(`environment_observed`). This is the budget 1K option and publishes `seed`.

### 5.6 `nano-banana-3`

| Field | Endpoint | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- | --- |
| `model` | both | `string`; const `nano-banana-3`; minLength 1 | required on generate + edit | — | Hidden pinned value; never user-editable |
| `prompt` | both | `string`; minLength 1 | required on generate + edit | — | Multiline prompt editor (4–8 lines), live counter; required |
| `images` | edit | `array`; minItems 1; maxItems 14; items `string` | required on edit | — | Library asset picker, multi-select; committed ids only; min 1; thumbnail strip |
| `size` | both | `string`; enum `1K`, `2K`, `4K`, `8K`; minLength 1 | optional | — | Resolution single-choice chips (1K / 2K / 4K / 8K); default none |
| `output` | both | `object` | optional | — | Aspect-ratio × resolution pair picker; only `x-allowed-pairs`; invalid pairs disabled |
| `output_format` | both | `string`; enum `png`, `jpeg`, `svg`; minLength 1 | optional | "png" | Dropdown/chips (png / jpeg / svg); default png |
| `background` | both | `string`; enum `auto`, `opaque`, `transparent`; minLength 1 | optional | "auto" | 3-way segmented (auto / opaque / transparent); gate formats per capabilities |
| `thinking_level` | both | `string`; enum `minimal`, `medium`, `high`; minLength 1 | optional | "medium" | Segmented (minimal / medium / high); default medium |
| `web_search` | both | `boolean` | optional | false | Switch; default false |
| `image_search` | both | `boolean` | optional | false | Switch; default false |
| `task` | edit | `string`; enum `upscale`; minLength 1 | optional | — | Edit-mode upscale toggle; advanced; edits only |

Notes: 56 exact pairs, the largest set; 8K is published. `description` and `llm_description` are
empty, so no price is available even as prose (`environment_observed` / `unavailable`). Reference
limit is 15,728,640 bytes (15 MiB), half the 30 MiB used elsewhere; the picker must enforce the
per-model limit (`environment_observed`). `background=transparent` forbids `jpeg`; `task=upscale` is
edit-only (`environment_observed`).

### 5.7 `seedream-5.0`

| Field | Endpoint | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- | --- |
| `model` | both | `string`; const `seedream-5.0`; minLength 1 | required on generate + edit | — | Hidden pinned value; never user-editable |
| `prompt` | both | `string`; minLength 1 | required on generate + edit | — | Multiline prompt editor (4–8 lines), live counter; required |
| `images` | edit | `array`; minItems 1; maxItems 10; items `string` | required on edit | — | Library asset picker, multi-select; committed ids only; min 1; thumbnail strip |
| `size` | both | `string`; enum `2K`, `3K`; minLength 1 | optional | — | Resolution single-choice chips (2K / 3K); default none |
| `output` | both | `object` | optional | — | Aspect-ratio × resolution pair picker; only `x-allowed-pairs`; invalid pairs disabled |
| `output_format` | both | `string`; enum `jpeg`, `png`; minLength 1 | optional | "jpeg" | Dropdown/chips (jpeg / png); default jpeg |

Notes: no seed; 2K minimum. Description says 5 references while schema allows 10
(`environment_observed`). 16 pairs at 2K/3K (`environment_observed`).

### 5.8 `seedream-5.0-flash`

| Field | Endpoint | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- | --- |
| `model` | both | `string`; const `seedream-5.0-flash`; minLength 1 | required on generate + edit | — | Hidden pinned value; never user-editable |
| `prompt` | both | `string`; minLength 1 | required on generate + edit | — | Multiline prompt editor (4–8 lines), live counter; required |
| `images` | edit | `array`; minItems 1; maxItems 10; items `string` | required on edit | — | Library asset picker, multi-select; committed ids only; min 1; thumbnail strip |
| `size` | both | `string`; enum `1K`, `1.5K`, `2K`; minLength 1 | optional | — | Resolution single-choice chips (1K / 1.5K / 2K); default none |
| `output` | both | `object` | optional | — | Aspect-ratio × resolution pair picker; only `x-allowed-pairs`; invalid pairs disabled |
| `output_format` | both | `string`; enum `jpeg`, `png`; minLength 1 | optional | "jpeg" | Dropdown/chips (jpeg / png); default jpeg |
| `background` | edit | `string`; enum `opaque`, `transparent`; minLength 1 | optional | "opaque" | 2-way segmented (opaque / transparent); gate formats per capabilities |
| `seed` | both | `integer`; min -1; max 2147483647 | optional | — | Numeric field + random toggle; Long range; `-1` semantics undocumented |
| `negative_prompt` | both | `string` | optional | — | Optional multiline; no published maximum |
| `optimize_prompt` | both | `boolean` | optional | — | Tri-state Unset/On/Off (no schema default) |
| `watermark` | both | `boolean` | optional | false | Switch; default false |

Notes: this is the seeded / negative-prompt image option (`environment_observed`). `background` is
edit-only; it is absent from the generation schema and marked `operations:["image_edits"]`
(`environment_observed`). `optimize_prompt` has no default, so “omit” and `false` are not documented
as equivalent (`unavailable`).

### 5.9 `seedream-5.0-pro`

| Field | Endpoint | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- | --- |
| `model` | both | `string`; const `seedream-5.0-pro`; minLength 1 | required on generate + edit | — | Hidden pinned value; never user-editable |
| `prompt` | both | `string`; minLength 1 | required on generate + edit | — | Multiline prompt editor (4–8 lines), live counter; required |
| `images` | edit | `array`; minItems 1; maxItems 10; items `string` | required on edit | — | Library asset picker, multi-select; committed ids only; min 1; thumbnail strip |
| `size` | both | `string`; enum `1K`, `1.5K`, `2K`; minLength 1 | optional | — | Resolution single-choice chips (1K / 1.5K / 2K); default none |
| `output` | both | `object` | optional | — | Aspect-ratio × resolution pair picker; only `x-allowed-pairs`; invalid pairs disabled |
| `output_format` | both | `string`; enum `jpeg`, `png`; minLength 1 | optional | "jpeg" | Dropdown/chips (jpeg / png); default jpeg |
| `background` | edit | `string`; enum `opaque`, `transparent`; minLength 1 | optional | "opaque" | 2-way segmented (opaque / transparent); gate formats per capabilities |
| `prompt_optimization_mode` | both | `string`; enum `standard`, `fast`; minLength 1 | optional | "standard" | 2-way segmented (standard / fast); default standard |

Notes: 14 pairs; 1K only at 1:1; description says 5 references, schema allows 10
(`environment_observed`). Background is edit-only (`environment_observed`).

### 5.10 `seedream-5.5`

| Field | Endpoint | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- | --- |
| `model` | both | `string`; const `seedream-5.5`; minLength 1 | required on generate + edit | — | Hidden pinned value; never user-editable |
| `prompt` | both | `string`; minLength 1 | required on generate + edit | — | Multiline prompt editor (4–8 lines), live counter; required |
| `images` | edit | `array`; minItems 1; maxItems 10; items `string` | required on edit | — | Library asset picker, multi-select; committed ids only; min 1; thumbnail strip |
| `size` | both | `string`; enum `1K`, `1.5K`, `2K`; minLength 1 | optional | — | Resolution single-choice chips (1K / 1.5K / 2K); default none |
| `output` | both | `object` | optional | — | Aspect-ratio × resolution pair picker; only `x-allowed-pairs`; invalid pairs disabled |
| `output_format` | both | `string`; enum `png`, `jpeg`; minLength 1 | optional | "png" | Dropdown/chips (png / jpeg); default png |
| `background` | both | `string`; enum `auto`, `opaque`, `transparent`; minLength 1 | optional | "auto" | 3-way segmented (auto / opaque / transparent); gate formats per capabilities |
| `seed` | both | `integer`; min -1; max 2147483647 | optional | — | Numeric field + random toggle; Long range; `-1` semantics undocumented |
| `optimize_prompt` | both | `boolean` | optional | true | Switch; default True |
| `watermark` | both | `boolean` | optional | false | Switch; default false |

Notes: description says up to 1 reference image while schema allows 10; use 10
(`environment_observed`). Useful for guided edits and seeded variation; `background=transparent`
forbids `jpeg` (`environment_observed`).

## 6. Video models

Summary (`environment_observed`):

| Model | Duration enum | Resolutions | Ratios | Image roles / max | Extras | Price prose |
| --- | --- | --- | --- | --- | --- | --- |
| `doubao-seedance-2-5-260628` | 4–30 s | 480p/720p/1080p | 7 incl. adaptive | first_frame, reference / 1 | videos, audios, task type, audio | token-billed |
| `doubao-seedance-2-5-flash-261115` | 4–30 s | 480p/720p | 7 incl. adaptive | first_frame, reference / 1 | same | token-billed |
| `happywan` | -1 or 2–30 s | 480p/720p/1080p | 7 incl. adaptive | first/last/reference / 5 | 1 video, 1 audio, task type, audio, watermark | none |
| `magi-2` | 4–5 s | 1080p | 6 | first/last/reference / 5 | mandatory audio | $0.048–$0.052/s |
| `wan-2.7` | 2–15 s | 720p/1080p | 6 incl. adaptive | first_frame, reference / 1 | — | $0.10–$0.15/s |

None of the native video schemas publishes `seed`; there is no video seed control
(`environment_observed`). `ratio` should be omitted or set to `adaptive` when a first frame controls
the shape, where `adaptive` is published (`documented` in `OD-RECON/wire.md`; schema
description).

### 6.1 `doubao-seedance-2-5-260628`

| Field | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- |
| `model` | `string`; const `doubao-seedance-2-5-260628`; minLength 1 | required | — | Hidden pinned value; never user-editable |
| `prompt` | `string`; minLength 1 | required | — | Multiline prompt editor (4–8 lines), live counter; required |
| `images` | `array`; maxItems 1; items {asset_id:string; role=first_frame / reference}; item required asset_id | optional | — | Library image picker; max 1; per-item role dropdown (first_frame / reference) |
| `videos` | `array`; items {asset_id:string}; item required asset_id | optional | — | Library video picker; no max published; committed ids only |
| `audios` | `array`; items {asset_id:string}; item required asset_id | optional | — | Library audio picker; no max published; committed ids only |
| `omni_reference_task_type` | `string`; enum `auto`, `reference`, `edit`, `extend` | optional | — | Advanced dropdown (auto / reference / edit / extend); default unset |
| `ratio` | `string`; enum `16:9`, `4:3`, `1:1`, `3:4`, `9:16`, `21:9`, `adaptive`; minLength 1; When images includes a first_frame or last_frame, omit ratio or set it to "adaptive" (output follows the first-frame image ratio). | optional | — | Aspect chips (16:9 / 4:3 / 1:1 / 3:4 / 9:16 / 21:9 / adaptive); omit or `adaptive` with first frame |
| `duration` | `integer`; enum `5`, `4`, `6`, `7`, `8`, `9`, `10`, `11`, `12`, `13`, `14`, `15`, `16`, `17`, `18`, `19`, `20`, `21`, `22`, `23`, `24`, `25`, `26`, `27`, `28`, `29`, `30` | optional | 5 | Discrete dropdown/slider over the exact enum; no free numeric entry; require explicit choice where defaults conflict |
| `resolution` | `string`; enum `720p`, `480p`, `1080p`; minLength 1 | optional | — | Chips (720p / 480p / 1080p); send explicit value |
| `generate_audio` | `boolean` | optional | — | Tri-state Unset/On/Off; no catalog default |

Notes:

- `generate_audio` has no schema default; the prior submission used `false` explicitly, and that
  request was rejected on entitlement before a task existed, so the provider default remains
  `unavailable` (`empirically_tested` for the 429; `unavailable` for the default).
- `images` max is 1 and roles are `first_frame|reference`; no `last_frame` on this model
  (`environment_observed`).
- `videos` and `audios` have no published `maxItems`; a conservative UI should allow one each
  (`[INFERENCE]`, no catalog bound).
- 1080p is published; the flash variant is not.

### 6.2 `doubao-seedance-2-5-flash-261115`

| Field | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- |
| `model` | `string`; const `doubao-seedance-2-5-flash-261115`; minLength 1 | required | — | Hidden pinned value; never user-editable |
| `prompt` | `string`; minLength 1 | required | — | Multiline prompt editor (4–8 lines), live counter; required |
| `images` | `array`; maxItems 1; items {asset_id:string; role=first_frame / reference}; item required asset_id | optional | — | Library image picker; max 1; per-item role dropdown (first_frame / reference) |
| `videos` | `array`; items {asset_id:string}; item required asset_id | optional | — | Library video picker; no max published; committed ids only |
| `audios` | `array`; items {asset_id:string}; item required asset_id | optional | — | Library audio picker; no max published; committed ids only |
| `omni_reference_task_type` | `string`; enum `auto`, `reference`, `edit`, `extend` | optional | — | Advanced dropdown (auto / reference / edit / extend); default unset |
| `ratio` | `string`; enum `16:9`, `4:3`, `1:1`, `3:4`, `9:16`, `21:9`, `adaptive`; minLength 1; When images includes a first_frame or last_frame, omit ratio or set it to "adaptive" (output follows the first-frame image ratio). | optional | — | Aspect chips (16:9 / 4:3 / 1:1 / 3:4 / 9:16 / 21:9 / adaptive); omit or `adaptive` with first frame |
| `duration` | `integer`; enum `5`, `4`, `6`, `7`, `8`, `9`, `10`, `11`, `12`, `13`, `14`, `15`, `16`, `17`, `18`, `19`, `20`, `21`, `22`, `23`, `24`, `25`, `26`, `27`, `28`, `29`, `30` | optional | 5 | Discrete dropdown/slider over the exact enum; no free numeric entry; require explicit choice where defaults conflict |
| `resolution` | `string`; enum `720p`, `480p`; minLength 1 | optional | — | Chips (720p / 480p); send explicit value |
| `generate_audio` | `boolean` | optional | — | Tri-state Unset/On/Off; no catalog default |

Notes: the budget video candidate, 4–30 s at 480p/720p (`environment_observed`). A 4 s / 480p /
16:9 / `generate_audio:false` submission returned HTTP 429 `tier_limit_exceeded` before task
creation (`empirically_tested`; `operator_required` for entitlement). No video was produced.

### 6.3 `happywan`

| Field | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- |
| `model` | `string`; const `happywan`; minLength 1 | required | — | Hidden pinned value; never user-editable |
| `prompt` | `string`; minLength 1 | required | — | Multiline prompt editor (4–8 lines), live counter; required |
| `images` | `array`; maxItems 5; items {asset_id:string; role=first_frame / last_frame / reference}; item required asset_id | optional | — | Library image picker; max 5; per-item role dropdown (first_frame / last_frame / reference) |
| `videos` | `array`; maxItems 1; items {asset_id:string}; item required asset_id | optional | — | Library video picker; max 1; committed ids only |
| `audios` | `array`; maxItems 1; items {asset_id:string}; item required asset_id | optional | — | Library audio picker; max 1; committed ids only |
| `omni_reference_task_type` | `string`; enum `auto`, `reference`, `edit`, `extend` | optional | — | Advanced dropdown (auto / reference / edit / extend); default unset |
| `ratio` | `string`; enum `adaptive`, `21:9`, `16:9`, `4:3`, `1:1`, `3:4`, `9:16`; minLength 1 | optional | — | Aspect chips (adaptive / 21:9 / 16:9 / 4:3 / 1:1 / 3:4 / 9:16); omit or `adaptive` with first frame |
| `duration` | `integer`; enum `5`, `-1`, `2`, `3`, `4`, `6`, `7`, `8`, `9`, `10`, `11`, `12`, `13`, `14`, `15`, `16`, `17`, `18`, `19`, `20`, `21`, `22`, `23`, `24`, `25`, `26`, `27`, `28`, `29`, `30` | optional | -1 | Discrete dropdown/slider over the exact enum; no free numeric entry; require explicit choice where defaults conflict |
| `resolution` | `string`; enum `480p`, `720p`, `1080p`; minLength 1 | optional | — | Chips (480p / 720p / 1080p); send explicit value |
| `generate_audio` | `boolean` | optional | — | Tri-state Unset/On/Off; no catalog default |
| `watermark` | `boolean` | optional | — | Tri-state Unset/On/Off; no schema default |

Notes:

- Duration default conflict: schema `-1` vs capabilities `5`; the `-1` sentinel meaning is
  `unavailable`. The UI must require an explicit 2–30 s integer and must not send `-1`
  (`environment_observed` + `unavailable`).
- `max_total_inputs` is 5 while individual maxima allow 5 images + 1 video + 1 audio; enforce the
  total, not just each field (`environment_observed`).
- `allow_standalone_last_frame: false`: a `last_frame` requires a `first_frame`
  (`environment_observed`). This is a cross-field gate the schema does not encode.
- No price prose and an empty description (`unavailable`).
- This is the multimodal multi-reference option: up to 1 video + 1 audio plus images
  (`environment_observed`).

### 6.4 `magi-2`

| Field | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- |
| `model` | `string`; const `magi-2`; minLength 1 | required | — | Hidden pinned value; never user-editable |
| `prompt` | `string`; minLength 1 | required | — | Multiline prompt editor (4–8 lines), live counter; required |
| `images` | `array`; maxItems 5; items {asset_id:string; role=first_frame / last_frame / reference}; item required asset_id | optional | — | Library image picker; max 5; per-item role dropdown (first_frame / last_frame / reference) |
| `ratio` | `string`; enum `16:9`, `4:3`, `1:1`, `3:4`, `9:16`, `21:9`; minLength 1 | optional | — | Aspect chips (16:9 / 4:3 / 1:1 / 3:4 / 9:16 / 21:9) |
| `duration` | `integer`; enum `4`, `5` | optional | 5 | Discrete dropdown/slider over the exact enum; no free numeric entry; require explicit choice where defaults conflict |
| `resolution` | `string`; enum `1080p`; minLength 1 | optional | — | Chips (1080p); send explicit value |
| `generate_audio` | `boolean`; enum `true` | optional | true | Disabled switch shown as always on (only `true` accepted) |

Notes:

- Duration default conflict: schema `5` vs capabilities `4`; require an explicit 4 or 5
  (`environment_observed`).
- Native audio is mandatory: `generate_audio` enum is `[true]`; official documentation says `false`
  returns HTTP 400 (`documented`; schema `environment_observed`). Do not offer an off state.
- 1080p only, 4–5 s only; the shortest 1080p-with-audio option (`environment_observed`).
- A prior 4 s / 1080p submission was rejected with HTTP 429 `tier_limit_exceeded` before task
  creation (`empirically_tested`; `operator_required`).

### 6.5 `wan-2.7`

| Field | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- |
| `model` | `string`; const `wan-2.7`; minLength 1 | required | — | Hidden pinned value; never user-editable |
| `prompt` | `string`; minLength 1 | required | — | Multiline prompt editor (4–8 lines), live counter; required |
| `images` | `array`; maxItems 1; items {asset_id:string; role=first_frame / reference}; item required asset_id | optional | — | Library image picker; max 1; per-item role dropdown (first_frame / reference) |
| `ratio` | `string`; enum `16:9`, `9:16`, `1:1`, `4:3`, `3:4`, `adaptive`; minLength 1; When images includes a first_frame or last_frame, omit ratio or set it to "adaptive" (output follows the first-frame image ratio). | optional | — | Aspect chips (16:9 / 9:16 / 1:1 / 4:3 / 3:4 / adaptive); omit or `adaptive` with first frame |
| `duration` | `integer`; enum `5`, `2`, `3`, `4`, `6`, `7`, `8`, `9`, `10`, `11`, `12`, `13`, `14`, `15` | optional | 5 | Discrete dropdown/slider over the exact enum; no free numeric entry; require explicit choice where defaults conflict |
| `resolution` | `string`; enum `720p`, `1080p`; minLength 1 | optional | — | Chips (720p / 1080p); send explicit value |

Notes: 2–15 s, 720p/1080p, one reference image (`environment_observed`). An earlier observation
reported the malformed capability default `"p"`; this retrieval shows `720p`, so the defect was not
reproduced, but an explicit `720p`/`1080p` must still be sent (`environment_observed`). No audio
control is published; do not show one (`unavailable`).

## 7. Native audio generation entries

Native audio generation **does exist** in the account catalog: two speech entries, one music entry
and one sound-effects entry (`environment_observed`). They are absent from `/v1/models`, are not part
of the current app contract (image/video only), and were **not** exercised by any generation request
in this review (`unavailable` for runtime behavior).

| Model | Kind | Submit endpoint | Poll endpoint | Prompt limit | Price |
| --- | --- | --- | --- | --- | --- |
| `byteplus-tts-2` | `audio_speech` | `POST /api/v1/media/audio/speech` | `GET /api/v1/media/audio/tasks/{taskId}` | 1024 | `$0.03/1K characters` |
| `elevenlabs-v3` | `audio_speech` | `POST /api/v1/media/audio/speech` | same | 5000 | `$0.10/1K characters` |
| `elevenlabs-music-v2` | `audio_music` | `POST /api/v1/media/audio/music` | same | 2000 | `$0.15/minute` |
| `elevenlabs-sound-v3` | `audio_sound_effects` | `POST /api/v1/media/audio/sound-effects` | same | 450 | credit-billed, amount unavailable |

Schema facts (`environment_observed`):

- Speech bodies are `{model, voice, parameters:{text, …}}`; `voice` is a required enum. BytePlus
  publishes 10 voice ids, ElevenLabs 7; none has display names or language labels. Speech parameters
  include audio format, sample rate, speech/loudness rate, and (ElevenLabs) seed, language code and
  nested `voice_settings` (speed, style, stability, similarity boost, speaker boost).
- Music body is `{model, parameters:{prompt, music_length_ms?, force_instrumental?}}`; length is
  constrained to 10,000–300,000 ms.
- Sound-effects body is `{model, parameters:{text, loop?, duration_seconds?, prompt_influence?,
  output_format?, enable_logging?}}`; `duration_seconds`, `prompt_influence` and `output_format` have
  no published bounds or enum.
- All four top-level schemas set `additionalProperties: false` (`environment_observed`).

### 7.1 `byteplus-tts-2`

| Field | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- |
| `model` | `string`; const `byteplus-tts-2`; minLength 1 | required | — | Hidden pinned value; never user-editable |
| `voice` | `string`; enum `zh_female_vv_uranus_bigtts`, `zh_male_m191_uranus_bigtts`, `zh_female_xiaohe_uranus_bigtts`, `zh_female_xiaoxue_uranus_bigtts`, `zh_female_liuchangnv_uranus_bigtts`, `zh_female_tianmeitaozi_uranus_bigtts`, `zh_female_yuanqi_uranus_bigtts`, `en_female_stokie_uranus_bigtts`, `en_male_tim_uranus_bigtts`, `en_female_jenny_uranus_bigtts`; minLength 1 | required | — | Voice dropdown from the published enum; opaque ids have no display names |
| `parameters.text` | `string`; minLength 1; Text to synthesize into speech. | required | — | Multiline text editor; required; live counter against max_prompt_length |
| `parameters.audio_params.format` | `string`; enum `mp3`, `wav`, `pcm`, `ogg_opus` | optional | "mp3" | Dropdown (mp3 / wav / pcm / ogg_opus); default mp3 |
| `parameters.audio_params.sample_rate` | `integer`; enum `8000`, `16000`, `22050`, `24000`, `32000`, `44100`, `48000` | optional | — | Dropdown of published rates |
| `parameters.audio_params.speech_rate` | `integer`; min -50; max 100 | optional | — | Slider -50..100 |
| `parameters.audio_params.loudness_rate` | `integer`; min -50; max 100 | optional | — | Slider -50..100 |

### 7.2 `elevenlabs-v3`

| Field | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- |
| `model` | `string`; const `elevenlabs-v3`; minLength 1 | required | — | Hidden pinned value; never user-editable |
| `voice` | `string`; enum `21m00Tcm4TlvDq8ikWAM`, `EXAVITQu4vr4xnSDxMaL`, `ErXwobaYiN019PkySvjV`, `pNInz6obpgDQGcFmaJgB`, `JBFqnCBsd6RMkjVDRZzb`, `nPczCjzI2devNBz1zQrb`, `pFZP5JQG7iQjIQuC4Bku`; minLength 1 | required | — | Voice dropdown from the published enum; opaque ids have no display names |
| `parameters.seed` | `integer`; min 0 | optional | — | Numeric field; minimum 0 |
| `parameters.text` | `string`; minLength 1; Text to synthesize into speech. | required | — | Multiline text editor; required; live counter against max_prompt_length |
| `parameters.language_code` | `string`; minLength 2 | optional | — | Text field, BCP-47-like code, min 2 chars |
| `parameters.voice_settings.speed` | `number`; min 0.7; max 1.2 | optional | — | Slider 0.7–1.2 |
| `parameters.voice_settings.style` | `number`; min 0; max 1 | optional | — | Slider 0.0–1.0 |
| `parameters.voice_settings.stability` | `number`; min 0; max 1 | optional | — | Slider 0.0–1.0 |
| `parameters.voice_settings.similarity_boost` | `number`; min 0; max 1 | optional | — | Slider 0.0–1.0 |
| `parameters.voice_settings.use_speaker_boost` | `boolean` | optional | — | Switch |

### 7.3 `elevenlabs-music-v2`

| Field | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- |
| `model` | `string`; const `elevenlabs-music-v2`; minLength 1 | required | — | Hidden pinned value; never user-editable |
| `parameters.prompt` | `string`; minLength 1; Text prompt describing the music to compose. | required | — | Multiline prompt editor; required; 2000-character limit |
| `parameters.music_length_ms` | `integer`; min 10000; max 300000 | optional | — | Slider 10,000–300,000 ms (10–300 s); no default |
| `parameters.force_instrumental` | `boolean` | optional | — | Switch; default unset |

### 7.4 `elevenlabs-sound-v3`

| Field | Schema constraints | Required | Default | Android control |
| --- | --- | --- | --- | --- |
| `model` | `string`; const `elevenlabs-sound-v3`; minLength 1 | required | — | Hidden pinned value; never user-editable |
| `parameters.text` | `string`; minLength 1 | required | — | Multiline text editor; required; live counter against max_prompt_length |
| `parameters.loop` | `boolean` | optional | — | Switch; default unset |
| `parameters.duration_seconds` | `number` or `null` | optional | — | Numeric field; nullable; no min/max published |
| `parameters.prompt_influence` | `number` or `null` | optional | — | Numeric field; nullable; no min/max published |
| `parameters.output_format` | `string` | optional | — | Text field or dropdown; no enum published |
| `parameters.enable_logging` | `boolean` | optional | — | Advanced switch; default unset |

Recommendation: keep audio out of the image/video Studio surface until the shared contract adds an
audio route, asset kind and budget gate. If added later, the same paid-job confirmation, polling and
synthetic-media provenance rules must apply (`[INFERENCE]`; the four entries are `environment_observed`,
but runtime behavior and account entitlement are `unavailable` / `operator_required`).

The exact audio `input_schema` objects are reproduced in Appendix A.

## 8. Text models for metadata and prompt drafting

Catalog facts (`environment_observed`): 50 text-output rows; all enabled; exactly one default
(`deepseek-v4.1-flash`). Cost labels: 10 `low`, 8 `medium`, 24 `high`, 8 `very_high`. Context lengths
range from 262,000 to 1,050,000; `max_completion_tokens` ranges from 32,000 to 128,000 (one row is
null). `metadata.context_budget` and `metadata.output_budget` are smaller planning budgets; use them
instead of the raw limits. 42 rows accept image input, 15 accept video input, 9 accept audio input.
`supported_parameters` never advertises a JSON mode or `response_format`, so **JSON reliability is not
a catalog-attested property** (`environment_observed` + `unavailable` for a structured-output flag).

Recommendations (`[INFERENCE]` where they go beyond catalog fields):

| Purpose | Model | Catalog facts | Qualitative cost | Why |
| --- | --- | --- | --- | --- |
| Metadata JSON (default) | `deepseek-v4.1-flash` | default true; text+image in; reasoning; 1,048,000 context; 328,000 context budget; 128,000 output | `low` | Cheapest advanced-tier default with large output budget; still validate JSON server-side |
| Metadata JSON fallback | `gpt-6-luna` | text+image+file; 1,050,000 context; 400,000 context budget; 128,000 output | `low` | Larger input budget and 128k output at the same cost label |
| Metadata JSON fallback | `claude-haiku-5.5` | text+image+file; 1,000,000 context; 228,000 context budget; 128,000 output | `low` | Smaller budget but long output; standard tier |
| Prompt drafting (quality) | `gpt-6.1-sol` | text+image+file; 1,050,000 context; 400,000 budget; 128,000 output | `high` | Higher capability tier for creative prose; not justified for every draft |
| Prompt drafting (quality) | `claude-sonnet-5.5` | text+image+file; 1,000,000 context; 328,000 budget; 128,000 output | `high` | Alternative advanced tier |
| Visual/video QA | `gemini-4-carbon` | text+image+file+audio+video in; 1,048,000 context; 264,000 budget; 64,000 output | `high` | Multimodal input; best_quality tier |
| Low-cost multimodal QA | `muse-ember-1.0` | text+image+file+audio+video in; 1,048,000 context; 328,000 budget; 128,000 output | `low` | Same modality coverage at the lowest cost label; quality not attested |

Design rules (`[INFERENCE]`):

- Send a strict instruction plus a JSON example, then validate the response against the exact
  platform field schema on the gateway. Retry once with the validation error appended; never pass an
  unvalidated object to the app.
- Trim and flag over-limit fields, as the shared contract already requires for `/v1/amr/draft`.
- Keep the text route configurable. The catalog proves model metadata, not that the account's chat
  endpoint is enabled for every model; a real draft call is `unavailable` in this review because no
  paid or text request was made.
- Use `deepseek-v4.1-flash` for routine metadata and prompt expansion; reserve `high`/`very_high`
  models for explicit quality actions. The cost labels are qualitative, not prices
  (`environment_observed`).

## 9. Conflict register and UI gates

These are the model-specific conflicts to encode in the schema form; each is also present in
`research/amr-fixtures/models.json` under the model's `conflicts` array. The earlier synthesis in
`OD-RECON/synthesis.md` §2.3 already flagged the GPT-2.6 quality prose/schema gap, the MAGI
and HappyWan duration defaults, the `wan-2.7` resolution default, the non-universal seed field and the
two missing native entries; this retrieval rechecks each against the current catalog and adds the
reference-count and edit-only gates observed here.

| Model | Conflict | App handling | Evidence |
| --- | --- | --- | --- |
| `gpt-image-2.6-flare`, `gpt-image-2.6-sunburst` | Official prose advertises quality `auto / low / medium / high / xhigh / max`, default medium; live schema/capabilities expose `high / low / medium`, default low | Render only schema values; never send prose-only values | `documented` prose vs `environment_observed` catalog |
| `gpt-image-2.6-flare`, `gpt-image-2.6-sunburst` | `frame_count` / `frame_duration_ms` valid only with `gif`; `transparent` forbids `jpeg` and `gif` | Conditional visibility and disabled format options | `environment_observed` (capabilities) |
| `gpt-image-2.6-flare`, `gpt-image-2.6-sunburst` | `mask_asset_id` / `markup_asset_id` exist only on edits | Show in edit mode only | `environment_observed` |
| `nano-banana-2`, `nano-banana-2-lite` | Description says 5 references; schema/capabilities allow 14 | Use schema maximum | `environment_observed` |
| `nano-banana-3` | Empty description: no price; 15 MiB reference limit; upscale edit-only | Show unknown price; enforce 15 MiB; edit-only action | `environment_observed` / `unavailable` |
| `seedream-5.0`, `seedream-5.0-pro` | Description says 5 references; schema allows 10 | Use schema maximum | `environment_observed` |
| `seedream-5.5` | Description says 1 reference; schema allows 10 | Use schema maximum | `environment_observed` |
| `seedream-5.0-flash`, `seedream-5.0-pro` | `background` is edit-only | Show in edit mode only | `environment_observed` |
| `seedream-5.5` | `background=transparent` forbids `jpeg` | Disable jpeg when transparent | `environment_observed` |
| `magi-2` | Duration default schema 5 vs capabilities 4 | No preselection; require 4 or 5 | `environment_observed` |
| `magi-2` | `generate_audio` accepts only true; false returns HTTP 400 | Disabled always-on control | `documented` + `environment_observed` |
| `happywan` | Duration default schema -1 vs capabilities 5; `-1` semantics unavailable | Require explicit 2–30; never send -1 | `environment_observed` / `unavailable` |
| `happywan` | `max_total_inputs` 5; last frame cannot stand alone | Enforce total; require first frame with last frame | `environment_observed` |
| `doubao-seedance-*` | `generate_audio` boolean with no default | Tri-state Unset/On/Off | `environment_observed` |
| `doubao-seedance-2-5-flash-261115` | 1080p absent from schema and capabilities | Do not offer 1080p | `environment_observed` |
| `wan-2.7` | Earlier malformed capabilities default `"p"`; now `720p` | Send explicit resolution | `environment_observed` |
| all native video | No `seed` field | Hide seed control; never forward it | `environment_observed` |
| all image/video | Prompt has no published `maxLength` | Show counter; no hard client limit | `environment_observed` |
| all native entries | `limits.max_file_bytes` and MIME types vary | Enforce per-model before upload | `environment_observed` |

Reference limits observed (`environment_observed`): 16 for the two GPT-2.6 models; 14 for the three
Nano Banana entries; 10 for `gpt-image-2`, the three Seedream 5.0 entries and `seedream-5.5`. The
reference picker must use the selected model's `images.maxItems`, not a global constant.

## 10. Fixture contract

File: `research/amr-fixtures/models.json`. It is sanitized data: no credential, credential-bearing
URL, local path, request id, or response header other than content type and cache policy.

Top-level shape:

| Key | Contents |
| --- | --- |
| `schemaVersion`, `fixture`, `retrievedAt` | version, name and the UTC retrieval timestamp |
| `provider` | name, public origin, and an explicit note that auth is omitted |
| `sources` | the two GET requests with status, byte count, content type and timestamps |
| `counts` | the counts in §2 |
| `pricingModel` | why prices are prose-only and which entries have none |
| `normalization` | the transformations below and the checks performed |
| `models` | 19 native entries: 10 image, 5 video, 4 audio |
| `textModels` | 50 text-output rows with modalities, context/output budgets and qualitative cost |
| `otherNativeModels` | 3 entries (`3d_generations`, `world_generations`) with kind and submit path, marked out of scope |

Per-model keys: `id`, `kind`, `displayName`, `description`, `recommendedCapabilities`, `pricing`,
`capabilities`, `limits`, `endpoints`, `defaults`, `uiHints`, `conflicts`, `catalog`.

Normalization decisions (also recorded in the file's `normalization` object):

- The duplicate top-level `input_schema` is stored once, on the primary POST endpoint. It was
  verified byte-equal to the endpoint schema for all 15 image/video entries
  (`environment_observed`; check recorded in `normalization.dedupedSchema`).
- Each image endpoint's exact-pair `output.oneOf` is collapsed to `aspect_ratio` and `resolution`
  enums plus `x-allowed-pairs`. Every collapsed list was verified equal to
  `capabilities.profiles[operation]` (`environment_observed`; 20 endpoint schemas compared).
- `defaults` contains only schema-declared defaults, keyed by dotted path. An absent key means the
  catalog publishes no default; it does not mean `false` or `0`.
- `pricing` is derived by regular expression from the description prose and marked
  `parse: "derived_regex"`. `available: false` means no amount was published. The original substring
  is retained in `raw`; the app should treat the amount as a range and the gateway as the authority.
- `uiHints.editOnlyFields`, `conditionalFields`, `imageRoles`, input maxima and
  `allowStandaloneLastFrame` are derived from `capabilities` and the schema; they are navigation
  aids, not new provider capabilities.
- `conflicts` is the per-model subset of §9.

The app should consume schemas from `/v1/amr/models` at runtime, not bundle this file as the
authority. The fixture exists so UI work and tests can proceed without the network, and so a diff in
the catalog is reviewable (`[INFERENCE]`, engineering workflow). Refresh the fixture when the
catalog's model set, schema defaults or prices change; always keep the retrieval timestamp.

## 11. Remaining gaps

- **Video generation is not live-proven.** Both authorized submissions returned HTTP 429
  `tier_limit_exceeded` before a task id existed; account entitlement is `operator_required`. No
  completed video, no duration/geometry verification, and no audio-track assertion exists
  (`empirically_tested` for the failures; `unavailable` for success).
- **Audio is catalog-only.** Schemas and prices are visible, but no request was made; runtime
  behavior, output formats and entitlement are `unavailable` / `operator_required`.
- **Prices are prose, not data.** One image entry (`nano-banana-3`), one video entry (`happywan`) and
  one audio entry (`elevenlabs-sound-v3`, credit-billed) have no per-unit amount; token-billed video
  has no per-request token formula. A gateway-side table or override is required for estimates
  (`unavailable` as a catalog computation).
- **Structured output is not advertised.** No JSON-mode field exists in `/v1/models`; the text route
  and per-model JSON adherence are `unavailable` here. Validate every draft server-side.
- **Two listed models have no native schema.** `nano-banana-3-lite` and `happywan-lite` cannot be
  used with a native request; do not synthesize their bodies (`environment_observed` /
  `unavailable`).
- **Text route unverified.** The catalog lists text models, but this review made no chat/completions
  call; the gateway must confirm the account's text endpoint and model access (`unavailable`).
- **Catalog account scoping.** A different credential can expose a different model set; do not treat
  this snapshot as globally complete (`environment_observed`).
- **Licensing and service terms.** Model use, generated-content rights and audio/music rights are
  outside the catalog and remain `operator_required`.

## Appendix A: native audio input schemas

Reproduced from the 2026-12-11 native catalog, with the credential removed. These are the exact
schemas; the fixture stores the same objects.

### `byteplus-tts-2` (audio_speech)

```json
{
  "method": "POST",
  "path": "/api/v1/media/audio/speech",
  "input_schema": {
    "type": "object",
    "properties": {
      "model": {
        "type": "string",
        "minLength": 1,
        "const": "byteplus-tts-2"
      },
      "voice": {
        "type": "string",
        "minLength": 1,
        "enum": [
          "zh_female_vv_uranus_bigtts",
          "zh_male_m191_uranus_bigtts",
          "zh_female_xiaohe_uranus_bigtts",
          "zh_female_xiaoxue_uranus_bigtts",
          "zh_female_liuchangnv_uranus_bigtts",
          "zh_female_tianmeitaozi_uranus_bigtts",
          "zh_female_yuanqi_uranus_bigtts",
          "en_female_stokie_uranus_bigtts",
          "en_male_tim_uranus_bigtts",
          "en_female_jenny_uranus_bigtts"
        ]
      },
      "parameters": {
        "type": "object",
        "additionalProperties": true,
        "required": [
          "text"
        ],
        "properties": {
          "text": {
            "type": "string",
            "minLength": 1,
            "description": "Text to synthesize into speech."
          },
          "audio_params": {
            "type": "object",
            "properties": {
              "format": {
                "type": "string",
                "enum": [
                  "mp3",
                  "wav",
                  "pcm",
                  "ogg_opus"
                ],
                "default": "mp3"
              },
              "sample_rate": {
                "type": "integer",
                "enum": [
                  8000,
                  16000,
                  22050,
                  24000,
                  32000,
                  44100,
                  48000
                ]
              },
              "speech_rate": {
                "type": "integer",
                "minimum": -50,
                "maximum": 100
              },
              "loudness_rate": {
                "type": "integer",
                "minimum": -50,
                "maximum": 100
              }
            },
            "additionalProperties": true
          }
        }
      }
    },
    "required": [
      "model",
      "voice",
      "parameters"
    ],
    "additionalProperties": false
  }
}
```

### `elevenlabs-v3` (audio_speech)

```json
{
  "method": "POST",
  "path": "/api/v1/media/audio/speech",
  "input_schema": {
    "type": "object",
    "properties": {
      "model": {
        "type": "string",
        "minLength": 1,
        "const": "elevenlabs-v3"
      },
      "voice": {
        "type": "string",
        "minLength": 1,
        "enum": [
          "21m00Tcm4TlvDq8ikWAM",
          "EXAVITQu4vr4xnSDxMaL",
          "ErXwobaYiN019PkySvjV",
          "pNInz6obpgDQGcFmaJgB",
          "JBFqnCBsd6RMkjVDRZzb",
          "nPczCjzI2devNBz1zQrb",
          "pFZP5JQG7iQjIQuC4Bku"
        ]
      },
      "parameters": {
        "type": "object",
        "additionalProperties": true,
        "required": [
          "text"
        ],
        "properties": {
          "seed": {
            "type": "integer",
            "minimum": 0
          },
          "text": {
            "type": "string",
            "minLength": 1,
            "description": "Text to synthesize into speech."
          },
          "language_code": {
            "type": "string",
            "minLength": 2
          },
          "voice_settings": {
            "type": "object",
            "properties": {
              "speed": {
                "type": "number",
                "maximum": 1.2,
                "minimum": 0.7
              },
              "style": {
                "type": "number",
                "maximum": 1,
                "minimum": 0
              },
              "stability": {
                "type": "number",
                "maximum": 1,
                "minimum": 0
              },
              "similarity_boost": {
                "type": "number",
                "maximum": 1,
                "minimum": 0
              },
              "use_speaker_boost": {
                "type": "boolean"
              }
            },
            "additionalProperties": true
          }
        }
      }
    },
    "required": [
      "model",
      "voice",
      "parameters"
    ],
    "additionalProperties": false
  }
}
```

### `elevenlabs-music-v2` (audio_music)

```json
{
  "method": "POST",
  "path": "/api/v1/media/audio/music",
  "input_schema": {
    "type": "object",
    "properties": {
      "model": {
        "type": "string",
        "minLength": 1,
        "const": "elevenlabs-music-v2"
      },
      "parameters": {
        "type": "object",
        "additionalProperties": true,
        "required": [
          "prompt"
        ],
        "properties": {
          "prompt": {
            "type": "string",
            "minLength": 1,
            "description": "Text prompt describing the music to compose."
          },
          "music_length_ms": {
            "type": "integer",
            "maximum": 300000,
            "minimum": 10000
          },
          "force_instrumental": {
            "type": "boolean"
          }
        }
      }
    },
    "required": [
      "model",
      "parameters"
    ],
    "additionalProperties": false
  }
}
```

### `elevenlabs-sound-v3` (audio_sound_effects)

```json
{
  "method": "POST",
  "path": "/api/v1/media/audio/sound-effects",
  "input_schema": {
    "type": "object",
    "properties": {
      "model": {
        "type": "string",
        "minLength": 1,
        "const": "elevenlabs-sound-v3"
      },
      "parameters": {
        "type": "object",
        "properties": {
          "text": {
            "type": "string",
            "minLength": 1
          },
          "loop": {
            "type": "boolean"
          },
          "duration_seconds": {
            "type": [
              "number",
              "null"
            ]
          },
          "prompt_influence": {
            "type": [
              "number",
              "null"
            ]
          },
          "output_format": {
            "type": "string"
          },
          "enable_logging": {
            "type": "boolean"
          }
        },
        "required": [
          "text"
        ]
      }
    },
    "required": [
      "model",
      "parameters"
    ],
    "additionalProperties": false
  }
}
```
