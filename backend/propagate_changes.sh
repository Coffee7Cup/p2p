#!/usr/bin/env bash
#
# propagate_changes.sh
#
# Builds the Rust Android library and UniFFI Kotlin bindings in backend/target/,
# then copies both artifacts into the Android app.
#
# Assumptions about file locations:
#   - This script resides at: <repo>/backend/propagate_changes.sh
#   - Rust crate & uniffi-bindgen binary: <repo>/backend/Cargo.toml
#   - Built Android library: <repo>/backend/target/aarch64-linux-android/release/libbackend.so
#   - Generated Kotlin bindings: <repo>/backend/target/uniffi/uniffi/backend/backend.kt
#   - Android project root: <repo>/android/
#   - Android .so destination: <repo>/android/app/src/main/jniLibs/arm64-v8a/libbackend.so
#   - Android Kotlin destination: <repo>/android/app/src/main/java/uniffi/backend/backend.kt
#
# Tooling assumptions:
#   - cargo, cargo-ndk (with Android NDK configured)
#   - Rust target `aarch64-linux-android` installed

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

BACKEND_DIR="${SCRIPT_DIR}"
ANDROID_DIR="${REPO_ROOT}/android"

RUST_TARGET="aarch64-linux-android"
ANDROID_ABI="arm64-v8a"
PROFILE="release"

SO_SRC="${BACKEND_DIR}/target/${RUST_TARGET}/${PROFILE}/libbackend.so"
BINDINGS_OUT_DIR="${BACKEND_DIR}/target/uniffi"
BINDINGS_SRC="${BINDINGS_OUT_DIR}/uniffi/backend/backend.kt"

SO_DEST="${ANDROID_DIR}/app/src/main/jniLibs/${ANDROID_ABI}/libbackend.so"
BINDINGS_DEST="${ANDROID_DIR}/app/src/main/java/uniffi/backend/backend.kt"

cd "${BACKEND_DIR}"

echo "[1/3] Building ${RUST_TARGET} (${PROFILE}) library into target/..."
cargo ndk -t "${ANDROID_ABI}" build --release

echo "[2/3] Generating UniFFI Kotlin bindings into target/uniffi/..."
rm -rf "${BINDINGS_OUT_DIR}"
cargo run --bin uniffi-bindgen -- generate \
    --library "${SO_SRC}" \
    --language kotlin \
    --out-dir "${BINDINGS_OUT_DIR}"

echo "[3/3] Copying artifacts into Android app..."
mkdir -p "$(dirname "${SO_DEST}")" "$(dirname "${BINDINGS_DEST}")"
cp "${SO_SRC}" "${SO_DEST}"
cp "${BINDINGS_SRC}" "${BINDINGS_DEST}"

echo "Done."
echo "  Library:  ${SO_DEST}"
echo "  Bindings: ${BINDINGS_DEST}"
