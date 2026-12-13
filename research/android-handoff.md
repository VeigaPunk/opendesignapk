# Android share-intent handoff and platform disclosure entry points

Research note for OPD Studio. Scope: the native Android handoff of a finished video from the
device to the YouTube, TikTok, X and Vimeo apps, plus the web-only Pornhub path. It covers package
names, activities where a source exists, `ACTION_SEND` MIME types, extras, URI-permission
requirements, what the receiving app does with the shared video, and exactly where each platform's
synthetic/AI disclosure appears so `DisclosureAckSheet` can name it without inventing a control.

Date: 2026-12-11. All web sources were read on that date.

**No device test was run for this note.** No emulator was attached during this work. Items marked
`[environment_observed]` are quoted from runs already recorded in the trndsttr-media repository and were not
re-executed here. `[empirically_tested]` is therefore empty. Any claim that a specific app version
accepts a share, or that a specific disclosure control exists in the Android app, remains
`[operator_required]` until checked on a signed-in device.

## Evidence labels

| Label | Meaning in this note |
| --- | --- |
| `[documented]` | An official platform, vendor, Android or app-help source states it. The URL and access date are in the source table, and the local path/line range is given where the claim is also encoded in this repository. |
| `[environment_observed]` | A run in a concrete environment (emulator, ADB, installed app) recorded it. The command context and the local path/line range are given. Not re-run for this note. |
| `[empirically_tested]` | An end-to-end action performed and observed by the author of this note. None in this note. |
| `[unavailable]` | No public official contract documents it. Treat as unknown; do not encode it as a platform guarantee. Public decompiled manifests and community reports are named as leads, not promoted to documentation. |
| `[operator_required]` | A signed-in human on a real device/account must confirm or perform it; the code cannot establish it. |
| `[INFERENCE]` | A conclusion reasoned from the cited facts, not directly observed. |

Public decompiled manifests are not official documentation. Where one is cited, the official status
is `[unavailable]`, and the manifest is only a lead for a runtime check.

## 1. Bottom line

| Platform | Android target | Official `ACTION_SEND` contract | Synthetic/AI disclosure entry | Confidence |
| --- | --- | --- | --- | --- |
| YouTube | `com.google.android.youtube` | None found. Public manifest shows an upload shell, but a recorded emulator run resolved no YouTube SEND handler for `video/*`. | YouTube Studio: **Attributes → AI use**. Main YouTube app: **Details → Show more**, then the AI/altered-content control; exact label varies. | Low-medium; runtime probe mandatory. |
| TikTok | `com.zhiliaoapp.musically` and `com.ss.android.ugc.trill` | Yes: official Share Kit docs describe `ACTION_SEND`/`ACTION_SEND_MULTIPLE`, `EXTRA_STREAM`, `video/mp4`/`video/*`, read grant, and both package names. | Post screen: **More options … → AI-generated content** (video); **Post settings → AI-generated content** (photo). | High for the intent shape; medium for raw-intent behavior and limits. |
| X | `com.twitter.android` | None found. Community reports say the package accepts a shared video, but the component name has changed repeatedly and is not a public API. | Composer: **flag icon → Content disclosure → Made with AI** (reported UI, not in X Help). API field `made_with_ai` is documented. | Low-medium; runtime probe mandatory. |
| Vimeo | `com.vimeo.android.videoapp` | None found. No evidence that the Android app registers a `video/*` SEND target; the documented upload path is inside the app. | Web video settings: **Content → Includes AI-generated content that appears real → Audio and/or Visuals**. Android app control undocumented. | Unknown; do not assert. |
| Pornhub | None asserted | Not applicable. No official Android upload app/target found. | Logged-in web upload form: AI-generated content self-declaration. Exact label unpublished. | High that the route is web-only; exact form label `[operator_required]`. |

Five rules follow from the evidence:

1. **TikTok is the only platform here with an official external-share contract.** Use its documented
   intent shape as the model for the cross-platform sender, but do not assume the other apps copy it.
2. **YouTube must be probed, not assumed.** The public manifest evidence and the recorded emulator
   observation disagree. A pinned YouTube intent that resolves nowhere is a broken share button; the
   app must query first and fall back.
3. **X and Vimeo have no official share-intent documentation.** A package-level intent may work, but
   the safe default is a runtime query plus the system chooser, never a hard-coded component.
4. **`EXTRA_TITLE` is not video metadata.** Android documents it as the `ACTION_CHOOSER` dialog
   title. None of these apps is documented to read it as a title; TikTok's documented share path
   does not mention a caption extra at all. Do not promise metadata prefill from the share intent.
5. **A native share cannot set the platform's disclosure.** The disclosure happens inside the
   receiving app or its web uploader. `DisclosureAckSheet` can record the user's acknowledgment and
  show the exact path, but the APK cannot verify the platform control. The gateway's
  `ackDisclosure` is a gate, not proof: on API surfaces it can set the documented field, and on
  WebBridge it can drive the UI, but the acknowledgment alone does not prove the platform state.

## 2. Common Android mechanics

### 2.1 Intent shape

The minimum correct single-video intent is:

```kotlin
val uri: Uri = /* FileProvider or MediaStore content:// URI */
val send = Intent(Intent.ACTION_SEND).apply {
    type = "video/mp4"                    // or the actual ContentResolver type
    putExtra(Intent.EXTRA_STREAM, uri)    // Uri, never a String path
    clipData = ClipData.newUri(contentResolver, "video", uri)
    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
startActivity(Intent.createChooser(send, "Share video"))
```

For several videos, use `ACTION_SEND_MULTIPLE` and an `ArrayList<Uri>` in `EXTRA_STREAM`, with a
multi-item `ClipData`. `[documented]` Android's "Send simple data" guide and the `Intent` reference
give this shape and the MIME table (`video/*` receivers, `video/mp4` senders). The `Intent`
reference also says the URI in `EXTRA_STREAM` is a `content:` URI used with `ACTION_SEND`, and that
`EXTRA_TITLE` is a dialog title for `ACTION_CHOOSER`, not target metadata.

Do not send a `file://` URI. Android's file-sharing guide explicitly recommends against
`Uri.fromFile()`: it requires the receiver to hold storage permission and fails on important
targets. Use a `content://` URI from `FileProvider` or `MediaStore`. `[documented]`

### 2.2 URI grants

The read grant is the part most likely to fail silently. The rules:

| Requirement | Native APK | ADB shell (`am start`) |
| --- | --- | --- |
| URI scheme | `content://` from `FileProvider` or `MediaStore` | `content://` MediaStore URI |
| Read permission | `FLAG_GRANT_READ_URI_PERMISSION` | `--grant-read-uri-permission` |
| Grant carrier | Put the same URI in `ClipData` **and** `EXTRA_STREAM`; the grant applies to `data` and `ClipData` | The command sets the flag, but `am` has no ClipData argument; the extra alone is not a grant carrier |
| Per-package grant | `context.grantUriPermission(pkg, uri, FLAG_GRANT_READ_URI_PERMISSION)` when targeting one package explicitly; TikTok's docs show this for both of its packages | Not available from the shell command; rely on the target's media permission or the flag |
| Lifetime | Temporary; ends when the receiving task stack finishes | Same |
| Storage permission | Do not assume the receiver has `READ_EXTERNAL_STORAGE`/`READ_MEDIA_VIDEO`; the URI grant is the contract | Same; MediaStore URIs may still be readable by apps that hold media permission |

