# Pipeline API mapping: gateway routes to `trndsttr_media`

Research for the host-side gateway described in `CONTRACT.md`. It answers one question per route:
which Python function in the `trndsttr_media` package (repository `trndsttr-media`, distribution
`trndsttr-media` 0.1.0) implements it, what it accepts, what it returns, how it fails, and what it
writes or runs.

`OD-RECON` refers to the Open Design reconnaissance notes kept in the `trndsttr-media` repository; that folder is not part of this repository.

- Source read: 2026-12-11. Code is authoritative; `docs/` and `research/` only support it.
- No paid generation call was made for this mapping. No source file was modified.
- Paths below are repository-relative to the `trndsttr-media` repository unless prefixed. No credential values,
  signed URLs, host account names, or absolute home paths are reproduced.

## Evidence labels

The five labels are the repository's own vocabulary (`trndsttr-media/docs/POSTURE.md:12-20`). `documented (code)`
means the claim is read directly from the cited source lines; that is the strongest evidence here.

| Label | Meaning in this document |
| --- | --- |
| `documented (code)` | Read from the cited repository source line range. |
| `documented (upstream)` | Official platform/provider documentation, as recorded in the repository. |
| `documented (trndsttr-media docs)` | Stated by `README.md`, `docs/*.md`, `OD-RECON/*.md`. |
| `environment_observed` | Recorded observation of a local file, command, or read-only request. |
| `empirically_tested` | A recorded test or authorized live probe backed it. Not rerun for this mapping. |
| `unavailable` | No implementation or documented capability was found. |
| `operator_required` | Account, entitlement, rights, or a human publishing step is required. |

Claims marked `[INFERENCE]` are reasoning from the code, not executed here.

## 1. Route matrix

| Gateway route | Exact entry point | Mode | Local writes | Contract fit |
| --- | --- | --- | --- | --- |
| `GET /v1/platforms` | `platforms.list_platforms()` + `platforms.load_platform()`; disclosure from `platforms` profile, text from private `clients.common._disclosure_step()` | sync, read-only | none | Partial: no `name`, no `transports`, no public `operatorStep` builder |
| `GET /v1/amr/models` | `clients.amr.AMRClient.list_models()`; native rows only through private `_capabilities()`; no loader for `catalog/generation.json` | sync, HTTP | none | Partial: no text kind, no native DTO, no roles/notes/enabled, no 10-min cache |
| `POST /v1/amr/images` | `generate.generate_image()` → `clients.amr.AMRClient.generate_image()` | blocking, HTTP + ffprobe/ffmpeg | asset + `<asset>.generation.json` | Good for model/prompt/platform/refs/seed; `params` and cost estimate unsupported |
| `POST /v1/amr/videos` | `generate.generate_video()` → `clients.amr.AMRClient.generate_video()` | blocking, HTTP + ffprobe | asset + `<asset>.generation.json` | Good for duration/platform/refs/seed; `params` unsupported; cancel impossible |
| `POST /v1/amr/draft` | none | — | — | Missing entirely |
| `GET /v1/compose/templates` | `compose.available_templates()`; params via `compose.load_template()` | sync, read-only | none | Partial: ids only, no `name`/`description` |
| `POST /v1/compose/cover` | `compose.compose_cover()` | blocking, Chromium + ffprobe/ffmpeg | asset + `<asset>.generation.json` | Good |
| `POST /v1/media/probe` | `media.probe()` | blocking, ffprobe | none | Good |
| `POST /v1/media/plan` | `media.probe()` + `media.plan_media()` | blocking, ffprobe | none | Good |
| `POST /v1/media/render` | `media.render()` | blocking, ffprobe + ffmpeg | output, optional poster, `<output>.manifest.json` | Partial: returns `(exit_code, report)`, no synthetic lineage |
| `POST /v1/media/verify` | `media.probe()` + `media.verify_probe()` | blocking, ffprobe | none | Partial: gateway must build the envelope |
| `POST /v1/media/loudness` | `media.loudness()` | blocking, ffprobe + ffmpeg | none | Good |
| `POST /v1/media/metadata` | `media.build_metadata()` (caller writes the file) | blocking, ffprobe | caller writes the document | Partial: caller writes; `generated` takes manifest objects, not asset ids |
| `POST /v1/media/upload` | `upload.execute_upload(args, deps)` | blocking, network/subprocess/device | none local; device file for Android | Partial: `argparse.Namespace` input, no typed request |

Detailed citations follow in §3.

## 2. Package and calling conventions

### 2.1 Import surface

- `src/trndsttr_media/__init__.py:1-3` defines only `__version__ = "0.1.0"`; importing the package
  performs no network or filesystem work. `documented (code)`
- `src/trndsttr_media/cli.py:15-20` imports `upload` optionally, so a missing uploader does not break
  probe/plan/render/compose/generate. The gateway calls the library modules directly, not `cli.main`.
  `documented (code)`
- The package declares no runtime dependencies (`pyproject.toml` `dependencies = []`); only the standard
  library and external binaries (ffmpeg, ffprobe, Chromium, adb, agent-browser) are used.
  `documented (code)`

### 2.2 Paths, not assets

Every media, compose, and generation function takes local filesystem paths (`pathlib.Path` or `str`).
No function accepts an asset id, bytes, or URL for input. The gateway owns the asset store and must
materialize a file before calling these functions. `documented (code)` (`media.py:199`, `media.py:536`,
`compose.py:299`, `generate.py:195`, `generate.py:214`)

The one exception is the AMR client, which internally uploads local reference images and receives
provider asset ids; those ids never leave the client (`clients/amr.py:225-247`). `documented (code)`

### 2.3 Blocking semantics

All library entry points are synchronous and blocking. There are no `async def` functions and no
cancellation hooks. AMR generation blocks in a poll loop for up to `poll_timeout` seconds
(`clients/amr.py:249-263`), Chromium composition blocks in a subprocess (`compose.py:385`), and
render/loudness block in ffmpeg (`media.py:579`, `media.py:701`). A gateway Job must therefore run
these calls in a worker and keep the HTTP request short. `documented (code)`

## 3. Route-by-route mapping

### 3.1 `GET /v1/platforms`

Contract shape: `[{id, name, profile:{…platforms/<id>.json…}, disclosure:{field|null, operatorStep|null},
transports:[…]}]`.

Entry points:

| Step | Function | Source |
| --- | --- | --- |
| List ids | `platforms.list_platforms(directory: Path \| None = None) -> list[str]` | `src/trndsttr_media/platforms.py:32-36` |
| Resolve directory | `platforms.platforms_dir() -> Path` | `platforms.py:25-29` |
| Load and validate | `platforms.load_platform(platform_id: str, directory: Path \| None = None) -> dict` | `platforms.py:168-179` |
| Profile schema | `platforms.validate_platform(data, platform_id)` | `platforms.py:127-165` |
| Disclosure schema | `platforms._validate_generation(gen)` | `platforms.py:71-124` |

Behaviour:

- `list_platforms` scans `platforms_dir()` for `*.json` whose stem matches
  `^[a-z0-9][a-z0-9_-]*$`, sorted; returns `[]` when the directory is missing. The current directory
  contains `youtube.json`, `vimeo.json`, `tiktok.json`, `x.json`, `pornhub.json`.
  `documented (code)`; file list `environment_observed`
- `platforms_dir()` honours `TRNDSTTR_MEDIA_PLATFORMS`; otherwise it points two directory levels
  above the module at the repository's `platforms/` directory, i.e. `platforms/` in that repository.
  `documented (code)`
- `load_platform` raises `PlatformError` (`ValueError`) for an unknown id, invalid JSON, or a schema
  violation. The unknown-id message lists the available ids. `documented (code)`
- Validation normalizes `accepted_containers`, `video_codecs`, and `audio_codecs` to lower-case lists;
  an empty list means "undocumented, skip checks". `max_bytes`/`max_duration_seconds` may be `null`;
  metadata limits may be `null`. `profiles` must be non-empty and use only `landscape`,
  `portrait`, `square`; dimensions must be positive even integers; `default_frame` must exist.
  `documented (code)` (`platforms.py:127-165`)
- If a `generation` block exists, `_validate_generation` requires `generation.disclosure`
  (`surface ∈ {api, web, none}`, `field` non-empty unless surface is `none`, `value` non-null unless
  surface is `none`, `evidence` one of the five labels, non-empty `notes`, `source` starting
  `https://`) and `generation.targets` (`cover` required, may be `null`; `clip` required with positive
  even dimensions, `aspect` `W:H` matching the pixel ratio, `max_seconds` number|null, `evidence`).
  All five current profiles have a `generation` block. `documented (code)`; profile presence
  `environment_observed`

Disclosure DTO:

- The library exposes the raw profile object at `profile["generation"]["disclosure"]` with keys
  `field`, `value`, `surface`, `evidence`, `notes`, `source` (`platforms.py:71-95`;
  `platforms/youtube.json` `generation.disclosure`). `documented (code)`
- The human-readable operator step is produced by `clients.common._disclosure_step(platform, surface,
  field, value) -> str` (`clients/common.py:172-194`). It is **private** (leading underscore) and
  covers YouTube Studio "AI use", Vimeo Content checkbox, TikTok app toggle, X post text, and the
  Pornhub form. `documented (code)`
- `clients.common.build_disclosure(metadata, platform, acknowledged)` (`common.py:197-260`) is a
  different operation: it validates a metadata document's `synthetic_media` section against the
  profile and returns an evidence object. It is not a profile-to-DTO converter and requires a metadata
  dict. `documented (code)`
- For `surface: "none"`, the profile requires `field` and `value` to be null (`platforms.py:80-89`).
  The current five profiles use `surface` `api` or `web`, so `field` is non-null for all five.
  `documented (code)`; `environment_observed` for the five files

Transports:

- There is no `transports` function or constant. The nearest data is:
  `clients.common.PLATFORMS` (`common.py:34`), `ENTRY_URLS` (`common.py:38-44`), `ALLOWED_HOSTS`
  (`common.py:47-53`), `upload.API_UNAVAILABLE` (`upload.py:49-72`), and the Android package constant
  `clients.android.YOUTUBE_PACKAGE` (`clients/android.py:34`). `documented (code)`
- `ENTRY_URLS` gives `youtube → https://studio.youtube.com/`, `vimeo → https://vimeo.com/upload`,
  `tiktok → https://www.tiktok.com/tiktokstudio/upload`, `x → https://x.com/compose/post`,
  `pornhub → None` (operator must pass an explicit entry URL). `documented (code)`
- `API_UNAVAILABLE` states that only Vimeo's native API is implemented; YouTube, TikTok, X, and
  Pornhub return `unavailable` with upstream documentation links (`upload.py:217-222`,
  `upload.py:49-72`). `documented (code)`

Missing for this route: a display `name` (profiles contain `id`, `notes`, `sources`, `api`, not a
name), a `transports` array, and a public `operatorStep` builder. See M8.

### 3.2 `GET /v1/amr/models?kind=image|video|text`

Contract shape: `{items:[{id, kind, enabled, inputModalities, outputModalities, role, notes,
native:{endpoints, inputSchema, capabilities, limits}|null}]}`, merged from both AMR catalogs plus
`catalog/generation.json` roles, cached 10 minutes.

Entry point that exists:

```python
# clients/amr.py:178-202
def list_models(self, kind: str | None = None) -> list[dict[str, Any]]
```

