# The Rust layer of TachiRis

Two crates, both JNI bridges loaded by `rustanything.*` Java classes in
`core/common` and `source-api`:

| Crate | Library | What it owns |
| --- | --- | --- |
| `tachiris` | `libtachiris_rs.so` | the hot paths: reader image transforms (`ImageUtil`), webtoon strip slicing (the Coil decoder's `decodeStrips`), smart-search ranking (`SmartLibrarySearchEngine`) |
| `metadatautil` | `libmetadatautil_rs.so` | the pre-existing rust-anything port of `MetadataUtil` |

Every Kotlin call site falls back to its original implementation when the
library is missing or a call fails (`RustNative` in `core/common`), so an
unbuildable or broken library costs performance, never a crash. The image
entry points are JPEG-only: non-JPEG pages and HDR frames take the Kotlin
path.

## Building

The libraries are committed under `app/src/main/jniLibs/{arm64-v8a,armeabi-v7a}`
(`.gitignore`d as `*.so`, like the single-ABI `libmetadatautil_rs.so` this
project shipped before), so a normal Gradle build needs nothing but the
source. The app build produces exactly two APKs — `arm64-v8a` and
`armeabi-v7a` — and both crates must build for both targets.

After changing Rust code, rebuild them with (needs `rustup` plus the two
Android targets and an NDK):

```
rustup target add aarch64-linux-android armv7-linux-androideabi
export ANDROID_NDK_HOME=/path/to/ndk
./rust/build.sh          # or: ./gradlew :app:buildRust
```

The NDK is located through `ANDROID_NDK_HOME`/`ANDROID_NDK_ROOT`; the API
level (26) matches the app's `minSdk`.

## Tests

`cargo test` in `rust/tachiris` covers every ported algorithm exactly
(split/rotate/merge geometry, the strip layout, the background classifier and
the smart-search title cleaning and Levenshtein ranking), plus an integration
test decoding real baseline/progressive/grayscale JPEGs produced by an
independent encoder. Run it on any machine with cargo — no Android needed.
