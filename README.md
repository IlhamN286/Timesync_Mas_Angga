# Timesync v3.0

Android app untuk pengaturan waktu WIB, Floating HUD, marker koordinat, dan pengiriman gesture melalui Android Accessibility Service.

## Arsitektur aktif

- Package dan application ID: `com.timesync.autoclicker`.
- Launcher: `com.timesync.autoclicker.MainActivity`.
- Floating HUD: `OverlayHudService`.
- Gesture engine dan pengaman layar: `TimesyncAccessibilityService`.
- Sinkronisasi waktu: `TimeSyncManager` menggunakan NTP BMKG dan monotonic clock.
- Validasi konfigurasi sebelum ARM: `TimesyncConfigValidator`.

Kode lama di package `com.timesync.app` sudah dihapus agar hanya ada satu jalur aplikasi yang aktif dan mudah diaudit.

## Fitur yang tersedia

- Sinkronisasi jam WIB melalui NTP BMKG; jam yang tersimpan tidak otomatis dipercaya setelah proses aplikasi dimulai ulang.
- Target waktu dengan format `HH:mm:ss:SSS`.
- Mode WAR untuk Shopee Lite, Shopee, dan Tokopedia sesuai konfigurasi target.
- Mode WAR + GOTCHA untuk alur Shopee yang didukung.
- Floating HUD, marker T1/T2, pengaturan target waktu dari HUD, dan tombol STOP.
- Penghentian otomatis jika aplikasi target berubah, halaman pembayaran terdeteksi, puzzle/verifikasi Shopee terdeteksi, atau sistem menolak gesture berulang.
- CAPTCHA/puzzle tidak diselesaikan otomatis. Ketika terdeteksi, aplikasi menghentikan seluruh otomasi agar pengguna menyelesaikannya sendiri.

## Validasi dan batas konfigurasi

Sebelum sesi dimulai, aplikasi memvalidasi:
- Format dan rentang jam target.
- Jeda T1 ke T2: 30–900 ms.
- Interval WAR: 80–2.000 ms.
- Durasi GOTCHA: 1–60 menit.
- Koordinat marker tidak negatif.
- Kombinasi WAR + GOTCHA hanya untuk target Shopee yang didukung.

START hanya dapat berhasil jika sinkronisasi NTP masih berlaku, Accessibility Service terhubung, dan aplikasi target sedang berada di foreground.

## Build dan pengujian

Workflow GitHub Actions menjalankan:
1. Unit test JVM/Robolectric.
2. Android lint.
3. Build APK debug.
4. Upload laporan test dan APK sebagai artifact.

Build lokal (JDK 17, Android SDK 34, Gradle wrapper 8.7):

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
```

APK debug berada di:

```
app/build/outputs/apk/debug/app-debug.apk
```

## Checklist pengujian perangkat

1. Install APK dan buka aplikasi.
2. Berikan izin Overlay.
3. Aktifkan Timesync Accessibility Service dari pengaturan Android.
4. Kembali ke aplikasi dan pastikan status Accessibility menunjukkan engine terhubung.
5. Jalankan Sync NTP BMKG; pastikan status sinkron berhasil.
6. Buka aplikasi target yang dipilih.
7. Tampilkan HUD, periksa posisi marker T1/T2, lalu STOP.
8. Uji START dengan konfigurasi tidak valid dan pastikan ditolak dengan alasan yang jelas.
9. Uji START tanpa NTP / tanpa Accessibility / tanpa aplikasi target di foreground; semua kondisi harus ditolak.
10. Lakukan uji gesture hanya pada lingkungan uji yang aman, tanpa menyelesaikan transaksi atau pembayaran.
11. Uji STOP manual, pindah aplikasi, dan deteksi halaman pembayaran/puzzle.
12. Kirim logcat jika ada crash atau status yang tidak sesuai.

> Build yang sukses membuktikan source dapat dikompilasi dan test otomatis lulus; perilaku overlay, timing, kompatibilitas vendor Android, dan koordinat tetap harus diverifikasi pada perangkat fisik.
