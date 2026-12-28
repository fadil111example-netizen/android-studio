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
import androidx.activity.result.contract.ActivityResultContracts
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
import com.tom.rv2ide.artificial.engine.AttachmentReader
import com.tom.rv2ide.artificial.engine.ChatAttachment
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

  /** Lampiran yang menunggu dikirim bersama pesan berikutnya. */
  private val pending = mutableListOf<ChatAttachment>()
  private lateinit var attachmentBar: View
  private lateinit var attachmentList: android.widget.LinearLayout
  private lateinit var agentStatusBar: View
  private lateinit var statusText: TextView

  private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) addAttachment(uri)
  }
  private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
    if (uri != null) addAttachment(uri)
  }
  private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
    if (uri != null) addFolderAttachment(uri)
  }

  /** Teks yang sedang di-stream per giliran (belum masuk step). */
  private val liveText = HashMap<Int, StringBuilder>()

  private val liveReasoning = HashMap<Int, StringBuilder>()

  /** Throttle flush UI streaming agar gulir chat tetap mulus. */
  private val streamHandler = android.os.Handler(android.os.Looper.getMainLooper())
  private var streamFlushPending = false
  private val STREAM_FLUSH_MS = 60L

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.activity_agent_chat)

    markwon = buildMarkwon()
    bindViews()
    setupList()
    setupComposer()
    setupChips()

    // Sesi AI MANDIRI: tidak lagi otomatis mengikuti proyek yang terbuka di editor.
    //  - ada id sesi        -> lanjutkan sesi itu
    //  - ada root eksplisit -> sesi untuk folder itu (dibuka dari menu proyek)
    //  - selain itu         -> lanjutkan sesi aktif / terbaru, atau buat sesi kosong baru
    val id = intent.getStringExtra(EXTRA_SESSION_ID)
    val explicitRoot =
        intent.getStringExtra(EXTRA_PROJECT_ROOT)?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
    val s =
        (if (id != null) AgentRuntime.loadSession(this, id) else null)
            ?: (if (explicitRoot != null) AgentRuntime.openSession(this, explicitRoot) else null)
            ?: AgentRuntime.current.value
            ?: AgentRuntime.sessions(this).firstOrNull()?.let { AgentRuntime.loadSession(this, it.id) }
            ?: AgentRuntime.newSession(this, null)
    session = s
    refreshChips()
    rebuildRows(scrollToEnd = true)

    observeRuntime()
    updateEmptyState()
  }

  // ------------------------------------------------------------------ view

  /**
   * Markwon dengan plugin tabel & tasklist plus tema kode yang nyaman dibaca.
   *
   * Tema dipasang lewat [AbstractMarkwonPlugin] karena `usePlugin` hanya menerima
   * `MarkwonPlugin` (bukan `MarkwonTheme` langsung).
   */
  private fun buildMarkwon(): Markwon {
    val density = resources.displayMetrics.density
    val scaled = resources.displayMetrics.scaledDensity
    val theme =
        object : io.noties.markwon.AbstractMarkwonPlugin() {
          override fun configureTheme(builder: io.noties.markwon.core.MarkwonTheme.Builder) {
            builder
                .codeTextSize((13 * scaled).toInt())
                .codeBlockTextSize((13 * scaled).toInt())
                .codeBlockMargin((10 * density).toInt())
                .codeBackgroundColor(getColor(R.color.ai_code_bg))
                .codeBlockBackgroundColor(getColor(R.color.ai_code_bg))
                .codeTextColor(getColor(R.color.ai_code_text))
                .linkColor(getColor(R.color.ai_accent))
                .isLinkUnderlined(false)
                .blockMargin((12 * density).toInt())
                .bulletWidth((12 * density).toInt())
                .bulletListItemStrokeWidth((1 * density).toInt())
                .headingBreakHeight(0)
                .thematicBreakHeight((1 * density).toInt())
          }
        }
    return Markwon.builder(this)
        .usePlugin(LinkifyPlugin.create())
        .usePlugin(StrikethroughPlugin.create())
        .usePlugin(io.noties.markwon.ext.tables.TablePlugin.create(this))
        .usePlugin(io.noties.markwon.ext.tasklist.TaskListPlugin.create(this))
        .usePlugin(theme)
        .build()
  }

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
    attachmentBar = findViewById(R.id.attachmentBar)
    attachmentList = findViewById(R.id.attachmentList)
    agentStatusBar = findViewById(R.id.agentStatusBar)
    statusText = findViewById(R.id.statusText)

    findViewById<View>(R.id.attachButton).setOnClickListener { showAttachmentSheet() }
    findViewById<View>(R.id.stopButton).setOnClickListener { AgentRuntime.cancel() }
    findViewById<View>(R.id.backButton).setOnClickListener { finish() }
    findViewById<View>(R.id.settingsButton).setOnClickListener { openSettings() }
    findViewById<View>(R.id.newChatButton).setOnClickListener { startNewSession() }
    findViewById<View>(R.id.sessionButton).setOnClickListener { showSessions() }
    subtitle.setOnClickListener { changeWorkspace() }
  }

  private fun setupList() {
    adapter =
        AgentMessageAdapter(
            markwon,
            onOpenFile = { path, line -> openFile(path, line) },
            onCopy = { text -> copy(text) },
        )
    val lm = LinearLayoutManager(this)
    lm.isItemPrefetchEnabled = true
    lm.initialPrefetchItemCount = 6
    list.layoutManager = lm
    list.adapter = adapter
    list.itemAnimator = null // animasi masuk diatur per-baris agar streaming tetap mulus
    list.setHasFixedSize(false)
    list.setItemViewCacheSize(12)
    list.isNestedScrollingEnabled = false
    list.setRecycledViewPool(RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(ChatRow.Kind.TEXT.ordinal, 8) })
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

  // ------------------------------------------------------------------ lampiran

  /** Menu pilihan jenis lampiran: berkas, gambar, folder, atau ZIP. */
  private fun showAttachmentSheet() {
    val options = arrayOf(
        getString(R.string.ai_attach_file),
        getString(R.string.ai_attach_image),
        getString(R.string.ai_attach_folder),
        getString(R.string.ai_attach_zip),
    )
    com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
        .setTitle(R.string.ai_attach_add)
        .setItems(options) { _, which ->
          when (which) {
            0 -> pickFile.launch(arrayOf("*/*"))
            1 -> pickImage.launch("image/*")
            2 -> pickFolder.launch(null)
            else -> pickFile.launch(arrayOf("application/zip", "application/java-archive", "application/vnd.android.package-archive"))
          }
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
  }

  private fun addAttachment(uri: android.net.Uri) {
    toast(getString(R.string.ai_attach_added))
    lifecycleScope.launch {
      val at = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching { AttachmentReader.fromUri(this@AgentChatActivity, uri) }.getOrNull()
      }
      if (at == null) {
        toast(getString(R.string.ai_attach_read_fail, uri.lastPathSegment ?: "lampiran", "tidak dikenal"))
        return@launch
      }
      pending.add(at)
      renderAttachments()
    }
  }

  private fun addFolderAttachment(uri: android.net.Uri) {
    lifecycleScope.launch {
      val at = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
          // Salin pohon dokumen ke folder cache seperlunya lalu baca strukturnya.
          val docId = android.provider.DocumentsContract.getTreeDocumentId(uri)
          val parts = docId.split(":")
          val base = File(android.os.Environment.getExternalStorageDirectory(), parts.getOrElse(1) { "" })
          if (base.exists() && base.isDirectory) AttachmentReader.fromFolder(base)
          else ChatAttachment(name = parts.getOrElse(1) { "folder" }, kind = ChatAttachment.Kind.FOLDER, text = "Folder tidak dapat dibaca langsung: $docId")
        }.getOrNull()
      }
      if (at == null) return@launch
      pending.add(at)
      renderAttachments()
    }
  }

  /** Gambar chip lampiran di atas kotak masukan. */
  private fun renderAttachments() {
    attachmentList.removeAllViews()
    attachmentBar.visibility = if (pending.isEmpty()) View.GONE else View.VISIBLE
    val inflater = android.view.LayoutInflater.from(this)
    pending.forEach { at ->
      val chip = inflater.inflate(R.layout.item_ai_attachment, attachmentList, false)
      val icon = chip.findViewById<ImageView>(R.id.attachIcon)
      val name = chip.findViewById<TextView>(R.id.attachName)
      val meta = chip.findViewById<TextView>(R.id.attachMeta)
      icon.setImageResource(
          when (at.kind) {
            ChatAttachment.Kind.IMAGE -> R.drawable.ic_ai_image
            ChatAttachment.Kind.FOLDER -> R.drawable.ic_ai_folder
            ChatAttachment.Kind.ARCHIVE -> R.drawable.ic_ai_zip
            ChatAttachment.Kind.FILE -> R.drawable.ic_ai_file
          }
      )
      name.text = at.name
      meta.text = when (at.kind) {
        ChatAttachment.Kind.ARCHIVE -> getString(R.string.ai_attach_zip_entries, at.entries) + " · " + at.sizeLabel
        ChatAttachment.Kind.FOLDER -> getString(R.string.ai_attach_folder_entries, at.entries)
        else -> at.sizeLabel
      }
      chip.findViewById<View>(R.id.attachRemove).setOnClickListener {
        pending.remove(at)
        renderAttachments()
      }
      attachmentList.addView(chip)
    }
  }

  private fun consumePending(): List<ChatAttachment> {
    val out = pending.toList()
    pending.clear()
    renderAttachments()
    return out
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

  /** Dialog sesi baru: ruang kerja kosong mandiri, folder proyek, atau path bebas. */
  private fun startNewSession() {
    chooseWorkspace(getString(R.string.ai_chat_new_session_title)) { ws -> createSession(ws) }
  }

  private fun createSession(workspace: File?) {
    val fresh = AgentRuntime.newSession(this, workspace)
    session = fresh
    liveText.clear()
    liveReasoning.clear()
    rebuildRows(scrollToEnd = true)
    updateEmptyState()
    updateHeader()
  }

  /** Ganti folder kerja sesi yang sedang dibuka ("buka folder/proyek untuk dianalisis AI"). */
  private fun changeWorkspace() {
    val cur = session ?: return
    chooseWorkspace(getString(R.string.ai_chat_workspace_title)) { ws ->
      val target = ws ?: File(Environment.HOME, "ai-workspaces/${cur.id}").apply { mkdirs() }
      AgentRuntime.setWorkspace(this, cur, target)
      updateHeader()
      toast(target.absolutePath)
    }
  }

  private fun chooseWorkspace(title: String, onPicked: (File?) -> Unit) {
    val perms = com.tom.rv2ide.artificial.permissions.AIPermissionManager(this)
    val projects =
        (Environment.PROJECTS_DIR?.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }
                ?.sortedBy { it.name.lowercase() }
                ?: emptyList())
    val labels = ArrayList<String>()
    labels.add(getString(R.string.ai_chat_ws_empty))
    labels.add(getString(R.string.ai_chat_ws_path))
    labels.add(getString(R.string.ai_chat_ws_sdcard))
    projects.forEach { labels.add("\uD83D\uDCE6 " + it.name) }

    val autoLabel =
        getString(if (perms.isAutoApproveAll()) R.string.ai_chat_auto_on else R.string.ai_chat_auto_off)
    com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
        .setTitle(title)
        .setItems(labels.toTypedArray()) { _, which ->
          when (which) {
            0 -> onPicked(null)
            1 -> askForPath(onPicked)
            2 -> onPicked(File("/storage/emulated/0").takeIf { it.isDirectory } ?: Environment.PROJECTS_DIR)
            else -> onPicked(projects[which - 3])
          }
        }
        .setNeutralButton(autoLabel) { _, _ ->
          // Auto izinkan semua: agen boleh membaca/menulis/menjalankan tanpa bertanya.
          perms.setAutoApproveAll(!perms.isAutoApproveAll())
          chooseWorkspace(title, onPicked)
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
  }

  private fun askForPath(onPicked: (File?) -> Unit) {
    val field = EditText(this)
    field.hint = "/storage/emulated/0/StudioProjek/NamaProyek"
    field.setSingleLine(true)
    field.setText(Environment.PROJECTS_DIR?.absolutePath.orEmpty())
    val pad = (20 * resources.displayMetrics.density).toInt()
    val box = android.widget.FrameLayout(this)
    box.setPadding(pad, pad / 2, pad, 0)
    box.addView(field)
    com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
        .setTitle(R.string.ai_chat_ws_path)
        .setView(box)
        .setPositiveButton(android.R.string.ok) { _, _ ->
          val f = File(field.text.toString().trim())
          if (f.isDirectory) onPicked(f) else toast(getString(R.string.ai_chat_ws_invalid))
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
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

    val dp = resources.displayMetrics.density
    val list = android.widget.LinearLayout(this).apply {
      orientation = android.widget.LinearLayout.VERTICAL
      setPadding((20 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt())
    }
    var dlg: androidx.appcompat.app.AlertDialog? = null
    sessions.forEachIndexed { i, s ->
      val row = android.widget.LinearLayout(this).apply {
        orientation = android.widget.LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
      }
      val label = TextView(this).apply {
        text = labels[i]
        textSize = 16f
        setPadding(0, (14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt())
        layoutParams = android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        setOnClickListener {
          AgentRuntime.loadSession(this@AgentChatActivity, s.id)?.let {
            session = it
            liveText.clear()
            liveReasoning.clear()
            rebuildRows(scrollToEnd = true)
            updateEmptyState()
            updateHeader()
          }
          dlg?.dismiss()
        }
      }
      val del = ImageButton(this).apply {
        setImageResource(android.R.drawable.ic_menu_delete)
        background = null
        contentDescription = getString(R.string.ai_chat_delete_session)
        setOnClickListener {
          com.google.android.material.dialog.MaterialAlertDialogBuilder(this@AgentChatActivity)
              .setTitle(R.string.ai_chat_delete_session)
              .setMessage("Hapus \"${s.title}\"? Tidak bisa dibatalkan.")
              .setPositiveButton("Hapus") { _, _ ->
                AgentRuntime.deleteSession(this@AgentChatActivity, s.id)
                toast(getString(R.string.ai_chat_session_deleted))
                if (session?.id == s.id) startNewSession()
                list.removeView(row)
                if (list.childCount == 0) dlg?.dismiss()
              }
              .setNegativeButton(android.R.string.cancel, null)
              .show()
        }
      }
      row.addView(label)
      row.addView(del)
      list.addView(row)
    }
    dlg =
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ai_chat_sessions)
            .setView(android.widget.ScrollView(this).apply { addView(list) })
            .setNegativeButton(android.R.string.cancel, null)
            .show()
  }

  private fun showDeleteSessionDialog(sessions: List<AgentSession>) {
    val labels = sessions.map { it.title }.toTypedArray()
    com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
        .setTitle(getString(R.string.ai_chat_delete_session) + " — pilih sesi")
        .setItems(labels) { _, which ->
          com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
              .setTitle(R.string.ai_chat_delete_session)
              .setMessage("Hapus \"${sessions[which].title}\"? Tidak bisa dibatalkan.")
              .setPositiveButton("Hapus") { _, _ ->
                AgentRuntime.deleteSession(this, sessions[which].id)
                toast(getString(R.string.ai_chat_session_deleted))
                if (session?.id == sessions[which].id) startNewSession()
              }
              .setNegativeButton(android.R.string.cancel, null)
              .show()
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
    val attachments = consumePending()
    if (text.isEmpty() && attachments.isEmpty()) return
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
    val prompt =
        text.ifBlank {
          getString(R.string.ai_attach_count, attachments.size)
        }
    AgentRuntime.send(this, s, prompt, attachments)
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
          AgentRuntime.events.collect { event ->
            when (event) {
              is AgentEvent.Started -> {
                if (event.sessionId == session?.id) refreshRunningUi()
              }
              is AgentEvent.Delta -> {
                if (event.sessionId != session?.id) return@collect
                val ti = event.turnIndex
                val buf = liveText.getOrPut(ti) { StringBuilder() }
                buf.append(event.text)
                streamUpdate(ti)
              }
              is AgentEvent.Reasoning -> {
                if (event.sessionId != session?.id) return@collect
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
                if (event.sessionId != session?.id) return@collect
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
    if (streamFlushPending) return
    streamFlushPending = true
    streamHandler.postDelayed(streamFlush, STREAM_FLUSH_MS)
  }

  /**
   * Throttle pembaruan UI streaming (~60 ms). Delta token masuk sangat cepat; tanpa throttle
   * seluruh daftar baris dan markdown akan dirender ulang puluhan kali per detik dan membuat
   * gulir chat tersendat.
   */
  private val streamFlush =
      Runnable {
        streamFlushPending = false
        val rows = buildRows()
        if (rows.isEmpty()) return@Runnable
        val target = rows.lastOrNull { it.streaming }
        if (target == null) {
          rebuildRows(scrollToEnd = isAtBottom())
          return@Runnable
        }
        // Cari indeks target di daftar adapter saat ini, lalu buat salinan ringan hanya untuk
        // mengganti satu baris; DiffUtil akan mendeteksi satu perubahan saja.
        val current = adapter.currentList
        val idx = current.indexOfFirst { it.id == target.id }
        if (idx >= 0) {
          val updated = ArrayList<ChatRow>(current.size + 1)
          updated.addAll(current.subList(0, idx))
          updated.add(target)
          if (idx + 1 < current.size) updated.addAll(current.subList(idx + 1, current.size))
          adapter.submitList(updated) {
            if (isAtBottom()) list.scrollToPosition(updated.size - 1)
          }
          updateStatusBar(true)
        } else {
          rebuildRows(scrollToEnd = isAtBottom())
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
      rows.add(ChatRow(id = "u$ti", kind = ChatRow.Kind.USER, text = turn.user, attachments = turn.attachments.toList()))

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
    val wsName = File(s.projectRoot).name
    subtitle.text =
        "\uD83D\uDCC1 $wsName · " +
            (if (readiness.ready) "${readiness.providerName} · ${readiness.model}"
            else getString(R.string.ai_chat_no_provider))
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
    updateStatusBar(running)
  }

  /**
   * Bar status agen. Teksnya mengikuti fase kerja (berpikir / memakai tool / menulis jawaban)
   * dan seluruhnya hanya mengubah visibilitas + teks, jadi tidak menambah beban layout.
   */
  private fun updateStatusBar(running: Boolean) {
    agentStatusBar.visibility = if (running) View.VISIBLE else View.GONE
    if (!running) return
    val turn = session?.turns?.lastOrNull()
    val lastStep = turn?.steps?.lastOrNull()
    val text =
        when {
          lastStep == null -> getString(R.string.ai_status_thinking)
          lastStep.kind == Step.Kind.TOOL_CALL -> {
            val n = turn.steps.count { it.kind == Step.Kind.TOOL_CALL }
            getString(R.string.ai_status_working) + " · " + getString(R.string.ai_status_step, n)
          }
          lastStep.kind == Step.Kind.TOOL_RESULT -> getString(R.string.ai_status_working)
          lastStep.kind == Step.Kind.TEXT -> getString(R.string.ai_status_streaming)
          else -> getString(R.string.ai_status_thinking)
        }
    if (statusText.text?.toString() != text) statusText.text = text
  }

  override fun onResume() {
    super.onResume()
    refreshChips()
    rebuildRows(scrollToEnd = true)
    refreshRunningUi()
  }

  override fun onDestroy() {
    streamHandler.removeCallbacksAndMessages(null)
    super.onDestroy()
  }

  private fun toast(msg: String) {
    if (msg.isNotBlank()) {
      android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()
    }
  }
}
