# Open Design / nexu-io repository reuse audit for OPD Studio

Status: research note for the shared contract. Written 2026-12-11.
Scope: what the Android app (`com.opdapk`) and its host-side gateway can reuse from the public
`nexu-io` repositories, with emphasis on cover/image templates, prompt presets, `html-ppt`, web/mobile
client components, and brand/design-system tokens.

`OD-RECON` refers to the Open Design reconnaissance notes kept in the `trndsttr-media` repository; that folder is not part of this repository.

## 0. Evidence method and labels

The audit used a local checkout of `open-design` pinned at commit
`5898d2fe6b4fe3696dac5b813a52a2ddeabbff45` (package version `0.27.4`), plus read-only GitHub API/tree
and raw-file reads for repositories that are not available locally. All paths below are repo-relative
or URLs. No build, render, export, or live model call was executed; the report therefore separates
what the source says from what has actually been observed running.

| Label | Meaning in this note |
| --- | --- |
| `documented` | Official repository source, README, manifest, license file, or GitHub API value at the cited path/commit. |
| `environment_observed` | A fact read from the local checkout by file listing, counting, or source inspection. |
| `empirically_tested` | A command was run and its result observed. Only read-only scans/counts were run for this note; no render/export was run. |
| `unavailable` | The source is absent, the behavior was not executed, or no reliable value exists. |
| `operator_required` | A human decision, legal review, third-party permission, credential, or contract change is required. |

Verdicts (`adopt` / `adapt` / `skip`) are this report's analysis derived from the cited evidence; they are
not official statements from nexu-io or Open Design.

Pinned sources used for exact citations:

| Repository | Pin | Use |
| --- | --- | --- |
| `nexu-io/open-design` | `5898d2fe6b4fe3696dac5b813a52a2ddeabbff45` (`0.27.4`) | Local checkout; templates, prompts, design systems, export code |
| `nexu-io/html-video` | `ae9a8cd3a7ec07daaf36d91e5f8ae020f971b631` | GitHub tree + NOTICE/attribution |
| `nexu-io/openmotion` | `e71c2b6c21e99085bcd6e338b6f3af7a5b37a18c` | GitHub tree + brand-kit NOTICE |
| `nexu-io/motion-anything` | `2b780435564058d5bddf2f06e69122a3ac9c0a4c` | GitHub tree + recipes |
| `nexu-io/codex-slides` | `dbc2a5992e937760e9ce8e587e11729f970881cb` | GitHub tree + template catalog |
| `nexu-io/awesome-nano-banana-3-prompts` | `33542910e53a8970411f3f5deec666fdbc39a5e0` | GitHub tree + LICENSE/data |
| `nexu-io/banana3-live` | `8be2b211b9c46e62e7d63b894014f5dd141592d2` | GitHub tree; license check |
| `nexu-io/design` | `90d3d16ccc48cadbffea4258a263192945bbc8f7` | GitHub tree + token package metadata |

The organization inventory itself is in `OD-RECON/org-repos.md` (26 public repositories;
`open-design` is the only repository already adopted there for AMR/daemon contracts). This note does not
re-audit those AMR contracts; it audits reusable design artifacts and presets.

---

## 1. Executive findings

1. **The easiest high-value cover reuse is not `html-ppt`; it is the small static HTML poster/card
   set.** `design-templates/magazine-poster` is 8.5 KB of HTML, has no external URL, no script, and is
   Apache-2.0 by the repository default. It needs only a fixed canvas and a `media-compose` meta block to
   become a cover template. `design-templates/social-carousel` (3 × 1080×1080), `skills/poster-hero`
   (1080×1920), and `skills/card-xiaohongshu` (1080×1440) are also small, but use Google Fonts and the
   Tailwind CDN, so they need de-CDN work. `assets/frames` adds five self-contained device frames with no
   external requests. `[environment_observed]` paths:
   `design-templates/magazine-poster/example.html`,
   `design-templates/social-carousel/example.html`,
   `skills/poster-hero/example.html`,
   `skills/card-xiaohongshu/example.html`,
   `assets/frames/*.html`. URLs:
   <https://github.com/nexu-io/open-design/tree/5898d2fe6b4fe3696dac5b813a52a2ddeabbff45/design-templates/magazine-poster>,
   <https://github.com/nexu-io/open-design/tree/5898d2fe6b4fe3696dac5b813a52a2ddeabbff45/assets/frames>.

2. **The easiest high-value generation-preset reuse is `prompt-templates/`.** There are 106 JSON prompts
   (48 image, 58 video; 500 KB total), with per-item `source.repo` and `source.license` blocks. 44 carry
   `{argument name="…" default="…"}` slots, so a tiny resolver is enough. The licenses are mixed:
   72 CC-BY-4.0, 31 Apache-2.0, 1 MIT, and 2 marked only as "Original X post" (unclear; skip those).
   The repository's Apache-2.0 does **not** override the per-item licenses. `[environment_observed]`
   `prompt-templates/**/*.json`; `[documented]` README §License:
   <https://github.com/nexu-io/open-design/blob/5898d2fe6b4fe3696dac5b813a52a2ddeabbff45/README.md#L745-L747>.

3. **`html-ppt` is excellent for previewing and exporting decks, but it is not a cover template under the
   current compose CSP.** It is MIT (author lewis), 36 theme CSS files, 15 full-deck folders, a 37 KB
   zero-dependency runtime, and static HTML/CSS/JS. It loads webfonts from Google Fonts and optionally
   highlight.js/chart.js from CDNs. The compose pipeline forbids scripts and fonts
   (`script-src 'none'; font-src 'none'`), so `html-ppt` cannot be dropped into
   `trndsttr_media/templates/covers/` unchanged. `[documented]`
   `design-templates/html-ppt/README.md:1-12,219-233`;
   `[environment_observed]` `design-templates/html-ppt/assets/{base.css,fonts.css,runtime.js}`;
   compose CSP at `trndsttr-media/src/trndsttr_media/compose.py:39-42`.

4. **PPTX export from `html-ppt` is not an app-local capability.** Open Design exports PPTX by rendering
   each slide to an image and inserting it into PptxGenJS, one full-bleed image per slide; editable PPTX
   exists only in the Electron desktop path through the vendored `dom-to-pptx` 2.0.1 (MIT) bundle. The
   daemon CLI states that visual formats require the desktop runtime's bundled Chromium. The gateway can
   proxy the daemon export only when that renderer is available; the Android app should not promise a
   local PPTX export. `[documented]` `apps/daemon/src/deck-export.ts:153-186`,
   `apps/daemon/src/cli.ts:799-802`, `apps/desktop/vendor/dom-to-pptx/README.md`.

5. **Do not ship branded design-system packages as OPD Studio's own brand.** The catalog has 152
   `manifest.json` packages (the README says 151; drift observed), 0 package-level `LICENSE` files, and
   150 manifests whose `source.origin` is only "OpenDesign curated bundled fixture". Brand-referencing
   packages are explicitly aesthetic references, not official brand assets. The authored files are
   Apache-2.0, but brand names/trademarks and third-party upstream notices are not resolved by that
   license. `[documented]` `design-systems/README.md:131-140`;
   `[environment_observed]` `design-systems/*/manifest.json`;
   corroborated by `openmotion/library/brand-kits/NOTICE.md` at pin
   `e71c2b6c21e99085bcd6e338b6f3af7a5b37a18c`. Treat branded commercial use as `operator_required`
   (legal review), and prefer the token schema over the brand values.

