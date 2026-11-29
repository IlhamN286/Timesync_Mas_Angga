# Timesync v3.0 (Complete Unified Build)

Proyek otomatisasi flash sale Android yang menyatukan seluruh fitur hasil brainstorm:
- **Sinkronisasi Jam Atomik WIB (`time.is/id/Jakarta`)** + jam *monotonic* + tampilan offset bersih (`+XX ms` / `-XX ms`).
- **Mode WAR**: Presisi milidetik dengan dukungan khusus **Shopee Lite (`T1 ORDER` 180 ms)** maupun multi-target **Shopee / Tokopedia (`T1 -> T2`)**.
- **Mode Gotcha!**: Ritme klik adaptif **180–320 ms**, *micro-pause* berkala, dan *Auto-Stop* berbatas waktu (default **10 menit**).
- **Mode Puzzle Shopee**: Diaktifkan lewat *checkbox*, memindai jendela verifikasi/puzzle, menjalankan *swipe* kurva manusiawi (jeda 100–300 ms, durasi 300–500 ms), serta **Fallback + Getaran Ganda** yang langsung menghentikan otomatisasi saat puzzle terlalu rumit atau gagal dikenali.
- **Floating HUD & Marker Terpisah**: Kontrol `ARM`, `GOTCHA`, `STOP` (kill-switch instan), marker geser `T1`/`T2`, *Auto-Stop* halaman pembayaran, dan *workflow* kompilasi otomatis via **GitHub Actions** (`assembleDebug -x test`).