- `AMRClient()` construction requires `AMR_API_KEY`; missing key raises `AMRError("auth_failed",
  "AMR_API_KEY is not set")` (`amr.py:104-108`). `documented (code)`
- The base URL is `AMR_BASE_URL` or `https://amr-link.open-design.ai/v1`, trailing slash removed
  (`amr.py:28`, `amr.py:109-113`). `documented (code)`
- The call is `GET {base_url}/models`, step `"model listing"`; the JSON root must be an object with a
  list at `data` (`amr.py:182-184`). `documented (code)`
- Rows with `enabled is False` are dropped; `id` must be a string matching
  `[a-zA-Z0-9][a-zA-Z0-9._/-]*`; `architecture` must be an object; `input_modalities` and
  `output_modalities` are filtered to `{text,image,video,audio}` and default to `[]`.
  `documented (code)` (`amr.py:186-201`)
- `kind` must be `None`, `"image"`, or `"video"`; anything else raises
  `AMRError("invalid_arguments", "expected image or video")`. With `kind=None` the filter keeps rows
  whose output modalities contain image **or** video. `documented (code)` (`amr.py:180-185`,
  `amr.py:200-201`)
- The returned entries are exactly `{"id", "input_modalities", "output_modalities"}`. There is no
  `kind`, `enabled`, `role`, `notes`, or `native` field. `documented (code)` (`amr.py:195-201`)
- Text-output models are never returned: they are filtered out by the image/video predicate and the
  `kind` validation rejects `"text"`. `documented (code)`

Native catalog:

- The only native-catalog request in the package is `_capabilities(model, kind, count)`
  (`amr.py:204-217`), called before every image/video submission. It performs
  `GET {native}/models?expand=schema`, matches `row["model"]` and `row["kind"]`, stops on
  `enabled:false`, checks `capabilities.max_input_images` and, for image edits, `capabilities.edits`,
  and returns `row.get("capabilities")`. It is private and returns only the `capabilities` object — not
  `endpoints`, `input_schema`, or `limits`. It performs a fresh HTTP GET per call; there is no cache.
  `documented (code)`
- `{native}` is `base_url.removesuffix("/v1") + "/api/v1/media"` (`amr.py:114`). For the default base
  this is `https://amr-link.open-design.ai/api/v1/media`. The route placement is documented by the
  repository's recorded probes: `/v1/models` is the broad list, `/api/v1/media/models?expand=schema`
  is the native catalog, and `/v1/media/models` returned 404. `documented (trndsttr-media docs)`;
  `environment_observed` (recorded, not rerun)
- Recorded counts: 67 models on `/v1/models`, 17 with image/video output; 22 native catalog entries,
  10 image and 5 video generation entries (`docs/GENERATION.md:18-19`;
  `OD-RECON/synthesis.md:20-25`). `environment_observed` (recorded)

`catalog/generation.json`:

- 17 model entries under `models` (`environment_observed` file content). Per-model keys include `id`,
  `family`, `modalities{in,out}`, `endpoint{submit,poll,download}`, `async`, `params`, `default_output`,
  `output_profiles`, `max_size`, `max_input_images`, `max_reference_bytes`, `pipeline_roles`,
  `evidence`, `source`; video entries add `max_duration_seconds`. `documented (code)` (file read);
  `environment_observed`
- There is **no** Python loader for this file anywhere under `src/` (`grep` for `catalog/` and
  `generation.json` finds only documentation strings). `documented (code)` (absence)
- The field is `pipeline_roles` (an array such as `["cover","thumbnail","source_still"]` or
  `["clip","b-roll","source"]`), not a singular `role`; there is no `notes`, `enabled`, pricing, or
  `input_schema` field in this file. `environment_observed`

Consequences for the route:

- Image/video rows can be listed with `list_models`, but `kind` must be derived from
  `output_modalities`, `enabled` must default to `true` (rows disabled upstream are already dropped),
  `role` can only be a catalog `pipeline_roles` array, and `notes` has no source.
- `native` cannot be assembled from a public function. Calling `_capabilities` per model yields only
  `capabilities` and costs one HTTP request per model. A correct `native` object needs a new public
  catalog method in the package, or gateway-side fetching of the documented native URL (which
  duplicates package logic). Do not present `_capabilities` as a catalog listing. See M1-M3.
- `kind=text` is impossible through the package. See M1.
- The 10-minute cache is not in the package; `_capabilities` refetches on every submit. The gateway
  must cache any catalog data it obtains. See M2.

### 3.3 `POST /v1/amr/images`

Contract body: `{model, prompt, platform?, refAssetIds?, seed?, params?, confirm}`; paid Job
`amr.image`; `confirm` gate and daily budget are gateway-side.

Entry point:

```python
# generate.py:195-211
def generate_image(platform: dict | None, role: str, prompt: str, model: str, out: Path,
                   *, references=(), seed=None, client=None) -> dict
```

Argument mapping:

| Contract field | Library argument | Notes |
| --- | --- | --- |
| `model` | `model` | Non-empty string enforced by `_text` (`generate.py:32-35`, `generate.py:121`). |
| `prompt` | `prompt` | Non-empty string; prompt is a public provenance field. |
| `platform?` | `platform` | A loaded, validated platform dict, or `None`. If provided, `generation.targets.cover` must exist (`generate.py:201-203`). |
| `refAssetIds?` | `references` | Iterable of **local paths**, not asset ids. Each must be a non-empty PNG/JPEG/WebP image (`generate.py:79-97`). |
| `seed?` | `seed` | Must be `int` and not `bool` (`generate.py:122-123`); forwarded without schema validation. |
| `params?` | — | No parameter exists. See M4. |
| `confirm` | — | Gateway-only; the library has no confirmation or budget gate. |
| output path | `out` | Must end in `.png`, `.jpg`, or `.jpeg` (`generate.py:204-206`); role must be `"cover"` (`generate.py:198-199`). |

What the wrapper does (`generate.py:119-192`):

1. Validates prompt/model, seed type, and that no input contains `AMR_API_KEY` (`generate.py:120-127`).
2. Refuses an existing output or `<out>.generation.json` (`generate.py:128-130`, `38-40`).
3. Validates references and records `{name, sha256}` for each (`generate.py:131`, `79-97`).
4. Derives `target_width`/`target_height` from the cover target, or `None` without a platform
   (`generate.py:132-133`).
5. Creates a default `AMRClient()` if `client` is not injected (`generate.py:135`), then calls
   `AMRClient.generate_image(model, prompt, raw, width=..., height=..., references=..., seed=...)`
   (`generate.py:140-142`). The raw provider bytes go to a sibling temp file.
6. Enters `trace_task(task_id)` so a failure after provider acceptance names the task
   (`generate.py:142`; `clients/amr.py:44-57`).
7. For images: if a platform target gives exact dimensions, or the provider codec differs from the
   requested suffix, normalizes with ffmpeg to the exact target using a cover scale+crop and strips
   metadata (`generate.py:143-156`, `105-116`). Checks codec, dimensions, and target `max_bytes`
   (`generate.py:153-159`).
8. Builds the manifest, commits the asset with `os.link(asset, out)`, and writes the sidecar
   atomically (`generate.py:168-192`). On sidecar failure it unlinks the output (`generate.py:189-191`).

Native client method (`clients/amr.py:265-297`):

- Preflight `_capabilities(model, "image", len(references))`; operation is `images/edits` when
  references exist, else `images/generations` (`amr.py:267-268`).
- Body: `model`, `prompt`; `output:{aspect_ratio,resolution}` only when both width and height are given
  and the reduced aspect exactly matches a published profile, in which case the smallest resolution is
  chosen (`amr.py:270-276`); `seed` if given; `images` = uploaded committed asset ids when references
  exist (`amr.py:277-280`).
- Submits, optionally polls if `task_id` is present, then takes `assets[0]` (task path) or `data[0]`
  (synchronous path). It prefers `b64_json`; otherwise downloads the signed URL without AMR
  authorization (`amr.py:281-296`).
- Returns the provider `task_id` (`str`) or `None`. `documented (code)`

Side files: `<out>` and `<out>.generation.json`; temporary `.raw`/normalized files beside the output
are removed on every path (`generate.py:136-138`, `148-151`). It never overwrites. `documented (code)`

Errors: `AMRError` for provider/capability failures (codes in §5), `MediaError` for local validation and
ffmpeg/probe failures. After provider acceptance, `trace_task` converts local `MediaError`/`OSError`
into `AMRError("asset_error", ...)` and appends `provider_task_id` to AMR errors; other exception
types are not converted. `documented (code)` (`clients/amr.py:44-57`)

Blocking: a synchronous image submission can return without polling; an asynchronous one polls with a
2 s initial interval, doubling to 10 s, within a 720 s deadline (`amr.py:249-263`). No cancel. See M6.

### 3.4 `POST /v1/amr/videos`

Contract body: `{model, prompt, platform?, durationSec, refAssetIds?, params?, confirm}`; paid Job
`amr.video`; same gates.

Entry point:

```python
# generate.py:214-224
def generate_video(platform: dict | None, prompt: str, model: str, out: Path,
                   *, duration_seconds: float, references=(), seed=None, client=None) -> dict
```

Argument mapping:

- `duration_seconds` must be a finite positive number (`generate.py:217-221`). The native client then
  requires `float(duration).is_integer()` and `> 0`; a fractional duration raises
  `AMRError("invalid_arguments", "duration must be a positive whole number of seconds")`
  (`clients/amr.py:301-302`). The contract's `durationSec` should therefore be an integer.
- `platform` is optional; when present, the wrapper takes `generation.targets.clip` and passes
  `aspect=target.get("aspect")` to the client (`generate.py:222-224`). If the clip target is absent,
  `aspect` is `None`. `documented (code)`
- `references` are local paths, validated like image references. One reference becomes role
  `first_frame`; several become role `reference` (`clients/amr.py:313-315`).
- `seed` is forwarded if given, although the recorded native video schemas do not publish `seed`
  (`docs/GENERATION.md:162-163`). `documented (trndsttr-media docs)`; forwarding `documented (code)`
- `params?` has no destination. The client chooses the smallest published resolution and does not
  expose `generate_audio`, `ratio` overrides, or other schema fields (`amr.py:303-318`). See M4.

Native client method (`clients/amr.py:299-324`):

- Validates the whole-second duration and `_capabilities(model, "video", len(references))`.
- If `capabilities.durations.values` exists and the duration is not in it, raises
  `AMRError("invalid_arguments", ...)` (`amr.py:303-306`).
- Body: `model`, `prompt`, `duration`; `resolution` = minimum of published resolutions; `seed`;
  `images` with `{asset_id, role}` when references exist; otherwise `ratio` = platform aspect
  (`amr.py:307-317`).
- Submits to `{native}/videos/tasks`, requires a `task_id`, polls, then downloads
  `{native}/videos/tasks/{task_id}/content` with AMR authorization and at most one redirect to storage
  (`amr.py:318-324`; `_open` at `amr.py:126-151`).
- Returns the `task_id` string. `documented (code)`

Wrapper behaviour: the raw provider clip is kept; no normalization or delivery-geometry transform is
applied (`generate.py:161-167`, `214-224`). The wrapper probes width/height/duration, builds the
manifest with role `"clip"` and `synthetic: true`, commits the asset, and writes the sidecar
(`generate.py:166-192`). Output suffix is not validated for video. `documented (code)`

Side files: `<out>` and `<out>.generation.json`; temp raw file removed. `documented (code)`

