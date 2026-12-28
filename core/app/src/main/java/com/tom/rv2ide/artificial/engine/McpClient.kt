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
 *   along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.artificial.engine

import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** Satu server MCP (Model Context Protocol) yang dihubungkan lewat HTTP JSON-RPC 2.0. */
data class McpServer(
    val id: String,
    var name: String,
    var url: String,
    /** Header tambahan, mis. `Authorization: Bearer xxx`. */
    var headers: Map<String, String> = emptyMap(),
    var enabled: Boolean = true,
)

/** Satu tool yang diekspos server MCP. */
data class McpTool(val name: String, val description: String, val inputSchema: String, val serverId: String) {
  /** Nama unik yang dipakai model, mis. `mcp__mathserver__add`. */
  val qualifiedName: String
    get() = "mcp__" + serverId.replace(Regex("[^a-zA-Z0-9]"), "_") + "__" + name
}

object McpStore {

  private const val KEY = "ai_mcp_servers"

  private fun prefs() = com.tom.rv2ide.preferences.internal.prefManager

  fun all(): List<McpServer> {
    val raw =
        try {
          prefs().getString(KEY, "")
        } catch (e: Throwable) {
          ""
        }
    if (raw.isNullOrBlank()) return emptyList()
    return try {
      val arr = JSONArray(raw)
      (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        val h = o.optJSONObject("headers")
        val headers = LinkedHashMap<String, String>()
        h?.keys()?.forEach { k -> headers[k] = h.optString(k) }
        McpServer(
            id = o.optString("id"),
            name = o.optString("name", o.optString("id")),
            url = o.optString("url"),
            headers = headers,
            enabled = o.optBoolean("enabled", true),
        )
      }
    } catch (e: Throwable) {
      emptyList()
    }
  }

  fun save(list: List<McpServer>) {
    val arr = JSONArray()
    list.forEach { s ->
      arr.put(
          JSONObject()
              .put("id", s.id)
              .put("name", s.name)
              .put("url", s.url)
              .put("enabled", s.enabled)
              .put("headers", JSONObject(s.headers))
      )
    }
    prefs().putString(KEY, arr.toString())
  }

  fun upsert(server: McpServer) {
    val list = all().toMutableList()
    val i = list.indexOfFirst { it.id == server.id }
    if (i >= 0) list[i] = server else list.add(server)
    save(list)
  }

  fun remove(id: String) {
    save(all().filter { it.id != id })
  }

  fun newId(): String = "mcp" + System.currentTimeMillis().toString(36).takeLast(5)
}

/**
 * Klien MCP minimal: `initialize` → `tools/list` → `tools/call`.
 *
 * Protokol MCP) memakai JSON-RPC 2.0 di atas HTTP. Banyak server "streamable HTTP" menjawab
 * langsung dengan satu objek JSON; itu sudah cukup untuk keperluan agen di sini.
 */
object McpClient {