`[documented]` Android's `Intent` reference says that as of Jelly Bean the data can be supplied
through `setClipData()` so `FLAG_GRANT_READ_URI_PERMISSION` can grant `content:` URIs, and that if
no `ClipData` is set it is copied from `EXTRA_TEXT`/`EXTRA_STREAM` when calling
`Context.startActivity(Intent)`. AOSP confirms the copy in
`Intent.migrateExtraStreamToClipData()` and the call from `Activity`/`Instrumentation` before the
activity start. Android's file-sharing guide describes the temporary grant and `FileProvider`.

This gives a native APK two correct options:

- **Explicit:** set `ClipData` yourself and add the flag. This is the most predictable, works with
  the system Sharesheet and with a pinned package, and makes the grant independent of the
  `Context.startActivity` migration.
- **Implicit:** rely on `Context.startActivity` to migrate `EXTRA_STREAM` into `ClipData`. This is
  documented for `startActivity`, but it is less obvious in review and does not help a shell-issued
  intent.

The ADB path is different. `am start --grant-read-uri-permission` only adds
`FLAG_GRANT_READ_URI_PERMISSION` to the intent (`Intent.parseCommandArgs` handles the option). The
shell command is not a `Context.startActivity` call, so the documented extra-to-ClipData migration
is not invoked by the sender. A target that holds `READ_MEDIA_VIDEO` can still read the MediaStore
URI; a target that relies only on the grant may not. The trndsttr-media repository already records this as
untested: "Whether the receiving app reads the MediaStore URI granted from the shell user has not
been tested" (`trndsttr-media/docs/FALLBACKS.md:320-322`). `[unavailable]` for the test result; `[INFERENCE]`
for the grant reasoning.

For the APK, the safe conclusion is: use `FileProvider`/`MediaStore`, set `ClipData` explicitly,
add the flag, and still put the URI in `EXTRA_STREAM` for compatibility. Do not rely on the shell
path's grant behavior as a model for the native path.

### 2.3 Package visibility (Android 11+)

OPD Studio targets SDK 36, so package-visibility filtering applies. `queryIntentActivities()` and
`resolveActivity()` can return nothing for an installed app unless the app declares a `<queries>`
signature. Add either explicit packages or the intent signature:

```xml
<queries>
    <intent>
        <action android:name="android.intent.action.SEND" />
        <data android:mimeType="video/*" />
    </intent>
</queries>
```

`[documented]` Android's package-visibility guide says apps targeting Android 11+ see filtered
package information by default, and the declaring guide gives the `<queries><intent>` form for
apps that support a MIME type. Without this, a "no handler" result may mean "not visible to us",
not "not installed". The ADB shell is not subject to the app's visibility filter.

### 2.4 Extras: what is guaranteed and what is not

| Extra / flag | Android contract | What it means for these four apps |
| --- | --- | --- |
| `EXTRA_STREAM` | `content:` URI for `ACTION_SEND`; `ArrayList<Uri>` for `ACTION_SEND_MULTIPLE` | The only binary payload all four can be expected to read if they register the action at all. |
| `EXTRA_TEXT` | Literal text for `ACTION_SEND` | Some apps prefill a caption; TikTok's documented intent path does not mention it; YouTube's documented flow does not. Best-effort only; never treat it as delivered metadata. |
| `EXTRA_TITLE` | `CharSequence` dialog title "when used with `ACTION_CHOOSER`" | A chooser label. It is not a video title. Do not send the platform title here and claim it will appear. |
| `EXTRA_SUBJECT` | Subject line for messaging/email | No documented use by these apps. Do not rely on it. |
| `ClipData` | URI list that receives the temporary grant | Required for a predictable read grant; also gives the Sharesheet a preview. |
| `FLAG_GRANT_READ_URI_PERMISSION` | Temporary read grant for `data`/`ClipData` | Required for a private `FileProvider` URI. |
| `ACTION_SEND_MULTIPLE` | Multiple URIs | TikTok documents multi-video (it stitches them); YouTube's public manifest also declares it. X/Vimeo are undocumented. |

`EXTRA_STREAM` must be a `Uri`, not a `String`: Android's `Intent` extras are typed, and a path
string is not a content URI. A native implementation that uses `putExtra(EXTRA_STREAM, uri)` cannot
hit the String case.

### 2.5 Resolver and chooser semantics

Android's sharing guide is explicit that the Android Sharesheet is the consistent surface and that
apps should not build their own target list. `[documented]` The safe algorithm for OPD Studio:

1. **Gate first.** If the asset is synthetic and the user has not acknowledged the platform's
   disclosure step, show `DisclosureAckSheet` and stop. Do not start an intent first.
2. **Prepare the payload.** Verify the asset is a readable `content://` URI, resolve its MIME with
   `ContentResolver.getType()` (fallback `video/mp4`), and set `ClipData` plus the read flag.
3. **Query.** Call `PackageManager.queryIntentActivities(send, MATCH_DEFAULT_ONLY)` and keep the
   results. This is the only reliable "does this app accept the share" check; it is version-,
   region- and build-dependent.
4. **Prefer a package only if it is in the query result.** For example, prefer
   `com.google.android.youtube` only when a YouTube component is present. For TikTok, prefer
   `com.zhiliaoapp.musically` or `com.ss.android.ugc.trill` only when that package is present; if
   both are present, do not silently pick one.
5. **Pinned intent, then chooser.** If the preferred package is present, start a copy of the intent
   with `setPackage(pkg)`. Catch `ActivityNotFoundException` and `SecurityException`; on failure,
   start `Intent.createChooser(send, title)` rather than silently retargeting another package.
6. **Chooser only.** If no preferred package is present but other targets are, start the chooser.
   The system sheet is the user's choice, not OPD Studio's.
7. **No handler.** If the query is empty, show a no-handler state with a user-initiated fallback:
   open the app's own Create/Upload screen, copy the disclosure instructions, or open the official
   web uploader in a browser. Do not push the file, do not start an intent that will fail, and do
   not claim the video was shared.
8. **After launch.** Show the handoff checklist. `startActivity` returning without an exception does
   not mean the app accepted the URI, read it, or posted anything. There is no completion callback
   for a plain `ACTION_SEND`.

Never hard-code a component class. The manifest names below are evidence of what a version once
declared, not a stable API. Android's `Intent` resolution is designed so the package plus action
plus MIME is the contract; the component is the app's private implementation.

### 2.6 What the sender cannot know

- **No completion signal.** `am start -W`/`startActivity` only means the activity was launched.
  The trndsttr-media client correctly records `share_started` and `publication: "not_asserted"`
  (`trndsttr-media/src/trndsttr_media/upload.py:449-452`).
- **No metadata prefill guarantee.** `EXTRA_TEXT`/`EXTRA_TITLE` are best-effort at most. The
  platform app's own editor is where title, caption, privacy and disclosure are set.
- **No platform-disclosure verification.** The APK cannot read whether the user turned on
  TikTok's AI-generated content toggle, YouTube's AI use, X's Made with AI, or Vimeo's checkbox.
  It can only record the acknowledgment and show the checklist.
