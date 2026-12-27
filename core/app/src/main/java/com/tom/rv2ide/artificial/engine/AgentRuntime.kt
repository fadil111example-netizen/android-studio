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

import android.content.Context
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Event untuk UI. UI boleh datang-pergi tanpa menghentikan agen. */
sealed class AgentEvent {
  data class Started(val sessionId: String, val turnIndex: Int) : AgentEvent()

  data class Delta(val sessionId: String, val turnIndex: Int, val text: String) : AgentEvent()

  data class Reasoning(val sessionId: String, val turnIndex: Int, val text: String) : AgentEvent()

  data class ToolStarted(
      val sessionId: String,
      val turnIndex: Int,
      val toolName: String,
      val args: String,
  ) : AgentEvent()

  data class ToolFinished(
      val sessionId: String,
      val turnIndex: Int,
      val toolName: String,
      val ok: Boolean,
      val summary: String,
  ) : AgentEvent()

  data class FileChanged(val path: String, val summary: String) : AgentEvent()

  data class Finished(val sessionId: String, val turnIndex: Int, val error: String?) : AgentEvent()

  data class StateChanged(val session: AgentSession) : AgentEvent()
}

/**
 * Runtime agen tunggal (singleton) yang hidup selama proses aplikasi.
 *
 * Karena scope-nya bukan milik Activity/Fragment, sesi tetap berjalan ketika pengguna menutup layar
 * chat dan kembali ke editor. UI baru cukup `observe` lagi untuk menyambung tampilan.
 */
object AgentRuntime {

  private val scope = CoroutineScope(
      SupervisorJob() + Dispatchers.IO.limitedParallelism(4)
  )

  private val _events =
      MutableSharedFlow<AgentEvent>(
          replay = 0,
          extraBufferCapacity = 256,
          onBufferOverflow = BufferOverflow.DROP_OLDEST,
      )
  val events: SharedFlow<AgentEvent> = _events.asSharedFlow()

  private val _running = MutableStateFlow<String?>(null)
  /** Id sesi yang sedang berjalan, atau null. */
  val running: StateFlow<String?> = _running.asStateFlow()

  private val _current = MutableStateFlow<AgentSession?>(null)
  val current: StateFlow<AgentSession?> = _current.asStateFlow()

  private var job: Job? = null
  private val locks = HashMap<String, Any>()

  // ------------------------------------------------------------------ konfigurasi

  /**
   * Baca konfigurasi penyedia aktif dari preferensi. Mengembalikan `null` bila belum ada
   * kunci/base URL yang bisa dipakai, sehingga UI bisa menampilkan panduan.
   */
  fun readConfig(ctx: Context): EngineConfig? {
    val prefs = com.tom.rv2ide.preferences.internal.prefManager
    val providerId = prefs.getString("ai_provider_name", "").ifBlank { "custom" }
    val model = prefs.getString("ai_agent_model_name", "")
    val effort = prefs.getString("ai_reasoning_effort", "medium")

    // Penyedia kustom disimpan sebagai JSON di preferensi utama.
    val custom = com.tom.rv2ide.artificial.agents.custom.CustomProviders
    val cfg = custom.find(providerId) ?: custom.all().firstOrNull()
    if (cfg != null) {
      val realModel = model.removePrefix(cfg.id + "/").ifBlank { cfg.models.firstOrNull().orEmpty() }
      return EngineConfig(
          providerId = cfg.id,
          providerName = cfg.name,
          model = realModel,
          baseUrl = cfg.baseUrl,
          apiKey = cfg.apiKey,
          style = cfg.style,
          reasoningEffort = effort,
      )
    }

    // Penyedia bawaan: ambil dari ApiKey + URL tetap.
    val keys = com.tom.rv2ide.artificial.secrets.ApiKey
    val builtin: Triple<String, String, String>? =
        when (providerId) {
          "openai" -> Triple("OpenAI", "https://api.openai.com/v1", keys.getOpenAIApiKey())
          "anthropic", "claude" -> Triple("Anthropic", "https://api.anthropic.com/v1", keys.getAnthropicApiKey())
          "deepseek" -> Triple("DeepSeek", "https://api.deepseek.com/v1", keys.getDeepseekApiKey())
          "grok" -> Triple("Grok", "https://api.x.ai/v1", keys.getGrokApiKey())
          "openrouter" -> Triple("OpenRouter", "https://openrouter.ai/api/v1", prefs.getString("ai_agent_openrouter_api_key", ""))
          "gemini" -> Triple("Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", keys.getGeminiApiKey())
          else -> null
        }
    if (builtin == null) return null
    if (builtin.third.isBlank()) return null
    val style = if (providerId == "anthropic" || providerId == "claude") "anthropic" else "openai"
    return EngineConfig(
        providerId = providerId,
        providerName = builtin.first,
        model = model.ifBlank { defaultModel(providerId) },
        baseUrl = builtin.second,
        apiKey = builtin.third,
        style = style,
        reasoningEffort = effort,
    )
  }