  private val http: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .build()
  }

  /** Untuk analisis berat (Ghidra/REA): sampai 10 menit per panggilan. */
  private val httpLong: OkHttpClient by lazy {
    http.newBuilder()
        .readTimeout(10, TimeUnit.MINUTES)
        .callTimeout(12, TimeUnit.MINUTES)
        .build()
  }

  private val JSON = "application/json; charset=utf-8".toMediaType()

  private var nextId = 1

  private fun rpc(server: McpServer, method: String, params: JSONObject?, sessionId: String?, long: Boolean = false): JSONObject {
    val body =
        JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", nextId++)
            .put("method", method)
            .apply { if (params != null) put("params", params) }

    val builder =
        Request.Builder().url(server.url).post(body.toString().toRequestBody(JSON)).apply {
          header("Content-Type", "application/json")
          header("Accept", "application/json, text/event-stream")
          server.headers.forEach { (k, v) -> header(k, v) }
          if (!sessionId.isNullOrBlank()) header("Mcp-Session-Id", sessionId)
        }

    (if (long) httpLong else http).newCall(builder.build()).execute().use { resp ->
      val text = resp.body?.string().orEmpty()
      if (!resp.isSuccessful) {
        throw IllegalStateException("HTTP ${resp.code}: ${text.take(300)}")
      }
      val trimmed = text.trim()
      // Dukungan sederhana untuk respons SSE (beberapa server membalas dengan event stream).
      val payload =
          if (trimmed.startsWith("{")) {
            trimmed
          } else {
            trimmed.lineSequence()
                .filter { it.startsWith("data:") }
                .map { it.removePrefix("data:").trim() }
                .lastOrNull { it.startsWith("{") } ?: trimmed
          }
      val json = JSONObject(payload)
      json.optJSONObject("error")?.let { err ->
        throw IllegalStateException(err.optString("message", "MCP error ${err.optInt("code")}"))
      }
      return json.optJSONObject("result") ?: JSONObject()
    }
  }

  /** Uji koneksi: kembalikan jumlah tool yang ditemukan. */
  fun test(server: McpServer): Int {
    val init =
        rpc(
            server,
            "initialize",
            JSONObject()
                .put("protocolVersion", "2025-06-18")
                .put("capabilities", JSONObject())
                .put("clientInfo", JSONObject().put("name", "AndroidCodeStudio").put("version", "1.0")),
            null,
        )
    // Beberapa server mengembalikan session id di header; abaikan bila tidak ada.
    init.optJSONObject("serverInfo")
    return listTools(server).size
  }

  fun listTools(server: McpServer): List<McpTool> {
    if (server.url.isBlank()) return emptyList()
    return try {
      val result = rpc(server, "tools/list", JSONObject(), null)
      val arr = result.optJSONArray("tools") ?: return emptyList()
      (0 until arr.length()).mapNotNull { i ->
        val t = arr.optJSONObject(i) ?: return@mapNotNull null
        val name = t.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        McpTool(
            name = name,
            description = t.optString("description"),
            inputSchema = (t.optJSONObject("inputSchema") ?: JSONObject()).toString(),
            serverId = server.id,
        )
      }
    } catch (e: Throwable) {
      emptyList()
    }
  }

  /** Kumpulkan tool dari semua server yang aktif. */
  fun listAllTools(): List<McpTool> = McpStore.all().filter { it.enabled }.flatMap { listTools(it) }

  /**
   * Ubah tool MCP ke format `tools` OpenAI supaya bisa dikirim bersama tool bawaan.
   * Bila tidak ada server aktif, mengembalikan array kosong (tanpa biaya jaringan tambahan).
   */
  fun toolSpecsForModel(): JSONArray {
    val servers = McpStore.all().filter { it.enabled && it.url.isNotBlank() }
    if (servers.isEmpty()) return JSONArray()
    val out = JSONArray()
    servers.forEach { server ->
      listTools(server).take(40).forEach { t ->
        val params =
            try {
              if (t.inputSchema.isBlank()) JSONObject().put("type", "object").put("properties", JSONObject())
              else JSONObject(t.inputSchema)
            } catch (e: Throwable) {
              JSONObject().put("type", "object").put("properties", JSONObject())
            }
        out.put(
            JSONObject()
                .put("type", "function")
                .put(
                    "function",
                    JSONObject()
                        .put("name", t.qualifiedName)
                        .put("description", "[MCP ${server.name}] ${t.description}".take(900))
                        .put("parameters", params)
                )
        )
      }
    }
    return out
  }

  /** Jalankan tool MCP berdasarkan nama unik `mcp__<server>__<tool>`. */
  fun route(qualifiedName: String, args: JSONObject): String {
    val body = qualifiedName.removePrefix("mcp__")
    val sep = body.indexOf("__")
    if (sep <= 0) return "ERROR: nama tool MCP tidak valid: $qualifiedName"
    val serverKey = body.substring(0, sep)
    val toolName = body.substring(sep + 2)
    val server =
        McpStore.all().firstOrNull { it.enabled && it.id.replace(Regex("[^a-zA-Z0-9]"), "_") == serverKey }
            ?: return "ERROR: server MCP '$serverKey' tidak ditemukan atau tidak aktif."
    return call(server, toolName, args)
  }

  /** Panggil tool dari server tertentu. Mengembalikan teks hasil. */
  fun call(server: McpServer, toolName: String, args: JSONObject, long: Boolean = false): String {
    val result =
        rpc(
            server,
            "tools/call",
            JSONObject().put("name", toolName).put("arguments", args),
            null,
            long,
        )
    val content = result.optJSONArray("content")
    if (content != null && content.length() > 0) {
      val sb = StringBuilder()
      for (i in 0 until content.length()) {
        val c = content.optJSONObject(i) ?: continue
        when (c.optString("type")) {
          "text" -> sb.append(c.optString("text"))
          else -> sb.append(c.optString("type"))
        }
        if (i < content.length() - 1) sb.append('\n')
      }
      if (sb.isNotBlank()) return sb.toString()
    }
    return result.toString()
  }
}