- **No guarantee the URI survives.** A target may copy the file, transcode it, reject it by size or
  duration, or close the screen. The only evidence of success is the platform's own UI.

## 3. Platform detail

### 3.1 YouTube

#### Identity

| Item | Value | Evidence |
| --- | --- | --- |
| Package | `com.google.android.youtube` | `[documented]` Google Play listing; local source constant `trndsttr-media/src/trndsttr_media/clients/android.py:34` |
| App label | YouTube | `[documented]` Play listing |
| Target MIME in the public manifest | `video/*` | `[unavailable]` official; non-official manifest evidence below |
| Default in the host CLI | `com.google.android.youtube` | local source `trndsttr-media/src/trndsttr_media/upload.py:149`; `trndsttr-media/src/trndsttr_media/clients/android.py:34` |

#### Share target

There is **no official YouTube Help or YouTube API document that promises an external
`ACTION_SEND` upload target**. The official upload article only documents the in-app Create flow
and the Studio app. `[unavailable]` for an official contract.

The strongest positive evidence is a public decompiled manifest of YouTube 18.45.43 (repackaged as
`app.ext.android.youtube`, so the package name is not the official one; the component class names
are the useful part). It declares:

- `com.google.android.apps.youtube.app.application.Shell_UploadActivity`, `exported="true"`, an
  exported shell activity with two filters:
  - `com.google.android.youtube.intent.action.UPLOAD` + `DEFAULT` + `video/*`;
  - `android.intent.action.SEND` and `android.intent.action.SEND_MULTIPLE` + `ALTERNATIVE` and
  `DEFAULT` + `video/*`, labelled "YouTube".
- Aliases `com.google.android.youtube.UploadIntentHandlingActivity` and
  `com.google.android.apps.youtube.app.application.Shell$UploadActivity`.
- The internal, non-exported `com.google.android.apps.youtube.app.extensions.upload.UploadActivity`.

This is `[unavailable]` as official documentation. It is a version-old, non-official manifest; use
it only as a lead. `[INFERENCE]` If the shell is present in a current build, a `video/mp4` SEND
intent matches its `video/*` filter and opens the upload-details flow. If it is absent or disabled,
the same intent resolves nowhere.

The recorded emulator observation points the other way:

> `[environment_observed]` (recorded in `trndsttr-media/docs/FALLBACKS.md:324-326`; not re-run for this
> note): emulator-5590, Android SDK 36, YouTube 20.10.41 installed but
> `package_accepts_send: false`; the `video/mp4` SEND handlers were Maps, Bluetooth and Nearby Share
> only. The share command stopped with `unavailable` before pushing anything.

`[INFERENCE]` The discrepancy is not explained by the available sources; possible causes include a
build/region variant, a disabled shell activity, or a feature gate. The recorded run does not
distinguish them.

`trndsttr-media/docs/TOPOLOGY.md:85` repeats the conclusion: "YouTube 20.10.41 on the emulator does not
accept a shared video." The same repository's `docs/platforms/youtube.md:74` says the upload flow
was not exercised.

**Conclusion:** the platform is in an unresolved state for OPD Studio. Do not show a hard-coded
"YouTube share" button that assumes a handler. Query at runtime; if no YouTube component is in the
result, use the in-app Create flow or the web uploader. Do not use the shell component name as a
fallback; an explicit component that is not exported or not present throws.

#### Extras and grants

- `EXTRA_STREAM` with a `content://` URI is the payload. `[documented]` Android contract;
  `[unavailable]` for YouTube-specific extras because YouTube does not document them.
- `EXTRA_TEXT`, `EXTRA_TITLE`, `EXTRA_SUBJECT`: no documented YouTube behavior. `EXTRA_TITLE` is a
  chooser title by Android's own definition. Do not claim the video title is prefilled.
- Read grant: set `ClipData` and `FLAG_GRANT_READ_URI_PERMISSION`. The non-official manifest shows
  `READ_MEDIA_VIDEO` in the app, but do not rely on that: the grant is the contract, and a future
  build could change permissions.
- `ACTION_SEND_MULTIPLE` is declared in the non-official manifest; YouTube's own help does not
  document multi-video sharing. Treat as unsupported until probed.

#### What happens to a shared video

If the shell resolves, the share opens YouTube's upload-details flow (the exact forwarding from the
shell to the internal activity is not documented): sign-in if needed, title/description,
thumbnail, audience, visibility, checks, then upload/publish. Closing the flow can leave a draft on
the Content page; the official upload article says so for the in-app flow. The share itself does
not publish. `[unavailable]` for the share-specific path; `[documented]` for the in-app draft
behavior.

If the shell does not resolve, the intent fails before YouTube's UI. The recorded emulator run is
this case. `[environment_observed]`

#### Disclosure: where the AI control is

Official YouTube Help, "Disclosing use of GenAI content":

> "Go to YouTube Studio. Follow the steps to upload content. In the Attributes section, under
> 'AI use,' tap **Yes** if your content meets the disclosure requirements or **No** if not."

`[documented]` The same article says the requirement covers realistic AI-generated or meaningfully
AI-altered content, and that YouTube may auto-apply a label for content made with YouTube's GenAI
tools, content carrying C2PA metadata, or content its systems detect. The label can appear on the
player or in the expanded description; creators can correct a manual disclosure in most cases, but
some auto labels cannot be adjusted.

For the Android main app, the official upload article says: after choosing the file, add details
and "Tap **Show more** to see additional details." It does **not** name the AI control in that
article. Public guides describe an "Altered content" question under Show more; the current Help
wording is "AI use" under Attributes in Studio. `[unavailable]` for the exact main-app label;
`[operator_required]` to confirm on the installed version. The robust sheet copy is:

1. In the YouTube upload flow, open **Details** and tap **Show more**.
2. Look for **Attributes → AI use** (older or alternate layouts: **Altered content**) and choose
   **Yes** when the clip is realistic synthetic or meaningfully altered.
3. If the control is absent in the main app, open **YouTube Studio** (web or the Studio app) and set
   **Attributes → AI use = Yes** before publishing.

The API field is `status.containsSyntheticMedia`; it is writable in `videos.insert`/`videos.update`
but not returned by `videos.list`, so it cannot be read back. `[documented]` The local profile
encodes it at `trndsttr-media/platforms/youtube.json:47-55`.

Do not conflate the AI disclosure with:

- **Made for kids** (audience/COPPA declaration);
- **Age restriction** (audience safety; set in Studio, not the API);
- **Paid promotion** (`paidProductPlacementDetails.hasPaidProductPlacement`);
- **How this content was made / Captured with a camera** (capture-provenance labels; YouTube may
  apply these automatically);
- **License** (`youtube`/`creativeCommon`).

#### Fallback and validation

- If the query returns a YouTube component: pin the package, start the intent, then show the
  disclosure checklist. Do not pin `Shell_UploadActivity` or any alias.
- If the query returns no YouTube component: show "YouTube does not expose a share target on this
  device/version" with two user actions: **Open YouTube** (launch intent) and instructions
  **Create → Video → select the file**; optionally **Open youtube.com/upload** in a browser. Do
  not push the file to Downloads as a workaround.
