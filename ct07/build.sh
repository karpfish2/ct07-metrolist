#!/bin/bash
# CT07 fork build: Metrolist "ct07" build type (armeabi-v7a, embedded Xray, debug key).
# Output: ct07/out/Metrolist-CT07.apk
# Needs Temurin 25.0.5.1+ (see docs/development.md) and Android SDK Platform 37.2.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${JAVA_HOME:=$HOME/Library/Java/JavaVirtualMachines/jdk-25.0.5.1+2/Contents/Home}"
export JAVA_HOME
LIBS=androidApp/src/ct07/jniLibs/armeabi-v7a
if [ ! -f "$LIBS/libxray.so" ] || [ -n "$(find xray-core -newer "$LIBS/libxray.so" \( -name '*.go' -o -name 'go.*' -o -name '*.c' \) | head -1)" ]; then
    xray-core/build.sh
fi
./gradlew :androidApp:assembleCt07 -Porg.gradle.java.installations.paths="$JAVA_HOME" "$@"
mkdir -p ct07/out
APK=$(ls androidApp/build/outputs/apk/ct07/*.apk | head -1)
cp "$APK" ct07/out/Metrolist-CT07.apk
ls -l ct07/out/Metrolist-CT07.apk
