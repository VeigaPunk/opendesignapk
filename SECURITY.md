# Security policy

OPD Studio is an Android app plus a host-side gateway, `opdgw`. Both are pre-1.0 and only `main`
is supported: there are no maintained release branches, and a fix lands on `main`.

## Reporting a vulnerability

**Do not open a public issue, pull request or discussion for a security problem.**

Use GitHub's private vulnerability reporting on this repository: **Security → Advisories → Report
a vulnerability**. That opens a private advisory visible only to the maintainer. If the form is
unavailable, open a minimal public issue that asks for a private channel and contains no details
of the problem.

A report is most useful with:

- the commit you tested (`git rev-parse HEAD`) and the app version from **Settings**;
- the deployment: loopback or LAN bind, TLS on or off, Android version and device or emulator;
- the steps that reproduce it, the impact you believe it has, and which trust boundary it crosses;
- logs with tokens, pairing codes, host paths and media content removed.

You can expect an acknowledgement when the report is read, an assessment of severity, and a fix or
a reasoned refusal. There is no bug bounty. Please allow 90 days before disclosing publicly, or
less if a fix ships sooner.

## Threat model

### Assets

| Asset | Where it lives | Why it matters |
| --- | --- | --- |
| Provider credentials (`AMR_API_KEY`, `OD_API_TOKEN`, `VIMEO_ACCESS_TOKEN`, `YOUTUBE_ACCESS_TOKEN`) | gateway environment only | they spend money and act as the operator |
| Device tokens | gateway stores a SHA-256 hash; the phone stores the token AES-GCM sealed by an Android Keystore key | a token is full API access to that gateway |
| Pairing codes | gateway data directory, 8 digits, 10 minutes, single use | a code mints a device token |
| User media and provenance | gateway data directory | private content and its generation history |
| Open Design projects and runs | the daemon on the host | the operator's design work and session secrets |

### Trust boundaries

1. **Phone → gateway.** The app is treated as an untrusted client that holds one bearer token. The
   gateway enforces authorization, body caps, the paid-call cap, the confirmation gate and the
   disclosure gate server-side, so a modified app cannot exceed them.
2. **Gateway → providers and daemon.** Provider credentials never cross boundary 1. The Open Design
   proxy forwards only allowlisted routes, strips `Authorization`, `Cookie`, `Origin` and `Range`,
   and scrubs host paths and session secrets from JSON and event streams. A daemon URL that is not
   loopback must be `https://`, since every proxied request carries `OD_API_TOKEN`.
3. **Host → phone for previews.** A sandboxed `WebView` or `iframe` cannot send a bearer, so previews
   use short-lived, project-bound capabilities (32 random bytes, 30 minutes, 256 live).
4. **Browser → local gateway.** The gateway binds loopback by default; a LAN bind is an explicit
   choice and comes by default with self-signed TLS whose leaf the app pins from the pairing QR.
   `--tls off` and a plain-HTTP pairing URL only warn (`fp=none`, nothing to pin).

### Assumptions

- The host machine and its user account are trusted. Someone who can read the gateway's environment
  or its data directory already has the operator's authority.
- One operator, one gateway, one phone at a time, on a network the operator controls.
- Open Design runs as a separate program with its own threat model; `opdgw` treats it as a local
  service that may be hostile or broken and validates what it forwards.

### In scope

- Bypassing the bearer, the device list, or token revocation.
- Reaching provider credentials, the data directory, or files outside it from the phone.
- Path traversal, symlink escape, or scope confusion in assets and previews.
- SSRF or header smuggling through the Open Design proxy or the allowlist.
- Spending money without the confirmation gate or past the daily cap.
- Publishing or sharing a synthetic asset without the acknowledgement gate.
- Pairing-code guessing, replay, or a code that outlives its window.
- Leaking a token, host path or session secret into a job, asset provenance, log or event stream.
- In the app: a deep link, share intent or external URL that performs an action the user did not
  ask for.

### Out of scope

- Behaviour of AMR, the platforms (YouTube, Vimeo, TikTok, X, Pornhub) or the Open Design daemon
  itself. Report those to their projects; we will pass on anything we confirm.
- Denial of service by someone who already holds a device token or the host account.
- Content policy, copyright and the licensing of generated media or third-party design assets.
- The fact that a debug build of the app is debuggable, or that an unlocked, rooted device can be
  instrumented; use a release build on a device you trust.
- Social engineering, and anything that needs the operator's password or physical unlocked device.

## Hardening already in place

`README.md` (§ Security) and `gateway/README.md` (§ Security model) list the controls: loopback
default, per-device tokens stored as hashes and compared in constant time, certificate pinning,
Keystore-sealed tokens, body and stream caps, traversal-proofed asset and preview paths, an
allowlisted daemon proxy, and server-side paid and disclosure gates. `docs/ARCHITECTURE.md`
(§ Security posture) describes the app side. In addition:

- A non-loopback Open Design daemon URL must be `https://`; `http://` is accepted only for
  `localhost` or a loopback address.
- Preview paths and export-manifest names refuse drive letters, absolute paths, backslashes and
  `.`/`..` segments before anything is forwarded to the daemon.
- `/v1/pair` and `/v1/devices` answers carry `Cache-Control: no-store` and `X-Content-Type-Options: nosniff`.
- Pairing failures are capped per client address (five a minute, then `429`) and across all
  addresses (20 a minute, then `429` for every caller until the window clears).
- Token values an upstream echoes back into a job, a proxied answer or an event stream are
  replaced with `[redacted]`.

## Known open items

- **Folder-import root allowlist.** The gateway forwards any POSIX absolute folder path to the
  daemon; there is no configurable list of permitted import roots yet.
- **Outbound URL policy.** The gateway does not restrict which URLs the daemon fetches for brand
  and asset imports; current daemon releases block private addresses for those fetches themselves.
- **Refusing plain HTTP outside loopback.** There is no `--allow-http` switch yet: a LAN bind with
  `--tls off` warns and serves anyway. The app does not use such a gateway: it refuses to pair
  over plain `http://` with anything but loopback or the emulator's host, and gives a stored
  pairing of that kind no client.