- On-device check: `adb shell cmd package query-activities --brief -a android.intent.action.SEND -t
  video/mp4` and inspect `com.google.android.youtube/...`; `adb shell dumpsys package
  com.google.android.youtube` for the SEND filters; then a disposable share to confirm the upload
  screen and the exact AI control. Record versionName/versionCode, SDK, region and account state.

### 3.2 TikTok

#### Identity

| Item | Value | Evidence |
| --- | --- | --- |
| Package (Play Store listing) | `com.zhiliaoapp.musically` | `[documented]` TikTok Share Kit Android page; Google Play listing |
| Package (second official variant) | `com.ss.android.ugc.trill` | `[documented]` TikTok Share Kit Android page; the page does not state which regions use which, so probe both |
| Component | Not documented. A historical decompiled manifest (v16.6.4, obfuscated prefix) declares `com.p537ss.android.ugc.aweme.share.SystemShareActivity` with SEND/SEND_MULTIPLE `video/*` (and image for multiple). | `[unavailable]` official; non-official manifest lead only; do not hard-code |
| Target MIME | `video/mp4` (examples) and `video/*` | `[documented]` |

#### Share target

TikTok is the only platform in this set that documents the external intent contract. The Share Kit
Android page has a section "Share with TikTok by using Intents" and says:

- set `Intent.ACTION_SEND` (or `ACTION_SEND_MULTIPLE` for several videos);
- set the MIME type, e.g. `image/*` or `video/mp4`;
- put the URI or list of URIs in `EXTRA_STREAM`;
- grant read permission with `intent.flag = Intent.FLAG_GRANT_READ_URI_PERMISSION`;
- if not using `Intent.createChooser()`, set the package to `com.zhiliaoapp.musically` or
  `com.ss.android.ugc.trill`;
- the Share Kit docs also call `context.grantUriPermission()` for both packages so TikTok can read
  a private content URI.

`[documented]` This is the contract to implement. The package-level intent is officially sanctioned;
the activity class is not.

TikTok's SDK path (Share Kit) is different from the raw intent: it requires a `client_key`, a
`ShareRequest`, `MediaContent`, optional `Format.GREEN_SCREEN`, and callback wiring. The raw intent
path needs none of that, but also has no completion callback and no documented caption prefill.
OPD Studio should use the raw intent to avoid embedding a TikTok client key in an F-Droid-clean app.
`[INFERENCE]`

The Share Kit page also lists media requirements **for the SDK**: 1–360 seconds, `.mp4`, maximum
frame size 1100 px, up to 35 videos (multi-video is stitched into a long video). These are
`[documented]` for Share Kit. The raw intent section does not repeat them, so do not enforce them as
hard raw-intent limits; use them as warnings and validate on device. `[unavailable]` for raw-intent
limits.

#### Extras and grants

- `EXTRA_STREAM` is documented; `ACTION_SEND_MULTIPLE` is documented for multi-video.
- `EXTRA_TEXT`: not documented in the intent section. Do not assume the caption is carried. The
  Share Kit's partner hashtag feature is SDK-specific.
- `EXTRA_TITLE`/`EXTRA_SUBJECT`: no documented TikTok behavior.
- Grant: `FLAG_GRANT_READ_URI_PERMISSION`; for a private `FileProvider` URI, call
  `grantUriPermission` for both packages as the docs show. A pinned intent to one package still
  benefits from the explicit grant; the other package variant does not need it if it is not the
  target.
- Package visibility: declare both package names, or the SEND `video/*` intent signature, in
  `<queries>`. The Share Kit page shows package names; Android's package-visibility guide is the
  general rule.

#### What happens to a shared video

The documented Share Kit description is "edit photos and videos ... share content to TikTok"; the
intent section says TikTok supports video, multi-video and multi-image, and that multi-video is
stitched into a long video. `[documented]` The user lands in TikTok's editing/posting flow and still
chooses the caption, cover, privacy, interactions, and AI disclosure. The share does not publish
automatically. Share Kit adds a "return to your app" dialog after a successful share; a raw intent
has no such callback. `[documented]` for Share Kit; `[INFERENCE]` for raw intent behavior.

#### Disclosure: where the AI control is

TikTok Help, "About AI-generated content", gives the in-app steps:

- **Video:** Add post + → record or upload → Continue ✓ → **Next** → **More options …** → turn on
  **AI-generated content**.
- **Photo:** Add post + → capture → **Post settings** → turn on **AI-generated content**.

`[documented]` The label viewers see is "creator labeled as AI-generated". The setting does not
reduce distribution if the content follows the guidelines. TikTok may also apply an automatic
"AI-generated" label for content made with TikTok AI effects or carrying C2PA Content Credentials;
an automatic label cannot be removed. `[documented]`

The API field is `post_info.is_aigc` on Direct Post; the upload-to-inbox init has no `post_info`, so
the app toggle is the only path there. `[documented]` Local encoding:
`trndsttr-media/platforms/tiktok.json:44-52`, `trndsttr-media/docs/platforms/tiktok.md:117-121`.

Do not conflate the AI toggle with:

- **Content disclosure and ads / Branded content / Your brand** (commercial-content disclosure);
- **Privacy** (`PUBLIC_TO_EVERYONE`, etc.);
- **Comment/Duet/Stitch** interaction settings;
- **Music Usage Confirmation** consent.

Sheet copy should name the app path, not just the label:

> "After TikTok opens: tap **Next**, then **More options …**, then turn on **AI-generated content**.
> For a photo post, use **Post settings → AI-generated content**."

Because the share handoff may land on the edit screen, the sheet should say "after TikTok opens"
rather than implying OPD Studio can set it before launch.

#### Fallback and validation

- Query both packages. If only one is installed, pin it. If both are installed, show the chooser or
  an explicit two-row app choice; do not silently prefer one.
- If neither is installed, show "TikTok is not installed" and the operator web/Studio fallback; do
  not attempt a web upload from the APK without user action.
- On-device check: raw `ACTION_SEND video/mp4` to each package with a disposable 5–30 s clip;
  confirm the edit screen, the Next/More options path, and whether the AI toggle is present for the
  account. Test a 10-minute 1080p clip to see whether the raw path enforces the Share Kit 360 s /
  1100 px limits.

### 3.3 X

#### Identity

| Item | Value | Evidence |
| --- | --- | --- |
| Package | `com.twitter.android` | `[documented]` Google Play listing |
| Component | No stable public name. Historical names include `com.twitter.android.PostActivity`, `com.twitter.android.composer.ComposerActivity`, and `com.twitter.composer.ComposerActivity`; community reports also mention share/DM variants. | `[unavailable]` official; community reports only; do not hard-code |
| Target MIME | Likely `video/mp4`/`video/*` | `[unavailable]` for X; Android's general contract is documented |

#### Share target

X does not publish an Android share-intent contract. The package is public, but the activity that
accepts a shared video is not documented and has changed repeatedly. Community reports say a
package-level `ACTION_SEND` with `EXTRA_STREAM` opens the composer; older reports say the share path
sometimes opens a Direct Message instead of the composer, and the workaround was an explicit
component that later changed. `[unavailable]` official; secondary sources only.

