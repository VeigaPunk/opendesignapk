# Browser verification: preview capabilities, SSE and the repository page

Run on 2026-12-13 from the repository at base `f99a282`, in the operator's Chromium 155 through the
Kimi WebBridge extension (real, logged-in browser; the repository is private and rendered in that
session). Every claim below names the URL that was loaded and the screenshot or exact string that was
observed. Screenshots are in this run's scratch directory under `tmp/bv/shots/`.

No secret, pairing code or capability token is reproduced here: the 43-character preview scope is
written as `<scope>` and the device bearer is only referred to by the route that issued it.

## Harness

- Gateway, from this checkout: `uv sync --frozen`, then
  `uv run opdgw serve --host 127.0.0.1 --port 8891 --data-dir <scratch>/data
  --od-url http://127.0.0.1:8893` — plain HTTP on loopback.
  `GET http://127.0.0.1:8891/v1/health` →
  `{"ok":true,"name":"OPD Studio","version":"0.1.0","tls":false}`.
- Open Design stand-in on `127.0.0.1:8893` (loopback only): it serves
  `/api/projects/verify/raw/index.html` with the probe page and answers `404` elsewhere. No daemon
  account, no cloud call, no credits. Its request log shows the gateway reading
  `GET /api/projects/verify/raw/index.html`, so the preview passed through the proxy's real raw path.
- A device bearer was minted once with `POST /v1/pair` against this throwaway gateway, used only to
  mint one preview capability (`POST /v1/od/projects/verify/preview-scope` with
  `{"entry":"index.html"}`) and to drive the SSE harness. It is not recorded.
- Capability URL, exact shape:
  `http://127.0.0.1:8891/v1/od/preview/<scope>/index.html`.

## 1. The capability page renders and runs inline script

Screenshot `tmp/bv/shots/01-capability-page.png`. Page state read from `window.__probe`:

| Check | Observed |
| --- | --- |
| Document renders | heading `gateway preview capability probe` and the JSON report visible in the screenshot |
| Inline script runs | `"inlineScriptRan": true` |
| `document` prototype intact | `"documentProto": "HTMLDocument"`, `"documentProtoIsHTMLDocument": true` |
| Sandbox is real | `self.origin` → `"null"` in the page and in `window.__probe.origin` |
| JS errors | `"errors": []` |

The browser's own network record lists
`GET http://127.0.0.1:8891/v1/od/preview/<scope>/index.html` → `200`, `text/html`.

## 2. Response headers on that page

`curl -sS -D - -o /dev/null "<capability url>"` returned:

```
HTTP/1.1 200 OK
cache-control: no-store
x-content-type-options: nosniff
referrer-policy: no-referrer
content-security-policy: sandbox allow-scripts; connect-src http: https:
content-type: text/html
```

`grep -ci set-cookie` on the same headers → `0`; `grep -ci access-control` → `0`. The preview
capability really is cookieless and sends no CORS grant.

## 3. What the sandboxed page can and cannot reach

The probe page attempted four connections. The browser reported exactly two structured
`securitypolicyviolation` events (read from `window.__probe.violations`):

```
{"directive":"connect-src","effective":"connect-src",
 "blockedURI":"ws://127.0.0.1:8891/v1/events","disposition":"enforce"}
{"directive":"connect-src","effective":"connect-src",
 "blockedURI":"wss://127.0.0.1:8891/v1/events","disposition":"enforce"}
```

- `new WebSocket("ws://127.0.0.1:8891/v1/events")` and
  `new WebSocket("wss://127.0.0.1:8891/v1/events")` were both refused by `connect-src`; the JS
  sockets ended `"error": true, "readyState": 3` (CLOSED) and no WebSocket request appears in the
  browser's network record. A different scheme (`ws:`/`wss:` versus the allowed `http:`) and a
  `wss:` endpoint are both unreachable.
- `fetch("http://127.0.0.1:8891/v1/health")` was **not** a CSP violation and left the page: the
  browser's network record lists `GET http://127.0.0.1:8891/v1/health`. The promise rejected with
  `"resolved": false, "error": "TypeError: Failed to fetch"` because the response carries no CORS
  header and the sandboxed origin is `null`; the gateway itself answers `200` (health above). CSP
  permitted the request before any CORS decision, which is the point being checked.
- `fetch("http://127.0.0.1:8892/sse.html")` behaved the same way (request listed, same
  `TypeError: Failed to fetch`), so the allowed `http:` source is scheme-wide rather than host-pinned.

## 4. SSE from a real browser

Why a same-origin facade is needed: `GET /v1/events` requires the device bearer and the gateway sends
no CORS headers, while a sandboxed page has origin `null`; `EventSource` cannot set an
`Authorization` header. Observed from the capability page itself:
`new EventSource("http://127.0.0.1:8891/v1/events")` left the page (the browser's network record
lists `GET http://127.0.0.1:8891/v1/events`) and then closed with
`{"readyState":2,"errors":1,"opened":0}` and no CSP violation — a browser page cannot authenticate
that stream.

The stream was therefore consumed by a probe page at `http://127.0.0.1:8892/sse.html`, served by a
loopback facade that forwards only `/v1/events` and `/v1/media/probe` to `127.0.0.1:8891` and adds the
throwaway bearer server-side. The gateway was not modified; the bytes the page parsed are the
gateway's. Screenshot `tmp/bv/shots/02-sse-probe.png`; state read from `window.__sse`:

