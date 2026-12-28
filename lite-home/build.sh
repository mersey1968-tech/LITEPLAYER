#!/usr/bin/env bash
set -euxo pipefail
cd "$(dirname "$0")"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
test -d "$sdk"
platform="$(find "$sdk/platforms" -mindepth 1 -maxdepth 1 -type d -name 'android-[0-9]*' | sort -V | tail -1)"
tools="$(find "$sdk/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)"
test -f "$platform/android.jar"
test -x "$tools/aapt2"
mkdir -p out/classes out/dex
"$tools/aapt2" compile --dir res -o out/resources.zip
"$tools/aapt2" link -I "$platform/android.jar" --manifest AndroidManifest.xml -o out/base.apk out/resources.zip
javac -source 8 -target 8 -classpath "$platform/android.jar" -d out/classes $(find src -name '*.java')
jar cf out/classes.jar -C out/classes .
"$tools/d8" --lib "$platform/android.jar" --min-api 23 --output out/dex out/classes.jar
zip -j out/base.apk out/dex/classes.dex
"$tools/zipalign" -f 4 out/base.apk out/aligned.apk
keytool -genkeypair -keystore out/test.keystore -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Reflite Home Test'
"$tools/apksigner" sign --ks out/test.keystore --ks-pass pass:android --key-pass pass:android --out out/Reflite-Home-01.apk out/aligned.apk
"$tools/apksigner" verify --verbose --print-certs out/Reflite-Home-01.apk
"$tools/aapt2" dump badging out/Reflite-Home-01.apk
