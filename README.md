# Timesync

Aplikasi Android utilitas untuk sinkronisasi waktu WIB presisi (`https://time.is/id/Jakarta`), pre-warm otomatis `H-5` s/d `H-1`, eksekusi `WAR` pada `T1`, serta fase lanjutan `GOTCHA!` untuk **Shopee Lite** (`com.shopee.lite.id`), **Shopee** (`com.shopee.id`), dan **Tokopedia** (`com.tokopedia.tkpd`).

## Fitur Utama
- **Multi-Probe Time Convergence & Tight Lock**: Melakukan beberapa kali uji waktu ke `https://time.is/id/Jakarta` hingga selisih beruntun `<= 6 ms` sebelum dikunci, dengan toleransi pergeseran pasca-kunci ketat `±5 ms`.
- **Safe Overlay & HUD**: Menampilkan jam WIB milidetik di bawah tombol kontrol, indikator status penguncian waktu, tombol darurat `STOP` (*kill-switch*), serta *marker* `T1` & `T2` dengan pembatas area aman layar.
- **Guard Keamanan Berlapis**:
  - Validasi paket aplikasi aktif (`com.shopee.lite.id`, `com.shopee.id`, `com.tokopedia.tkpd`).
  - Berhenti otomatis saat halaman pembayaran terdeteksi (`PAYMENT_PAGE_DETECTED`).
  - Berhenti otomatis saat muncul dialog penghalang (`BLOCKING_MODAL_DETECTED`) atau layar macet (`UI_FROZEN_STALE_SCREEN` / `GESTURE_BLOCKED_OR_UI_FROZEN`).
  - Batas sesi otomatis maksimal 10 menit (`MAX_DURATION_10_MIN`).
