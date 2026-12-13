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

package com.tom.rv2ide.activities

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.tom.rv2ide.R
import com.tom.rv2ide.artificial.engine.AgentConfigCheck
import com.tom.rv2ide.artificial.engine.AgentEvent
import com.tom.rv2ide.artificial.engine.AgentMessageAdapter
import com.tom.rv2ide.artificial.engine.AgentRuntime
import com.tom.rv2ide.artificial.engine.AgentSession
import com.tom.rv2ide.artificial.engine.AgentSessionStore
import com.tom.rv2ide.artificial.engine.ChatRow
import com.tom.rv2ide.artificial.engine.ReasoningEffort
import com.tom.rv2ide.artificial.engine.Step
import com.tom.rv2ide.utils.Environment
import com.tom.rv2ide.utils.ProjectHelper
import io.noties.markwon.Markwon
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.linkify.LinkifyPlugin
import java.io.File
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Layar chat AI Agent penuh.
 *
 * Activity ini hanya "menonton" [AgentRuntime]. Pekerjaan agen berjalan di scope singleton, jadi
 * menutup layar ini (tombol back) tidak menghentikan sesi — buka lagi dan percakapan tetap di sana.
 */
class AgentChatActivity : AppCompatActivity() {

  companion object {
    const val EXTRA_SESSION_ID = "agent_session_id"
    const val EXTRA_PROJECT_ROOT = "agent_project_root"

    fun intent(context: Context, projectRoot: File?, sessionId: String? = null): Intent =
        Intent(context, AgentChatActivity::class.java).apply {
          if (projectRoot != null) putExtra(EXTRA_PROJECT_ROOT, projectRoot.absolutePath)
          if (sessionId != null) putExtra(EXTRA_SESSION_ID, sessionId)
        }
  }

  private lateinit var list: RecyclerView
  private lateinit var adapter: AgentMessageAdapter
  private lateinit var emptyState: View
  private lateinit var input: EditText
  private lateinit var sendButton: ImageButton
  private lateinit var progress: LinearProgressIndicator
  private lateinit var subtitle: TextView
  private lateinit var title: TextView
  private lateinit var modelChip: TextView
  private lateinit var effortChip: TextView
  private lateinit var suggestionGroup: ChipGroup
  private lateinit var markwon: Markwon

  private var session: AgentSession? = null

  /** Teks yang sedang di-stream per giliran (belum masuk step). */
  private val liveText = HashMap<Int, StringBuilder>()