Errors: as for images. A provider entitlement rejection such as `tier_limit_exceeded` maps to
`quota_exceeded` (`amr.py:65-80`; `docs/GENERATION.md:31`). The recorded live video submits were
rejected before a task existed and are `operator_required` for this workspace
(`docs/GENERATION.md:160-161`). `documented (trndsttr-media docs)`; `empirically_tested` + `operator_required`
(recorded, not rerun)

Platform duration note: `generate_video` does not enforce `platform.generation.targets.clip.max_seconds`;
only AMR model durations are checked. A later `media.plan_media` enforces
`platform.max_duration_seconds`, which is a different field and can be absent or larger
(`generate.py:214-224`; `media.py:319-324`). See M15.

### 3.5 `POST /v1/amr/draft`

Contract body: `{task:"metadata"|"prompt", platform?, model?, context:{title?, notes?, assetId?}}`;
synchronous text model; `{model, text, fields?:{title, description, tags}}` with fields validated
against platform limits and over-limit fields trimmed and flagged.

Status: `unavailable`. There is no text-generation function, no chat-completions client, and no prompt
template in `src/trndsttr_media/`. A source-wide search for `chat/completions`, `responses`, and
`draft` finds nothing under `src/`. `documented (code)` (absence)

What does exist:

- `AMRClient.list_models` lists only image/video-output models and rejects `kind="text"`
  (`clients/amr.py:178-202`). `documented (code)`
- `catalog/generation.json` has an `understanding_model_roles` block naming observed text-output
  families (`gemini-4-*`, `gemini-3.x-flash`, `kimi-k3*`, `mimo-v2.6-*`, `qwen4-max`,
  `glm-5.3-flash*`, `muse-ember-1.0`) and states they are for optional research, metadata drafting,
  caption QA, and visual/video QA; per-model video-input support must be checked from
  `architecture.input_modalities`. `environment_observed` (catalog file); `documented (trndsttr-media docs)`
  (`docs/GENERATION.md:52`)
- `media.build_metadata` can validate title/description/tags/chapters against a platform profile, but
  it does not call a model and it raises on over-limit fields instead of trimming (`media.py:859-908`).
  `documented (code)`
- `platforms.load_platform` supplies the limits the draft route would validate against
  (`platforms.py:168-179`). `documented (code)`

To implement this route, the package needs a new text client (for example an OpenAI-compatible
`/v1/chat/completions` call against `AMR_BASE_URL`) plus a response parser. That client does not exist;
the gateway must not pretend `generate_image`/`generate_video` can draft text. See M3 and M5.

### 3.6 `GET /v1/compose/templates`

Contract shape: `[{id, name, description}]`.

Entry points:

- `compose.available_templates() -> list[str]` (`compose.py:62-67`): scans the `templates/covers`
  directory beside the module (`compose.py:40`) for `*.html` and returns sorted stems; `[]` if the
  directory is missing. `documented (code)`
- `compose.load_template(spec: str) -> tuple[str, str, dict]` (`compose.py:116-120`): resolves a bundled
  name or an `.html` path, reads the file, parses `<meta name="media-compose" content='…'>`, and returns
  `(stem, template_text, params)`. `documented (code)`
- `compose.DEFAULT_TEMPLATE = "title-band"` (`compose.py:41`). `documented (code)`

Template metadata (`compose.py:85-114`): the `media-compose` JSON must contain positive numeric
`title_width`, `title_size`, `min_title_size`, `subtitle_size` and a positive integer `max_lines`.
Current values: `title-band` `{title_width:0.86, title_size:0.11, min_title_size:0.05, max_lines:3,
subtitle_size:0.045}`; `lower-third` `{0.80, 0.085, 0.045, 3, 0.04}`. `environment_observed`

There is no `name` or `description` field. The gateway must supply a static display-name/description
table (or use the stem as both). See M7.

Errors: `MediaError` for an unknown name (message lists available templates), a path that is not an
`.html` file, unreadable/non-UTF-8 content, missing/invalid meta, or invalid numeric params
(`compose.py:69-114`). `documented (code)`

Side effects: reads only. `documented (code)`

### 3.7 `POST /v1/compose/cover`

Contract body: `{backgroundAssetId, title, subtitle?, template?, platform}`; Job `compose.cover` → image
asset with provenance pointing at the background.

Entry point:

```python
# compose.py:299-444
def compose_cover(platform: dict, background: Path, title: str, out: Path, *,
                  subtitle=None, template=DEFAULT_TEMPLATE, chromium=None) -> dict
```

Preconditions and validation:

- `platform.generation.targets.cover` must exist, else `MediaError("platform has no generation target
  for role 'cover'")` (`compose.py:301-303`). `documented (code)`
- Output must end in `.png`, `.jpg`, or `.jpeg`; the target's `formats` (if non-empty) must accept the
  normalized format (`jpg`/`jpeg` aliased) (`compose.py:304-311`; `generate.py:20-21`, `100-102`).
  `documented (code)`
- Refuses an existing output or `<out>.generation.json` (`compose.py:312-314`, `37-40`). There is no
  overwrite option. `documented (code)`
- Title must be a non-empty string; subtitle must be a string or `None`; blank subtitle becomes `None`;
  inputs containing `AMR_API_KEY` are refused (`compose.py:315-325`). `documented (code)`
- Background must be an existing image readable as PNG/JPEG/WebP; it is probed with an ffprobe
  protocol/format whitelist (`compose.py:326-327`, `generate.py:49-64`). Its SHA-256 is recorded.
  `documented (code)`
- If `<background>.generation.json` exists, it must be valid JSON with `schema_version:1`, a boolean
  `synthetic`, and `output.name`; its `output.sha256` must equal the background SHA-256. `synthetic` is
  inherited; `provider`/`model` are recorded. A mismatch or invalid manifest raises `MediaError`.
  `compose.py:328-341`; `media.py:758-768`. `documented (code)`
- Template resolution uses `_read_template` / `_template_params`; a bundled name must match
  `[a-z0-9-]+` and exist, otherwise the error lists available names (`compose.py:69-114`).
  `documented (code)`

Rendering:

- Chromium is found from `--chromium`/`chromium`/`google-chrome-stable`/`chromium-browser`
  (`compose.py:42`, `266-281`); absence raises `ChromiumNotFound` (a `MediaError` subclass,
  `exit_code=1`, defined at `compose.py:55-59`). `documented (code)`
- The background is embedded as a base64 data URI with MIME `png`, `jpeg`, or `webp`
  (`compose.py:342-344`; `_MIME` at `compose.py:47`). `documented (code)`
- The page is rendered with `--headless=new`, `--force-device-scale-factor=1`,
  `--window-size={width},{height}`, a per-run `--user-data-dir`, `--host-resolver-rules=MAP * ~NOTFOUND`,
  `--proxy-server=127.0.0.1:9`, `--virtual-time-budget=5000`, `--screenshot` (`compose.py:380-391`).
  The subprocess timeout is 120 s; a timeout, nonzero exit, empty screenshot, or screenshot dimensions
  different from the target raises `MediaError` (exit 1) (`compose.py:392-405`). `documented (code)`
- The screenshot is normalized with ffmpeg to the exact target using a cover scale+crop, metadata
  stripped, `-frames:v 1 -update 1 -f image2`, codec `png` or `mjpeg` (`compose.py:406-418`;
  `generate.py:105-116`). Dimensions, codec, and target `max_bytes` are checked (`compose.py:407-421`).
  `documented (code)`
- `media.generated_cover(platform, [manifest])` checks cover-slot dimensions, format, and bytes before
  commit (`compose.py:422-431`; `media.py:807-857`). A failure raises `MediaError` (exit 1).
  `documented (code)`
- Commit uses `os.link(stage, out)` (hard link, no overwrite) and then `write_json_atomic` for the
  sidecar; if the sidecar write fails, the output is unlinked (`compose.py:432-443`). `documented (code)`

Manifest returned (`compose.py:421-439`): `schema_version:1`, `kind:"image"`, `role:"cover"`,
`platform`, `provider:"local-compose"`, `model` = template stem, `request` with null prompt/negative
prompt, width/height, null duration/seed, `title`, `subtitle`, and two references (background with
`role:"background"`, `synthetic`, provider/model; template with `role:"template"`), `provider_task_id:
null`, `output` with name/sha256/bytes/width/height/null duration and three `postprocess` strings,
`synthetic` inherited, UTC `started_at`/`finished_at`, `evidence:"empirically_tested"`.
`documented (code)`

Side effects:

- A temporary directory `.<out.name>.compose-*` under the output directory contains `page.html`,
  `screenshot.png`, and `profile/`; it is removed via `ExitStack` (`compose.py:365-372`).
- A staged image temp file is removed; the final output and sidecar remain. `documented (code)`
- Subprocesses: ffprobe for the background and stage, Chromium, ffmpeg; `chromium --version` for the
  version string (`compose.py:283-292`). No network access is intended: hostnames are mapped to
  NOTFOUND and the proxy is a dead loopback port. `documented (code)`

Errors: `MediaError` exit 2 for invalid arguments/overwrite/template/title/background profile issues;
exit 1 for missing Chromium, Chromium failure, ffmpeg failure, size/codec/cover-check failures.

### 3.8 `POST /v1/media/probe`

Entry point:

```python
# media.py:199-213
def probe(path: Path | str, ffprobe: str = "ffprobe", runner: Runner = run_argv) -> dict[str, Any]
```

- Requires an existing regular file; otherwise `MediaError("input not found: ...")` with the default
  `exit_code=2` (`media.py:200-202`, `59-67`). `documented (code)`
- Runs `ffprobe -v error -show_streams -show_format -of json <path>` through `run_argv`, which forces
  `shell=False` and raises `MediaError(exit_code=1)` if the executable is missing (`media.py:203-205`,
  `70-81`). `documented (code)`
- A nonzero exit raises `MediaError(exit_code=1)` with ffprobe's stderr (or `exit N`); invalid JSON also
  raises `MediaError(exit_code=1)` (`media.py:205-212`). `documented (code)`
- `sanitize_probe` keeps only a fixed stream field list, coerces `sample_rate`/`bit_rate`/`size` to
  ints and `duration` to float, adds `attached_pic` and `rotation` when present, keeps only
  `format_name`, `duration`, `size`, `bit_rate`, and always adds a derived `format.container`
  (`media.py:167-196`, `_container_from_probe` at `148-165`). `documented (code)`

Returns: `{"streams": [...], "format": {...}}`; the DTO is in §4.1. `documented (code)`

Side effects: one ffprobe subprocess; no files. `documented (code)`

### 3.9 `POST /v1/media/plan`

Contract body: `{assetId, platform, frame?, fit?, clip?, posterAt?}`; Job `media.plan`.

Entry points:

```python
# media.py:272-281
def plan_media(info: dict[str, Any], platform: dict[str, Any], *,
               frame: str | None = None, fit: str = "contain",
               clip: dict[str, float] | None = None, poster_at: float | None = None,
               input_name: str | None = None) -> dict[str, Any]
```

The gateway calls `probe()` first, then `plan_media()`. `media.plan_media` performs no I/O.
`documented (code)`

Validation and decisions:

- `fit` must be one of `contain`, `cover`, `stretch` (`media.py:17`, `282-283`). `documented (code)`
- A non-video input raises `MediaError("input has no video stream")` (`media.py:284-286`).
- `frame` defaults to `platform["default_frame"]`; it must be a key in `platform["profiles"]`
  (`media.py:287-292`). `documented (code)`
