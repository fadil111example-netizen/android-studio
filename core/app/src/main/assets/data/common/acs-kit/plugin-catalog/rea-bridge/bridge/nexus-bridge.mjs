#!/usr/bin/env node
/**
 * Nexus Bridge — server MCP (Streamable HTTP) untuk dijalankan DI DALAM Debian proot / Termux / PC / VPS.
 *
 * Tanpa dependensi (hanya modul bawaan Node 18+). Menyediakan:
 *   1. Semua tool REA asli (`rea mcp`, proses stdio) diteruskan apa adanya — dijalankan malas (lazy)
 *      dan dimatikan otomatis saat idle agar HP tidak berat.
 *   2. Tool `debian_*` nyata: exec shell, baca/tulis/edit file, grep, glob, tree, hexdump, strings,
 *      cek penyimpanan (/sdcard) — semuanya benar-benar mengakses filesystem Debian.
 *   3. CORS aktif, health endpoint, token opsional, sesi dengan timeout, shutdown yang rapi.
 *
 *   4. v2.1: heartbeat SSE (ping tiap 15 dtk) selama tool REA/Ghidra berjalan, pembatalan (notifications/cancelled),
 *      lingkungan Java/Ghidra diteruskan ke REA, endpoint /doctor + tool health_check, Tool Mode compact/full.
 *
 * Pakai:  node nexus-bridge.mjs            (default 127.0.0.1:8000, endpoint /mcp)
 * Env:    PORT, HOST, BRIDGE_TOKEN, REA_CMD ("rea mcp"), REA_IDLE_MS, REA_TIMEOUT_MS,
 *         CORS_ORIGIN ("*"), SESSION_TIMEOUT_MS, BRIDGE_ROOT (folder kerja default), MCP_PATH,
 *         HEARTBEAT_MS (15000), REA_TOOL_MODE (full|compact), GHIDRA_INSTALL_DIR, JAVA_HOME,
 *         REA_GHIDRA_STARTUP_TIMEOUT_MS (300000), REA_JADX_MCP_JAR
 * Flag:   --port 8000 --host 127.0.0.1 --token XXX --rea-cmd "rea mcp" --no-rea
 */
import http from 'node:http';
import fs from 'node:fs';
import fsp from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import { spawn, spawnSync } from 'node:child_process';

// ------------------------------------------------------------------ konfigurasi
const argv = process.argv.slice(2);
function flag(name, def) {
  const i = argv.indexOf(`--${name}`);
  if (i >= 0 && i + 1 < argv.length && !argv[i + 1].startsWith('--')) return argv[i + 1];
  return def;
}
const has = (name) => argv.includes(`--${name}`);

const CFG = {
  port: Number(flag('port', process.env.PORT || 8000)),
  host: flag('host', process.env.HOST || '127.0.0.1'),
  token: flag('token', process.env.BRIDGE_TOKEN || ''),
  mcpPath: process.env.MCP_PATH || '/mcp',
  reaCmd: flag('rea-cmd', process.env.REA_CMD || 'rea mcp'),
  reaEnabled: !has('no-rea') && process.env.NO_REA !== '1',
  reaIdleMs: Number(process.env.REA_IDLE_MS ?? 10 * 60_000),
  reaTimeoutMs: Number(process.env.REA_TIMEOUT_MS ?? 30 * 60_000),
  heartbeatMs: Math.max(Number(process.env.HEARTBEAT_MS ?? 15_000) || 15_000, 1_000),
  toolMode: String(flag('tool-mode', process.env.REA_TOOL_MODE || 'full')).toLowerCase() === 'compact' ? 'compact' : 'full',
  cors: process.env.CORS_ORIGIN ?? '*',
  sessionTimeoutMs: Number(process.env.SESSION_TIMEOUT_MS ?? 30 * 60_000),
  root: process.env.BRIDGE_ROOT || process.cwd(),
  maxBody: 8 * 1024 * 1024,
  maxOut: 200_000,
};
const VERSION = '2.1.0';
const PROTOCOL = '2025-03-26';
const START = Date.now();

const log = (...a) => console.error(`[nexus-bridge ${new Date().toISOString().slice(11, 19)}]`, ...a);

// ------------------------------------------------------------------ util path
const SD_ALIASES = ['/sdcard', '/storage/emulated/0', '/storage/self/primary', '/mnt/sdcard', '/storage/emulated/legacy'];

/** Cari alias penyimpanan yang benar-benar ada di Debian ini. */
function sdRoot() {
  for (const p of SD_ALIASES) {
    try { fs.readdirSync(p); return p; } catch { /* coba berikutnya */ }
  }
  return null;
}

