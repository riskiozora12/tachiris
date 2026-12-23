#!/bin/sh
# Builds the Rust libraries of TachiRis for both installers and copies them
# into app/src/main/jniLibs, where the Gradle build picks them up.
#
# Needs: rustup with the targets below, and the Android NDK. The NDK is found
# through ANDROID_NDK_HOME or ANDROID_NDK_ROOT (or an NDK under either
# variable's toolchains/llvm path).
#
# The committed .so files make the app build without running this; run it
# after changing Rust code. `./gradlew :app:buildRust` wraps this script when
# cargo is on PATH.
set -eu

HERE="$(cd "$(dirname "$0")" && pwd)"
APP_JNILIBS="$HERE/../app/src/main/jniLibs"
API=26

find_ndk_clang_dir() {
    ndk="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
    if [ -n "$ndk" ] && [ -d "$ndk/toolchains/llvm/prebuilt" ]; then
        ls -d "$ndk"/toolchains/llvm/prebuilt/* | head -n 1
        return
    fi
    echo "Neither ANDROID_NDK_HOME nor ANDROID_NDK_ROOT points at an NDK." >&2
    echo "Install one (e.g. 'sdkmanager \"ndk;28.0.13014917\"') and set the variable." >&2
    exit 1
}

CLANG_DIR="$(find_ndk_clang_dir)"
echo "NDK toolchain: $CLANG_DIR"

# Plain-triple wrappers that cc-based crates (mimalloc, via cc-rs) look for;
# the NDK only ships <triple><api>-clang.
# Plain-triple wrappers cc-based crates (mimalloc) probe for; the NDK only
# ships <triple><api>-clang. arm-linux-androideabi is what cc-rs probes for
# an armv7 target.
link_tool() {
    triple="$1"
    real="$2"
    [ -e "$CLANG_DIR/bin/$triple-clang" ] ||
        ln -sf "$real$API-clang" "$CLANG_DIR/bin/$triple-clang"
    [ -e "$CLANG_DIR/bin/$triple-ar" ] ||
        ln -sf llvm-ar "$CLANG_DIR/bin/$triple-ar"
}
link_tool aarch64-linux-android aarch64-linux-android
link_tool armv7a-linux-androideabi armv7a-linux-androideabi
link_tool arm-linux-androideabi armv7a-linux-androideabi

build_crate() {
    crate_dir="$1"
    target="$2"
    toolchain_bin="$3"
    abi_dir="$4"

    linker="$CLANG_DIR/bin/$toolchain_bin"
    if [ ! -x "$linker" ]; then
        echo "missing linker $linker" >&2
        exit 1
    fi

    # Env names escape dashes to underscores: aarch64-linux-android ->
    # AARCH64_LINUX_ANDROID.
    target_env="$(echo "$target" | tr 'a-z-' 'A-Z_')"
    mkdir -p "$APP_JNILIBS/$abi_dir"
    (
        cd "$crate_dir"
        # The linker env var carries the NDK clang for this target; the PATH
        # entry lets cc-based crates (mimalloc) find the plain-triple tools.
        export "CARGO_TARGET_${target_env}_LINKER=$linker"
        export PATH="$CLANG_DIR/bin:$PATH"
        cargo build --release --target "$target"
        cp "target/$target/release/"*.so "$APP_JNILIBS/$abi_dir/"
    )
    echo "built $(basename "$crate_dir") for $target -> $abi_dir"
}

build_crate "$HERE/tachiris" aarch64-linux-android "aarch64-linux-android$API-clang" arm64-v8a
build_crate "$HERE/tachiris" armv7-linux-androideabi "armv7a-linux-androideabi$API-clang" armeabi-v7a

build_crate "$HERE/metadatautil" aarch64-linux-android "aarch64-linux-android$API-clang" arm64-v8a
build_crate "$HERE/metadatautil" armv7-linux-androideabi "armv7a-linux-androideabi$API-clang" armeabi-v7a

echo "done"
