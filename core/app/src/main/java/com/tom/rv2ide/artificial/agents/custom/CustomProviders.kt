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

package com.tom.rv2ide.artificial.agents.custom

import android.content.Context
import com.tom.rv2ide.artificial.agents.AIAgent
import com.tom.rv2ide.artificial.agents.AIAgentRegistry
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** Penyedia AI buatan pengguna: nama, base URL (berakhiran /v1), API key, gaya API, dan daftar model. */
class CustomProvider(
    val id: String,
    var name: String,
    var baseUrl: String,
    var apiKey: String,
    var style: String, // "openai" atau "anthropic"
    var models: MutableList<String>,
)

/** Satu model beserta metadata ringan untuk ditampilkan di pemilih model. */
data class ModelInfo(
    val id: String,
    val label: String = id,
    val free: Boolean = false,
    val contextLength: Int = 0,
)

object CustomProviders {

  private const val KEY = "ai_custom_providers"

  private fun prefs() = com.tom.rv2ide.preferences.internal.prefManager

  private val http: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(150, TimeUnit.SECONDS)
        .build()
  }

  private val JSON = "application/json; charset=utf-8".toMediaType()

  /** Preset yang umum. Base URL penyedia lain (tokenharbor, apiqik, dll.) diisi sendiri sesuai dokumennya. */
  val presets: List<Triple<String, String, String>> =
      listOf(
          Triple("OpenRouter", "https://openrouter.ai/api/v1", "openai"),
          Triple("OpenAI", "https://api.openai.com/v1", "openai"),
          Triple("Anthropic", "https://api.anthropic.com/v1", "anthropic"),
          Triple("Gemini (OpenAI)", "https://generativelanguage.googleapis.com/v1beta/openai", "openai"),
          Triple("DeepSeek", "https://api.deepseek.com/v1", "openai"),
          Triple("Groq", "https://api.groq.com/openai/v1", "openai"),
          Triple("Mistral", "https://api.mistral.ai/v1", "openai"),
          Triple("xAI Grok", "https://api.x.ai/v1", "openai"),
          Triple("Together", "https://api.together.xyz/v1", "openai"),
          Triple("TokenHarbor", "https://api.tokenharbor.ai/v1", "openai"),
          Triple("Ollama", "http://127.0.0.1:11434/v1", "openai"),
          Triple("LM Studio", "http://127.0.0.1:1234/v1", "openai"),
      )

  fun all(): List<CustomProvider> {
    val raw =
        try {
          prefs().getString(KEY, "")
        } catch (e: Throwable) {
          ""
        }
    if (raw.isNullOrBlank()) return emptyList()
    return try {
      val arr = JSONArray(raw)
      (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        val ms = o.optJSONArray("models")
        CustomProvider(
            o.getString("id"),
            o.optString("name"),
            o.optString("baseUrl"),
            o.optString("apiKey"),
            o.optString("style", "openai"),
            (0 until (ms?.length() ?: 0)).map { ms!!.getString(it) }.toMutableList(),
        )
      }
    } catch (e: Throwable) {
      emptyList()
    }
  }

  private fun persist(list: List<CustomProvider>) {
    val arr = JSONArray()
    list.forEach {
      arr.put(
          JSONObject()
              .put("id", it.id)
              .put("name", it.name)
              .put("baseUrl", it.baseUrl)
              .put("apiKey", it.apiKey)
              .put("style", it.style)
              .put("models", JSONArray(it.models))
      )
    }
    prefs().putString(KEY, arr.toString())
  }

  fun find(id: String): CustomProvider? = all().firstOrNull { it.id == id }

  fun idFor(name: String): String =
      "custom_" + name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "provider" }

  fun modelsOf(id: String): Array<String> = find(id)?.models?.map { "$id/$it" }?.toTypedArray() ?: emptyArray()

  fun allModelNames(): Array<String> = all().flatMap { p -> p.models.map { "${p.id}/$it" } }.toTypedArray()

  fun upsert(p: CustomProvider) {
    val list = all().toMutableList()
    val i = list.indexOfFirst { it.id == p.id }
    if (i >= 0) list[i] = p else list.add(p)
    persist(list)
    register(p)
  }

  fun remove(id: String) {
    persist(all().filter { it.id != id })
    AIAgentRegistry.unregister(id)
  }

  fun registerAll() {
    all().forEach { register(it) }
  }

  /** Mendaftarkan penyedia ke registry agen agar muncul di pilihan penyedia seperti bawaan. */
  fun register(p: CustomProvider) {
    val id = p.id
    AIAgentRegistry.register(
        id,
        object : AIAgentRegistry.AgentFactory {
          override fun create(context: Context): AIAgent {
            val cfg = find(id) ?: p
            return if (cfg.style == "anthropic") CustomAnthropicAgent(cfg) else CustomAgent(cfg)
          }

          // Penyedia kustom juga harus benar-benar punya kunci (kecuali server lokal seperti Ollama).
          override fun hasValidApiKey(): Boolean {
            val cfg = find(id) ?: return false
            if (cfg.baseUrl.isBlank()) return false
            val local = cfg.baseUrl.contains("127.0.0.1") || cfg.baseUrl.contains("localhost")
            return cfg.apiKey.isNotBlank() || local
          }

          override fun getApiKey(): String? = find(id)?.apiKey?.ifBlank { "none" } ?: "none"
        },
    )
  }

  // ------------------------------------------------------------------ jaringan

  private fun requestBuilder(url: String, p: CustomProvider): Request.Builder =
      Request.Builder().url(url).apply {
        if (p.style == "anthropic") {
          header("x-api-key", p.apiKey)
          header("anthropic-version", "2023-06-01")
        } else if (p.apiKey.isNotBlank()) {
          header("Authorization", "Bearer ${p.apiKey}")
        }
        header("Accept", "application/json")
        header("HTTP-Referer", "https://github.com/AndroidStudioFork")
        header("X-Title", "Android Code Studio")
      }

  private fun errorText(code: Int, body: String): String {
    val detail =
        try {
          val j = JSONObject(body)
          j.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
              ?: j.optString("message").takeIf { it.isNotBlank() }
              ?: body.take(300)
        } catch (e: Throwable) {
          body.take(300)
        }
    val hint =
        when {
          code == 401 || code == 403 -> "Periksa API key."
          code == 404 -> "Base URL salah atau /models tidak tersedia. Pastikan berakhiran /v1."
          code == 429 -> "Rate limit / kuota."
          else -> ""
        }
    return "HTTP $code: $detail${if (hint.isNotEmpty()) " — $hint" else ""}"
  }

  /** Mengirim satu pesan kecil ke model untuk menguji endpoint, kunci, dan model. Mengembalikan balasan atau melempar error. */
  fun testChat(p: CustomProvider, model: String): String {
    val anth = p.style == "anthropic"
    val url = p.baseUrl.trimEnd('/') + if (anth) "/messages" else "/chat/completions"
    val body =
        JSONObject()
            .put("model", model)
            .put("max_tokens", 64)
            .put(
                "messages",
                JSONArray().put(JSONObject().put("role", "user").put("content", "Balas satu kata saja: OK")),
            )
    val req = requestBuilder(url, p).post(body.toString().toRequestBody(JSON)).build()
    http.newCall(req).execute().use { resp ->
      val text = resp.body?.string().orEmpty()
      if (!resp.isSuccessful) throw java.io.IOException(errorText(resp.code, text))
      val j = JSONObject(text)
      return if (anth) {
        val content = j.optJSONArray("content")
        buildString {
          if (content != null) {
            for (i in 0 until content.length()) {
              val b = content.optJSONObject(i) ?: continue
              if (b.optString("type") == "text") append(b.optString("text"))
            }
          }
        }.ifBlank { "OK (balasan kosong)" }
      } else {
        val m = j.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
        m?.optString("content").orEmpty().ifBlank { m?.optString("reasoning_content").orEmpty() }
            .ifBlank { "OK (balasan kosong)" }
      }
    }
  }

  /** Mengambil daftar model dari {baseUrl}/models, sesuai gaya API penyedia. */
  fun fetchModels(p: CustomProvider): List<String> = fetchModelInfos(p).map { it.id }

  /**
   * Ambil daftar model + metadata (gratis, panjang konteks) untuk pemilih model.
   *
   * OpenRouter menyertakan `pricing.prompt == "0"` untuk model gratis dan `context_length`.
   */
  fun fetchModelInfos(p: CustomProvider): List<ModelInfo> {
    val url = p.baseUrl.trimEnd('/') + "/models"
    val req = requestBuilder(url, p).get().build()
    val body =
        http.newCall(req).execute().use { resp ->
          val text = resp.body?.string().orEmpty()
          if (!resp.isSuccessful) throw java.io.IOException(errorText(resp.code, text))
          text
        }
    val trimmed = body.trim()
    val arr: JSONArray? =
        if (trimmed.startsWith("[")) {
          JSONArray(trimmed)
        } else {
          val o = JSONObject(trimmed)
          o.optJSONArray("data") ?: o.optJSONArray("models") ?: o.optJSONArray("results")
        }
    val out = LinkedHashMap<String, ModelInfo>()
    if (arr != null) {
      for (i in 0 until arr.length()) {
        val e = arr.opt(i)
        if (e is JSONObject) {
          val id = e.optString("id").ifEmpty { e.optString("name").removePrefix("models/") }
          if (id.isBlank()) continue
          val pricing = e.optJSONObject("pricing")
          val promptPrice = pricing?.optString("prompt").orEmpty()
          val free =
              e.optBoolean("free", false) ||
                  promptPrice == "0" ||
                  promptPrice == "0.0" ||
                  id.contains(":free") ||
                  id.contains("/free")
          val ctx =
              e.optInt("context_length", 0).takeIf { it > 0 }
                  ?: e.optInt("context_window", 0).takeIf { it > 0 }
                  ?: e.optJSONObject("top_provider")?.optInt("context_length", 0)
                  ?: 0
          val label = e.optString("name").ifBlank { id }
          out[id] = ModelInfo(id = id, label = label, free = free, contextLength = ctx)
        } else if (e is String) {
          out[e] = ModelInfo(id = e)
        }
      }
    }
    return out.values.sortedWith(compareBy({ !it.free }, { it.id }))
  }
}
