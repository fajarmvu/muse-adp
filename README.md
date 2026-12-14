# Muse ADP

**Muse ADP** (`com.adpai.museadp`) adalah aplikasi Android native (Kotlin + Jetpack Compose) berupa *container multi-akun* untuk `https://muse.ai`, dengan isolasi sesi penuh per profil melalui `androidx.webkit` (`ProfileStore` & `WebViewCompat.setProfile`).

> **Versi saat ini:** `v1.4.0` (`versionCode 8`)
> **Basis & atribusi:** Muse ADP v1.4.0 adalah transformasi 1:1 dari [MuseMulti v1.4.0 oleh peraja](https://github.com/peraja/muse-multi) (lisensi MIT, lihat `LICENSE`), yang sendirinya merupakan kelanjutan dari basis kode [Muse Multi oleh gustitriprayoga](https://github.com/gustitriprayoga/muse-multi). Identitas yang dipertahankan dari Muse ADP: paket `com.adpai.museadp`, nama aplikasi "Muse ADP", SDK 35, signer rilis ADP, updater ke repo ini, dan server Muse Space milik sendiri (bukan server peraja).

---

## Fitur

- **Isolasi sesi multi-profil**: tiap akun punya cookie/localStorage/storage WebView terisolasi (`ProfileStore`), pool WebView *warm* maksimal 6, pemulihan URL thread terakhir per akun.
- **Tab Akun**: card-stack swipe vertikal + grid mini, avatar galeri/ikon, badge unread & approval, status VM/sesi, sinkronisasi kuota token otomatis via Server Action `fetchSubscriptionAction` pada sesi muse.ai yang sudah login.
- **Tab Grup (Muse Space)**: obrolan grup multi-akun — @mention membangunkan agent di tiap akun secara paralel (maks 6) dengan menyuntikkan prompt konteks ke composer WebView muse.ai akun itu, swipe kiri balas kutipan / swipe kanan tag, menu ⋮ (Balas/Kirim ulang/Hapus). Pesan grup disimpan di Cloudflare Worker **milik sendiri** (folder `cloudflare-space/`), bukan server pihak ketiga; URL Worker bisa diganti di pengaturan Grup.
- **Tab Monitor**: telemetri lokal (RAM/heap, storage profil, probe muse.ai), status sesi/WebView warm dan profil ber-cookie.
- **Tab Pengaturan**: cek update, bunyi kartu, pantau latar, bebaskan RAM.
- **Workspace WebView**: toolbar (Home/ganti akun/sync/reload/Chats/Search/Settings), file chooser, unduhan via `DownloadManager`, back berjenjang.
- **Notifikasi**: pesan masuk + persetujuan (channel *Pesan Masuk Muse* & *Persetujuan Muse*), izin `POST_NOTIFICATIONS`.
- **Auto-update in-app**: cek rilis terbaru repo ini (`fajarmvu/muse-adp`), unduh APK dan pasang via FileProvider (izin `REQUEST_INSTALL_PACKAGES`).
- **Rilis kecil**: R8 minify + shrink resources, APK universal.

## Muse Space — Worker sendiri

Kode server ada di [`cloudflare-space/`](cloudflare-space/) (`worker.js` + `schema.sql` + README deploy). Default aplikasi menunjuk Worker Muse ADP sendiri; endpoint ditulis transparan di `CloudflareSpaceClient.kt` (tanpa obfuscation, tanpa client key bersama). Autentikasi per room: token acak dibuat aplikasi, server hanya menyimpan hash SHA-256-nya; token salah ditolak `401`. Pesan tersimpan sampai dihapus pengguna (hapus per pesan / bersihkan room dari aplikasi).

## Tech Stack

- Kotlin (JVM target 17), Jetpack Compose + Material 3 (`compose-bom:2024.10.01`)
- `androidx.webkit:webkit:1.12.1` (multi-profile)
- Gradle Kotlin DSL (`compileSdk = 35`, `minSdk = 26`, `targetSdk = 35`)
- Cloudflare Workers + D1 untuk Muse Space

## Struktur Proyek

```text
app/src/main/java/com/adpai/museadp/
├── MainActivity.kt            # Entry point, state, tab Akun/Monitor/Grup/Pengaturan
├── MuseWebViewManager.kt      # Pool WebView multi-profil, bridge JS, sync kuota, URL terakhir
├── SpaceWebViewBridge.kt      # Dispatch prompt grup ke composer muse.ai + tangkap balasan
├── GroupRoom.kt               # State & logika tab Grup (mention, swipe, kirim ulang)
├── CloudflareSpaceClient.kt   # Client API Worker Muse Space (endpoint default transparan)
├── GitHubUpdateManager.kt     # Auto-update dari GitHub Releases repo ini
├── MuseNotificationHelper.kt  # Notifikasi pesan masuk & persetujuan
├── AccountRepository.kt       # Persistensi akun
├── TelemetryCollector.kt      # Telemetri lokal + probe muse.ai
└── ui/                        # Card-stack akun, Grup, Monitor, Pengaturan, workspace
cloudflare-space/              # Server Muse Space (Cloudflare Worker + D1)
```

## Cara Build

Prasyarat: JDK 17/21, Android SDK (`platforms;android-35`, `build-tools;35.0.0`).

```bash
./gradlew assembleDebug     # APK debug
./gradlew assembleRelease   # APK rilis (R8; signing dari keystore.properties bila ada)
```

Signing rilis: salin `keystore.properties.example` ke `keystore.properties`, isi `storeFile`/`storePassword`/`keyAlias`/`keyPassword` (dan `storeType=PKCS12` bila keystore berformat PKCS12). File itu dan keystore **tidak pernah** di-commit.

## Catatan Keamanan

- `keystore/`, `keystore.properties`, `local.properties`, `*.jks`, `*.keystore`, `*.apk`, `*.aab` diabaikan Git. Jangan pernah commit kredensial.
- `usesCleartextTraffic=false` — hanya HTTPS.
- Izin: `INTERNET`, `POST_NOTIFICATIONS`, `REQUEST_INSTALL_PACKAGES`.
- Fitur akun biasa terhubung langsung ke `muse.ai` tanpa server perantara dan tanpa analytics. Hanya tab Grup yang memakai Worker Muse Space (default: Worker milik sendiri di atas).
