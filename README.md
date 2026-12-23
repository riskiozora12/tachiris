# TachiRis

TachiRis is a lightweight manga reader for Android, built with a Rust core for the heavy image work. It is made to stay fast and smooth on modest hardware while keeping a full feature set.

## Download

Get the latest APK from the [Releases](https://github.com/riskiozora12/tachiris/releases) page:

- **64-bit** (`tachiris.apk`) for most modern phones
- **32-bit** (`tachiris-arm32.apk`) for older devices

The app checks for its own updates from this repository, so installing once is enough.

## Highlights

- **Instant Resume** — reopen the app straight at the last page you read, with an off switch and safe fallbacks.
- **Lightweight reader** — a low-RAM reading mode with bounded image decoding and prefetch, plus adaptive preload that pauses downloads while you read.
- **Lean library updates** — one request per title instead of two, batched database work, and a source health centre that shows why a source failed and backs off dead sources with a visible reason.
- **Fast startup** — lazy initialization and a baseline profile keep cold starts short.
- **Metadata cache** — instant back-browsing with the cache age shown on screen.
- **Extensions stay yours** — sources come from extensions installed as regular system apps, never hidden inside the reader. Removing the reader never removes your extensions. Trust-all and automatic extension updates are built in.
- **Per-source settings** — proxy and custom DNS per source, tag filtering for sources without genre filters, and an optional data-saver mode.
- **Rust image core** — double-page splitting, rotation, merging, and long-strip handling run in native Rust with strict memory budgets and safe fallbacks.
- **Automatic backup** and a storage manager for offline chapters.
- **104 interface languages** included.

## Install

1. Download the APK for your device from Releases.
2. Allow installing from your browser or file manager when Android asks.
3. Open TachiRis, add your extension repositories in Settings, and install the sources you want.

## Build from source

Requirements: JDK 17 or newer and the Android SDK.

```bash
git clone https://github.com/riskiozora12/tachiris.git
cd tachiris
./gradlew assembleRelease
```

The Rust core is built from source as part of the Gradle build; no prebuilt native libraries are used.

## License

TachiRis is free and open source software, licensed under the [Apache License 2.0](LICENSE).
