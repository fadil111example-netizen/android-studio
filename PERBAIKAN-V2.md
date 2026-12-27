# Perbaikan V2 — Terminal, Paket Terbaru, AI Agent Mandiri, Plugin, Web Studio, Tampilan

> Dikerjakan tanpa Android SDK di lingkungan perbaikan, jadi **belum dikompilasi**. Build lewat
> GitHub Actions / `./gradlew :core:app:assembleDebug`, lalu uji di perangkat. Berkas Kotlin sudah
> diperiksa sintaksnya dengan kotlinc dan modul plugin/MCP diperiksa semantiknya.

## 1. Terminal & paket versi terbaru

**Akar masalah.** Repo apt aplikasi (`acs-packages-arm64-64c907.gitlab.io`) adalah salinan beku
(Sep 2025: Node 24.7.0, Python 3.12.11). Paket Termux resmi (Node 26.x, Python 3.14.x) *tidak bisa*
dipasang langsung karena binarinya memuat path `/data/data/com.termux/...` sedangkan aplikasi ini
memakai `/data/data/com.tom.rv2ide/...`.

**Solusi: ACS Terminal Kit** (`core/app/src/main/assets/data/common/acs-kit/`, dipasang otomatis ke
`$PREFIX/bin` oleh `AcsKitInstaller` — setelah bootstrap dan setiap start aplikasi):

| Perintah | Fungsi |
| --- | --- |
| `acs-distro install` | Pasang proot resmi + **Ubuntu LTS terbaru** (otomatis mencari rilis, verifikasi SHA256) |
| `acs-runtime install node [latest\|lts\|ver]` | Node.js/npm/npx **resmi terbaru** dari nodejs.org (checksum diverifikasi) |
| `acs-runtime install python` | Python terbaru (uv / python-build-standalone) + pip |
| `acs-runtime install go \| rust \| java` | Go, Rust (rustup), OpenJDK terbaru |
| `acs-runtime apt <paket>` | Paket apa pun dari Ubuntu terbaru (radare2, ffmpeg, php, ruby, ...) |
| `acs-runtime check / upgrade / use latest\|native` | Bandingkan versi, perbarui, pilih runtime |
| `acs-doctor [--fix]` | Diagnosa & perbaiki apt/dpkg/DNS/runtime |
| `acs-plugin ...` | Kelola plugin (lihat bawah) |

Hasilnya dipanggil seperti biasa: `node -v`, `npm i`, `npx`, `python3`, `pip install`, `go`, `cargo`
(shim di `~/.acs/shims` otomatis masuk `PATH`).

**`pkg install nodejs` sekarang pintar.** Fungsi `pkg` (profile.d/acs-kit.sh) menjalankan `pkg`
asli, lalu bila versi repo lebih lama dari rilis resmi — atau paketnya tidak ada (golang, rust) —
menawarkan: *"Pasang Node versi TERBARU sekarang? [Y/n]"*. Atur `ACS_AUTO_LATEST=1` (otomatis) atau
`0` (tidak pernah). `pkg update/upgrade` berjalan normal lalu menampilkan perbandingan versi.
`command_not_found` memberi petunjuk instalasi yang tepat.

> Catatan jujur: ini bukan "salinan biner Termux resmi" (tidak mungkin, beda prefix). Untuk repo apt
> yang ikut ter-update, bangun ulang paket dengan `termux-packages` memakai
> `TERMUX_APP_PACKAGE=com.tom.rv2ide` lalu terbitkan sebagai repo apt Anda — kit ini adalah jalur
> yang langsung bekerja hari ini tanpa menunggu itu.

## 2. AI Agent

* **Sesi mandiri.** Akar bug: izin berkas mengikuti proyek yang terbuka di editor
  (`AIPermissionManager.effectiveDirectories`) dan "Sesi baru" memanggil `openSession` yang memakai
  ulang root proyek. Sekarang `AgentRuntime.newSession()` membuat sesi benar-benar baru dengan ruang
  kerja sendiri (`~/ai-workspaces/<id>`) dan izin mengikuti ruang kerja *sesi*, bukan proyek editor.
* **Pilih ruang kerja & auto-izin.** Tombol *Sesi baru* membuka dialog: ruang kerja kosong, folder
  proyek mana pun di StudioProjek, seluruh penyimpanan, atau path bebas — plus tombol
  **Auto izinkan semua**. Ketuk subjudul header untuk mengganti folder kerja sesi berjalan.
* **MCP/REA benar-benar jalan.** Akar bug: `npx` dijalankan tanpa shell, dengan PATH ke
  `/data/data/com.termux` (salah), tanpa `LD_LIBRARY_PATH/HOME/TMPDIR`. Kini semua subprocess
  (shell agen, MCP, REA, plugin) memakai `AcsEnv` — satu lingkungan yang benar. `rea-agents@latest`,
  handshake `initialize` tidak diulang, dan kegagalan start tidak lagi di-cache selamanya.

## 3. Plugin (gaya Antigravity)

`PluginManager` memuat `~/.acs/plugins/<id>/plugin.json` dan `<proyek>/.acs/plugins/*/plugin.json`:
**tool shell** (dengan parameter `{{nama}}`), **server MCP stdio**, **skill**, dan **prompt tambahan**.
Aktif di giliran AI berikutnya tanpa restart. REA sudah bawaan (tool `mcp__rea__*`). Katalog plugin: `ghidra`, `jadx-apktool`,
`radare2` (`acs-plugin catalog`, `acs-plugin install ghidra`). Buat sendiri: `acs-plugin new <id>`.

## 4. Web Studio

* Server Node/Python/PHP kini memakai `AcsEnv` (PATH/HOME benar) dan **memasang runtime yang belum
  ada secara otomatis** (versi terbaru) sebelum menjalankan proyek.
* Server statis: port sibuk otomatis pindah ke port berikut, dukungan **Range** (video/audio),
  fallback **SPA** (React/Vue router), header CORS.
* Template Node: celah *path traversal* (`/../server.js`) ditutup.

## 5. Tampilan

Palet Material 3 baru (indigo–violet–cyan) untuk terang & gelap lengkap dengan peran
`surfaceContainer*`, font sistem (bersih & cepat), dan seluruh gradien kepala layar/splash/kartu
disamakan. Layar yang memakai warna tema otomatis ikut.