/** Samakan alias /sdcard ↔ /storage/emulated/0 dengan yang tersedia, ekspansi ~, dan resolusi relatif. */
function resolvePath(p, base) {
  let s = String(p ?? '').trim().replace(/^["'`]|["'`]$/g, '');
  if (s.startsWith('file://')) s = decodeURIComponent(s.slice(7));
  if (s === '~' || s.startsWith('~/')) s = path.join(os.homedir(), s.slice(1));
  if (!s) s = base || CFG.root;
  if (!path.isAbsolute(s)) s = path.resolve(base || CFG.root, s);
  s = path.normalize(s);
  for (const a of SD_ALIASES) {
    if (s === a || s.startsWith(a + '/')) {
      if (!exists(a)) {
        const alt = sdRoot();
        if (alt) s = alt + s.slice(a.length);
      }
      break;
    }
  }
  return s;
}
function exists(p) { try { fs.accessSync(p); return true; } catch { return false; } }

/** Jelaskan penyebab path tidak bisa diakses, dengan saran yang bisa langsung dijalankan. */
function explain(p) {
  const hints = [];
  const isSd = SD_ALIASES.some((a) => p === a || p.startsWith(a + '/'));
  if (!exists(p)) {
    hints.push(`Path tidak ada: ${p}`);
    let anc = path.dirname(p);
    while (anc && anc !== '/' && !exists(anc)) anc = path.dirname(anc);
    try {
      const names = fs.readdirSync(anc).slice(0, 40);
      hints.push(`Folder terdekat yang ada: ${anc} → ${names.join(', ') || '(kosong)'}`);
    } catch { /* abaikan */ }
    if (isSd && !sdRoot()) {
      hints.push(
        'Penyimpanan HP TIDAK ter-mount di Debian ini. Perbaiki: (1) di Termux jalankan `termux-setup-storage` dan izinkan; ' +
        '(2) login Debian dengan bind penyimpanan: `proot-distro login debian --bind /sdcard:/sdcard` ' +
        '(atau `--bind /storage/emulated/0:/sdcard`); (3) restart bridge ini.',
      );
    }
  } else {
    try { fs.accessSync(p, fs.constants.R_OK); } catch { hints.push(`Tidak punya izin baca: ${p}`); }
  }
  return hints.join('\n');
}

const text = (t) => ({ content: [{ type: 'text', text: String(t) }] });
const fail = (t) => ({ content: [{ type: 'text', text: String(t) }], isError: true });

function cap(s, max = CFG.maxOut) {
  s = String(s);
  return s.length > max ? s.slice(0, max) + `\n… [dipotong ${s.length - max} karakter]` : s;
}

const SKIP_DIRS = new Set(['.git', 'node_modules', '__pycache__', '.venv', 'venv', '.gradle', '.idea', '.next', 'dist', 'build', 'target']);

async function* walk(base, { maxDepth = 25, skip = SKIP_DIRS } = {}) {
  const stack = [[base, 0]];
  while (stack.length) {
    const [dir, depth] = stack.pop();
    let ents;
    try { ents = await fsp.readdir(dir, { withFileTypes: true }); } catch { continue; }
    ents.sort((a, b) => a.name.localeCompare(b.name));
    for (const e of ents) {
      const full = path.join(dir, e.name);
      if (e.isDirectory()) {
        if (skip.has(e.name)) continue;
        yield { full, dir: true };
        if (depth < maxDepth) stack.push([full, depth + 1]);
      } else {
        yield { full, dir: false };
      }
    }
  }
}

function globToRegex(pattern) {
  let re = '^';
  const p = pattern.replace(/\\/g, '/');
  for (let i = 0; i < p.length; i++) {
    const c = p[i];
    if (c === '*') {
      if (p[i + 1] === '*') { re += '.*'; i++; if (p[i + 1] === '/') i++; } else re += '[^/]*';
    } else if (c === '?') re += '[^/]';
    else if ('.+()|^$@%[]{}\\'.includes(c)) re += '\\' + c;
    else re += c;
  }
  return new RegExp(re + '$');
}

function looksBinary(buf) {
  const n = Math.min(buf.length, 4096);
  for (let i = 0; i < n; i++) if (buf[i] === 0) return true;
  return false;
}

// ------------------------------------------------------------------ lingkungan Java / Ghidra / REA
const HOST_ARCH = os.arch();
const GHIDRA_PLATFORM = HOST_ARCH === 'arm64' ? 'linux_arm_64' : 'linux_x86_64';
const ELF_MACHINE = HOST_ARCH === 'arm64' ? 0xb7 : 0x3e; // EM_AARCH64 / EM_X86_64
const JADX_JAR_NAME = 'jadx-headless-mcp-0.8.0-all.jar';

function readProps(file) {
  const out = {};
  try {
    for (const line of fs.readFileSync(file, 'utf8').split('\n')) {
      const m = line.match(/^\s*([\w.]+)\s*=\s*(.*?)\s*$/);
      if (m) out[m[1]] = m[2];
    }
  } catch { /* tidak ada */ }
  return out;
}

function subdirs(dir) {
  try { return fs.readdirSync(dir, { withFileTypes: true }).filter((e) => e.isDirectory() || e.isSymbolicLink()).map((e) => path.join(dir, e.name)); } catch { return []; }
}

function findGhidraDir(env) {
  const cands = [env.GHIDRA_INSTALL_DIR, '/opt/tools/ghidra', ...subdirs('/opt/tools').filter((d) => /ghidra/i.test(path.basename(d)))].filter(Boolean);
  for (const c of cands) if (exists(path.join(c, 'Ghidra', 'application.properties'))) return c;
  return null;
}

/** Perkiraan versi mayor JDK dari nama folder (tanpa menjalankan java; pengecekan sungguhan ada di /doctor). */
function guessJavaMajor(home) {
  const b = path.basename(home);
  const m = b.match(/(?:java|jdk|openjdk|temurin)[-_]?(\d{1,2})(?!\d)/i) || b.match(/(\d{2})/);
  return m ? Number(m[1]) : 0;
}

function javaHomes(env) {
  const list = [];
  const add = (h) => { if (h && exists(path.join(h, 'bin', 'java')) && !list.includes(h)) list.push(h); };
  add(env.JAVA_HOME);
  for (const d of subdirs('/opt/tools')) if (/jdk|java|temurin/i.test(path.basename(d))) add(d);
  for (const d of subdirs('/usr/lib/jvm')) add(d);
  return list;
}

/** Pilih JAVA_HOME: yang sudah diset bila cukup baru; bila tidak, JDK terbaru yang memenuhi kebutuhan Ghidra. */
function pickJavaHome(env, minMajor) {
  const homes = javaHomes(env);
  if (!homes.length) return env.JAVA_HOME || '';
  if (env.JAVA_HOME && homes[0] === env.JAVA_HOME && guessJavaMajor(env.JAVA_HOME) >= minMajor) return env.JAVA_HOME;
  const ok = homes.filter((h) => guessJavaMajor(h) >= minMajor).sort((a, b) => guessJavaMajor(a) - guessJavaMajor(b));
  if (ok.length) return ok[0]; // paling dekat dengan syarat minimum = paling stabil
  return homes.sort((a, b) => guessJavaMajor(b) - guessJavaMajor(a))[0];
}

/** Bangun environment untuk proses anak (REA, debian_exec): GHIDRA_INSTALL_DIR, JAVA_HOME, timeout, PATH, JADX. */
function buildEnv() {
  const env = { ...process.env, NO_COLOR: '1' };
  const gdir = findGhidraDir(env);
  if (gdir) env.GHIDRA_INSTALL_DIR = gdir;
  const min = gdir ? Number(readProps(path.join(gdir, 'Ghidra', 'application.properties'))['application.java.min']) || 21 : 21;
  const jh = pickJavaHome(env, min);
  if (jh) env.JAVA_HOME = jh;
  if (!env.REA_GHIDRA_STARTUP_TIMEOUT_MS) env.REA_GHIDRA_STARTUP_TIMEOUT_MS = '300000';
  if (!env.REA_JADX_MCP_JAR) {
    for (const c of ['/opt/tools/jadx/' + JADX_JAR_NAME, path.join(os.homedir(), '.local/share/rea/android', JADX_JAR_NAME)]) {
      if (exists(c)) { env.REA_JADX_MCP_JAR = c; break; }
    }
  }
  const parts = [env.JAVA_HOME ? path.join(env.JAVA_HOME, 'bin') : '', path.dirname(process.execPath), ...String(env.PATH || '').split(':'),
    '/usr/local/sbin', '/usr/local/bin', '/usr/sbin', '/usr/bin', '/sbin', '/bin'].filter(Boolean);
  env.PATH = [...new Set(parts)].join(':');
  return env;
}
let ENV = buildEnv();
const childEnv = () => ({ ...ENV });

// ------------------------------------------------------------------ eksekusi shell
function runShell(command, { cwd, timeoutMs = 90_000, maxOut = CFG.maxOut, env, signal } = {}) {
  return new Promise((resolve) => {
    const shell = exists('/bin/bash') ? '/bin/bash' : '/bin/sh';
    const child = spawn(shell, ['-c', command], {
      cwd, detached: true, stdio: ['ignore', 'pipe', 'pipe'],
      env: { ...(env || childEnv()), TERM: 'dumb', LANG: process.env.LANG || 'C.UTF-8', DEBIAN_FRONTEND: 'noninteractive' },
    });
    let out = '';
    let truncated = false;
    let timedOut = false;
    const onData = (d) => {
      if (out.length < maxOut) out += d.toString('utf8'); else truncated = true;
    };
    child.stdout.on('data', onData);
    child.stderr.on('data', onData);
    const killTree = (sig) => { try { process.kill(-child.pid, sig); } catch { try { child.kill(sig); } catch { /* sudah mati */ } } };
    if (signal) {
      // Klien memutus/membatalkan → hentikan seluruh pohon proses agar tidak jadi yatim.
      const onAbort = () => { killTree('SIGTERM'); setTimeout(() => killTree('SIGKILL'), 2000).unref(); };
      if (signal.aborted) onAbort(); else signal.addEventListener('abort', onAbort, { once: true });
      child.on('close', () => signal.removeEventListener('abort', onAbort));
    }
    const timer = setTimeout(() => {
      timedOut = true;
      killTree('SIGTERM');
      setTimeout(() => killTree('SIGKILL'), 2000).unref();
    }, timeoutMs);
    child.on('error', (e) => { clearTimeout(timer); resolve({ code: -1, out: `Gagal menjalankan shell: ${e.message}`, timedOut: false }); });
    child.on('close', (code, signal) => {
      clearTimeout(timer);
      resolve({ code: code ?? (signal ? 128 : -1), signal, out: out.trimEnd() + (truncated ? '\n… [keluaran dipotong]' : ''), timedOut });
    });
  });
}

// ------------------------------------------------------------------ tool debian_*
const S = (description, extra = {}) => ({ type: 'string', description, ...extra });
const schema = (properties = {}, required = []) => ({ type: 'object', properties, required });

const LOCAL_TOOLS = [
  {
    name: 'debian_info',
    description: 'Info lingkungan Debian tempat bridge berjalan: OS, arsitektur, Node, folder kerja, memori, status REA, dan status penyimpanan HP (/sdcard).',
    inputSchema: schema(),
    annotations: { readOnlyHint: true },
    run: async () => {
      const osr = (() => { try { return fs.readFileSync('/etc/os-release', 'utf8').match(/PRETTY_NAME="?([^"\n]+)/)?.[1]; } catch { return os.type(); } })();
      const sd = sdRoot();
      return text([
        `OS: ${osr} · ${os.arch()} · kernel ${os.release()}`,
        `Node: ${process.version} · bridge ${VERSION} · PID ${process.pid} · uptime ${Math.round((Date.now() - START) / 1000)}s`,
        `User: ${os.userInfo().username} · HOME: ${os.homedir()} · CWD: ${CFG.root}`,
        `Memori: ${Math.round(os.freemem() / 1048576)} MB bebas dari ${Math.round(os.totalmem() / 1048576)} MB · CPU: ${os.cpus().length} core`,
        `Penyimpanan HP: ${sd ? `TERSEDIA di ${sd}` : 'TIDAK ter-mount (jalankan debian_storage_check untuk solusi)'}`,
        `REA: ${rea.statusLine()}`,
        `Java: ${ENV.JAVA_HOME || '(JAVA_HOME kosong)'} · Ghidra: ${ENV.GHIDRA_INSTALL_DIR || '(belum terpasang)'} · startup timeout ${ENV.REA_GHIDRA_STARTUP_TIMEOUT_MS} ms`,
        `Tool mode: ${CFG.toolMode} · heartbeat ${CFG.heartbeatMs / 1000}s · panggil health_check untuk diagnosa lengkap`,
      ].join('\n'));
    },
  },
  {
    name: 'debian_storage_check',
    description: 'Cek apakah penyimpanan HP (/sdcard, /storage/emulated/0) bisa dibaca dari Debian, tampilkan isi folder umum (mis. ruangkerja), dan beri solusi bila gagal. PANGGIL INI bila file di HP tidak terlihat.',
    inputSchema: schema({ path: S('Folder yang ingin dicek, opsional, mis. /sdcard/ruangkerja') }),
    annotations: { readOnlyHint: true },
    run: async (a) => {
      const lines = [];
      for (const p of SD_ALIASES) {
        let state;
        try { state = `OK · ${fs.readdirSync(p).length} entri`; } catch (e) { state = `TIDAK BISA (${e.code || e.message})`; }
        lines.push(`${p}: ${state}`);
      }
      const root = sdRoot();
      if (root) {
        for (const n of ['ruangkerja', 'Download', 'Documents', 'Projects', 'DCIM']) {
          try { lines.push(`  ${root}/${n}: ${fs.readdirSync(path.join(root, n)).length} entri`); } catch { /* tidak ada */ }
        }
      } else {
        lines.push('', 'SOLUSI: (1) Termux: `termux-setup-storage` lalu izinkan. (2) Jalankan Debian dengan `proot-distro login debian --bind /sdcard:/sdcard` ' +
          '(atau `--bind /storage/emulated/0:/sdcard`). (3) Restart bridge.');
      }
      if (a.path) {
        const p = resolvePath(a.path);
        try { lines.push('', `${p}: ${fs.readdirSync(p).length} entri`); } catch { lines.push('', explain(p)); }
      }
      return text(lines.join('\n'));
    },
  },
  {
    name: 'debian_exec',
    description: 'Menjalankan perintah shell (bash) di Debian dan mengembalikan stdout+stderr serta kode keluar. Cocok untuk git, python, node, objdump, strings, file, readelf, apt, dll. Dibatasi timeout.',
    inputSchema: schema({
      command: S('Perintah shell'),
      cwd: S('Folder kerja, opsional'),
      timeout: S('Batas waktu detik (default 90, maks 1800)'),
    }, ['command']),
    run: async (a, _session, signal) => {
      const command = String(a.command ?? '').trim();
      if (!command) return fail('command kosong');
      if (/(^|[;&|\s])rm\s+(-\S+\s+)*(\/|\/\*|~\/?|\/sdcard\/?|\/storage\/emulated\/0\/?)(\s|$|;|&|\|)/i.test(command) || /\bmkfs\b|:\(\)\s*\{/.test(command)) {
        return fail('Perintah diblokir demi keamanan (menyasar akar sistem / penyimpanan utama).');
      }
      const cwd = resolvePath(a.cwd || CFG.root);
      if (!exists(cwd)) return fail(`Folder kerja tidak ada. ${explain(cwd)}`);
      const timeoutMs = Math.min(Math.max(Number(a.timeout) || 90, 5), 1800) * 1000;
      const r = await runShell(command, { cwd, timeoutMs, signal });
      const status = r.timedOut ? `DIHENTIKAN (melewati ${timeoutMs / 1000}s)` : `kode keluar ${r.code}`;
      const body = `$ ${command}\n[${status}] cwd=${cwd}\n\n${r.out || '(tanpa keluaran)'}`;
      return r.code === 0 && !r.timedOut ? text(body) : fail(body);
    },
  },
  {
    name: 'debian_list_dir',
    description: 'Daftar isi folder di Debian (juga /sdcard bila ter-mount). Mengembalikan tipe, ukuran, dan waktu ubah.',
    inputSchema: schema({ path: S('Path folder, default folder kerja') }),
    annotations: { readOnlyHint: true },
    run: async (a) => {
      const p = resolvePath(a.path);
      let ents;
      try { ents = await fsp.readdir(p, { withFileTypes: true }); } catch (e) {
        return fail(`Tidak bisa membuka ${p}: ${e.code || e.message}\n${explain(p)}`);
      }
      if (!ents.length) return text(`${p} · folder ini benar-benar kosong (izin OK)`);
      ents.sort((x, y) => (y.isDirectory() - x.isDirectory()) || x.name.localeCompare(y.name));
      const rows = [];
      for (const e of ents.slice(0, 500)) {
        let st; try { st = await fsp.stat(path.join(p, e.name)); } catch { /* symlink rusak */ }
        rows.push(`${e.isDirectory() ? '[dir]  ' : '[file] '}${e.name}${st && !e.isDirectory() ? `  (${st.size} B)` : ''}`);
      }
      return text(`${p} · ${ents.length} entri\n${rows.join('\n')}${ents.length > 500 ? `\n… dan ${ents.length - 500} lagi` : ''}`);
    },
  },
  {
    name: 'debian_tree',
    description: 'Pohon folder bertingkat di Debian (lewati .git, node_modules, build).',
    inputSchema: schema({ path: S('Folder awal'), depth: S('Kedalaman 1-8, default 3') }),
    annotations: { readOnlyHint: true },
    run: async (a) => {
      const root = resolvePath(a.path);
      const depth = Math.min(Math.max(Number(a.depth) || 3, 1), 8);
      try { await fsp.readdir(root); } catch (e) { return fail(`Tidak bisa membuka ${root}: ${e.code || e.message}\n${explain(root)}`); }
      const out = [root + '/'];
      let count = 0;
      const rec = async (dir, level, prefix) => {
        let ents; try { ents = await fsp.readdir(dir, { withFileTypes: true }); } catch { out.push(prefix + '(tidak bisa dibuka)'); return; }
        ents.sort((x, y) => (y.isDirectory() - x.isDirectory()) || x.name.localeCompare(y.name));
        for (const e of ents) {
          if (count++ > 800) return;
          if (e.isDirectory()) {
            if (SKIP_DIRS.has(e.name)) { out.push(`${prefix}${e.name}/ (dilewati)`); continue; }
            out.push(`${prefix}${e.name}/`);
            if (level < depth) await rec(path.join(dir, e.name), level + 1, prefix + '  ');
          } else out.push(prefix + e.name);
        }
      };
      await rec(root, 1, '  ');
      if (count > 800) out.push('… dipotong di 800 entri');
      return text(out.join('\n'));
    },
  },
  {
    name: 'debian_read_file',
    description: 'Membaca file teks di Debian dengan nomor baris (offset/limit). File biner diringkas sebagai hexdump.',
    inputSchema: schema({ path: S('Path file'), offset: S('Baris awal (1)'), limit: S('Jumlah baris (default 800, maks 3000)') }, ['path']),
    annotations: { readOnlyHint: true },
    run: async (a) => {
      const p = resolvePath(a.path);
      let st;
      try { st = await fsp.stat(p); } catch (e) { return fail(`Tidak bisa membaca ${p}: ${e.code || e.message}\n${explain(p)}`); }
      if (st.isDirectory()) return fail(`${p} adalah folder. Gunakan debian_list_dir.`);
      if (st.size > 50 * 1024 * 1024) return fail(`File terlalu besar (${st.size} B). Gunakan debian_exec dengan head/tail/sed -n.`);
      const buf = await fsp.readFile(p);
      if (!buf.length) return text(`${p} · file kosong (0 B)`);
      if (looksBinary(buf)) return text(`${p} · FILE BINER (${st.size} B)\n` + hexdump(buf, 0, 256) + '\nGunakan debian_hexdump / debian_strings / tool REA untuk analisis.');
      const lines = buf.toString('utf8').split('\n');
      const start = Math.max(Number(a.offset) || 1, 1);
      const limit = Math.min(Math.max(Number(a.limit) || 800, 20), 3000);
      if (start > lines.length) return text(`(file hanya ${lines.length} baris)`);
      const slice = lines.slice(start - 1, start - 1 + limit);
      const body = slice.map((l, i) => `${String(start + i).padStart(5)}│ ${l.length > 2000 ? l.slice(0, 2000) + ' …[dipotong]' : l}`).join('\n');
      const more = start - 1 + slice.length < lines.length ? `\n… masih ada baris. Lanjutkan dengan offset=${start + slice.length}.` : '';
      return text(cap(`${p} · baris ${start}–${start + slice.length - 1} dari ${lines.length}\n${body}${more}`));
    },
  },
  {
    name: 'debian_write_file',
    description: 'Membuat/menimpa file teks di Debian (folder induk dibuat otomatis). Kirim isi LENGKAP.',
    inputSchema: schema({ path: S('Path file'), content: S('Isi file lengkap') }, ['path', 'content']),
    run: async (a) => {
      if (typeof a.content !== 'string') return fail('content wajib berupa string');
      const p = resolvePath(a.path);
      try {
        await fsp.mkdir(path.dirname(p), { recursive: true });
        const existed = exists(p);
        const tmp = `${p}.nexus-${process.pid}.tmp`;
        await fsp.writeFile(tmp, a.content);
        await fsp.rename(tmp, p);
        return text(`${existed ? 'Ditimpa' : 'Dibuat'}: ${p} (${a.content.length} karakter, ${a.content.split('\n').length} baris)`);
      } catch (e) { return fail(`Gagal menulis ${p}: ${e.code || e.message}\n${explain(path.dirname(p))}`); }
    },
  },
  {
    name: 'debian_edit_file',
    description: 'Mengganti teks di file Debian. old_string harus unik kecuali replace_all=true. Toleran CRLF.',
    inputSchema: schema({ path: S('Path file'), old_string: S('Teks lama'), new_string: S('Teks baru'), replace_all: S('true = ganti semua') }, ['path', 'old_string', 'new_string']),
    run: async (a) => {
      const p = resolvePath(a.path);
      let src;
      try { src = await fsp.readFile(p, 'utf8'); } catch (e) { return fail(`Tidak bisa membaca ${p}: ${e.code || e.message}\n${explain(p)}`); }
      let oldS = String(a.old_string ?? ''); let newS = String(a.new_string ?? '');
      if (!oldS) return fail('old_string kosong');
      const count = (h, n) => h.split(n).length - 1;
      let c = count(src, oldS);
      if (c === 0 && src.includes('\r\n')) {
        const o2 = oldS.replace(/\r\n/g, '\n').replace(/\n/g, '\r\n');
        if (count(src, o2) > 0) { oldS = o2; newS = newS.replace(/\r\n/g, '\n').replace(/\n/g, '\r\n'); c = count(src, oldS); }
      }
      if (c === 0) return fail(`old_string tidak ditemukan di ${p}. Baca ulang dengan debian_read_file dan salin teks persisnya.`);
      const all = String(a.replace_all).toLowerCase() === 'true';
      if (c > 1 && !all) return fail(`old_string muncul ${c} kali. Tambah konteks atau set replace_all=true.`);
      const out = all ? src.split(oldS).join(newS) : src.replace(oldS, () => newS);
      await fsp.writeFile(p, out);
      return text(`Diubah: ${p} (${all ? c : 1} penggantian)`);
    },
  },
  {
    name: 'debian_grep',
    description: 'Cari teks (regex) di file-file Debian. Hasil path:baris: teks. Lewati biner, .git, node_modules.',
    inputSchema: schema({ pattern: S('Regex'), path: S('Folder awal'), include: S('Filter nama file mis. *.py'), ignore_case: S('true = abaikan kapitalisasi'), max_results: S('Default 100') }, ['pattern']),
    annotations: { readOnlyHint: true },
    run: async (a) => {
      let re;
      try { re = new RegExp(String(a.pattern), String(a.ignore_case).toLowerCase() === 'true' ? 'i' : ''); } catch (e) { return fail(`Regex tidak valid: ${e.message}`); }
      const base = resolvePath(a.path);
      const inc = a.include ? globToRegex(String(a.include)) : null;
      const limit = Math.min(Math.max(Number(a.max_results) || 100, 1), 1000);
      const hits = []; let scanned = 0; const deadline = Date.now() + 30_000; let timedOut = false;
      try { await fsp.readdir(base); } catch (e) { return fail(`Tidak bisa membuka ${base}: ${e.code || e.message}\n${explain(base)}`); }
      outer: for await (const ent of walk(base)) {
        if (Date.now() > deadline) { timedOut = true; break; }
        if (ent.dir) continue;
        if (inc && !inc.test(path.basename(ent.full))) continue;
        let st; try { st = await fsp.stat(ent.full); } catch { continue; }
        if (st.size > 3_000_000) continue;
        let buf; try { buf = await fsp.readFile(ent.full); } catch { continue; }
        if (looksBinary(buf)) continue;
        scanned++;
        const lines = buf.toString('utf8').split('\n');
        for (let i = 0; i < lines.length; i++) {
          if (re.test(lines[i])) { hits.push(`${ent.full}:${i + 1}: ${lines[i].trim().slice(0, 220)}`); if (hits.length >= limit) break outer; }
        }
      }
      return text(hits.length ? `${hits.join('\n')}\n(dipindai ${scanned} file${timedOut ? ', berhenti: batas 30 dtk' : ''})` : `Tidak ada hasil untuk "${a.pattern}" (dipindai ${scanned} file).`);
    },
  },
  {
    name: 'debian_glob',
    description: 'Cari file berdasarkan pola nama, mis. **/*.py.',
    inputSchema: schema({ pattern: S('Pola glob'), path: S('Folder awal') }, ['pattern']),
    annotations: { readOnlyHint: true },
    run: async (a) => {
      const base = resolvePath(a.path); const re = globToRegex(String(a.pattern || '**/*'));
      try { await fsp.readdir(base); } catch (e) { return fail(`Tidak bisa membuka ${base}: ${e.code || e.message}\n${explain(base)}`); }
      const out = []; let n = 0;
      for await (const ent of walk(base)) {
        if (++n > 200_000) break;
        if (ent.dir) continue;
        const rel = path.relative(base, ent.full).split(path.sep).join('/');
        if (re.test(rel) || re.test(path.basename(ent.full))) out.push(ent.full);
        if (out.length >= 500) break;
      }
      return text(out.length ? out.join('\n') : `Tidak ada file cocok "${a.pattern}" di ${base}`);
    },
  },
  {
    name: 'debian_file_info',
    description: 'Metadata file: ukuran, tipe (perintah `file`), SHA-256, waktu ubah, izin.',
    inputSchema: schema({ path: S('Path file/folder') }, ['path']),
    annotations: { readOnlyHint: true },
    run: async (a) => {
      const p = resolvePath(a.path);
      let st; try { st = await fsp.stat(p); } catch (e) { return fail(`Tidak bisa membaca ${p}: ${e.code || e.message}\n${explain(p)}`); }
      const lines = [`Path: ${p}`, `Tipe: ${st.isDirectory() ? 'folder' : 'file'}`, `Ukuran: ${st.size} B`, `Diubah: ${st.mtime.toISOString()}`, `Mode: ${(st.mode & 0o777).toString(8)}`];
      if (st.isFile()) {
        const f = spawnSync('file', ['-b', p], { encoding: 'utf8', timeout: 5000 });
        if (f.status === 0) lines.push(`Jenis: ${f.stdout.trim()}`);
        if (st.size <= 200 * 1024 * 1024) {
          const h = crypto.createHash('sha256');
          await new Promise((res, rej) => fs.createReadStream(p).on('data', (d) => h.update(d)).on('end', res).on('error', rej));
          lines.push(`SHA-256: ${h.digest('hex')}`);
        }
      }
      return text(lines.join('\n'));
    },
  },
  {
    name: 'debian_hexdump',
    description: 'Hexdump bagian file (offset & panjang byte) untuk analisis biner.',
    inputSchema: schema({ path: S('Path file'), offset: S('Offset byte (0)'), length: S('Panjang byte (256, maks 4096)') }, ['path']),
    annotations: { readOnlyHint: true },
    run: async (a) => {
      const p = resolvePath(a.path);
      const off = Math.max(Number(a.offset) || 0, 0); const len = Math.min(Math.max(Number(a.length) || 256, 1), 4096);
      let fh;
      try {
        fh = await fsp.open(p, 'r'); const buf = Buffer.alloc(len); const { bytesRead } = await fh.read(buf, 0, len, off);
        return text(`${p} @0x${off.toString(16)} (${bytesRead} B)\n${hexdump(buf.subarray(0, bytesRead), off, bytesRead)}`);
      } catch (e) { return fail(`Tidak bisa membaca ${p}: ${e.code || e.message}\n${explain(p)}`); } finally { await fh?.close(); }
    },
  },
  {
    name: 'debian_strings',
    description: 'Ekstrak string ASCII yang terbaca dari file biner (seperti `strings`).',
    inputSchema: schema({ path: S('Path file'), min_length: S('Panjang minimum (default 6)'), max_results: S('Default 200') }, ['path']),
    annotations: { readOnlyHint: true },
    run: async (a) => {
      const p = resolvePath(a.path); const min = Math.max(Number(a.min_length) || 6, 3); const max = Math.min(Number(a.max_results) || 200, 2000);
      let buf; try { buf = await fsp.readFile(p); } catch (e) { return fail(`Tidak bisa membaca ${p}: ${e.code || e.message}\n${explain(p)}`); }
      const out = []; let cur = '';
      for (let i = 0; i < buf.length && out.length < max; i++) {
        const b = buf[i];
        if (b >= 32 && b <= 126) cur += String.fromCharCode(b);
        else { if (cur.length >= min) out.push(cur.slice(0, 200)); cur = ''; }
      }
      if (cur.length >= min && out.length < max) out.push(cur.slice(0, 200));
      return text(out.length ? out.join('\n') : 'Tidak ada string terbaca.');
    },
  },
  {
    name: 'health_check',
    description: 'Diagnosa kesehatan: (1) Node & REA (morluto/rea), (2) Java JDK, (3) Ghidra + binary decompiler native ARM64 (Ghidra/Features/Decompiler/os/linux_arm_64/decompile), JADX, dan variabel lingkungan. Panggil bila tool REA/Ghidra error atau timeout.',
    inputSchema: schema({ deep: S('true = jalankan juga `rea doctor --provider ghidra` (lebih lambat, ±1 menit)') }),
    annotations: { readOnlyHint: true },
    run: async (a) => text(renderDoctor(await runDoctor({ deep: a.deep === true || a.deep === 'true' }))),
  },
  {
    name: 'doctor',
    description: 'Alias health_check: status Bridge, Node, REA, Java, Ghidra, decompiler native, dan JADX dengan saran perbaikan.',
    inputSchema: schema({ deep: S('true = sertakan `rea doctor --provider ghidra`') }),
    annotations: { readOnlyHint: true },
    run: async (a) => text(renderDoctor(await runDoctor({ deep: a.deep === true || a.deep === 'true' }))),
  },
  {
    name: 'rea_restart',
    description: 'PEMBERSIHAN darurat: hentikan proses REA (melepas semua sesi binary & JVM Ghidra yang nyangkut, membebaskan RAM). Dipakai bila close_binary gagal/menggantung. REA akan start otomatis lagi pada panggilan berikutnya; setelah itu open_binary ulang.',
    inputSchema: schema({ kill_orphans: S('true = bunuh juga proses java/Ghidra yatim (pkill -f GHIDRA_INSTALL_DIR)') }),
    run: async (a) => {
      const was = rea.statusLine();
      rea.stop();
      let extra = '';
      if (a.kill_orphans === true || a.kill_orphans === 'true') {
        const gd = ENV.GHIDRA_INSTALL_DIR;
        if (gd) {
          const r = await runShell(`pkill -f ${JSON.stringify(gd)} ; sleep 1 ; pgrep -fc ${JSON.stringify(gd)} || true`, { timeoutMs: 20_000 });
          extra = `\nProses Ghidra yatim tersisa: ${r.out.trim().split('\n').pop() || '0'}`;
        }
      }
      return text(`REA dihentikan (sebelumnya: ${was}). Sesi binary lama hilang; panggil open_binary lagi.${extra}`);
    },
  },
  {
    name: 'rea_status',
    description: 'Status server REA di balik bridge: berjalan/tidak, jumlah tool, error terakhir dan cara memperbaiki.',
    inputSchema: schema(),
    annotations: { readOnlyHint: true },
    run: async () => {
      if (CFG.reaEnabled) await rea.ensureTools().catch(() => {});
      return text(rea.statusReport());
    },
  },
];
const LOCAL_BY_NAME = new Map(LOCAL_TOOLS.map((t) => [t.name, t]));

function hexdump(buf, base = 0, max = 256) {
  const n = Math.min(buf.length, max); const rows = [];
  for (let i = 0; i < n; i += 16) {
    const chunk = buf.subarray(i, Math.min(i + 16, n));
    const hex = [...chunk].map((b) => b.toString(16).padStart(2, '0')).join(' ').padEnd(47);
    const asc = [...chunk].map((b) => (b >= 32 && b < 127 ? String.fromCharCode(b) : '.')).join('');
    rows.push(`${(base + i).toString(16).padStart(8, '0')}  ${hex}  |${asc}|`);
  }
  return rows.join('\n');
}

// ------------------------------------------------------------------ diagnosa (doctor)
function nodeOk(v) {
  const [M, m, p] = String(v).split('.').map(Number);
  if (M === 22) return m > 23 || (m === 23 && p >= 4);
  if (M === 24) return m > 22 || (m === 22 && p >= 1);
  if (M === 26) return m > 12 || (m === 12 && p >= 1);
  return M > 26;
}

async function javaInfo(home) {
  const bin = home ? path.join(home, 'bin', 'java') : 'java';
  const r = await runShell(`"${bin}" -version 2>&1`, { timeoutMs: 25_000, cwd: CFG.root });
  const m = r.out.match(/version "([^"]+)"/);
  if (!m) return { ok: false, out: r.out };
  const raw = m[1];
  const major = raw.startsWith('1.') ? Number(raw.split('.')[1]) : Number(raw.split(/[.\-+_]/)[0]);
  return { ok: true, raw, major, javac: home ? exists(path.join(home, 'bin', 'javac')) : true };
}

