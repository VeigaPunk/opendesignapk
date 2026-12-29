#!/usr/bin/env bash
# Checks a sideloadable IPA before it is published: one app for real iPhones, with its icon and everything the APK
# carries, and no entitlements (a free Apple ID cannot grant any).  Usage: tools/check-ipa.sh IPA
set -euo pipefail
here=$(cd "$(dirname "$0")/../.." && pwd)
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
unzip -q "$1" -d "$work"
[ "$(ls "$work")" = Payload ] && [ "$(ls "$work/Payload" | wc -l | tr -d ' ')" = 1 ] || { echo "error: not a single Payload/<Name>.app" >&2; exit 1; }
app=$(echo "$work"/Payload/*.app)
get() { plutil -extract "$1" raw -o - "$app/Info.plist"; }
case "$(get CFBundleIdentifier)" in com.opdcode) kit=OpdCode module=coder ;; com.opdapk) kit=OpdStudio module=app ;; *) echo "error: which app is this?" >&2; exit 1 ;; esac
for exe in "$app/$(get CFBundleExecutable)" "$app/Frameworks/$kit.framework/$kit"; do
  [ "$(lipo -archs "$exe")" = arm64 ] || { echo "error: $exe is not arm64 only" >&2; exit 1; }
done
[ "$(get DTPlatformName)" = iphoneos ] || { echo "error: not built for iPhone" >&2; exit 1; }
[ -f "$app/Assets.car" ] && get CFBundleIcons >/dev/null || { echo "error: no app icon" >&2; exit 1; }
diff -r "$here/$module/src/main/assets" "$app/assets"
[ $module = app ] || diff -r "$here/coder/src/main/resources/opdrun" "$app/opdrun"
diff -r "$here/core/designsystem/src/main/res/font" "$app/font"
[ -f "$app/skia-bsd.txt" ] || { echo "error: a licence is missing" >&2; exit 1; }
[ ! -e "$app/embedded.mobileprovision" ] && [ ! -e "$app/PlugIns" ] || { echo "error: a profile or an extension" >&2; exit 1; }
codesign --verify --strict "$app"
if codesign --display --entitlements - --xml "$app" 2>/dev/null | grep -q '<key>'; then echo "error: entitlements" >&2; exit 1; fi
echo "ok: $(get CFBundleIdentifier) $(get CFBundleShortVersionString) ($(get CFBundleVersion)), iOS $(get MinimumOSVersion)+"
