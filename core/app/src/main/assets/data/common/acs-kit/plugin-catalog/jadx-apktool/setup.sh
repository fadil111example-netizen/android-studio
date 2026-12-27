#!/bin/bash
# Memasang jadx & apktool versi rilis terbaru ke ~/.acs/tools (berjalan di JDK aplikasi/Ubuntu).
set -e
T="$HOME/.acs/tools"; mkdir -p "$T"; cd "$T"
latest() { curl -fsSL "https://api.github.com/repos/$1/releases/latest" | grep -o '"browser_download_url": *"[^"]*"' | cut -d'"' -f4 | grep -E "$2" | head -1; }
U=$(latest skylot/jadx 'jadx-[0-9.]+\.zip$'); [ -n "$U" ] && { curl -fL -o jadx.zip "$U"; rm -rf jadx; unzip -qo jadx.zip -d jadx; rm jadx.zip; echo "jadx ok"; }
U=$(latest iBotPeaches/Apktool 'apktool_[0-9.]+\.jar$'); [ -n "$U" ] && { curl -fL -o apktool.jar "$U"; echo "apktool ok"; }
command -v java >/dev/null || acs-runtime install java