/** Baca header ELF: {ok, machine}. */
function elfMachine(file) {
  try {
    const fd = fs.openSync(file, 'r');
    try {
      const b = Buffer.alloc(20);
      fs.readSync(fd, b, 0, 20, 0);
      if (b[0] !== 0x7f || b[1] !== 0x45 || b[2] !== 0x4c || b[3] !== 0x46) return { ok: false, why: 'bukan file ELF' };
      return { ok: true, machine: b.readUInt16LE(18) };
    } finally { fs.closeSync(fd); }
  } catch (e) { return { ok: false, why: e.code || e.message }; }
}

async function runDoctor({ deep = false } = {}) {
  ENV = buildEnv();
  const env = ENV;
  const checks = [];
  const fix = [];
  const add = (id, label, status, detail = '') => checks.push({ id, label, status, detail });

  add('bridge', 'Nexus Bridge', 'ok',
    `v${VERSION} · PID ${process.pid} · uptime ${Math.round((Date.now() - START) / 1000)}s · ${HOST_ARCH} · heartbeat ${CFG.heartbeatMs / 1000}s · tool mode ${CFG.toolMode}`);

  // (1) Node & REA
  const nv = process.versions.node;
  if (nodeOk(nv)) add('node', `Node.js ${nv}`, 'ok', 'Memenuhi syarat REA (22.23.4+, 24.22.1+, atau 26.12.1+)');
  else {
    add('node', `Node.js ${nv}`, 'error', 'REA butuh Node 22.23.4+ / 24.22.1+ / 26.12.1+');
    fix.push('nvm install 22 && nvm alias default 22  (lalu: nexus-bridge.sh restart)');
  }
  const reaBase = CFG.reaCmd.replace(/\s+mcp\s*$/, '');
  if (!CFG.reaEnabled) {
    add('rea', 'REA (morluto/rea)', 'warn', 'Dinonaktifkan (--no-rea): hanya tool debian_* yang aktif');
  } else {
    const v = await runShell(`${reaBase} --version 2>&1 | tail -n 3`, { timeoutMs: 60_000, cwd: CFG.root });
    const ver = (v.out.match(/\d+\.\d+\.\d+[\w.+-]*/) || [])[0];
    if (ver) add('rea', `REA ${ver}`, 'ok', `${CFG.reaCmd} · ${rea.statusLine()}`);
    else {
      add('rea', 'REA (morluto/rea)', 'error', `Perintah "${reaBase}" gagal: ${(v.timedOut ? 'timeout' : v.out).slice(-200) || 'tidak ditemukan'}`);
      fix.push('npm install -g rea-agents   (atau jalankan dengan REA_CMD="npx -y rea-agents mcp")');
    }
  }

  // (2) Java & (3) Ghidra
  const gdir = findGhidraDir(env);
  const props = gdir ? readProps(path.join(gdir, 'Ghidra', 'application.properties')) : {};
  const need = Number(props['application.java.min']) || 21;
  const ji = await javaInfo(env.JAVA_HOME || '');
  if (!ji.ok) {
    add('java', 'Java JDK', 'error', `java tidak bisa dijalankan (JAVA_HOME=${env.JAVA_HOME || '(kosong)'}): ${String(ji.out).slice(0, 160)}`);
    fix.push('apt-get install -y openjdk-21-jdk   (Ghidra 12.2 butuh JDK 25 → jalankan ulang install.sh)');
  } else if (!ji.javac) {
    add('java', `Java ${ji.raw}`, 'warn', `JAVA_HOME=${env.JAVA_HOME} hanya JRE (tanpa javac). REA/Ghidra butuh JDK penuh.`);
    fix.push('Pasang JDK penuh (openjdk-XX-jdk, bukan -jre) lalu jalankan ulang install.sh');
  } else if (ji.major < need) {
    add('java', `Java ${ji.raw}`, 'error', `JDK ${ji.major} lebih lama dari syarat Ghidra ${props['application.version'] || ''} (JDK ${need}+). JAVA_HOME=${env.JAVA_HOME}`);
    fix.push(`Pasang JDK ${need}+ (install.sh mengunduh Temurin ${need}) lalu set JAVA_HOME ke folder itu di ~/nexus-bridge/nexus-bridge.env`);
  } else {
    add('java', `Java ${ji.raw}`, 'ok', `JDK penuh · JAVA_HOME=${env.JAVA_HOME || '(PATH)'}`);
  }

  if (!gdir) {
    add('ghidra', 'Ghidra', 'error', 'GHIDRA_INSTALL_DIR tidak ditemukan (diharapkan /opt/tools/ghidra)');
    add('decompiler', `Decompiler native ${GHIDRA_PLATFORM}`, 'error', 'Menunggu Ghidra terpasang');
    fix.push('Jalankan ulang install.sh (mengunduh Ghidra ke /opt/tools/ghidra dan compile decompiler native)');
  } else {
    const ver = props['application.version'] || '?';
    const [maj, min] = ver.split('.').map(Number);
    const verOk = maj > 12 || (maj === 12 && min >= 2);
    add('ghidra', `Ghidra ${ver}`, verOk ? 'ok' : 'error',
      `${gdir} · startup timeout ${env.REA_GHIDRA_STARTUP_TIMEOUT_MS} ms${verOk ? '' : ' · REA membutuhkan Ghidra 12.2+'}`);
    if (!verOk) fix.push('Pasang Ghidra 12.2+ (jalankan ulang install.sh)');
    const rel = path.join('Ghidra', 'Features', 'Decompiler');
    const cands = [path.join(gdir, rel, 'os', GHIDRA_PLATFORM, 'decompile'), path.join(gdir, rel, 'build', 'os', GHIDRA_PLATFORM, 'decompile')];
    const found = cands.find((c) => exists(c));
    if (!found) {
      add('decompiler', `Decompiler native ${GHIDRA_PLATFORM}`, 'error', `Tidak ada: ${cands[0]} (maupun build/os)`);
      fix.push(`cd ${gdir}/support/gradle && ./gradlew buildNatives   (butuh build-essential, JDK ${need}+, internet)`);
    } else {
      const el = elfMachine(found);
      let exec = true; try { fs.accessSync(found, fs.constants.X_OK); } catch { exec = false; }
      if (!el.ok) add('decompiler', `Decompiler native ${GHIDRA_PLATFORM}`, 'error', `${found}: ${el.why}`);
      else if (el.machine !== ELF_MACHINE) add('decompiler', `Decompiler native ${GHIDRA_PLATFORM}`, 'error', `${found} dibangun untuk arsitektur lain (e_machine=${el.machine}), host ${HOST_ARCH}. Jalankan buildNatives.`);
      else if (!exec) add('decompiler', `Decompiler native ${GHIDRA_PLATFORM}`, 'error', `${found} tidak executable (chmod +x)`);
      else add('decompiler', `Decompiler native ${GHIDRA_PLATFORM}`, 'ok', `${found} (ELF ${HOST_ARCH}, native — tanpa emulasi)`);
      if (!el.ok || el.machine !== ELF_MACHINE) fix.push(`cd ${gdir}/support/gradle && ./gradlew buildNatives`);
    }
  }

  // JADX (APK/DEX)
  if (env.REA_JADX_MCP_JAR && exists(env.REA_JADX_MCP_JAR)) add('jadx', 'JADX headless MCP (APK/DEX)', 'ok', env.REA_JADX_MCP_JAR);
  else {
    add('jadx', 'JADX headless MCP (APK/DEX)', 'warn', 'REA_JADX_MCP_JAR belum diset: analisis manifest/DEX APK tidak tersedia, dekompilasi .so tetap jalan');
    fix.push(`Unduh ${JADX_JAR_NAME} ke /opt/tools/jadx lalu set REA_JADX_MCP_JAR (install.sh melakukannya otomatis)`);
  }

  if (deep && CFG.reaEnabled) {
    const r = await runShell(`${reaBase} doctor --provider ghidra --json 2>&1 | head -c 4000`, { timeoutMs: 150_000, cwd: CFG.root });
    add('rea_deep', 'rea doctor --provider ghidra', r.timedOut ? 'warn' : 'ok', r.out.slice(0, 3000) || '(tanpa keluaran)');
  }

  const sd = sdRoot();
  add('storage', 'Penyimpanan HP (/sdcard)', sd ? 'ok' : 'warn', sd ? `ter-mount di ${sd}` : 'tidak ter-mount (proot-distro login debian --bind /sdcard:/sdcard)');

  return {
    ok: !checks.some((c) => c.status === 'error'),
    version: VERSION,
    arch: HOST_ARCH,
    checks,
    fix: [...new Set(fix)],
    env: {
      GHIDRA_INSTALL_DIR: env.GHIDRA_INSTALL_DIR || null,
      JAVA_HOME: env.JAVA_HOME || null,
      REA_GHIDRA_STARTUP_TIMEOUT_MS: env.REA_GHIDRA_STARTUP_TIMEOUT_MS,
      REA_JADX_MCP_JAR: env.REA_JADX_MCP_JAR || null,
      PATH: String(env.PATH || '').split(':').slice(0, 6).join(':'),
    },
    generatedAt: new Date().toISOString(),
  };
}

