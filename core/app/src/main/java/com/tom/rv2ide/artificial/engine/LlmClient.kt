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

/**
 * Satu pesan dalam riwayat percakapan (format OpenAI chat-completions).
 *
 * [images] berisi gambar dalam base64 (tanpa prefix data URI). Bila tidak kosong, `content`
 * dikirim sebagai array `text` + `image_url` agar model vision bisa melihat lampiran pengguna.
 */
data class ChatMessage(
    val role: String,
    val content: String? = null,
    val toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String? = null,
    val name: String? = null,
    val images: List<String> = emptyList(),
)

/** Permintaan model untuk memanggil sebuah tool. */
data class ToolCall(val id: String, val name: String, val arguments: String)

/** Balasan akhir dari model untuk satu putaran. */
data class LlmReply(val text: String, val toolCalls: List<ToolCall>, val finishReason: String)

data class LlmConfig(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val style: String = "openai",
    val temperature: Double = 0.2,
    val reasoningEffort: String = "medium",
    val maxTokens: Int = 16384,
)

/**
 * Klien HTTP untuk penyedia AI. Mendukung:
 *  - OpenAI-compatible (`/chat/completions`, SSE `stream=true`, `tools`, `reasoning_effort`)
 *  - Anthropic (`/messages`, SSE `content_block_delta`, `tool_use`)
 *
 * Tidak memakai refleksi atau library tambahan — hanya OkHttp + org.json agar ringan.
 */
object LlmClient {

  private val JSON = "application/json; charset=utf-8".toMediaType()

