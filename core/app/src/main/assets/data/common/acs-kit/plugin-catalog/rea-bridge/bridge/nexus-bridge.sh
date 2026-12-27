#!/usr/bin/env bash
# Kontrol Nexus Bridge: start | stop | restart | status | doctor | logs | env | foreground
# Variabel (opsional): PORT=8000 HOST=127.0.0.1 BRIDGE_TOKEN=... REA_CMD="rea mcp" REA_IDLE_MS=600000
#                      HEARTBEAT_MS=15000 REA_TOOL_MODE=full|compact
# Lingkungan Java/Ghidra dibaca dari $DIR/nexus-bridge.env (ditulis install.sh), lalu default di bawah.
set -u
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PIDFILE="$DIR/bridge.pid"
LOGFILE="$DIR/bridge.log"
ENVFILE="$DIR/nexus-bridge.env"

# --- lingkungan Java / Ghidra / REA (diteruskan bridge ke proses `rea mcp`) ---------------------------------
# nexus-bridge.env (dibuat install.sh) bisa menimpa nilai di bawah. ~/.bashrc TIDAK terbaca saat dijalankan
# lewat nohup/non-interaktif, karena itu variabelnya diekspor langsung di sini.
if [ -f "$ENVFILE" ]; then set -a; . "$ENVFILE"; set +a; fi

detect_java_home() {
  local d
  for d in /opt/tools/jdk-25* /opt/tools/jdk25* /opt/tools/temurin-25* /usr/lib/jvm/java-25-openjdk-* \
           /usr/lib/jvm/temurin-25* /usr/lib/jvm/java-21-openjdk-arm64 /usr/lib/jvm/java-21-openjdk-*; do
    [ -x "$d/bin/java" ] && { echo "$d"; return 0; }
  done
  return 1
}
if [ -z "${JAVA_HOME:-}" ] || [ ! -x "${JAVA_HOME}/bin/java" ]; then
  JAVA_HOME="$(detect_java_home || echo /usr/lib/jvm/java-21-openjdk-arm64)"
fi
export JAVA_HOME
export GHIDRA_INSTALL_DIR="${GHIDRA_INSTALL_DIR:-/opt/tools/ghidra}"
export REA_GHIDRA_STARTUP_TIMEOUT_MS="${REA_GHIDRA_STARTUP_TIMEOUT_MS:-300000}"
[ -f /opt/tools/jadx/jadx-headless-mcp-0.8.0-all.jar ] && export REA_JADX_MCP_JAR="${REA_JADX_MCP_JAR:-/opt/tools/jadx/jadx-headless-mcp-0.8.0-all.jar}"
export PATH="$JAVA_HOME/bin:$PATH"

PORT="${PORT:-8000}"
HOST="${HOST:-127.0.0.1}"
export PORT HOST

# Muat nvm bila ada (Node dipasang lewat nvm)
if ! command -v node >/dev/null 2>&1 && [ -s "$HOME/.nvm/nvm.sh" ]; then . "$HOME/.nvm/nvm.sh"; fi
# Node dari nvm harus ikut diteruskan ke REA: pakai node default nvm bila ada
if [ -s "$HOME/.nvm/nvm.sh" ] && ! command -v rea >/dev/null 2>&1; then . "$HOME/.nvm/nvm.sh"; fi
command -v node >/dev/null 2>&1 || { echo "Node.js tidak ditemukan. Jalankan install.sh dulu."; exit 1; }

is_running() { [ -f "$PIDFILE" ] && kill -0 "$(cat "$PIDFILE")" 2>/dev/null; }

health() { curl -fsS --max-time 3 "http://127.0.0.1:$PORT/healthz" 2>/dev/null; }


