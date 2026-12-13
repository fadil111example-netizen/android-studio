<p align="left">
  <img src="https://avatars.githubusercontent.com/u/234419170?s=400&u=43571ebf481969baafb8399813ad57f46c19eb95&v=4" alt="Android Code Studio" width="84" height="84"/>
</p>

<h2 align="left"><b>Android Code Studio</b></h2>

<p align="left">
  IDE Android lengkap yang berjalan <b>di dalam perangkat Android</b>: menulis kode, membangun APK
  dengan Gradle, dan sekarang dengan <b>AI Agent</b> yang benar-benar bisa membaca, mengubah, dan
  menjalankan perintah pada proyek Anda.
</p>

<p align="left">
  <img src="https://img.shields.io/badge/License-GPLv3-blue.svg" alt="License">
  <img src="https://img.shields.io/badge/ABI-arm64--v8a-informational" alt="ABI">
  <img src="https://img.shields.io/badge/minSdk-26-success" alt="minSdk">
  <img src="https://img.shields.io/badge/Kotlin-Java-orange" alt="Languages">
</p>

---

## Daftar isi

- [Fitur utama](#fitur-utama)
- [AI Agent](#ai-agent)
  - [Menyiapkan penyedia dan model](#menyiapkan-penyedia-dan-model)
  - [Izin dan keamanan](#izin-dan-keamanan)
  - [Tool yang bisa dipakai agen](#tool-yang-bisa-dipakai-agen)
  - [MCP (Model Context Protocol)](#mcp-model-context-protocol)
  - [Memori dan skill proyek](#memori-dan-skill-proyek)
- [Web Studio](#web-studio)
- [Dokter Proyek](#dokter-proyek)
- [Terminal](#terminal)
- [Membangun dari sumber](#membangun-dari-sumber)
- [Struktur repositori](#struktur-repositori)
- [Lisensi](#lisensi)

---

## Fitur utama

- **Gradle & AGP** — membangun APK/AAB langsung di perangkat, dengan JDK 17 dan Android SDK bawaan.
- **Editor kode** — berbasis `sora-editor`: penyorotan sintaks, pelengkapan kode, lipat kode, dan
  navigasi cepat.
- **Terminal** — sesi shell penuh (bash) dengan paket yang sudah terpasang; bisa dibuka dari sesi
  kode, dari chat AI, atau sebagai layar tersendiri.
- **Git & GitHub** — klon, commit, push, PR, dan penjelajahan berkas repositori.
- **Web Studio** — menulis dan menjalankan proyek HTML/CSS/JS langsung di perangkat.
- **Dokter Proyek** — memeriksa JDK/SDK/NDK/Git/ADB/ruang penyimpanan dan memperbaiki Gradle
  wrapper yang tidak cocok.
- **AI Agent** — asisten kode dengan akses berkas, shell, dan diagnosa error (lihat di bawah).

---

## AI Agent

Agen berjalan di **layar chat penuh sendiri** (bukan tab sempit), dan **sesinya tetap hidup di latar
belakang** ketika Anda menutup layar chat. Kembali ke chat kapan pun: riwayat, memori, dan skill
masih utuh.

### Menyiapkan penyedia dan model

1. Buka **AI Agent → ikon pengaturan** (atau kartu *AI Agent* di layar utama).
2. Ketuk **Tambah penyedia**.
3. Isi:
   - **Nama** — bebas, mis. `TokenHarbor`.
   - **Base URL** — endpoint OpenAI-compatible yang **diakhiri `/v1`**, misalnya:
     - `https://openrouter.ai/api/v1` (OpenRouter)
     - `https://api.tokenharbor.ai/v1` (TokenHarbor)
     - `https://api.deepseek.com/v1`
     - `https://api.groq.com/openai/v1`
     - `http://127.0.0.1:11434/v1` (Ollama di perangkat yang sama)
   - **API key** — kunci dari penyedia tersebut.
   - **Gaya API** — `OpenAI` atau `Anthropic`.
4. Ketuk **Ambil model**. Daftar model muncul di dialog **pencarian** dengan filter
   **Semua / Gratis** — pilih model yang diinginkan (mis. model `:free` di OpenRouter).
5. Ketuk **Tes** untuk memastikan key, URL, dan model benar-benar menjawab.
6. Simpan, lalu aktifkan **Pakai penyedia ini**.

Model dan penyedia disimpan di preferensi aplikasi; agen langsung memakai konfigurasi baru tanpa
restart.

### Izin dan keamanan

Halaman pengaturan agen punya tiga sakelar penting:

| Sakelar | Arti |
| --- | --- |
| **Auto izinkan semua** | Agen boleh langsung membaca/menulis/menjalankan tanpa bertanya. Matikan untuk menyetujui setiap aksi. |
| **Izinkan shell** | Mengaktifkan tool `run_shell` (Gradle, git, perintah sistem). |
| **Baca di mana saja** | Membaca berkas di luar proyek (mis. dari `/storage/emulated/0`). |

Selain itu ada daftar **direktori yang diizinkan** (root proyek selalu ditambahkan otomatis). Setiap
penulisan berkas membuat cadangan `.aibak` dan dibatasi ukuran maksimum agar tidak merusak proyek.

### Tool yang bisa dipakai agen

| Tool | Kegunaan |
| --- | --- |
| `read_file` | Membaca berkas dengan nomor baris. |
| `write_file` | Menulis/membuat berkas (dengan cadangan otomatis). |
| `edit_file` | Mengubah potongan teks yang unik. |
| `grep` | Mencari pola di seluruh proyek, lengkap dengan konteks. |
| `glob` | Menemukan berkas dengan pola `**`. |
| `list_dir` | Melihat isi direktori. |
| `run_shell` | Menjalankan perintah shell. |
| `project_outline` | Ringkasan struktur proyek dan bahasa yang dipakai. |
| `memory_save` / `memory_read` | Memori jangka panjang proyek. |
| `skill_save` / `skill_use` | Menyimpan dan memakai ulang langkah yang terbukti berhasil. |
| `mcp__*` | Tool dari server MCP yang Anda hubungkan. |

Karena agen tahu struktur proyek dan bisa membaca hasil build, ia dapat **menunjuk berkas dan baris**
tempat error terjadi, bukan hanya menebak.

### MCP (Model Context Protocol)

Di pengaturan agen, bagian **Server MCP** memungkinkan menambah server HTTP JSON-RPC:

- **Nama**, **URL**, **header tambahan** (satu per baris, format `Nama: nilai`), dan sakelar aktif.
- Tombol **Tes** menanyakan daftar tool ke server dan menampilkan jumlahnya.
- Tool dari server yang aktif otomatis ditawarkan ke model sebagai `mcp__<server>__<tool>`.

### Memori dan skill proyek

Agen menyimpan pengetahuannya di dalam proyek:

```
.acs/ai-memory.json   catatan penting tentang proyek (arsitektur, konvensi, jebakan)
.acs/ai-skills.json   resep langkah yang bisa dipakai ulang
```

Keduanya bisa dilihat dari pengaturan agen dan ikut terbaca pada sesi berikutnya.

---

## Web Studio

Menulis proyek web di perangkat dan melihat hasilnya langsung:

- Editor HTML/CSS/JS dengan penyorotan sintaks.
- Pratinjau dalam layar dan penyegaran otomatis.
- Manajemen berkas proyek web.

## Dokter Proyek

Memeriksa kesehatan lingkungan build dan menawarkan perbaikan satu ketukan:

- Memeriksa JDK, SDK platform, build-tools, NDK/CMake, Git, token GitHub, ADB Wireless, dan ruang kosong.
- **Sesuaikan Gradle otomatis** — mencocokkan versi Gradle wrapper dengan versi AGP proyek.
- **Pilih versi Gradle manual** dan **kembalikan wrapper dari cadangan**.
- **Buat `local.properties`** dan **bersihkan cache build**.

## Terminal

- Sesi terminal tersendiri maupun tertanam di sesi kode dan di chat AI.
- Keadaan kosong berbentuk kartu dengan satu tombol **Mulai terminal**, bukan layar kosong.
- Bilah tombol tambahan (`ESC`, `TAB`, `CTRL`, `ALT`, panah, `PGUP`/`PGDN`) dengan gaya seragam
  dan area sentuh 44dp.
- Panel **Tampilan terminal** untuk mengatur ukuran teks (slider 8–50) dan menyembunyikan bilah
  tombol tambahan.
- Lingkungan `bash` lengkap dengan `git`, `curl`, dan perkakas umum lain.

---

## Antarmuka

Seluruh layar memakai Material 3 dan **mengikuti tema terang maupun gelap** — tidak ada lagi warna
gradient gelap yang dipaksakan pada teks di tema terang.

- **Splash** — logo dengan animasi alpha/scale/translation singkat (≤ 340 ms) lalu transisi fade.
- **Layar utama** — kartu besar bergradasi (versi terang dan gelap), kartu perkakas bertema, dan
  baris daftar dengan `colorSurfaceContainerLow` + `colorOutlineVariant`.
- **AI Agent** — layar chat penuh, peluncur di sidebar, dan halaman pengaturan yang semuanya
  bertema.
- **Dokter Proyek**, **Web Studio**, **GitHub** — kepala layar bergradasi tiga warna, kartu
  bertema, tombol dengan radius 14dp dan tinggi 44dp.
- Animasi dijaga murah: durasi pendek, tanpa `ViewPropertyAnimator` berantai di daftar, dan
  `itemAnimator` RecyclerView dimatikan pada daftar chat agar streaming tetap lancar.

---

## Membangun dari sumber

Prasyarat: JDK 17, Android SDK **platform 34** dan **build-tools 35.0.0** (lihat
`composite-builds/build-logic/common/src/main/java/com/tom/rv2ide/build/config/BuildConfig.kt`),
serta hanya arsitektur **arm64-v8a**.

`minSdk` 26. Pustaka di `gradle/libs.versions.toml` dipilih pada versi stabil terakhir yang **masih
dapat dikompilasi dengan compileSdk 34** — versi yang menuntut compileSdk 35+ sengaja tidak dipakai.

```bash
./gradlew :app:assembleDebug          # APK debug
./gradlew :app:assembleRelease        # APK rilis (butuh signing acs-fork.jks)
```

Build resmi dijalankan lewat **GitHub Actions** (lihat `.github/workflows/`). Membangun di dalam
aplikasi juga memungkinkan, tetapi butuh waktu lebih lama.

> Catatan: `desugar<Variant>FileDependencies` harus tetap aktif. Mematikannya membuat aplikasi
> gagal saat start dengan `ClassNotFoundException: openjdk.tools.javac.file.CacheFSInfo`.

## Struktur repositori

```
core/app          modul aplikasi utama (layar, AI Agent, Git, Web Studio, Dokter)
core/common       utilitas bersama, preferensi, lingkungan shell
core/resources    resource bersama (tema, ikon, string)
editor/*          komponen editor kode (sora-editor)
termux/*          lapisan terminal (termux-app)
tooling/*         perkakas build (aapt2, dx, dll.)
utilities/*       model & helper bersama
composite-builds  build-logic dan dependensi build
gradle/           katalog versi (libs.versions.toml)
```

## Lisensi

Didistribusikan di bawah **GNU General Public License v3.0**. Proyek ini turunan dari
[AndroidIDE](https://github.com/AndroidIDEOfficial/AndroidIDE) dan
[Android Code Studio](https://github.com/AndroidCSOfficial/android-code-studio); semua berkas asli
mempertahankan header GPL-3.0 mereka.
