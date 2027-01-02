# Security policy

OPD Studio is an Android app plus a host-side gateway, `opdgw`; OPD Code is a standalone Android app
with [a threat model of its own](#opd-code). All are pre-1.0 and only `main`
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
| Device tokens | gateway stores a SHA-256 hash; the phone stores one token per paired gateway, each AES-GCM sealed by an Android Keystore key | a token is full API access to that gateway |
| Open Design keys ([standalone mode](#standalone-mode) only) | the phone, any number of them, each AES-GCM sealed by an Android Keystore key | each spends its workspace's balance |
| [Sign-ins to other services](#sign-ins-to-other-services) (GitHub, Google Drive, YouTube and others) | the phone, one file encrypted under an Android Keystore key | each can post, push or read in the person's name |
| Pairing codes | gateway data directory, 8 digits, 10 minutes, single use | a code mints a device token |
| User media and provenance | gateway data directory | private content and its generation history |
| Open Design projects and runs | the daemon on the host | the operator's design work and session secrets |

### Trust boundaries

1. **Phone → gateway.** The app is treated as an untrusted client that holds one bearer token for this gateway. The
   gateway enforces authorization, body caps, the paid-call cap, the confirmation gate and the
   disclosure gate server-side, so a modified app cannot exceed them.
2. **Gateway → providers and daemon.** Provider credentials never cross boundary 1. Standalone mode has
   no gateway and is [described on its own](#standalone-mode). The Open Design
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
- In standalone mode: a key reaching a log, another host, another app or a file outside the sealed store.
- With several accounts: one account's secret being sent to another's service, or paid work being sent under a
  key other than the one it was confirmed with.
- Reaching provider credentials, the data directory, or files outside it from the phone.
- Path traversal, symlink escape, or scope confusion in assets and previews.
- SSRF or header smuggling through the Open Design proxy or the allowlist.
- Spending money without the confirmation gate or past the daily cap.
- Publishing or sharing a synthetic asset without the acknowledgement gate.
- A [sign-in to another service](#sign-ins-to-other-services) reaching a log, a file outside the sealed store, a WebView, a
  generated program, the model, or any server but its own; or another app ending or taking over a sign-in.
- In OPD Code: the model changing something on GitHub or Google Drive, or first looking into Drive, without the question.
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

## Standalone mode

Without a gateway the phone calls Open Design Cloud itself. It then holds provider credentials: the
workspace API keys the person pasted, as many as they added. None of the gateway's server-side limits apply here. The cost
confirmation and the disclosure step are enforced by the app alone, and there is no daily cap beyond the
account's own balance.

How the keys are protected:

- **At rest** each key and each device token is sealed on its own with AES-256-GCM, by a key that never
  leaves the Android Keystore. They are in no backup and no device transfer. One that can no longer be opened
  is removed, the app says so, and the others stay.
- **Beside the sealed key**, in plain text, are the account's name, the last four characters of the key and
  the first eight hex digits of its SHA-256. The four characters are its default name. The digits tell a key
  that is already saved, and mark the jobs and files made with it. Together they are far too little to find a
  key by. The app refuses a saved key as an account name.
- **In memory** only the secret of the account in use is kept, as a plain string, and it is dropped before
  another account's is opened. A key that is not in use but still has generations running is opened for each
  request that asks after them and not kept. The renaming check opens the saved keys for that moment. The key screen drops its copy once the key is
  accepted and never writes it to the saved instance state. With the key shown in plain text the screen is
  kept out of screenshots.
- **From the clipboard** a key is read only when the person taps **Paste the key**. The app never asks for the
  Open Design password; signing in happens in the browser.
- **In transit** it goes in the `Authorization` header to `https://amr-link.open-design.ai` and nowhere
  else. Redirects are never followed with it. The public catalogue, upload targets and result files are
  fetched without it. TLS uses the system's certificate authorities; the certificate is not pinned.
- **Elsewhere** it is in no URL, log, error text, job, provenance record or `toString()`. An answer that
  repeats it is cleaned before it is shown.
- Image loading and media players get a client that reads this app's files and can reach no network.
- Every client belongs to one account and can only get that account's secret, also right after switching.
- A paid request whose answer got lost is repeated under its own key only. If that key was removed, the job ends
  with advice to check the usage. Work Open Design had already accepted is only asked after, with the key in use.
- The address can be changed in a debug build only, and only to this phone's loopback. In a release build
  the override is a constant empty string.

What someone with the unlocked phone can do: generate media at the owner's expense under any saved key, and open, share or
delete the files in Library. The app never shows a stored key again, so they cannot read or copy it from
a screen. On a rooted phone, or with a debug build, they can read it from memory. After losing a phone,
delete every key that was on it in the Cloud Console, and revoke the phone on each gateway; that ends them
everywhere.

**Remove**, in Settings → Accounts, deletes that account from the phone: its sealed secret, name, last four
characters and address. It asks no server, so a key keeps working until it is deleted in the Cloud Console,
and a device token until the gateway revokes it. It does not delete files or jobs, which keep the eight digits
that mark their key, and it does not stop work Open Design is already doing.

Generated files and their prompts are stored unencrypted in the app's private storage, protected by the
app sandbox and the phone's own disk encryption. Removing a key does not delete them; uninstalling the
app does. A shared file is copied to the app's cache and the chosen app gets a read grant for that one file.

## Sign-ins to other services

Both apps can hold sign-ins of the person's own: GitHub and Google Drive, and in OPD Studio the platforms it
publishes on. `:core:connect` keeps and uses them. No gateway is involved, and none ever sees them.

- **At rest** they are one file, encrypted as a whole with AES-256-GCM by a key that never leaves the Android
  Keystore: tokens, account names and the app registrations the person typed in. It is in no backup and no
  device transfer. If that key is lost, the person signs in again.
- **Signing in** with Google, X, TikTok and Mastodon happens in the browser. The app never sees that password.
  The page comes back to a port on `127.0.0.1` that is open only while the sign-in waits. The answer has to carry
  the random `state` of this sign-in, and the code in it is worth nothing without the PKCE verifier, which never
  leaves the app. Any other request gets a `404` and does not end the sign-in.
- **Typed secrets** (tokens, app passwords, PeerTube's password) are hidden while typing and never kept in the state Android
  saves for a screen. PeerTube's password is exchanged for a token and not stored; Bluesky's app password is stored, because its sessions end.
- **In transit** each goes to its own service only, over HTTPS. Redirects are never followed with it; a file behind a
  redirect is fetched without it. An upload address that a platform names is used only when it is the platform's own; for
  Bluesky that is the server that holds the account. The person's own server, for Mastodon and PeerTube, must be `https://`.
- **Elsewhere** it is in no log, error text, screen or `toString()`. An answer that repeats it is cleaned first.
- **Scopes** are kept to what the app does. Drive is `drive.readonly` and `drive.file`: the app reads what the person
  opens and changes only its own files.
- **`gh`** is GitHub's own tool, built by `tools/gh/build.sh` from the published source of a fixed version, whose
  checksum the script checks. It runs as a program of the app, without a shell and without git. During a sign-in
  it writes the token to a new private folder, which is deleted right after. Later it gets the token in its
  environment, which other apps cannot read.
- **Sign out** deletes the sign-in from the phone. A sign-in made in the browser is also taken back at the service, if the
  service can be reached; Google's only when neither Drive nor YouTube is connected any more. For the others the app links to the page
  where access is managed.
- **What was published** (title, link and how far an upload got) is kept in a second file, encrypted the same way. A post whose answer
  was lost is looked for, or the person is told to look; the app does not post it a second time by itself.

What someone with the unlocked phone can do: post, push and read under every connected account. The app never shows a
stored token again. After losing a phone, end the sessions at the services.

## Voice typing

Both apps can turn speech into text in their prompts. This happens on the phone.

- **The microphone** is on only between a tap on the button and the end of that dictation: another tap, typing, sending,
  leaving the app, or half a minute without words. Android asks for the permission the first time, and shows its own sign
  while it is on. The sound is held in memory, and neither stored nor sent.
- **The text** lands in the prompt and goes where the prompt goes, once the person sends it.
- **The languages** are files from Hugging Face, fetched over HTTPS when the person adds one. The app carries the size and
  SHA-256 of every file and opens none that differs. Hugging Face learns the phone's address and which file was asked for.
- **The library** that reads them is built by `tools/tinyasr/build.sh` from one fixed commit of TinyASR's published source.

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

## OPD Code

OPD Code (`:coder`) has no gateway. It holds provider keys on the phone, sends requests straight to the
providers, and runs web pages and programs that a model wrote. The sections above are about OPD Studio.

### What is protected

| Asset | Where it lives | Protection |
| --- | --- | --- |
| Provider keys | `keys.json` in the app's private storage | AES-256-GCM under a non-exportable Android Keystore key that only this app uses; the screen shows the last four characters |
| Search keys (Parallel, Exa, Brave, Tavily) | `search-keys.json` in the app's private storage | sealed like the provider keys; each goes only to its own service |
| Sign-ins to GitHub and Google Drive | one encrypted file in the app's private storage | [as in OPD Studio](#sign-ins-to-other-services) |
| The key that signs the app, only if the person adds it to [let the app change itself](docs/OWN_CODE.md) | Android Keystore | not exportable: this app and every version built from changed source can sign with it, none can read it; removable in Settings |
| Projects, chats and pictures | the app's private storage | app sandbox; not in backups or device transfer; they leave only through an export, share, push or save the person starts or allows (in Settings, everything is allowed by default), or as part of a request to the chosen provider |

### Who is not trusted

1. **Generated and imported pages and programs.** They run scripts, Python included, in a WebView without a JavaScript bridge, file or
   content access, cookies, pop-ups or service workers. Every project has its own origin under `.invalid`.
   A content policy and the request filter both limit the network to the project's files and seven script
   and font hosts. "Always allow everything" in Settings, which is on by default, opens it to any public `https://` address for every
   project that is not blocked in its menu; with it off, "Allow network access" does so per project. Neither reaches
   the local network. Leaving the page asks first. Keys are never in the WebView's process or reach.
2. **The model.** Its tools reach the project's folder and read-only bundled references, and GitHub and Google Drive
   while the person has connected them. It never sees a token. `gh` commands are sorted by a list (`GhRules`): what
   only looks runs, what changes something runs too, or is shown to the person first when "Always allow everything" is off, and everything unknown is refused, as
   are commands about sign-ins, keys and secrets, files of the phone, other hosts, and filters that could read the
   environment. Pushing, saving to Drive and the first look into Drive in a request follow the same setting. What it reads there is part of the chat and goes
   to the model's provider. A text on GitHub or in Drive can try to instruct the model; by default nothing but the refusals above stands against that,
   and with the setting off the question before each change does.
   Web search is on by default and does not ask. A query is written by the model and goes to the search service, so it can carry
   something from the chat or the project there, also when a page or a file talked the model into it. What pages say comes back
   into the chat marked as information, which a page can still try to get around. Searching can be switched off in Settings.
   With GitHub connected and the signing key added, it can also change this app. A change goes to a branch of its own in the
   public repository, is built there without any secret, and reaches the phone only when the person presses Install and then agrees
   to Android's question. An installed change runs with everything the app holds, provider keys included, so a text that talked the
   model into one is stopped by the person and by nothing else. The commit behind each version is linked under Settings, Change this app.
   A skill is different from a page: the model is told to follow it. One from the store was written by a stranger, so the app shows all of its
   text before it is added, never updates it by itself, and says what "Always allow everything" means for it. Nobody checks these texts, and reading
   one is the only protection against a bad one. A skill brings no code of its own into the app: its files are text that the model may read.
   Paths are normalised and then checked against the real location, so `..`, absolute paths and links
   cannot leave the project. Every request that changes files leaves a version to go back to.
3. **Imported zips.** Names are checked like the model's paths; files, total size and count are limited
   while unpacking, not by what the archive claims.
4. **The network and the address the person typed.** A key goes only to its own base address and, to ask for usage or to search the web with an omp pass, to the same server. Redirects are
   never followed. `http://` works only for this phone and private networks, checked by name before and by
   the connected address after connecting, and before any header is written. Changing a key's server asks
   for the key again. Provider messages are stripped of anything like a key before they are shown.

### Known limits

- The network security configuration permits cleartext, because Android cannot express "private addresses
  only" there. The rule above is enforced in code (`HostRule`, `HttpStack`) and tested.
- On a local network without TLS, others on that network can read the key and the traffic.
- With a script host allowed, a page can send what is in the page to that host as part of a request. A page
  knows only its own project.
- A rooted or instrumented phone, a debug build and a malicious keyboard are out of scope. A key is read
  into memory for the duration of a request.
- The clipboard is read only when the person presses "Paste a copied key". A key whose provider is not certain is not
  sent anywhere until the person has chosen one.
- Python and npm packages come from cdn.jsdelivr.net and esm.sh when a program needs them.
- The app does not limit spending. It pauses after 40 steps; set a limit at the provider.

## Known open items

- **Folder-import root allowlist.** The gateway forwards any POSIX absolute folder path to the
  daemon; there is no configurable list of permitted import roots yet.
- **Outbound URL policy.** The gateway does not restrict which URLs the daemon fetches for brand
  and asset imports; current daemon releases block private addresses for those fetches themselves.
- **Refusing plain HTTP outside loopback.** There is no `--allow-http` switch yet: a LAN bind with
  `--tls off` warns and serves anyway. The app does not use such a gateway: it refuses to pair
  over plain `http://` with anything but loopback or the emulator's host, and gives a stored
  pairing of that kind no client.