6. **There is no mobile client to reuse.** `apps/` contains `closure`, `daemon`, `desktop`, `packaged`,
   `web`; `shells/` contains `terminal`. The web client is Next.js 16 / React 18 with 326 component
   entries and heavy dependencies (three.js, Excalidraw, Lexical, xterm); `packages/components` is 7 React
   DOM primitives (~41 KB of source, React 18 peer). Neither is Android/Kotlin code. The useful transfer
   is the deck/preview protocol, not the components. `[environment_observed]`
   `apps/`, `apps/web/package.json`, `packages/components/`.

7. **The proxy allowlist has a concrete preset/template gap.** The daemon's
   `GET /api/prompt-templates` deliberately strips the `prompt` field, and the full body is only on
   `GET /api/prompt-templates/:surface/:id`; the proxy table lists only `GET /prompt-templates`.
   Likewise `GET /api/design-templates` is listed, but `GET /api/design-templates/:id` and the example
   HTML route are not. To use the preset library through the gateway, either extend the allowlist or
   vendor the small JSON/template files with their license metadata. `[documented]`
   `apps/daemon/src/routes/static-resource.ts:548-572,869-890`;
   contract proxy table at `CONTRACT.md` appendix A (templates row).

---

## 2. Reuse matrix

`Weight` is the local checkout size or an API size, not an installed/runtime measurement unless stated.
`Headless/Android` describes whether the artifact can render in a headless Chromium or Android WebView
without a rewrite; `none` means not usable there as code.

| Candidate (repository / path / URL) | Artifact and integration use | Exact license | Weight / dependencies | Headless / Android | Verdict |
| --- | --- | --- | --- | --- | --- |
| `open-design/design-templates/html-ppt` <https://github.com/nexu-io/open-design/tree/5898d2fe6b4fe3696dac5b813a52a2ddeabbff45/design-templates/html-ppt> | Static HTML deck skill: 36 themes, 15 full-deck folders, 31 layouts, 47 animations, presenter runtime; use for Design preview and deck HTML export | **MIT** (own `LICENSE`, © 2026 lewis; upstream `lewislulu/html-ppt-skill`) | 8.6 MB folder; core runtime 37,082 B, base CSS 8,187 B; no npm deps; Google Fonts CDN | WebView: high for preview; headless Chromium: high; compose CSP: no (script/font) | **Adopt** for preview/HTML export; **adapt** themes for covers |
| `open-design/design-templates/html-ppt-zhangzara-*` (32 folders) <https://github.com/nexu-io/open-design/tree/5898d2fe6b4fe3696dac5b813a52a2ddeabbff45/design-templates/html-ppt-zhangzara-coral> | 32 single-file deck styles; extract a cover slide or reuse palette/typography | **MIT** (each folder's own `LICENSE`, © Zara Zhang; `upstream_license: MIT`, upstream `zarazhangrui/beautiful-html-templates`) | Each is a small HTML file (e.g. 35,688 B for `bold-poster`); Google Fonts; inline nav JS | WebView: high; headless: high; compose: no without stripping fonts/JS | **Adapt** one or two styles as covers; do not ship all 32 |
| `open-design/design-templates/guizang-ppt` <https://github.com/nexu-io/open-design/tree/5898d2fe6b4fe3696dac5b813a52a2ddeabbff45/design-templates/guizang-ppt> | Editorial magazine deck with WebGL fluid backgrounds; deck preview/reference | **MIT** (own `LICENSE`, © 2026 op7418; upstream `op7418/guizang-ppt-skill`) | 164 KB folder; WebGL/JS; external fonts likely; no build | WebView: medium (WebGL); headless: medium; compose: no | **Skip** for covers; optional deck style |
| `open-design/design-templates/magazine-poster` <https://github.com/nexu-io/open-design/tree/5898d2fe6b4fe3696dac5b813a52a2ddeabbff45/design-templates/magazine-poster> | Single-page editorial poster; direct cover candidate | **Apache-2.0** repository default; no own `LICENSE` file | 8,538 B HTML; no external URL, no script | Headless: high; WebView: high; compose: high after adding meta/fixed canvas | **Adapt first** for 16:9 covers |
| `open-design/design-templates/social-carousel` <https://github.com/nexu-io/open-design/tree/5898d2fe6b4fe3696dac5b813a52a2ddeabbff45/design-templates/social-carousel> | Three 1080×1080 cinematic cards; square cover or carousel | **Apache-2.0** default; no own `LICENSE` | 10,020 B HTML; no script; Google Fonts; `design_system.requires: true` | Headless: high with network fonts; WebView: high; compose: medium (fonts, fixed canvas) | **Adapt** for 1:1 covers |
| `open-design/skills/poster-hero` <https://github.com/nexu-io/open-design/tree/5898d2fe6b4fe3696dac5b813a52a2ddeabbff45/skills/poster-hero> | 1080×1920 marketing poster with QR placeholder; vertical cover | **Apache-2.0** default (`skills/README.md`); no own `LICENSE` | 5,744 B HTML; Tailwind CDN + Google Fonts; inline SVG QR | Headless: medium after de-CDN; WebView: medium; compose: no as-is | **Adapt** for 9:16 after extracting CSS |
| `open-design/skills/card-xiaohongshu` <https://github.com/nexu-io/open-design/tree/5898d2fe6b4fe3696dac5b813a52a2ddeabbff45/skills/card-xiaohongshu> | 1080×1440 3:4 knowledge cards; vertical cover | **Apache-2.0** default; no own `LICENSE` | 5,669 B HTML; Tailwind CDN + Google Fonts | Headless: medium; WebView: medium; compose: no as-is | **Adapt** for 3:4 covers |
| `open-design/skills/card-twitter`, `social-*-card` | 1600×900 and social quote cards | **Apache-2.0** default; no own `LICENSE` | 3.6–4.5 KB each; Tailwind CDN + Google Fonts | Same as above | **Optional adapt** for social covers |
| `open-design/assets/frames` <https://github.com/nexu-io/open-design/tree/5898d2fe6b4fe3696dac5b813a52a2ddeabbff45/assets/frames> | Five self-contained device frames (iPhone 15 Pro, Android Pixel, iPad Pro, MacBook, browser chrome); use as cover background/frame | **Apache-2.0** default; no own `LICENSE` | 20,636 B total; no external URL; inline SVG/CSS | WebView: high; headless: high; compose: medium (flatten iframe) | **Adopt** as decorative frame assets |
| `open-design/prompt-templates/` <https://github.com/nexu-io/open-design/tree/5898d2fe6b4fe3696dac5b813a52a2ddeabbff45/prompt-templates> | 106 image/video prompt presets; generation presets in Studio | **Mixed per item**: 72 CC-BY-4.0, 31 Apache-2.0, 1 MIT, 2 unclear ("Original X post") | 500 KB JSON; no runtime | Android/gateway: high (pure JSON) | **Adopt curated subset** with attribution |
| `open-design/design-systems/` | 152 design-system packages: `manifest.json`, `DESIGN.md`, `tokens.css`; use token schema/naming, maybe a neutral palette | **Apache-2.0** for repository-authored files; **no per-package license**; brand names/trademarks not granted; 150 generic provenance | 39 MB; no runtime (CSS tokens + prose) | Android: low direct (CSS); medium via converter; headless: high | **Adapt schema only**; skip branded values without legal review |
| `open-design/packages/components` | 7 React primitives (button, dialog, form controls, visually hidden, modal stack) | **Apache-2.0** repository | 40,768 B source; React 18 peer; CSS modules | Android: none; WebView: low (React) | **Skip code**; adapt focus/modal semantics |
| `open-design/apps/web` | Next.js desktop web client; 326 component entries; deck/preview runtime | **Apache-2.0** repository | 56 MB checkout; Next 16.2.6, React 18.3.1, three, Excalidraw, Lexical, xterm | Android: none; patterns only | **Skip code**; adapt deck protocol/preview guards |
| `open-design/apps/desktop` + `apps/daemon` | Electron Chromium capture and PPTX/PDF export; not an Android component | **Apache-2.0** repository; vendored `dom-to-pptx` **MIT 2.0.1** | Electron + bundled Chromium; `pptxgenjs`, `pdf-lib`; daemon CLI | Android: none; host-only | **Use through gateway/daemon**, do not port |
| `open-design/templates/deck-framework.html`, `templates/kami-deck.html` | Small deck scaffolds with print/export-friendly stage | **Apache-2.0** default | 10,279 B / 20,193 B | Headless: high; WebView: high | **Optional adapt** as simpler deck scaffold |
| `html-video` (23 templates) <https://github.com/nexu-io/html-video> | Animated 1920×1080 HTML video templates; opening/outro clips | **Apache-2.0** repo; per-template upstream notices (HyperFrames Apache, student-kit MIT, huashu MIT, frontend-slides MIT, originals Apache) | Repository API size 9.6 MB; Node/Remotion/React; `engine: hyperframes`; mp4/webm 30/60 fps, 4–6 s | Headless: host only (Node/Chromium/ffmpeg); Android: no | **Skip** for still covers; optional animated opener |
| `openmotion` <https://github.com/nexu-io/openmotion> | Full agentic video studio; 152-design-system brand-kit snapshot; templates/catalog | **Apache-2.0** repo; brand-kit `NOTICE.md` says brand references are not official; third-party notices | 18,832 paths; API size ~1 GB; Electron/Next/Studio; huge | Android: no; host only | **Skip**; too heavy, not a cover library |
| `motion-anything` <https://github.com/nexu-io/motion-anything> | 218 `recipe.motion.yaml` recipes (README claims 403); CSS/JS motion presets | **Apache-2.0** repo; per-recipe third-party runtimes (e.g. AnimXYZ) carry own licenses | Repo API size 36.6 MB; recipes often need runtime CSS/JS | WebView: medium for CSS-only; compose: only CSS subset (script CSP) | **Skip** for covers; optional later |
| `codex-slides` <https://github.com/nexu-io/codex-slides> | Image-native slide studio; 15 category templates/style blocks | **MIT** | Repo API size 25.6 MB; Next.js; image pipeline | Android: no; optional prompt taxonomy | **Skip runtime**; optional style-prompt reference |
| `awesome-nano-banana-3-prompts` <https://github.com/nexu-io/awesome-nano-banana-3-prompts> | 113 prompts with variables, en/zh copy | **CC-BY-4.0** in `LICENSE`; GitHub API reports `NOASSERTION` | 339 KB `data/prompts.json`; no runtime | Android/gateway: high | **Optional** second preset library; attribution required |
| `banana3-live` <https://github.com/nexu-io/banana3-live> | Prompt gallery site; 100 prompts | **No license file** (`license: none`) | Astro site; no runtime reuse | N/A | **Skip** (unclear license) |
| `design` <https://github.com/nexu-io/design> | Nexu React UI + tokens + Storybook | **No root license**; `packages/tokens/package.json` says `UNLICENSED` | 42 MB; React/Storybook | Android: none | **Skip** |
| `opengame`, `od-platform`, `od-harness`, `open-design-agent-plugins` | Game publishing, experimental platform, CI harness, MCP plugin | **Apache-2.0** (per organization inventory) | Not design-template assets | N/A | **Skip** for this scope |

