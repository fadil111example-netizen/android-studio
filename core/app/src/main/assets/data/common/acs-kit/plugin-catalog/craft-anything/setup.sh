#!/bin/bash
set -uo pipefail
P() { echo "##PROGRESS $1|$2"; }
HERE="$(cd "$(dirname "$0")" && pwd)"
ACSD="$HOME/.acs"; SRC="$ACSD/craft-src"
[ -f "$ACSD/distro/.installed" ] || { echo "Pasang REA dulu (Ubuntu proot belum ada)."; exit 1; }
P 3 "Menyiapkan skrip"
rm -rf "$SRC"; mkdir -p "$SRC"; cp -f "$HERE"/bridge/craft-inner.sh "$SRC"/
P 5 "Memasang Craft Anything di Ubuntu (unduhan rilis resmi + verifikasi SHA-256)"
acs-distro run -- bash "$SRC/craft-inner.sh" 2>&1 | sed -u 's/\x1b\[[0-9;]*m//g'
rc=${PIPESTATUS[0]}
[ "$rc" -eq 0 ] || { echo "Gagal (kode $rc)"; exit 1; }
touch "$HERE/.installed"
P 100 "Selesai"
