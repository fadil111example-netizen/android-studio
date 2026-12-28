#!/bin/bash
echo "##PROGRESS 10|Menghentikan bridge"; pkill -f nexus-bridge.mjs 2>/dev/null || true
echo "##PROGRESS 30|Menghapus REA, Ghidra, JADX dari Ubuntu"
if [ -f "$HOME/.acs/distro/.installed" ]; then
  acs-distro run -- bash -c 'rm -rf /root/nexus-bridge /opt/tools/ghidra /opt/tools/jadx; npm rm -g rea-agents >/dev/null 2>&1; sed -i "/# >>> nexus-bridge >>>/,/# <<< nexus-bridge <<</d" /root/.bashrc' || true
fi
rm -rf "$HOME/.acs/rea-bridge-src" "$HOME/.acs/rea-bridge" "$HOME/.acs/rea-install.log" "$HOME/.acs/rea-bridge.log"
echo "##PROGRESS 100|Selesai"