function renderDoctor(d) {
  const tag = { ok: '[OK]   ', warn: '[WARN] ', error: '[ERROR]' };
  const lines = [`Nexus Bridge ${d.version} — ${d.ok ? 'SEMUA KOMPONEN WAJIB SIAP' : 'ADA MASALAH'}`, ''];
  for (const c of d.checks) lines.push(`${tag[c.status] || '[?]'} ${c.label}${c.detail ? ` — ${c.detail}` : ''}`);
  lines.push('', 'Lingkungan:', ...Object.entries(d.env).map(([k, v]) => `  ${k}=${v ?? '(kosong)'}`));
  if (d.fix.length) lines.push('', 'Perbaikan:', ...d.fix.map((f) => `  → ${f}`));
  return lines.join('\n');
}

// ------------------------------------------------------------------ Tool Mode (compact / full) & anotasi
/** Tool RE esensial (cermin dari ReaToolSets.ESSENTIAL di aplikasi). Dipakai saat REA_TOOL_MODE=compact. */
const ESSENTIAL_RE = new Set([
  'binary_session', 'open_binary', 'close_binary', 'reset_investigation', 'inspect_analysis_settings', 'update_analysis_settings',
  'binary_overview', 'inspect_artifact', 'extract_artifact', 'inspect_binary_layout', 'inspect_native_exports', 'inspect_elf_dependencies',
  'inspect_binary_hardening', 'identify_native_toolchain', 'inspect_file_strings', 'inspect_byte_entropy', 'inspect_native_load_image',
  'list_procedures', 'list_names', 'list_segments', 'list_strings', 'list_architectures', 'search_procedures', 'search_strings',
  'search_bytes', 'search_instructions', 'procedure_info', 'procedure_address', 'procedure_assembly', 'procedure_pseudo_code',
  'procedure_callers', 'procedure_callees', 'procedure_references', 'resolve_containing_procedure', 'read_function_instructions',
  'read_bytes', 'address_to_file_offset', 'address_name', 'inspect_address_context', 'analyze_function', 'batch_decompile',
  'decompile_all', 'get_call_graph', 'trace_call_path', 'xrefs', 'find_xrefs_to_name', 'inspect_native_instruction',
  'resolve_native_call_targets', 'inspect_native_api', 'inspect_with_objdump', 'inspect_native_data_type',
  'inspect_android_package', 'search_android_classes', 'inspect_android_class', 'inspect_android_method', 'trace_android_references',
  'inspect_android_jni_bindings', 'inspect_apk_signature', 'decode_android_resources', 'project_android_application_graph',
  'identify_flutter_build', 'inspect_dart_aot', 'guided_workflows', 'search_guidance', 'read_guidance_section', 'get_evidence_bundle',
  'list_unknowns', 'record_unknown',
]);
const RO_RE = /^(inspect_|list_|search_|procedure_|read_|get_|resolve_|identify_|decode_|demangle_|compare_|cluster_|match_|verify_|find_|binary_|analyze_|batch_decompile|decompile_all|trace_|xrefs|address_|current_|next_address|prev_address|goto_address|open_binary|close_binary|guided_workflows|project_)/;
const RUNTIME_RE = /(native_ui|native_values|native_calls|frida|gdb|rizin_debug|adb_(install|uninstall|push|start|stop))/;

