# The iPhone apps

`ios/` builds the Android app's own Kotlin for iPhone. The screens, the engine and the storage are the files
under `coder/`, `app/`, `feature/` and `core/`; nothing is written twice.

| Folder | What it is |
| --- | --- |
| `compat/` | The parts of Java, OkHttp and `android.net.Uri` that the engine uses, for Kotlin/Native. |
| `phone/` | The parts of Android that the screens use, made of the iPhone's own: WebView on WKWebView, pickers, notices, Keychain, pictures. |
| `code-core/`, `code/`, `connect-core/`, `connect/`, `design/`, `model/`, `studio-core/`, `studio/` | Gradle modules that take their sources from the Android ones. `code` and `studio` are the two apps. |
| `*/overrides/` | Files that take the place of the Android file with the same path. |
| `tools/port.py` | Copies the Android sources into `build/ported`, with the few changes listed in it. A change that no longer fits stops the build. |
| `App/`, `Studio/`, `UITests/`, `project.yml` | The apps around it, for XcodeGen, and the tests that use them in a simulator. |

On a Mac with Xcode 26 and JDK 21:

    bash tools/build-kit.sh code     # the Kotlin side, as build/OpdCode.xcframework; `studio` for OPD Studio
    xcodegen generate                # Opd.xcodeproj
    python3 tools/fixture.py 8791    # OPD Code's tests: a model server with prepared answers
    python3 ../tools/mock-cloud.py --key pretend-key-1234 & python3 tools/gateway.py 8792 SHOTS_DIR   # OPD Studio's

`.github/workflows/ios.yml` does all of it and leaves the IPAs as artifacts. They have no entitlements and an ad-hoc
signature; AltStore, SideStore or Sideloadly signs them with your own Apple ID.

On Linux, `../gradlew -p . :connect-core:linuxX64Test :code-core:linuxX64Test :studio-core:linuxX64Test` runs the Android apps' own tests against
`compat/`, and `:code:compileKotlinIosArm64 :studio:compileKotlinIosArm64` checks that everything still compiles.

## What differs from Android

- iOS lets an app work for about half a minute after you leave it. A build that needs longer pauses, saved, and goes on
  when you come back. The screen stays on while a build runs.
- Preview pages live under `opdcode://` and `opdstudio://` instead of `https://`, because WebKit lets no app answer for `https`.
- Keys are sealed with HMAC-SHA256 under a key in the Keychain, not with AES in the Android Keystore.
- There is no lasting notice while a build runs, and no colours from the wallpaper.
- OPD Studio saves a file to its own folder in the Files app, where Android has Downloads. What another app shares comes
  in through "Open with", not through the share sheet, which would need an extension that a free Apple ID cannot sign.
- iOS lets no app start another program, so GitHub's `gh` is not in the iPhone apps, and the model has no `gh` tool there.
  You connect GitHub with a token instead; pushing, repositories and pull requests are the same.
- There is no voice typing: the prompts have no microphone. iOS's own keyboard has one.
- A sign-in page opens in Safari's sheet inside the app, not in a browser next to it: iOS would stop an app in the
  background, and the page has to come back to it.
- An upload to a platform, to Drive or to GitHub that needs longer than the half minute stops when you leave. Keep the app open.
- A generation goes on at the provider when you leave; the phone waits for about half a minute and looks again when you
  come back.