Two related items are not cover assets but matter for license hygiene:
`design-templates/aster-atelier` (MIT, with `ASSET-SOURCES.md`) and
`design-templates/ib-pitch-book/references/attribution.md` show the expected per-asset attribution
pattern. `[environment_observed]` `design-templates/*/ASSET-SOURCES.md`,
`design-templates/ib-pitch-book/references/attribution.md`.

---

## 3. Cover templates: the concrete reuse path

### 3.1 What the local compose pipeline accepts

The existing cover composer is not a generic web screenshotter. It expects one HTML file with:

- a `<meta name="media-compose" content='{"title_width":…,"title_size":…,"min_title_size":…,
  "max_lines":…,"subtitle_size":…}'>` block; all five values are required and numeric checks are
  enforced;
- placeholders `{{WIDTH}}`, `{{HEIGHT}}`, `{{BACKGROUND}}`, `{{TITLE_PX}}`, `{{SUBTITLE_PX}}`,
  `{{TITLE_LINES}}`, `{{SUBTITLE}}`, `{{SUBTITLE_DISPLAY}}`, `{{CSP}}`;
- a strict CSP: `default-src 'none'; img-src data:; style-src 'unsafe-inline'; font-src 'none';
  script-src 'none'; connect-src 'none'; base-uri 'none'; form-action 'none'`;
- a background passed as a `data:image/...;base64,…` URI;
- a platform cover target that supplies exact width/height.

`[documented]` `trndsttr-media/src/trndsttr_media/compose.py:36-42,88-113,243-263,299-306,344-348`;
bundled examples `trndsttr-media/src/trndsttr_media/templates/covers/title-band.html` and `lower-third.html`.

The target sizes currently come from the platform profiles:

| Platform | Cover target |
| --- | --- |
| YouTube | 3840×2160 (16:9; minimum width 640) |
| Vimeo | 1920×1080 |
| TikTok | 1080×1920 (9:16) |
| X | 1080×1920 (9:16; dimensions marked as inference in the profile) |
| Pornhub | 640×360 |

`[documented]` `trndsttr-media/platforms/{youtube,vimeo,tiktok,x,pornhub}.json` (cover targets);
`[environment_observed]` values read from those profiles.

Consequences for reuse:

- A template that is a normal responsive web page must be given a fixed `WIDTH`/`HEIGHT` and a
  `media-compose` meta block. The composer does not infer layout from CSS.
- `script-src 'none'` rules out Tailwind CDN, deck navigation scripts, canvas FX, and runtime.js.
- `font-src 'none'` rules out Google Fonts, remote WOFF2, and inline `@font-face` data URLs unless the
  CSP is deliberately relaxed. The lowest-risk first step is system fonts.
- `img-src data:` means the background is inlined; remote hotlinked images are not available.
- `default-src 'none'` also blocks `<iframe>`; `assets/frames/*` use `?screen=` iframes, so a frame must
  be flattened into one document or captured separately before it can be a cover layer.

### 3.2 Ranked candidates

| Rank | Candidate | Why it is a good cover source | Adaptation work | Effort |
| --- | --- | --- | --- | --- |
| 1 | `design-templates/magazine-poster` | Zero external URLs, no script, editorial type hierarchy, 8.5 KB | Add `media-compose` meta, fixed width/height, replace responsive `max-width` with the target canvas, keep system serif/sans | Low |
| 2 | `assets/frames` | Self-contained device chrome; 20.6 KB total; no external assets | Flatten `?screen=` iframe into a single HTML or capture as a PNG layer; use as frame/background composition | Low–medium |
| 3 | `design-templates/social-carousel` | 1080×1080 cards with a strong series look; no script | Remove Google Fonts, fix one card at 1080×1080, add meta; design-system token dependency must be resolved | Medium |
| 4 | `skills/poster-hero` | 1080×1920 poster, QR placeholder, strong marketing look | Remove Tailwind CDN; either compile the used classes or rewrite to plain CSS; replace fonts; add meta | Medium |
| 5 | `skills/card-xiaohongshu` / `card-twitter` / `social-*-card` | Fixed 3:4, 16:9, and social aspect cards | Same de-CDN work as poster-hero; choose by target aspect | Medium |
| 6 | `html-ppt-zhangzara-bold-poster` | Strong 16:9 editorial look; one-file deck; MIT | Extract first slide, remove deck JS/fonts, inline CSS, add meta | Medium |
| 7 | `html-ppt` themes | 36 ready palettes/typography tokens | Copy theme variables into a small cover CSS; no HTML structure reuse | Low |
| 8 | `html-video/frame-bold-poster` | 1920×1080 animated poster | Requires HyperFrames/Node; output is video, not a still cover | Skip for covers |