/** REA tidak memberi readOnlyHint; tandai tool analisis statis agar klien tidak meminta persetujuan tiap panggilan. */
function annotateRea(t) {
  const ro = RO_RE.test(t.name) && !RUNTIME_RE.test(t.name);
  // REA mengirim readOnlyHint:false untuk hampir semua tool, jadi analisis statis ditimpa menjadi true.
  return { ...t, annotations: { ...(t.annotations || {}), readOnlyHint: ro || t.annotations?.readOnlyHint === true } };
}

// ------------------------------------------------------------------ REA (stdio MCP)
class ReaProxy {
  constructor() {
    this.child = null; this.pending = new Map(); this.nextId = 1; this.buf = '';
    this.tools = null; this.starting = null; this.lastError = ''; this.stderrTail = '';
    this.idleTimer = null; this.lastUsed = 0; this.restarts = 0;
  }
  running() { return !!this.child && this.child.exitCode === null && !this.child.killed; }
  statusLine() {
    if (!CFG.reaEnabled) return 'dinonaktifkan (--no-rea)';
    if (this.running()) return `berjalan (PID ${this.child.pid}, ${this.tools ? this.tools.length : '?'} tool)`;
    return this.lastError ? `tidak aktif — ${this.lastError.split('\n')[0]}` : 'siaga (dijalankan otomatis saat dipakai)';
  }
  statusReport() {
    const l = [`REA: ${this.statusLine()}`, `Perintah: ${CFG.reaCmd}`];
    if (this.tools) l.push(`Tool REA: ${this.tools.map((t) => t.name).join(', ') || '(tidak ada)'}`);
    if (this.lastError) l.push(`Error terakhir: ${this.lastError}`);
    if (this.stderrTail.trim()) l.push(`stderr REA (akhir):\n${this.stderrTail.trim().slice(-800)}`);
    if (this.lastError) {
      l.push('', 'Perbaikan: pastikan perintah REA terpasang di Debian (`which rea` atau `npm i -g rea-agents`), ' +
        'atau ubah dengan env REA_CMD="npx -y rea-agents mcp". Tool debian_* tetap berfungsi tanpa REA.');
    }
    return l.join('\n');
  }
  touch() {
    this.lastUsed = Date.now();
    if (this.idleTimer) clearTimeout(this.idleTimer);
    if (CFG.reaIdleMs > 0) {
      this.idleTimer = setTimeout(() => {
        if (this.pending.size === 0) { log('REA idle → dimatikan untuk hemat sumber daya'); this.stop(); } else this.touch();
      }, CFG.reaIdleMs);
      this.idleTimer.unref();
    }
  }
  stop() {
    if (this.idleTimer) clearTimeout(this.idleTimer);
    const c = this.child; this.child = null;
    if (c) {
      try { process.kill(-c.pid, 'SIGTERM'); } catch { try { c.kill('SIGTERM'); } catch { /* sudah mati */ } }
      setTimeout(() => { try { process.kill(-c.pid, 'SIGKILL'); } catch { /* sudah mati */ } }, 3000).unref();
    }
    this.rejectAll(new Error('REA dihentikan'));
  }
  rejectAll(err) { for (const [, p] of this.pending) { clearTimeout(p.timer); p.reject(err); } this.pending.clear(); }