- `clip` must be a mapping with numeric `start` and `duration`; `start` must be nonnegative, `duration`
  positive, and `start` must be before the input duration when known (`media.py:294-303`). A JSON string
  such as `"1.5:10"` is **not** accepted; only `parse_clip()` converts the CLI string
  (`media.py:260-270`). See M14.
- Effective duration is the clip duration clamped to the input duration; it must not exceed
  `platform.max_duration_seconds` when that is non-null (`media.py:305-317`). `documented (code)`
- `poster_at` must be nonnegative and less than the effective duration when known (`media.py:318-322`).
- `action` is `transcode` if geometry, clip, codec, pixel format, or audio codec require it; otherwise
  `passthrough` if container and stream set are acceptable, else `remux` (`media.py:324-369`).
  `documented (code)`
- `warnings` covers oversized input only when no transcode is planned; `skipped` records undocumented
  constraints (`media.py:370-391`). `documented (code)`

Returns the plan DTO in §4.2. `documented (code)`

Errors: `MediaError(exit_code=2)` for all validation failures. `documented (code)`

### 3.10 `POST /v1/media/render`

Contract body: `{…plan body…}` plus output/poster semantics; Job `media.render` → rendered asset, poster
asset when `posterAt`, and manifest in `result`.

Entry point:

```python
# media.py:536-550
def render(input_path: Path, output_path: Path, platform: dict[str, Any], *,
           frame: str | None = None, fit: str = "contain",
           clip: dict[str, float] | None = None, poster_at: float | None = None,
           poster_out: Path | None = None, overwrite: bool = False,
           ffmpeg: str = "ffmpeg", ffprobe: str = "ffprobe",
           runner: Runner = run_argv) -> tuple[int, dict[str, Any]]
```

Preflight (`media.py:551-575`):

- `poster_out` requires `poster_at`, else `MediaError` (`media.py:553-554`).
- The output extension must map through `_EXT_CONTAINERS` to `mp4` or `mov` and be accepted by the
  platform (`media.py:555-563`, `44`): in practice `.mp4`, `.mov`, and `.m4v` (which maps to `mp4`).
  No other container is rendered; if the platform's accepted list is non-empty, only the mp4/mov
  intersection is renderable. `documented (code)`
- Input and output must not resolve to the same path; existing output/poster is refused unless
  `overwrite=True` (`media.py:564-570`). `documented (code)`

Execution (`media.py:571-638`):

- Probes the input, builds the plan, creates a sibling temp output, builds ffmpeg arguments
  (`media.py:571-579`). `build_render_args` uses stream copy for `passthrough`/`remux`
  (`-map 0:v:0 -map 0:a:0? -c copy`) or a fixed transcode profile: optional `-ss`/`-t`, libx264,
  `yuv420p`, CRF 20, preset `medium`, AAC 192 kbit/s at 48 kHz, optional geometry filter, metadata
  copy, `+faststart`, explicit muxer (`media.py:419-443`, `406-417`). `documented (code)`
- ffmpeg runs without a timeout; a nonzero exit raises `MediaError(exit_code=1)`
  (`media.py:579-581`). `documented (code)`
- The temp output is probed; `_plan_checks` (dimensions, planned video/audio codec, duration within
  0.1 s) plus `verify_probe` checks are evaluated. If any check fails, the function returns
  `(1, {"kind":"media-render","ok":false,"platform",...,"decisions",...,"checks"})` and writes no
  output or manifest (`media.py:582-590`, `508-530`, `452-506`). `documented (code)`
- Optional poster extraction runs at `poster_at`, writes a PNG temp, probes it, and requires its
  dimensions to equal the planned output; a failure raises `MediaError(exit_code=1)`
  (`media.py:592-611`). `documented (code)`
- On success the temp output is atomically renamed to the output (and poster to `poster_out`), then the
  manifest is written atomically to `<output>.manifest.json` (`media.py:613-631`, `640-641`).
  `documented (code)`

Returns `(0, manifest)` on success or `(1, failure_report)` on verification failure. The manifest DTO is
in §4.3; the failure report has no `command`/`input`/`output`/`ffmpeg_version` and no `synthetic` field.
`documented (code)`

Side files: output, optional poster, `<output>.manifest.json`; temporary output/poster files are
removed in `finally` (`media.py:634-638`). `documented (code)`

Errors: `MediaError` for preflight/runtime failures; verification failure is a return value, not an
exception. `documented (code)`

### 3.11 `POST /v1/media/verify`

Contract body: `{assetId, platform}`; Job `media.verify`.

Entry points:

```python
# media.py:452
def verify_probe(info: dict[str, Any], platform: dict[str, Any],
                 size: int | None = None) -> list[dict[str, Any]]
```

The gateway probes first, then calls `verify_probe`. `documented (code)`

Check names and semantics (`media.py:452-506`):

| Check | Passes when | Skipped when |
| --- | --- | --- |
| `video_stream` | a non-attached-picture video stream exists | never |
| `container` | derived container is in `accepted_containers` | accepted list is empty |
| `video_codec` | normalized codec is in `video_codecs` | list is empty |
| `pix_fmt` | for h264 only, `pix_fmt == yuv420p` | codec is not h264 |
| `audio_codec` | normalized codec is in `audio_codecs` | no audio, or list is empty |
| `max_bytes` | probed/`size` bytes ≤ `max_bytes` | `max_bytes` is null |
| `max_duration` | media duration ≤ `max_duration_seconds` | limit is null |

Each check is `{name, ok, detail}`; skipped checks add `skipped: true` and keep `ok: true`
(`media.py:459-467`). `documented (code)`

The library does **not** return the CLI envelope. The CLI builds
`{"kind":"media-verify","schema_version":1,"platform":platform["id"],"input":{"name":...},
"ok":all(c["ok"]),"checks":checks}` and exits 0/1 (`cli.py:233-246`). The gateway must build the same
envelope (or an equivalent Job result). `documented (code)` See M10.

Side effects: one ffprobe subprocess; no writes. `documented (code)`

### 3.12 `POST /v1/media/loudness`

Contract body: `{assetId}`; Job `media.loudness`.

Entry point:

```python
# media.py:687-688
def loudness(path: Path, ffmpeg: str = "ffmpeg", ffprobe: str = "ffprobe",
             runner: Runner = run_argv) -> dict[str, Any]
```

- Probes the file; no audio stream raises `MediaError("input has no audio stream")` (exit 2)
  (`media.py:689-692`). `documented (code)`
- Runs `ffmpeg -hide_banner -nostdin -nostats -i <path> -map 0:a:0 -af ebur128=peak=true -f null -`
  and parses the final `Summary:` block (`media.py:693-703`, `659-685`). `documented (code)`
- A nonzero ffmpeg exit raises `MediaError(exit_code=1)` with the last five stderr lines; a missing or
  malformed Summary block also raises (exit 1) (`media.py:696-703`, `659-685`). `documented (code)`
- Non-finite values become `null` (`_db`, `media.py:654-657`). `documented (code)`

Returns the DTO in §4.5; the note explicitly says it is measurement only and asserts no platform
loudness target (`media.py:711-713`). `documented (code)`

Side effects: ffprobe + ffmpeg subprocesses; no writes. `documented (code)`

### 3.13 `POST /v1/media/metadata`

Contract body: `{assetId, platform, title, description?, tags?, chapters?, generatedAssetIds?}`; Job
`media.metadata` → `document` asset (origin `metadata`); disclosure fields set from provenance exactly
as `media metadata --generated`.

Entry point:

```python
# media.py:859-868
def build_metadata(info: dict[str, Any], platform: dict[str, Any], *,
                   input_name: str, title: str,
                   description: str | None = None, chapters: Any = None,
                   tags: Any = None,
                   generated: list[dict[str, Any]] | None = None) -> dict[str, Any]
```

Validation (`media.py:869-890`):

- `title` must be non-empty after stripping. `description` and comma-joined tags are checked against
  `platform.metadata.{title_max_chars,description_max_chars,tags_max_chars}`; a `null` limit becomes an
  ok "unknown, not enforced" check; an over-limit value raises `MediaError` (exit 2). It does not trim.
  `documented (code)`
- `tags` must be a non-empty-string list (`media.py:752-756`). `chapters` must be a non-empty list of
  objects with only `time` and `title`; times are `MM:SS`/`HH:MM:SS`, the first must be `00:00`,
  strictly increasing, and before the input duration when known (`media.py:716-750`).
  `documented (code)`
- `generated` is a list of **manifest dictionaries**, not paths or asset ids. Each must have
  `schema_version == 1`, boolean `synthetic`, and a non-empty `output.name` (`media.py:758-768`).
  Any manifest with `synthetic: true` triggers `_synthetic_media` (`media.py:770-805`):
  - It requires `platform.generation.disclosure`; absent → `MediaError` (exit 2).
  - It emits `{declared:true, field, value, surface, assets:[{role,model,sha256}],
    operator_required}`. `surface:"none"` produces manual-disclosure text; `surface:"web"` produces a
    UI instruction; `surface:"api"` sets `operator_required` to `null` and the check detail says the
    field will be declared.
  - It adds a `{name:"synthetic_media",ok:true,detail}` check. `documented (code)`

Returns the metadata document in §4.6. `documented (code)`

Side files: none from `build_metadata`. The CLI writes the document with
`media.write_json_atomic(out, doc)` after an overwrite check (`cli.py:262-281`; `media.py:102-111`).
The gateway must write it into its asset store and set `origin:"metadata"`. `documented (code)`

Errors: `MediaError(exit_code=2)` for validation and missing disclosure; the caller's probe supplies
`info` and can raise its own `MediaError`. `documented (code)`

Mapping note: `generatedAssetIds` must be resolved to each asset's provenance manifest object. If an
asset has no generation manifest, passing `None`/omitting it means "not synthetic"; passing a
malformed object raises. See M11.

### 3.14 `POST /v1/media/upload`

Contract body: `{surface:"api"|"webbridge"|"agent-browser", action, platform, assetId,
metadataAssetId?, execute, ackDisclosure, privacy?, title?, description?}`; Job `media.upload`, mirrors
`media upload`; dry-run unless `execute:true`; a synthetic asset without `ackDisclosure:true` fails
`disclosure_unacknowledged`.

Entry points:

```python
# upload.py:160-164
def run_upload(args: argparse.Namespace, deps: Deps | None = None) -> int
# upload.py:184-202
def execute_upload(args: argparse.Namespace, deps: Deps) -> dict[str, Any]
```

`run_upload` is the CLI wrapper: it calls `execute_upload(args, deps or Deps())`, prints the result as
JSON, and returns `exit_code_for(result)` (`upload.py:160-164`, `clients/common.py:79-87`).
`execute_upload` is the useful library entry; it returns the result envelope and catches
`UploadError` only. `documented (code)`

Dispatch (`upload.py:184-202`):

1. `_load_disclosure(args)` reads `args.metadata_file` when non-null, loads the JSON object, and calls
   `clients.common.build_disclosure(metadata, platform, acknowledged)` (`upload.py:176-181`,
   `common.py:197-260`).
2. If a synthetic declaration exists, `args.execute` is true, and `args.ack_disclosure` is false, it
   raises `UploadError("disclosure_unacknowledged", ...)`. The handler is not called. `documented
   (code)`
