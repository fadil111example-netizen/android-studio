#!/bin/bash
G="$HOME/.acs/tools/ghidra"; [ -x "$G/support/analyzeHeadless" ] || { echo "Ghidra belum terpasang: acs-plugin install ghidra"; exit 1; }
mode="$1"; bin="$2"; fn="$3"; P="$(dirname "$0")/scripts"; W="/tmp/gh_$$"
acs-distro run -- sh -c "mkdir -p $W && $G/support/analyzeHeadless $W proj -import '$bin' -scriptPath '$P' -postScript $( [ "$mode" = functions ] && echo AcsListFunctions.java || echo "AcsDecompile.java '$fn'" ) -deleteProject 2>&1 | grep -E 'FUNC |TOTAL_FUNCTIONS|DECOMPILE|FUNCTION_NOT_FOUND|ERROR|^[a-zA-Z_].*\\{|^ ' | head -n 4000; rm -rf $W"