  private fun defaultModel(providerId: String): String =
      when (providerId) {
        "openai" -> "gpt-4o-mini"
        "anthropic", "claude" -> "claude-3-5-sonnet-latest"
        "deepseek" -> "deepseek-chat"
        "grok" -> "grok-2"
        "openrouter" -> "openrouter/auto"
        "gemini" -> "gemini-2.0-flash"
        else -> ""
      }

  // ------------------------------------------------------------------ sesi

  fun openSession(ctx: Context, projectRoot: File): AgentSession {
    val existing = _current.value
    if (existing != null && existing.projectRoot == projectRoot.absolutePath) return existing
    val id = AgentSessionStore.newId()
    val s =
        AgentSession(
            id = id,
            title = "Sesi ${projectRoot.name}",
            projectRoot = projectRoot.absolutePath,
            providerId = readConfig(ctx)?.providerId.orEmpty(),
            model = readConfig(ctx)?.model.orEmpty(),
        )
    AgentSessionStore.save(ctx, s)
    _current.value = s
    return s
  }

  /**
   * Buat sesi BARU yang benar-benar mandiri (tidak mengikuti sesi/proyek sebelumnya).
   *
   * [workspace] = folder kerja pilihan pengguna; bila null dibuatkan ruang kerja kosong khusus
   * sesi ini di `~/ai-workspaces/<id>`. Sesi lama tidak disentuh.
   */
  fun newSession(ctx: Context, workspace: File?, title: String? = null): AgentSession {
    val id = AgentSessionStore.newId()
    val root =
        workspace?.takeIf { it.isDirectory }
            ?: File(com.tom.rv2ide.utils.Environment.HOME, "ai-workspaces/$id").apply { mkdirs() }
    val cfg = readConfig(ctx)
    val s =
        AgentSession(
            id = id,
            title = title ?: "Sesi ${root.name}",
            projectRoot = root.absolutePath,
            providerId = cfg?.providerId.orEmpty(),
            model = cfg?.model.orEmpty(),
        )
    AgentSessionStore.save(ctx, s)
    _current.value = s
    return s
  }

  /** Pindahkan sesi yang ada ke folder kerja lain (mis. "buka folder/proyek untuk dianalisis"). */
  fun setWorkspace(ctx: Context, session: AgentSession, workspace: File) {
    session.projectRoot = workspace.absolutePath
    AgentSessionStore.save(ctx, session)
    _current.value = session
  }

  fun loadSession(ctx: Context, id: String): AgentSession? {
    val s = AgentSessionStore.load(ctx, id) ?: return null
    _current.value = s
    return s
  }

  fun sessions(ctx: Context): List<AgentSession> = AgentSessionStore.list(ctx)

  fun clearCurrent() {
    _current.value = null
  }

  fun deleteSession(ctx: Context, id: String) {
    AgentSessionStore.delete(ctx, id)
    if (_current.value?.id == id) _current.value = null
  }

  fun isRunning(sessionId: String): Boolean = _running.value == sessionId

