#!/usr/bin/env bash
# Pemasang Nexus Bridge + REA + Ghidra — jalankan DI DALAM Debian proot (atau Linux ARM64/x64 / PC / VPS).
#
#   curl -fsSL https://raw.githubusercontent.com/fadil111example-netizen/enhance-coding-agent-capabilities/main/rea-bridge/install.sh | bash
#
# Yang dilakukan (aman dijalankan ulang — langkah yang sudah selesai dilewati):
#   1. apt: openjdk-21-jdk, build-essential, clang, cmake, make, bison, flex, procps, unzip, wget, dll.
#   2. Node.js >= 22.23.4 (syarat REA) lewat nvm bila perlu.
#   3. Unduh Ghidra rilis resmi -> /opt/tools/ghidra, baca syarat Java-nya (Ghidra 12.2 = JDK 25+) dan pasang JDK itu
#      (apt openjdk-25-jdk, atau Temurin dari Adoptium bila apt tidak punya).
#   4. ARM64: compile decompiler native `linux_arm_64` (./support/gradle/gradlew buildNatives) — rilis resmi hanya
#      menyertakan binary x86-64, jadi tanpa langkah ini dekompilasi .so di HP tidak jalan / harus lewat emulasi.
#   5. npm i -g rea-agents (REA, morluto/rea) dan unduh JADX headless MCP (analisis APK/DEX).
#   6. Pasang Nexus Bridge ke ~/nexus-bridge, tulis JAVA_HOME / GHIDRA_INSTALL_DIR / REA_GHIDRA_STARTUP_TIMEOUT_MS
#      ke ~/.bashrc dan ~/nexus-bridge/nexus-bridge.env, lalu jalankan diagnosa.
#
# Variabel opsional:
#   RAW_BASE=<url folder rea-bridge mentah>   NEXUS_BRIDGE_DIR=~/nexus-bridge   TOOLS_DIR=/opt/tools
#   GHIDRA_URL=<zip rilis>   SKIP_GHIDRA=1   SKIP_NATIVES=1   SKIP_JADX=1   SKIP_REA=1   NEXUS_AUTOSTART=0
#   NEXUS_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64   (paksa JAVA_HOME tertentu)
set -euo pipefail

RAW_BASE="${RAW_BASE:-https://raw.githubusercontent.com/fadil111example-netizen/enhance-coding-agent-capabilities/main/rea-bridge}"
DEST="${NEXUS_BRIDGE_DIR:-$HOME/nexus-bridge}"
TOOLS_DIR="${TOOLS_DIR:-/opt/tools}"
GHIDRA_URL="${GHIDRA_URL:-https://github.com/NationalSecurityAgency/ghidra/releases/download/Ghidra_12.2_build/ghidra_12.2_PUBLIC_20261016.zip}"
GHIDRA_DIR="$TOOLS_DIR/ghidra"
JADX_URL="${JADX_URL:-https://github.com/1013503897/jadx-headless-mcp/releases/download/v0.8.0/jadx-headless-mcp-0.8.0-all.jar}"
JADX_SHA256="4b9a01c23845c123c217840182d2b5f2c26a7ca20dec3d08810b310fc80a2372"
JADX_DIR="$TOOLS_DIR/jadx"
JADX_JAR="$JADX_DIR/jadx-headless-mcp-0.8.0-all.jar"
STARTUP_TIMEOUT_MS="${REA_GHIDRA_STARTUP_TIMEOUT_MS:-300000}"

SUDO=""; [ "$(id -u)" -ne 0 ] && command -v sudo >/dev/null 2>&1 && SUDO="sudo"
export DEBIAN_FRONTEND=noninteractive

say()  { printf '\033[1;36m▶ %s\033[0m\n' "$*"; }
ok()   { printf '\033[1;32m✔ %s\033[0m\n' "$*"; }
warn() { printf '\033[1;33m⚠ %s\033[0m\n' "$*"; }
die()  { printf '\033[1;31m✘ %s\033[0m\n' "$*"; exit 1; }

ARCH="$(uname -m)"
case "$ARCH" in
  aarch64|arm64) GH_PLATFORM="linux_arm_64"; ADOPTIUM_ARCH="aarch64"; JVM_SUFFIX="arm64" ;;
  x86_64|amd64)  GH_PLATFORM="linux_x86_64"; ADOPTIUM_ARCH="x64";     JVM_SUFFIX="amd64" ;;
  *) GH_PLATFORM="linux_arm_64"; ADOPTIUM_ARCH="aarch64"; JVM_SUFFIX="arm64"; warn "Arsitektur tidak dikenal: $ARCH" ;;
