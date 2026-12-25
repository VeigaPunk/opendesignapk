# Launcher and splash icons

The Android launcher icon and splash mark use the official Open Design mark, adapted to the
Android adaptive-icon and splash-screen resource formats. The existing resource names are kept,
so the manifest and theme references are unchanged.

## Source

- Repository: <https://github.com/nexu-io/open-design>
- Pinned commit: `5898d2fe6b4fe3696dac5b813a52a2ddeabbff45`

Inspected source files:

| Source file | SHA-256 | What it is |
| --- | --- | --- |
| `apps/web/public/app-icon.png` | `3141cc3b348ac538c68d615cde8cf642abc0b1fb60f44a520853b499982a74cb` | Official app icon referenced by `apps/web/app/layout.tsx` as both `icon` and `apple`; source of the `#13120A` background colour and the mark proportions. |
| `apps/web/public/logo-mark.svg` | `922d2643ed66e24c9587766a4371232a304fdc48402f3ddc0c29f4c3f1631a30` | White Open Design mark on a `#202020` rounded square (`viewBox` 256); source of the foreground vector paths. |
| `apps/web/public/brand-icon.svg` | `f6d92053b3ea02d4c71199e6459f50d4ae6516b6f253ce0ee23f0d129e471b24` | Monochrome Open Design glyph (`viewBox` 82), inspected as the monochrome reference; the Android monochrome layer uses the same adapted ring-and-arrow paths as the foreground. |

## Licence

The Open Design artwork is licensed under Apache-2.0. The full licence text is bundled at
`app/src/main/assets/licenses/apache-2.0.txt` and reproduced in `NOTICE`, which also carries the
attribution for these adapted icons.

## Adaptation

- **Adaptive background:** `#13120A`, sampled from `app-icon.png`, replacing the source
  `#202020` rounded square.
- **Adaptive foreground:** white (`#FFFFFF`) vector paths, roughly 47dp square centred at
  (54, 54) in the 108dp / 108-unit viewport; the whole mark fits inside the 66dp safe-zone
  circle.
- **Monochrome icon:** white (`#FFFFFF`) vector paths; Android tints this layer with the system
  theme colour.
- **Splash mark:** white (`#FFFFFF`) vector paths on the unchanged `#0D1414` splash background.
- **Bundled form:** only adapted Android vector paths are bundled; no source PNG or SVG file is
  copied verbatim.

## File mapping

| Repository path | Role |
| --- | --- |
| `app/src/main/res/drawable/ic_launcher_foreground.xml` | Adaptive launcher foreground vector (108dp, viewport 108), white mark. |
| `app/src/main/res/drawable/ic_launcher_monochrome.xml` | Adaptive launcher monochrome vector (108dp, viewport 108), white mark. |
| `app/src/main/res/drawable/ic_splash_mark.xml` | Splash-screen animated icon vector, white mark. |
| `app/src/main/res/mipmap-anydpi/ic_launcher.xml` | Adaptive icon: `ic_launcher_background`, foreground and monochrome layers. |
| `app/src/main/res/mipmap-anydpi/ic_launcher_round.xml` | Round adaptive icon using the same three layers. |
| `app/src/main/res/values/colors.xml` | `ic_launcher_background` `#13120A`, `ic_launcher_foreground` `#FFFFFF`, `splash_mark` `#FFFFFF`, `splash_background` `#0D1414`. |
| `app/src/main/res/values-night/colors.xml` | `splash_mark` `#FFFFFF`, `splash_background` `#0D1414`. |
| `app/src/main/assets/licenses/apache-2.0.txt` | Bundled Apache-2.0 licence text. |

## OPD Code

OPD Code (`:coder`) uses the same mark with the two colours switched: a `#13120A` mark on a white
(`#FFFFFF`) background, set in `coder/src/main/res/values/colors.xml`. Its
`ic_launcher_foreground.xml` and `ic_launcher_monochrome.xml` are copies of the files above, and
`ic_notification.xml` is the same mark at 24dp for the status bar. The source, the licence and the
attribution are the same; its licence screen carries the Apache-2.0 text.
