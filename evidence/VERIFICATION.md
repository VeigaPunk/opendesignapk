# OPD Studio — integrated device verification

Branch `tower/apk/verify`, cut from `main` at `460e19a`. No source change; this file is the only addition.

## What was run

| Item | Value |
| --- | --- |
| Build | `./gradlew :app:assembleDebug` in this worktree, `BUILD SUCCESSFUL in 18s` |
| APK | `app/build/outputs/apk/debug/app-debug.apk`, installed on the device with `adb install -r` (`Success`) |
| Device | `emulator-5594`, AVD `opdapk36-verify` (a copy of `opdapk36` taken for this pass), 1080×2400, density 420 |
| Gateway | live `opdgw` on the host, reached from the device as `http://10.0.2.2:8790` |
| Paid calls | one image generation (`nano-banana-2-lite`, published price $0.042). No video, no audio |
| Driver | `/fast/scratch/opdapk/verify/ui.py` (uiautomator dump, taps the smallest clickable node around a label) |
| Screenshots | `/fast/scratch/opdapk/verify/shots/`, one file per claim below |

The emulator named in the brief (port 5592) was in use by the polish pass, so this pass ran on its own
device and never stopped 5592.

## Verified

### 1. Pairing by deep link — verified

- Command: `adb shell "am start -a android.intent.action.VIEW -d 'opdapk://pair?url=http%3A%2F%2F10.0.2.2%3A8790&code=<8 digits>&fp=none'"`, code from `opdgw pair --url http://10.0.2.2:8790`.
- `02-pair-deeplink-prefilled.png`: "Pair a gateway" opens with `http://10.0.2.2:8790` and the eight-digit code filled in, no camera started.
- `03-after-pair-tap.png`: after tapping **Pair**, Studio opens with the model catalogue loaded from the gateway.
- `00-state-check.png` (taken on the first, wrongly addressed device run; see "Notes"): Settings shows Address `10.0.2.2:8790`, State `Online`, `No certificate pin — loopback only`.
- A link whose `code` was cut off by the shell (`&` left unquoted) opened the form with "That link is missing the gateway address or the code — type them below." This was read from a uiautomator dump, not kept as a screenshot.
- Not verified: QR camera pairing (the emulator has no camera to point at a code).

### 2. Studio — verified

| Claim | Screenshot | Observed |
| --- | --- | --- |
| Model pick | `05-studio-model-picked-schema-form.png` | `nano-banana-2-lite` selected; parameters change to that model's schema |
| Schema form | `06-studio-output-size-menu.png`, `07-studio-params-set.png` | Output size list (1:1 · 1K … 21:9 · 1K), Thinking Level, Seed; `16:9 · 1K` set |
| Cost confirmation | `08-studio-cost-confirm.png` | "Confirm generation", Model `nano-banana-2-lite`, Estimate `$0.042 per image`, "38 of 40 paid generations left today." |
| Progress | `09-studio-progress-a.png` | "Image generation · Running · generating", progress bar, "Stop waiting" with its billing note |
| Result renders the image | `11-studio-progress-b.png` | Job `Done`, `amr-nano-banana-2-lite-…png`, the generated lake-and-cabin picture is drawn |
| Provenance | `13-studio-result-provenance.png`, `14-studio-result-zoomed.png` | "Where this came from", AI-generated notice, Model, Provider, Provider task, Dimensions `1376×768`, Finished |
| Cover compose from that image | `15-cover-tab.png` … `19-cover-compose-progress.png` | Template, platform, background picked from Library, title and subtitle typed; job `Done`, `pornhub-cover.jpg` shows the title over the generated picture |

### 3. Design — verified

| Claim | Screenshot | Observed |
| --- | --- | --- |
| Create a project | `21-design-new-project.png`, `23-design-project-created.png` | "Verify Lake Card" created; detail opens with Overview, Files, Conversations, Export |
| Start a run | `24-design-run-composer.png`, `25-design-run-message-typed.png` | Agent `AMR`, model `deepseek-v4.1-flash`, message typed, **Start run** |
| Live run screen | `26-design-run-live-a.png` | `Running`, Step "Waiting for first output", stages, notes |
| Run completes in that screen | `28-design-run-final.png` | `Succeeded`, Exit code `0`, three stages "Done · converged", answer shown |
| Sandboxed preview | `30-design-preview.png` | `index.html` rendered: gradient band, title "Stillwater Lake Cabin", paragraph; no error page |
| Export into Library | `31-design-export-sheet.png`, `32-design-export-html-running.png`, `33-design-export-html-done.png`, `34-library-after-export.png` | HTML page "Ready to export"; job `Done`; "Saved to Library · index.html · 2 KB"; **Open Library** lands on the Library with `index.html` as the first row |

### 4. Pipeline — partly verified

| Claim | Screenshot | Observed |
| --- | --- | --- |
| Setup | `70-pipeline-setup.png`, `71-pipeline-asset-selected.png`, `72-pipeline-platform-vimeo.png` | generated image selected, Vimeo selected, its limits, disclosure step and transports shown |
| Probe | `73-pipeline-probe.png` | `Done`, "1 stream probed · png_pipe", codec png, 1376 × 768 |
| Plan | `74-pipeline-plan.png` | `Done`, "Re-encode planned · 1920 × 1080" |
| Render | `76-pipeline-render.png` | `Done`, "Rendered vimeo-landscape.mp4 · 9 checks passed", 1920 × 1080, 151.2 kB |
| Verify | `77-pipeline-verify-rendered.png` | `Done`, "All 6 checks passed", six named check rows with their details |
| Metadata | `78-pipeline-metadata-editor.png`, `80-pipeline-metadata-result.png`, `81-metadata-document-detail.png` | title `Quiet Mornings`; job `Done`; "Metadata written · vimeo-metadata.json"; the document shows the disclosure field, value `true`, operator step |
| Disclosure sheet | `81-pipeline-disclosure-sheet.png` | "AI-generated content", the Vimeo step, an unticked acknowledgement box, **Acknowledge** disabled |
| Share is gated | `86-pipeline-share-sheet.png` | tapping **Open the share sheet** without an acknowledgement opens the disclosure sheet instead of the chooser |

