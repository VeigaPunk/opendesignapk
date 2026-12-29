#!/usr/bin/env bash
# Builds the Kotlin side of an app for iPhones and for the simulator into build/<Framework>.xcframework.
# Needs a Mac with Xcode and a JDK.  Usage: build-kit.sh code|studio
set -euo pipefail
cd "$(dirname "$0")/.."
case "$1" in code) name=OpdCode ;; studio) name=OpdStudio ;; *) echo "usage: $0 code|studio" >&2; exit 2 ;; esac
../gradlew -p . ":$1:linkReleaseFrameworkIosArm64" ":$1:linkDebugFrameworkIosSimulatorArm64" --console=plain
rm -rf "build/$name.xcframework"
mkdir -p build
xcodebuild -create-xcframework -framework "$1/build/bin/iosArm64/releaseFramework/$name.framework" \
  -framework "$1/build/bin/iosSimulatorArm64/debugFramework/$name.framework" -output "build/$name.xcframework"
