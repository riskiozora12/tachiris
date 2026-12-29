# TachiRust 2.1.1

Update besar hasil audit menyeluruh:

- Changelog "Apa yang baru" diperbaiki, tidak berhenti di 1.1.0 lagi
- Pencarian nama sumber di tab Sumber (nama/kode bahasa, koma = alternatif)
- Rel huruf benar-benar sampai bawah di Sumber, Extension, dan Pustaka
- Tema beda layout, bukan cuma warna; kontras tema diperbaiki
- Uninstall multi-pilih extension store sendiri lewat Shizuku tanpa dialog satu-satu; hanya extension yang semua sumbernya dipilih yang dihapus
- Mode hemat data tidak lagi membuat halaman gagal dibaca; URL bertanda tangan dimuat langsung dari sumbernya
- OCR & terjemah panel diperbaiki di build rilis
- Sign in Google Drive tidak crash di build tanpa client secrets
- Sync/backup tidak lagi menghilangkan data pustaka; rahasia PIN/sync tidak ikut backup; login OAuth hanya diterima kalau dimulai dari aplikasi
- Download lebih aman: chapter setengah jadi tidak dianggap selesai, halaman rusak diunduh ulang, extension diverifikasi terhadap daftar store sebelum dipasang
- Reader, pencarian global, migrasi, dan database diperbaiki dari temuan audit; error per-sumber tampil jelas

APK: `tachiris.apk` (arm64), `tachiris-arm32.apk` (arm32). Pasang menimpa versi lama, data tetap.
