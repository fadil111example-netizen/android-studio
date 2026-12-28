#!/bin/bash
# CLOZED CODE: Craft Anything one-click setup and update (prebuilt Linux release, no compiling).
# Source: https://github.com/storytold/craft-anything  (MIT OR Apache-2.0)
# Placeholder replaced by the app: @@MODE@@  install | update
# Progress protocol: "##STEP i/N title", "##WARN text", "##FAIL text", "##DONE".

D=/root/.acs-craft
LOG=$D/craft_setup.log
mkdir -p "$D"
rm -f "$D/craft_ready"

MODE=install
N=5
OPT=/opt
CUR=0; DONE=0

step() { CUR=$1; echo "##PROGRESS $((CUR*18))|$2"; }
warn() { echo "PERINGATAN: $*"; }
fail() { echo "GAGAL: $*"; exit 1; }
trap 'rc=$?; if [ "$DONE" != 1 ]; then echo "GAGAL: berhenti di langkah $CUR (kode $rc). Tekan install lagi: unduhan yang selesai dilanjutkan."; fi' EXIT

export DEBIAN_FRONTEND=noninteractive
export HOME=/root
export PATH=/usr/local/bin:/opt/node/bin:$PATH

case "$(uname -m)" in
  aarch64|arm64) AARCH=aarch64 ;;
  x86_64|amd64)  AARCH=x86_64 ;;
  *) fail "Unsupported CPU architecture: $(uname -m)" ;;
esac

dl() {
  local url=$1 out=$2
  if command -v aria2c >/dev/null 2>&1; then
    aria2c --async-dns=false -x16 -s16 -k2M -c --max-tries=5 --retry-wait=3 --console-log-level=warn --summary-interval=0 \
      --file-allocation=none -d "$(dirname "$out")" -o "$(basename "$out")" "$url" && return 0
    echo "aria2 failed, falling back to curl"
  fi
  curl -fL -sS --retry 5 --retry-delay 3 -C - -o "$out" "$url"
}

# ---------------------------------------------------------------- 1
step 1 "Updating package lists"
apt-get update || fail "apt-get update failed. Check your internet connection and retry."

# ---------------------------------------------------------------- 2
step 2 "Installing base packages and runtime libraries"
apt-get install -y --no-install-recommends ca-certificates curl jq xz-utils tar gzip procps unzip python3 aria2 file \
  || fail "Could not install the base packages with apt."
# Runtime libraries the release binary may link against (best effort; missing ones are reported after extraction).
for P in libxkbcommon0 libx11-6 libgl1 libwayland-client0 libxrandr2 libxi6 libfontconfig1 libfreetype6; do
  apt-get install -y --no-install-recommends "$P" >/dev/null 2>&1 || true
done

