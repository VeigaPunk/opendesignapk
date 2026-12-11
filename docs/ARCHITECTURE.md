# Architecture

OPD Studio is one Android app over a host-side gateway. The app never holds a provider secret: it
holds one per-device bearer token for `opdgw`, and every AMR call, Open Design call and publishing
step happens on the host.

```
:app ──► :feature:{studio,design,pipeline,library} ──► :core:{designsystem,data,network,model}
                                                              └─ all four depend on :core:model only
```

Features never depend on each other. Everything they share travels through `:core:model` (DTOs and
route objects) and `:core:data` (state).

## Modules

| Module | Contains | Depends on |
| --- | --- | --- |
| `:core:model` | `@Serializable` DTOs named after the JSON (`Job`, `Asset`, `Platform`, `AmrModel`, AMR/compose/media request bodies, `ErrorBody`), JsonObject-backed Open Design wrappers (`OdProject`, `OdRun`, `OdDesignSystem`, `OdCatalog`), `GatewayEvent`, cross-feature route objects (`StudioRoute`, `DesignRoute`, `PipelineRoute`, `LibraryRoute`), and `OpdJson` | kotlinx-serialization only |
| `:core:network` | `GatewayApi` (one function per gateway route), `GatewayClient` (pinned OkHttp, SSE with backoff), `GatewayException`, `UploadSource` | `:core:model`, OkHttp |
| `:core:data` | `PairingStore` (Android Keystore-wrapped token in DataStore), `GatewayRepository` (connection state machine), `JobsRepository` (SSE-fed job/asset cache), `SettingsRepository`, `AppGraph` + `LocalAppGraph` | `:core:network`, DataStore, Compose runtime |
| `:core:designsystem` | Brand theme (light/dark, dynamic color option), type, spacing, shapes, and the shared components (`JobProgressCard`, `AssetThumbnail`, `ErrorState`, `EmptyState`, `SchemaForm`, `ConfirmCostSheet`, `DisclosureAckSheet`, skeletons) | `:core:model`, Compose, Coil |
| `:feature:studio` | AMR image/video generation, schema-driven parameters, references, cost confirmation, cover composition | `:core:*` |
| `:feature:design` | Open Design projects, runs, sandboxed previews, exports, design systems / skills / plugins / templates / brands, clip | `:core:*` |
| `:feature:pipeline` | Platform picker, probe → plan → render → verify → loudness → metadata → upload/share with the disclosure gate | `:core:*` |
| `:feature:library` | Asset grid, filters, detail (zoom, Media3 player), provenance, jobs, push/send/reference actions | `:core:*` |
| `:app` | `MainActivity`, the adaptive shell (`NavigationSuiteScaffold`), onboarding and pairing (QR scan, deep link `opdapk://pair`, manual entry), settings, licences, share targets | all of the above |

## Conventions

- **One codec.** `OpdJson` ignores unknown fields and coerces unknown enum values to a declared
  default, so a gateway that adds a field or a state cannot break a live screen.
- **One error type.** Every failed call throws `GatewayException(code, message, retryable,
  httpStatus, detail)`. `confirmation`, `isUnauthorized`, `isDisclosureUnacknowledged` and
  `isTransport` are derived, so screens branch on meaning, not on strings.
- **Routes are relative strings.** `GatewayApi` takes contract paths (`/projects`, not
  `/v1/od/projects`); the client owns the base URL, the bearer and pinning.
- **Open Design payloads are raw-first.** Daemon DTOs drift, so each wrapper keeps the original
  `JsonObject` and exposes typed accessors. Nothing throws when a field moves.
- **State lives in `:core:data`.** Screens observe `StateFlow`s; the originals come from the
  gateway, are updated by `/v1/events`, and are refetched on every reconnect. No screen invents
  server state.
- **Feature entry points** are `NavGraphBuilder.<feature>Graph(nav: NavHostController)` with the
  matching `@Serializable` route object as the start destination, so `:app` composes the graph
  without knowing feature internals.

## Security posture

- Cleartext HTTP is allowed only to loopback (`127.0.0.1`, `localhost`, `10.0.2.2`) through the
  network security config; a network gateway must present TLS.
- A paired gateway's leaf certificate SHA-256 is pinned from the pairing QR; the client trusts
  exactly that leaf and no other, and never follows a redirect.
- The device token is AES-GCM sealed by a key that never leaves the Android Keystore, stored
  base64 in DataStore. A lost key means the device must pair again.
- SSE frames, JSON bodies and asset downloads are size-capped; previews load in a sandboxed
  WebView without `allow-same-origin`.
- The disclosure rule is enforced in the app as well as the gateway: uploading or sharing a
  synthetic asset requires an explicit acknowledgement of the platform's AI-generated step.
