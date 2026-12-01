<div align="center">

  <img src="screenshots/monitoring.png" alt="LenzNode Web Dashboard" width="100%" style="max-width: 860px; border-radius: 12px; box-shadow: 0 10px 30px rgba(0,0,0,0.35);">

  <br/><br/>

  <h1>LenzNode</h1>
  <p><strong>Mini Server Linux, Penyimpanan Cloud Pribadi &amp; AI Gateway untuk Android (Aplikasi APK &amp; Termux)</strong></p>

  <p>
    <a href="https://github.com/Lenzx999/LenzNode/releases/latest"><img src="https://img.shields.io/badge/version-v2.3.1-blue?style=flat-square" alt="Version"></a>
    <img src="https://img.shields.io/badge/APK-Android%207.0%E2%80%9316-10B981?style=flat-square" alt="Android APK">
    <img src="https://img.shields.io/badge/Termux-Android%205.0%E2%80%9316-06B6D4?style=flat-square" alt="Termux CLI">
    <img src="https://img.shields.io/badge/runtime-100%25%20Native%20Android-8B5CF6?style=flat-square" alt="Native Runtime">
    <a href="CHANGELOG.md"><img src="https://img.shields.io/badge/changelog-view-f97316?style=flat-square" alt="Changelog"></a>
    <img src="https://img.shields.io/badge/license-MIT-EAB308?style=flat-square" alt="License">
  </p>

  <p>
    <a href="https://github.com/Lenzx999/LenzNode/releases/latest/download/LenzNode-arm64-v8a.apk"><img src="https://img.shields.io/badge/Download%20APK-64--bit%20(arm64--v8a)-10B981?style=for-the-badge&logo=android&logoColor=white" alt="Download APK 64-bit"></a>
    <a href="https://github.com/Lenzx999/LenzNode/releases/latest/download/LenzNode-armeabi-v7a.apk"><img src="https://img.shields.io/badge/Download%20APK-32--bit%20(armeabi--v7a)-0284C7?style=for-the-badge&logo=android&logoColor=white" alt="Download APK 32-bit"></a>
    <a href="https://github.com/Lenzx999/LenzNode/releases/latest"><img src="https://img.shields.io/badge/Semua%20Rilis-GitHub%20Releases-18181B?style=for-the-badge&logo=github&logoColor=white" alt="GitHub Releases"></a>
  </p>

</div>

---

## Download Aplikasi (APK)

Pilih file APK di bawah ini (mendukung **Android 7.0 hingga Android 16**, langsung terunduh tanpa perlu login GitHub):