  fun cancel() {
    job?.cancel()
    job = null
    _running.value = null
  }

  // ------------------------------------------------------------------ kirim pesan

  /**
   * Kirim permintaan pengguna. Aman dipanggil dari UI: seluruh kerja berat berjalan di scope
   * runtime, bukan scope lifecycle layar.
   *
   * [attachments] berisi berkas/gambar/folder/ZIP yang sudah dibaca oleh [AttachmentReader].
   */
  fun send(
      ctx: Context,
      session: AgentSession,
      userText: String,
      attachments: List<ChatAttachment> = emptyList(),
  ) {
    val appCtx = ctx.applicationContext
    val turnIndex = session.turns.size
    val turn = Turn(user = userText)
    turn.attachments.addAll(attachments)
    session.turns.add(turn)
    session.updatedAt = System.currentTimeMillis()
    _current.value = session
    AgentSessionStore.save(appCtx, session)

    job?.cancel()
    _running.value = session.id
    job =
        scope.launch {
          try {
            runTurn(appCtx, session, turnIndex)
          } catch (e: Throwable) {
            val msg = e.message ?: e.javaClass.simpleName
            turn.steps.add(Step(Step.Kind.ERROR, text = "Terjadi kesalahan: $msg"))
            _events.emit(AgentEvent.Finished(session.id, turnIndex, msg))
          } finally {
            turn.done = true
            session.updatedAt = System.currentTimeMillis()
            AgentSessionStore.save(appCtx, session)
            _current.value = session
            if (_running.value == session.id) _running.value = null
          }
        }
  }

