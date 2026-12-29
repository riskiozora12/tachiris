# TachiRust

TachiRust is a lightweight manga reader for Android, built with a Rust core for the heavy image work. It is made to stay fast and smooth on modest hardware while keeping a full feature set.

## Why TachiRust

- **Measured speed where it matters** — the library query runs 2.11× faster in our own testing, and library updates use half the network requests (565 instead of 1,120 per 560 titles in a verified simulation). Figures are from our tests and simulation, not device benchmarks.
- **Instant Resume** — reopen the app straight at the last page you read. It can be switched off, and safe fallbacks handle corrupted state.
- **Low-RAM reading** — a low-RAM reader mode that decodes webtoon pages as RGB565 strips with about half the page memory.
- **Rust image core** — the heavy image work (double-page splitting, rotation, merging, long-strip handling) runs in native Rust with strict memory budgets and safe fallbacks.
- **Extensions stay yours** — extensions are installed as regular system apps, never hidden inside the reader, so removing the reader never removes them. Trust-all and automatic extension updates are built in.
- **No trackers** — no analytics or tracking libraries.
- **Self-updating** — the app checks for its own updates from this repository's releases.
- **68 interface translations plus English** and separate **64-bit and 32-bit APKs**, so older devices are not left behind.

## Download

Get the latest APK from the [Releases](https://github.com/riskiozora12/tachiris/releases) page:

- **64-bit** (`tachiris.apk`) for most modern phones
- **32-bit** (`tachiris-arm32.apk`) for older devices

The app checks for its own updates from this repository, so installing once is enough.

Current version: **2.1.1**. Since 2.0.0 the native libraries are compressed inside the APK, so the download is much smaller; in exchange the installed size is larger (the libraries are extracted at install time) and installing takes slightly longer.

## Highlights

- **Instant Resume** — reopen the app straight at the last page you read, with an off switch and safe fallbacks.
- **Lightweight reader** — a low-RAM reading mode that decodes webtoon pages as RGB565 strips with about half the page memory.
- **Lean library updates** — one request per title instead of two, with batched database work.
- **Fast startup** — lazy initialization and a baseline profile keep cold starts short.
- **Extensions stay yours** — sources come from extensions installed as regular system apps, never hidden inside the reader. Removing the reader never removes your extensions. Trust-all and automatic extension updates are built in.
- **Source management** — search sources by name, pin/hide/categorise them in multi-select, exclude a source from the optional data-saver mode, and set a global DNS-over-HTTPS provider in Advanced settings.
- **Rust image core** — double-page splitting, rotation, merging, and long-strip handling run in native Rust with strict memory budgets and safe fallbacks.
- **Automatic backup** and a storage manager for offline chapters. Manual backups can optionally be encrypted with a password.
- **Letter fast-scroll** on the right edge of the library, sources and extensions lists; dragging to the bottom of the rail reaches the last item even though those lists are grouped by language.
- **Smarter migration** — alternative and truncated titles, plus cover similarity, find the same series on another source; doubtful matches are shown for you to pick, never merged automatically.
- **300 downloadable themes** with procedural wallpapers and per-family layouts (library grid, settings groups, source/extension rows and reader bars change arrangement, not only colour), plus a custom photo wallpaper. Turning a theme off returns to the exact default UI.
- **68 interface translations plus English** included.

## Install

1. Download the APK for your device from Releases.
2. Allow installing from your browser or file manager when Android asks.
3. Open TachiRust, add your extension repositories in Settings, and install the sources you want.

## Build from source

Requirements: JDK 17 or newer and the Android SDK.

```bash
git clone https://github.com/riskiozora12/tachiris.git
cd tachiris
./gradlew assembleRelease
```

The Rust core is built from source as part of the Gradle build; no prebuilt native libraries are used.

## License

TachiRust is free and open source software, licensed under the [Apache License 2.0](LICENSE).
