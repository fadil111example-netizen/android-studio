#!/bin/bash
set -uo pipefail
P() { echo "##PROGRESS $1|$2"; }
HERE="$(cd "$(dirname "$0")" && pwd)"
ACSD="$HOME/.acs"; SRC="$ACSD/rea-extras-src"
[ -f "$ACSD/distro/.installed" ] || { echo "Pasang REA dulu (Ubuntu proot belum ada)."; exit 1; }
P 5 "Menyiapkan skrip"
rm -rf "$SRC"; mkdir -p "$SRC"; cp -f "$HERE"/bridge/extras-inner.sh "$SRC"/
P 10 "Memasang alat tambahan di Ubuntu (rizin bisa 10-30 menit; colok charger)"
acs-distro run -- bash "$SRC/extras-inner.sh" 2>&1 | sed -u 's/\x1b\[[0-9;]*m//g'
rc=${PIPESTATUS[0]}
[ "$rc" -eq 0 ] || { echo "Gagal (kode $rc)"; exit 1; }
touch "$HERE/.installed"
P 100 "Selesai"