  async start() {
    if (this.running()) return;
    if (this.starting) return this.starting;
    this.starting = (async () => {
      this.lastError = ''; this.stderrTail = ''; this.buf = ''; this.tools = null;
      ENV = buildEnv(); // GHIDRA_INSTALL_DIR, JAVA_HOME, REA_GHIDRA_STARTUP_TIMEOUT_MS, PATH, REA_JADX_MCP_JAR diteruskan ke REA
      const child = spawn(CFG.reaCmd, { shell: true, detached: true, stdio: ['pipe', 'pipe', 'pipe'], cwd: CFG.root, env: childEnv() });
      log(`menjalankan REA: ${CFG.reaCmd} · JAVA_HOME=${ENV.JAVA_HOME || '-'} · GHIDRA_INSTALL_DIR=${ENV.GHIDRA_INSTALL_DIR || '-'} · startup ${ENV.REA_GHIDRA_STARTUP_TIMEOUT_MS}ms`);
      this.child = child;
      child.stdout.on('data', (d) => this.onData(d));
      child.stderr.on('data', (d) => { this.stderrTail = (this.stderrTail + d.toString()).slice(-4000); });
      child.stdin.on('error', () => { /* proses mati */ });
      child.on('error', (e) => { this.lastError = `Gagal menjalankan "${CFG.reaCmd}": ${e.message}`; });
      child.on('exit', (code, sig) => {
        if (this.child === child) this.child = null;
        if (!this.lastError) this.lastError = `REA berhenti (kode ${code ?? sig}). ${this.stderrTail.trim().split('\n').slice(-3).join(' | ')}`;
        this.tools = null;
        this.rejectAll(new Error(this.lastError));
      });
      try {
        await this.request('initialize', { protocolVersion: PROTOCOL, capabilities: {}, clientInfo: { name: 'nexus-bridge', version: VERSION } }, 60_000);
        this.send({ jsonrpc: '2.0', method: 'notifications/initialized' });
      } catch (e) {
        const msg = this.lastError || e.message;
        this.stop();
        this.lastError = msg;
        throw new Error(msg);
      }
      this.restarts++;
      log(`REA siap (PID ${child.pid})`);
    })().finally(() => { this.starting = null; });
    return this.starting;
  }
  onData(d) {
    this.buf += d.toString('utf8');
    let i;
    while ((i = this.buf.indexOf('\n')) >= 0) {
      const line = this.buf.slice(0, i).trim(); this.buf = this.buf.slice(i + 1);
      if (!line) continue;
      let msg; try { msg = JSON.parse(line); } catch { continue; } // abaikan log non-JSON
      if (msg && msg.id !== undefined && msg.method === undefined) {
        const p = this.pending.get(msg.id);
        if (p) { this.pending.delete(msg.id); clearTimeout(p.timer); msg.error ? p.reject(Object.assign(new Error(msg.error.message || 'error'), { rpc: msg.error })) : p.resolve(msg.result); }
      } else if (msg && msg.method && msg.id !== undefined) {
        // Permintaan server→klien (sampling/roots) tidak didukung.
        this.send({ jsonrpc: '2.0', id: msg.id, error: { code: -32601, message: 'Method not supported by nexus-bridge' } });
      }
    }
  }
  send(obj) { try { this.child?.stdin.write(JSON.stringify(obj) + '\n'); } catch { /* proses mati */ } }
  /** Kirim permintaan JSON-RPC ke REA. Promise yang dikembalikan punya properti `.id` (untuk notifications/cancelled). */
  request(method, params, timeoutMs = CFG.reaTimeoutMs) {
    let id = 0;
    const p = new Promise((resolve, reject) => {
      if (!this.child) return reject(new Error(this.lastError || 'REA tidak berjalan'));
      id = this.nextId++;
      const timer = setTimeout(() => { this.pending.delete(id); reject(new Error(`REA tidak merespons '${method}' dalam ${Math.round(timeoutMs / 1000)} dtk`)); }, timeoutMs);
      this.pending.set(id, { resolve, reject, timer });
      this.send({ jsonrpc: '2.0', id, method, params });
    });
    p.id = id;
    return p;
  }
  async ensureTools() {
    if (!CFG.reaEnabled) return [];
    await this.start(); this.touch();
    if (this.tools) return this.tools;
    const all = []; let cursor; let pages = 0;
    do {
      const r = await this.request('tools/list', cursor ? { cursor } : {}, 60_000);
      all.push(...(r?.tools || [])); cursor = r?.nextCursor; pages++;
    } while (cursor && pages < 20);
    this.tools = all; return all;
  }
  /** Panggil tool REA. [signal] dibatalkan bila klien memutus koneksi / mengirim notifications/cancelled. */
  async call(name, args, signal) {
    await this.start(); this.touch();
    const p = this.request('tools/call', { name, arguments: args || {} });
    const onAbort = () => {
      log(`membatalkan ${name} (id ${p.id}): klien memutus/membatalkan`);
      this.send({ jsonrpc: '2.0', method: 'notifications/cancelled', params: { requestId: p.id, reason: 'dibatalkan oleh klien' } });
      // Bila REA tidak menjawab pembatalan dalam 20 dtk, lepaskan permintaan agar tidak menggantung.
      setTimeout(() => {
        const pend = this.pending.get(p.id);
        if (pend) { clearTimeout(pend.timer); this.pending.delete(p.id); pend.reject(new Error('dibatalkan')); }
      }, 20_000).unref();
    };
    if (signal) { if (signal.aborted) onAbort(); else signal.addEventListener('abort', onAbort, { once: true }); }
    try { return await p; } finally { signal?.removeEventListener('abort', onAbort); this.touch(); }
  }
}
const rea = new ReaProxy();