  private suspend fun runTurn(ctx: Context, session: AgentSession, turnIndex: Int) {
    val turn = session.turns[turnIndex]
    val cfg =
        readConfig(ctx)
            ?: run {
              val msg = "Belum ada penyedia AI yang siap. Buka Pengaturan AI Agent, tambahkan endpoint (nama + base URL /v1 + API key), lalu ambil model."
              turn.steps.add(Step(Step.Kind.ERROR, text = msg))
              _events.emit(AgentEvent.Finished(session.id, turnIndex, msg))
              return
            }

    session.providerId = cfg.providerId
    session.model = cfg.model

    val root = File(session.projectRoot)
    if (!root.exists()) {
      val msg = "Folder proyek tidak ditemukan: ${session.projectRoot}"
      turn.steps.add(Step(Step.Kind.ERROR, text = msg))
      _events.emit(AgentEvent.Finished(session.id, turnIndex, msg))
      return
    }

    val perms = com.tom.rv2ide.artificial.permissions.AIPermissionManager(ctx)
    // Sesi mandiri: izin file mengikuti ruang kerja sesi ini, bukan proyek yang terbuka di editor.
    com.tom.rv2ide.artificial.permissions.AIPermissionManager.sessionWorkspace = root.absolutePath
    val executor =
        ToolExecutor(root, perms, { path, summary ->
          scope.launch { _events.emit(AgentEvent.FileChanged(path, summary)) }
        }) { name, args ->
          // Server MCP milik pengguna tetap diprioritaskan; REA dipakai bila tidak ada yang cocok.
          val fromPlugin =
              runCatching { PluginManager.route(name, args, root, perms.isShellAllowed()) }.getOrNull()
          if (fromPlugin != null) {
            fromPlugin
          } else {
            val fromUser = runCatching { McpClient.route(name, args) }.getOrNull()
            if (fromUser != null && !fromUser.startsWith("ERROR: server MCP")) fromUser
            else ReaBridge.route(name, args, root)
          }
        }

    val tools = ToolSpecs.all()
    // Tambahkan tool dari server MCP (bila ada) supaya agen bisa memakai layanan eksternal.
    try {
      val mcp = McpClient.toolSpecsForModel()
      for (i in 0 until mcp.length()) tools.put(mcp.getJSONObject(i))
    } catch (e: Throwable) {
      // Server MCP bermasalah tidak boleh menggagalkan giliran.
    }
    // Tool REA (reverse engineering) ditambahkan di atas MCP pengguna, tidak menimpanya.
    runCatching {
      val rea = ReaBridge.toolSpecs(root)
      for (i in 0 until rea.length()) tools.put(rea.getJSONObject(i))
    }
    // Tool + server MCP + skill dari plugin yang terpasang.
    runCatching {
      val plug = PluginManager.toolSpecs(root)
      for (i in 0 until plug.length()) tools.put(plug.getJSONObject(i))
    }
    val system =
        AgentPrompt.system(root, perms.isAutoApproveAll(), perms.isShellAllowed()) +
            runCatching { PluginManager.promptExtra(root) }.getOrDefault("")

    // Riwayat untuk model: hanya teks pengguna & jawaban akhir, plus ringkasan tool yang dipakai.
    val history = ArrayList<ChatMessage>()
    history.add(ChatMessage("system", system))
    for (i in 0 until turnIndex) {
      val t = session.turns[i]
      history.add(ChatMessage("user", t.user))
      val answer = t.steps.filter { it.kind == Step.Kind.TEXT }.joinToString("") { it.text }
      if (answer.isNotBlank()) history.add(ChatMessage("assistant", answer))
    }
    history.add(buildUserMessage(turn))

    _events.emit(AgentEvent.Started(session.id, turnIndex))

    val maxRounds = 32
    var round = 0

    while (round < maxRounds) {
      round++
      val collectedText = StringBuilder()
      val preToolText = StringBuilder()

      val llmCfg =
          LlmConfig(
              baseUrl = cfg.baseUrl,
              apiKey = cfg.apiKey,
              model = cfg.model,
              style = cfg.style,
              temperature = 0.2,
              reasoningEffort = cfg.reasoningEffort,
          )

      val reply =
          if (cfg.style == "anthropic") {
            LlmClient.anthropic(
                llmCfg,
                system,
                history.filter { it.role != "system" },
                tools,
                onText = { chunk ->
                  collectedText.append(chunk)
                  _events.tryEmit(AgentEvent.Delta(session.id, turnIndex, chunk))
                },
                onReasoning = { chunk ->
                  _events.tryEmit(AgentEvent.Reasoning(session.id, turnIndex, chunk))
                },
            )
          } else {
            LlmClient.openAi(
                llmCfg,
                history,
                tools,
                onText = { chunk ->
                  collectedText.append(chunk)
                  _events.tryEmit(AgentEvent.Delta(session.id, turnIndex, chunk))
                },
                onReasoning = { chunk ->
                  _events.tryEmit(AgentEvent.Reasoning(session.id, turnIndex, chunk))
                },
            )
          }

      val textSoFar = collectedText.toString()
      if (textSoFar.isNotBlank()) {
        turn.steps.add(Step(Step.Kind.TEXT, text = textSoFar))
      }

      if (reply.toolCalls.isEmpty()) {
        _events.emit(AgentEvent.Finished(session.id, turnIndex, null))
        return
      }

      // Model meminta tool: catat asisten + jalankan berurutan.
      history.add(ChatMessage("assistant", textSoFar.ifBlank { null }, toolCalls = reply.toolCalls))

      for (tc in reply.toolCalls) {
        turn.steps.add(Step(Step.Kind.TOOL_CALL, text = tc.name, toolName = tc.name, toolArgs = tc.arguments))
        _events.emit(AgentEvent.ToolStarted(session.id, turnIndex, tc.name, tc.arguments))

        // Konfirmasi bila bukan auto-approve dan tool mengubah state.
        val mutating = tc.name in setOf(ToolSpecs.WRITE_FILE, ToolSpecs.EDIT_FILE, ToolSpecs.SHELL)
        if (mutating && perms.requiresConfirmation() && !autoApproveGranted(session.id)) {
          val msg =
              "Aksi '${tc.name}' memerlukan izin. Aktifkan \"Auto izinkan semua\" di Pengaturan AI Agent, atau jalankan lagi setelah menyetujui dialog izin."
          turn.steps.add(Step(Step.Kind.TOOL_RESULT, text = msg, toolName = tc.name, toolOk = false))
          history.add(ChatMessage("tool", msg, toolCallId = tc.id, name = tc.name))
          _events.emit(AgentEvent.ToolFinished(session.id, turnIndex, tc.name, false, msg))
          continue
        }

        val args =
            try {
              JSONObject(tc.arguments.ifBlank { "{}" })
            } catch (e: Throwable) {
              JSONObject()
            }
        val result = executor.execute(tc.name, args)

        turn.steps.add(
            Step(
                Step.Kind.TOOL_RESULT,
                text = result,
                toolName = tc.name,
                toolOk = !result.startsWith("ERROR"),
            )
        )
        if (tc.name in setOf(ToolSpecs.WRITE_FILE, ToolSpecs.EDIT_FILE)) {
          // Sinkronkan judul sesi agar mudah dicari di riwayat.
          if (session.title.startsWith("Sesi ")) {
            session.title = turn.user.take(48).ifBlank { session.title }
          }
        }
        history.add(ChatMessage("tool", result, toolCallId = tc.id, name = tc.name))
        _events.emit(
            AgentEvent.ToolFinished(
                session.id,
                turnIndex,
                tc.name,
                !result.startsWith("ERROR"),
                result.lineSequence().firstOrNull().orEmpty().take(300),
            )
        )
        AgentSessionStore.save(ctx, session)
      }
    }

    val msg = "Agen berhenti setelah $maxRounds langkah untuk menghindari loop. Minta lanjutkan bila masih perlu."
    turn.steps.add(Step(Step.Kind.ERROR, text = msg))
    _events.emit(AgentEvent.Finished(session.id, turnIndex, msg))
  }

