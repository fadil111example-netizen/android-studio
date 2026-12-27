package com.tom.rv2ide.artificial.engine

import com.tom.rv2ide.utils.Environment
import java.io.File

/** Pasang/hapus/aktifkan REA lewat plugin katalog `rea-bridge` (satu sumber kebenaran: berkas di folder plugin). */
object ReaInstaller {
  private const val ID = "rea-bridge"

  fun dir(): File = File(AcsEnv.pluginsDir(), ID)

  fun isInstalled(): Boolean = File(dir(), ".installed").isFile

  fun isDisabled(): Boolean = File(dir(), ".disabled").exists()

  fun isEnabled(): Boolean = isInstalled() && !isDisabled()

  /** Mode ringkas (default): model hanya melihat tool lokal + find/call, bukan semua tool REA. */
  fun isCompact(): Boolean = !File(dir(), ".full").exists()

  fun setEnabled(on: Boolean) {
    val f = File(dir(), ".disabled")
    if (on) f.delete() else runCatching { f.writeText("") }
    ReaBridge.invalidate()
  }

  fun setCompact(on: Boolean) {
    val f = File(dir(), ".full")
    if (on) f.delete() else runCatching { f.writeText("") }
  }

  /** `rea` hasil npm -g bila ada (lebih cepat dan stabil daripada npx). */
  fun reaBinary(): File? = File(Environment.PREFIX, "bin/rea").takeIf { it.exists() }

  /** Jalankan perintah, kirim baris keluaran. Progres: baris `##PROGRESS n|pesan`. */
  fun run(commandLine: String, onLine: (Int?, String) -> Unit): Int {
    val pb = AcsEnv.processFor(commandLine, null)
    pb.redirectErrorStream(true)
    val p = pb.start()
    val ansi = Regex("\u001B\\[[;\\d]*m")
    p.inputStream.bufferedReader().forEachLine { raw ->
      val line = raw.replace(ansi, "")
      if (line.startsWith("##PROGRESS ")) {
        val body = line.removePrefix("##PROGRESS ")
        onLine(body.substringBefore('|').trim().toIntOrNull(), body.substringAfter('|', "").trim())
      } else {
        onLine(null, line)
      }
    }
    return p.waitFor()
  }

  fun install(onLine: (Int?, String) -> Unit): Int =
      run("acs-plugin install $ID", onLine).also { ReaBridge.invalidate() }

  fun uninstall(onLine: (Int?, String) -> Unit): Int =
      run("bash \"\$HOME/.acs/plugins/$ID/uninstall.sh\"; acs-plugin remove $ID", onLine).also {
        ReaBridge.invalidate()
      }
}