3. It dispatches on `args.upload_surface` to `_api`, `_webbridge`, `_agent_browser`, or `_android`
   (`upload.py:185`, `195`). Any `UploadError` becomes `exc.result()`; if a declaration exists it is
   attached as `result["synthetic_media"]`. `documented (code)`

Required `argparse.Namespace` attributes (all read by the dispatcher/handlers; missing attributes raise
`AttributeError`, which is not caught):

| Surface | Attributes |
| --- | --- |
| all | `upload_surface`, `execute`, `yes`, `metadata_file`, `ack_disclosure` |
| `api` | `platform`, `file`, `title`, `description`, `privacy`, `metadata_json`, `token_env`, `check_status` |
| `webbridge` | `action`, `platform`, `file`, `entry_url`, `selector`, `daemon_url`, `session` |
| `agent-browser` | `action`, `platform`, `file`, `entry_url`, `selector`, `agent_browser_bin`, `headed`, `executable_path` |
| `android` | `action`, `platform`, `file`, `package`, `any_app`, `device`, `adb`, `andypip` |

`_disclosure_platform` additionally reads `args.any_app` and `args.package` for the Android surface
(`upload.py:167-173`). `documented (code)`

Surface behaviour:

**`api`** (`upload.py:217-267`)

- Only Vimeo is implemented. Any other platform returns a failure envelope
  `{"success":false,"code":"unavailable",...}` with the upstream reason and docs from
  `API_UNAVAILABLE` (`upload.py:218-222`, `49-72`). `documented (code)`
- `media_file(args.file)` resolves a local regular file, rejects URIs/empty/unreadable files, and
  returns `{path,size}` (`common.py:90-114`). Vimeo's 300 GB limit is checked
  (`vimeo.py:34`, `upload.py:223-225`). `documented (code)`
- `require_confirmation(execute, yes)` requires both flags for a live run and rejects `yes` without
  `execute` (`common.py:117-123`). The gateway must set `args.yes = args.execute`. `documented (code)`
- Metadata is built by `vimeo.build_metadata(title, description, privacy, extra)`; only `name`,
  `description`, `privacy{view,embed,download}`, and `password` are accepted; title is required;
  `privacy.view` must be one of `anybody`, `contacts`, `disable`, `nobody`, `password`, `unlisted`,
  `users` (`vimeo.py:38-41`, `67-106`). `documented (code)`
- Dry run returns `success("dry_run", ...)` with `platform:"vimeo"`, file name/bytes,
  `token_env`, `token_env_present`, and the request plan from `vimeo.plan(...)`
  (`upload.py:229-235`; `vimeo.py:334-352`). `documented (code)`
- Live run: token is read from the environment variable named by `args.token_env` (default
  `VIMEO_ACCESS_TOKEN`); missing token raises `operator_required` (`upload.py:236-240`).
  `VimeoClient` verifies scopes (`GET /oauth/verify`, requires `upload` and `edit`), creates a tus
  placeholder (`POST /me/videos`), and transfers the file (`PATCH`, one resume via `HEAD`), then
  verifies `Upload-Offset` equals the file size with a final `HEAD` (`vimeo.py:222-311`).
  `documented (code)`; protocol `empirically_tested` against a loopback fake only
  (`docs/FALLBACKS.md:10`). `documented (trndsttr-media docs)`
- Success returns `code:"transfer_verified"`, `video_uri`, bytes, transfer details, granted scopes,
  privacy view, `evidence:"transfer_verified_by_upload_offset"`, `publication:"not_asserted"`, and the
  request log (`upload.py:254-259`). Optional `--check-status` adds `native_status` (`upload.py:262-266`).
  `documented (code)`
- On failure after placeholder creation, the error details include `placeholder_uri` and a note
  (`upload.py:248-253`). `documented (code)`

**`webbridge`** (`upload.py:280-338`)

- `WebBridgeClient(daemon_url, session, opener)` requires the daemon URL to be `http` on a loopback
  host; defaults are `http://127.0.0.1:10086` and session `trndsttr-media` (`webbridge.py:20-21`,
  `38-49`). `documented (code)`
- `status` is read-only: `GET /status`, `list_tabs`, and reports `running`, `extension_connected`,
  `version`, `port`, `update_available`, plus session tab hosts and `navigation:"none"`
  (`upload.py:282-295`). `documented (code)`
- `attach` requires `--execute --yes`; `inspect` does not. `_attach_gate` enforces this
  (`upload.py:272-277`). `documented (code)`
- Entry URL: the platform default from `ENTRY_URLS`, or an override that must be HTTPS on an allowed
  host (`common.py:126-144`). Pornhub has no default and requires an explicit entry URL
  (`common.py:38-44`, `126-137`). `documented (code)`
- Live flow: `find_tab` by URL, falling back to `navigate` with `newTab:true` and a group title only
  when `find_tab` raises `transport_error`; `snapshot`; reject if the page left the platform host;
  enumerate file inputs; choose exactly one selector; `upload` with the local file; re-read attached
  files (`upload.py:306-338`). It never clicks publish. `documented (code)`
- Result codes: `ready`, `dry_run`, `inspected`, `attached`; failures `operator_required`,
  `selector_required`, `transport_error`, `unavailable` (`upload.py:290-295`, `318-338`).
  `documented (code)`

**`agent-browser`** (`upload.py:355-396`)

- Session is `trndsttr-media-<platform>`; binary defaults to `agent-browser`; commands are argv-only
  and `--json` (`upload.py:356-358`; `agent_browser.py:28-36`, `45-51`). `documented (code)`
- `status` resolves the binary and does a `read` of the entry URL (HTTP fetch, no browser launch)
  (`upload.py:363-369`). `documented (code)`
- `attach` dry run lists `open`, `get count`, `upload` commands; live run opens, checks the host,
  counts file inputs, chooses a selector, uploads, and reports `attached` (`upload.py:371-396`).
  `documented (code)`
- Missing binary → `unavailable`; timeouts/non-JSON/failed commands → `transport_error`; leaving the
  host → `operator_required` (`agent_browser.py:38-73`; `upload.py:380-383`). `documented (code)`

**`android`** (`upload.py:401-452`)

- `Adb` defaults to `adb`; `select_device` requires exactly one ready device unless `--device` names
  one (`android.py:56-62`, `90-103`). `documented (code)`
- `status` is read-only: andypip status, device, SDK, package installed, `ACTION_SEND` targets for
  `video/mp4` (`upload.py:405-419`). `documented (code)`
- `share` accepts video files only (`video_mime` requires `video/*`; `android.py:49-53`), pushes to
  `/sdcard/Download/trndsttr-media/<safe name>`, verifies the device byte size, broadcasts
  `MEDIA_SCANNER_SCAN_FILE`, queries MediaStore up to twice with a 2 s sleep, and starts `ACTION_SEND`
  with a `content://` URI (`android.py:29-34`, `116-163`; `upload.py:420-452`). `documented (code)`
- Success returns `code:"share_started"`, `evidence:"intent_started"`, `publication:"not_asserted"`,
  and a handoff instruction (`upload.py:449-452`). It never resolves a pub id or claims publication.
  `documented (code)`

Return envelope: `{"success": bool, "code": str, "message": str, ...}`; transport replies are nested
(`daemon`, `commands`, `intent`, `requests`) and never merged (`clients/common.py:1-8`, `71-87`).
`documented (code)`

Error/exit codes: `invalid_arguments` → 2; `operator_required`, `selector_required`, `unavailable`,
`auth_failed`, `insufficient_scope`, `rate_limited`, `quota_exceeded`, `disclosure_unacknowledged` → 3;
others → 1 (`common.py:23-32`, `79-87`; `docs/FALLBACKS.md:25-31`). `documented (code)` /
`documented (trndsttr-media docs)`

Important gate boundary: the library's disclosure gate is driven by the **metadata file's**
`synthetic_media` declaration, not by the asset's provenance. A synthetic asset with no
`metadataAssetId` (or a metadata file without a declaration) passes the library gate. The contract's
broader rule ("a synthetic asset without `ackDisclosure:true` fails") must be enforced by the gateway
before calling `execute_upload`. See M9.

## 4. DTO reference

### 4.1 Probe result (`media.probe`)

```jsonc
{
  "streams": [{
    "index": 0, "codec_name": "h264", "codec_type": "video", "profile": "High",
    "width": 1920, "height": 1080, "pix_fmt": "yuv420p",
    "sample_aspect_ratio": "1:1", "color_range": "tv", "color_space": "bt709",
    "color_transfer": "bt709", "color_primaries": "bt709",
    "r_frame_rate": "30/1", "avg_frame_rate": "30/1",
    "duration": 12.5, "bit_rate": 4500000,
    // audio streams additionally carry sample_rate, channels, channel_layout
    "attached_pic": true,     // only when ffprobe reports a cover art stream
    "rotation": 90            // only when non-zero
  }],
  "format": {
    "format_name": "mov,mp4,m4a,3gp,3g2,mj2",
    "duration": 12.5, "size": 7000000, "bit_rate": 4480000,
    "container": "mp4"
  }
}
```

Only keys present in ffprobe output are copied, except `format.container`, which is always derived
(`media.py:167-196`). `documented (code)`

### 4.2 Plan result (`media.plan_media`)

```jsonc
{
  "kind": "media-plan", "schema_version": 1, "platform": "youtube",
  "input": {"name": "source.mp4", "duration": 12.5, "width": 1920, "height": 1080,
            "video_codec": "h264", "audio_codec": "aac", "container": "mp4"},
  "action": "passthrough",              // passthrough | remux | transcode
  "reasons": ["..."], "warnings": ["..."], "skipped": ["..."],
  "decisions": {
    "frame": "landscape", "fit": "contain",
    "clip": {"start": 1.5, "duration": 10.0},   // or null
    "poster_at": 5.0,                            // or null
    "target": {"width": 1920, "height": 1080},
    "scale": false
  },
  "expected": {"width": 1920, "height": 1080, "video_codec": "h264",
               "audio_codec": "aac", "duration": 12.5}
}
```

`media.py:373-403`. `documented (code)`

### 4.3 Render manifest (`media.render`, success)

```jsonc
{
  "kind": "media-render", "schema_version": 1,
  "command": {"program": "ffmpeg", "args": ["-hide_banner", "...", "out.mp4"]},
  "input": {"name": "source.mp4", "sha256": "…", "probe": { /* §4.1 */ }},
  "output": {"name": "out.mp4", "sha256": "…", "probe": { /* §4.1 */ }},
  "platform": "youtube", "action": "passthrough",
  "reasons": ["..."], "decisions": { /* §4.2 decisions */ },
  "checks": [{"name": "dimensions", "ok": true, "detail": "1920x1080 == planned 1920x1080"}],
  "ffmpeg_version": "ffmpeg version …",   // or null
  "evidence": "empirically_tested",
  "poster": {                              // only when poster_out was used
    "name": "poster.png", "at": 5.0, "width": 1920, "height": 1080,
    "sha256": "…", "command": {"program": "ffmpeg", "args": ["..."]}
  }
}
```

`media.py:613-631`, `592-611`. The manifest has no `synthetic` or lineage field. `documented (code)`

Verification-failure report (exit 1, no manifest):

```jsonc
{"kind": "media-render", "ok": false, "platform": "youtube",
 "decisions": { /* … */ }, "checks": [{"name": "...", "ok": false, "detail": "..."}]}
```

`media.py:586-589`. `documented (code)`

### 4.4 Verify checks and CLI envelope

Each check: `{"name": str, "ok": bool, "detail": str}` plus `"skipped": true` for undocumented
constraints (`media.py:452-506`). CLI envelope:

```jsonc
{"kind": "media-verify", "schema_version": 1, "platform": "youtube",
 "input": {"name": "out.mp4"}, "ok": true, "checks": [ /* … */ ]}
```

`cli.py:233-246`. `documented (code)`

### 4.5 Loudness result (`media.loudness`)

```jsonc
{
  "kind": "media-loudness", "schema_version": 1,
  "input": {"name": "out.mp4"},
  "filter": "ebur128=peak=true",
  "command": {"program": "ffmpeg", "args": ["..."]},
  "integrated_lufs": -14.2, "integrated_threshold_lufs": -24.0,
  "loudness_range_lu": 7.1, "lra_threshold_lufs": -34.0,
  "lra_low_lufs": -18.0, "lra_high_lufs": -10.9,
  "true_peak_dbfs": -1.0,
  "note": "measurement only; no platform loudness target is asserted"
}
```

Values may be `null` when non-finite (`media.py:687-713`, `654-657`). `documented (code)`

### 4.6 Metadata document (`media.build_metadata`)

```jsonc
{
  "kind": "media-metadata", "schema_version": 1, "platform": "youtube",
  "input": {"name": "out.mp4", "duration": 12.5},
  "title": "Title", "description": "…",
  "tags": ["a", "b"],                        // or null
  "chapters": [{"time": "00:00", "seconds": 0, "title": "Intro"}],  // or null
  "limits": {"title_max_chars": 100, "description_max_chars": 5000, "tags_max_chars": 500},
  "tags_length_rule": "comma-joined character count",
  "synthetic_media": {                       // or null
    "declared": true, "field": "status.containsSyntheticMedia", "value": true,
    "surface": "api",
    "assets": [{"role": "cover", "model": "…", "sha256": "…"}],
    "operator_required": null                // text for web/none, null for api
  },
  "checks": [{"name": "title", "ok": true, "detail": "12 <= 100 chars"}]
}
```

`media.py:890-908`, `770-805`. `documented (code)`

### 4.7 Generation manifest (`generate_image`, `generate_video`, `compose_cover`)

`generate`:

```jsonc
{
  "schema_version": 1, "kind": "image", "role": "cover", "platform": "youtube",
  "provider": "amr", "model": "gpt-image-2.6-flare",
  "request": {"prompt": "…", "negative_prompt": null, "width": 3840, "height": 2160,
              "duration_seconds": null, "seed": null,
              "references": [{"name": "ref.png", "sha256": "…"}]},
  "provider_task_id": "…",                  // null when the provider answered synchronously
  "output": {"name": "cover.jpg", "sha256": "…", "bytes": 123456,
             "width": 3840, "height": 2160, "duration_seconds": null,
             "postprocess": ["ffmpeg scale+crop 3840x2160"]},
  "synthetic": true, "started_at": "2026-12-11T…Z", "finished_at": "2026-12-11T…Z",
  "evidence": "empirically_tested"
}
```

`generate.py:168-181`. For video, `kind:"video"`, `role:"clip"`, `duration_seconds` set, and
`postprocess:[]` (`generate.py:161-181`). `documented (code)`

`compose`:

```jsonc
{
  "schema_version": 1, "kind": "image", "role": "cover", "platform": "youtube",
  "provider": "local-compose", "model": "title-band",
  "request": {"prompt": null, "negative_prompt": null, "width": 3840, "height": 2160,
              "duration_seconds": null, "seed": null, "title": "…", "subtitle": "…",
              "references": [
                {"name": "bg.jpg", "sha256": "…", "role": "background",
                 "synthetic": true, "provider": "amr", "model": "…"},
                {"name": "title-band.html", "sha256": "…", "role": "template"}]},
  "provider_task_id": null,
  "output": {"name": "cover.jpg", "sha256": "…", "bytes": 123456,
             "width": 3840, "height": 2160, "duration_seconds": null,
             "postprocess": ["chromium screenshot …", "background sha256:…", "ffmpeg convert jpeg"]},
  "synthetic": true, "started_at": "…", "finished_at": "…",
  "evidence": "empirically_tested"
}
```

`compose.py:421-439`. `documented (code)`

### 4.8 Upload result (`upload.execute_upload`)

Root is always `{"success": bool, "code": str, "message": str, ...}` (`clients/common.py:1-8`,
`71-87`). Examples of surface fields:

| Code | Key fields |
| --- | --- |
| `dry_run` | `platform`, `file{name,bytes}`, `token_env`, `token_env_present`, `requests` (api) or `steps`, `handoff_required` (web/android) or `commands` (agent-browser) |
| `ready` | `platform`, `session`/`daemon`, `entry_url`, `session_tabs`, `navigation:"none"` (webbridge); `version`, `entry_read`, `commands` (agent-browser); `device`, `sdk`, `package_installed`, `send_targets_video_mp4`, `andypip` (android) |
| `inspected` | `platform`, `page{host,title,...}`, `file_inputs`/`file_input_count`, `selector` |
| `attached` | `platform`, `page`, `selector`, `file_count`, `input_after_attach`, `input_holds_file`, `evidence`, `publication:"not_asserted"`, `handoff_required` |
| `transfer_verified` | `platform:"vimeo"`, `video_uri`, `bytes`, `transfer{upload_offset,upload_length,resumed}`, `granted_scopes`, `privacy_view`, `evidence`, `publication:"not_asserted"`, `requests` |
| `share_started` | `device`, `package`, `content_uri`, `remote_path`, `intent{exit_status,am_output,started}`, `evidence`, `publication`, `handoff_required` |
| failure | `success:false`, code, message, plus sanitized `details` (e.g. `page`, `send_targets`, `requests`, `placeholder_uri`) and `synthetic_media` when a declaration was loaded |

`documented (code)` (`upload.py:217-452`).

## 5. Error taxonomy and gateway mapping

### 5.1 Exceptions

| Exception | Definition | Attributes | Semantics |
| --- | --- | --- | --- |
| `media.MediaError` | `media.py:59-67` | `exit_code` (default 2) | User-facing; 2 = invalid request, 1 = runtime failure (ffmpeg/ffprobe/Chromium/filesystem). |
| `clients.amr.AMRError` | `clients/amr.py:34-41` | `code`, `status`, `exit_code`, message `AMR <code>: <message>` | Provider/network failure. `invalid_arguments` → exit 2; `STOP_CODES` → exit 3; otherwise exit 1. |
| `platforms.PlatformError` | `platforms.py:21-22` | none | `ValueError`; unknown platform or invalid profile. CLI treats it as exit 2 (`cli.py:351-353`). |
| `compose.ChromiumNotFound` | `compose.py:55-59` | `exit_code=1` | Subclass of `MediaError`; no Chromium executable. |
| `clients.common.UploadError` | `common.py:58-68` | `code`, `message`, `details`, `result()` | Gated/failed upload step with a machine code; converted to an envelope by `execute_upload`. |
| `clients.vimeo.NetworkFailure` | `vimeo.py:63-64` | none | Internal; `_call` converts it to `UploadError("network_error")`. |

`AMRError` code mapping from HTTP (`clients/amr.py:65-80`): 401/403 → `auth_failed`; 402 → `quota_exceeded`;
429 → `rate_limited`; an error body detail of `tier_limit_exceeded`, `insufficient_quota`,
`quota_exceeded`, or `insufficient_balance` → `quota_exceeded`; detail `model_not_found` or a 404 on
image/video submit → `model_not_found`; otherwise `api_error`. `_poll` raises `job_failed` for
`failed/error/cancelled/canceled/expired`, `timeout` at the deadline, and `api_error` for an unknown
status (`amr.py:249-263`). `_download` raises `network_error` on an incomplete body
(`amr.py:171-176`). `_upload` raises `invalid_arguments` for a non-PNG/JPEG/WebP reference and
`api_error` if commit is not `ready` (`amr.py:225-247`). `documented (code)`

### 5.2 Suggested contract-code mapping

The contract's error envelope has a fixed code list. The library's codes are not identical except for
AMR, which the contract explicitly adopts.

| Library exception/code | Contract code | HTTP | Notes |
| --- | --- | --- | --- |
| `MediaError(exit_code=2)`, `PlatformError`, `AMRError.invalid_arguments` | `invalid_request` | 400 | Catch validation errors before starting a Job where possible. |
| `MediaError(exit_code=1)` (ffmpeg/ffprobe failure) | `internal` or `upstream_error` | 500/502 | It is local processing; `internal` is honest. |
| `ChromiumNotFound` | `not_configured` | 503 | Prerequisite missing. |
| `AMRError.auth_failed` | `auth_failed` | 502 | Key rejected/missing. |
| `AMRError.model_not_found` | `model_not_found` | 404 | Unknown/disabled model. |
| `AMRError.quota_exceeded` | `quota_exceeded` | 402 | Account entitlement. |
| `AMRError.rate_limited` | `rate_limited` | 429 | Retryable. |
| `AMRError.network_error`, `AMRError.timeout` | `upstream_unreachable` | 502 | Retryable; timeout has no 504 in the envelope. |
| `AMRError.api_error`, `job_failed`, `asset_error` | `upstream_error` or `internal` | 502/500 | Keep `job_failed` non-retryable; keep `provider_task_id` in `detail`. |
| `PlatformError` unknown id | `not_found` | 404 | Distinguish from schema violations. |
| `UploadError("disclosure_unacknowledged")` | `disclosure_unacknowledged` | 409 | Also enforce for synthetic assets without a metadata declaration. |
| `UploadError("invalid_arguments")` | `invalid_request` | 400 | |
| `UploadError("operator_required"/"selector_required"/"unavailable")` | `not_configured` or `confirmation_required` | 503/409 | No exact equivalent; preserve the library code in `error.detail.libraryCode`. |
| `UploadError("auth_failed"/"insufficient_scope")` | `auth_failed` | 502 | |
| `UploadError("rate_limited")` | `rate_limited` | 429 | |
| `UploadError("quota_exceeded")` | `quota_exceeded` | 402 | |
| `UploadError("network_error"/"transport_error")` | `upstream_unreachable`/`upstream_error` | 502 | |
| `UploadError("transfer_incomplete"/"transfer_mismatch"/"file_changed"/"content_uri_unresolved")` | `upstream_error` or `internal` | 502/500 | Job failure; include sanitized details. |
| `OSError`/`AttributeError` escaping a handler | `internal` | 500 | `execute_upload` catches only `UploadError`; the gateway must catch everything. |

`documented (code)` for the source codes; the mapping is an engineering recommendation. The contract
says "AMR codes are the ones `trndsttr_media` already raises" (`CONTRACT.md` conventions), so the AMR
column should be passed through unchanged where possible.

### 5.3 Message sanitization

`MediaError` messages can contain the full input path (`probe`: `input not found: {path}`,
`media.py:201-202`), a basename, or ffprobe/ffmpeg stderr tails (`media.py:205-208`, `696-702`).
`UploadError` details are already bounded/sanitized in most places (`bounded_text`, host-only page
URLs, no token values), but `VimeoClient` error details include documented JSON error fields only
(`vimeo.py:113-141`). `AMRError` messages are designed to be safe to display and never include upstream
bodies, signed URLs, or headers (`clients/amr.py:34-35`). The gateway should still strip absolute home
paths from any `detail` it forwards to the device. `documented (code)`; sanitization requirement
`documented (trndsttr-media docs)` (`docs/GENERATION.md:121`).