- `pageOrigin` `http://127.0.0.1:8892`; `eventSourceUrl` `http://127.0.0.1:8892/v1/events` — same
  origin.
- `openedAt` `2026-12-13T18:40:51.949Z`; `readyState` `1`.
- Events in arrival order:
  1. `ping`, data `{}`, at `18:40:51.949Z`
  2. `job`, `media.probe`, status `running`, at `18:40:53.205Z`
  3. `job`, same job, status `running`, progress `{"phase":"probe","fraction":0.1}`
  4. `job`, same job, status `succeeded`, result `format_name: "wav"`, `duration: 1.0`,
     `size: 16078`, audio `pcm_s16le`, 8000 Hz, mono, at `18:40:53.225Z`
  5. `ping`, data `{}`, at `18:41:06.945Z` — 15.0 s after the first ping, matching the gateway's
     keepalive interval
- `probeJob`: `POST /v1/media/probe` → `202` with the same job id.
- `errors`: `[]`.

The job was a free probe (`ffprobe`) of a 1-second 440 Hz WAV uploaded through `POST /v1/assets`; no
provider was called and nothing was charged.

## 5. Repository pages in the logged-in browser

`https://github.com/VeigaPunk/opdapk` — screenshot `tmp/bv/shots/03b-github-repo-top.png`:

- The README tab is present and the rendered README begins `OPD Studio`; scrolled content in
  `tmp/bv/shots/03-github-repo.png`.
- The About pane reads exactly `No description, website, or topics provided.` and lists Readme,
  Contributing and Security policy; there is no licence line or licence badge.
- The root file list shows `.github/workflows`, `app`, `core`, `docs`, `evidence`, `feature`,
  `gateway`, `gradle`, `research`, `.gitignore`, `CONTRACT.md`, `CONTRIBUTING.md`, `NOTICE`,
  `README.md`, `SECURITY.md`, `build.gradle.kts`, `gradle.properties`, `gradlew`, `gradlew.bat`,
  `settings.gradle.kts` — no `LICENSE` entry.
- The rendered README's "Licences" section states: `There is no LICENSE file: the owner has not
  chosen one, so the first-party code is all rights reserved for now. NOTICE is not a licence.`

`https://github.com/VeigaPunk/opdapk/blob/main/NOTICE` — screenshot
`tmp/bv/shots/04-github-notice.png`. The rendered file begins `# Third-party notices` and its
line 7 reads: `**This is not a licence for this project.** The project has no \`LICENSE\` file yet;
the owner has not chosen one, so the first-party code remains all rights reserved. Nothing here
grants rights to it.`

CI, `https://github.com/VeigaPunk/opdapk/actions/workflows/gateway.yml`: `3 workflow runs`, all
`failed: gateway`. The two newest:

- Run #3 `https://github.com/VeigaPunk/opdapk/actions/runs/49136443332` (commit `9770787`) —
  screenshot `tmp/bv/shots/05-run-3-annotation.png`. The page shows `Annotations`, `2 errors`,
  the title `trndsttr-media is too old` and the body: `../trndsttr-media/src/trndsttr_media is
  missing generate.py compose.py clients/amr.py. The gateway needs all of these modules:
  generate.py compose.py clients/amr.py clients/vimeo.py clients/webbridge.py upload.py. Push the
  current trndsttr-media checkout, or set the TRNDSTTR_MEDIA_REF repository variable to a branch
  that has them.`
- Run #2 `https://github.com/VeigaPunk/opdapk/actions/runs/49136003714` (commit `36d4b97`) —
  screenshot `tmp/bv/shots/06-run-2-annotation.png`; the same `Annotations`, `2 errors`,
  `trndsttr-media is too old` text.

The third run, #1 `49064598033`, failed earlier and differently: `Unable to resolve action
astral-sh/setup-uv@v10, unable to find version v10`. It is recorded because the workflow list shows
three failures, not two.

## Gaps

- The exact Chrome console sentence for the CSP block was not captured: the chosen tool exposes
  one-shot CDP commands and no console event channel. The structured `securitypolicyviolation`
  report (directive, effective directive, blocked URI, disposition) plus the socket's `error` and
  CLOSE state are the observed artifacts. The console text itself is unverified here.
- The bridge's own screenshot writer failed on every path with `function not implemented`;
  screenshots were taken with CDP `Page.captureScreenshot` on the same tab and decoded to PNG. They
  are real renders, not reconstructions.
- Response headers are observed with `curl` against the same capability URL. The browser-side
  network capture available through this tool returns request headers and the response body but not
  response headers; the browser did load the page (`200`, `text/html`).
- SSE had to be consumed through the loopback same-origin facade described above because the gateway
  is bearer-only and sends no CORS headers. The app's own native client path is not exercised here,
  and no claim is made about WebView behaviour.
- The preview project came from a local Open Design stand-in; the real daemon's renderer, exports and
  paid media routes are outside this pass.
- The operator's Chromium had exited before the pass and was relaunched with its Default profile; the
  extension reattached. Tabs opened for this pass share one group, and no pre-existing tab was
  closed.