// ------------------------------------------------------------------ MCP handler
async function listAllTools(mode = CFG.toolMode) {
  const local = LOCAL_TOOLS.map(({ name, description, inputSchema, annotations }) => ({ name, description, inputSchema, ...(annotations ? { annotations } : {}) }));
  let remote = [];
  if (CFG.reaEnabled) {
    try { remote = (await rea.ensureTools()).filter((t) => !LOCAL_BY_NAME.has(t.name)).map(annotateRea); } catch (e) { log('REA tidak tersedia:', e.message); }
  }
  if (mode === 'compact') remote = remote.filter((t) => ESSENTIAL_RE.has(t.name));
  return [...remote, ...local];
}

/** Permintaan yang sedang berjalan, untuk notifications/cancelled: kunci `${sessionId}|${requestId}`. */
const INFLIGHT = new Map();
function cancelInflight(session, requestId) {
  const key = `${session?.id || ''}|${requestId}`;
  const ac = INFLIGHT.get(key);
  if (ac) { log(`permintaan ${key} dibatalkan klien`); ac.abort(); INFLIGHT.delete(key); }
}

async function handleRpc(msg, session, ctx = {}) {
  const { id, method, params } = msg;
  const ok = (result) => ({ jsonrpc: '2.0', id, result });
  const err = (code, message) => ({ jsonrpc: '2.0', id, error: { code, message } });
  try {
    switch (method) {
      case 'initialize':
        return ok({
          protocolVersion: PROTOCOL,
          capabilities: { tools: { listChanged: false }, logging: {} },
          serverInfo: { name: 'nexus-bridge', version: VERSION },
          instructions: 'Tool REA asli (+ Ghidra) dan tool debian_* (exec, file, grep, hexdump) yang berjalan di Debian. Analisis berat bisa 1–4 menit: tunggu hasilnya (server mengirim ping SSE tiap 15 dtk). Mulai dari health_check / debian_info bila ragu; bila sesi nyangkut: close_binary, lalu rea_restart.',
        });
      case 'ping': return ok({});
      case 'tools/list': return ok({ tools: await listAllTools(ctx.mode || CFG.toolMode) });
      case 'tools/call': {
        const name = params?.name; const args = params?.arguments || {};
        const local = LOCAL_BY_NAME.get(name);
        if (local) {
          try { return ok(await local.run(args, session, ctx.signal)); } catch (e) { return ok(fail(`Error di ${name}: ${e.message}`)); }
        }
        if (!CFG.reaEnabled) return err(-32602, `Tool tidak dikenal: ${name}`);
        try { return ok(await rea.call(name, args, ctx.signal)); } catch (e) {
          if (e.rpc) return err(e.rpc.code ?? -32000, e.rpc.message);
          const lost = !rea.running();
          return ok(fail(`REA gagal: ${e.message}\n\n${rea.statusReport()}\n\n` +
            (lost ? 'REA berhenti/crash: semua sesi binary hilang. Panggil health_check, lalu open_binary lagi.'
              : 'Sesi mungkin nyangkut: panggil close_binary; bila tetap gagal panggil rea_restart (kill_orphans=true), lalu open_binary lagi.')));
        }
      }
      case 'resources/list': return ok({ resources: [] });
      case 'resources/templates/list': return ok({ resourceTemplates: [] });
      case 'prompts/list': return ok({ prompts: [] });
      case 'logging/setLevel': return ok({});
      default: return err(-32601, `Method not found: ${method}`);
    }
  } catch (e) { return err(-32603, e.message || 'Internal error'); }
}

// ------------------------------------------------------------------ HTTP server
const sessions = new Map(); // id → {last}
setInterval(() => {
  const now = Date.now();
  for (const [id, s] of sessions) if (now - s.last > CFG.sessionTimeoutMs) sessions.delete(id);
}, 60_000).unref();

function corsHeaders(req) {
  const h = {
    'Access-Control-Allow-Origin': CFG.cors === '*' ? '*' : (req.headers.origin && CFG.cors.split(',').map((s) => s.trim()).includes(req.headers.origin) ? req.headers.origin : CFG.cors.split(',')[0]),
    'Access-Control-Allow-Methods': 'GET, POST, DELETE, OPTIONS',
    'Access-Control-Allow-Headers': 'Content-Type, Authorization, X-API-Key, Mcp-Session-Id, MCP-Protocol-Version, Accept, Last-Event-ID',
    'Access-Control-Expose-Headers': 'Mcp-Session-Id',
    'Access-Control-Max-Age': '86400',
  };
  if (CFG.cors !== '*') h.Vary = 'Origin';
  return h;
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    let size = 0; const chunks = [];
    req.on('data', (c) => { size += c.length; if (size > CFG.maxBody) { reject(Object.assign(new Error('Body terlalu besar'), { status: 413 })); req.destroy(); } else chunks.push(c); });
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', reject);
  });
}

function authorized(req) {
  if (!CFG.token) return true;
  const a = req.headers.authorization || ''; const k = req.headers['x-api-key'] || '';
  const given = a.toLowerCase().startsWith('bearer ') ? a.slice(7).trim() : String(k);
  const x = Buffer.from(given); const y = Buffer.from(CFG.token);
  return x.length === y.length && crypto.timingSafeEqual(x, y);
}