The safe implementation is therefore the same as YouTube's: query `ACTION_SEND` + `video/mp4` for
`com.twitter.android`, pin the package only if a component is returned, and fall back to the
chooser. Do not use `setClassName` with any historical composer name.

#### Extras and grants

- `EXTRA_STREAM` + `content://` URI + `FLAG_GRANT_READ_URI_PERMISSION` + `ClipData`: the Android
  contract. `[documented]` for Android; `[unavailable]` for X-specific acceptance.
- `EXTRA_TEXT` may prefill the post text in community reports. It is not documented by X and not
  guaranteed; do not treat the caption as delivered. `EXTRA_TITLE` is a chooser title.
- Read grant: same as the common section. X may hold media permissions, but do not rely on that.

#### What happens to a shared video

If a composer component resolves, X opens the post composer with the video attached; the user writes
the post and taps Post. There is no auto-publish. This is community-reported, not X-documented.
`[unavailable]` + `[operator_required]`

#### Disclosure: where the AI control is

The X API documents `made_with_ai` in `CreatePostsRequest`:

> "Disclose that the tweet contains AI-generated media."

`[documented]` It is per Post, not per media; the media metadata endpoint has no AI field. Local
encoding: `trndsttr-media/platforms/x.json:39-47`, `trndsttr-media/docs/platforms/x.md:95-99`.

The Android app's UI is **not documented by X Help**. A secondary report with screenshots (roboin.io,
2026-03-03, updated 2026-06-09) describes:

- before posting: open the composer, tap the **flag icon** at the bottom (may require horizontal
  scrolling), turn on **Made with AI** in the **Content disclosure** panel; the panel caption says
  "Mark this post as containing synthetically generated content";
- after posting: post menu → **Add/remove content disclosure** (or **Content disclosure**) →
  turn on **Made with AI**.

`[unavailable]` as official documentation; `[operator_required]` for the installed version. The
report says the label is not mandatory and X has not officially announced the exact cases; X may
also detect AI content and lock a label. Do not present this as an X requirement or as a guaranteed
control.

Do not conflate **Made with AI** with:

- **Paid partnership** (`paid_partnership` in the API);
- **Sensitive media** warnings;
- **Reply settings**, **community**, **super-followers-only**, or other post settings.

Sheet copy should be explicitly provisional:

> "In the X composer, tap the flag icon and turn on **Content disclosure → Made with AI**. If the
> control is not shown in your app version, update X or use the web composer; confirm the label
> before posting."

That is honest about the evidence and still actionable.

#### Fallback and validation

- Query `com.twitter.android` for `ACTION_SEND video/mp4`; if present, pin the package; if the
  pinned launch fails, use the chooser.
- If absent, do not try a historical component. Show "X does not expose a video share target on this
  version" and offer the in-app composer or the web composer as user actions.
- On-device check: query, then share a disposable clip; confirm composer vs DM, whether `EXTRA_TEXT`
  prefills, and whether the flag icon/Content disclosure/Made with AI path exists for the account.
  Record the X version.

### 3.4 Vimeo

#### Identity

| Item | Value | Evidence |
| --- | --- | --- |
| Package | `com.vimeo.android.videoapp` | `[documented]` Vimeo Help "How to upload videos using the Vimeo mobile app" links the Google Play listing with this ID |
| Component | Unknown; no public contract found | `[unavailable]` |
| Target MIME | Unknown; no evidence the app registers `video/*` | `[unavailable]` |

#### Share target

Vimeo's official Android documentation describes an in-app upload, not an external share target:

> New Video → **Upload a video** → select the video → trim → **Done** → title, description, folder,
> privacy → **Upload**.

No official Android upload SDK is documented in the sources reviewed; the old deep-link library is
legacy and is not an upload SDK. `[unavailable]` for an SDK. `[documented]` The official route is
the in-app picker or the REST API; no official document says the Android app accepts `ACTION_SEND`
for `video/*`.

Therefore: **do not assert a Vimeo share target.** The app may or may not register one; the only
safe statement is "query at runtime." If a handler is present, use the standard `EXTRA_STREAM` +
grant shape; if not, fall back to the in-app upload instructions or `https://vimeo.com/upload` in a
browser (the upload page redirects to sign-in/uploader when logged out; the repository records a
308 to `/video-uploader` for anonymous requests, `trndsttr-media/docs/platforms/vimeo.md:59-61`).

#### What happens to a shared video

Unknown. If the app registers a share filter, the likely result is its upload/settings flow, but
there is no source for that. `[unavailable]` The documented path is the in-app picker, which ends in
the video settings page and then Upload.

#### Disclosure: where the AI control is

Vimeo's official help gives the web path:

1. Open the video from the Library, or wait for the video settings page in the upload workflow.
2. Scroll past the player to the **Content** section.
3. Check **Includes AI-generated content that appears real**.
4. Check **Audio** or **Visuals**, or both.

`[documented]` The indicator appears under the player on the video page and in the embedded player;
it does not show in an embed if the creator hides the title. Vimeo may auto-label content made with
its own AI tools. The API exposes the result read-only as
`metadata.ai_content.{audio,visual,audio_auto,visual_auto}`; the Edit-a-video PATCH body has no AI
field, so there is no documented API write. `[documented]` Local encoding:
`trndsttr-media/platforms/vimeo.json:41-49`, `trndsttr-media/docs/platforms/vimeo.md:92-96`.

The Android app path is not documented. Treat it as `[operator_required]`: if the app's upload
settings show the Content section, use it; otherwise do the disclosure on the web settings page
(mobile browser or desktop) after upload. Do not tell the user the Android app has the checkbox
until it is observed.

Do not conflate the AI checkbox with:

- **Content rating** (maturity rating);
- **License** (Creative Commons);
- **Privacy** (anybody/unlisted/password/etc.);
- **Review page** or **hide from Vimeo**.

#### Fallback and validation

- Query `com.vimeo.android.videoapp` for `ACTION_SEND video/mp4`; if absent, hide the Vimeo share
  target and show "Upload in the Vimeo app" instructions.
- If present, pin only after the query; fall back to chooser on failure.
- On-device check: install the current app, query, share a disposable clip, and confirm whether the
  app accepts it, where it lands, and whether the Content/AI checkbox is present in the app. Until
  then, the Android disclosure path is `[operator_required]`.

### 3.5 Pornhub (web only)

#### Identity and target

No official Android upload app or share target is asserted. The trndsttr-media platform page says:
"no official upload app was found; Andypip is not applicable" (`trndsttr-media/docs/platforms/pornhub.md:77`).
The official route is the logged-in web uploader:

- Upload URL: `https://www.pornhub.com/upload` (redirects to `/login` when logged out; recorded in
  `trndsttr-media/docs/platforms/pornhub.md:76`).
- Verified creators only; identity, age, consent and business verification are operator steps.
- No public official upload API; do not use unofficial wrappers or private endpoints.

`[documented]` for the web route; `[unavailable]` for any Android target. Do not put a Pornhub entry
in the ACTION_SEND target list. If OPD Studio offers it at all, the action is "Open web uploader"
with a user-initiated browser/Custom Tab, not a share intent.

#### Disclosure: where the AI declaration is

