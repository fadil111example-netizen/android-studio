package com.tom.rv2ide.artificial.engine

import com.tom.rv2ide.utils.Environment
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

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
    if (!on) stopBridge()
    ReaBridge.invalidate()
  }

  const val BRIDGE_URL = "http://127.0.0.1:8000/mcp"
  @Volatile private var bridgeProc: Process? = null
  private val bridgeLock = Any()

  fun bridgeLog(): File = File(dir().parentFile?.parentFile ?: dir(), "rea-bridge.log")

  fun bridgeUp(): Boolean =
      try {
        val c = URL("http://127.0.0.1:8000/healthz").openConnection() as HttpURLConnection
        c.connectTimeout = 1500
        c.readTimeout = 2500
        val ok = c.responseCode in 200..299
        c.disconnect()
        ok
      } catch (_: Throwable) {
        false
      }

  /** Nyalakan Nexus Bridge di Ubuntu proot bila belum jalan; tunggu sampai /healthz menjawab. */
  fun ensureBridge(waitSec: Int = 90): Boolean {
    return synchronized(bridgeLock) {
      if (bridgeUp()) return true
      if (!isEnabled()) return false
      if (bridgeProc?.isAlive != true) {
        val pb = AcsEnv.processFor("acs-distro run -- bash /root/nexus-bridge/nexus-bridge.sh fg", null)
        pb.redirectErrorStream(true)
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(bridgeLog()))
        bridgeProc = pb.start()
      }
      repeat(waitSec) {
        if (bridgeUp()) return true
        if (bridgeProc?.isAlive != true) return false
        Thread.sleep(1000)
      }
      false
    }
  }

  fun stopBridge() {
    synchronized(bridgeLock) {
      runCatching { bridgeProc?.destroy() }
      bridgeProc = null
    }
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

  fun uninstall(onLine: (Int?, String) -> Unit): Int {
    stopBridge()
    return run("bash \"\$HOME/.acs/plugins/$ID/uninstall.sh\"; acs-plugin remove $ID", onLine).also {
      ReaBridge.invalidate()
    }
  }

  fun installCraft(onLine: (Int?, String) -> Unit): Int = run("acs-plugin install craft-anything", onLine)

  fun cleanup(onLine: (Int?, String) -> Unit): Int =
      run("bash \"\$HOME/.acs/plugin-catalog/rea-bridge/cleanup.sh\"", onLine)

  fun removeUbuntu(onLine: (Int?, String) -> Unit): Int {
    stopBridge()
    return run("bash \"\$HOME/.acs/plugin-catalog/rea-bridge/remove-ubuntu.sh\"", onLine).also {
      ReaBridge.invalidate()
    }
  }

  fun installExtras(onLine: (Int?, String) -> Unit): Int = run("acs-plugin install rea-extras", onLine)

  /** Diagnosa lengkap REA/Ghidra/JADX dari Nexus Bridge (dijalankan setelah bridge hidup). */
  fun doctor(onLine: (Int?, String) -> Unit): Int {
    if (!ensureBridge(120)) {
      onLine(null, "Bridge tidak mau menyala. Log: ${bridgeLog().absolutePath}")
      return 1
    }
    return run("acs-distro run -- bash /root/nexus-bridge/nexus-bridge.sh doctor", onLine)
  }
}
