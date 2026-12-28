#!/usr/bin/env bash
set -euxo pipefail
cd "$(dirname "$0")"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
platform="$(find "$sdk/platforms" -mindepth 1 -maxdepth 1 -type d -name 'android-[0-9]*' | sort -V | tail -1)"
tools="$(find "$sdk/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)"
mkdir -p out/stub out/classes out/dex
javac -source 8 -target 8 -classpath "$platform/android.jar" -d out/stub $(find stub -name '*.java')
javac -source 8 -target 8 -classpath "$platform/android.jar:out/stub" -d out/classes $(find src -name '*.java')
jar cf out/classes.jar -C out/classes .
"$tools/d8" --lib "$platform/android.jar" --classpath out/stub --min-api 24 --output out/dex out/classes.jar
node -e "new Function('return ('+require('fs').readFileSync('controls.js','utf8')+')')"