# ---------------------------------------------------------------- 3
step 3 "Downloading the newest Craft Anything release ($AARCH)"
JSON=$(curl -fsSL --retry 3 https://api.github.com/repos/storytold/craft-anything/releases/latest) \
  || fail "Could not query GitHub for the newest release (offline or rate limited). Try again in a few minutes."
OUT=$(printf '%s' "$JSON" | python3 -c '
import json, sys, re
arch = sys.argv[1]
r = json.load(sys.stdin)
tar = sums = ""
digest = ""
for a in r.get("assets", []):
    n = a.get("name", "")
    if not tar and re.search(r"linux-" + arch + r"\.tar\.gz$", n):
        tar = a["browser_download_url"]
        digest = a.get("digest") or ""
    if n == "SHA256SUMS.txt":
        sums = a["browser_download_url"]
print(r.get("tag_name", ""))
print(tar)
print(digest)
print(sums)
' "$AARCH")
TAG=$(printf '%s\n' "$OUT" | sed -n 1p)
URL=$(printf '%s\n' "$OUT" | sed -n 2p)
DIGEST=$(printf '%s\n' "$OUT" | sed -n 3p)
SUMS=$(printf '%s\n' "$OUT" | sed -n 4p)
[ -n "$TAG" ] && [ -n "$URL" ] || fail "The newest release has no linux-$AARCH tar.gz archive."
echo "release $TAG: $(basename "$URL")"
DIR="$OPT/craft-anything-$TAG"

if [ -d "$DIR" ] && [ -n "$(find "$DIR" -type f -perm -u+x -name 'craft-anything*' 2>/dev/null | head -n1)" ]; then
  echo "$TAG is already downloaded, no download needed"
else
  rm -f /tmp/craft.tar.gz
  dl "$URL" /tmp/craft.tar.gz || fail "Download failed. Check your internet and retry."
  WANT=""
  case "$DIGEST" in sha256:*) WANT=${DIGEST#sha256:} ;; esac
  if [ -z "$WANT" ] && [ -n "$SUMS" ]; then
    WANT=$(curl -fsSL --retry 3 "$SUMS" 2>/dev/null | grep " $(basename "$URL")\$" | awk '{print $1}' | head -n1)
  fi
  if [ -n "$WANT" ]; then
    echo "$WANT  /tmp/craft.tar.gz" | sha256sum -c - || { rm -f /tmp/craft.tar.gz; fail "SHA-256 of the download did not match. Retry."; }
  else
    warn "No checksum was published for this download, so it was not verified."
  fi
  rm -rf "$DIR"; mkdir -p "$DIR"
  tar -xzf /tmp/craft.tar.gz -C "$DIR" || { rm -f /tmp/craft.tar.gz; fail "Could not unpack the release archive."; }
  rm -f /tmp/craft.tar.gz
fi
ln -sfn "$DIR" "$OPT/craft-anything"
for d in "$OPT"/craft-anything-*; do
  [ -d "$d" ] && [ "$(readlink -f "$d")" != "$(readlink -f "$OPT/craft-anything")" ] && rm -rf "$d"
done

# ---------------------------------------------------------------- 4
step 4 "Creating the craft-anything-cli command"
BIN=$(find "$DIR" -type f -name craft-anything-cli -perm -u+x 2>/dev/null | head -n1)
KIND=cli
if [ -z "$BIN" ]; then
  BIN=$(find "$DIR" -type f -name craft-anything -perm -u+x 2>/dev/null | head -n1)
  KIND=app
fi
if [ -z "$BIN" ]; then
  # tar.gz may have lost the executable bit: pick the biggest ELF file named craft-anything*.
  BIN=$(find "$DIR" -type f -name 'craft-anything*' 2>/dev/null | while read -r f; do file "$f" | grep -q ELF && echo "$f"; done | head -n1)
  [ -n "$BIN" ] && { chmod +x "$BIN"; KIND=$(basename "$BIN" | grep -q cli && echo cli || echo app); }
fi
[ -n "$BIN" ] || fail "The release archive has no runnable Craft Anything program for this CPU."
chmod +x "$BIN"
MISSING=$(ldd "$BIN" 2>/dev/null | grep "not found" | awk '{print $1}' | tr '\n' ' ')
[ -n "$MISSING" ] && warn "Missing system libraries for the program: $MISSING"

{
  echo '#!/bin/bash'
  echo 'export PATH=/usr/local/bin:/opt/node/bin:$PATH'
  echo '# Pakai mesin yang dipasang REA (JAVA_HOME, GHIDRA_INSTALL_DIR) agar mode Deep bisa memakai Ghidra.'
  echo '[ -f /root/nexus-bridge/nexus-bridge.env ] && { set -a; . /root/nexus-bridge/nexus-bridge.env; set +a; }'
  echo 'unset DISPLAY WAYLAND_DISPLAY'
  if [ "$KIND" = app ]; then echo "exec \"$BIN\" --cli \"\$@\""; else echo "exec \"$BIN\" \"\$@\""; fi
} > /usr/local/bin/craft-anything-cli
chmod +x /usr/local/bin/craft-anything-cli

# ---------------------------------------------------------------- 5
step 5 "Verifying Craft Anything"
VER=$(timeout 120 craft-anything-cli --version 2>&1 | head -n1)
[ -n "$VER" ] || fail "craft-anything-cli does not start. See the setup log."
echo "version: $VER"
case "$VER" in
  *"error while loading shared libraries"*|*"not found"*|*"cannot execute"*|*"Exec format"*)
    fail "craft-anything-cli cannot run here: $VER" ;;
esac
timeout 300 craft-anything-cli doctor > "$D/craft_doctor.txt" 2>&1 || true
{
  echo "craft-anything: $VER"
  echo "release: $TAG"
  echo "command: $KIND"
  if grep -q GHIDRA_INSTALL_DIR /root/nexus-bridge/nexus-bridge.env 2>/dev/null; then echo "ghidra: shared from REA install"; else echo "ghidra: not installed (install REA with the native engine to enable it)"; fi
} > "$D/craft_ready"
DONE=1
echo "##PROGRESS 100|Selesai"