esac
say "Arsitektur: $ARCH → decompiler native: $GH_PLATFORM"

mkdir -p "$DEST"
$SUDO mkdir -p "$TOOLS_DIR" 2>/dev/null || true
[ -w "$TOOLS_DIR" ] || $SUDO chown "$(id -u):$(id -g)" "$TOOLS_DIR" 2>/dev/null || true
[ -w "$TOOLS_DIR" ] || die "Tidak bisa menulis ke $TOOLS_DIR. Jalankan sebagai root (proot-distro login debian) atau set TOOLS_DIR=\$HOME/tools."

# ----------------------------------------------------------------------------------------------- 1. paket apt
if command -v apt-get >/dev/null 2>&1; then
  say "Memasang dependensi build C++/Java (apt)…"
  $SUDO apt-get update -y || warn "apt-get update gagal (lanjut)."
  $SUDO apt-get install -y curl ca-certificates file git unzip zip wget procps \
      build-essential clang cmake make bison flex pkg-config xz-utils tar gzip \
      || warn "Sebagian paket dasar gagal dipasang; periksa pesan apt di atas."
  if ! $SUDO apt-get install -y openjdk-21-jdk; then
    warn "openjdk-21-jdk gagal via apt (lanjut; JDK untuk Ghidra dipasang terpisah di bawah)."
  fi
else
  warn "apt-get tidak ada — lewati paket sistem. Pastikan gcc/clang, make, bison, flex, unzip, wget, procps, JDK sudah terpasang."
fi
ok "Dependensi sistem selesai."

# ----------------------------------------------------------------------------------------------- 2. Node.js
node_ok() {
  command -v node >/dev/null 2>&1 || return 1
  local v M m p; v="$(node -p 'process.versions.node' 2>/dev/null || echo 0.0.0)"
  IFS=. read -r M m p <<<"$v"
  case "$M" in
    22) [ "$m" -gt 23 ] || { [ "$m" -eq 23 ] && [ "$p" -ge 4 ]; } ;;
    24) [ "$m" -gt 22 ] || { [ "$m" -eq 22 ] && [ "$p" -ge 1 ]; } ;;
    26) [ "$m" -gt 12 ] || { [ "$m" -eq 12 ] && [ "$p" -ge 1 ]; } ;;
    *)  [ "$M" -gt 26 ] ;;
  esac
}
export NVM_DIR="$HOME/.nvm"
[ -s "$NVM_DIR/nvm.sh" ] && . "$NVM_DIR/nvm.sh" >/dev/null 2>&1 || true
say "Memeriksa Node.js (REA butuh 22.23.4+ / 24.22.1+ / 26.12.1+)…"
if ! node_ok; then
  say "Node.js belum memenuhi syarat → memasang Node 22 lewat nvm…"
  [ -s "$NVM_DIR/nvm.sh" ] || curl -fsSL https://raw.githubusercontent.com/nvm-sh/nvm/v0.40.1/install.sh | bash
  # shellcheck disable=SC1091
  . "$NVM_DIR/nvm.sh"
  nvm install 22
  nvm alias default 22
  nvm use 22 >/dev/null
fi
node_ok || die "Node.js $(node -v 2>/dev/null || echo '?') tidak memenuhi syarat REA. Pasang Node 22.23.4+ lalu ulangi."
ok "Node: $(node -v) · npm: $(npm -v)"

# ----------------------------------------------------------------------------------------------- 3. Ghidra
ghidra_prop() { grep -E "^$1=" "$GHIDRA_DIR/Ghidra/application.properties" 2>/dev/null | head -1 | cut -d= -f2- | tr -d '\r '; }

if [ "${SKIP_GHIDRA:-0}" = "1" ]; then
  warn "SKIP_GHIDRA=1 → melewati unduhan Ghidra."
elif [ -f "$GHIDRA_DIR/Ghidra/application.properties" ]; then
  ok "Ghidra sudah ada: $GHIDRA_DIR (versi $(ghidra_prop application.version))"
