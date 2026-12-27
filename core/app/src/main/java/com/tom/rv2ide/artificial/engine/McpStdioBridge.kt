/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidCodeStudio is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.artificial.engine

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject

/**
 * Jembatan MCP berbasis **stdio** (subprocess) agar server seperti REA
 * (`npx -y rea-agents mcp`) bisa dipakai oleh [McpClient] yang hanya bicara HTTP.
 *
 * Cara kerja: proses anak dijalankan sekali, lalu setiap permintaan JSON-RPC ditulis ke stdin
 * subprocess dan jawabannya dibaca dari stdout. Baris dipetakan lewat `id`, jadi beberapa
 * permintaan tidak saling tertukar.
 *
 * Sengaja memakai `ConcurrentHashMap` + latch (bukan coroutine) supaya bisa dipanggil dari
 * thread IO mana pun tanpa menambah dependensi.
 */
object McpStdioBridge {

  /** Definisi server stdio yang dikenal aplikasi (tidak disimpan di McpStore). */
  data class StdioServer(
      val id: String,
      /** Perintah yang dijalankan, mis. `npx`. */
      val command: String,
      /** Argumen, mis. `["-y", "rea-agents@7.0.0", "mcp"]`. */
      val args: List<String>,
      /** Variabel lingkungan tambahan. */
      val env: Map<String, String> = emptyMap(),
      /** Folder kerja, mis. root proyek agar REA bisa menganalisis proyek pengguna. */
      val workDir: String? = null,
  )

  private class Session(val process: Process, val writer: BufferedWriter) {
    val pending = ConcurrentHashMap<String, Pending>()
    @Volatile var alive = true
    @Volatile var initialized = false
    @Volatile var lastError: String? = null
  }

  private class Pending(val latch: CountDownLatch = CountDownLatch(1)) {
    @Volatile var result: JSONObject? = null
    @Volatile var error: String? = null
  }

  private val sessions = ConcurrentHashMap<String, Session>()
  private val ids = AtomicLong(1)

  init {
    // Jaring pengaman: bila proses aplikasi dihentikan paksa, subprocess ikut dimatikan.
    runCatching {
      Runtime.getRuntime().addShutdownHook(Thread({ runCatching { shutdown() } }, "mcp-stdio-hook"))
    }
  }

  /** Server stdio bawaan aplikasi. REA ditambahkan di sini agar tidak mengubah MCP pengguna. */
  fun builtin(): List<StdioServer> =
      listOf(
          if (ReaInstaller.reaBinary() != null)
              StdioServer(id = "rea", command = "rea", args = listOf("mcp"))
          else
              StdioServer(
                  id = "rea",
                  command = "npx",
                  args = listOf("-y", "rea-agents@latest", "mcp"),
              )
      ) + PluginManager.mcpServers()

  fun find(id: String): StdioServer? = builtin().firstOrNull { it.id == id }

