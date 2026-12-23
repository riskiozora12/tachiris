# TachiRis

A lightweight manga reader built for low-end phones. TachiRis merges
[TachiyomiSY](https://github.com/jobobby04/TachiyomiSY) and
[Mihon](https://github.com/mihonapp/mihon), with logic being moved
step by step into **Rust** over JNI. The UI stays Jetpack Compose and
the extension host stays Kotlin, so existing manga extensions keep
working.

It targets budget hardware: Android 11, limited RAM, large libraries.
The priorities are fast startup, smooth tab switching and scrolling,
and no freezes or force closes.

## Download

The APK is published as two separate builds on the
[releases page](https://github.com/riskiozora12/tachiris/releases/tag/gabung-rust-debug):

- **64-bit** (arm64-v8a, almost every current phone):
  [tachiris.apk](https://github.com/riskiozora12/tachiris/releases/download/gabung-rust-debug/tachiris.apk)
- **32-bit** (armeabi-v7a, older phones):
  [tachiris-arm32.apk](https://github.com/riskiozora12/tachiris/releases/download/gabung-rust-debug/tachiris-arm32.apk)

Later updates install over the top without losing data. The app can
also check for its own updates from this GitHub repository (this can
be turned off in settings).

## Key features

- Original [Keiyoushi](https://github.com/keiyoushi/extensions)
  extensions (lib format 1.6), with the Keiyoushi store enabled by
  default, other repositories that can be toggled on or off, and
  support for adding your own repository by URL.
- A **Trust all** button for extensions that are not trusted yet.
- Automatic extension update checks plus an **Update all** button; an
  optional Shizuku mode installs and updates without prompts, while
  extensions remain installed as regular system apps.
- TachiyomiSY features are kept: the Latest tab, automatic webtoon
  detection, recommendations, manga merging, dynamic categories,
  autoscroll, special sources, and more.
- Backup and restore in the `.tachibk` format is still supported, so
  data can be migrated from TachiyomiSY/Mihon.
- Optimized release builds (R8 + baseline profile), with the image
  cache capped for small amounts of RAM.

## Building

This repository contains the complete TachiRis source code (version
1.1.0): the Android app (Kotlin/Jetpack Compose) and the Rust crates
under `rust/` (`metadatautil` and the image hot-path crate), connected
over JNI with Kotlin fallbacks.

Requirements: JDK 25, Android SDK, NDK 28, and a Rust toolchain with
the `aarch64-linux-android` and `armv7-linux-androideabi` targets.

1. Build the Rust libraries for both ABIs and place the resulting
   `.so` files under `app/src/main/jniLibs/<abi>/` (see
   `rust/build.sh`). Prebuilt native libraries are not committed.
2. Build the app: `./gradlew assembleFoss` produces the optimized
   (R8 + baseline profile) APKs, split per ABI.
3. Sign with your own keystore. The release signing key is private
   and is not part of this repository, so self-built APKs will not
   update over the official builds.

The `gabung-rust` branch keeps the earlier patch-based build host for
reference; `main` is the full source tree.

## License

Apache License 2.0. See [LICENSE](LICENSE).

TachiRis is a fork of TachiyomiSY and Mihon; upstream attribution is
retained under the Apache-2.0 license. The internal `eu.kanade.*`
package names are kept for extension compatibility.
