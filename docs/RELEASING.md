# Releasing

What must be true before this repository is made public, and before an APK leaves the machine. It is
a checklist, not a policy: each item names the command that proves it.

## Before the repository goes public

1. **Choose a licence.** There is no `LICENSE` file. Until one exists the code is all rights
   reserved, `CONTRIBUTING.md` says so, and nothing else may imply otherwise. Adding a licence is an
   owner decision; `NOTICE` is not a licence and must not be read as one.
2. **Publish the dependency.** `gateway/pyproject.toml` sources `trndsttr-media` from
   `../../trndsttr-media`, and the gateway imports `generate.py`, `compose.py`,
   `clients/{amr,vimeo,webbridge}.py` and `upload.py`, and reads `upload.DEFAULT_TOKEN_ENV`. The
   public `trndsttr-media` `main` is older than that, so the gateway workflow fails with an
   explicit message until the current checkout is pushed (or `TRNDSTTR_MEDIA_REF` names a branch
   that has it). To try a branch for one run without setting the variable, dispatch the workflow
   with `gh workflow run gateway.yml -f trndsttr_media_ref=<branch>`.
3. **Scan the tree and the history.**

   ```sh
   tree=$(mktemp -d) && trap 'rm -rf "$tree"' 0
   git archive HEAD | tar -x -C "$tree"
   gitleaks dir "$tree" --redact=0
   gitleaks git . --log-opts=--all --redact=0
   trufflehog filesystem "$tree" --no-verification
   trufflehog git file://"$PWD" --no-verification
   ```

   A hit in a test fixture that uses `example.org` is still a hit: reword it before the commit that
   carries it is pushed, because history is what stays.
4. **Sweep host paths.**

   ```sh
   git grep -n -E '/(home|fast|Users|tmp)([^A-Za-z0-9_.-]|$)|~/(Proj|Projects)'
   ```

   Empty output is the target. The pattern keeps every root inside an alternation so that this line
   does not match itself, and ends each root with a separator or the end of the line so that a
   directory whose name merely begins with the same letters is not a hit. Fixtures that exist to
   prove scrubbing should use a neutral prefix such as `/srv/project` rather than a real account.
5. **Decide about the author email.** Every commit carries one. If the personal address should not
   be public, either set a `users.noreply.github.com` identity for future commits, or rewrite the
   history **before** the repository becomes public; after that, rewriting is not an option.
6. **Rotate development credentials.** Any provider key that was ever visible in a terminal, a log or
   a screenshot during development should be rotated, whatever the scan says.
7. **Regenerate `NOTICE`** if the app's licence list changes: it mirrors `Licenses.kt` row for row,
   plus the gateway's resolved packages and the licence texts. `NoticeTest` reads the repository's
   `NOTICE` and fails when a row, a licence name or one of the five texts drifts, so the check is
   `./gradlew :app:testDebugUnitTest --tests 'com.opdapk.licenses.*'`.
   `research/od-fixtures/README.md` records the third-party CC-BY-4.0 attribution for the captured
   catalogue entries.
8. **Turn on private vulnerability reporting** in the repository settings (Security → Advisories):
   `SECURITY.md` sends reporters there, and keeps a detail-free public issue as the fallback for
   when the form is unavailable.

## Cutting an APK

```sh
./gradlew :app:assembleDebug :app:assembleRelease testDebugUnitTest lintDebug
```

- `keystore.properties` stays local (gitignored). Without it the release artifact is
  `app-release-unsigned.apk`; with it the file is `app-release.apk`, so change the paths below to
  match. Never commit the keystore.
- Sideload packaging is one **universal** release-signed APK (no App Bundle and no ABI splits):
  R8 minifies code, the resource shrinker stays off for reproducible builds, and all four ABIs are
  kept so the same file installs on the x86_64 `andypip` guest and an arm64 phone. Copy the signed
  APK and its SHA-256 outside the repository for distribution; `adb install` it after uninstalling
  any differently signed copy.
- The release build runs R8 and disables `vcsInfo`, so the APK does not embed the checkout's HEAD.
- Inspect what actually shipped before publishing:

  ```sh
  python3 - <<'PY'
  import zipfile
  z = zipfile.ZipFile('app/build/outputs/apk/release/app-release-unsigned.apk')
  print([n for n in z.namelist() if 'LICENSE' in n.upper() or 'NOTICE' in n.upper()])
  print([n for n in z.namelist() if n.startswith('assets/licenses')])
  PY
  aapt2 dump resources app/build/outputs/apk/release/app-release-unsigned.apk \
    | grep -A1 'font/roboto_medium_numbers'
  ```

  The release artifact must carry `assets/licenses/{apache-2.0,checker-framework-mit,bsd-3-clause}.txt`,
  `assets/licenses/jakarta-inject-notice.md` and `assets/licenses/ofl-1.1.txt` (JetBrains Mono Nerd
  Font Mono NL); `META-INF/LICENSE.txt` holding the Checker Framework MIT text alone, not a merge
  of the Apache and BSD texts; `META-INF/NOTICE.md`; the per-artifact
  `META-INF/androidx/.../LICENSE.txt` files, eight in the artifact this checklist was written
  against (seven Apache-2.0 and the BSD-3-Clause protobuf text); and the Public Suffix List.
  The `assets/licenses` listing also prints `java-resources/META-INF/LICENSE.txt`: that is the build
  resource the packaging step copies to `META-INF/LICENSE.txt`, not one of the five licence texts on
  the screen. Media3 UI's font reaches the release artifact too, under an optimized name — `aapt2`,
  from the SDK's build-tools, resolves `font/roboto_medium_numbers` to `res/RV.ttf` with the debug
  build's bytes — so a `res/font` listing proves nothing either way. The eight bundled
  `jetbrains_mono_nl_*.ttf` files are the app's signature family; check their entries after R8
  resource optimization. The five texts are reproduced in `NOTICE`, and `NoticeTest` compares them
  with the assets byte for byte.
- A debug-signed and a release-signed build cannot replace each other: uninstall first, and expect to
  pair again.

## Gateway release checks

```sh
cd gateway
uv sync --locked
uv run ruff check .
uv run pytest -q
uv run opdgw serve --port 18791 --data-dir "$HOME/.local/state/opdgw-smoke" --od-url http://127.0.0.1:7476 &
uv run python scripts/smoke.py --base-url http://127.0.0.1:18791 --data-dir "$HOME/.local/state/opdgw-smoke"
```

`smoke.py` refuses Open Design mutations against any daemon other than the loopback test daemon it
names; point `--od-url` at that port, not at a daemon you care about.

If a frozen or vendored gateway is ever shipped, `NOTICE` has to grow the source-availability
statement for `certifi` (MPL-2.0) and the full texts for every bundled wheel.