### 3.3 Candidate notes

**`magazine-poster` (best first target).** The file is a single editorial page with a serif display
headline, an accent rule, a multi-column body, and a closing quote. It uses only CSS, no images and no
external URLs. `[environment_observed]` `design-templates/magazine-poster/example.html` (8,538 B);
grep for `http(s)://`, `<script>`, `@import`, `@font-face` returned no hits. Because it is responsive
(`max-width: 1180px`, `@media (max-width: 900px)`), the adapter must pin the canvas and decide which
columns survive at the target aspect. A YouTube 3840×2160 render and a TikTok 1080×1920 render are
different compositions; do not expect one CSS breakpoint to serve both.

**`social-carousel` (square cover).** Three 1080×1080 cards on a dark stage; each card has a number,
caption, brand mark, and loop affordance. It has no `<script>`, but imports Instrument Serif and IBM Plex
Mono from Google Fonts and declares `design_system.requires: true`. `[environment_observed]`
`design-templates/social-carousel/example.html` (10,020 B), `SKILL.md`. For a cover, extract one card,
replace the fonts with system stacks or bundle OFL fonts, and add the meta block. The “requires design
system” flag means the template expects the host to inject tokens; a standalone adaptation should
hard-code a small token set.

**`poster-hero` and the card skills (vertical/social covers).** These are small and visually complete,
but all use `<script src="https://cdn.tailwindcss.com">` plus Google Fonts. That script alone violates
`script-src 'none'`, and Tailwind classes are not meaningful without the CDN runtime. The practical path
is to render the example once, extract the computed styles for the used elements, or rewrite the markup
with the small set of CSS rules; do not ship the CDN script in a compose template. `poster-hero` is
1080×1920 with an inline SVG QR placeholder; `card-xiaohongshu` is 1080×1440; `card-twitter` is
1600×900. `[environment_observed]` `skills/{poster-hero,card-xiaohongshu,card-twitter}/example.html`.

**`assets/frames` (device chrome).** Five frames: iPhone 15 Pro 390×844, Android Pixel 412×900,
iPad Pro 1024×1366, MacBook 1440×900, browser chrome. The README explicitly requires no external assets,
inline SVG, and a `?screen=` query contract. That is excellent license hygiene, but the iframe contract
conflicts with `default-src 'none'`. For a cover, either flatten the frame plus a static screen into one
document or use the frame as a separately captured PNG layer. `[documented]`
`assets/frames/README.md`; `[environment_observed]` file sizes 2.7–5.7 KB, no external hosts.

**`html-ppt-zhangzara-bold-poster` (16:9 editorial cover).** A 35.7 KB single-file deck with Shrikhand,
Libre Baskerville, and Space Grotesk from Google Fonts and inline deck navigation. The first slide is a
good YouTube/Vimeo cover after removing the nav/runtime, replacing the fonts, and adding the compose
meta. The folder has its own MIT `LICENSE` (© Zara Zhang) and `upstream_license: MIT`; the upstream is
`zarazhangrui/beautiful-html-templates`. `[documented]`
`design-templates/html-ppt-zhangzara-bold-poster/{LICENSE,SKILL.md}`;
`[environment_observed]` `example.html` size and external font links.

**`image-poster` is not a render template.** It is an image-generation workflow: `SKILL.md` plus a
3.6 KB gallery card (`example.html`), no canvas layout. It is useful as a prompt/workflow reference, not
as a cover HTML. `[environment_observed]` `design-templates/image-poster/`.

**`html-video/frame-bold-poster` is a video, not a still.** It is a 1920×1080, 4–6 s HyperFrames
composition (`output.formats: [mp4, webm]`, 30/60 fps) with an external Google Fonts link and a
HyperFrames/Node runtime. It is not a cover template; it could become an animated cover only if the
platform accepted video covers, which the current profiles do not. `[documented]`
`html-video/templates/frame-bold-poster/template.html-video.yaml`;
`[environment_observed]` `source/index.html` head.

### 3.4 Recommended first cover set

1. Adapt `magazine-poster` into `templates/covers/editorial-band.html`: add the five `media-compose`
   parameters, pin the canvas to the target width/height, keep system fonts, and test one long CJK title
   plus one Latin title. This is the lowest-risk, highest-design-value candidate.
2. Add a `poster-hero`-style vertical variant only after extracting its Tailwind CSS; do not ship the CDN
   script. Use 1080×1920 for TikTok/X and 3840×2160 or 1920×1080 for YouTube/Vimeo.
3. Add `assets/frames` as a separate frame layer or flatten one frame into the editorial template for a
   “device in hand” cover.
4. Use `html-ppt` themes as a palette source: copy the theme variables into the cover CSS rather than
   embedding the deck runtime.
5. Do not add `html-ppt` to `templates/covers/` until the CSP and font issues are resolved; use it in the
   Design preview surface instead.

---

## 4. Prompt libraries as generation presets

### 4.1 Inventory

| Dimension | Value |
| --- | --- |
| JSON prompts | 106 total: 48 image, 58 video |
| Size | ~500 KB JSON; largest prompt 6,378 characters |
| Placeholders | 44 prompts with `{argument name="…" default="…"}`; 1 prompt mentions `REFERENCE_` |
| Target models | 46 `gpt-image-2`, 40 `seedance-2.0`, 18 `hyperframes-html`, 2 `seedream-5-pro` |
| Aspects | 60 `16:9`, 36 `1:1`, 5 `9:16`, 2 `3:4`, 2 `4:3`, 1 `2:3` |
| Source licenses | 72 CC-BY-4.0, 31 Apache-2.0, 1 MIT, 2 "Original X post" |
| Source repos | 36 `YouMind-OpenLab/awesome-gpt-image-2`, 36 `YouMind-OpenLab/awesome-seedance-2-prompts`, 18 `heygen-com/hyperframes`, 12 `nexu-io/open-design`, 1 `joeylee12629-star/open-design`, 1 `xiaoTN/zelda-style-image-prompt`, 2 `x.com` |

`[environment_observed]` `prompt-templates/**/*.json` (jq counts and grep). The daemon validates that
`id` matches the filename, `surface` matches the folder, prompt length is ≥ 20, and `source.repo` /
`source.license` exist: `[documented]` `apps/daemon/src/media/prompt-templates.ts:52-120`.

The 18 HyperFrames prompts are **not** AMR video prompts. Their `model` is `hyperframes-html`, and the
sample prompt tells the agent to run `npx hyperframes add …`, use HTML/CSS blocks, and build a 1920×1080
30 fps composition. Feeding them to an AMR video model would produce nonsense or be rejected.
`[environment_observed]` `prompt-templates/video/hyperframes-saas-product-promo-30s.json`.

### 4.2 Integration design

The minimum viable preset pipeline:

1. **Load and validate** the JSON files with the same checks as the daemon (id, surface, prompt length,
   source.repo, source.license). Keep `source` intact for display.
2. **Resolve variables**: replace `{argument name="X" default="Y"}` with user values; the default is the
   fallback. This is a small deterministic resolver, not a model call. Do not use a generic regex that
   also eats JSON braces inside the prompt; operate on the documented `{argument name=…}` pattern.
3. **Map model names**: `gpt-image-2` / `seedance-2.0` / `seedream-5-pro` are informational targets, not
   guaranteed AMR catalog IDs. Resolve against `GET /v1/amr/models?kind=image|video`; if the target is
   absent, show the prompt as a brief rather than sending an unsupported `model` field.
