#!/usr/bin/env bash
# Must run on macOS with Xcode, Rust and the two iOS targets installed.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CORE="$ROOT/rust-core"
OUT="${APU_IOS_BUILD_DIR:-$ROOT/ios-app/build}"
mkdir -p "$OUT/bindings" "$OUT/headers"
cd "$CORE"
cargo run --release --bin uniffi-bindgen -- generate src/lib.udl --language swift --out-dir "$OUT/bindings"
# Match the Swift package's minimum iOS version for Rust and C dependencies.
export IPHONEOS_DEPLOYMENT_TARGET=15.0
# Android also needs a cdylib, but the iOS XCFramework only consumes static
# libraries. Avoid linking an unnecessary iOS dylib during this build.
cargo rustc --release --lib --target aarch64-apple-ios --crate-type staticlib
cargo rustc --release --lib --target aarch64-apple-ios-sim --crate-type staticlib
cp "$OUT/bindings/p2p_coreFFI.h" "$OUT/headers/"
cp "$OUT/bindings/p2p_coreFFI.modulemap" "$OUT/headers/module.modulemap"
# xcodebuild refuses to overwrite an existing framework. Only remove the
# explicitly named generated output, never the caller-supplied output root.
rm -rf "$OUT/P2PCore.xcframework"
xcodebuild -create-xcframework \
    -library "$CORE/target/aarch64-apple-ios/release/libp2p_core.a" -headers "$OUT/headers" \
    -library "$CORE/target/aarch64-apple-ios-sim/release/libp2p_core.a" -headers "$OUT/headers" \
    -output "$OUT/P2PCore.xcframework"
echo "Core framework and Swift bindings created in $OUT"
