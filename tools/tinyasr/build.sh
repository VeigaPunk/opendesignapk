#!/usr/bin/env bash
# Builds TinyASR, the speech recognition of both apps, from the published source of one fixed commit.
#
#   tools/tinyasr/build.sh              for phones (arm64-v8a)
#   tools/tinyasr/build.sh x86_64       for an emulator, used by debug builds only
#   tools/tinyasr/build.sh host         for this computer, used by LiveVoiceCheck only
#
# Needs git, Rust's rustup and, but for "host", an Android NDK (ANDROID_NDK_HOME, or the newest one in
# ANDROID_HOME/ndk). Git checks that the source is the one of the commit. The library has no other
# dependencies. The results land in core/voice/native, which git ignores; the Gradle build picks them up there.
# The languages are not in it: packs.py lists them, and the apps download the ones a person wants.
set -euo pipefail

COMMIT=82df8aaa266baacd80f54f80459028dd24e55b31
RUST=1.100.1
API=29
SOURCE=https://github.com/dkaraush/tinyasr

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
out="$here/../../core/voice/native"
command -v rustup > /dev/null || { echo "Rust is not installed. See https://rustup.rs" >&2; exit 1; }
[ $# -gt 0 ] || set -- arm64-v8a

clang=
if [ "$*" != host ]; then
  ndk=${ANDROID_NDK_HOME:-}
  if [ -z "$ndk" ]; then
    sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
    if [ -n "$sdk" ] && [ -d "$sdk/ndk" ]; then ndk="$sdk/ndk/$(ls "$sdk/ndk" | sort -V | tail -n 1)"; fi
  fi
  [ -d "$ndk/toolchains/llvm/prebuilt" ] || { echo "No Android NDK found. Set ANDROID_NDK_HOME or ANDROID_HOME." >&2; exit 1; }
  clang=$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin)
fi

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
# The repository also holds more than a gigabyte of models; only the source is fetched.
git init -q "$work/tinyasr"
git -C "$work/tinyasr" sparse-checkout set --no-cone /src/ /include/ /Cargo.toml /LICENSE
git -C "$work/tinyasr" remote add origin "$SOURCE"
git -C "$work/tinyasr" fetch -q --depth 1 --filter=blob:none origin "$COMMIT"
git -C "$work/tinyasr" checkout -q FETCH_HEAD
[ "$(git -C "$work/tinyasr" rev-parse HEAD)" = "$COMMIT" ] || { echo "The source of TinyASR is not the expected one." >&2; exit 1; }

rustup toolchain install "$RUST" --profile minimal --no-self-update > /dev/null
for abi in "$@"; do
  flags=()
  case $abi in
    arm64-v8a) target=aarch64-linux-android; folder=release/arm64-v8a ;;
    x86_64) target=x86_64-linux-android; folder=debug/x86_64 ;;
    host) target=x86_64-unknown-linux-gnu; folder=host ;;
    *) echo "There is no build for $abi." >&2; exit 1 ;;
  esac
  rustup target add --toolchain "$RUST" "$target" > /dev/null
  echo "Building TinyASR ${COMMIT:0:12} for $abi"
  (cd "$work/tinyasr" && CARGO_TARGET_DIR="$work/target" RUSTFLAGS="--remap-path-prefix=$work=/" cargo "+$RUST" build -q --release --features c-api --target "$target")
  if [ "$abi" = host ]; then
    java=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
    cc=cc
    flags=("-I$java/include" "-I$java/include/linux")
  else
    cc="$clang/$target$API-clang"
  fi
  mkdir -p "$out/$folder"
  # Only the door is visible from outside. The page size is the one of current phones.
  "$cc" -O2 -Wall -Wextra -Werror -fPIC -shared -s -ffile-prefix-map="$here=." "${flags[@]}" -I"$work/tinyasr/include" \
    -o "$out/$folder/libopdvoice.so" "$here/voice.c" "$work/target/$target/release/libtinyasr.a" \
    -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,--build-id=none -lm -ldl
  echo "Done: $(du -h "$out/$folder/libopdvoice.so" | cut -f 1) $abi"
done
