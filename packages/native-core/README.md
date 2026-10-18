# Native core

Shared engine for the native iOS (SwiftUI) and Android (Compose) apps. One Rust crate embeds a JavaScript engine, the Forme PDF renderer (`forme-pdf = "=0.28.0"`) and HarfBuzz font subsetting, and exposes a small C ABI. The TypeScript entry in `src/` is bundled into `core.js`, so resume rendering and the domain helpers run the same code as the web app, offline.

Design and status: see plan 017 (§2.3). This package is being rebuilt from the earlier Expo module; the Rust sources in `rust/` are the starting point.

## Layout

- `rust/`: the crate, its cbindgen config and `build.sh` (iOS xcframework, Android `.so` per ABI through cargo-ndk).
- `src/`: the JS entry bundled into `core.js`. Host functions installed by Rust are declared there.
- `scripts/notices.mjs`: regenerates `THIRD_PARTY_NOTICES.md` from `cargo metadata --locked`. Run it after changing Cargo dependencies.

## Toolchain

`rust/rust-toolchain.toml` pins Rust and the iOS/Android targets. Android builds need the NDK and `cargo-ndk`; header generation needs `cbindgen` at the version `build.sh` checks.
