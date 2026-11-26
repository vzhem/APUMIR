#!/usr/bin/env bash
# Must run on macOS with Xcode, Rust and the two iOS targets installed.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CORE="$ROOT/rust-core"
OUT="${APU_IOS_BUILD_DIR:-$ROOT/ios-app/build}"
mkdir -p "$OUT/bindings" "$OUT/headers"
cd "$CORE"
cargo run --release --bin uniffi-bindgen -- generate src/lib.udl --language swift --out-dir "$OUT/bindings"
cargo build --release --lib --target aarch64-apple-ios
cargo build --release --lib --target aarch64-apple-ios-sim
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