The upload form contains an AI-generated content self-declaration. Aylo's DSA risk assessment
(April 2026, §7.1.2.20) says users uploading AI-generated content must self-declare that it is fully
or partially AI-generated; a disclosure then shows below the video, and accounts that only upload AI
content must carry an "AI" badge. `[documented]` The exact upload-form label and option values are
not published; the Help Center's only AI article is the title-suggestion tool. The platform profile
therefore paraphrases the official wording and says to read the live label in the logged-in uploader
(`trndsttr-media/platforms/pornhub.json:49-57`). The exact control is `[operator_required]`.

Do not conflate the AI self-declaration with:

- **Verified creator / performer verification** (identity and consent);
- **Categories**, **tags**, **pornstar tags** (discovery metadata);
- **Visibility** (Public/Unlisted/Private) or **scheduling**;
- **Custom thumbnail rules**.

## 4. `DisclosureAckSheet` naming contract

### 4.1 What the sheet is and is not

The shared contract says: before any upload **or Android share** of a synthetic asset, the user must
acknowledge the platform's disclosure step (`CONTRACT.md:113-118`). The gateway enforces it on
`/v1/media/upload`; the APK enforces it before `ACTION_SEND`. The sheet's job is to make the
platform step explicit, not to pretend OPD Studio can perform it.

- For API/WebBridge/agent-browser uploads, `ackDisclosure: true` gates the gateway request; the
  gateway/agent performs the platform field where the surface supports it.
- For a native share, the sheet is an acknowledgment plus a checklist. The APK then hands off; the
  receiving app owns the disclosure control. The APK cannot verify it.
- The sheet must never say "Disclosure set" or "Post is labeled." It can say "I will set this in
  the app" and, after return, "Check that the app shows the label."

### 4.2 Proposed per-platform copy

| Platform | `disclosure.operatorStep` (proposed) | Control to turn on | Viewer-facing result |
| --- | --- | --- | --- |
| YouTube | "Open the upload **Details → Show more**; set **Attributes → AI use = Yes** (older/alternate: **Altered content**). If that control is not in the app, open YouTube Studio → Attributes → AI use." | **AI use** (older/alternate layouts: **Altered content**) | "AI-generated or altered" label; may be automatic for C2PA/YouTube tools. |
| TikTok | "After TikTok opens: Next → **More options …** → **AI-generated content** → on. Photo post: **Post settings** → AI-generated content." | **AI-generated content** | "creator labeled as AI-generated"; automatic label may be locked. |
| X | "In the X composer: flag icon → **Content disclosure** → **Made with AI** → on. If absent, update X or use the web composer." | **Made with AI** | "Made with AI" label; X may auto-detect/lock. |
| Vimeo | "Vimeo video settings → **Content** → **Includes AI-generated content that appears real** → Audio and/or Visuals. Use the web settings page if the Android app does not show it." | **Includes AI-generated content that appears real** + Audio/Visuals | Indicator under the player; Vimeo AI tools may auto-label. |
| Pornhub | "Web uploader → AI-generated content self-declaration → declare fully or partially AI-generated. Read the live label; it is not published." | Upload-form self-declaration (exact label unpublished) | Disclosure below the video; AI badge for AI-only accounts. |

These strings are proposals for `GET /v1/platforms` `disclosure.operatorStep`. The contract's
current shape is `disclosure:{field|null, operatorStep|null}` (`CONTRACT.md:99`); no schema change
is required. If the gateway wants structured per-platform data later, the fields above are the
ones the APK needs; that is a contract change for the owner, not something this note applies.
The X row's UI path is based on a secondary report; the sheet should mark that row as a reported UI
(or use the `made_with_ai` API path when the upload surface is the API) rather than presenting it
as an X-documented control.

### 4.3 Separating AI disclosure from adjacent labels

| Platform | AI/synthetic control | Adjacent labels that are **not** the AI disclosure |
| --- | --- | --- |
| YouTube | **AI use** (`status.containsSyntheticMedia`), or **Altered content** in some layouts | Made for kids; age restriction; paid promotion; license; "How this content was made"/"Captured with a camera"; visibility/schedule |
| TikTok | **AI-generated content** (`post_info.is_aigc` on Direct Post) | Content disclosure and ads / Branded content / Your brand; privacy; comment/Duet/Stitch; Music Usage Confirmation |
| X | **Made with AI** (`made_with_ai` in the API) | Paid partnership (`paid_partnership`); sensitive media; reply settings; community; super-followers-only |
| Vimeo | **Includes AI-generated content that appears real** (audio/visuals) | Content rating; license; privacy; review page; hide from Vimeo |
| Pornhub | AI-generated content self-declaration | Verified creator/performer checks; categories; tags; visibility; scheduling; thumbnail rules |

The sheet should name the control and the path, and explicitly say that the adjacent commercial or
audience labels do not satisfy the AI disclosure. This prevents the common mistake of turning on
"Branded content" (TikTok) or "Paid promotion" (YouTube) and believing the synthetic-media
obligation is met.

### 4.4 Sheet flow

1. **Title:** "Set the AI disclosure in {app}".
2. **Why:** "This asset is synthetic. Set {app}'s AI/synthetic disclosure before posting."
3. **Path:** the platform-specific `operatorStep`, with the control name in bold.
4. **Checkbox:** "I will set {control} in {app} before posting." Disable Continue until checked.
5. **Caveat:** "The app may also apply an automatic AI label. Do not remove it. OPD Studio cannot
   verify the label."
6. **Continue:** launch the share intent (native) or the gateway upload (API/WebBridge).
7. **After return:** a non-blocking checklist: "Did {app} show the AI label or the disclosure
   control?" with "Yes / Not sure / Open instructions". Do not record "Yes" as platform-verified;
   record it as the user's report.

For Pornhub, replace steps 1-6 with "Open web uploader" (`https://www.pornhub.com/upload`) and the
web-form path; there is no native share target to launch.

## 5. Safe fallback and chooser semantics

### 5.1 Target-selection algorithm

```text
onShare(asset, platform):
  if asset.synthetic and not ack(platform): show DisclosureAckSheet; return
  uri = contentUriFor(asset)                 # FileProvider or MediaStore
  mime = resolver.getType(uri) ?: "video/mp4"
  send = ACTION_SEND, type=mime, EXTRA_STREAM=uri,
         ClipData=[uri], FLAG_GRANT_READ_URI_PERMISSION
  targets = pm.queryIntentActivities(send, MATCH_DEFAULT_ONLY)
  preferred = platform.preferredPackages.filter(p -> targets.any(pkg == p))
  if preferred.size == 1:
     try startActivity(Intent(send).setPackage(preferred[0])); return handoffChecklist()
     catch ActivityNotFound/Security: /* fall through to chooser */
  if targets.notEmpty():
     startActivity(Intent.createChooser(send, "Share video")); return handoffChecklist()
  return noHandlerState(platform)             # app launch / instructions / web URL
```

Rules:

- **Do not** pick a package that is not in `queryIntentActivities`. A package can be installed and
  still have no matching exported activity for this MIME.
- **Do not** hard-code `Shell_UploadActivity`, `SystemShareActivity`, or a composer class. These are
  private implementation details that change.
- **Do not** silently retarget. If a pinned launch fails, show the chooser; do not try another
  package without the user seeing it.
