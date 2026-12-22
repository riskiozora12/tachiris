# TachiRis

Pembaca manga ringan untuk HP kentang. TachiRis menggabungkan
[TachiyomiSY](https://github.com/jobobby04/TachiyomiSY) dan
[Mihon](https://github.com/mihonapp/mihon), dengan logika yang dipindah
bertahap ke **Rust** lewat JNI. UI tetap Jetpack Compose dan host
extension tetap Kotlin, supaya extension manga yang ada tetap jalan.

Targetnya perangkat kelas bawah: Android 11, RAM terbatas, library
besar. Prioritasnya startup cepat, pindah tab dan scroll yang smooth,
tanpa freeze dan force close.

## Download

APK diterbitkan sebagai dua versi terpisah di
[halaman rilis](https://github.com/riskiozora12/tachiris/releases/tag/gabung-rust-debug):

- **64-bit** (arm64-v8a, hampir semua HP sekarang):
  [tachiris.apk](https://github.com/riskiozora12/tachiris/releases/download/gabung-rust-debug/tachiris.apk)
- **32-bit** (armeabi-v7a, HP lama):
  [tachiris-arm32.apk](https://github.com/riskiozora12/tachiris/releases/download/gabung-rust-debug/tachiris-arm32.apk)

Update berikutnya tinggal timpa install, data tidak hilang. App juga
bisa mengecek update sendiri dari GitHub ini (bisa dimatikan di
pengaturan).

## Fitur utama

- Extension original [Keiyoushi](https://github.com/keiyoushi/extensions)
  (format lib 1.6), store Keiyoushi bawaan aktif, repo lain bisa
  dinyalakan/dimatikan, tambah repo sendiri lewat alamat.
- Tombol **Percayai semua** untuk extension yang belum dipercayai.
- Cek update extension otomatis + tombol **Perbarui semua**; mode
  Shizuku opsional untuk install/update tanpa prompt, extension tetap
  terpasang sebagai app sistem.
- Fitur TachiyomiSY dipertahankan: tab Latest, deteksi webtoon
  otomatis, rekomendasi, merge manga, kategori dinamis, autoscroll,
  sumber khusus, dan lain-lain.
- Backup dan restore format `.tachibk` tetap didukung, jadi data dari
  TachiyomiSY/Mihon bisa dipindah.
- Build release teroptimasi (R8 + baseline profile), cache gambar
  dibatasi untuk RAM kecil.

## Cara build

Repo ini adalah host build. Branch `gabung-rust` berisi patch
gabungan (`gabung-rust.patch.part*`) dan workflow GitHub Actions di
`.github/workflows/`:

1. Workflow meng-clone TachiyomiSY pada commit yang dipin.
2. Patch gabungan SY + Mihon + Rust diterapkan.
3. Library Rust dibangun untuk arm64-v8a dan armeabi-v7a.
4. APK release dibangun, ditandatangani, dan diterbitkan sebagai
   asset rilis `tachiris.apk` dan `tachiris-arm32.apk`.

## Lisensi

Apache License 2.0. Lihat [LICENSE](LICENSE).

TachiRis adalah fork dari TachiyomiSY dan Mihon; atribusi upstream
dipertahankan sesuai lisensi Apache-2.0. Nama paket internal
`eu.kanade.*` dipertahankan demi kompatibilitas extension.
