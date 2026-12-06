package com.tom.rv2ide.artificial.agents.custom

import android.content.Context
import com.tom.rv2ide.artificial.agents.AIAgent
import com.tom.rv2ide.artificial.agents.AIAgentRegistry
import java.net.HttpURLConnection
import java.net.URL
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

object CustomProviders {

  private const val KEY = "ai_custom_providers"

  private fun prefs() = com.tom.rv2ide.preferences.internal.prefManager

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
          Triple("Ollama", "http://127.0.0.1:11434/v1", "openai"),
          Triple("LM Studio", "http://127.0.0.1:1234/v1", "openai"),
      )

  fun all(): List<CustomProvider> {
    val raw = try { prefs().getString(KEY, "") } catch (e: Throwable) { "" }
    if (raw.isNullOrBlank()) return emptyList()
    return try {
      val arr = JSONArray(raw)
      (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        val ms = o.optJSONArray("models")
        CustomProvider(
            o.getString("id"), o.optString("name"), o.optString("baseUrl"), o.optString("apiKey"), o.optString("style", "openai"),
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
      arr.put(JSONObject().put("id", it.id).put("name", it.name).put("baseUrl", it.baseUrl).put("apiKey", it.apiKey).put("style", it.style).put("models", JSONArray(it.models)))
    }
    prefs().putString(KEY, arr.toString())
  }

  fun find(id: String): CustomProvider? = all().firstOrNull { it.id == id }

  fun idFor(name: String): String = "custom_" + name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "provider" }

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

          override fun hasValidApiKey(): Boolean = find(id) != null

          override fun getApiKey(): String? = find(id)?.apiKey?.ifBlank { "none" } ?: "none"
        },
    )
  }

  /** Mengirim satu pesan kecil ke model untuk menguji endpoint, kunci, dan model. Mengembalikan balasan atau melempar error. */
  fun testChat(p: CustomProvider, model: String): String {
    val anth = p.style == "anthropic"
    val url = p.baseUrl.trimEnd('/') + if (anth) "/messages" else "/chat/completions"
    val c = URL(url).openConnection() as HttpURLConnection
    c.requestMethod = "POST"
    c.connectTimeout = 20000
    c.readTimeout = 120000
    c.doOutput = true
    c.setRequestProperty("Content-Type", "application/json")
    if (anth) {
      c.setRequestProperty("x-api-key", p.apiKey)
      c.setRequestProperty("anthropic-version", "2023-06-01")
    } else if (p.apiKey.isNotBlank()) {
      c.setRequestProperty("Authorization", "Bearer ${p.apiKey}")
    }
    val body = JSONObject().put("model", model).put("max_tokens", 64)
    body.put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "Balas satu kata saja: OK")))
    c.outputStream.use { it.write(body.toString().toByteArray()) }
    val code = c.responseCode
    val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
    if (code !in 200..299) {
      val msg = try { JSONObject(text).optJSONObject("error")?.optString("message") ?: text.take(300) } catch (e: Throwable) { text.take(300) }
      throw java.io.IOException("HTTP $code: $msg")
    }
    val j = JSONObject(text)
    return if (anth) j.optJSONArray("content")?.optJSONObject(0)?.optString("text").orEmpty()
    else {
      val m = j.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
      (m?.optString("content").orEmpty()).ifBlank { m?.optString("reasoning_content").orEmpty() }
    }
  }

  /** Mengambil daftar model dari {baseUrl}/models, sesuai gaya API penyedia. */
  fun fetchModels(p: CustomProvider): List<String> {
    val url = p.baseUrl.trimEnd('/') + "/models"
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = 15000
    c.readTimeout = 30000
    c.setRequestProperty("Accept", "application/json")
    if (p.style == "anthropic") {
      c.setRequestProperty("x-api-key", p.apiKey)
      c.setRequestProperty("anthropic-version", "2023-06-01")
    } else if (p.apiKey.isNotBlank()) {
      c.setRequestProperty("Authorization", "Bearer ${p.apiKey}")
    }
    val code = c.responseCode
    val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
    if (code !in 200..299) {
      val msg = try { JSONObject(body).optJSONObject("error")?.optString("message") ?: body.take(200) } catch (e: Throwable) { body.take(200) }
      throw java.io.IOException("HTTP $code: $msg")
    }
    val out = ArrayList<String>()
    val trimmed = body.trim()
    val arr: JSONArray? =
        if (trimmed.startsWith("[")) JSONArray(trimmed)
        else {
          val o = JSONObject(trimmed)
          o.optJSONArray("data") ?: o.optJSONArray("models")
        }
    if (arr != null) {
      for (i in 0 until arr.length()) {
        val e = arr.opt(i)
        if (e is JSONObject) {
          val id = e.optString("id").ifEmpty { e.optString("name").removePrefix("models/") }
          if (id.isNotEmpty()) out.add(id)
        } else if (e is String) out.add(e)
      }
    }
    return out.distinct().sorted()
  }
}