  /** Pastikan subprocess hidup; kembalikan sesi atau null bila gagal start. */
  private fun ensure(server: StdioServer, workDir: String?): Session? {
    sessions[server.id]?.let { if (it.alive && it.process.isAlive) return it }

    return try {
      val line = (listOf(server.command) + server.args).joinToString(" ") { AcsEnv.quote(it) }
      val dir = server.workDir ?: workDir
      val pb = AcsEnv.processFor(line, dir?.let { File(it) }, exec = true)
      pb.redirectErrorStream(false)
      if (server.env.isNotEmpty()) pb.environment().putAll(server.env)

      val process = pb.start()
      val session = Session(process, BufferedWriter(OutputStreamWriter(process.outputStream, "UTF-8")))
      sessions[server.id] = session

      // Pembaca stdout: satu baris = satu objek JSON-RPC.
      Thread({
            try {
              val reader = BufferedReader(InputStreamReader(process.inputStream, "UTF-8"))
              while (true) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                val obj = runCatching { JSONObject(line) }.getOrNull() ?: continue
                val id = obj.opt("id")?.toString() ?: continue
                session.pending.remove(id)?.let { p ->
                  p.result = obj
                  p.latch.countDown()
                }
              }
            } catch (e: Throwable) {
              session.lastError = e.message
            } finally {
              session.alive = false
              session.pending.values.forEach { p ->
                p.error = "Server MCP berhenti."
                p.latch.countDown()
              }
              session.pending.clear()
            }
          },
          "mcp-stdio-${server.id}")
          .apply { isDaemon = true }
          .start()

      // Baca stderr agar pesan error Node bisa ditampilkan ke pengguna.
      Thread({
            try {
              val reader = BufferedReader(InputStreamReader(process.errorStream, "UTF-8"))
              val sb = StringBuilder()
              while (true) {
                val line = reader.readLine() ?: break
                if (sb.length < 4000) sb.appendLine(line)
                session.lastError = sb.toString().takeLast(1200)
              }
            } catch (e: Throwable) {
              // abaikan
            }
          },
          "mcp-stderr-${server.id}")
          .apply { isDaemon = true }
          .start()

      session
    } catch (e: Throwable) {
      sessions.remove(server.id)
      null
    }
  }

  /** Kirim satu permintaan JSON-RPC dan tunggu jawabannya. */
  fun rpc(server: StdioServer, method: String, params: JSONObject?, workDir: String? = null): JSONObject {
    val session = ensure(server, workDir) ?: throw IllegalStateException(startupHint(server))
    val id = ids.getAndIncrement().toString()
    val request =
        JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("method", method)
            .apply { if (params != null) put("params", params) }

    val pending = Pending()
    session.pending[id] = pending
    try {
      synchronized(session.writer) {
        session.writer.write(request.toString())
        session.writer.newLine()
        session.writer.flush()
      }
    } catch (e: Throwable) {
      session.pending.remove(id)
      sessions.remove(server.id)
      throw IllegalStateException(startupHint(server))
    }

    if (!pending.latch.await(90, TimeUnit.SECONDS)) {
      session.pending.remove(id)
      throw IllegalStateException("Server MCP '${server.name()}' tidak menjawab dalam 90 detik.")
    }
    pending.error?.let { throw IllegalStateException(it) }
    val reply = pending.result ?: throw IllegalStateException("Jawaban kosong dari server MCP.")
    val error = reply.optJSONObject("error")
    if (error != null) {
      throw IllegalStateException(error.optString("message", "Kesalahan MCP"))
    }
    return reply.optJSONObject("result") ?: JSONObject()
  }

  /** Inisialisasi handshake MCP lalu ambil daftar tool. */
  fun listTools(server: StdioServer, workDir: String? = null): List<McpTool> {
    val existing = sessions[server.id]
    if (existing == null || !existing.initialized || !existing.alive) handshake(server, workDir)
    val result = rpc(server, "tools/list", JSONObject(), workDir)
    return parseTools(server, result)
  }

  private fun handshake(server: StdioServer, workDir: String?) {
    runCatching {
      rpc(
          server,
          "initialize",
          JSONObject()
              .put("protocolVersion", "2024-11-05")
              .put("capabilities", JSONObject())
              .put(
                  "clientInfo",
                  JSONObject().put("name", "android-code-studio").put("version", "1.0"),
              ),
          workDir,
      )
    }
        .onFailure { e ->
          throw IllegalStateException(startupHint(server) + " (" + (e.message ?: "") + ")")
        }

    // Notification wajib setelah initialize.
    runCatching {
      val session = sessions[server.id] ?: return@runCatching
      synchronized(session.writer) {
        session.writer.write(
            JSONObject()
                .put("jsonrpc", "2.0")
                .put("method", "notifications/initialized")
                .toString()
        )
        session.writer.newLine()
        session.writer.flush()
      }
    }

    sessions[server.id]?.initialized = true
  }

  private fun parseTools(server: StdioServer, result: JSONObject): List<McpTool> {
    val arr = result.optJSONArray("tools") ?: return emptyList()
    val out = ArrayList<McpTool>()
    for (i in 0 until arr.length()) {
      val t = arr.optJSONObject(i) ?: continue
      out.add(
          McpTool(
              name = t.optString("name"),
              description = t.optString("description"),
              inputSchema = t.optJSONObject("inputSchema")?.toString() ?: "{}",
              serverId = server.id,
          )
      )
    }
    return out
  }

  /** Spesifikasi tool dalam format yang dimengerti model (OpenAI `tools`). */
  fun toolSpecs(server: StdioServer, tools: List<McpTool>): JSONArray {
    val arr = JSONArray()
    tools.forEach { t ->
      val params =
          runCatching { JSONObject(t.inputSchema) }.getOrElse { JSONObject().put("type", "object") }
      arr.put(
          JSONObject()
              .put("type", "function")
              .put(
                  "function",
                  JSONObject()
                      .put("name", t.qualifiedName)
                      .put("description", t.description.take(900))
                      .put("parameters", params),
              )
      )
    }
    return arr
  }

  /** Jalankan tool dan ubah hasilnya menjadi teks. */
  fun call(server: StdioServer, toolName: String, args: JSONObject, workDir: String? = null): String {
    val result =
        rpc(
            server,
            "tools/call",
            JSONObject().put("name", toolName).put("arguments", args),
            workDir,
        )
    val content = result.optJSONArray("content")
    if (content != null && content.length() > 0) {
      val sb = StringBuilder()
      for (i in 0 until content.length()) {
        val c = content.optJSONObject(i) ?: continue
        if (c.optString("type") == "text") sb.append(c.optString("text"))
        else sb.append(c.optString("type"))
        if (i < content.length() - 1) sb.append('\n')
      }
      if (sb.isNotBlank()) return sb.toString()
    }
    return result.toString()
  }

  /** Hentikan semua subprocess (dipanggil saat aplikasi ditutup). */
  fun shutdown() {
    sessions.forEach { (_, s) ->
      s.alive = false
      runCatching { s.writer.close() }
      runCatching { s.process.destroy() }
    }
    sessions.clear()
  }

  private fun StdioServer.name(): String = if (id == "rea") "REA" else id

  private fun startupHint(server: StdioServer): String {
    val err = sessions[server.id]?.lastError?.trim().orEmpty()
    return "Server MCP '${server.name()}' tidak bisa dijalankan. Pastikan runtime-nya terpasang " +
        "(buka Terminal lalu jalankan: acs-runtime install node), lalu coba lagi." +
        (if (err.isNotEmpty()) " Detail: " + err.takeLast(400) else "")
  }
}