4. **Map references**: only one prompt uses `REFERENCE_`; if a prompt has reference placeholders, map
   them to the ordered `refAssetIds` and state the order in the UI. Do not silently drop reference
   instructions.
5. **Expose presets**: the current contract has no preset route. Either bundle a curated JSON asset in
   the APK (no secrets; attribution in the licences screen) or add a gateway-owned preset catalog route.
   A gateway route is better for updates and keeps prompt text out of client releases, but it is a
   contract change and therefore `operator_required` (owner approval).
6. **Attribute**: show `title`, `source.repo`, `source.license`, `source.author`, and `source.url`; for
   CC-BY-4.0, include the license link and indicate whether the prompt was modified (variables filled).

### 4.3 Proxy/allowlist gap

The daemon list endpoint intentionally removes the prompt body:

```ts
// apps/daemon/src/routes/static-resource.ts:869-874
res.json({ promptTemplates: templates.map(({ prompt: _prompt, ...rest }) => rest) });
```

The full body is only at `GET /api/prompt-templates/:surface/:id` (lines 880-890). The shared proxy table
lists only `GET /prompt-templates`, so a literal implementation of the table cannot fetch the prompt text.
The same pattern applies to design templates: the list is allowlisted, but the detail route
(`/api/design-templates/:id`, lines 562-572) and the example HTML route are not. Two clean options:

- extend the proxy allowlist with the detail routes and the example route, with the same read-only rules;
- or vendor the small JSON/HTML assets into the gateway/APK with their license metadata, and use the
  daemon only for listing.

Do not add a generic passthrough to work around this; it would violate the proxy's explicit allowlist
design.

Also note that the proxy's `GET /templates` maps to the daemon's `/api/templates`, which is the user's
saved **project** templates (snapshots of a project), not the rendering catalog. Rendering templates are
`/api/design-templates`; prompt presets are `/api/prompt-templates`. `[documented]`
`apps/daemon/src/routes/project/index.ts:5804-5812`.

### 4.4 Curated first set

Start with Apache-2.0 and MIT sources to avoid CC-BY attribution complexity in the first release:
`nexu-io/open-design` (12), `joeylee12629-star/open-design` (1), `xiaoTN/zelda-style-image-prompt` (1),
and the 18 HyperFrames prompts only as HTML-video references (not AMR). That yields 14 non-HyperFrames
prompts with simple licenses. Then add the 72 CC-BY-4.0 prompts with a visible attribution screen and a
license link. Exclude the 2 "Original X post" entries until permission is documented.

### 4.5 Other prompt libraries

- **`awesome-nano-banana-3-prompts`**: 113 prompts, 339 KB `data/prompts.json`, with `variables` and
  `en`/`zh` fields. The `LICENSE` file is CC-BY-4.0 (Copyright 2026 OpenDesign Lab & contributors), while
  the GitHub API reports `NOASSERTION`; the license text also includes a copyright/attribution removal
  request template. Treat the prompt text as CC-BY-4.0 with attribution; treat preview images as separate
  assets. Optional second library, not a replacement for the 106 prompts already in `open-design`.
  `[documented]` `LICENSE`, `data/prompts.json`; `[environment_observed]` 113 entries.
- **`banana3-live`**: no license file (`license: none`), so skip for shipping even though it is a prompt
  gallery. `[documented]` GitHub API license 404.
- **`codex-slides`**: MIT; `src/lib/templates.ts` defines 15 deck categories and style blocks (palette,
  font, density, `imageStyle`, `styleBlock`). Useful as a taxonomy for preset categories, not as a
  runtime. `[documented]` <https://github.com/nexu-io/codex-slides/blob/dbc2a5992e937760e9ce8e587e11729f970881cb/src/lib/templates.ts>.
- **`skills/brandkit`**: MIT (© 2026 Leonxlnx, upstream `Leonxlnx/taste-skill`); a 16.5 KB image prompt
  skill for brand-guideline boards. Optional prompt reference, not a cover template.
  `[documented]` `skills/brandkit/{LICENSE,SKILL.md}`.

---

## 5. `html-ppt` deep dive and export implications

### 5.1 What ships

| Item | Observed value |
| --- | --- |
| License | MIT, © 2026 lewis; own `LICENSE`; upstream `lewislulu/html-ppt-skill` |
| Themes | 36 CSS files under `assets/themes/` |
| Full decks | 15 folders under `templates/full-decks/` (README says 15; its showcase text says 14) |
| Layouts / animations | README documents 31 layouts and 47 animations (27 CSS + 20 canvas FX) |
| Runtime | `assets/runtime.js` 37,082 B, zero dependencies |
| Core CSS | `assets/base.css` 8,187 B; `assets/fonts.css` 889 B |
| Folder size | 8.6 MB including examples/previews |
| Fonts | Eight Google Fonts `@import` URLs in `assets/fonts.css`; no font binaries |
| Optional CDN | README says highlight.js and chart.js are optional CDNs; the default deck imports only fonts/base/theme/animations |

`[documented]` `design-templates/html-ppt/README.md:1-12,219-233`, `LICENSE`;
`[environment_observed]` counts, file sizes, `assets/fonts.css`, `templates/deck.html`.

Runtime behavior:

- `?preview=N` enters a locked single-slide mode with no chrome; good for thumbnails and for a WebView
  that displays one slide at a time.
- `#/N` deep-links to slide N.
- Keyboard/wheel/touch navigation; `S` opens a presenter window via `window.open` and syncs with
  `BroadcastChannel` + `localStorage`; `O` opens an overview grid; `T` cycles themes.
- Print CSS (`@media print`) makes all slides visible with `page-break-after: always` and hides chrome,
  so a browser print-to-PDF is a viable fallback.

`[environment_observed]` `assets/runtime.js:28-68,111-116,337,839-934`;
`assets/base.css:147-149`.

### 5.2 Android/WebView suitability

- **Preview: high.** The deck is static HTML/CSS/JS and works in a modern Android WebView. Use the
  gateway preview scope URL (or a bundled copy) and set the WebView to a 16:9 viewport; `?preview=N`
  gives a clean single slide for a thumbnail rail.
- **Deck controls: medium.** Keyboard navigation works if the WebView has focus, but a phone has no
  keyboard. The host can inject a small `postMessage` bridge like the web client's `od:slide` protocol
  (next/prev/first/last/go) instead of relying on touch gestures. The web client's `srcdoc.ts` documents
  this protocol and a `od:deck-ready` / `od:slide-state` handshake. `[documented]`
  `apps/web/src/runtime/srcdoc.ts:11-16,1013-1034`.
- **Presenter mode: low/no.** `S` uses `window.open` and `BroadcastChannel`; a single-activity Compose app
  has no natural second window, and two WebViews do not share the expected presenter UX. Disable or
  intercept `S`; do not advertise presenter mode on the phone.
- **Fonts: medium.** The deck loads eight Google Fonts; offline use needs bundled OFL fonts or a system
  font fallback. The font licenses are not the MIT template license; if binaries are bundled, include the
  OFL notices. `[documented]` `assets/fonts.css`; `[operator_required]` font license review.
- **Canvas FX: medium.** 20 canvas effects are JS modules; they work in WebView but cost CPU/battery and
  are not available under the compose CSP. Keep them for preview, not for server-side cover rendering.
- **CSP: mismatch.** `html-ppt` is not a compose template as-is: it needs `script-src` for runtime/animations
  and `font-src` for Google Fonts; compose uses `script-src 'none'` and `font-src 'none'`. `[documented]`
  `design-templates/html-ppt/templates/deck.html`; `trndsttr-media/src/trndsttr_media/compose.py:39-42`.

### 5.3 Export paths and implications

