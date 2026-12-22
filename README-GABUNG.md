# Host build sementara TachiyomiSY Rust

Branch `gabung-rust` di repo ini hanya menampung workflow GitHub Actions
dan `gabung-rust.patch` (diff TachiyomiSY master 0f979d59a -> gabungan
SY+Mihon+Rust). Workflow clone upstream, apply patch, build .so Rust
arm64, lalu assembleDebug. APK terbit sebagai asset release
`gabung-rust-debug`. Pindah ke fork TachiyomiSY sungguhan bila sudah ada.

Run 11 gagal jaringan sesaat (POM plugins.gradle.org), retrigger.
Run 14 build sukses, publish APK gagal; retrigger.
