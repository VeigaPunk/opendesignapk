# Releasing

What must be true before this repository is made public, and before an APK leaves the machine. It is
a checklist, not a policy: each item names the command that proves it.

## Before the repository goes public

1. **Choose a licence.** There is no `LICENSE` file. Until one exists the code is all rights
   reserved, `CONTRIBUTING.md` says so, and nothing else may imply otherwise. Adding a licence is an
   owner decision; `NOTICE` is not a licence and must not be read as one.
2. **Publish the dependency.** `gateway/pyproject.toml` sources `trndsttr-media` from
   `../../trndsttr-media`, and the gateway imports `generate.py`, `compose.py` and
   `clients/{amr,vimeo,webbridge}.py`. The public `trndsttr-media` `main` is older than that, so the
   gateway workflow fails with an explicit message until the current checkout is pushed (or
   `TRNDSTTR_MEDIA_REF` names a branch that has it).
3. **Scan the tree and the history.**

   ```sh
   git archive HEAD | tar -x -C /tmp/tree
   gitleaks dir /tmp/tree --redact=0
   gitleaks git . --log-opts=--all --redact=0
   trufflehog filesystem /tmp/tree --no-verification
   trufflehog git file://"$PWD" --no-verification
   ```

   A hit in a test fixture that uses `example.org` is still a hit: reword it before the commit that
   carries it is pushed, because history is what stays.
4. **Sweep host paths.**

   ```sh
   git grep -n -e '/home' -e '/fast' -e '~/Proj'
   ```

   Empty output is the target. Fixtures that exist to prove scrubbing should use a neutral prefix
   such as `/srv/project` rather than a real account.
5. **Decide about the author email.** Every commit carries one. If the personal address should not
   be public, either set a `users.noreply.github.com` identity for future commits, or rewrite the
   history **before** the repository becomes public; after that, rewriting is not an option.
6. **Rotate development credentials.** Any provider key that was ever visible in a terminal, a log or
   a screenshot during development should be rotated, whatever the scan says.
7. **Regenerate `NOTICE`** if the app's licence list changes: it mirrors `Licenses.kt` row for row,
   plus the gateway's resolved packages and the licence texts. `research/od-fixtures/README.md`
   records the third-party CC-BY-4.0 attribution for the captured catalogue entries.
8. **Turn on private vulnerability reporting** in the repository settings (Security → Advisories):
   `SECURITY.md` tells reporters to use it and nothing else.

## Cutting an APK

```sh
./gradlew :app:assembleDebug :app:assembleRelease testDebugUnitTest lintDebug
```

- `keystore.properties` stays local (gitignored). Without it the release artifact is
  `app-release-unsigned.apk`; never commit the keystore.
- The release build runs R8 and disables `vcsInfo`, so the APK does not embed the checkout's HEAD.
- Inspect what actually shipped before publishing:

  ```sh
  python3 - <<'PY'
  import zipfile
  z = zipfile.ZipFile('app/build/outputs/apk/release/app-release-unsigned.apk')
  print([n for n in z.namelist() if 'LICENSE' in n.upper() or 'NOTICE' in n.upper()])
  print([n for n in z.namelist() if n.startswith('assets/licenses')])
  print([n for n in z.namelist() if n.startswith('res/font')])
  PY
  ```

  The release artifact must carry `assets/licenses/{apache-2.0,checker-framework-mit,bsd-3-clause}.txt`
  and `assets/licenses/jakarta-inject-notice.md`, a merged `META-INF/LICENSE.txt` plus
  `META-INF/NOTICE.md`, the Public Suffix List, and no unused Media3 layouts or font. The same four
  texts are reproduced in `NOTICE`; compare them against the assets before publishing.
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

`smoke.py` refuses any Open Design daemon other than the loopback test daemon it names; point
`--od-url` at that port, not at a daemon you care about.

If a frozen or vendored gateway is ever shipped, `NOTICE` has to grow the source-availability
statement for `certifi` (MPL-2.0) and the full texts for every bundled wheel.