| Path | What happens | Consequence |
| --- | --- | --- |
| OD `od export --format html` | Standalone HTML; works in a headless daemon | Safe headless export; no fonts bundled unless the user inlines them |
| OD `od export --format pdf/image/pptx` | Visual formats rasterize through the desktop runtime's bundled Chromium | Requires the Electron desktop renderer/sidecar; not headless; gateway must gate on capability |
| OD PPTX (default) | One full-bleed image per slide; 16:9 or authored aspect; `pptxgenjs`; 13.333 in width | Pixel-perfect but not editable; large files; no text selection |
| OD PPTX (editable) | Electron injects vendored `dom-to-pptx` 2.0.1 (MIT) into the render window | Desktop-only; fidelity depends on DOM/CSS; not available in the APK |
| `html-ppt/scripts/render.sh` | Playwright 1.60 managed Chromium; viewport 1920×1080; `#/N`; 4 s wait; `npx playwright install chromium` | Host-side, Node/npx and a downloaded Chromium; not a Python/uv gateway dependency; not Android |
| Browser print / Android `PrintManager` | `@media print` shows all slides; page breaks | Useful fallback for PDF, but not the same as OD's screenshot pipeline; font/CJK and page-size behavior must be tested |
| APK local PPTX | No local converter in the app | Do not promise; route to gateway/daemon or omit the format |

`[documented]` `apps/daemon/src/cli.ts:799-802,1248-1251`,
`apps/daemon/src/deck-export.ts:153-186`, `apps/desktop/vendor/dom-to-pptx/README.md`,
`design-templates/html-ppt/scripts/render.sh`, `apps/web/src/runtime/exports.ts:1-12`.

Two export-quality caveats:

- The daemon CLI comment says vector `printToPDF` drops CJK glyphs in the packaged runtime, so PDF uses
  the raster `/export/pdf-image` path. `html-ppt` decks with Chinese text should use the raster path.
  `[documented]` `apps/daemon/src/cli.ts:860-866`.
- `html-ppt` uses gradients, canvas FX, and viewport-relative sizing (`100vw/100vh`); a screenshot-based
  PPTX preserves the look but cannot be edited, and an editable DOM-to-PPTX conversion may not reproduce
  every effect. Test one representative deck before offering editable PPTX. `[documented]`
  `design-templates/html-ppt/assets/base.css:46-61`; `[unavailable]` no round-trip test was run.

### 5.4 Recommendation

- **Adopt `html-ppt`** as the Design surface's HTML deck preview and as the source of deck HTML export.
- **Adapt its themes** (36 CSS variable files) into cover-template palettes; do not embed the runtime in
  a cover.
- **Do not adopt** presenter mode on Android; expose next/prev/first/last via a host bridge.
- **Do not implement PPTX in the APK.** Call gateway `/v1/od/projects/{id}/export` and show the format
  only when `/v1/status` reports a usable OD renderer; otherwise offer HTML/ZIP and any existing MP4.
- **Do not use `render.sh` in the gateway**: it requires Node/npx and Playwright's managed Chromium. If a
  headless deck renderer is needed, reuse the host Chromium already used by `compose.py` or delegate to
  the daemon.

---

## 6. Client components and design-system tokens

### 6.1 Web/mobile client components

There is no mobile/native client in `open-design`:

- `apps/`: `closure`, `daemon`, `desktop`, `packaged`, `web`; `shells/`: `terminal`.
- `apps/web`: Next.js 16.2.6 + React 18.3.1, 326 entries under `src/components`, heavy dependencies
  (`three`, `@excalidraw/excalidraw`, `lexical`, `@xterm/xterm`, `jspdf`, `dompurify`).
- `packages/components`: 7 primitives (button, dialog, input/select/textarea, visually hidden, modal
  stack), 40,768 B of source, React 18 peer, CSS modules.
- `apps/desktop`: Electron; deck capture at a 1920×1080 stage (2× capture on retina); PPTX/PDF export.
- `design-templates/mobile-app` and `mobile-onboarding` are **HTML prototypes**, not an Android client;
  `skills/imagegen-frontend-mobile` is a prompt skill.

`[environment_observed]` `apps/`, `apps/web/package.json`, `packages/components/src/*`,
`apps/desktop/src/main/deck-capture.ts:133-143`, `design-templates/mobile-app/`.

What is worth transferring:

- The **deck message protocol** (`od:slide` with `next|prev|first|last|go`, `od:deck-ready`,
  `od:slide-state`) is a small, testable contract for the APK WebView. It avoids relying on keyboard
  focus and gives the Compose host a slide counter. `[documented]` `apps/web/src/runtime/srcdoc.ts:11-16`.
- The **preview sandbox rules**: iframe sandbox without `allow-same-origin`, CSP `sandbox allow-scripts`,
  redirect/self-refresh guards, and no host API exposure. The APK should keep the same posture in its
  WebView (`javaScriptEnabled`, no file access, block navigation, allow only the preview scope origin).
  `[documented]` `apps/web/src/runtime/srcdoc.ts` preview guards; contract appendix A preview scope rules.
- The **modal/focus semantics** in `packages/components` (focus restoration, modal stack) are good
  Compose `Dialog`/focus-requester behavior references, but not code to port. `[environment_observed]`
  `packages/components/src/{dialog,modal-stack}.tsx`.

Do not embed the Next.js app in a WebView: 56 MB of source, 326 components, three.js/Excalidraw/Lexical,
and a desktop-first layout are the wrong weight for the APK. The app already has native Compose modules.

### 6.2 Design-system inventory and provenance

| Item | Observed value |
| --- | --- |
| Package directories | 153 under `design-systems/`, including `_schema` (152 with `manifest.json`) |
| README claim | 151 packages (drift: 152 manifests observed) |
| Required files | `manifest.json`, `DESIGN.md`, `tokens.css` (rich packages add components/previews/evidence) |
| Size | 39 MB |
| Package-level licenses | 0 `LICENSE` files under `design-systems/*/` |
| Evidence files | 151 `source/evidence.md` |
| Manifest provenance | 150 `"type":"bundled","origin":"OpenDesign curated bundled fixture"`; 1 Cloudflare Kumo (MIT at pinned commit); 1 Tom Modern (MIT) |
| Upstream credits in README | VoltAgent/awesome-design-md (MIT), bergside/awesome-design-skills, tw93/kami (MIT), Tom-Opencart/tom-modern-html-style-rule (MIT) |
| Brand caveat | README: brand-referencing packages are aesthetic inspirations, not official assets; Openmotion brand-kit NOTICE repeats this |

`[environment_observed]` `find design-systems -name manifest.json | wc -l`, `find ... -name LICENSE`,
`jq '.source'`; `[documented]` `design-systems/README.md:131-140`,
`design-systems/apple/manifest.json`, `design-systems/apple/tokens.css:1-30`,
`openmotion/library/brand-kits/NOTICE.md` at pin `e71c2b6c21e99085bcd6e338b6f3af7a5b37a18c`.

**License verdict.** The repository's Apache-2.0 covers the authored `DESIGN.md`, `tokens.css`, and
manifest files as repository content. It does **not** grant rights to the named brands' trademarks,
logos, proprietary fonts, or official design systems; the packages explicitly describe themselves as
inspired references. There are no per-package license files to confirm third-party terms. The 150
generic-provenance packages are therefore "Apache-2.0 repository content with unresolved brand-name
rights", not "brand-cleared assets". Commercial use of a branded package as OPD Studio's own brand is
`operator_required` (legal review); shipping a package's CSS verbatim with the brand name in the app is
not advisable.

**What is reusable without brand risk:**

- The **token schema and naming**: `--bg`, `--surface`, `--fg`, `--fg-2`, `--muted`, `--border`,
  `--accent`, `--accent-hover`, `--accent-on`, `--danger`, `--radius-*`, `--space-*`, `--font-*`,
  `--motion-*`. Map these to Compose `ColorScheme`, `Shapes`, `Typography`, and a `Dimens` object.