- **Do not** use `EXTRA_INITIAL_INTENTS` to bypass the system sheet with OPD Studio's own custom
  targets. Android's guide discourages custom target lists.
- **Do not** push the file to `/sdcard/Download` as a generic fallback. That is a host/ADB workflow
  (`trndsttr-media/src/trndsttr_media/clients/android.py:124-138`), not a native APK behavior, and it does
  not make the app accept the share.
- **Do** handle both TikTok package variants explicitly and let the user choose if both are
  installed.
- **Do** keep the acknowledgment gate before the intent, even if the target app's disclosure is
  optional or auto-applied. The contract requires the acknowledgment; the app's policy is separate.

### 5.2 Failure states and user-facing actions

| State | What to show | What not to do |
| --- | --- | --- |
| Synthetic asset, no ack | `DisclosureAckSheet` with the exact path and checkbox | Do not launch the intent "to preview" |
| No target app installed | "{App} is not installed" + install/open instructions | Do not fall back to a different app silently |
| App installed, no SEND handler for the MIME | "This version of {App} does not expose a video share target" + in-app Create/Upload steps + optional web URL | Do not pin a component or push the file |
| Target query returns several apps | System chooser | Do not pick one by heuristics |
| Pinned launch throws | System chooser, with a short explanation | Do not crash or retry the same component |
| Share launched | Handoff checklist; no success claim | Do not say "uploaded" or "posted" |
| User returns without posting | Nothing to reconcile; the platform app is the source of truth | Do not mark the job complete |

## 6. On-device validation plan

These are the checks that close the `[unavailable]`/`[operator_required]` items. None was run for
this note.

### 6.1 Commands

```bash
# Which components handle a video share on this device?
adb shell cmd package query-activities --brief -a android.intent.action.SEND -t video/mp4
adb shell cmd package query-activities --brief -a android.intent.action.SEND -t 'video/*'

# Inspect a package's declarations (exported SEND filters)
adb shell dumpsys package com.google.android.youtube | grep -n -A12 'android.intent.action.SEND'
adb shell dumpsys package com.zhiliaoapp.musically | grep -n -A12 'android.intent.action.SEND'
adb shell dumpsys package com.twitter.android | grep -n -A12 'android.intent.action.SEND'
adb shell dumpsys package com.vimeo.android.videoapp | grep -n -A12 'android.intent.action.SEND'

# Launch a disposable share (host-side ADB; does not complete the upload)
adb shell am start -W -a android.intent.action.SEND -t video/mp4 \
  --eu android.intent.extra.STREAM content://media/external/video/media/<id> \
  --grant-read-uri-permission -p <package>
```

`am start -W` and `Status: ok` only prove the activity launch was accepted. They do not prove the
app read the URI, accepted the video, or reached its disclosure control.

### 6.2 Matrix to record

| Dimension | Values to test | Why |
| --- | --- | --- |
| App/version | Current stable at test time; record versionName/versionCode | Filters and UI change between versions |
| Region/build | Package variant (TikTok has two package names); carrier/enterprise builds | TikTok has two package names; other apps can vary |
| Account | Signed out, signed in, creator/Studio access | Upload screens and disclosure controls may be gated |
| File | 5–30 s 1080p MP4; one longer/higher-resolution clip | Tests MIME, size/duration, Share Kit limits |
| URI source | `FileProvider` vs `MediaStore` | Confirms the grant path and target read permission |
| Grant | Flag+ClipData vs flag-only vs explicit `grantUriPermission` | Confirms what the target actually reads |
| Intent | Pinned package vs chooser; SEND vs SEND_MULTIPLE | Confirms resolution and multi-video behavior |
| Disclosure | Presence, exact label, position, auto-label/lock | Fills the `operator_required` UI fields |

Stop before publishing. A disposable clip and a test account are enough; the point is to observe
the receiving UI, not to create a public post.

### 6.3 Specific unknowns to close

1. **YouTube:** does the current stable app register a `video/*` SEND target in the test region? If
   yes, is the shell the same `Shell_UploadActivity` family? Does the main app show **AI use** under
   **Attributes**, or **Altered content** under **Show more**? This is the largest evidence gap.
2. **TikTok:** does a raw intent (no Share Kit) land on the edit screen and expose **More options →
   AI-generated content**? Does it enforce the 360 s/1100 px Share Kit limits? Does `EXTRA_TEXT`
   prefill anything?
3. **X:** does the current package accept `video/mp4`, or only `video/*`/images? Does the share open
   the composer or a DM? Is the **flag icon → Content disclosure → Made with AI** path present for
   the account?
4. **Vimeo:** does the Android app register any `video/*` SEND target? If yes, where does it land?
   Is the **Content** AI checkbox present in the app, or only on the web?
5. **Pornhub:** what is the exact live upload-form label and option set for the AI self-declaration?
6. **All:** does the target read a `FileProvider` URI with only the intent grant, and does it read a
   `MediaStore` URI from the shell user? The repository already flags the shell case as untested.

## 7. Local source map

Paths are relative to the repository roots (`CONTRACT.md` at the opdapk root; `trndsttr-media/...` in the
trndsttr-media checkout). No absolute host path is used in this note.

| Claim | Local source |
| --- | --- |
| Android share handoff is part of the mapped surface | `CONTRACT.md:17` |
| `GET /v1/platforms` returns `disclosure:{field,operatorStep}` | `CONTRACT.md:99` |
| `/v1/media/upload` gates a synthetic asset on `ackDisclosure` | `CONTRACT.md:105` |
| Shared disclosure rule; APK enforces before `ACTION_SEND` | `CONTRACT.md:113-118` |
| Constants: remote dir, MediaStore video URI, SEND, EXTRA_STREAM, YouTube package | `trndsttr-media/src/trndsttr_media/clients/android.py:29-34` |
| Host CLI only accepts a video file/MIME | `trndsttr-media/src/trndsttr_media/clients/android.py:49-53` |
| `query-activities` target discovery | `trndsttr-media/src/trndsttr_media/clients/android.py:116-122` |
| `adb push`, size check, remote dir | `trndsttr-media/src/trndsttr_media/clients/android.py:124-138` |
| MediaStore scan + content URI resolution | `trndsttr-media/src/trndsttr_media/clients/android.py:140-152` |
| `am start` with `EXTRA_STREAM` and `--grant-read-uri-permission` | `trndsttr-media/src/trndsttr_media/clients/android.py:154-162` |
| CLI surface: `status`/`share`, `--package`, `--any-app` | `trndsttr-media/src/trndsttr_media/upload.py:143-150` |
| Android handler: query, dry-run, push, share, `share_started` | `trndsttr-media/src/trndsttr_media/upload.py:401-452` |
| Android handoff documentation; shell URI grant untested; emulator observation | `trndsttr-media/docs/FALLBACKS.md:299-326` |
| Transport table: YouTube emulator result, Vimeo/TikTok/X not installed, Pornhub n/a | `trndsttr-media/docs/TOPOLOGY.md:83-89` |
| YouTube disclosure field/profile | `trndsttr-media/platforms/youtube.json:47-55` |
| TikTok disclosure field/profile | `trndsttr-media/platforms/tiktok.json:44-52` |
| X disclosure field/profile | `trndsttr-media/platforms/x.json:39-47` |
| Vimeo disclosure field/profile | `trndsttr-media/platforms/vimeo.json:41-49` |
| Pornhub disclosure field/profile | `trndsttr-media/platforms/pornhub.json:49-57` |
| YouTube Android observation, disclosure notes | `trndsttr-media/docs/platforms/youtube.md:74`, `110-114` |
| TikTok Android not installed, disclosure notes | `trndsttr-media/docs/platforms/tiktok.md:85`, `117-121` |
| X disclosure notes | `trndsttr-media/docs/platforms/x.md:95-99` |
| Vimeo Android flow, disclosure notes | `trndsttr-media/docs/platforms/vimeo.md:61`, `92-96` |
| Pornhub web-only Android note, disclosure notes | `trndsttr-media/docs/platforms/pornhub.md:77`, `91-95` |

