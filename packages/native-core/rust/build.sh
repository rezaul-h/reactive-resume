#!/usr/bin/env bash
# Builds the native core for the apps: dist/ios/NativeCore.xcframework (device arm64 + simulator arm64 + x86_64, static, with
# a module map for `import NativeCore`) and dist/android/<abi>/libnative_core.so (arm64-v8a, armeabi-v7a, x86_64;
# API 29; 16 KB pages). Needs dist/core.js first: `pnpm --filter @reactive-resume/native-core build`.
# `build.sh ios` builds only the xcframework (no Android NDK needed).
# `build.sh android` builds only the Android libraries (the Android app's Gradle build uses it; no Xcode needed).
set -euo pipefail
PLATFORM="${1:-all}"
cd "$(dirname "$0")"
CBINDGEN_VERSION=0.29.4
if [[ "$PLATFORM" != android ]] && [[ "$(cbindgen --version 2>/dev/null || true)" != "cbindgen $CBINDGEN_VERSION" ]]; then
  echo "Install cbindgen $CBINDGEN_VERSION: cargo install cbindgen --version $CBINDGEN_VERSION --locked" >&2
  exit 1
fi
[[ -f ../dist/core.js ]] || { echo "Missing dist/core.js: run pnpm --filter @reactive-resume/native-core build" >&2; exit 1; }
export IPHONEOS_DEPLOYMENT_TARGET=26.0
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/28.2.13676358}"
JOBS="${CARGO_BUILD_JOBS:-4}"
OUT=../dist

if [[ "$PLATFORM" != android ]]; then
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
headers="$work/headers"
mkdir -p "$headers"
cbindgen --config cbindgen.toml --crate native-core --output "$headers/native_core.h"
cat > "$headers/module.modulemap" <<'MAP'
module NativeCore {
  header "native_core.h"
  link "c++"
  export *
}
MAP

for target in aarch64-apple-ios aarch64-apple-ios-sim x86_64-apple-ios; do
  cargo build --locked --release --target "$target" -j "$JOBS"
  xcrun strip -S -x "target/$target/release/libnative_core.a"
done
# XCFramework slices must combine architectures for the same platform/variant.
xcrun lipo -create \
  target/aarch64-apple-ios-sim/release/libnative_core.a \
  target/x86_64-apple-ios/release/libnative_core.a \
  -output "$work/libnative_core.a"
rm -rf "$OUT/ios/NativeCore.xcframework"
mkdir -p "$OUT/ios"
xcodebuild -create-xcframework \
  -library target/aarch64-apple-ios/release/libnative_core.a -headers "$headers" \
  -library "$work/libnative_core.a" -headers "$headers" \
  -output "$OUT/ios/NativeCore.xcframework"
fi

[[ "$PLATFORM" != ios ]] || exit 0

# 16 KB page alignment for Android 15+ devices (NDK 28 defaults to it; stated so a toolchain change can't drop it).
# Static libc++ (plus its ABI library), so the app needn't package libc++_shared.so; --no-undefined fails the
# link instead of the app's System.loadLibrary when a symbol is missing.
export CXXSTDLIB=c++_static
for triple in AARCH64_LINUX_ANDROID ARMV7_LINUX_ANDROIDEABI X86_64_LINUX_ANDROID; do
  export "CARGO_TARGET_${triple}_RUSTFLAGS=-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-lc++abi -C link-arg=-Wl,--no-undefined"
done
rm -rf "$OUT/android"
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 --platform 29 -o "$OUT/android" build --locked --release -j "$JOBS"
rm -f "$OUT"/android/*/libforme-*.so # forme-pdf's own cdylib, not ours
for library in "$OUT"/android/*/libnative_core.so; do
  "$(echo "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin/llvm-strip)" --strip-unneeded "$library"
done