- The **semantic role split** (surface ladder, fg ramp, accent family, focus ring, motion durations) is a
  better guide than copying any single brand's hex values.
- Neutral/own-brand packages: prefer `agentic`, `bold`, `editorial`, or a package with explicit upstream
  MIT provenance; avoid Apple/Airbnb/BMW/Binance/etc. as the app's own identity.

### 6.3 Android mapping sketch

| CSS token | Compose target | Note |
| --- | --- | --- |
| `--bg`, `--surface`, `--surface-2` | `ColorScheme.background`, `surface`, `surfaceVariant` | Keep light/dark pairs |
| `--fg`, `--fg-2`, `--muted` | `onBackground`, `onSurface`, `onSurfaceVariant` | Check contrast at 4.5:1 |
| `--accent`, `--accent-hover`, `--accent-on` | `primary`, `primaryContainer`, `onPrimary` | Dynamic color may override; brand fallback only |
| `--radius-sm/md/lg/pill` | `Shapes.small/medium/large` | Pill is not a Material shape; use `RoundedCornerShape(50%)` |
| `--space-1…12` | `Dimens` spacing scale | Preserve the 4/8 dp rhythm |
| `--font-sans/display/mono` | `Typography` families | Bundle only OFL fonts; otherwise system |
| `--motion-fast/base` | `MotionScheme`/tween durations | Respect reduced motion |

`[documented]` token names from `design-systems/apple/tokens.css`, `design-systems/*/tokens.css`;
`[analysis]` mapping is a recommendation, not an implemented converter.

---

## 7. Other nexu-io repositories

### 7.1 `html-video` (Apache-2.0; mixed template notices)

- 23 template folders under `templates/` (each with `template.html-video.yaml`, `source/index.html`,
  `SKILL.md`, preview). `[environment_observed]` tree count.
- `templates/NOTICE.md` records: 8 templates forked from `heygen-com/hyperframes` (Apache-2.0), 1 from
  `nateherkai/hyperframes-student-kit` (MIT), 3 from `alchaincyf/huashu-design` (MIT), 3 from
  `zarazhangrui/frontend-slides` (MIT), plus original Apache-2.0 templates. Each YAML has an
  `assets_attribution` block. `[documented]` `NOTICE.md`, `ATTRIBUTIONS.md`.
- Runtime: `engine: hyperframes`, output `mp4`/`webm`, 1920×1080 default, 30/60 fps, 4–6 s; top-level
  `package.json` uses Remotion/React; rendering needs Node + Chromium + ffmpeg. Not an Android or
  Python-gateway dependency. `[documented]` template YAML, `package.json`.
- **Verdict:** skip for still covers. Optional for an animated opener/outro if the pipeline later accepts
  video assets; check per-template notices before shipping.

### 7.2 `openmotion` (Apache-2.0; brand-kit caveats)

- 18,832 paths; API size `1,005,340` KB (~1 GB); 11,522 paths under `library/`, 1,270 under `templates/`.
  `[documented]` GitHub tree/API.
- `library/brand-kits/NOTICE.md` says the catalogue adapts 152 design-system packages from OpenDesign at
  commit `59e4f2ae…`; brand references are not official assets; GSAP and other third-party notices are
  preserved; fonts use recorded stacks/local fallbacks, no proprietary binaries. `[documented]`
  `openmotion/library/brand-kits/NOTICE.md`.
- **Verdict:** skip. It is a full Electron/Next video studio, not a cover library; the brand-kit snapshot
  is useful as corroboration of the design-system licensing caveat, not as an app dependency.

### 7.3 `motion-anything` (Apache-2.0; per-recipe third-party)

- 218 `recipe.motion.yaml` files observed; README claims 403 recipes. Recipes cover CSS, JS, canvas,
  WebGL; sample `xyz-fade-up` depends on `@animxyz/core` (~100 KB) and notes not to ship the core for one
  effect. `[documented]` README; `[environment_observed]` tree and sample YAML.
- The repository is Apache-2.0, but recipes can carry third-party runtime licenses; there is no root
  NOTICE (404), and `app/data/reicon-LICENSE.txt` shows asset-level licensing. `[documented]` GitHub tree.
- **Verdict:** skip for covers. Only a CSS-only subset could fit the compose CSP; the JS/canvas recipes
  are WebView-only and need per-recipe license review.

### 7.4 `codex-slides` (MIT)

- 15 deck categories / style blocks in `src/lib/templates.ts`: category, audience, visual grammar,
  palette, font, density, image style, and a `styleBlock` prompt. `[documented]` file at pin
  `dbc2a599…`.
- Next.js/image-native pipeline; PPTX/PDF export; not an Android component. `[documented]` README.
- **Verdict:** skip runtime; optional prompt-taxonomy reference for preset categories.

### 7.5 `awesome-nano-banana-3-prompts`, `banana3-live`, `design`

- `awesome-nano-banana-3-prompts`: CC-BY-4.0; 113 prompts with variables/en/zh; optional. `[documented]`
  `LICENSE`, `data/prompts.json`.
- `banana3-live`: no license; skip. `[documented]` GitHub API license 404.
- `design`: no root license; `packages/tokens` `UNLICENSED`; skip. `[documented]`
  `packages/tokens/package.json`.

### 7.6 `opengame`, `od-platform`, `od-harness`, `open-design-agent-plugins`

All are Apache-2.0 per the organization inventory. They are game publishing, an experimental platform
shell, CI governance, and an MCP plugin distribution respectively; none provides cover templates or a
prompt library for this app. `[documented]` organization inventory
`OD-RECON/org-repos.md`; skip for this scope.

---

## 8. License and attribution rules for the app

### 8.1 What the root Apache-2.0 does and does not cover

- It covers repository-authored code and docs. It does **not** relicense folders with their own
  `LICENSE`: 36 template folders are MIT (32 zhangzara, `html-ppt`, `guizang-ppt`, `aster-atelier`,
  `last30days`). `[environment_observed]` `design-templates/*/LICENSE`.
- It does **not** override per-item prompt licenses; 72 prompt files are CC-BY-4.0. `[environment_observed]`
  `prompt-templates/**/*.json`.
- It does **not** cover Google Fonts, remote images, device trademarks, or third-party template assets.
  `[documented]` `design-templates/html-ppt/assets/fonts.css`; external host scan: 234
  `fonts.googleapis.com`, 55 `fonts.gstatic.com`, plus finance/brand image hosts in demo templates.
  `[environment_observed]` grep over `design-templates/**/*.html|css|js`.
- It does **not** resolve brand rights in `design-systems/`; the packages are aesthetic references.
  `[documented]` `design-systems/README.md:131-140`; `openmotion/library/brand-kits/NOTICE.md`.

### 8.2 Exact obligations to implement

| License | Obligation in the app | Suggested surface |
| --- | --- | --- |
| Apache-2.0 | Include the license text; preserve NOTICE/attribution; state changes | Licences screen; repository `NOTICE` for adapted templates |
| MIT | Include copyright + permission notice | Licences screen per template/prompt/font |
| CC-BY-4.0 | Credit the author, link the license, indicate changes (e.g. variables filled) | Preset detail; Licences screen |
| OFL (fonts) | Include the OFL text and reserved font names if bundling | Font notices; avoid bundling unless offline is required |
| Brand/trademark | No endorsement claim; do not use brand logos as the app's identity | Use neutral/own brand; legal review for any branded package |

### 8.3 Unclear or missing licenses (do not ship without a decision)

