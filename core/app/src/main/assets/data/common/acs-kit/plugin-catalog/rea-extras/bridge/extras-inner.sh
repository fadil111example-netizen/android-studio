#!/bin/bash
# Alat tambahan REA (rizin, gdb, binutils, apktool, adb, wabt, tshark, binwalk, pwntools, ...). Dijalankan DI DALAM Ubuntu proot.
# Diadaptasi dari skrip setup REA temanmu (bagian "extra tools").
D=/root/.acs-extras; mkdir -p "$D"
export DEBIAN_FRONTEND=noninteractive HOME=/root PATH=/usr/local/bin:$PATH
ARCH=$(uname -m); WANT_EXTRAS=1
step() { echo "##PROGRESS 25|$2"; }
warn() { echo "PERINGATAN: $*"; }
fail() { echo "GAGAL: $*"; exit 1; }
apt-get update || fail "apt-get update gagal"
apt-get install -y --no-install-recommends ca-certificates curl xz-utils procps jq git unzip zip python3 make g++ aria2 meson ninja-build pkg-config >/dev/null 2>&1 || warn "sebagian paket dasar gagal dipasang"
# Fast downloads: 16 parallel connections with resume (aria2), plain curl as fallback.
dl() {
  local url=$1 out=$2
  if command -v aria2c >/dev/null 2>&1; then
    aria2c --async-dns=false -x16 -s16 -k2M -c --max-tries=5 --retry-wait=3 --console-log-level=warn --summary-interval=0 \
      --file-allocation=none -d "$(dirname "$out")" -o "$(basename "$out")" "$url" && return 0
    echo "aria2 failed, falling back to curl"
  fi
  curl -fL -sS --retry 5 --retry-delay 3 -C - -o "$out" "$url"
}


EXTRAS_OK=""
step 8 "Extra tools REA can drive (rizin, gdb, objdump, wabt, tshark, sigrok, binwalk, apktool, adb, pwntools, mitmproxy)"
if [ "$WANT_EXTRAS" = 1 ]; then
  echo "wireshark-common wireshark-common/install-setuid boolean false" | debconf-set-selections 2>/dev/null || true
  for P in binutils rizin gdb wabt tshark sigrok-cli binwalk apktool android-tools-adb python3-pip python3-venv; do
    if apt-get install -y --no-install-recommends "$P" >/dev/null 2>&1; then EXTRAS_OK="$EXTRAS_OK $P"
    else warn "apt package $P is not available on this system (skipped)."; fi
  done
  # Build helpers some Python packages need to compile.
  apt-get install -y --no-install-recommends python3-dev libffi-dev libssl-dev pkg-config >/dev/null 2>&1 || true
  for PY in pwntools mitmproxy unblob; do
    if pip3 show "$PY" >/dev/null 2>&1; then EXTRAS_OK="$EXTRAS_OK $PY"
    elif pip3 install --break-system-packages --ignore-installed -q "$PY" >"$D/pip_$PY.log" 2>&1; then EXTRAS_OK="$EXTRAS_OK $PY"
    else warn "pip package $PY failed: $(grep -iE 'error|no matching|failed' "$D/pip_$PY.log" | tail -n1 | cut -c1-160)"; fi
  done
  # rizin is not in Ubuntu's apt for this release: use the project's static build, else build its release source.
  if ! command -v rizin >/dev/null 2>&1; then
    case "$ARCH" in aarch64|arm64) RZ_PAT='static.*aarch64|aarch64.*static' ;; *) RZ_PAT='static.*x86_64|x86_64.*static' ;; esac
    RZ_INFO=$(curl -fsSL --retry 3 https://api.github.com/repos/rizinorg/rizin/releases/latest 2>/dev/null | python3 -c '
import json, sys, re
pat = sys.argv[1]
try:
    r = json.load(sys.stdin)
    static = src = ""
    for a in r.get("assets", []):
        n = a.get("name", "")
        if not static and re.search(pat, n) and n.endswith((".tar.xz", ".tar.gz")):
            static = a["browser_download_url"]
        if not src and re.match(r"rizin-src-.*\.tar\.xz$", n):
            src = a["browser_download_url"]
    print(r.get("tag_name", ""))
    print(static)
    print(src)
except Exception:
    pass
' "$RZ_PAT")
    RZ_TAG=$(printf '%s\n' "$RZ_INFO" | sed -n 1p)
    RZ_STATIC=$(printf '%s\n' "$RZ_INFO" | sed -n 2p)
    RZ_SRC=$(printf '%s\n' "$RZ_INFO" | sed -n 3p)
    if [ -n "$RZ_STATIC" ] && dl "$RZ_STATIC" /tmp/rizin.tar && mkdir -p /opt/rizin && tar -xf /tmp/rizin.tar -C /opt/rizin; then
      RZ_BIN=$(find /opt/rizin -type f -name rizin -perm -u+x 2>/dev/null | head -n1)
      [ -n "$RZ_BIN" ] && ln -sfn "$RZ_BIN" /usr/local/bin/rizin
      rm -f /tmp/rizin.tar
    fi
    if ! command -v rizin >/dev/null 2>&1 && [ -n "$RZ_SRC" ] && [ ! -f "$D/rizin_failed_$RZ_TAG" ]; then
      echo "Building rizin $RZ_TAG from source (10-30 minutes, runs once per version)"
      RZLOG="$D/rizin_build.log"
      if apt-get install -y --no-install-recommends meson ninja-build cmake >/dev/null 2>&1 \
         && dl "$RZ_SRC" /tmp/rizin-src.tar.xz \
         && rm -rf /tmp/rizin-src && mkdir -p /tmp/rizin-src && tar -xf /tmp/rizin-src.tar.xz -C /tmp/rizin-src --strip-components=1 \
         && ( cd /tmp/rizin-src && meson setup build --prefix=/opt/rizin -Dbuildtype=release >"$RZLOG" 2>&1 \
              && timeout 3600 ninja -C build -j2 >>"$RZLOG" 2>&1 && ninja -C build install >>"$RZLOG" 2>&1 ) \
         && [ -x /opt/rizin/bin/rizin ]; then
        ln -sfn /opt/rizin/bin/rizin /usr/local/bin/rizin
        for B in rz-bin rz-asm rz-hash rz-diff rz-find; do [ -x "/opt/rizin/bin/$B" ] && ln -sfn "/opt/rizin/bin/$B" "/usr/local/bin/$B"; done
      else
        touch "$D/rizin_failed_$RZ_TAG"
        warn "rizin source build failed: $(grep -iE 'error|not found|failed' "$RZLOG" 2>/dev/null | tail -n1 | cut -c1-160). Everything else works without rizin."
      fi
      rm -rf /tmp/rizin-src /tmp/rizin-src.tar.xz
    fi
    if command -v rizin >/dev/null 2>&1; then EXTRAS_OK="$EXTRAS_OK rizin"
    else warn "rizin is not installed (no apt package, no static build)."; fi
  fi
else
  echo "skipped"
fi
echo "##PROGRESS 100|Selesai. Terpasang:$EXTRAS_OK"
