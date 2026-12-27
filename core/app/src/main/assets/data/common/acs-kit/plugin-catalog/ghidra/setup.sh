#!/bin/bash
# Pasang Ghidra rilis terbaru + JDK dari Ubuntu. Dekompiler native untuk arm64 dibangun dari sumber bila perlu.
set -e
T="$HOME/.acs/tools"; mkdir -p "$T"; cd "$T"
acs-runtime apt "$(acs-distro run -- sh -c "apt-get update -qq; apt-cache search --names-only '^openjdk-[0-9]+-jdk-headless\$' | awk '{print \$1}' | sort -t- -k2 -n | tail -1")" unzip curl build-essential bison flex
U=$(curl -fsSL https://api.github.com/repos/NationalSecurityAgency/ghidra/releases/latest | grep -o '"browser_download_url": *"[^"]*"' | cut -d'"' -f4 | grep -E 'ghidra_.*\.zip$' | head -1)
[ -n "$U" ] || { echo "tidak bisa menemukan rilis Ghidra"; exit 1; }
curl -fL -o ghidra.zip "$U"; rm -rf ghidra; unzip -q ghidra.zip -d ghidra_x; mv ghidra_x/ghidra_* ghidra; rm -rf ghidra_x ghidra.zip
D=ghidra/Ghidra/Features/Decompiler
if [ ! -x "$D/os/linux_arm_64/decompile" ] && [ ! -x "$D/os/linux_x86_64/decompile" -o "$(uname -m)" = aarch64 ]; then
  echo "membangun dekompiler native (arm64)…"
  acs-distro run -- sh -c "cd $T/$D/src/decompile/cpp && make -j4 ghidra_opt && mkdir -p $T/$D/os/linux_arm_64 && cp ghidra_opt $T/$D/os/linux_arm_64/decompile" || echo "PERINGATAN: dekompiler gagal dibangun; ghidra_functions tetap bekerja."
fi
echo "Ghidra siap di $T/ghidra"