const server = http.createServer(async (req, res) => {
  const cors = corsHeaders(req);
  const send = (status, body, headers = {}) => {
    const payload = typeof body === 'string' ? body : JSON.stringify(body);
    res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store', ...cors, ...headers });
    res.end(payload);
  };
  try {
    const url = new URL(req.url || '/', 'http://x');
    if (req.method === 'OPTIONS') { res.writeHead(204, cors); return res.end(); }

    if (url.pathname === '/healthz' || url.pathname === '/health' || url.pathname === '/') {
      return send(200, {
        ok: true, name: 'nexus-bridge', version: VERSION, uptimeSec: Math.round((Date.now() - START) / 1000),
        mcp: `http://${CFG.host}:${CFG.port}${CFG.mcpPath}`, sessions: sessions.size,
        rea: { enabled: CFG.reaEnabled, running: rea.running(), tools: rea.tools ? rea.tools.length : null, lastError: rea.lastError || null },
        storage: sdRoot(), tokenRequired: !!CFG.token, toolMode: CFG.toolMode, heartbeatMs: CFG.heartbeatMs,
        java: ENV.JAVA_HOME || null, ghidra: ENV.GHIDRA_INSTALL_DIR || null, doctor: `http://${CFG.host}:${CFG.port}/doctor`,
      });
    }

    if (url.pathname === '/doctor') {
      if (!authorized(req)) return send(401, { error: 'Unauthorized: kirim header Authorization: Bearer <token>' }, { 'WWW-Authenticate': 'Bearer' });
      return send(200, await runDoctor({ deep: url.searchParams.get('deep') === '1' }));
    }

    if (url.pathname !== CFG.mcpPath) return send(404, { error: 'Not found', hint: `Endpoint MCP: ${CFG.mcpPath}, kesehatan: /healthz, diagnosa: /doctor` });
    if (!authorized(req)) return send(401, { error: 'Unauthorized: kirim header Authorization: Bearer <token>' }, { 'WWW-Authenticate': 'Bearer' });

    if (req.method === 'GET') {
      // Stream server→klien opsional (spesifikasi Streamable HTTP): tidak ada pesan dari server, hanya ping keep-alive.
      if (!String(req.headers.accept || '').includes('text/event-stream')) {
        return send(405, { error: 'GET /mcp butuh header Accept: text/event-stream; gunakan POST untuk JSON-RPC' }, { Allow: 'POST, DELETE, OPTIONS' });
      }
      res.writeHead(200, { 'Content-Type': 'text/event-stream; charset=utf-8', 'Cache-Control': 'no-cache, no-transform', Connection: 'keep-alive', 'X-Accel-Buffering': 'no', ...cors });
      res.write(': nexus-bridge stream open\n\n');
      const hb = setInterval(() => { try { res.write(`: ping ${Date.now()}\n\n`); } catch { /* ditutup */ } }, CFG.heartbeatMs);
      res.on('close', () => clearInterval(hb));
      return;
    }
    if (req.method === 'DELETE') {
      const sid = req.headers['mcp-session-id']; if (sid) sessions.delete(String(sid));
      res.writeHead(200, cors); return res.end();
    }
    if (req.method !== 'POST') return send(405, { error: 'Method not allowed' }, { Allow: 'POST, DELETE, OPTIONS' });

    const raw = await readBody(req);
    let body; try { body = JSON.parse(raw); } catch { return send(400, { jsonrpc: '2.0', id: null, error: { code: -32700, message: 'Parse error' } }); }
    const msgs = Array.isArray(body) ? body : [body];

    const sidHeader = req.headers['mcp-session-id'] ? String(req.headers['mcp-session-id']) : '';
    const isInit = msgs.some((m) => m && m.method === 'initialize');
    let session; const extra = {};
    if (isInit) {
      const sid = crypto.randomUUID(); session = { id: sid, last: Date.now() }; sessions.set(sid, session); extra['Mcp-Session-Id'] = sid;
    } else if (sidHeader) {
      session = sessions.get(sidHeader);
      if (!session) return send(404, { jsonrpc: '2.0', id: null, error: { code: -32001, message: 'Session tidak dikenal/kedaluwarsa. Lakukan initialize ulang.' } });
      session.last = Date.now();
    } else session = { id: '', last: Date.now() };

    const calls = msgs.filter((m) => m && typeof m === 'object');
    for (const m of calls) {
      if (m.method === 'notifications/cancelled' && m.params && m.params.requestId !== undefined) cancelInflight(session, m.params.requestId);
    }
    const requests = calls.filter((m) => m.method && m.id !== undefined);
    if (requests.length === 0) { res.writeHead(202, { ...cors, ...extra }); return res.end(); } // notifikasi / respons

    const hdrMode = String(req.headers['x-nexus-tool-mode'] || '').toLowerCase();
    const mode = hdrMode === 'compact' || hdrMode === 'full' ? hdrMode : CFG.toolMode;
    const ac = new AbortController();
    const keys = requests.map((m) => `${session?.id || ''}|${m.id}`);
    keys.forEach((k) => INFLIGHT.set(k, ac));
    const cleanup = () => keys.forEach((k) => { if (INFLIGHT.get(k) === ac) INFLIGHT.delete(k); });
    const wantsSse = String(req.headers.accept || '').includes('text/event-stream');
    const longRunning = requests.some((m) => m.method === 'tools/call' || m.method === 'tools/list');

    if (wantsSse && longRunning) {
      // Respons SSE + heartbeat tiap 15 dtk: koneksi tidak pernah idle selama REA/Ghidra bekerja (1–4 menit).
      res.writeHead(200, { 'Content-Type': 'text/event-stream; charset=utf-8', 'Cache-Control': 'no-cache, no-transform', Connection: 'keep-alive', 'X-Accel-Buffering': 'no', ...cors, ...extra });
      res.write(': nexus-bridge stream open\n\n');
      const t0 = Date.now();
      const hb = setInterval(() => { try { res.write(`: ping ${Math.round((Date.now() - t0) / 1000)}s\n\n`); } catch { /* ditutup */ } }, CFG.heartbeatMs);
      res.on('close', () => { clearInterval(hb); if (!res.writableEnded) ac.abort(); cleanup(); });
      let results;
      try {
        results = await Promise.all(requests.map((m) => handleRpc(m, session, { signal: ac.signal, mode })));
      } finally { clearInterval(hb); cleanup(); }
      if (res.writableEnded || res.destroyed) return;
      for (const r of results) res.write(`event: message\ndata: ${JSON.stringify(r)}\n\n`);
      return res.end();
    }

    // Klien tanpa dukungan SSE: JSON biasa. Batalkan pekerjaan bila klien memutus koneksi.
    res.on('close', () => { if (!res.writableEnded) ac.abort(); cleanup(); });
    const results = await Promise.all(requests.map((m) => handleRpc(m, session, { signal: ac.signal, mode })));
    cleanup();
    return send(200, Array.isArray(body) ? results : results[0], extra);
  } catch (e) {
    log('error:', e.message);
    if (!res.headersSent) return send(e.status || 500, { jsonrpc: '2.0', id: null, error: { code: -32603, message: e.message } });
    res.end();
  }
});

server.requestTimeout = 0; // tool REA bisa memakan waktu lama
server.timeout = 0;
server.on('connection', (sock) => { sock.setKeepAlive(true, 30_000); sock.setNoDelay(true); });
server.headersTimeout = 30_000;
server.keepAliveTimeout = 65_000;

function shutdown(sig) {
  log(`${sig} → menutup…`);
  rea.stop();
  server.close(() => process.exit(0));
  setTimeout(() => process.exit(0), 2500).unref();
}
process.on('SIGINT', () => shutdown('SIGINT'));
process.on('SIGTERM', () => shutdown('SIGTERM'));
process.on('uncaughtException', (e) => log('uncaughtException:', e.stack || e.message));
process.on('unhandledRejection', (e) => log('unhandledRejection:', e?.stack || e));

server.on('error', (e) => {
  if (e.code === 'EADDRINUSE') log(`Port ${CFG.port} sudah dipakai. Hentikan proses lama (mis. supergateway) atau pakai --port lain.`);
  else log('server error:', e.message);
  process.exit(1);
});
server.listen(CFG.port, CFG.host, () => {
  log(`siap · MCP  : http://${CFG.host}:${CFG.port}${CFG.mcpPath}`);
  log(`       health: http://${CFG.host}:${CFG.port}/healthz · CORS: ${CFG.cors} · token: ${CFG.token ? 'ya' : 'tidak'}`);
  log(`       REA   : ${CFG.reaEnabled ? `"${CFG.reaCmd}" (lazy, idle ${CFG.reaIdleMs / 1000}s)` : 'nonaktif'} · penyimpanan HP: ${sdRoot() || 'tidak ter-mount'}`);
  log(`       Java  : ${ENV.JAVA_HOME || '(kosong)'} · Ghidra: ${ENV.GHIDRA_INSTALL_DIR || '(belum terpasang)'} · startup ${ENV.REA_GHIDRA_STARTUP_TIMEOUT_MS}ms · heartbeat ${CFG.heartbeatMs / 1000}s · tool mode ${CFG.toolMode}`);
  if (CFG.host !== '127.0.0.1' && CFG.host !== 'localhost' && !CFG.token) log('PERINGATAN: bridge terbuka di jaringan tanpa token. Setel BRIDGE_TOKEN.');
});