## 6. Blocking, subprocess, network and file side effects

| Entry point | Blocks | Subprocesses | Network | Local writes |
| --- | --- | --- | --- | --- |
| `AMRClient.list_models` | yes | none | HTTPS `GET /v1/models` | none |
| `AMRClient._capabilities` | yes | none | HTTPS `GET /api/v1/media/models?expand=schema` | none |
| `AMRClient._upload` | yes | none | HTTPS create + signed PUT + commit | none (reads the reference file) |
| `AMRClient.generate_image` | yes, may poll ≤720 s | none | HTTPS submit/poll/download | writes the output file (raw or base64-decoded) |
| `AMRClient.generate_video` | yes, always polls | none | HTTPS submit/poll/content download | writes the output file |
| `generate.generate_image` | yes | ffprobe, ffmpeg | via `AMRClient` | output + sidecar; temps |
| `generate.generate_video` | yes | ffprobe | via `AMRClient` | output + sidecar; temp |
| `compose.compose_cover` | yes | ffprobe, Chromium (120 s timeout), ffmpeg, `chromium --version` (30 s) | none intended (hosts mapped to NOTFOUND) | output + sidecar; temp dir/stage |
| `media.probe` | yes | ffprobe | none | none |
| `media.plan_media` | no I/O | none | none | none |
| `media.render` | yes | ffprobe, ffmpeg (no timeout) | none | output, optional poster, manifest; temps |
| `media.verify_probe` | no I/O | none | none | none |
| `media.loudness` | yes | ffprobe, ffmpeg | none | none |
| `media.build_metadata` | no I/O | none | none | none (caller writes) |
| `upload.execute_upload` api | yes | none | Vimeo HTTPS; tus PATCH/HEAD | none |
| `upload.execute_upload` webbridge | yes | none | loopback HTTP to the WebBridge daemon | none |
| `upload.execute_upload` agent-browser | yes | `agent-browser` (90 s per command; 30 s version) | browser HTTP fetch/launch | none |
| `upload.execute_upload` android | yes | `adb` (60 s shell; 3600 s push) | none | device-side push |

Timeouts and bounds, from code:

- AMR: request `timeout=120`, poll `poll_timeout=720`, initial interval 2 s, backoff ×2 capped at 10 s;
  JSON response cap 64 MiB; downloads streamed in 1 MiB blocks with a Content-Length check
  (`clients/amr.py:31`, `105-118`, `153-176`, `249-263`). `documented (code)`
- Compose: Chromium 120 s; `chromium --version` 30 s; ffprobe/ffmpeg have no timeout
  (`compose.py:283-292`, `385-397`; `media.py:70-81`). `documented (code)`
- Render/loudness: ffmpeg has no timeout (`media.py:579`, `701`). `documented (code)`
- Vimeo: connection timeout 60 s, 1 MiB chunks, one resume, HEAD verification
  (`vimeo.py:33`, `144-152`, `288-311`). `documented (code)`
- WebBridge: 60 s, reply cap 4 MiB (`webbridge.py:22`, `38-43`). `documented (code)`
- agent-browser: 90 s per command, 30 s version (`agent_browser.py:28-36`). `documented (code)`
- Android: 60 s shell commands, 3600 s push; MediaStore query retries once after 2 s
  (`android.py:69`, `124-152`). `documented (code)`

Network security boundaries:

- AMR authorization is attached only to AMR-origin requests; signed storage URLs are fetched without
  it (`amr.py:120-124`, `171-176`). Only the authenticated video content endpoint may follow one
  redirect, and the redirect target is re-validated as a storage URL without credentials
  (`amr.py:126-151`). `documented (code)`
- AMR base URL must be HTTPS, or HTTP only on loopback; no credentials, fragment, whitespace, or (for
  the base) query (`amr.py:83-93`, `109-113`). `documented (code)`
- WebBridge daemon must be HTTP on loopback (`webbridge.py:45-49`). `documented (code)`
- Vimeo API and tus URLs must be HTTPS; loopback HTTP is allowed only when explicitly enabled for
  tests; the tus link host must be `vimeo.com` or a subdomain (`vimeo.py:154-162`, `239-261`).
  `documented (code)`
- Compose renders offline: CSP has no script/font/connect, Chromium maps all hosts to NOTFOUND and
  points at a dead proxy (`compose.py:43-46`, `380-391`). `documented (code)`

## 7. Contract mismatches and missing wrappers

These are real gaps between `CONTRACT.md` and the current package. They are not requests to invent a
function; each states what the gateway can do with today's code and what needs a package change.

**M1 — `GET /v1/amr/models?kind=text` cannot be served.** `list_models` rejects `"text"` and filters
text-output models out. `documented (code)` (`clients/amr.py:180-201`). Impact: the route's `text`
branch is `unavailable` without a new text catalog method or gateway-side use of `/v1/models`.
Severity: high for the draft feature.

**M2 — `/v1/amr/models` cannot produce the required DTO from public functions.** `list_models` returns
only `id`, `input_modalities`, `output_modalities`; it has no `kind`, `enabled`, `role`, `notes`, or
`native`. The native catalog is reachable only through private `_capabilities`, which returns only
`capabilities` and refetches per call; `catalog/generation.json` has no loader and uses
`pipeline_roles` (array), not `role`, and has no `notes`. `documented (code)`. Impact: `native`
(`endpoints`, `inputSchema`, `limits`), `role`, and `notes` are missing; the 10-minute cache is
gateway-owned. Severity: high.

**M3 — `POST /v1/amr/draft` has no implementation.** No text completion, no chat client, no prompt
templates. `documented (code)` (absence). Impact: the route is `unavailable`; a new client is required.
Severity: high.

**M4 — `params?` is not forwarded on image/video generation.** `generate_image` accepts only
`model`, `prompt`, `width/height` (from the platform cover target), `references`, and `seed`;
`generate_video` accepts only `model`, `prompt`, `duration`, `aspect` (from the platform clip target),
`references`, and `seed`. There is no `quality`, `output_format`, `n`, `complexity`, `generate_audio`,
`ratio`, or arbitrary schema field. `documented (code)` (`generate.py:195-224`;
`clients/amr.py:265-324`). Impact: the gateway cannot expose schema-driven params as the contract's
`params?` implies; it must reject or ignore them. Severity: medium-high.

**M5 — no cost estimate or budget accounting.** The package has no pricing table, no `estimate`, and no
daily cap. `catalog/generation.json` has no prices. The `confirm` and `budget_exceeded` gates are
gateway-only. `documented (code)` / `environment_observed`. Impact: `detail:{model,kind,estimate}` in
`confirmation_required` cannot be filled from the library; the gateway needs its own estimate policy.
Severity: medium.

**M6 — AMR job cancellation is impossible with the current client.** `_poll` is a blocking loop with no
cancellation event or cancel route; `AMRClient` has no `cancel()` method. `documented (code)`
(`clients/amr.py:249-263`). Impact: a Job cancel can stop the gateway from waiting only if the work runs
in a killable process (not a thread) or the poll loop gains a hook. A `poll_timeout` can bound it.
Severity: medium for the contract's cancel semantics.

**M7 — `/v1/compose/templates` lacks `name` and `description`.** `available_templates()` returns stems;
`load_template()` returns `(stem, html, params)`. `documented (code)` (`compose.py:62-120`). Impact:
gateway must supply display metadata; the template params are available if the UI needs them.
Severity: low.

**M8 — `/v1/platforms` lacks `name`, `transports`, and a public `operatorStep`.** Profiles have `id`
but no display name; there is no transport list constant; the operator step is private
`_disclosure_step`. `documented (code)` (`platforms.py:127-179`; `clients/common.py:172-194`). Impact:
gateway must provide a name/transport map and call or replicate the private step. Severity: medium.

**M9 — `/v1/media/upload` has no typed request API.** `execute_upload` requires an
`argparse.Namespace` with every surface's attributes, `args.yes` must mirror `execute`, and
`metadataAssetId` must be materialized as a temp file because `metadata_file` is a path. The library's
disclosure gate reads only the metadata declaration, not the asset's provenance. `documented (code)`
(`upload.py:176-202`, `217-452`; `common.py:197-260`). Impact: gateway must build a complete Namespace,
enforce the broader synthetic gate itself, and clean up the temp metadata file. Severity: high for the
upload Job.

**M10 — `/v1/media/verify` has no envelope function.** `verify_probe` returns a check list; the CLI
builds `{kind, schema_version, platform, input, ok, checks}`. `documented (code)` (`media.py:452-506`;
`cli.py:233-246`). Impact: gateway composes it. Severity: low.

**M11 — `/v1/media/metadata` returns a dict but writes nothing; `generated` takes manifest objects.**
The CLI writes the file with `write_json_atomic` after an overwrite check. `generatedAssetIds` must be
resolved to the assets' provenance dictionaries. Over-limit fields raise, not trim. `documented (code)`
(`media.py:859-908`; `cli.py:262-281`). Impact: gateway writes the asset and maps ids to manifests.
Severity: medium.

**M12 — render provenance has no `synthetic` field and is not a `.generation.json`.** `render` writes
`<output>.manifest.json` with `kind:"media-render"`, `command`, `input/output/probe`, checks, and
evidence; it has no synthetic flag or source-asset id. `Asset.provenance` in the contract points at
`<asset>.generation.json`. `documented (code)` (`media.py:613-631`). Impact: the gateway must propagate
synthetic lineage from the input asset and decide how to expose the render manifest as `provenance`.
Severity: medium.

**M13 — `render` reports verification failure as `(1, report)`, not an exception.** `documented (code)`
(`media.py:586-589`). Impact: the Job must branch on the exit code and put `report.checks` in the error
detail; do not treat it as a raised `MediaError`.

**M14 — `plan_media` expects a clip object, not the CLI's `START:DURATION` string.** `parse_clip` is
the only string converter; `plan_media` indexes `clip["start"]`/`clip["duration"]`. `documented (code)`
(`media.py:260-270`, `294-303`). Impact: the gateway must accept `{start,duration}` JSON and never pass
a string; `frame` must be a profile key and `fit` one of the three enums. Severity: low but a likely
runtime `TypeError` if missed.

**M15 — `generate_video` does not enforce the platform clip target's `max_seconds`.** It only checks the
AMR model's published durations; the platform's `max_duration_seconds` is checked later by
`plan_media`. The two limits can differ. `documented (code)` (`generate.py:214-224`;
`clients/amr.py:303-306`; `media.py:319-324`). Impact: a paid clip can be generated at a duration the
platform profile later rejects. Validate before submitting. Severity: medium (paid call).

**M16 — `refAssetIds` are local image paths and are re-uploaded on every paid call.** The wrapper
validates PNG/JPEG/WebP, non-empty, and computes SHA-256; the client performs create + PUT + commit per
reference, with no cache. `documented (code)` (`generate.py:79-97`; `clients/amr.py:225-247`,
`279-280`, `313-315`). Impact: gateway must resolve asset ids to files and accept the upload cost per
call. Severity: low-medium.

**M17 — error messages may contain absolute paths or executable names.** `probe` includes the input
path in "input not found"; ffprobe/ffmpeg errors include stderr tails. `documented (code)`
(`media.py:201-208`, `696-702`). Impact: sanitize before putting messages in device-visible `detail`.
Severity: low (security/polish).