else
  say "Mengunduh Ghidra (±570 MB) → $GHIDRA_DIR …"
  ZIP="$TOOLS_DIR/ghidra-download.zip"
  wget -c --progress=dot:giga -O "$ZIP" "$GHIDRA_URL" || curl -fL -C - -o "$ZIP" "$GHIDRA_URL" || die "Gagal mengunduh Ghidra dari $GHIDRA_URL"
  [ "$(stat -c %s "$ZIP" 2>/dev/null || echo 0)" -gt 100000000 ] || die "File Ghidra terlalu kecil/rusak: $ZIP (hapus lalu ulangi)."
  say "Mengekstrak Ghidra…"
  TMPX="$TOOLS_DIR/.ghidra-extract"; rm -rf "$TMPX"; mkdir -p "$TMPX"
  unzip -q "$ZIP" -d "$TMPX"
  TOP="$(find "$TMPX" -mindepth 1 -maxdepth 1 -type d | head -1)"
  [ -n "$TOP" ] && [ -f "$TOP/Ghidra/application.properties" ] || die "Struktur arsip Ghidra tidak dikenali."
  rm -rf "$GHIDRA_DIR"; mv "$TOP" "$GHIDRA_DIR"; rm -rf "$TMPX" "$ZIP"
  chmod +x "$GHIDRA_DIR/ghidraRun" "$GHIDRA_DIR/support/"* 2>/dev/null || true
  ok "Ghidra $(ghidra_prop application.version) terpasang di $GHIDRA_DIR"
fi