- The 2 prompt files whose `source.license` is only `"Original X post"`: no license grant; skip.
- `banana3-live`: no license file; skip.
- `nexu-io/design`: no root license; token package `UNLICENSED`; skip.
- The 150 design-system packages with `source.origin` only "OpenDesign curated bundled fixture": no
  per-package license; brand names/trademarks unresolved; use the schema, not the brand values.
- Prompt preview images: `previewImageUrl` often points to remote hosts; the prompt text license does not
  automatically cover the image. Only 11 local JPGs and 1 `.preview.png` are in the checkout; even those
  need provenance review. `[environment_observed]` `assets/prompt-templates/`, `prompt-templates/`.
- `html-video`/`openmotion`/`motion-anything` third-party notices: read each template/recipe notice; do
  not rely on the root Apache-2.0.

---

## 9. Concrete integration recommendations

### 9.1 Gateway

1. **Cover templates:** adapt `magazine-poster` first into
   `trndsttr-media/src/trndsttr_media/templates/covers/editorial-band.html`; add the required
   `media-compose` meta and fixed canvas. Add a vertical variant from `poster-hero` only after extracting
   its CSS. `GET /v1/compose/templates` will list them automatically via
   `available_templates()`. `[documented]` `compose.py:63-66`.
2. **Presets:** vendor a curated subset of `prompt-templates` JSON with a small resolver, or add a
   gateway-owned preset route. Preserve `source` metadata. Do not serve HyperFrames prompts as AMR video
   presets.
3. **Proxy gap:** either add `GET /prompt-templates/:surface/:id` and `GET /design-templates/:id` /
   example routes to the allowlist, or vendor the assets. A generic passthrough is not acceptable.
4. **Export capability:** expose whether the OD desktop renderer is available (from `/v1/status` or a
   probe) and hide PPTX/PDF/PNG export when it is not. Standalone HTML export is headless-safe; visual
   formats are not.
5. **Attribution:** serve preset/template `source` metadata in the API response so the app can render the
   licence screen without a second lookup.

### 9.2 Android app

1. **Design surface:** preview decks in a sandboxed WebView using the gateway preview scope; support
   `?preview=N` for thumbnails and a `postMessage` bridge for next/prev/first/last. Do not enable
   presenter mode.
2. **Export:** offer HTML always; offer PDF/PPTX only when the gateway reports a usable OD renderer. A
   local `PrintManager` PDF is a fallback, not a replacement for the OD export. Do not claim local PPTX.
3. **Covers:** the Studio cover composer uses the gateway's `/v1/compose/templates` and
   `/v1/compose/cover`; no template code needs to ship in the APK.
4. **Design system:** keep dynamic color + own brand fallback; map a small token schema into Compose.
   Do not ship Apple/Airbnb/etc. brand packages as the app's identity.
5. **Licences screen:** list every adapted template/prompt/font with author, source URL, license, and
   modification note. This is a requirement for CC-BY prompts and MIT/Apache templates.

### 9.3 Contract changes that need the owner (not applied here)

- Add preset DTO/route (or explicitly allow the APK to bundle presets).
- Add prompt-template detail and design-template detail/example routes to the proxy allowlist.
- Add an export-capability field to `/v1/status` (e.g. `openDesign.renderer: "desktop"|"headless"|"none"`).
- Decide whether `compose` accepts a font policy (`font-src` relaxation) or remains system-font only.

These are listed as `operator_required`; this note does not modify `CONTRACT.md`.

### 9.4 Recommended checks (not run in this audit)

- Render each adopted cover at 3840×2160, 1920×1080, 1080×1920, and 640×360; verify CJK title fitting,
  max lines, and subtitle truncation.
- Render `html-ppt` with a 12-slide Chinese deck at 1920×1080 and capture all slides; verify fonts, canvas
  FX, and print CSS.
- Export one deck to screenshot PPTX and (desktop only) editable PPTX; compare slide count, aspect, and
  text editability.
- Test WebView offline with bundled fonts; test with font scale 2.0 and landscape.
- Verify the proxy allowlist against every route the app calls; no generic passthrough.

---

## 10. Evidence index and gaps

### 10.1 Primary paths

- Cover composer and templates: `trndsttr-media/src/trndsttr_media/compose.py`;
  `trndsttr-media/src/trndsttr_media/templates/covers/{title-band,lower-third}.html`;
  `trndsttr-media/platforms/{youtube,vimeo,tiktok,x,pornhub}.json`.
- Open Design templates: `design-templates/html-ppt/`, `design-templates/html-ppt-zhangzara-*/`,
  `design-templates/magazine-poster/`, `design-templates/social-carousel/`,
  `design-templates/image-poster/`, `skills/poster-hero/`, `skills/card-xiaohongshu/`,
  `skills/card-twitter/`, `assets/frames/`.
- Prompt registry: `prompt-templates/{image,video}/*.json`,
  `apps/daemon/src/media/prompt-templates.ts`,
  `apps/daemon/src/routes/static-resource.ts:869-890`.
- Design systems: `design-systems/*/manifest.json`, `design-systems/*/tokens.css`,
  `design-systems/README.md:131-140`.
- Client/export: `packages/components/`, `apps/web/package.json`,
  `apps/web/src/runtime/srcdoc.ts`, `apps/daemon/src/deck-export.ts`,
  `apps/daemon/src/cli.ts:799-802`, `apps/desktop/vendor/dom-to-pptx/README.md`.
- Other repos: `html-video/templates/NOTICE.md`, `html-video/ATTRIBUTIONS.md`,
  `openmotion/library/brand-kits/NOTICE.md`, `motion-anything/recipes/`,
  `codex-slides/src/lib/templates.ts`.

### 10.2 Gaps and unavailable items

- No render, export, or PPTX round-trip was executed; all performance/quality claims are source-based.
- No AMR model call was made; preset-to-model compatibility is a mapping recommendation, not a tested
  guarantee.
- No legal review was performed; brand/trademark and CC-BY obligations need the owner.
- No font-license audit was performed for the eight Google Fonts families; only the CSS URLs were read.
- No remote-image license audit was performed for template demo images; external hosts are listed as a
  risk, not cleared.
- Private repositories and `nexu-io/vela` remain `unavailable`; this note does not rely on them.
- The exact export file sizes/timings for `html-ppt` decks are `unavailable` because nothing was rendered.

---

## Appendix A: counts observed

| Metric | Value | Label |
| --- | --- | --- |
| `design-templates` entries | 116 (115 directories + `AGENTS.md`) | `environment_observed` |
| Templates with a declared `od.mode` | 109 (53 deck, 50 prototype — 49 bare plus 1 quoted `"prototype"`; 2 template, 2 video, 1 image, 1 audio); 6 directories have no standard mode | `environment_observed` |
| Templates with their own `LICENSE` | 36, all MIT | `environment_observed` |
| `design-systems` manifests | 152 (153 directories including `_schema`) | `environment_observed` |
| `design-systems` package-level `LICENSE` files | 0 | `environment_observed` |
| Prompt JSON files | 106 (48 image, 58 video) | `environment_observed` |
| Prompt licenses | 72 CC-BY-4.0, 31 Apache-2.0, 1 MIT, 2 unclear | `environment_observed` |
| `html-ppt` themes / full decks | 36 / 15 | `environment_observed`; README documents 36/15/31/47 |
| `html-ppt` runtime / base CSS | 37,082 B / 8,187 B | `environment_observed` |
| `assets/frames` total | 20,636 B across 5 frames | `environment_observed` |
| `packages/components` source | 40,768 B across 13 files | `environment_observed` |
| `apps/web` component entries | 326 | `environment_observed` |
| `html-video` templates | 23 | `environment_observed` |
| `motion-anything` recipe YAMLs | 218 (README claims 403) | `environment_observed` |
| `awesome-nano-banana-3-prompts` data | `prompts.json` 339,300 B, 113 entries | `environment_observed` |