### 5. Library — verified

| Claim | Screenshot | Observed |
| --- | --- | --- |
| List with thumbnails | `34-library-after-export.png`, `35-library-list-view.png`, `46-library-after-upload.png` | grid and list; image thumbnails render, video row shows a duration badge |
| Image detail with provenance | `36-library-image-detail.png`, `37-library-image-detail-provenance.png`, `41-library-image-provenance-ai.png` | zoom row, Details (Kind, Type, Size, Dimensions, SHA-256, Added, Origin), "How it was made", AI-generated notice, Model, Provider, prompt, output rows |
| Video plays | `49-library-video-controls.png`, `50-library-video-playing.png` | controls show `00:00 · 00:06`, then `00:04 · 00:06` with a pause icon and the handle two-thirds along |
| Video seeks | `56-library-video-paused.png`, `59-library-video-after-rewind.png` | paused at `00:00`; the rewind control moved the position to `00:01 · 00:06` |
| Upload a file | `42-library-upload-picker.png` … `46-library-after-upload.png` | system picker, `verify-sample-video.mp4`, "144 kB of 144 kB", "Added to the library" |
| Job detail | `61-library-jobs-list.png`, `62-library-job-detail.png` | Jobs tab with kind filters; detail with Job ID, Kind, Status, Created, Updated, Provider task ID, Assets produced, Result |

### 6. AppShell — partly verified

| Claim | Screenshot | Observed |
| --- | --- | --- |
| Activity sheet with a running job | `10-appshell-activity-sheet-running.png` | badge "1", sheet titled "Activity" with the cancel note; the running image job first with a progress bar and **Cancel…** |

## Not verified

- **AI draft in Metadata.** **Draft with AI** was tapped three times (through its clickable node and by coordinate); after 14–32 s no "Drafted with …" message, no error and no change to Description or Tags was on screen (`79-pipeline-metadata-drafted.png`). It is not known whether the tap reached the button or the call failed without a message.
- **Dry run after acknowledging the disclosure.** The only dry run reached the gateway with no title and answered "title is required for a Vimeo API upload" (`82-pipeline-dry-run-no-ack.png`). The acknowledgement box was never ticked, so no acknowledged dry run was observed.
- **The gateway's `disclosure_unacknowledged` dialog.** Never triggered, for the reason above.
- **The Android share sheet itself.** Only the gate in front of it was observed.
- **A render or verification failure with `error.detail.checks`.** The 31-byte `sample-video-with-a-really-long-name-that-keeps-going.mp4` in the library was not selected before the pass ended.
- **Metadata over the platform limits.** Not run.
- **Dark, font scale 2.0 and landscape for the four areas.** Not run; the device stayed in light, 1.0, portrait.
- **Revoking the current device and returning to pairing.** Not run.
- **Loudness step.** Not run.

## Defects found (not fixed; file and line)

1. `feature/studio/src/main/kotlin/com/opdapk/feature/studio/ui/MediaViewer.kt:133` — the image box is `.aspectRatio(1f)`, so a 16:9 result is letterboxed to about half the box's height (`11-studio-progress-b.png`, `12-studio-result-provenance.png`). Zooming fills the box (`14-studio-result-zoomed.png`).
2. `feature/studio/src/main/kotlin/com/opdapk/feature/studio/ui/AssetPickerSheet.kt:136-141` — file names are drawn over the thumbnails with no scrim and clipped to one line, so the start of long names is lost and dark names are unreadable (`16-cover-background-picker.png`). One tile showed a broken-image placeholder; the logcat window captured for that moment held seven successful thumbnail fetches and no failure line.
3. `feature/design/src/main/kotlin/com/opdapk/feature/design/ProjectDetailScreen.kt:459,466` — Overview reads "No runs yet" after a succeeded run, while Entry page and Files show its `index.html` (`29-design-project-after-run.png`).
4. `feature/design/src/main/kotlin/com/opdapk/feature/design/RunDetailScreen.kt:264,407` — a terminal run still shows Step "Streaming" (`28-design-run-final.png`).
5. `feature/design/src/main/kotlin/com/opdapk/feature/design/RunDetailScreen.kt:565` — the answer appeared to show literal `**` markers around "Plan", "Deliverable:" and "Direction:" (`28-design-run-final.png`). Worth a closer look before it is called a bug.
6. Pipeline step chips run past the right edge with no hint that the row scrolls (`76-pipeline-render.png`, `78-pipeline-metadata-editor.png`).
7. Library filter chips "Document" and "Composed" are cut at the right edge (`34-library-after-export.png`); the Upload button sits over the last visible card.

## Notes

- A render from a still image produces a clip the app reports as `Duration 0:00 · 0.0 s` (151 kB, 1920 × 1080). Verify passes it because the platform limit is an upper bound.
- The first driver script of this pass had the wrong device serial and sent one force-stop with a plain launch, two pairing links and one Settings tap to the other lane's emulator before it was corrected; nothing was typed or confirmed there. The pass then ran only on its own device.
- Sending a pairing link through `adb shell am start -d` needs the whole URI quoted inside the remote shell, otherwise the shell drops everything after the first `&`.
