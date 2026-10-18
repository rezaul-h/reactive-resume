#!/usr/bin/env bash
# iOS-only entry point: bundle core.js, then build the device + universal simulator xcframework.
# Shares the iOS build with build.sh; no Android NDK required.
set -euo pipefail
cd "$(dirname "$0")"
node ../scripts/build.mjs
exec bash build.sh ios