| Versi Android | File APK | Keterangan | Unduh Langsung |
| :--- | :--- | :--- | :--- |
| **Android 7.0 – 16** | `LenzNode-arm64-v8a.apk` | **Rekomendasi** untuk mayoritas perangkat Android 64-bit | [**Download (64-bit)**](https://github.com/Lenzx999/LenzNode/releases/latest/download/LenzNode-arm64-v8a.apk) |
| **Android 7.0 – 16** | `LenzNode-armeabi-v7a.apk` | Untuk perangkat Android 32-bit | [**Download (32-bit)**](https://github.com/Lenzx999/LenzNode/releases/latest/download/LenzNode-armeabi-v7a.apk) |

> **Perangkat Android 5.0 – 6.x?** Gunakan **Edisi Termux CLI** di bawah ini — tetap ringan dan berjalan penuh tanpa perlu APK.
> Halaman rilis lengkap: [**github.com/Lenzx999/LenzNode/releases**](https://github.com/Lenzx999/LenzNode/releases/latest)

---

## 2 Edisi Resmi LenzNode

LenzNode tersedia dalam **2 edisi** yang sama-sama berjalan **100% Native Android** (tanpa emulasi berat, sangat ringan & stabil untuk Bot WhatsApp maupun website):

| Edisi | Kompatibilitas | Cara Pasang | Lingkungan Sistem |
| :--- | :--- | :--- | :--- |
| **Aplikasi Android (APK)** | **Android 7.0 – 16** | [**Unduh & pasang file `.apk`**](https://github.com/Lenzx999/LenzNode/releases/latest) | **Native Android** bawaan aplikasi (tanpa perlu Termux) |
| **Termux CLI** | **Android 5.0 – 16** | Jalankan `install.sh` di **Termux** | **Native Termux** |

---

## Edisi 1: Aplikasi Android (APK) — Android 7.0 – 16

Cocok untuk pengguna yang ingin langsung memakai server dalam 1 aplikasi tanpa memasang Termux. Kini berjalan **100% native langsung di sistem Android**, sehingga performa Bot WhatsApp, server web, dan pemasangan paket secepat Termux asli tanpa lapisan virtualisasi tambahan.

### Mode Penggunaan di Aplikasi
- **Jadikan HP Ini Server**: Otomatis menyiapkan Node.js, Git, OpenSSH (`2222`), `cloudflared`, pengelola paket `pkg`/`apt`, dan Dashboard (`8080`). Sudah dilengkapi **Terminal** interaktif bawaan (tombol `ESC`, `TAB`, `CTRL`, `ALT`, panah) dan **File Manager** (tekan lama untuk salin, bagikan ke aplikasi lain, buat link ber-PIN, edit, ubah nama, hapus).
- **Akses Server Lain**: Hubungkan aplikasi ke server LenzNode lain memakai IP lokal atau URL Tunnel beserta **Token Akses (`lnz_...`)** dari menu *Pengaturan ➜ Jaringan*.

---

## Edisi 2: Termux CLI — Android 5.0 – 17

Direkomendasikan untuk perangkat **Android 5.0 – 6.x**, atau pengguna **Android 7.0 – 17** yang sudah terbiasa memakai **Termux**.

Buka aplikasi **Termux** (disarankan versi [F-Droid](https://f-droid.org/packages/com.termux/)), lalu jalankan satu perintah ini:

```bash
pkg update -y && pkg install git -y && rm -rf LenzNode && git clone https://github.com/Lenzx999/LenzNode.git && cd LenzNode && bash install.sh
```

### Agar Baterai, Sensor & Hardware Terdeteksi di Android 13 – 17 (Termux CLI)
Pada Android versi terbaru tanpa root, akses langsung sistem ke file sensor baterai dan `/proc/stat` dibatasi oleh Android:
1. Pasang aplikasi pendamping [**Termux:API**](https://f-droid.org/packages/com.termux.api/) dari sumber yang sama (**F-Droid**, jangan dicampur dengan Play Store agar tanda tangan aplikasi cocok), lalu jalankan sekali perintah ini di Termux untuk memastikan paket pendukung terpasang:
   ```bash
   pkg install -y termux-api && termux-battery-status
   ```
2. Jika muncul permintaan izin sistem (kamera untuk senter / lokasi / notifikasi), pilih **Izinkan**. Dengan **Termux:API**, pembacaan **Baterai (%, Voltase, Arus, Suhu Baterai), Senter, dan Getar** akan langsung terbaca di dashboard.
3. **Pemakaian CPU (%)** otomatis dihitung dari seluruh proses milik Termux (Node, Bot WA, PM2, `cloudflared`), sedangkan **suhu SoC CPU** pada perangkat tanpa root mengikuti izin kernel masing-masing HP.
4. *(Tips kestabilan Android 12–17)* Jika proses server/Bot WA di Termux sering berhenti mendadak dengan `signal 9`, aktifkan **Disable child process restrictions** di *Opsi Pengembang (Developer Options)* atau jalankan via ADB:
   ```bash
   adb shell device_config put activity_manager max_phantom_processes 2147483647
   ```

---

## Perintah Dasar Terminal (Sama untuk APK & Termux)

Karena **Aplikasi APK** dan **Termux CLI** kini sama-sama berjalan **Native Android**, seluruh perintah dan folder kerjanya seragam:

| Kebutuhan | Perintah |
| :--- | :--- |
| Perbarui daftar paket | `pkg update` *(atau `apt update`)* |
| Pasang paket tambahan (`python`, `php`, `ffmpeg`, dll.) | `pkg install <nama-paket>` *(atau `apt install <nama-paket>`)* |
| Hapus paket | `pkg remove <nama-paket>` |
| Folder kerja awal | `~/workspace` |
| Kelola / update LenzNode | Lewat menu **Pengaturan** di dashboard *(atau perintah `lenz status`, `lenz update`, `lenz restart` di Termux CLI)* |

---

## Akses Dashboard & Login Default

- **Di HP sendiri**: `http://127.0.0.1:8080`
- **Satu jaringan Wi-Fi**: `http://<IP-Lokal-HP>:8080`
- **Dari internet (Tunnel)**: URL Cloudflare Tunnel yang tampil di *Pengaturan ➜ Jaringan*
- **Login bawaan**: Username `admin` | Password `admin123` *(otomatis tersinkron dengan password SSH port `2222`, segera ubah di menu Pengaturan)*

---

## Fitur Utama

- **Pemantauan Real-Time**: Pantau CPU, RAM, penyimpanan, suhu, baterai, serta kontrol senter.
- **Terminal Bawaan**: Ketik perintah langsung di Terminal aplikasi Android maupun lewat Terminal di browser tanpa batasan RAM buatan.
- **File Manager**: Tekan lama untuk salin/tempel folder, ekstrak atau unduh ZIP, bagikan ke aplikasi lain, atau buat link unduh ber-PIN.
- **Logs Server & PM2**: Pembaruan otomatis dengan filter kategori (`Semua`, `Keamanan`, `Jaringan`, `Sistem`, `Error`) dan pilihan log per aplikasi.
- **App Center & Pembaruan 1-Klik**: Pasang layanan seperti **9Router**, **Nextcloud**, dan **Immich**, serta update langsung dari GitHub.

---

## Agar Server Tetap Aktif 24 Jam

1. Buka *Pengaturan HP ➜ Aplikasi ➜ LenzNode (atau Termux dan Termux:API) ➜ Baterai*, pilih **Tidak Dibatasi (*Unrestricted*)**.
2. Kunci aplikasi **LenzNode** / **Termux** di menu *Recent Apps* agar tidak ditutup sistem.
3. Pada **Android 12–17**, jika ingin menjalankan banyak bot sekaligus di Termux CLI, pastikan *Disable child process restrictions* aktif di *Opsi Pengembang* bila tersedia.

---

## Catatan Rilis & Lisensi

- Riwayat pembaruan lengkap tersedia di [CHANGELOG.md](CHANGELOG.md).
- Pengembang: **Lenz** ([@Lenzx999](https://github.com/Lenzx999)) — [lenznity.my.id](https://lenznity.my.id) • Lisensi **MIT**.
