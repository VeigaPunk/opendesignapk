OPD Studio 0.3.1 fixes a crash. OPD Code stays at 0.3.0.

**Showcase and walkthrough:** https://veigapunk.github.io/opendesignapk/

## OPD Studio (`opd-studio-0.3.1-release.apk`)

- **Fixed: the app closed when Connect was pressed with a real Open Design key.** 0.3.0 stopped with `NetworkOnMainThreadException` right after the key was checked. If you have 0.3.0, install this one over it.
- Everything else is as in 0.3.0. It installs over 0.1.5 to 0.3.0 and keeps your keys and paired gateways.

## OPD Code (`opd-code-0.3.0.apk`)

Unchanged. The same file as in the 0.3.0 release, attached here so this release has both apps. The iPhone builds (`opd-studio-0.3.0.ipa`, `opd-code-0.3.0.ipa`) are also the same files as before.

## Install

Download the APK, open it, and allow your browser to install apps if Android asks. Needs Android 10 or newer.

```
67e49989e85061418e669eac4284eb4592cddbea45ddee4d1be53ab74fb1369f  opd-studio-0.3.1-release.apk
877f4d4e4fef76055ddc9960396212cf18256b20e235ed7343de3a2c05e8ac83  opd-code-0.3.0.apk
```

Signed with the same certificate as 0.3.0 (SHA-256 `f04ff914a03dcb8da17715f2c0e22cb82f10f48b891d991d5da5639635448a3b`).

Tested on an Android 14 emulator with a local stand-in for Open Design behind real TLS: the signed 0.3.0 closed on Connect, and the signed 0.3.1, installed over it, connected and opened the Studio screen with no crash. A debug build of the same fix was checked with a real key on Android 14, 15 and 16 emulators. This signed build has not been tried with a live key or on a physical phone.

New to Open Design? [Create an account here](https://go.open-design.ai/?utm_source=affiliate&utm_medium=creator&utm_campaign=affiliate_evergreen&utm_content=aff_043&ref=88c238593f8e430784a0777a6ea27868) (affiliate link, I earn a commission). Independent project, not made or endorsed by the Open Design team.