# ----------------------------------------------------------------------------------------------- 3b. JDK untuk Ghidra
java_major() {
  local out v
  out="$("$1/bin/java" -version 2>&1 | head -1)" || return 1
  v="$(printf '%s' "$out" | sed -E 's/.*"([0-9]+)(\.([0-9]+))?.*/\1 \3/')"
  set -- $v
  if [ "${1:-0}" = "1" ]; then echo "${2:-0}"; else echo "${1:-0}"; fi
}
find_jdk_ge() {
  local min="$1" d m
  for d in "$TOOLS_DIR"/jdk-* "$TOOLS_DIR"/jdk* /usr/lib/jvm/*; do
    [ -x "$d/bin/java" ] && [ -x "$d/bin/javac" ] || continue
    m="$(java_major "$d" 2>/dev/null || echo 0)"
    [ "${m:-0}" -ge "$min" ] && { echo "$d"; return 0; }
  done
  return 1
}

NEED_JAVA="$(ghidra_prop application.java.min || true)"; NEED_JAVA="${NEED_JAVA:-25}"
JH=""
if [ -n "${NEXUS_JAVA_HOME:-}" ]; then
  JH="$NEXUS_JAVA_HOME"; [ -x "$JH/bin/java" ] || die "NEXUS_JAVA_HOME=$JH tidak punya bin/java"
  warn "Memakai NEXUS_JAVA_HOME=$JH (Ghidra butuh JDK $NEED_JAVA+; pastikan versinya cukup)."
else
  say "Mencari JDK >= $NEED_JAVA (syarat Ghidra $(ghidra_prop application.version))…"
  JH="$(find_jdk_ge "$NEED_JAVA" || true)"
  if [ -z "$JH" ] && command -v apt-get >/dev/null 2>&1; then
    say "Mencoba apt: openjdk-$NEED_JAVA-jdk…"
    $SUDO apt-get install -y "openjdk-$NEED_JAVA-jdk" >/dev/null 2>&1 || warn "openjdk-$NEED_JAVA-jdk tidak tersedia di apt."
    JH="$(find_jdk_ge "$NEED_JAVA" || true)"
  fi
  if [ -z "$JH" ]; then
    say "Mengunduh Temurin JDK $NEED_JAVA ($ADOPTIUM_ARCH) dari Adoptium…"
    JDK_TGZ="$TOOLS_DIR/jdk-$NEED_JAVA.tar.gz"
    wget -c -O "$JDK_TGZ" "https://api.adoptium.net/v3/binary/latest/$NEED_JAVA/ga/linux/$ADOPTIUM_ARCH/jdk/hotspot/normal/eclipse" \
      || curl -fL -o "$JDK_TGZ" "https://api.adoptium.net/v3/binary/latest/$NEED_JAVA/ga/linux/$ADOPTIUM_ARCH/jdk/hotspot/normal/eclipse" \
      || warn "Gagal mengunduh Temurin $NEED_JAVA."
    if [ -s "$JDK_TGZ" ]; then
      rm -rf "$TOOLS_DIR/jdk-$NEED_JAVA"; mkdir -p "$TOOLS_DIR/jdk-$NEED_JAVA"
      tar -xzf "$JDK_TGZ" -C "$TOOLS_DIR/jdk-$NEED_JAVA" --strip-components=1 && rm -f "$JDK_TGZ"
      JH="$(find_jdk_ge "$NEED_JAVA" || true)"
    fi
  fi
  if [ -z "$JH" ]; then
    JH="$(find_jdk_ge 21 || echo "/usr/lib/jvm/java-21-openjdk-$JVM_SUFFIX")"
    warn "JDK $NEED_JAVA+ tidak berhasil dipasang. Memakai $JH — Ghidra $(ghidra_prop application.version) akan GAGAL start sampai JDK $NEED_JAVA+ terpasang."
  fi
fi
export JAVA_HOME="$JH"; export PATH="$JAVA_HOME/bin:$PATH"
ok "JAVA_HOME=$JAVA_HOME ($("$JAVA_HOME/bin/java" -version 2>&1 | head -1))"

# ----------------------------------------------------------------------------------------------- 4. native decompiler
decompiler_ok() {
  local f
  for f in "$GHIDRA_DIR/Ghidra/Features/Decompiler/os/$GH_PLATFORM/decompile" \
           "$GHIDRA_DIR/Ghidra/Features/Decompiler/build/os/$GH_PLATFORM/decompile"; do
    [ -x "$f" ] || continue
    case "$GH_PLATFORM" in
      linux_arm_64)  file -b "$f" | grep -qi "aarch64\|ARM aarch64" && return 0 ;;
      linux_x86_64)  file -b "$f" | grep -qi "x86-64" && return 0 ;;
    esac
  done
  return 1
}

if [ "${SKIP_GHIDRA:-0}" = "1" ] || [ ! -d "$GHIDRA_DIR/support" ]; then
  :
elif decompiler_ok; then
  ok "Decompiler native $GH_PLATFORM sudah ada."
elif [ "${SKIP_NATIVES:-0}" = "1" ]; then
  warn "SKIP_NATIVES=1 → decompiler native tidak dibangun."
else
  say "Meng-compile native Ghidra untuk $GH_PLATFORM (gradlew buildNatives) — bisa 5–20 menit di HP…"
  GRADLE_DIR="$GHIDRA_DIR/support/gradle"
  (
    cd "$GRADLE_DIR"
    export GRADLE_OPTS="${GRADLE_OPTS:--Xmx1g -Dfile.encoding=UTF-8}"
    if [ -x ./gradlew ] || [ -f ./gradlew ]; then
      chmod +x ./gradlew
      ./gradlew buildNatives --no-daemon --console=plain -Dorg.gradle.jvmargs=-Xmx1g
    elif command -v gradle >/dev/null 2>&1; then
      gradle buildNatives --no-daemon --console=plain
    else
      echo "support/gradle/gradlew tidak ditemukan dan gradle tidak terpasang." >&2; exit 1
    fi
  ) || warn "buildNatives gagal. Cek pesan di atas (RAM kurang? internet? JDK $NEED_JAVA?). Ulangi: cd $GRADLE_DIR && ./gradlew buildNatives"

  # Hasil build ada di <modul>/build/os/<platform>/. Salin juga ke <modul>/os/<platform>/ supaya jalur standar
  # Ghidra/Features/Decompiler/os/$GH_PLATFORM/decompile ada (REA & Ghidra menerima keduanya).
  while IFS= read -r d; do
    [ -n "$d" ] || continue
    target="${d%/build/os/$GH_PLATFORM}/os/$GH_PLATFORM"
    mkdir -p "$target" && cp -a "$d/." "$target/" 2>/dev/null || true
  done < <(find "$GHIDRA_DIR/Ghidra" -type d -path "*/build/os/$GH_PLATFORM" 2>/dev/null)
  if decompiler_ok; then ok "Decompiler native $GH_PLATFORM siap: $GHIDRA_DIR/Ghidra/Features/Decompiler/os/$GH_PLATFORM/decompile"
  else warn "Decompiler native $GH_PLATFORM belum ada; dekompilasi .so tidak akan jalan."; fi
fi

# ----------------------------------------------------------------------------------------------- 5. REA + JADX
if [ "${SKIP_REA:-0}" != "1" ]; then
  say "Memasang/memperbarui REA (morluto/rea, paket npm rea-agents)…"
  npm install -g rea-agents@latest >/tmp/nexus-rea-install.log 2>&1 \
    && ok "REA terpasang: $(rea --version 2>/dev/null | tail -1 || echo '?')" \
    || { warn "npm install -g rea-agents gagal (lihat /tmp/nexus-rea-install.log). Bridge tetap jalan (tool debian_*); atau pakai REA_CMD='npx -y rea-agents mcp'."; tail -n 5 /tmp/nexus-rea-install.log || true; }
fi

if [ "${SKIP_JADX:-0}" != "1" ]; then
  if [ -f "$JADX_JAR" ] && [ "$(sha256sum "$JADX_JAR" | cut -d' ' -f1)" = "$JADX_SHA256" ]; then
    ok "JADX headless MCP sudah ada."
  else
    say "Mengunduh JADX headless MCP (analisis manifest/DEX APK) …"
    mkdir -p "$JADX_DIR"
    if wget -q -O "$JADX_JAR.part" "$JADX_URL" || curl -fsSL -o "$JADX_JAR.part" "$JADX_URL"; then
      if [ "$(sha256sum "$JADX_JAR.part" | cut -d' ' -f1)" = "$JADX_SHA256" ]; then mv "$JADX_JAR.part" "$JADX_JAR"; ok "JADX terpasang: $JADX_JAR"
      else rm -f "$JADX_JAR.part"; warn "SHA-256 JADX tidak cocok → file dibuang."; fi
    else warn "Gagal mengunduh JADX (analisis DEX APK tidak tersedia; .so tetap bisa)."; fi
  fi
fi

# ----------------------------------------------------------------------------------------------- 6. bridge + env
say "Memasang Nexus Bridge ke $DEST …"
SELF_DIR="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")" 2>/dev/null && pwd || echo "")"
for f in nexus-bridge.mjs nexus-bridge.sh; do
  if [ -n "$SELF_DIR" ] && [ -f "$SELF_DIR/$f" ] && [ "$SELF_DIR" != "$DEST" ]; then
    cp "$SELF_DIR/$f" "$DEST/$f"
  elif [ ! -f "$DEST/$f" ] || [ -z "$SELF_DIR" ] || [ "$SELF_DIR" != "$DEST" ]; then
    curl -fsSL "$RAW_BASE/$f" -o "$DEST/$f"
  fi
