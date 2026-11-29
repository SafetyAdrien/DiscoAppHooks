#!/usr/bin/env bash
# Builds the Rust core for every Android ABI (API 21+) and regenerates the
# Kotlin bindings. Usage: scripts/build-rust.sh [debug|release]
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PROFILE="${1:-release}"
export PATH="$HOME/.cargo/bin:$PATH"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/27.2.12479018}"

cd "$ROOT/core"
if [ "$PROFILE" = "release" ]; then FLAGS=(--release); else FLAGS=(--profile android-dev); fi

# 1. Android libraries -> android/app/src/main/jniLibs/<abi>/libdiscohook_core.so
cargo ndk --platform 21 \
  -t arm64-v8a -t armeabi-v7a -t x86_64 -t x86 \
  -o "$ROOT/android/app/src/main/jniLibs" \
  build --lib "${FLAGS[@]}"

# cargo-ndk only copies what it just rebuilt (and as a hard link to target/):
# always install the libraries of the requested profile, replacing the file
# (never writing through the link), or a release could ship debug libraries.
if [ "$PROFILE" = "release" ]; then OUT=release; else OUT=android-dev; fi
for pair in arm64-v8a:aarch64-linux-android armeabi-v7a:armv7-linux-androideabi x86_64:x86_64-linux-android x86:i686-linux-android; do
  abi="${pair%%:*}"; triple="${pair#*:}"
  mkdir -p "$ROOT/android/app/src/main/jniLibs/$abi"
  rm -f "$ROOT/android/app/src/main/jniLibs/$abi/libdiscohook_core.so"
  cp "$ROOT/core/target/$triple/$OUT/libdiscohook_core.so" "$ROOT/android/app/src/main/jniLibs/$abi/"
done

# 2. Kotlin bindings, generated from an unstripped host (debug) build: the
#    release profile strips the UniFFI metadata symbols bindgen reads.
cargo build --lib
HOST_LIB="$ROOT/core/target/debug/libdiscohook_core.so"
cargo run --quiet --features bindgen --bin uniffi-bindgen -- \
  generate --library "$HOST_LIB" --language kotlin \
  --out-dir "$ROOT/android/app/src/main/java" --no-format
echo "Rust core built ($PROFILE) and Kotlin bindings generated."
