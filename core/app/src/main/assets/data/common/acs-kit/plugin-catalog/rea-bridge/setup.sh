#!/bin/bash
# Pasang REA + Ghidra + JADX + Nexus Bridge di Ubuntu proot milik aplikasi (sama seperti Debian proot di Termux).
set -uo pipefail
P() { echo "##PROGRESS $1|$2"; }
HERE="$(cd "$(dirname "$0")" && pwd)"
ACSD="$HOME/.acs"; SRC="$ACSD/rea-bridge-src"; LOG="$ACSD/rea-install.log"
P 3 "Memeriksa Ubuntu (proot)"
if [ ! -f "$ACSD/distro/.installed" ]; then
  P 5 "Memasang Ubuntu proot (sekali saja)"
  acs-distro install || { echo "Gagal memasang Ubuntu proot (cek koneksi internet)"; exit 1; }
fi
P 12 "Menyalin Nexus Bridge"
rm -rf "$SRC"; mkdir -p "$SRC"; cp -f "$HERE"/bridge/* "$SRC"/ || exit 1
chmod +x "$SRC"/*.sh
P 15 "Di Ubuntu: apt, Node, Java 25, Ghidra, REA, JADX (20-40 menit; colok charger, jangan tutup aplikasi)"
acs-distro run -- env NEXUS_AUTOSTART=0 bash "$SRC/install.sh" 2>&1 | tee "$LOG" | sed -u 's/\x1b\[[0-9;]*m//g' \
  | awk 'BEGIN{n=0} /^▶/{n++; p=15+n*6; if(p>94)p=94; sub(/^▶ /,""); print "##PROGRESS " p "|" $0; fflush(); next} {print; fflush()}'
rc=${PIPESTATUS[0]}
if [ "$rc" -ne 0 ]; then echo "Pemasangan gagal (kode $rc). Log lengkap: $LOG"; exit 1; fi
acs-distro run -- test -f /root/nexus-bridge/nexus-bridge.mjs || { echo "nexus-bridge.mjs tidak ditemukan di Ubuntu"; exit 1; }
P 97 "Menandai terpasang"
touch "$HERE/.installed"; rm -f "$HERE/.disabled"
P 100 "Selesai. Bridge menyala otomatis saat agen memakai REA."
