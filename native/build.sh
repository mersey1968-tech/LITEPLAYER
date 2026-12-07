#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
bin="$ANDROID_HOME/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64/bin"
for abi in arm64-v8a armeabi-v7a; do
  case "$abi" in
    arm64-v8a) cc=aarch64-linux-android23-clang ;;
    armeabi-v7a) cc=armv7a-linux-androideabi23-clang ;;
  esac
  mkdir -p "app/src/main/jniLibs/$abi"
  "$bin/$cc" -shared -fPIC -O2 -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 native/reflite_timing.c -lEGL -o "app/src/main/jniLibs/$abi/libreflite_timing.so"
  "$bin/$cc" -shared -fPIC -O2 -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 native/shining_gpu.c -lEGL -lGLESv3 -o "app/src/main/jniLibs/$abi/libshining_gpu.so"
done
