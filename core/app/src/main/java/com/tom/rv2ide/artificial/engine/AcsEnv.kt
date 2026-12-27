/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */

package com.tom.rv2ide.artificial.engine

import com.tom.rv2ide.utils.Environment
import java.io.File

/**
 * Lingkungan shell tunggal untuk SEMUA subprocess yang dijalankan AI Agent, MCP, REA, dan plugin.
 *
 * Bug lama: MCP/REA menjalankan `npx` langsung dengan PATH yang menunjuk ke `/data/data/com.termux`
 * (paket ini bukan Termux, prefix-nya `com.tom.rv2ide`), tanpa LD_LIBRARY_PATH/HOME/TMPDIR, dan tanpa
 * shell. Akibatnya Node.js "terpasang" tetapi server MCP/REA tidak pernah bisa start.
 */
object AcsEnv {

  /** Folder shim runtime terbaru (node/npm/python dari `acs-runtime`), diprioritaskan di PATH. */
  fun shimDir(): File = File(Environment.HOME, ".acs/shims")

  /** Folder plugin global milik pengguna. */
  fun pluginsDir(): File = File(Environment.HOME, ".acs/plugins")

  /** Bash dari prefix aplikasi, atau sh sistem sebagai cadangan. */
  fun shell(): File? =
      listOf(Environment.BASH_SHELL, File("/system/bin/sh"), File("/bin/sh")).firstOrNull {
        it != null && it.exists()
      }

  /** Isi [env] dengan variabel yang dibutuhkan agar java/gradle/node/python/git berjalan. */
  fun apply(env: MutableMap<String, String>) {
    try {
      Environment.putEnvironment(env, false)
    } catch (e: Throwable) {
      // sebagian Environment mungkin belum siap; lanjutkan dengan nilai dasar di bawah
    }
    val prefix = Environment.PREFIX.absolutePath
    env["HOME"] = Environment.HOME.absolutePath
    env["PREFIX"] = prefix
    env["TMPDIR"] = File(Environment.PREFIX, "tmp").absolutePath
    env["LANG"] = "en_US.UTF-8"
    env["TERM"] = "xterm-256color"
    env["NO_COLOR"] = "1"
    env["npm_config_update_notifier"] = "false"
    env["npm_config_fund"] = "false"
    env["npm_config_audit"] = "false"
    env["ACS_TERMINAL"] = "1"
    env["PATH"] =
        listOf(
                shimDir().absolutePath,
                File(Environment.HOME, ".local/bin").absolutePath,
                Environment.BIN_DIR.absolutePath,
                "$prefix/bin",
                "/system/bin",
                "/system/xbin",
                "/vendor/bin",
            )
            .distinct()
            .joinToString(":")
    // termux-exec memetakan /usr/bin/env, /bin/sh, dst. agar shebang skrip npm/pip bekerja.
    val preload = File(Environment.PREFIX, "lib/libtermux-exec-ld-preload.so")
    if (preload.exists()) env["LD_PRELOAD"] = preload.absolutePath
  }

  /** Kutip satu argumen untuk shell POSIX. */
  fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

  /**
   * Bangun ProcessBuilder yang menjalankan [commandLine] lewat bash dengan lingkungan lengkap.
   * `exec` dipakai supaya sinyal/stdin langsung sampai ke proses sebenarnya (penting untuk MCP stdio).
   */
  fun processFor(commandLine: String, workDir: File?, exec: Boolean = false): ProcessBuilder {
    val sh = shell()?.absolutePath ?: "/system/bin/sh"
    val pb = ProcessBuilder(sh, "-c", if (exec) "exec $commandLine" else commandLine)
    if (workDir != null && workDir.isDirectory) pb.directory(workDir)
    apply(pb.environment())
    return pb
  }
}
