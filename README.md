# ManYaw Admin Dashboard 4.4

Aplikasi Android internal untuk administrasi layanan ManYaw 4.0.

- Package: `app.manyaw.admin`
- Version: `4.4` (versionCode `8`)
- Min SDK: 23 (Android 6.0)
- Compile/Target SDK: 35
- Kotlin, Jetpack Compose, Material 3

## Fitur

- Firebase Admin credential setup melalui field Client Email dan Private Key.
- Penyimpanan lokal terenkripsi Android Keystore (AES-GCM).
- Device Manager: pencarian, detail akun/device, username, ban/unban, dan penghapusan data.
- Pengelolaan konfigurasi aplikasi dan notifikasi.
- User Profile listing.
- Owner Badge Management: grant/revoke berdasarkan email tanpa histori badge.\n- Reset Semua Ikatan Akun: kosongkan accounts.deviceId, hapus devices + email_registry, Auth/username/library tetap.
- Lepas Ikatan Device: reset binding satu device tanpa menghapus akun/library, untuk model 1 email = 1 device.
- Hapus Data Tanpa Email: scan/pratinjau kandidat palsu tanpa email, konfirmasi frasa, lalu hapus Auth dan dokumen terkait; data beraktivitas nyata dan Owner dikecualikan.
- Bulk cleanup: hapus data Firebase Auth dan dokumen pengguna, dengan akun Owner dikecualikan.\n- Client cache invalidation: kirim sinyal pembersihan cache melalui `config/app`; aplikasi client harus mendukung `cacheClearVersion`.

## Keamanan

Kredensial tidak disimpan di repository. Masukkan melalui dashboard pada perangkat admin. Penyimpanan lokal terenkripsi tidak menjadikan Service Account Key aman dari ekstraksi perangkat yang telah dikompromikan; batasi perangkat admin dan rotasi key jika diduga bocor. Jangan pernah membagikan APK admin kepada pengguna umum.

## Build

```bash
./gradlew :app:assembleDebug
```

GitHub Actions menghasilkan artifact debug APK untuk pengujian internal.