  private val liveReasoning = HashMap<Int, StringBuilder>()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.activity_agent_chat)

    markwon = buildMarkwon()
    bindViews()
    setupList()
    setupComposer()
    setupChips()

    val root = resolveProjectRoot()
    val id = intent.getStringExtra(EXTRA_SESSION_ID)
    val s =
        (if (id != null) AgentRuntime.loadSession(this, id) else null)
            ?: AgentRuntime.openSession(this, root)
    session = s
    refreshChips()
    rebuildRows(scrollToEnd = true)

    observeRuntime()
    updateEmptyState()
  }

  // ------------------------------------------------------------------ view

  private fun buildMarkwon(): Markwon =
      Markwon.builder(this)
          .usePlugin(LinkifyPlugin.create())
          .usePlugin(StrikethroughPlugin.create())
          .build()

  private fun bindViews() {
    list = findViewById(R.id.messageList)
    emptyState = findViewById(R.id.emptyState)
    input = findViewById(R.id.input)
    sendButton = findViewById(R.id.sendButton)
    progress = findViewById(R.id.topProgress)
    subtitle = findViewById(R.id.subtitleText)
    title = findViewById(R.id.titleText)
    modelChip = findViewById(R.id.modelChip)
    effortChip = findViewById(R.id.effortChip)
    suggestionGroup = findViewById(R.id.suggestionGroup)

    findViewById<View>(R.id.backButton).setOnClickListener { finish() }
    findViewById<View>(R.id.settingsButton).setOnClickListener { openSettings() }
    findViewById<View>(R.id.newChatButton).setOnClickListener { startNewSession() }
    findViewById<View>(R.id.sessionButton).setOnClickListener { showSessions() }
  }

  private fun setupList() {
    adapter =
        AgentMessageAdapter(
            markwon,
            onOpenFile = { path, line -> openFile(path, line) },
            onCopy = { text -> copy(text) },
        )
    list.layoutManager = LinearLayoutManager(this)
    list.adapter = adapter
    list.itemAnimator = null // animasi masuk diatur per-baris agar streaming tetap mulus
  }

  private fun setupComposer() {
    input.setOnEditorActionListener { _, actionId, _ ->
      if (actionId == EditorInfo.IME_ACTION_SEND) {
        send()
        true
      } else false
    }
    sendButton.setOnClickListener {
      if (isRunning()) AgentRuntime.cancel() else send()
    }
  }

  private fun setupChips() {
    val suggestions =
        listOf(
            R.string.ai_chat_empty_tip_1 to "Cari sumber error di proyek ini dan tunjukkan berkas serta barisnya.",
            R.string.ai_chat_empty_tip_2 to "Buat fitur baru: ",
            R.string.ai_chat_empty_tip_3 to "Rapikan UI layar utama agar terlihat modern.",
            R.string.ai_chat_empty_tip_4 to "Audit proyek ini: cek error kompilasi, dependensi, dan struktur.",
        )
    suggestionGroup.removeAllViews()
    suggestions.forEach { (labelRes, prompt) ->
      val chip = Chip(this)
      chip.text = getString(labelRes)
      chip.isCheckable = false
      chip.setOnClickListener {
        input.setText(prompt)
        input.setSelection(input.text.length)
        input.requestFocus()
      }
      suggestionGroup.addView(chip)
    }
    modelChip.setOnClickListener { openSettings() }
    effortChip.setOnClickListener { cycleEffort() }
  }

  // ------------------------------------------------------------------ proyek & sesi

  private fun resolveProjectRoot(): File {
    val fromIntent = intent.getStringExtra(EXTRA_PROJECT_ROOT)?.takeIf { it.isNotBlank() }?.let { File(it) }
    if (fromIntent != null && fromIntent.exists()) return fromIntent
    session?.projectRoot?.takeIf { it.isNotBlank() }?.let { p -> File(p).takeIf { it.exists() }?.let { return it } }
    val fromIde = try {
      ProjectHelper.getProjectRoot()
    } catch (e: Throwable) {
      null
    }
    if (fromIde != null && fromIde.exists()) return fromIde
    val projects = Environment.PROJECTS_DIR
    val first =
        projects?.listFiles()?.firstOrNull {
          it.isDirectory && (File(it, "settings.gradle").exists() || File(it, "settings.gradle.kts").exists() || File(it, "build.gradle").exists())
        }
    return first ?: projects ?: filesDir
  }

  private fun startNewSession() {
    val root = resolveProjectRoot()
    val s = AgentRuntime.openSession(this, root)
    // openSession mengembalikan sesi lama untuk root yang sama; paksa sesi baru.
    val fresh =
        AgentSession(
            id = AgentSessionStore.newId(),
            title = "Sesi ${root.name}",
            projectRoot = root.absolutePath,
            providerId = s.providerId,
            model = s.model,
        )
    session = fresh
    liveText.clear()
    liveReasoning.clear()
    rebuildRows(scrollToEnd = true)
    updateEmptyState()
    updateHeader()
  }

  private fun showSessions() {
    val sessions = AgentRuntime.sessions(this)
    if (sessions.isEmpty()) {
      toast(getString(R.string.ai_chat_sessions))
      return
    }
    val labels = sessions.map { s ->
      val whenText = android.text.format.DateUtils.getRelativeTimeSpanString(s.updatedAt).toString()
      "${s.title} · $whenText"
    }.toTypedArray()

    com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
        .setTitle(R.string.ai_chat_sessions)
        .setItems(labels) { _, which ->
          val picked = sessions[which]
          AgentRuntime.loadSession(this, picked.id)?.let {
            session = it
            liveText.clear()
            liveReasoning.clear()
            rebuildRows(scrollToEnd = true)
            updateEmptyState()
            updateHeader()
          }
        }
        .setNeutralButton(R.string.ai_chat_delete_session) { _, _ -> showDeleteSessionDialog(sessions) }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
  }

  private fun showDeleteSessionDialog(sessions: List<AgentSession>) {
    val labels = sessions.map { it.title }.toTypedArray()
    com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
        .setTitle(R.string.ai_chat_delete_session)
        .setItems(labels) { _, which ->
          AgentRuntime.deleteSession(this, sessions[which].id)
          toast(getString(R.string.ai_chat_session_deleted))
          if (session?.id == sessions[which].id) startNewSession()
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
  }

  private fun openSettings() {
    try {
      startActivity(Intent(this, AgentSettingsActivity::class.java))
    } catch (e: Throwable) {
      toast(e.message ?: "Gagal membuka pengaturan AI")
    }
  }

  // ------------------------------------------------------------------ aksi

  private fun isRunning(): Boolean = session?.let { AgentRuntime.isRunning(it.id) } == true

  private fun send() {
    val text = input.text?.toString()?.trim().orEmpty()
    if (text.isEmpty()) return
    val s = session ?: return

    val readiness = AgentConfigCheck.check(this)
    if (!readiness.ready) {
      toast(readiness.hint)
      openSettings()
      return
    }

    input.setText("")
    liveText.clear()
    liveReasoning.clear()
    AgentRuntime.send(this, s, text)
    rebuildRows(scrollToEnd = true)
    updateEmptyState()
    refreshRunningUi()
  }

  private fun cycleEffort() {
    val current = ReasoningEffort.current()
    val next =
        when (current) {
          ReasoningEffort.OFF -> ReasoningEffort.LOW
          ReasoningEffort.LOW -> ReasoningEffort.MEDIUM
          ReasoningEffort.MEDIUM -> ReasoningEffort.HIGH
          else -> ReasoningEffort.OFF
        }
    ReasoningEffort.set(next)
    refreshChips()
    toast(getString(R.string.ai_settings_reasoning) + ": " + ReasoningEffort.label(next))
  }

  private fun openFile(path: String, line: Int) {
    val file = File(path).let { if (it.isAbsolute) it else File(session?.projectRoot ?: "", path) }
    if (!file.exists()) {
      toast("Berkas tidak ditemukan: ${file.name}")
      return
    }
    try {
      // Buka editor proyek pada berkas & baris yang dimaksud.
      // Tanpa NEW_TASK agar editor bergabung ke task IDE yang sudah terbuka,
      // dan EditorHandlerActivity.onStart() membaca extra ini untuk memilih baris.
      val intent =
          Intent(this, Class.forName("com.tom.rv2ide.activities.editor.EditorActivityKt")).apply {
            putExtra("agent_open_file", file.absolutePath)
            putExtra("agent_open_line", line)
          }
      startActivity(intent)
    } catch (e: Throwable) {
      toast("Tidak bisa membuka editor: ${e.message}")
    }
  }

  private fun copy(text: String) {
    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("ai", text))
    toast(getString(R.string.ai_chat_copied))
  }

  // ------------------------------------------------------------------ runtime

  private fun observeRuntime() {
    lifecycleScope.launch {
      repeatOnLifecycle(Lifecycle.State.STARTED) {
        launch {
          AgentRuntime.events.collectLatest { event ->
            when (event) {
              is AgentEvent.Started -> {
                if (event.sessionId == session?.id) refreshRunningUi()
              }
              is AgentEvent.Delta -> {
                if (event.sessionId != session?.id) return@collectLatest
                val ti = event.turnIndex
                val buf = liveText.getOrPut(ti) { StringBuilder() }
                buf.append(event.text)
                streamUpdate(ti)
              }
              is AgentEvent.Reasoning -> {
                if (event.sessionId != session?.id) return@collectLatest
                val buf = liveReasoning.getOrPut(event.turnIndex) { StringBuilder() }
                buf.append(event.text)
                streamUpdate(event.turnIndex)
              }
              is AgentEvent.ToolStarted,
              is AgentEvent.ToolFinished,
              is AgentEvent.FileChanged -> {
                rebuildRows(scrollToEnd = isAtBottom())
                refreshRunningUi()
              }
              is AgentEvent.Finished -> {
                if (event.sessionId != session?.id) return@collectLatest
                liveText.clear()
                liveReasoning.clear()
                rebuildRows(scrollToEnd = true)
                refreshRunningUi()
                if (!event.error.isNullOrBlank()) toast(event.error)
              }
              is AgentEvent.StateChanged -> {}
            }
          }
        }
        launch {
          AgentRuntime.running.collectLatest { refreshRunningUi() }
        }
      }
    }
  }

  /** Update hanya baris streaming supaya tidak flicker dan hemat CPU. */
  private fun streamUpdate(turnIndex: Int) {
    val rows = buildRows()
    val target = rows.firstOrNull { it.streaming }
    if (target == null) {
      rebuildRows(scrollToEnd = isAtBottom())
      return
    }
    adapter.submitList(rows) {
      val idx = rows.indexOfFirst { it.id == target.id }
      if (idx >= 0 && isAtBottom()) list.scrollToPosition(rows.size - 1)
    }
  }

  private fun isAtBottom(): Boolean {
    val lm = list.layoutManager as? LinearLayoutManager ?: return true
    return lm.findLastCompletelyVisibleItemPosition() >= adapter.itemCount - 2
  }

  // ------------------------------------------------------------------ render

  private fun rebuildRows(scrollToEnd: Boolean = false) {
    val rows = buildRows()
    adapter.submitList(rows) {
      if (scrollToEnd && rows.isNotEmpty()) list.scrollToPosition(rows.size - 1)
    }
    updateHeader()
  }

  private fun buildRows(): List<ChatRow> {
    val s = session ?: return emptyList()
    val rows = ArrayList<ChatRow>()

    s.turns.forEachIndexed { ti, turn ->
      rows.add(ChatRow(id = "u$ti", kind = ChatRow.Kind.USER, text = turn.user))

      // Gabungkan hasil tool: TOOL_CALL diikuti TOOL_RESULT dengan nama yang sama.
      var j = 0
      while (j < turn.steps.size) {
        val step = turn.steps[j]
        when (step.kind) {
          Step.Kind.TEXT ->
              rows.add(ChatRow(id = "t$ti-$j", kind = ChatRow.Kind.TEXT, text = step.text))
          Step.Kind.ERROR ->
              rows.add(ChatRow(id = "e$ti-$j", kind = ChatRow.Kind.ERROR, text = step.text))
          Step.Kind.TOOL_CALL -> {
            val result =
                turn.steps.drop(j + 1).firstOrNull {
                  it.kind == Step.Kind.TOOL_RESULT && it.toolName == step.toolName
                }
            rows.add(
                ChatRow(
                    id = "c$ti-$j",
                    kind = ChatRow.Kind.TOOL,
                    text = result?.text.orEmpty(),
                    toolName = step.toolName,
                    toolArgs = step.toolArgs,
                    toolOk = result?.toolOk ?: true,
                    streaming = result == null,
                )
            )
            if (result != null) {
              // lewati hasil yang sudah dipakai
              val idx = turn.steps.indexOf(result)
              if (idx > j) j = idx
            }
          }
          Step.Kind.TOOL_RESULT -> {
            // hasil tanpa panggilan (mis. konfirmasi izin): tampilkan sebagai kartu tool
            rows.add(
                ChatRow(
                    id = "c$ti-$j",
                    kind = ChatRow.Kind.TOOL,
                    text = step.text,
                    toolName = step.toolName,
                    toolOk = step.toolOk,
                    streaming = false,
                )
            )
          }
        }
        j++
      }

      val live = liveText[ti]?.toString().orEmpty()
      val reasoning = liveReasoning[ti]?.toString().orEmpty()

      if (reasoning.isNotBlank()) {
        rows.add(ChatRow(id = "r$ti", kind = ChatRow.Kind.REASONING, text = reasoning))
      }
      if (live.isNotBlank()) {
        // Sembunyikan bila teks sudah masuk ke step (round sudah selesai).
        val inSteps = turn.steps.any { it.kind == Step.Kind.TEXT && it.text.contains(live.trim()) }
        if (!inSteps) {
          rows.add(ChatRow(id = "l$ti", kind = ChatRow.Kind.TEXT, text = live, streaming = true))
        } else {
          liveText.remove(ti)
        }
      }
    }
    return rows
  }

  private fun updateEmptyState() {
    val s = session
    val empty = s == null || s.turns.isEmpty()
    emptyState.visibility = if (empty) View.VISIBLE else View.GONE
    list.visibility = if (empty) View.GONE else View.VISIBLE
  }

  private fun updateHeader() {
    val s = session ?: return
    title.text = s.title
    val readiness = AgentConfigCheck.check(this)
    subtitle.text =
        if (readiness.ready) "${readiness.providerName} · ${readiness.model}"
        else getString(R.string.ai_chat_no_provider)
  }

  private fun refreshChips() {
    val readiness = AgentConfigCheck.check(this)
    modelChip.text =
        if (readiness.ready) "${readiness.providerName} · ${readiness.model}".take(46)
        else getString(R.string.ai_chat_no_provider)
    effortChip.text = "${getString(R.string.ai_chat_reasoning_effort)}: ${ReasoningEffort.label(ReasoningEffort.current())}"
    updateHeader()
  }

  private fun refreshRunningUi() {
    val running = isRunning()
    progress.visibility = if (running) View.VISIBLE else View.GONE
    sendButton.setImageResource(if (running) R.drawable.ic_ai_stop else R.drawable.ic_send)
    sendButton.contentDescription = getString(if (running) R.string.ai_chat_stop else R.string.ai_chat_send)
    if (running && progress.isIndeterminate.not()) progress.isIndeterminate = true
  }

  override fun onResume() {
    super.onResume()
    refreshChips()
    rebuildRows(scrollToEnd = true)
    refreshRunningUi()
  }

  private fun toast(msg: String) {
    if (msg.isNotBlank()) {
      android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()
    }
  }
}