done
chmod +x "$DEST/nexus-bridge.sh" "$DEST/nexus-bridge.mjs"

JADX_EXPORT=""; [ -f "$JADX_JAR" ] && JADX_EXPORT="export REA_JADX_MCP_JAR=\"$JADX_JAR\""
cat > "$DEST/nexus-bridge.env" <<EOF
# Dibuat oleh install.sh — dibaca oleh nexus-bridge.sh (dan diteruskan ke REA/Ghidra). Boleh diedit.
export JAVA_HOME="$JAVA_HOME"
export GHIDRA_INSTALL_DIR="$GHIDRA_DIR"
export REA_GHIDRA_STARTUP_TIMEOUT_MS="$STARTUP_TIMEOUT_MS"
$JADX_EXPORT
EOF
ok "Env bridge: $DEST/nexus-bridge.env"

BASHRC="$HOME/.bashrc"; touch "$BASHRC"
# hapus blok lama (idempotent) lalu tulis ulang
sed -i '/# >>> nexus-bridge >>>/,/# <<< nexus-bridge <<</d' "$BASHRC"
sed -i "/alias nexus-bridge=/d" "$BASHRC"
cat >> "$BASHRC" <<EOF
# >>> nexus-bridge >>>
export JAVA_HOME="$JAVA_HOME"
export GHIDRA_INSTALL_DIR="$GHIDRA_DIR"
export REA_GHIDRA_STARTUP_TIMEOUT_MS="$STARTUP_TIMEOUT_MS"
$JADX_EXPORT
export PATH="\$JAVA_HOME/bin:\$PATH"
alias nexus-bridge='$DEST/nexus-bridge.sh'
# <<< nexus-bridge <<<
EOF
ok "Variabel lingkungan ditambahkan ke $BASHRC"

# ----------------------------------------------------------------------------------------------- 7. diagnosa
if [ "${NEXUS_AUTOSTART:-1}" = "1" ]; then
  say "Menjalankan bridge & diagnosa…"
  if "$DEST/nexus-bridge.sh" restart >/dev/null 2>&1; then "$DEST/nexus-bridge.sh" doctor || true
  else warn "Bridge belum bisa start otomatis. Coba: $DEST/nexus-bridge.sh start"; fi
fi

say "Selesai ✅"
cat <<EOF

Jalankan:   $DEST/nexus-bridge.sh start
Diagnosa:   $DEST/nexus-bridge.sh doctor        (Bridge · Node · REA · Java · Ghidra · decompiler native)
Status:     $DEST/nexus-bridge.sh status
Log:        $DEST/nexus-bridge.sh logs
Hentikan:   $DEST/nexus-bridge.sh stop

JAVA_HOME=$JAVA_HOME
GHIDRA_INSTALL_DIR=$GHIDRA_DIR
REA_GHIDRA_STARTUP_TIMEOUT_MS=$STARTUP_TIMEOUT_MS

Di aplikasi Nexus Agent → tab MCP → REA → endpoint: http://127.0.0.1:8000/mcp → "Install & siapkan REA".
Di Termux (di luar Debian) jalankan 'termux-wake-lock' agar Android tidak mematikan bridge.
EOF
