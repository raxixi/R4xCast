# R4xCast

**Android TV / STB Wireless Receiver** untuk ekosistem **`R4xDesk`**. Tampilkan layar HP Android atau jalankan **Mode DeX (`1920x1080` / `1280x720`)** langsung di TV tanpa kabel HDMI.

## Fitur Utama
- **ADB TCP Built-in (`dadb`)** dengan RSA keypair persisten (otorisasi cukup sekali di HP).
- **Engine Server Kustom (`5.0.1`):** mendukung **filter audio per-UID** (`match:` / `exclude:`) dan mode dinamis **`auto:dex`** (suara aplikasi di DeX → TV, suara aplikasi di layar HP → tetap di HP).
- **Video Hardware Decode:** H.264 lewat `MediaCodec` → `SurfaceView` (`fitCenter` aspect ratio) + `i-frame-interval=1` untuk pemulihan gambar cepat di Wi-Fi.
- **Audio Low-Latency:** raw PCM `48 kHz` stereo lewat `AudioTrack`.
- **Alat Bantu Praktis:** tombol **`Scan Wi-Fi`** (`/24` port `5555`), tombol **`Auto DeX`**, dan tombol **`Pilih App`** (ambil daftar package + UID langsung dari HP).
- **Kontrol Input Lengkap:** antrean FIFO `SingleThreadExecutor`, multi-touch, mouse, keyboard, scroll, dan tekan **Back 2×** untuk kembali ke menu.
- **UI Gelap Ramah TV/STB:** mendukung `LEANBACK_LAUNCHER` (Android TV) dan `LAUNCHER` biasa.

## Cara Install
1. Unduh APK terbaru dari halaman **Releases**:
   `https://github.com/raxixi/R4xCast/releases/latest`
2. Pasang di **STB / Android TV** (Android 7.0+ / API 24+) via USB flashdisk atau ADB:
   ```bash
   adb connect <IP_STB>:5555
   adb install -r R4xCast-v0.2.0.apk
   ```
3. *(Opsional untuk STB lawas tanpa launcher ringan)*: pasang launcher minimalis ramah mouse agar RAM tetap lega.

## Setup Awal
1. Pastikan **HP Android** dan **STB / TV** terhubung ke **Wi-Fi / LAN yang sama** *(untuk streaming real-time paling stabil di STB, disarankan kabel LAN / Ethernet atau Wi-Fi 5 GHz)*.
2. Di **HP Android**, aktifkan **Opsi Pengembang** → **Debugging USB** dan aktifkan ADB TCP:
   ```bash
   adb tcpip 5555
   ```
3. Buka **`R4xCast`** di TV/STB:
   - Tekan **`Scan Wi-Fi`** (atau isi manual IP HP + Port `5555`).
   - Saat pertama kali konek, setujui popup **Allow USB debugging** di layar HP (**Always allow** → **OK**).

## Alur Pakai (Workflow)
1. Buka **`R4xCast`** di TV / STB.
2. Pilih mode tampilan:
   - **`Mode DeX (1080p)`** — membuat layar virtual desktop terpisah di TV sementara layar HP tetap bebas.
   - **`Mirror Layar HP`** — menampilkan layar HP utama apa adanya.
3. Pilih kualitas sesuai jaringan TV:
   - **STB 720p / Wi-Fi 2.4 GHz:** `720p` · `30/60 fps` · `6M` (paling stabil).
   - **Ethernet / Wi-Fi 5 GHz:** `1080p` · `60 fps` · `10M`.
4. Pilih routing **Audio**:
   - **`HP Saja (Off)`** — suara tetap di HP.
   - **`TV (STB)`** — semua suara dialihkan ke TV.
   - **`Both + Filter`** — klik **`Auto DeX`** (otomatis memisahkan suara DeX vs HP) atau klik **`Pilih App`** untuk memilih `exclude:<uid>` / `match:<uid>` manual.
5. Tekan **`CONNECT KE TV`**.
6. *(Opsional)* Buka **`R4xPad`** di layar normal HP sebagai **Stik PS virtual / Touchpad** untuk mengontrol DeX di TV!
7. Tekan **Back 2×** di remote TV untuk keluar kembali ke menu `R4xCast`.

## Ekosistem R4x
- Desktop Client: [RapScrcpy (`R4xDesk`)](https://github.com/raxixi/RapScrcpy)
- Android TV / STB Receiver: [R4xCast](https://github.com/raxixi/R4xCast)
- Virtual Controller: [R4xPad](https://github.com/raxixi/R4xPad)
- Portofolio: [raxixi.loc.cc](https://raxixi.loc.cc)