  private val http: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        // Model reasoning kadang butuh waktu lama sebelum token pertama keluar.
        .readTimeout(10, TimeUnit.MINUTES)
        .callTimeout(12, TimeUnit.MINUTES)
        .addInterceptor { chain ->
          // Coba ulang otomatis saat 429/503 (batas permintaan per menit): jeda 3,6,12,24,40 dtk atau Retry-After.
          var resp = chain.proceed(chain.request())
          var attempt = 0
          while ((resp.code == 429 || resp.code == 503) && attempt < 5 && !chain.call().isCanceled()) {
            val wait =
                resp.header("Retry-After")?.trim()?.toLongOrNull()?.coerceIn(1L, 60L)
                    ?: longArrayOf(3, 6, 12, 24, 40)[attempt]
            resp.close()
            var left = wait * 1000
            while (left > 0 && !chain.call().isCanceled()) {
              Thread.sleep(250)
              left -= 250
            }
            attempt++
            resp = chain.proceed(chain.request())
          }
          resp
        }
        .retryOnConnectionFailure(true)
        .build()
  }

  /** Error dengan pesan Indonesia yang ramah untuk UI. */
  class LlmException(message: String, val httpCode: Int = 0, val kind: Kind = Kind.UNKNOWN) :
      Exception(message) {
    enum class Kind {
      RATE_LIMIT,
      QUOTA,
      AUTH,
      NETWORK,
      MODEL_NOT_FOUND,
      BAD_REQUEST,
      SERVER,
      UNKNOWN,
    }
  }

  // ------------------------------------------------------------------ util

  private fun messagesJson(messages: List<ChatMessage>): JSONArray {
    val arr = JSONArray()
    messages.forEach { m ->
      val o = JSONObject()
      o.put("role", m.role)
      if (m.toolCallId != null) {
        o.put("tool_call_id", m.toolCallId)
        o.put("content", m.content ?: "")
      } else if (m.toolCalls.isNotEmpty()) {
        o.put("content", m.content ?: JSONObject.NULL)
        val tcs = JSONArray()
        m.toolCalls.forEach { tc ->
          tcs.put(
              JSONObject()
                  .put("id", tc.id)
                  .put("type", "function")
                  .put(
                      "function",
                      JSONObject().put("name", tc.name).put("arguments", tc.arguments.ifBlank { "{}" }),
                  )
          )
        }
        o.put("tool_calls", tcs)
      } else {
        o.put("content", m.content ?: "")
      }
      if (m.name != null) o.put("name", m.name)

      // Model vision: kirim konten sebagai array bagian teks + gambar.
      if (m.images.isNotEmpty() && m.toolCalls.isEmpty() && m.toolCallId == null) {
        val parts = JSONArray()
        val txt = m.content.orEmpty()
        if (txt.isNotBlank()) {
          parts.put(JSONObject().put("type", "text").put("text", txt))
        }
        m.images.forEach { b64 ->
          parts.put(
              JSONObject()
                  .put("type", "image_url")
                  .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64"))
          )
        }
        o.put("content", parts)
      }

      arr.put(o)
    }
    return arr
  }

  /** optString yang benar: JSON null / key hilang -> "" (bukan string "null"). */
  private fun jstr(o: JSONObject?, key: String): String {
    if (o == null || o.isNull(key)) return ""
    return o.optString(key, "")
  }

  private fun friendlyMessage(code: Int, body: String): Pair<String, LlmException.Kind> {
    val detail =
        try {
          val j = JSONObject(body)
          val e = j.optJSONObject("error")
          e?.optString("message")?.takeIf { it.isNotBlank() }
              ?: j.optString("message").takeIf { it.isNotBlank() }
              ?: j.optString("detail").takeIf { it.isNotBlank() }
              ?: body.take(300)
        } catch (t: Throwable) {
          body.take(300)
        }
    val lower = detail.lowercase()
    val kind =
        when {
          code == 401 || code == 403 || lower.contains("invalid api key") || lower.contains("unauthorized") ->
              LlmException.Kind.AUTH
          code == 404 && (lower.contains("model") || lower.contains("not found")) ->
              LlmException.Kind.MODEL_NOT_FOUND
          code == 404 -> LlmException.Kind.MODEL_NOT_FOUND
          code == 429 || lower.contains("rate limit") -> LlmException.Kind.RATE_LIMIT
          lower.contains("quota") || lower.contains("insufficient") || lower.contains("balance") || lower.contains("credit") ->
              LlmException.Kind.QUOTA
          code in 500..599 -> LlmException.Kind.SERVER
          code == 400 || code == 422 -> LlmException.Kind.BAD_REQUEST
          else -> LlmException.Kind.UNKNOWN
        }
    val human =
        when (kind) {
          LlmException.Kind.AUTH -> "API key ditolak ($code). Periksa kembali kunci di pengaturan AI Agent."
          LlmException.Kind.MODEL_NOT_FOUND -> "Model tidak ditemukan ($code). Ambil ulang daftar model lalu pilih lagi."
          LlmException.Kind.RATE_LIMIT -> "Penyedia menolak karena batas permintaan ($code) setelah dicoba ulang 5x. Alasan dari server: ${detail.take(240)}"
          LlmException.Kind.QUOTA -> "Kuota/saldo habis ($code). Pilih model gratis atau isi saldo."
          LlmException.Kind.SERVER -> "Server penyedia sedang error ($code). Coba lagi beberapa saat."
          LlmException.Kind.BAD_REQUEST -> "Permintaan ditolak ($code). $detail"
          else -> "Gagal memanggil API ($code). $detail"
        }
    return human to kind
  }

  // ------------------------------------------------------------------ OpenAI

  suspend fun openAi(
      cfg: LlmConfig,
      messages: List<ChatMessage>,
      tools: JSONArray?,
      onText: (String) -> Unit,
      onReasoning: (String) -> Unit,
  ): LlmReply {
    val url = cfg.baseUrl.trimEnd('/') + "/chat/completions"
    val body =
        JSONObject().apply {
          put("model", cfg.model)
          put("messages", messagesJson(messages))
          put("stream", true)
          put("temperature", cfg.temperature)
          if (cfg.maxTokens > 0) put("max_tokens", cfg.maxTokens)
          // Hanya kirim reasoning_effort bila model memang mendukungnya.
          if (cfg.reasoningEffort != "off" && supportsReasoning(cfg.model)) {
            put("reasoning_effort", cfg.reasoningEffort)
          }
          if (tools != null && tools.length() > 0) {
            put("tools", tools)
            put("tool_choice", "auto")
          }
        }

    val request =
        Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody(JSON))
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .header("HTTP-Referer", "https://github.com/AndroidStudioFork")
            .header("X-Title", "Android Code Studio")
            .apply { if (cfg.apiKey.isNotBlank()) header("Authorization", "Bearer ${cfg.apiKey}") }
            .build()

    var text = StringBuilder()
    var reasoning = StringBuilder()
    val calls = LinkedHashMap<Int, Triple<String, String, StringBuilder>>()
    var finish = ""

    try {
      http.newCall(request).execute().use { resp ->
        if (!resp.isSuccessful) {
          val err = resp.body?.string().orEmpty()
          val (msg, kind) = friendlyMessage(resp.code, err)
          throw LlmException(msg, resp.code, kind)
        }
        val source = resp.body?.source() ?: throw LlmException("Respons kosong dari penyedia.")
        // Deteksi respons non-SSE (penyedia yang mengabaikan stream=true).
        var sawSse = false
        while (!source.exhausted()) {
          // readUtf8Line (bukan ...Strict): aliran SSE yang berakhir tanpa newline tidak boleh melempar EOFException.
          val line = (source.readUtf8Line() ?: break).trim()
          if (line.isEmpty()) continue
          if (!line.startsWith("data:")) {
            // Kemungkinan JSON utuh (non-stream).
            if (line.startsWith("{") && !sawSse) {
              val whole = line + (if (!source.exhausted()) source.readUtf8() else "")
              return parseWholeOpenAi(whole, onText)
            }
            continue
          }
          sawSse = true
          val payload = line.removePrefix("data:").trim()
          if (payload == "[DONE]") break
          val chunk =
              try {
                JSONObject(payload)
              } catch (e: Throwable) {
                continue
              }
          val choices = chunk.optJSONArray("choices") ?: continue
          if (choices.length() == 0) continue
          val choice = choices.optJSONObject(0) ?: continue
          choice.optString("finish_reason").takeIf { it.isNotBlank() && it != "null" }?.let { finish = it }
          val delta = choice.optJSONObject("delta") ?: choice.optJSONObject("message")
          if (delta != null) {
            val c = delta.opt("content")
            if (c is String && c.isNotEmpty()) {
              text.append(c)
              onText(c)
            }
            // Beberapa penyedia mengirim "reasoning_content": null -> org.json mengubahnya jadi "null".
            val r =
                jstr(delta, "reasoning_content").ifEmpty { jstr(delta, "reasoning") }
            if (r.isNotEmpty()) {
              reasoning.append(r)
              onReasoning(r)
            }
            val tcs = delta.optJSONArray("tool_calls")
            if (tcs != null) {
              for (i in 0 until tcs.length()) {
                val tc = tcs.optJSONObject(i) ?: continue
                var idx = tc.optInt("index", i)
                val fn = tc.optJSONObject("function")
                val rawId = jstr(tc, "id")
                val id = rawId.ifBlank { "call_$idx" }
                val name = if (fn != null) jstr(fn, "name") else ""
                val argsFrag = if (fn != null) jstr(fn, "arguments") else ""
                // Gemini/OpenRouter tertentu memberi index sama (0) untuk beberapa tool call
                // berbeda; id baru berarti panggilan baru, jangan digabung ke argumen sebelumnya.
                val existing = calls[idx]
                if (existing != null && rawId.isNotBlank() && existing.first != rawId &&
                    existing.first != "call_$idx") {
                  idx = (calls.keys.maxOrNull() ?: -1) + 1
                }
                val cur = calls[idx]
                if (cur == null) {
                  calls[idx] = Triple(id, name, StringBuilder(argsFrag))
                } else {
                  if (name.isNotBlank()) {
                    calls[idx] = Triple(if (cur.first.isBlank()) id else cur.first, name, cur.third)
                  }
                  cur.third.append(argsFrag)
                }
              }
            }
          }
        }
      }
    } catch (e: LlmException) {
      throw e
    } catch (e: java.net.SocketTimeoutException) {
      throw LlmException("Waktu tunggu habis saat menghubungi penyedia. Coba lagi.", 0, LlmException.Kind.NETWORK)
    } catch (e: java.net.UnknownHostException) {
      throw LlmException("Tidak bisa menghubungi ${cfg.baseUrl}. Periksa koneksi internet.", 0, LlmException.Kind.NETWORK)
    } catch (e: javax.net.ssl.SSLException) {
      throw LlmException("Masalah TLS dengan penyedia: ${e.message}", 0, LlmException.Kind.NETWORK)
    } catch (e: Throwable) {
      throw LlmException("Gagal memanggil penyedia: ${e.javaClass.simpleName}: ${e.message}")
    }

    val toolCalls =
        calls.entries.sortedBy { it.key }.mapNotNull { (_, v) ->
          if (v.second.isBlank()) null
          else ToolCall(v.first, v.second, v.third.toString().ifBlank { "{}" })
        }

    return LlmReply(text.toString(), toolCalls, finish.ifBlank { if (toolCalls.isNotEmpty()) "tool_calls" else "stop" })
  }

  private fun parseWholeOpenAi(body: String, onText: (String) -> Unit): LlmReply {
    val j = JSONObject(body)
    val choice = j.optJSONArray("choices")?.optJSONObject(0)
    val msg = choice?.optJSONObject("message")
    val text =
        when (val c = msg?.opt("content")) {
          is String -> c
          is JSONArray ->
              (0 until c.length()).joinToString("") {
                val o = c.optJSONObject(it)
                o?.optString("text") ?: o?.optString("content") ?: ""
              }
          else -> ""
        }
    if (text.isNotEmpty()) onText(text)
    val toolCalls = ArrayList<ToolCall>()
    val tcs = msg?.optJSONArray("tool_calls")
    if (tcs != null) {
      for (i in 0 until tcs.length()) {
        val tc = tcs.optJSONObject(i) ?: continue
        val fn = tc.optJSONObject("function") ?: continue
        toolCalls.add(
            ToolCall(jstr(tc, "id").ifBlank { "call_$i" }, jstr(fn, "name"), jstr(fn, "arguments"))
        )
      }
    }
    return LlmReply(text, toolCalls, choice?.optString("finish_reason").orEmpty())
  }

  /** Beberapa model (o1/o3/gpt-5, deepseek reasoner) menerima `reasoning_effort`. */
  private fun supportsReasoning(model: String): Boolean {
    val m = model.lowercase()
    return m.startsWith("o1") ||
        m.startsWith("o3") ||
        m.startsWith("o4") ||
        m.startsWith("gpt-5") ||
        m.contains("gpt-5") ||
        m.contains("reasoner") ||
        m.contains("reasoning") ||
        m.contains("thinking") ||
        m.contains("qwq") ||
        m.contains("deepseek-r")
  }

  // ------------------------------------------------------------------ Anthropic

  suspend fun anthropic(
      cfg: LlmConfig,
      system: String,
      messages: List<ChatMessage>,
      tools: JSONArray?,
      onText: (String) -> Unit,
      onReasoning: (String) -> Unit,
  ): LlmReply {
    val url = cfg.baseUrl.trimEnd('/') + "/messages"
    val msgs = JSONArray()
    messages.forEach { m ->
      when {
        m.role == "tool" -> {
          msgs.put(
              JSONObject()
                  .put("role", "user")
                  .put(
                      "content",
                      JSONArray()
                          .put(
                              JSONObject()
                                  .put("type", "tool_result")
                                  .put("tool_use_id", m.toolCallId ?: "")
                                  .put("content", m.content ?: "")
                          )
                  )
          )
        }
        m.toolCalls.isNotEmpty() -> {
          val content = JSONArray()
          if (!m.content.isNullOrBlank()) content.put(JSONObject().put("type", "text").put("text", m.content))
          m.toolCalls.forEach { tc ->
            val input =
                try {
                  JSONObject(tc.arguments.ifBlank { "{}" })
                } catch (e: Throwable) {
                  JSONObject()
                }
            content.put(
                JSONObject()
                    .put("type", "tool_use")
                    .put("id", tc.id)
                    .put("name", tc.name)
                    .put("input", input)
            )
          }
          msgs.put(JSONObject().put("role", "assistant").put("content", content))
        }
        else -> {
          if (m.images.isNotEmpty()) {
            // Anthropic: bagian gambar memakai format source base64.
            val content = JSONArray()
            if (!m.content.isNullOrBlank()) {
              content.put(JSONObject().put("type", "text").put("text", m.content))
            }
            m.images.forEach { b64 ->
              content.put(
                  JSONObject()
                      .put("type", "image")
                      .put(
                          "source",
                          JSONObject()
                              .put("type", "base64")
                              .put("media_type", "image/jpeg")
                              .put("data", b64),
                      )
              )
            }
            msgs.put(JSONObject().put("role", m.role).put("content", content))
          } else {
            msgs.put(JSONObject().put("role", m.role).put("content", m.content ?: ""))
          }
        }
      }
    }

    val body =
        JSONObject().apply {
          put("model", cfg.model)
          put("system", system)
          put("messages", msgs)
          put("max_tokens", if (cfg.maxTokens > 0) cfg.maxTokens else 16384)
          put("stream", true)
          put("temperature", cfg.temperature)
          if (tools != null && tools.length() > 0) {
            // Konversi skema OpenAI -> Anthropic.
            val anthTools = JSONArray()
            for (i in 0 until tools.length()) {
              val t = tools.optJSONObject(i)?.optJSONObject("function") ?: continue
              anthTools.put(
                  JSONObject()
                      .put("name", t.optString("name"))
                      .put("description", t.optString("description"))
                      .put("input_schema", t.optJSONObject("parameters") ?: JSONObject().put("type", "object"))
              )
            }
            put("tools", anthTools)
          }
        }

    val request =
        Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody(JSON))
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .header("anthropic-version", "2023-06-01")
            .apply { if (cfg.apiKey.isNotBlank()) header("x-api-key", cfg.apiKey) }
            .build()

    val text = StringBuilder()
    val calls = ArrayList<ToolCall>()
    var currentToolId = ""
    var currentToolName = ""
    val currentToolArgs = StringBuilder()
    var finish = ""

    try {
      http.newCall(request).execute().use { resp ->
        if (!resp.isSuccessful) {
          val err = resp.body?.string().orEmpty()
          val (msg, kind) = friendlyMessage(resp.code, err)
          throw LlmException(msg, resp.code, kind)
        }
        val source = resp.body?.source() ?: throw LlmException("Respons kosong dari Anthropic.")
        while (!source.exhausted()) {
          val line = (source.readUtf8Line() ?: break).trim()
          if (!line.startsWith("data:")) continue
          val payload = line.removePrefix("data:").trim()
          val ev =
              try {
                JSONObject(payload)
              } catch (e: Throwable) {
                continue
              }
          when (ev.optString("type")) {
            "content_block_start" -> {
              val block = ev.optJSONObject("content_block")
              if (block?.optString("type") == "tool_use") {
                currentToolId = block.optString("id")
                currentToolName = block.optString("name")
                currentToolArgs.setLength(0)
              }
            }
            "content_block_delta" -> {
              val delta = ev.optJSONObject("delta") ?: continue
              when (delta.optString("type")) {
                "text_delta" -> {
                  val t = delta.optString("text")
                  if (t.isNotEmpty()) {
                    text.append(t)
                    onText(t)
                  }
                }
                "thinking_delta" -> {
                  val t = delta.optString("thinking")
                  if (t.isNotEmpty()) onReasoning(t)
                }
                "input_json_delta" -> currentToolArgs.append(delta.optString("partial_json"))
              }
            }
            "content_block_stop" -> {
              if (currentToolName.isNotBlank()) {
                calls.add(ToolCall(currentToolId, currentToolName, currentToolArgs.toString().ifBlank { "{}" }))
                currentToolName = ""
                currentToolId = ""
                currentToolArgs.setLength(0)
              }
            }
            "message_delta" -> {
              finish = ev.optJSONObject("delta")?.optString("stop_reason").orEmpty()
            }
            "error" -> {
              val m = ev.optJSONObject("error")?.optString("message").orEmpty()
              throw LlmException("Anthropic error: $m")
            }
          }
        }
      }
    } catch (e: LlmException) {
      throw e
    } catch (e: java.net.SocketTimeoutException) {
      throw LlmException("Waktu tunggu habis saat menghubungi Anthropic.", 0, LlmException.Kind.NETWORK)
    } catch (e: Throwable) {
      throw LlmException("Gagal memanggil Anthropic: ${e.javaClass.simpleName}: ${e.message}")
    }

    return LlmReply(text.toString(), calls, finish.ifBlank { if (calls.isNotEmpty()) "tool_use" else "end_turn" })
  }
}
