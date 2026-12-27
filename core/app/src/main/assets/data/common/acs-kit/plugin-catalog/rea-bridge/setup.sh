#!/bin/bash
# Pasang REA di dalam aplikasi. Baris "##PROGRESS <persen>|<pesan>" dibaca UI sebagai progres.
set -e
P() { echo "##PROGRESS $1|$2"; }
HERE="$(cd "$(dirname "$0")" && pwd)"
D="$HOME/.acs/rea-bridge"
P 5 "Memeriksa Node.js"
if ! command -v node >/dev/null 2>&1 || ! command -v npm >/dev/null 2>&1; then
  P 10 "Memasang Node.js (acs-runtime)"
  acs-runtime install node
fi
command -v npm >/dev/null 2>&1 || { echo "Node.js/npm gagal dipasang"; exit 1; }
P 35 "Memasang REA (rea-agents) — bisa beberapa menit"
npm install -g rea-agents@latest
command -v rea >/dev/null 2>&1 || { echo "perintah 'rea' tidak ditemukan setelah npm install"; exit 1; }
P 75 "Menyalin Nexus Bridge ke $D"
mkdir -p "$D"; cp -f "$HERE"/bridge/* "$D"/; chmod +x "$D"/*.sh 2>/dev/null || true
P 90 "Menandai terpasang"
touch "$HERE/.installed"; rm -f "$HERE/.disabled"
P 100 "Selesai: REA siap. Ghidra opsional: acs-plugin install ghidra"
