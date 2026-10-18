#!/usr/bin/env bash
# iOS-only build of the native core: dist/core.js, then dist/ios/NativeCore.xcframework (device arm64 + simulator
# arm64, static, with a module map for `import NativeCore`). Same steps as the iOS half of build.sh, without the
# Android NDK, so iOS CI and local iOS work need only Rust and cbindgen.
set -euo pipefail
cd "$(dirname "$0")"
CBINDGEN_VERSION=0.29.4
if [[ "$(cbindgen --version 2>/dev/null || true)" != "cbindgen $CBINDGEN_VERSION" ]]; then
  echo "Install cbindgen $CBINDGEN_VERSION: cargo install cbindgen --version $CBINDGEN_VERSION --locked" >&2
  exit 1
fi
node ../scripts/build.mjs
export IPHONEOS_DEPLOYMENT_TARGET=26.0
JOBS="${CARGO_BUILD_JOBS:-4}"
OUT=../dist

headers="$(mktemp -d)"
trap 'rm -rf "$headers"' EXIT
cbindgen --config cbindgen.toml --crate native-core --output "$headers/native_core.h"
cat > "$headers/module.modulemap" <<'MAP'
module NativeCore {
  header "native_core.h"
  link "c++"
  export *
}
MAP

for target in aarch64-apple-ios aarch64-apple-ios-sim; do
  cargo build --locked --release --target "$target" -j "$JOBS"
  xcrun strip -S -x "target/$target/release/libnative_core.a"
done
rm -rf "$OUT/ios/NativeCore.xcframework"
mkdir -p "$OUT/ios"
xcodebuild -create-xcframework \
  -library target/aarch64-apple-ios/release/libnative_core.a -headers "$headers" \
  -library target/aarch64-apple-ios-sim/release/libnative_core.a -headers "$headers" \
  -output "$OUT/ios/NativeCore.xcframework"
