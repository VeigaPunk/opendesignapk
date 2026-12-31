# Contributing

Thanks for looking. This repository is one Android app (`app/`, `core/`, `feature/`) and one
host-side Python service (`gateway/`), joined by `CONTRACT.md`.

## Before you start

- **Licence.** There is no `LICENSE` file yet: the project owner has not chosen one. Until it
  appears, treat the code as all rights reserved and do not reuse it. Opening an issue before a
  large change is the quickest way to find out whether it will be accepted.
- **Security.** Do not report a vulnerability in a public issue. See [`SECURITY.md`](SECURITY.md).
- **Contract first.** `CONTRACT.md` is the authority for every gateway route, DTO and rule. A change
  that crosses the app/gateway boundary starts there, then lands in the gateway with tests, then in
  the app.

## Prerequisites

- JDK 21 and an Android SDK with platform 36 (`local.properties` with `sdk.dir=…` is gitignored).
- Python 3.11 or newer and [uv](https://docs.astral.sh/uv/).
- FFmpeg and ffprobe; Chromium for cover composition.
- A `trndsttr-media` checkout next to this repository. The gateway sources it from
  `../trndsttr-media`:

  ```sh
  git clone https://github.com/VeigaPunk/trndsttr-media.git ../trndsttr-media
  ```

  An existing checkout elsewhere is fine through a link: `ln -s /path/to/trndsttr-media ../trndsttr-media`.
  The published `trndsttr-media` `main` is behind the checkout the gateway is developed against: it
  lacks `generate.py`, `compose.py`, `clients/amr.py` and `upload.py`'s `DEFAULT_TOKEN_ENV`, so a
  fresh clone of that branch cannot run the gateway. Use a checkout that has every module the
  gateway workflow checks (`generate.py`, `compose.py`, `clients/{amr,vimeo,webbridge}.py`,
  `upload.py`) and `DEFAULT_TOKEN_ENV` in `upload.py`; the workflow reads the `TRNDSTTR_MEDIA_REF`
  variable to pick the branch it checks out, and a manual run can override it for that run with
  `gh workflow run gateway.yml -f trndsttr_media_ref=<branch>`.

## Build and test

The commands below are exactly what `.github/workflows/` runs.

App:

```sh
./gradlew :app:assembleDebug testDebugUnitTest lintDebug
```

This needs no `gh`: without `tools/gh/build.sh` a debug build signs in to GitHub with a token instead. Release builds
need it, see `docs/RELEASING.md`.

`lintDebug` runs on every module because `:app` depends on all of them; `abortOnError` is on, so a
new lint error fails the build. `assembleRelease` additionally runs R8 and needs a
`keystore.properties` at the repository root to sign (gitignored; see `README.md`).

One test, `MockCloudScriptTest`, starts `tools/mock-cloud.py` and needs `python3`; without it that test is
skipped. To try standalone mode by hand, no key needed:

```sh
python3 tools/mock-cloud.py --self-test                 # the script checks itself
python3 tools/mock-cloud.py --key pretend-key-1234      # then, in another terminal:
adb reverse tcp:8899 tcp:8899
./gradlew :app:installDebug -PopdCloudUrl=http://127.0.0.1:8899
```

Gateway:

```sh
cd gateway
uv sync --locked
uv run ruff check .
uv run pytest -q
```

The suite is offline: no test may call a provider, the Open Design daemon or the network, and no
test may spend money. Cover composition and Open Design proxy behaviour are exercised through
stubs and local fixtures.

Workflows:

```sh
actionlint        # optional; validates .github/workflows/
```

## Module boundaries

```
:app → :feature:{studio,design,pipeline,library} → :core:{designsystem,data,network,model}
```

- Features depend only on `:core:*`, never on each other. Shared UI goes in `:core:designsystem`,
  shared state and caching in `:core:data`, DTOs and route objects in `:core:model`.
- One codec (`OpdJson`), one error type (`GatewayException`), routes as relative strings in
  `GatewayApi`. `docs/ARCHITECTURE.md` explains the conventions and the app shell.
- The gateway keeps transport, jobs, the asset store and authorization; all media, composition and
  publishing work stays in `trndsttr_media`.

## Change rules

- Keep a pull request to one area. A gateway route with no app change is a fine PR; a refactor that
  touches every module is not.
- No secrets, API keys, device tokens, pairing codes, keystores or certificates in a commit, a test fixture or
  a log. Tests that need a token generate one.
- No absolute host paths in code, docs, tests or workflows. Paths under the data directory, `$HOME`
  and the repository are relative, and the gateway dependency is sourced from `../trndsttr-media`.
- New dependencies need a reason and a licence that the in-app licence list and `NOTICE` can carry.
- Paid provider calls are never part of a test or a CI run.
- Screenshots and fixtures in `research/` are sanitized: disposable IDs, no credentials, no host
  paths, no personal data.

## Commit messages

`Area: imperative summary`, ≤ 72 characters, with a body that says what changed and why when it is
not obvious. Existing history is the model:

```
Gateway: refuse an unsupported model parameter instead of dropping it
Pipeline: trim over-limit metadata and report what was cut
Library: keep the zoom level across rotation
```

Squash fixups before asking for review. Do not rewrite history that is already on `main`.

## Pull requests

Describe what you ran (the exact commands and their result) and what you could not verify. If a
change is user-visible, update `README.md` or `docs/ARCHITECTURE.md` in the same PR. If it changes
the gateway API, update `CONTRACT.md` first.
