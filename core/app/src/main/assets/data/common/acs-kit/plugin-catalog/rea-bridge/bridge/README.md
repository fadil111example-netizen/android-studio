# Nexus Bridge 2.1

Satu server MCP (Streamable HTTP) untuk dijalankan **di dalam Debian proot / Termux / PC / VPS**.
Tanpa dependensi npm — hanya Node.js **22.23.4+** (syarat REA).

```
Nexus Agent (Android) ──HTTP /mcp (SSE + ping 15 dtk)──▶ Nexus Bridge (Debian) ──stdio──▶ rea mcp (morluto/rea)
                                                            │                                  └─▶ Ghidra (JVM) + decompiler native ARM64
                                                            └─ tool debian_* · health_check · rea_restart
```

## Yang baru di 2.1

| Fitur | Keterangan |
|---|---|
| **SSE heartbeat** | Selama `tools/call` / `tools/list` berjalan, bridge mengirim `: ping` tiap 15 dtk (`HEARTBEAT_MS`). Koneksi HTTP dari aplikasi tidak pernah dianggap idle walau Ghidra memproses 1–4 menit. |
| **Pembatalan** | `notifications/cancelled` dari klien, atau klien memutus koneksi → bridge meneruskan pembatalan ke REA (dan membunuh proses `debian_exec`). Tidak ada pekerjaan yatim. |
| **Env diteruskan ke REA** | `GHIDRA_INSTALL_DIR`, `JAVA_HOME`, `REA_GHIDRA_STARTUP_TIMEOUT_MS` (default 300000), `REA_JADX_MCP_JAR`, `PATH` (dengan `$JAVA_HOME/bin`). Otomatis dideteksi bila belum diset. |
| **Diagnosa** | `GET /doctor` dan tool `health_check` / `doctor`: Node, REA, Java JDK, Ghidra, binary `…/Decompiler/os/linux_arm_64/decompile` (dicek header ELF-nya), JADX, penyimpanan. Dipakai indikator hijau/kuning/merah di tab MCP aplikasi. |
| **Tool Mode** | `REA_TOOL_MODE=compact` (atau header `X-Nexus-Tool-Mode`) hanya mengekspos ±68 tool RE esensial + `debian_*` dari 288 tool REA. Default `full`. Aplikasi Android punya pilihan sendiri di tab MCP. |
| **Anotasi read-only** | Tool analisis statis REA (list/search/inspect/procedure/xrefs/decompile…) ditandai `readOnlyHint:true` agar klien tidak minta persetujuan tiap panggilan. |
| **Cleanup** | Tool `rea_restart` (opsional `kill_orphans=true`) menghentikan REA + JVM Ghidra yang nyangkut. |
| **GET /mcp** | Stream SSE server→klien (hanya ping) sesuai spesifikasi Streamable HTTP. |

## Pasang (sekali) & jalankan

```bash
# di dalam Debian proot (Termux: proot-distro login debian --bind /sdcard:/sdcard)
curl -fsSL https://raw.githubusercontent.com/fadil111example-netizen/enhance-coding-agent-capabilities/refs/heads/main/rea-bridge/install.sh | bash

~/nexus-bridge/nexus-bridge.sh start      # latar belakang
~/nexus-bridge/nexus-bridge.sh doctor     # Bridge · Node · REA · Java · Ghidra · decompiler native
~/nexus-bridge/nexus-bridge.sh status | logs | restart | stop | env
```

`install.sh` (aman diulang) mengerjakan: apt (`openjdk-21-jdk build-essential clang cmake make bison flex procps unzip wget …`),
Node 22 via nvm, unduh **Ghidra 12.2** ke `/opt/tools/ghidra`, pasang JDK yang disyaratkan Ghidra, **`./support/gradle/gradlew buildNatives`**
(membangun `linux_arm_64` — rilis resmi hanya berisi binary x86-64), `npm i -g rea-agents`, JADX headless MCP, lalu menulis
`JAVA_HOME`, `GHIDRA_INSTALL_DIR`, `REA_GHIDRA_STARTUP_TIMEOUT_MS=300000` ke `~/.bashrc` **dan** `~/nexus-bridge/nexus-bridge.env`
(dibaca `nexus-bridge.sh`, karena `~/.bashrc` tidak terbaca saat bridge dijalankan lewat `nohup`).

