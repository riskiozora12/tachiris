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

This repository is the build host. The `gabung-rust` branch contains
the merge patch (`gabung-rust.patch.part*`) and the GitHub Actions
workflows in `.github/workflows/`:

1. The workflow clones TachiyomiSY at a pinned commit.
2. The combined SY + Mihon + Rust patch is applied.
3. The Rust library is built for arm64-v8a and armeabi-v7a.
4. The release APKs are built, signed, and published as the
   `tachiris.apk` and `tachiris-arm32.apk` release assets.

## License

Apache License 2.0. See [LICENSE](LICENSE).

TachiRis is a fork of TachiyomiSY and Mihon; upstream attribution is
retained under the Apache-2.0 license. The internal `eu.kanade.*`
package names are kept for extension compatibility.
