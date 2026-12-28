#!/bin/bash
# Hapus Ubuntu proot beserta semua isinya (REA, Ghidra, JADX, Node/Python runtime, craft, alat tambahan).
BIN="$(dirname "$(command -v acs-distro)")"
echo "##PROGRESS 10|Menghentikan bridge"; pkill -f nexus-bridge.mjs 2>/dev/null || true
echo "##PROGRESS 30|Menghapus Ubuntu proot (bisa beberapa menit)"; acs-distro remove
echo "##PROGRESS 80|Merapikan penanda dan shim"
for p in rea-bridge rea-extras craft-anything; do rm -f "$HOME/.acs/plugins/$p/.installed"; done
find "$BIN" -maxdepth 1 -type l -lname '*/.acs/shims/*' -delete 2>/dev/null
rm -f "$HOME/.acs/shims/"* 2>/dev/null
echo "##PROGRESS 100|Selesai. Ruang dibebaskan. Pasang lagi lewat Install REA atau acs-runtime bila perlu."
