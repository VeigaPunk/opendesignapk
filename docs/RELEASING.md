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
tools/gh/build.sh      # GitHub's command line tool for phones; needs Go and an Android NDK
tools/tinyasr/build.sh # the speech recognition for phones; needs rustup and an Android NDK
./gradlew :app:assembleDebug :app:assembleRelease testDebugUnitTest lintDebug
```

- `tools/gh/build.sh` puts `libgh.so` for arm64 and its licences into `core/connect/gh`, which is ignored by git. A release
  build stops without them. To take a newer version, change `VERSION` and `SUM` there, the rows in both `Licenses.kt` and in
  `NOTICE`; the licence tests compare them.
- `tools/tinyasr/build.sh` puts `libopdvoice.so` into `core/voice/native`, which is ignored by git too, and a release build
  stops without it. To take a newer version, change `COMMIT` there and the same rows, set `VERSION` in `packs.py` to what its
  `tinyasr_version()` says, write the list of languages again with `packs.py`, and run `LiveVoiceCheck` with recordings.

- `keystore.properties` stays local (gitignored). Without it the release artifact is
  `app-release-unsigned.apk`; with it the file is `app-release.apk`, so change the paths below to
  match. Never commit the keystore.
- Sideload packaging is one **universal** release-signed APK (no App Bundle and no ABI splits):
  R8 minifies code, the resource shrinker stays off for reproducible builds, and all four ABIs are
  kept so the same file installs on the x86_64 `andypip` guest and an arm64 phone. Publish the
  signed APK and its SHA-256 on the orphan `downloads` branch, which holds nothing else and which
  the README links to, and keep APKs off `main`; `adb install` it after uninstalling
  any differently signed copy.
- The release build runs R8 and disables `vcsInfo`, so the APK does not embed the checkout's HEAD.
- `bricolage_grotesque.ttf`, `instrument_sans.ttf` and `instrument_sans_italic.ttf` are the upstream
  variable fonts with every axis but the weight pinned by `tools/instance-fonts.py`, which checks the
  upstream files and always gives the same bytes.
- The eight bundled `jetbrains_mono_nl_*.ttf` weights are deterministic subsets of the full
  upstream JetBrains Mono Nerd Font Mono NL 3.5.1 files: `tools/subset-fonts.py` keeps every
  non-PUA BMP codepoint (1,570 codepoints / 1,605 glyphs per weight), hinting, layout tables,
  the `.notdef` outline and the Windows name/licence records, and drops the 10,610 Nerd Font PUA
  icon codepoints that no shipped source uses. Compose falls back to the system font for glyphs
  outside the subset (including Nerd PUA icons) in free-form user text. The subset TTFs are
  committed so the build never needs fontTools; regenerate in place with
  `python3 tools/subset-fonts.py` (requires `fonttools`; it reads the full upstream files from
  git tag `v0.1.3`, or `--source-dir DIR`, and verifies their pinned SHA-256), and verify the
  committed bytes with `python3 tools/subset-fonts.py --check`.
- Packaging trims dead weight without the resource shrinker: `androidResources.localeFilters`
  keeps only the default/English configuration because the app has no localized resources;
  `packaging.resources.excludes` drops `DebugProbesKt.bin` and `META-INF/*.version` stamps; the
  unused `androidx.webkit` dependency and redundant direct declarations (`exifinterface`,
  `documentfile`, `camera-compose`, `material3-adaptive-layout`, `material3-adaptive-navigation`,
  `material3-window-size-class`) are not declared. Keep `META-INF/LICENSE.txt`,
  `META-INF/NOTICE.md`, the eight androidx `LICENSE.txt` texts, the R8-renamed service descriptors
  and `assets/` intact; dex and native libraries stay stored and all four ABIs stay in the one
  universal APK.
- Preflight checks for the packaging changes: `python3 tools/subset-fonts.py --check` and
  `./gradlew :app:testDebugUnitTest --tests 'com.opdapk.licenses.*'`.
- Measured packaging profile (v0.1.3 tree, signed universal release APK, 2026-12-17):
  APK 19,972,196 B -> 8,459,908 B (-11,512,288 B, -57.6%). The eight font weights go from
  19,949,068 B raw / 11,188,343 B deflated to 1,337,840 B raw / 628,025 B deflated;
  `resources.arsc` goes from 1,074,836 B to 176,436 B stored (84 non-default dependency locales
  dropped, 1,978 -> 1,959 resources); `classes.dex` goes from 6,989,868 B to 6,963,920 B stored;
  `META-INF/` goes from 120 to 15 entries; `res/` non-font (400 files, 283,973 B raw / 163,354 B
  deflated), 16 native libraries in four ABIs (235,844 B stored), all five licence texts,
  `META-INF/LICENSE.txt`, `META-INF/NOTICE.md` and Media3's `roboto_medium_numbers.ttf` are
  unchanged. All 525 unit tests across 62 files pass (including `com.opdapk.licenses.*`: 10
  `LicensesTest` + 2 `NoticeTest`).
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
  `assets/licenses/jakarta-inject-notice.md` and `assets/licenses/ofl-1.1.txt` (the bundled
  fonts); `META-INF/LICENSE.txt` holding the Checker Framework MIT text alone, not a merge
  of the Apache and BSD texts; `META-INF/NOTICE.md`; the per-artifact
  `META-INF/androidx/.../LICENSE.txt` files, eight in the artifact this checklist was written
  against (seven Apache-2.0 and the BSD-3-Clause protobuf text); and the Public Suffix List.
  The `assets/licenses` listing also prints `java-resources/META-INF/LICENSE.txt`: that is the build
  resource the packaging step copies to `META-INF/LICENSE.txt`, not one of the five licence texts on
  the screen. Media3 UI's font reaches the release artifact too, under an optimized name — `aapt2`,
  from the SDK's build-tools, resolves `font/roboto_medium_numbers` to `res/RV.ttf` with the debug
  build's bytes — so a `res/font` listing proves nothing either way. The eight bundled
  `jetbrains_mono_nl_*.ttf` files are the code font, committed as the deterministic
  subsets produced by `tools/subset-fonts.py`; after R8 resource optimization `aapt2 dump
  resources` resolves each weight to its `res/<name>.ttf` entry. Compose falls back to the system
  font for text outside the subset (for example Nerd Font PUA icons); spot-check
  `· — … → × – • − ≤ € £` and Latin/diacritic text on a device. The five texts are reproduced in
  `NOTICE`, and `NoticeTest` compares them with the assets byte for byte.
- A debug-signed and a release-signed build cannot replace each other: uninstall first, and expect to
  pair again.
- From 0.1.5 the release certificate is new. `apksigner verify --print-certs` must show SHA-256
  `f04ff914a03dcb8da17715f2c0e22cb82f10f48b891d991d5da5639635448a3b`. A copy of 0.1.4 or older has to
  be uninstalled before 0.1.5 installs; the gateway keeps every project, asset and job.
- Stage the signed APK outside the repository as `opd-studio-<version>-release.apk` with a
  `SHA256SUMS.txt` (a `# <file> <bytes> bytes` comment line plus the canonical `sha256sum` line) and
  a `release-notes-<version>.md`, and check `sha256sum -c SHA256SUMS.txt` before publishing. If a
  release-blocking fix lands after the build, rebuild, rerun the unit tests, replace the staged APK
  and update the checksum and notes; do not ship an older artifact with new docs.
- Any change to a shared network helper needs a device/release smoke in addition to JVM unit tests:
  Android throws on main-thread socket reads (`NetworkOnMainThreadException`), which JVM tests do
  not exercise (v0.1.4's raw file and transcript reader hit this until `rawCall` wrapped its body
  read in `Dispatchers.IO`).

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
