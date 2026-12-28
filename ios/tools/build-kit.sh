#!/usr/bin/env bash
# Builds the Kotlin side for iPhones and for the simulator into build/OpdCode.xcframework. Needs a Mac with Xcode and a JDK.
set -euo pipefail
cd "$(dirname "$0")/.."
../gradlew -p . :code:linkReleaseFrameworkIosArm64 :code:linkDebugFrameworkIosSimulatorArm64 --console=plain
rm -rf build/OpdCode.xcframework
mkdir -p build
xcodebuild -create-xcframework -framework code/build/bin/iosArm64/releaseFramework/OpdCode.framework \
  -framework code/build/bin/iosSimulatorArm64/debugFramework/OpdCode.framework -output build/OpdCode.xcframework