## 8. Sources

### 8.1 Official web sources (accessed 2026-12-11)

| Source | URL | Used for |
| --- | --- | --- |
| Android Developers, "Send simple data to other apps" | https://developer.android.com/training/sharing/send | ACTION_SEND/EXTRA_STREAM, MIME, Sharesheet, FileProvider/MediaStore, URI grant |
| Android Developers, `Intent` reference | https://developer.android.com/reference/android/content/Intent | EXTRA_STREAM/EXTRA_TEXT/EXTRA_TITLE semantics; ClipData migration; `am` option parsing |
| Android Developers, "Package visibility" | https://developer.android.com/training/package-visibility | Android 11+ filtering; `<queries>` |
| Android Developers, "Declare package visibility needs" | https://developer.android.com/training/package-visibility/declaring | `<queries><intent>` example for SEND + MIME |
| Android Developers, "Share files" | https://developer.android.com/training/secure-file-sharing/share-file | content URI, temporary grant, avoid `Uri.fromFile()` |
| AOSP `Intent.java` | https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/content/Intent.java | `migrateExtraStreamToClipData`, `parseCommandArgs` grant flag |
| AOSP `Activity.java` / `Instrumentation.java` | https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/app/Activity.java ; https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/app/Instrumentation.java | Confirms `startActivity` calls the migration before launch |
| TikTok for Developers, "Share Kit for Android" | https://developers.tiktok.com/docs/en/share-kit-android-quickstart-v2 | Official ACTION_SEND contract, both package names, EXTRA_STREAM, grant, Share Kit limits; page says last updated 2026-11-26 |
| TikTok Help, "About AI-generated content" | https://www.tiktok.com/support/faq_detail?id=7636670084747893268 | In-app AI toggle steps, label, auto-label/C2PA |
| YouTube Help, "Disclosing use of GenAI content" | https://support.google.com/youtube/answer/14328491?hl=en | Attributes → AI use; label behavior; auto-detection |
| YouTube Help, "Upload YouTube videos" (Android) | https://support.google.com/youtube/answer/57407?hl=en&co=GENIE.Platform%3DAndroid | In-app Create/Studio upload steps; Show more |
| YouTube Data API, `videos` resource | https://developers.google.com/youtube/v3/docs/videos | `status.containsSyntheticMedia` |
| Vimeo Help, "How to label my videos ..." | https://help.vimeo.com/hc/en-us/articles/40699250643345-How-to-label-my-videos-to-indicate-they-contain-AI-generated-or-AI-enhanced-content | Content → AI checkbox → Audio/Visuals; label placement |
| Vimeo Help, "How to upload videos using the Vimeo mobile app" | https://help.vimeo.com/hc/en-us/articles/25318162053137-How-to-upload-videos-using-the-Vimeo-mobile-app | Android package/flow; no external-share claim |
| X API, "Create or Edit Post" | https://docs.x.com/x-api/posts/create-post | `made_with_ai` field description |
| Google Play, YouTube | https://play.google.com/store/apps/details?id=com.google.android.youtube | Package ID |
| Google Play, TikTok | https://play.google.com/store/apps/details?id=com.zhiliaoapp.musically | Package ID |
| Google Play, X | https://play.google.com/store/apps/details?id=com.twitter.android | Package ID |
| Google Play, Vimeo | https://play.google.com/store/apps/details?id=com.vimeo.android.videoapp | Package ID |
| Pornhub Help, "How To Upload Videos" | https://help.pornhub.com/hc/en-us/articles/4419870696083-How-To-Upload-Videos | Web upload flow; visibility; specs |
| Aylo DSA risk assessment (April 2026) | https://ei.phncdn.com/static/misc/legal/Risk_Assessment_for_Pornhub_April_2026_1784563392.pdf | AI self-declaration policy, disclosure below video, AI badge |

### 8.2 Secondary / non-official sources (accessed 2026-12-11)

| Source | URL | Status |
| --- | --- | --- |
| Public decompiled YouTube manifest (18.45.43, repackaged as `app.ext.android.youtube`) | https://gist.github.com/ilimon/2435558891ff00a2088c6730127c5802 | `[unavailable]` as official; component-name lead only |
| Public decompiled TikTok manifest (v16.6.4, obfuscated) | https://gist.github.com/Theoistic/d419667b1052c4c21e789341e085b5a0 | `[unavailable]` as official; historical component lead only |
| roboin.io, "How to set the 'Made with AI' label on X posts" (2026-03-03, updated 2026-06-09) | https://roboin.io/article/en/2026/03/03/how-to-add-a-made-with-ai-label-to-x-posts/ | `[unavailable]` as official; screenshots of the reported X UI |

## 9. Open questions and confidence

| Question | Current status | How to close |
| --- | --- | --- |
| Does the current YouTube Android build accept a shared video? | Conflicting: public manifest says yes; recorded emulator 20.10.41 says no handler. | Query + share on a current signed-in device; record version/region. |
| Which YouTube UI hosts the AI control in the main app? | Studio: **Attributes → AI use** (documented). Main app: **Show more**, exact label uncertain. | On-device upload flow; screenshot the control. |
| Does TikTok's raw intent (not Share Kit) enforce 360 s/1100 px? | Unknown; Share Kit limits are documented, raw intent limits are not. | Share a 10-minute 1080p clip; observe TikTok's rejection/trim. |
| Does X accept `video/mp4` or only `video/*`? | Unknown; no official contract. | Query both MIME types; share a disposable clip. |
| Is Vimeo a share target at all? | Unknown; no evidence found. | Query `com.vimeo.android.videoapp` for SEND `video/*`. |
| Does the Vimeo Android app expose the AI Content checkbox? | Not documented. | Inspect the app's video settings during upload. |
| What is Pornhub's exact AI form label? | Not published; policy wording is paraphrased. | Read the logged-in uploader; record the label/options. |
| Does a target read a `FileProvider` URI with only the intent grant? | Standard Android contract says yes; not tested here. | Share from a test APK with a private FileProvider URI. |
| Does a target read a MediaStore URI issued by the shell user? | The repository flags it as untested. | Run the ADB share and inspect the target's read result. |

Confidence summary: TikTok's intent shape is the only high-confidence external contract. YouTube's
component evidence is medium-low because it is version-old and contradicted by a recorded emulator
run. X's share target is low-medium (community only). Vimeo's share target is unknown. Pornhub is
web-only for this purpose.