doctor() {
  local out
  if [ -n "${BRIDGE_TOKEN:-}" ]; then
    out="$(curl -fsS --max-time 120 -H "Authorization: Bearer $BRIDGE_TOKEN" "http://127.0.0.1:$PORT/doctor${1:-}" 2>/dev/null)" || { echo "Bridge tidak menjawab /doctor. Jalankan: $0 start"; return 1; }
  else
    out="$(curl -fsS --max-time 120 "http://127.0.0.1:$PORT/doctor${1:-}" 2>/dev/null)" || { echo "Bridge tidak menjawab /doctor. Jalankan: $0 start"; return 1; }
  fi
  printf '%s' "$out" | node -e '
    let s = ""; process.stdin.on("data", d => s += d).on("end", () => {
      const j = JSON.parse(s); const t = { ok: "\x1b[32m[OK]   \x1b[0m", warn: "\x1b[33m[WARN] \x1b[0m", error: "\x1b[31m[ERROR]\x1b[0m" };
      console.log("Nexus Bridge " + j.version + " — " + (j.ok ? "SIAP" : "ADA MASALAH"));
      for (const c of j.checks) console.log(t[c.status] + " " + c.label + (c.detail ? " — " + c.detail.split("\n")[0].slice(0, 160) : ""));
      if (j.fix.length) { console.log("\nPerbaikan:"); j.fix.forEach(f => console.log("  → " + f)); }
    });'
}

case "${1:-status}" in
  start)
    if is_running; then echo "Sudah berjalan (PID $(cat "$PIDFILE"))."; health || true; exit 0; fi
    # Hentikan supergateway lama yang memakai port yang sama (bila ada)
    if command -v pgrep >/dev/null 2>&1; then
      old="$(pgrep -f "supergateway.*--port $PORT" || true)"
      [ -n "$old" ] && { echo "Menghentikan supergateway lama ($old)…"; kill $old 2>/dev/null || true; sleep 1; }
    fi
    # stdin dari /dev/null: wajib agar proses tidak ikut mati saat sesi ditutup
    nohup node "$DIR/nexus-bridge.mjs" >>"$LOGFILE" 2>&1 < /dev/null &
    echo $! > "$PIDFILE"
    for _ in 1 2 3 4 5 6 7 8 9 10; do sleep 0.5; health >/dev/null && break; done
    if health >/dev/null; then echo "✅ Bridge aktif: http://127.0.0.1:$PORT/mcp (PID $(cat "$PIDFILE"))"; health; echo
      echo "JAVA_HOME=$JAVA_HOME"; echo "GHIDRA_INSTALL_DIR=$GHIDRA_INSTALL_DIR"; echo "REA_GHIDRA_STARTUP_TIMEOUT_MS=$REA_GHIDRA_STARTUP_TIMEOUT_MS"
    else echo "❌ Gagal start. Lihat log:"; tail -n 20 "$LOGFILE"; rm -f "$PIDFILE"; exit 1; fi
    echo "Tips HP: jalankan 'termux-wake-lock' di Termux agar tidak dimatikan Android. Diagnosa: $0 doctor"
    ;;
  stop)
    if is_running; then kill "$(cat "$PIDFILE")" 2>/dev/null; sleep 1; kill -9 "$(cat "$PIDFILE")" 2>/dev/null || true; rm -f "$PIDFILE"; echo "Dihentikan."
    else echo "Tidak berjalan."; rm -f "$PIDFILE"; fi
    ;;
  restart) "$0" stop; "$0" start ;;
  status)
    if is_running; then echo "Berjalan (PID $(cat "$PIDFILE"))"; health || echo "(health tidak menjawab)"; echo
    else echo "Tidak berjalan."; fi
    ;;
  doctor)
    if ! is_running; then echo "Bridge belum berjalan; memulai dulu…"; "$0" start || exit 1; fi
    doctor "${2:+?deep=1}"
    ;;
  env)
    echo "JAVA_HOME=$JAVA_HOME"; echo "GHIDRA_INSTALL_DIR=$GHIDRA_INSTALL_DIR"
    echo "REA_GHIDRA_STARTUP_TIMEOUT_MS=$REA_GHIDRA_STARTUP_TIMEOUT_MS"; echo "REA_JADX_MCP_JAR=${REA_JADX_MCP_JAR:-}"
    echo "PATH=$PATH"
    ;;
  logs) tail -n "${2:-60}" -f "$LOGFILE" ;;
  foreground|fg) exec node "$DIR/nexus-bridge.mjs" ;;
  *) echo "Pemakaian: $0 {start|stop|restart|status|doctor [deep]|env|logs|foreground}"; exit 2 ;;
esac
