#!/bin/bash
T="$HOME/.acs/tools"; mode="$1"; in="$2"; out="$3"
JAVA=java; command -v java >/dev/null || JAVA="acs-distro run -- java"
mkdir -p "$out"
case "$mode" in
  jadx)    chmod +x "$T"/jadx/bin/jadx 2>/dev/null; "$T/jadx/bin/jadx" -d "$out" "$in" 2>&1 | tail -n 60 ;;
  apktool) $JAVA -jar "$T/apktool.jar" d -f -o "$out" "$in" 2>&1 | tail -n 60 ;;
esac
echo "keluaran: $out"