**M18 — AMR configured-state and base URL are environment-derived, not exposed.** `AMRClient()`
requires the key at construction; `base_url` is `AMR_BASE_URL` or the default; the native root is
derived by `removesuffix("/v1") + "/api/v1/media"`. `documented (code)` (`clients/amr.py:104-114`).
Impact: `/v1/status` should check `AMR_API_KEY` presence rather than instantiate; a non-default
`AMR_BASE_URL` with a different shape needs its own mapping. Severity: low.

**M19 — `/v1/status` budget fields have no library source.** There is no usage counter or pricing in
the package. `documented (code)` (absence). Impact: gateway tracks `paidPerDay`/`usedToday` itself.
Severity: low (not one of the mapped routes, but adjacent).

**M20 — `surface:"api"` ignores `action`.** The API handler dispatches only on `platform`; `action` is
meaningful only for `webbridge`, `agent-browser`, and `android`. `documented (code)`
(`upload.py:217-267`, `280-338`, `355-452`). Impact: the gateway may accept and ignore `action` for
`api`, or validate it as `null`/`"upload"`. Severity: low.

**M21 — the AMR model `role` is plural in the catalog.** `catalog/generation.json` uses
`pipeline_roles` (array); there is no singular `role` and no `notes`. `environment_observed`. Impact:
the gateway must choose or expose the array; do not invent a single role. Severity: low.

## 8. Recommended gateway call sequences

These use only existing functions. Each Job runs the sequence in a worker; paths are gateway-owned.

### 8.1 `amr.image`

```python
platform = load_platform(body["platform"]) if body.get("platform") else None
out = asset_dir / f"{new_id}{suffix_for(model_formats)}"   # .png/.jpg/.jpeg
refs = [resolve_asset_path(i) for i in body.get("refAssetIds", [])]
manifest = generate_image(platform, "cover", body["prompt"], body["model"], out,
                          references=refs, seed=body.get("seed"))
prov = json.loads(Path(str(out) + ".generation.json").read_text())
# Asset: kind image, mime from suffix, bytes/sha256 from prov.output, synthetic=True,
# provenance=prov, jobId=...
```

`documented (code)` for the call (`generate.py:195-211`); asset bookkeeping is gateway design.

### 8.2 `amr.video`

```python
platform = load_platform(body["platform"]) if body.get("platform") else None
out = asset_dir / f"{new_id}.mp4"
manifest = generate_video(platform, body["prompt"], body["model"], out,
                          duration_seconds=body["durationSec"],
                          references=[resolve_asset_path(i) for i in body.get("refAssetIds", [])],
                          seed=body.get("seed"))
```

Validate `durationSec` is an integer before calling; the client rejects a fraction
(`clients/amr.py:301-302`). `documented (code)`

### 8.3 `compose.cover`

```python
platform = load_platform(body["platform"])
out = asset_dir / f"{new_id}.jpg"          # or .png, in the cover target's formats
manifest = compose_cover(platform, resolve_asset_path(body["backgroundAssetId"]),
                         body["title"], out, subtitle=body.get("subtitle"),
                         template=body.get("template") or "title-band")
```

`documented (code)` (`compose.py:299-444`). If the background has a `.generation.json` with a matching
SHA-256, `synthetic` is inherited; otherwise `false`.

### 8.4 `media.probe` / `plan` / `render` / `verify` / `loudness`

```python
info = probe(path)
plan = plan_media(info, platform, frame=body.get("frame"), fit=body.get("fit", "contain"),
                  clip=body.get("clip"), poster_at=body.get("posterAt"),
                  input_name=Path(path).name)
code, report = render(path, out, platform, frame=..., fit=..., clip=..., poster_at=...,
                      poster_out=poster_out, overwrite=False)
checks = verify_probe(info, platform)
loud = loudness(path)
```

- `plan` is pure after `probe`. `documented (code)`
- `render` writes the manifest only on `code == 0`; on `code == 1` use `report["checks"]` for the Job
  error. `documented (code)`
- `verify` needs the gateway envelope; build `{kind:"media-verify",schema_version:1,platform:...,
  input:{name},ok:all(c["ok"]),checks}`. `documented (code)` (`cli.py:233-246`)
- `loudness` returns the measurement; there is no normalization step. `documented (code)`

### 8.5 `media.metadata`

```python
info = probe(path)
generated = [asset.provenance for asset in generated_assets]   # manifest dicts, not ids
doc = build_metadata(info, platform, input_name=Path(path).name, title=body["title"],
                     description=body.get("description"), chapters=body.get("chapters"),
                     tags=body.get("tags"), generated=generated or None)
write_json_atomic(asset_path, doc)
```

`documented (code)` (`media.py:859-908`; `media.py:102-111`). `generated` entries must each satisfy
`_manifest_output` (`schema_version:1`, boolean `synthetic`, `output.name`).

### 8.6 `media.upload`

```python
ns = argparse.Namespace(
    upload_surface=body["surface"], platform=body["platform"],
    file=str(resolve_asset_path(body["assetId"])),
    execute=bool(body["execute"]), yes=bool(body["execute"]),   # both flags
    metadata_file=metadata_temp_path,       # materialize metadataAssetId or None
    ack_disclosure=bool(body.get("ackDisclosure")),
    # api:
    title=body.get("title"), description=body.get("description"),
    privacy=body.get("privacy"), metadata_json=None, token_env="VIMEO_ACCESS_TOKEN",
    check_status=False,
    # browser surfaces:
    action=body.get("action"), entry_url=None, selector=None,
    daemon_url="http://127.0.0.1:10086", session="trndsttr-media",
    agent_browser_bin="agent-browser", headed=False, executable_path=None,
    # android:
    package="com.google.android.youtube", any_app=False, device=None,
    adb="adb", andypip=None,
)
result = execute_upload(ns, Deps())
if not result["success"]:
    ...  # map result["code"]
```

Set every attribute the chosen surface reads; `execute_upload` does not use `getattr` defaults. The
gateway must also enforce the contract's synthetic-asset rule itself, because the library only checks a
metadata declaration. `documented (code)` (`upload.py:176-202`, `217-452`).

### 8.7 `platforms` and `amr.models`

- Platforms: `[load_platform(i) for i in list_platforms()]`, then add gateway-owned `name`/`transports`
  and derive `operatorStep` (public function missing; see M8).
- AMR models: use `list_models(kind)` for image/video rows and derive `kind` from
  `output_modalities`; for `native`, `role`, and `notes`, there is no public source (M2). Do not
  fabricate endpoints; either add a package method or leave `native: null` and label it `unavailable`.
- Draft: no call (M3).

## 9. Evidence index and verification status

### 9.1 Source files read

| Path | Lines used |
| --- | --- |
| `src/trndsttr_media/media.py` | 59-111, 167-263, 272-443, 452-530, 536-641, 659-714, 716-805, 807-908 |
| `src/trndsttr_media/compose.py` | 40-120, 122-292, 299-444 |
| `src/trndsttr_media/generate.py` | 20-116, 119-224 |
| `src/trndsttr_media/platforms.py` | 21-36, 71-124, 127-179 |
| `src/trndsttr_media/clients/amr.py` | 28-324 |
| `src/trndsttr_media/clients/common.py` | 23-87, 90-144, 172-260 |
| `src/trndsttr_media/clients/vimeo.py` | 30-44, 67-141, 144-352 |
| `src/trndsttr_media/clients/webbridge.py` | 20-113 |
| `src/trndsttr_media/clients/agent_browser.py` | 21-79 |
| `src/trndsttr_media/clients/android.py` | 29-53, 56-163, 165-174 |
| `src/trndsttr_media/upload.py` | 49-85, 99-202, 217-452 |
| `src/trndsttr_media/cli.py` | 15-20, 114-169, 172-326, 341-353 |
| `src/trndsttr_media/__init__.py` | 1-3 |
| `pyproject.toml` | project metadata, no runtime dependencies |
| `platforms/*.json` | five profiles; `generation`, `metadata`, `profiles` |
| `catalog/generation.json` | `models`, `understanding_model_roles` |

### 9.2 Supporting documents

- `README.md:3-16`, `44-59` — posture, repository map, status.
- `docs/GENERATION.md:7-31`, `33-51`, `54-96`, `98-123`, `125-137`, `139-166` — AMR catalogs/routes,
  model roles, flow, sidecars, disclosure, limits.
- `docs/TOPOLOGY.md:5-33`, `37-52`, `57-79`, `81-89` — pipeline stages, components, transports.
- `docs/FALLBACKS.md:8-17`, `19-34`, `36-50`, `52-79`, `81-139` — upload surfaces, exit codes,
  stop triggers, disclosure gate, Vimeo flow.
- `OD-RECON/synthesis.md:16-31`, `33-51`, `69-126` — recorded native wire, live probes,
  model notes, platform matrix.
- `OD-RECON/wire.md:1-90` — native image/upload wire and reference-upload sequence.
- `trndsttr-media/docs/POSTURE.md:12-20` — evidence labels.

### 9.3 What was not run

- No paid generation, no AMR submit, no reference upload, no video generation.
- No ffmpeg/ffprobe/Chromium render was executed for this document; the DTOs are read from code.
- No Vimeo/WebBridge/agent-browser/ADB upload was executed.
- Recorded live facts reused from the repository (image generation, reference upload, native catalog
  counts, failed video submits) are labelled `empirically_tested`/`environment_observed` and were not
  rerun. `documented (trndsttr-media docs)` + `empirically_tested` (recorded).

## Appendix A — related status probes (not mapped routes)

`GET /v1/status` is outside the route group assigned here, but its pipeline fields come from the same
modules:

- `media.ffmpeg_version(ffmpeg="ffmpeg", runner=run_argv)` runs `<binary> -hide_banner -version` and
  returns the first stdout line or `None` (`media.py:445-450`). Passing `ffprobe` is expected to work
  because ffprobe accepts the same flags; that combination was not executed here. `documented (code)`;
  `[INFERENCE]` for ffprobe.
- `compose.find_chromium()` and `compose.chromium_version(binary)` locate and version the browser
  (`compose.py:266-292`); a missing binary raises `ChromiumNotFound`; the version command times out at
  30 s and returns `"unknown"` on failure. `documented (code)`
- `trndsttr_media.__version__` is `"0.1.0"` (`__init__.py:3`). `documented (code)`
- There is no usage/budget counter or pricing data in the package; the gateway owns
  `{paidPerDay, usedToday}`. `documented (code)` (absence); see M19.

## Appendix B — quick answers for the gateway implementer

1. **Call `generate_image`/`generate_video`, not `AMRClient.generate_image` directly**, when you need
   the platform target, provenance sidecar, and overwrite protection. The native client writes only raw
   bytes and returns a task id.
2. **Do not pass `params`.** It is not accepted (M4). Map only `model`, `prompt`, `platform`, `seed`,
   and reference files; `durationSec` must be a whole number.
3. **Run every call in a worker.** All entry points block; AMR can block for 12 minutes.
4. **Treat `render`'s return code as part of the result.** `(1, report)` is a normal verification
   failure, not an exception.
5. **Materialize files before calling.** The library never accepts asset ids; resolve them in the
   gateway.
6. **Sanitize before returning.** `MediaError` can carry absolute paths and stderr; keep only safe
   detail.
7. **Enforce the synthetic gate in the gateway.** The library checks only a metadata file's
   `synthetic_media`, not an asset's provenance (M9).
8. **For `GET /v1/amr/models`, `GET /v1/platforms`, and `POST /v1/amr/draft`, expect missing pieces.**
   Use the mismatch list rather than inventing a function name.
