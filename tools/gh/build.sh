#!/usr/bin/env bash
# Builds GitHub's command line tool for Android, from the published source of one fixed version.
#
#   tools/gh/build.sh              for phones (arm64-v8a)
#   tools/gh/build.sh x86_64       for an emulator, used by debug builds only
#
# Needs Go and an Android NDK (ANDROID_NDK_HOME, or the newest one in ANDROID_HOME/ndk). The Go module
# proxy serves the source, and Go refuses it when it is not the one the checksum below was made from.
# The results land in core/connect/gh, which git ignores; the Gradle build picks them up there.
set -euo pipefail

VERSION=2.108.0
SUM='h1:/ED1Ho3Yoc5dLgV23Me8G4KSsFOhIp0wovLgR7GyAng='
API=29
MODULE=github.com/cli/cli/v2

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
out="$here/../../core/connect/gh"

ndk=${ANDROID_NDK_HOME:-}
if [ -z "$ndk" ]; then
  sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
  if [ -n "$sdk" ] && [ -d "$sdk/ndk" ]; then ndk="$sdk/ndk/$(ls "$sdk/ndk" | sort -V | tail -n 1)"; fi
fi
[ -d "$ndk/toolchains/llvm/prebuilt" ] || { echo "No Android NDK found. Set ANDROID_NDK_HOME or ANDROID_HOME." >&2; exit 1; }
command -v go > /dev/null || { echo "Go is not installed. See https://go.dev/dl" >&2; exit 1; }
clang=$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin)

export GOTOOLCHAIN=auto GOFLAGS=-buildvcs=false
info=$(cd / && go mod download -json "$MODULE@v$VERSION")
field() { sed -n "s/^[[:space:]]*\"$1\": \"\(.*\)\",\{0,1\}\$/\1/p" <<< "$info"; }
[ "$(field Sum)" = "$SUM" ] || { echo "The source of GitHub CLI $VERSION is not the expected one." >&2; exit 1; }
source=$(field Dir)

[ $# -gt 0 ] || set -- arm64-v8a
for abi in "$@"; do
  case $abi in
    arm64-v8a) arch=arm64; target=aarch64-linux-android; folder=release ;;
    x86_64) arch=amd64; target=x86_64-linux-android; folder=debug ;;
    *) echo "There is no build for $abi." >&2; exit 1 ;;
  esac
  mkdir -p "$out/$folder/$abi"
  echo "Building GitHub CLI $VERSION for $abi"
  # Android's own name lookup only works through cgo. The page size is the one of current phones.
  (cd "$source" && CGO_ENABLED=1 GOOS=android GOARCH=$arch CC="$clang/$target$API-clang" \
    go build -trimpath -buildmode=pie -o "$out/$folder/$abi/libgh.so" \
      -ldflags "-s -w -buildid= -X $MODULE/internal/build.Version=$VERSION -extldflags=-Wl,-z,max-page-size=16384" ./cmd/gh)
done

# What the tool is made of, with every licence in full, for the list of licences in the apps.
echo "Collecting the licences"
mkdir -p "$out/assets"
binary=$(ls "$out"/*/*/libgh.so | head -n 1)
{
  echo "GitHub CLI $VERSION"
  echo "https://github.com/cli/cli"
  echo
  cat "$source/LICENSE"
  printf '\n\n%s\n\n' "The Go standard library"
  cat "$(cd "$source" && go env GOROOT)/LICENSE"
  go version -m "$binary" | awk '$1 == "dep" { print $2, $3 }' | while read -r module version; do
    printf '\n\n%s %s\nSource: https://pkg.go.dev/%s@%s\n\n' "$module" "$version" "$module" "$version"
    folder=$(cd "$source" && go list -m -f '{{.Dir}}' "$module")
    texts=$(find "$folder" -maxdepth 1 -type f \( -iname 'LICENSE*' -o -iname 'LICENCE*' -o -iname 'NOTICE*' -o -iname 'COPYING*' -o -iname 'PATENTS*' \) | sort)
    [ -n "$texts" ] || { echo "$module has no licence text" >&2; exit 1; }
    while read -r text; do cat "$text"; echo; done <<< "$texts"
  done
} > "$out/assets/gh-licences.txt"
echo "Done: $(du -h "$binary" | cut -f 1) $(basename "$(dirname "$binary")")"