> **Catatan JDK:** Ghidra 12.2 mensyaratkan **JDK 25+** (`application.java.min=25`) dan REA menolak JDK yang lebih lama. Karena itu
> `openjdk-21-jdk` tetap dipasang, tetapi `JAVA_HOME` diarahkan ke JDK 25 (apt `openjdk-25-jdk` atau Temurin dari Adoptium → `/opt/tools/jdk-25`).
> Ingin tetap `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64`? `NEXUS_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64 bash install.sh`
> — tetapi `health_check` akan menandai Ghidra 12.2 tidak siap.

Di aplikasi: **MCP → REA** → endpoint `http://127.0.0.1:8000/mcp` → **Install & siapkan REA**. Kartu REA menampilkan status Bridge / REA / Ghidra.

## Agar file HP terlihat dari Debian

```bash
termux-setup-storage                               # di Termux, sekali
proot-distro login debian --bind /sdcard:/sdcard   # login Debian dengan bind
```
Cek lewat tool `debian_storage_check`. Alias `/sdcard`, `/storage/emulated/0`, `/storage/self/primary` otomatis disamakan.

## Tool

`health_check` · `doctor` · `rea_status` · `rea_restart` · `debian_info` · `debian_storage_check` · `debian_exec` · `debian_list_dir` ·
`debian_tree` · `debian_read_file` · `debian_write_file` · `debian_edit_file` · `debian_grep` · `debian_glob` · `debian_file_info` ·
`debian_hexdump` · `debian_strings` + **semua 288 tool REA** (Ghidra: `open_binary`, `list_procedures`, `procedure_pseudo_code`,
`procedure_assembly`, `xrefs`, `search_strings`, `analyze_function`, `close_binary`, …; Android: `inspect_android_package`,
`search_android_classes`, `inspect_android_jni_bindings`, …).

## Konfigurasi (env atau flag)

| Env | Default | Keterangan |
|---|---|---|
| `PORT` / `--port` | `8000` | |
| `HOST` / `--host` | `127.0.0.1` | `0.0.0.0` agar PC/HP lain bisa akses (**wajib** `BRIDGE_TOKEN`) |
| `BRIDGE_TOKEN` / `--token` | kosong | `Authorization: Bearer <token>` (isi juga di kolom Header aplikasi) |
| `REA_CMD` / `--rea-cmd` | `rea mcp` | mis. `npx -y rea-agents mcp` |
| `REA_IDLE_MS` | `600000` | Matikan REA setelah idle (0 = tidak pernah) — membebaskan RAM Ghidra |
| `REA_TIMEOUT_MS` | `1800000` | Batas satu panggilan tool REA |
| `HEARTBEAT_MS` | `15000` | Interval ping SSE |
| `REA_TOOL_MODE` / `--tool-mode` | `full` | `compact` = tool RE esensial saja |
| `GHIDRA_INSTALL_DIR` | `/opt/tools/ghidra` | |
| `JAVA_HOME` | auto | JDK yang memenuhi syarat Ghidra dipilih otomatis |
| `REA_GHIDRA_STARTUP_TIMEOUT_MS` | `300000` | Batas import+analisis Ghidra pertama (naikkan untuk `.so` besar) |
| `REA_JADX_MCP_JAR` | auto | JAR JADX headless (analisis DEX APK) |
| `CORS_ORIGIN` | `*` | |
| `SESSION_TIMEOUT_MS` | `1800000` | |
| `BRIDGE_ROOT` | folder saat start | Folder kerja default |
| `--no-rea` | | Hanya tool `debian_*` (+ `health_check`) |

Endpoint: `POST/GET/DELETE /mcp` · `GET /healthz` · `GET /doctor[?deep=1]` (dengan token bila `BRIDGE_TOKEN` diset).

## Troubleshooting

| Gejala | Tindakan |
|---|---|
| Ghidra "ERROR" di `doctor` | Ikuti baris *Perbaikan*; paling sering: `cd /opt/tools/ghidra/support/gradle && ./gradlew buildNatives` atau JDK < 25 |
| `open_binary` timeout | Naikkan `REA_GHIDRA_STARTUP_TIMEOUT_MS` (mis. 900000) di `nexus-bridge.env`, `nexus-bridge.sh restart` |
| Koneksi putus saat layar mati | Di Termux: `termux-wake-lock`; matikan optimasi baterai untuk Termux & Nexus Agent |
| Sesi nyangkut / RAM penuh | Agen memanggil `close_binary`; bila gagal `rea_restart` (`kill_orphans=true`) |
| Port 8000 dipakai | Hentikan supergateway lama atau `PORT=8001` |

> Jangan membuka bridge ke internet publik tanpa token. Gunakan REA/Ghidra hanya pada software yang Anda miliki atau berwenang menganalisisnya.
