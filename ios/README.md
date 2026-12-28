# The iPhone apps

`ios/` builds the Android app's own Kotlin for iPhone. The screens, the engine and the storage are the files
under `coder/` and `core/`; nothing is written twice. OPD Code is here; OPD Studio is to follow.

| Folder | What it is |
| --- | --- |
| `compat/` | The parts of Java, OkHttp and `android.net.Uri` that the engine uses, for Kotlin/Native. |
| `phone/` | The parts of Android that the screens use, made of the iPhone's own: WebView on WKWebView, pickers, notices, Keychain, pictures. |
| `code-core/`, `design/`, `code/` | Gradle modules that take their sources from `../coder` and `../core`. |
| `*/overrides/` | Files that take the place of the Android file with the same path. |
| `tools/port.py` | Copies the Android sources into `build/ported`, with the few changes listed in it. A change that no longer fits stops the build. |
| `App/`, `UITests/`, `project.yml` | The app around it, for XcodeGen, and the tests that use it in a simulator. |

On a Mac with Xcode 26 and JDK 21:

    bash tools/build-kit.sh        # the Kotlin side, as build/OpdCode.xcframework
    xcodegen generate              # OpdCode.xcodeproj
    python3 tools/fixture.py 8791  # a model server with prepared answers, for the UI tests

`.github/workflows/ios.yml` does all of it and leaves the IPA as an artifact. It has no entitlements and an ad-hoc
signature; AltStore, SideStore or Sideloadly signs it with your own Apple ID.

On Linux, `../gradlew -p . :code-core:linuxX64Test` runs the Android app's engine tests against `compat/`, and
`:code:compileKotlinIosArm64` checks that everything still compiles.

## What differs from Android

- iOS lets an app work for about half a minute after you leave it. A build that needs longer pauses, saved, and goes on
  when you come back. The screen stays on while a build runs.
- Preview pages live under `opdcode://` instead of `https://`, because WebKit lets no app answer for `https`.
- Keys are sealed with HMAC-SHA256 under a key in the Keychain, not with AES in the Android Keystore.
- There is no lasting notice while a build runs, and no colours from the wallpaper.
