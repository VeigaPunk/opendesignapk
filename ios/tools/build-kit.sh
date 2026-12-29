#!/usr/bin/env bash
# Builds the Kotlin side of an app for iPhones and for the simulator into build/<Framework>.xcframework.
# Needs a Mac with Xcode and a JDK.  Usage: build-kit.sh code|studio [simulator]
# With "simulator" the part for iPhones, which takes the longest, is left out.
set -euo pipefail
cd "$(dirname "$0")/.."
case "$1" in code) name=OpdCode ;; studio) name=OpdStudio ;; *) echo "usage: $0 code|studio [simulator]" >&2; exit 2 ;; esac
tasks=(":$1:linkDebugFrameworkIosSimulatorArm64")
parts=(-framework "$1/build/bin/iosSimulatorArm64/debugFramework/$name.framework")
if [ "${2:-}" != simulator ]; then
  tasks+=(":$1:linkReleaseFrameworkIosArm64")
  parts+=(-framework "$1/build/bin/iosArm64/releaseFramework/$name.framework")
fi
../gradlew -p . "${tasks[@]}" --console=plain
rm -rf "build/$name.xcframework"
mkdir -p build
xcodebuild -create-xcframework "${parts[@]}" -output "build/$name.xcframework"