  /** Penanda bahwa pengguna sudah menyetujui semua untuk sesi ini (dipakai dialog izin). */
  private val approvedSessions = HashSet<String>()

  /**
   * Gabungkan teks pengguna dengan isi lampiran menjadi satu pesan model.
   *
   * Gambar dikirim sebagai bagian gambar (vision); berkas/ZIP/folder dikirim sebagai teks
   * berstruktur agar model bisa langsung membacanya tanpa tool tambahan.
   */
  private fun buildUserMessage(turn: Turn): ChatMessage {
    val images = turn.attachments.mapNotNull { it.imageBase64 }
    if (turn.attachments.isEmpty()) {
      return ChatMessage("user", turn.user, images = images)
    }
    val sb = StringBuilder()
    sb.appendLine(turn.user)
    sb.appendLine()
    sb.appendLine("--- LAMPIRAN DARI PENGGUNA (${turn.attachments.size}) ---")
    turn.attachments.forEach { at ->
      val label =
          when (at.kind) {
            ChatAttachment.Kind.IMAGE -> "GAMBAR"
            ChatAttachment.Kind.ARCHIVE -> "ARSIP/ZIP"
            ChatAttachment.Kind.FOLDER -> "FOLDER"
            ChatAttachment.Kind.FILE -> "BERKAS"
          }
      sb.appendLine()
      sb.appendLine("### $label: ${at.name}${if (at.sizeLabel.isNotBlank()) " (${at.sizeLabel})" else ""}")
      when {
        at.kind == ChatAttachment.Kind.IMAGE ->
            sb.appendLine("Gambar dilampirkan terpisah pada pesan ini. Lihat isinya secara visual dan jelaskan/kerjakan sesuai permintaan pengguna.")
        at.text.isNotBlank() -> sb.appendLine("```").appendLine(at.text).appendLine("```")
        else -> sb.appendLine("(isi tidak dapat dibaca)")
      }
    }
    return ChatMessage("user", sb.toString(), images = images)
  }

  fun grantForSession(sessionId: String) {
    approvedSessions.add(sessionId)
  }

  private fun autoApproveGranted(sessionId: String): Boolean = approvedSessions.contains(sessionId)
}
