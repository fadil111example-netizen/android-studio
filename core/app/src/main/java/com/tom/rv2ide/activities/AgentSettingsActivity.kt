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

import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.tom.rv2ide.R
import com.tom.rv2ide.artificial.agents.custom.CustomProvider
import com.tom.rv2ide.artificial.agents.custom.CustomProviders
import com.tom.rv2ide.artificial.agents.custom.ModelInfo
import com.tom.rv2ide.artificial.engine.AgentConfigCheck
import com.tom.rv2ide.artificial.engine.McpClient
import com.tom.rv2ide.artificial.engine.McpServer
import com.tom.rv2ide.artificial.engine.McpStore
import com.tom.rv2ide.artificial.engine.ReaBridge
import com.tom.rv2ide.artificial.engine.ReaInstaller
import com.tom.rv2ide.artificial.engine.ReasoningEffort
import com.tom.rv2ide.artificial.permissions.AIPermissionManager
import com.tom.rv2ide.preferences.internal.prefManager
import com.tom.rv2ide.utils.ProjectHelper
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Pengaturan AI Agent: penyedia & model, izin, reasoning effort, server MCP, memori dan skill.
 *
 * Semua penyimpanan memakai [prefManager] dan [CustomProviders] sehingga [AgentRuntime] langsung
 * membaca konfigurasi baru tanpa perlu restart aplikasi.
 */
class AgentSettingsActivity : AppCompatActivity() {

  private lateinit var statusTitle: TextView
  private lateinit var statusDesc: TextView
  private lateinit var providerContainer: LinearLayout
  private lateinit var directoryContainer: LinearLayout
  private lateinit var mcpContainer: LinearLayout
  private lateinit var effortGroup: ChipGroup

  private val perms by lazy { AIPermissionManager(this) }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.activity_agent_settings)

    statusTitle = findViewById(R.id.statusTitle)
    statusDesc = findViewById(R.id.statusDesc)
    providerContainer = findViewById(R.id.providerContainer)
    directoryContainer = findViewById(R.id.directoryContainer)
    mcpContainer = findViewById(R.id.mcpContainer)
    effortGroup = findViewById(R.id.effortGroup)

    findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        .setNavigationOnClickListener { finish() }
    findViewById<View>(R.id.addProviderButton).setOnClickListener { editProvider(null) }

    setupSwitches()
    setupEffort()
    setupDirectories()
    setupMcp()
    setupMemoryButtons()
    setupRea()

    refreshAll()
  }

  override fun onResume() {
    super.onResume()
    refreshStatus()
    refreshProviders()
  }

  // ------------------------------------------------------------------ status

  private fun refreshAll() {
    refreshStatus()
    refreshProviders()
    refreshDirectories()
    refreshMcp()
  }

  private fun refreshStatus() {
    val readiness = AgentConfigCheck.check(this)
    statusTitle.text =
        if (readiness.ready) getString(R.string.ai_settings_ready)
        else getString(R.string.ai_settings_not_ready)
    statusDesc.text =
        if (readiness.ready) "${readiness.providerName} · ${readiness.model}"
        else readiness.hint
    statusTitle.setTextColor(
        getColor(if (readiness.ready) R.color.ai_ok else R.color.ai_warning)
    )
  }

  // ------------------------------------------------------------------ izin

  private fun setupSwitches() {
    val autoApprove = findViewById<MaterialSwitch>(R.id.switchAutoApprove)
    val shell = findViewById<MaterialSwitch>(R.id.switchShell)
    val readAny = findViewById<MaterialSwitch>(R.id.switchReadAnywhere)

    autoApprove.isChecked = perms.isAutoApproveAll()
    shell.isChecked = perms.isShellAllowed()
    readAny.isChecked = perms.isReadAnywhereAllowed()

    autoApprove.setOnCheckedChangeListener { _, checked ->
      perms.setAutoApproveAll(checked)
      if (checked) {
        toast(getString(R.string.ai_settings_auto_approve_on))
      }
    }
    shell.setOnCheckedChangeListener { _, checked -> perms.setShellAllowed(checked) }
    readAny.setOnCheckedChangeListener { _, checked -> perms.setReadAnywhereAllowed(checked) }
  }

  // ------------------------------------------------------------------ reasoning

  private fun setupEffort() {
    effortGroup.removeAllViews()
    val current = ReasoningEffort.current()
    ReasoningEffort.options.forEach { value ->
      val chip =
          Chip(this).apply {
            text = ReasoningEffort.label(value)
            isCheckable = true
            isChecked = value == current
            isChipIconVisible = false
            setOnClickListener {
              ReasoningEffort.set(value)
              toast(ReasoningEffort.label(value))
            }
          }
      effortGroup.addView(chip)
    }
  }

  // ------------------------------------------------------------------ direktori

  private fun setupDirectories() {
    findViewById<View>(R.id.addDirectoryButton).setOnClickListener { addDirectoryDialog() }
  }

  private fun refreshDirectories() {
    directoryContainer.removeAllViews()
    val dirs = perms.getAllowedDirectories().toMutableList()
    val projectRoot =
        try {
          ProjectHelper.getProjectRoot()?.absolutePath
        } catch (e: Throwable) {
          null
        }

    if (dirs.isEmpty() && projectRoot == null) {
      directoryContainer.addView(
          label(getString(R.string.ai_settings_no_dir), muted = true)
      )
      return
    }

    // Root proyek selalu ditambahkan otomatis oleh AIPermissionManager, jadi tampilkan sebagai info.
    if (projectRoot != null) {
      directoryContainer.addView(row(projectRoot, getString(R.string.ai_settings_project_root), null))
    }
    dirs.forEach { dir ->
      directoryContainer.addView(row(dir, null) {
        perms.removeAllowedDirectory(dir)
        refreshDirectories()
      })
    }
  }

  private fun addDirectoryDialog() {
    val input =
        EditText(this).apply {
          hint = "/storage/emulated/0"
          inputType = InputType.TYPE_CLASS_TEXT
          setPadding(48, 32, 48, 16)
        }
    MaterialAlertDialogBuilder(this)
        .setTitle(R.string.ai_settings_allowed_dirs)
        .setView(input)
        .setPositiveButton(android.R.string.ok) { _, _ ->
          val path = input.text?.toString()?.trim().orEmpty()
          if (path.isBlank()) return@setPositiveButton
          val f = File(path)
          if (!f.exists()) {
            toast(getString(R.string.ai_settings_dir_missing, path))
            return@setPositiveButton
          }
          perms.addAllowedDirectory(path)
          refreshDirectories()
          toast(getString(R.string.ai_settings_dir_added))
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
  }

  // ------------------------------------------------------------------ penyedia

  private fun refreshProviders() {
    providerContainer.removeAllViews()
    val list = CustomProviders.all()
    val active = prefManager.getString("ai_provider_name", "")
    val activeModel = prefManager.getString("ai_agent_model_name", "")

    if (list.isEmpty()) {
      providerContainer.addView(
          label(getString(R.string.ai_settings_no_provider), muted = true)
      )
      return
    }

    list.forEach { p ->
      val view = LayoutInflater.from(this).inflate(R.layout.item_ai_provider, providerContainer, false)
      view.findViewById<TextView>(R.id.rowTitle).text = p.name
      val model =
          if (p.id == active) activeModel.removePrefix(p.id + "/").ifBlank { p.models.firstOrNull().orEmpty() }
          else p.models.firstOrNull().orEmpty()
      val styleLabel = if (p.style == "anthropic") "Anthropic" else "OpenAI"
      view.findViewById<TextView>(R.id.rowSubtitle).text =
          "$styleLabel · ${p.models.size} model" + if (model.isNotBlank()) " · $model" else ""
      view.findViewById<View>(R.id.dot).alpha = if (p.id == active) 1f else 0.25f
      view.setOnClickListener { editProvider(p) }
      view.setOnLongClickListener {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ai_settings_delete)
            .setMessage(p.name)
            .setPositiveButton(R.string.ai_settings_delete) { _, _ ->
              CustomProviders.remove(p.id)
              if (prefManager.getString("ai_provider_name", "") == p.id) {
                prefManager.putString("ai_provider_name", "")
              }
              refreshProviders()
              refreshStatus()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        true
      }
      providerContainer.addView(view)
    }
  }

  private fun editProvider(existing: CustomProvider?) {
    val view = LayoutInflater.from(this).inflate(R.layout.dialog_ai_provider, null, false)
    val presetGroup = view.findViewById<ChipGroup>(R.id.presetGroup)
    val styleGroup = view.findViewById<ChipGroup>(R.id.styleGroup)
    val fName = view.findViewById<TextInputEditText>(R.id.fName)
    val fUrl = view.findViewById<TextInputEditText>(R.id.fUrl)
    val fKey = view.findViewById<TextInputEditText>(R.id.fKey)
    val fModel = view.findViewById<TextInputEditText>(R.id.fModel)
    val fetchStatus = view.findViewById<TextView>(R.id.fetchStatus)
    val switchActive = view.findViewById<MaterialSwitch>(R.id.switchActive)

    fName.setText(existing?.name.orEmpty())
    fUrl.setText(existing?.baseUrl.orEmpty())
    fKey.setText(existing?.apiKey.orEmpty())
    fModel.setText(existing?.models?.firstOrNull().orEmpty())

    // Gaya API.
    val chipOpenAi = Chip(this).apply { text = "OpenAI"; isCheckable = true; tag = "openai" }
    val chipAnthropic = Chip(this).apply { text = "Anthropic"; isCheckable = true; tag = "anthropic" }
    styleGroup.addView(chipOpenAi)
    styleGroup.addView(chipAnthropic)
    (if (existing?.style == "anthropic") chipAnthropic else chipOpenAi).isChecked = true

    // Preset cepat: isi URL + gaya sekaligus.
    CustomProviders.presets.forEach { (label, url, style) ->
      val chip =
          Chip(this).apply {
            text = label
            isCheckable = false
            setOnClickListener {
              fUrl.setText(url)
              if (style == "anthropic") chipAnthropic.isChecked = true else chipOpenAi.isChecked = true
              if (fName.text.isNullOrBlank()) fName.setText(label)
            }
          }
      presetGroup.addView(chip)
    }

    switchActive.isChecked = existing == null || prefManager.getString("ai_provider_name", "") == existing.id
    switchActive.setText(R.string.ai_settings_default_provider)

    val dialog =
        MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) R.string.ai_settings_add_provider else R.string.ai_settings_edit_provider)
            .setView(view)
            .setPositiveButton(R.string.ai_settings_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

    fun collect(): CustomProvider {
      val id = existing?.id ?: CustomProviders.idFor(fName.text?.toString().orEmpty().ifBlank { "provider" })
      val style = if (chipAnthropic.isChecked) "anthropic" else "openai"
      val models =
          (existing?.models?.toMutableList() ?: mutableListOf()).apply {
            val typed = fModel.text?.toString()?.trim().orEmpty()
            if (typed.isNotBlank() && !contains(typed)) add(0, typed)
          }
      return CustomProvider(
          id = id,
          name = fName.text?.toString()?.trim().orEmpty().ifBlank { "Penyedia" },
          baseUrl = fUrl.text?.toString()?.trim().orEmpty().trimEnd('/'),
          apiKey = fKey.text?.toString()?.trim().orEmpty(),
          style = style,
          models = models,
      )
    }

    fun setFetching(text: String?) {
      fetchStatus.visibility = if (text == null) View.GONE else View.VISIBLE
      fetchStatus.text = text.orEmpty()
    }

    view.findViewById<View>(R.id.btnFetch).setOnClickListener {
      val p = collect()
      if (p.baseUrl.isBlank()) {
        setFetching(getString(R.string.ai_settings_need_url))
        return@setOnClickListener
      }
      setFetching(getString(R.string.ai_settings_fetching))
      lifecycleScope.launch {
        val result =
            withContext(Dispatchers.IO) {
              try {
                Result.success(CustomProviders.fetchModelInfos(p))
              } catch (e: Throwable) {
                Result.failure(e)
              }
            }
        result
            .onSuccess { models ->
              if (models.isEmpty()) {
                setFetching(getString(R.string.ai_settings_no_models))
                return@onSuccess
              }
              setFetching(getString(R.string.ai_settings_fetched, models.size))
              showModelPicker(models, fModel.text?.toString().orEmpty()) { chosen ->
                fModel.setText(chosen.id)
                if (!p.models.contains(chosen.id)) p.models.add(0, chosen.id)
                setFetching(chosen.id)
              }
            }
            .onFailure { e -> setFetching(getString(R.string.ai_settings_test_fail, e.message ?: "")) }
      }
    }

    view.findViewById<View>(R.id.btnTest).setOnClickListener {
      val p = collect()
      val model = fModel.text?.toString()?.trim().orEmpty().ifBlank { p.models.firstOrNull().orEmpty() }
      if (p.baseUrl.isBlank() || model.isBlank()) {
        setFetching(getString(R.string.ai_settings_need_url_model))
        return@setOnClickListener
      }
      setFetching(getString(R.string.ai_settings_testing))
      lifecycleScope.launch {
        val result =
            withContext(Dispatchers.IO) {
              try {
                Result.success(CustomProviders.testChat(p, model))
              } catch (e: Throwable) {
                Result.failure(e)
              }
            }
        result
            .onSuccess { reply -> setFetching(getString(R.string.ai_settings_test_ok) + ": " + reply.take(120)) }
            .onFailure { e -> setFetching(getString(R.string.ai_settings_test_fail, e.message ?: "")) }
      }
    }

    dialog.setOnShowListener {
      dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val p = collect()
        if (p.baseUrl.isBlank()) {
          toast(getString(R.string.ai_settings_need_url))
          return@setOnClickListener
        }
        if (!p.baseUrl.endsWith("/v1") && !p.baseUrl.contains("/v1/") && !p.baseUrl.contains("localhost") && !p.baseUrl.contains("127.0.0.1")) {
          // Tetap izinkan, hanya beri tahu karena banyak penyedia memakai akhiran berbeda.
          toast(getString(R.string.ai_settings_url_hint))
        }
        if (p.models.isEmpty() && fModel.text?.toString()?.isNotBlank() == true) {
          p.models.add(fModel.text.toString().trim())
        }
        CustomProviders.upsert(p)
        if (switchActive.isChecked) {
          prefManager.putString("ai_provider_name", p.id)
          val model = fModel.text?.toString()?.trim().orEmpty()
          prefManager.putString("ai_agent_model_name", if (model.isBlank()) "" else "${p.id}/$model")
        }
        toast(getString(R.string.ai_settings_provider_saved))
        dialog.dismiss()
        refreshProviders()
        refreshStatus()
      }
    }

    dialog.show()
  }

  // ------------------------------------------------------------------ pemilih model

  private fun showModelPicker(models: List<ModelInfo>, current: String, onPick: (ModelInfo) -> Unit) {
    val view = LayoutInflater.from(this).inflate(R.layout.dialog_model_picker, null, false)
    val list = view.findViewById<RecyclerView>(R.id.modelList)
    val search = view.findViewById<TextInputEditText>(R.id.search)
    val empty = view.findViewById<View>(R.id.pickerEmpty)
    val emptyText = view.findViewById<TextView>(R.id.pickerEmptyText)
    val progress = view.findViewById<View>(R.id.pickerProgress)
    val filterGroup = view.findViewById<ChipGroup>(R.id.filterGroup)

    progress.visibility = View.GONE
    var freeOnly = false

    val adapter = ModelAdapter(current) { info -> onPick(info) }
    list.layoutManager = LinearLayoutManager(this)
    list.adapter = adapter
    // Animasi bawaan RecyclerView sudah cukup ringan (fade 120ms).
    list.itemAnimator?.apply {
      addDuration = 120
      changeDuration = 90
    }

    fun apply() {
      if (list.isComputingLayout) return
      val q = (search.text?.toString() ?: "").trim().lowercase()
      val filtered =
          models.filter { m ->
            (!freeOnly || m.free) && (q.isBlank() || m.id.lowercase().contains(q) || m.label.lowercase().contains(q))
          }
      adapter.submit(filtered)
      val isEmpty = filtered.isEmpty()
      empty.visibility = if (isEmpty) View.VISIBLE else View.GONE
      list.visibility = if (isEmpty) View.GONE else View.VISIBLE
      emptyText.text = getString(R.string.ai_settings_no_match)
      progress.visibility = View.GONE
    }

    val chipAll =
        Chip(this).apply {
          text = getString(R.string.ai_settings_filter_all)
          isCheckable = true
          isChecked = true
        }
    val chipFree =
        Chip(this).apply {
          text = getString(R.string.ai_settings_free)
          isCheckable = true
        }
    filterGroup.addView(chipAll)
    filterGroup.addView(chipFree)
    chipFree.setOnClickListener {
      freeOnly = true
      chipAll.isChecked = false
      chipFree.isChecked = true
      apply()
    }
    chipAll.setOnClickListener {
      freeOnly = false
      chipFree.isChecked = false
      chipAll.isChecked = true
      apply()
    }

    search.addTextChangedListener(
        object : android.text.TextWatcher {
          override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}

          override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = apply()

          override fun afterTextChanged(s: android.text.Editable?) {}
        }
    )

    apply()

    val dialog =
        MaterialAlertDialogBuilder(this)
            .setTitle(
                getString(R.string.ai_chat_model) + " · " +
                    getString(R.string.ai_settings_models_count, models.size)
            )
            .setView(view)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

    adapter.onPicked = { dialog.dismiss() }
    dialog.show()
  }

  /** Adapter ringan untuk daftar model di dialog. */
  private class ModelAdapter(
      current: String,
      private val onPick: (ModelInfo) -> Unit,
  ) : RecyclerView.Adapter<ModelAdapter.VH>() {

    private val items = ArrayList<ModelInfo>()
    private var selected = current

    /** Dipanggil setelah item dipilih, dipakai dialog untuk menutup dirinya. */
    var onPicked: (() -> Unit)? = null

    class VH(view: View) : RecyclerView.ViewHolder(view) {
      val name: TextView = view.findViewById(R.id.modelName)
      val id: TextView = view.findViewById(R.id.modelId)
      val badge: TextView = view.findViewById(R.id.modelBadge)
      val check: ImageView = view.findViewById(R.id.modelCheck)
    }

    fun submit(list: List<ModelInfo>) {
      items.clear()
      items.addAll(list)
      notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_model, parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
      val m = items[position]
      holder.name.text = m.label.ifBlank { m.id }
      holder.id.text = m.id
      holder.badge.visibility = if (m.free) View.VISIBLE else View.GONE
      holder.check.visibility = if (m.id == selected) View.VISIBLE else View.INVISIBLE
      holder.itemView.setOnClickListener {
        selected = m.id
        notifyDataSetChanged()
        onPick(m)
        onPicked?.invoke()
      }
    }
  }

  // ------------------------------------------------------------------ MCP

  private fun setupMcp() {
    findViewById<View>(R.id.addMcpButton).setOnClickListener { editMcp(null) }
  }

  private fun refreshMcp() {
    mcpContainer.removeAllViews()
    val servers = McpStore.all()
    if (servers.isEmpty()) {
      mcpContainer.addView(label(getString(R.string.ai_settings_no_mcp), muted = true))
      return
    }
    servers.forEach { s ->
      val view = LayoutInflater.from(this).inflate(R.layout.item_ai_provider, mcpContainer, false)
      view.findViewById<TextView>(R.id.rowTitle).text = s.name
      view.findViewById<TextView>(R.id.rowSubtitle).text = s.url
      view.findViewById<View>(R.id.dot).alpha = if (s.enabled) 1f else 0.25f
      view.setOnClickListener { editMcp(s) }
      view.setOnLongClickListener {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ai_settings_delete)
            .setMessage(s.name)
            .setPositiveButton(R.string.ai_settings_delete) { _, _ ->
              McpStore.remove(s.id)
              refreshMcp()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        true
      }
      mcpContainer.addView(view)
    }
  }

  private fun editMcp(existing: McpServer?) {
    val pad = (20 * resources.displayMetrics.density).toInt()
    val container =
        LinearLayout(this).apply {
          orientation = LinearLayout.VERTICAL
          setPadding(pad, pad / 2, pad, 0)
        }

    fun field(hint: String, value: String, multiline: Boolean = false): EditText =
        EditText(this).apply {
          this.hint = hint
          setText(value)
          if (!multiline) maxLines = 1
        }

    val fName = field(getString(R.string.ai_settings_name), existing?.name.orEmpty())
    val fUrl = field("https://server-mcp/contoh", existing?.url.orEmpty())
    val fHeaders =
        field(
            getString(R.string.ai_settings_mcp_headers),
            existing?.headers?.entries?.joinToString("\n") { "${it.key}: ${it.value}" }.orEmpty(),
            multiline = true,
        )
    val switchEnabled =
        MaterialSwitch(this).apply {
          text = getString(R.string.ai_settings_mcp_enabled)
          isChecked = existing?.enabled ?: true
        }

    container.addView(fName)
    container.addView(fUrl)
    container.addView(fHeaders)
    container.addView(switchEnabled)

    val status =
        TextView(this).apply {
          setPadding(0, pad / 2, 0, 0)
          textSize = 12f
          visibility = View.GONE
        }
    container.addView(status)

    val dialog =
        MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) R.string.ai_settings_mcp else R.string.ai_settings_mcp)
            .setView(container)
            .setPositiveButton(R.string.ai_settings_save, null)
            .setNeutralButton(R.string.ai_settings_test, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

    fun collect(): McpServer {
      val headers = LinkedHashMap<String, String>()
      fHeaders.text?.toString()?.lines()?.forEach { line ->
        val idx = line.indexOf(':')
        if (idx > 0) {
          headers[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
        }
      }
      return McpServer(
          id = existing?.id ?: McpStore.newId(),
          name = fName.text?.toString()?.trim().orEmpty().ifBlank { "MCP" },
          url = fUrl.text?.toString()?.trim().orEmpty(),
          headers = headers,
          enabled = switchEnabled.isChecked,
      )
    }

    dialog.setOnShowListener {
      dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val s = collect()
        if (s.url.isBlank()) {
          toast(getString(R.string.ai_settings_need_url))
          return@setOnClickListener
        }
        McpStore.upsert(s)
        toast(getString(R.string.ai_settings_provider_saved))
        dialog.dismiss()
        refreshMcp()
      }
      dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
        val s = collect()
        if (s.url.isBlank()) {
          status.visibility = View.VISIBLE
          status.text = getString(R.string.ai_settings_need_url)
          return@setOnClickListener
        }
        status.visibility = View.VISIBLE
        status.text = getString(R.string.ai_settings_testing)
        lifecycleScope.launch {
          val result =
              withContext(Dispatchers.IO) {
                try {
                  Result.success(McpClient.test(s))
                } catch (e: Throwable) {
                  Result.failure(e)
                }
              }
          result
              .onSuccess { count ->
                status.text = getString(R.string.ai_settings_mcp_ok, count)
                status.setTextColor(getColor(R.color.ai_ok))
              }
              .onFailure { e ->
                status.text = getString(R.string.ai_settings_test_fail, e.message ?: "")
                status.setTextColor(getColor(R.color.ai_danger))
              }
        }
      }
    }

    dialog.show()
  }

  // ------------------------------------------------------------------ REA

  private var reaBusy = false

  private fun setupRea() {
    findViewById<View>(R.id.reaTestButton).setOnClickListener { testRea() }
    val status = findViewById<android.widget.TextView>(R.id.reaStatus)
    val sw = findViewById<MaterialSwitch>(R.id.reaSwitch)
    val install = findViewById<com.google.android.material.button.MaterialButton>(R.id.reaInstallButton)
    val uninstall = findViewById<View>(R.id.reaUninstallButton)
    val bar = findViewById<android.widget.ProgressBar>(R.id.reaProgress)
    val log = findViewById<android.widget.TextView>(R.id.reaLog)

    val tail = ArrayDeque<String>()
    fun pushLog(t: String) {
      tail.addLast(t.take(300))
      while (tail.size > 14) tail.removeFirst()
      log.text = tail.joinToString("\n")
    }

    fun refresh() {
      val installed = ReaInstaller.isInstalled()
      sw.setOnCheckedChangeListener(null)
      sw.isChecked = ReaInstaller.isEnabled()
      sw.isEnabled = installed && !reaBusy
      sw.setOnCheckedChangeListener { _, on ->
        ReaInstaller.setEnabled(on)
        status.text = getString(if (on) R.string.ai_rea_on else R.string.ai_rea_off)
      }
      install.text = getString(if (installed) R.string.ai_rea_reinstall else R.string.ai_rea_install)
      install.isEnabled = !reaBusy
      uninstall.visibility = if (installed) View.VISIBLE else View.GONE
      uninstall.isEnabled = !reaBusy
      if (!reaBusy) {
        status.setTextColor(getColor(if (ReaInstaller.isEnabled()) R.color.ai_ok else R.color.ai_accent))
        status.text =
            getString(
                when {
                  !installed -> R.string.ai_rea_not_installed
                  ReaInstaller.isEnabled() -> R.string.ai_rea_on
                  else -> R.string.ai_rea_off
                }
            )
      }
    }

    fun launchJob(mode: Int) {
      if (reaBusy) return
      reaBusy = true
      bar.progress = 0
      bar.visibility = View.VISIBLE
      tail.clear()
      log.text = ""
      log.visibility = View.VISIBLE
      refresh()
      lifecycleScope.launch {
        val code =
            withContext(Dispatchers.IO) {
              runCatching {
                    val cb: (Int?, String) -> Unit = { pct, line ->
                      runOnUiThread {
                        if (pct != null) {
                          bar.progress = pct
                          status.text = line
                        }
                        pushLog((if (pct != null) "▶ " else "") + line)
                      }
                    }
                    when (mode) {
                      1 -> ReaInstaller.install(cb)
                      2 -> ReaInstaller.installExtras(cb)
                      3 -> ReaInstaller.installCraft(cb)
                      4 -> ReaInstaller.cleanup(cb)
                      5 -> ReaInstaller.removeUbuntu(cb)
                      else -> ReaInstaller.uninstall(cb)
                    }
                  }
                  .getOrElse { -1 }
            }
        reaBusy = false
        if (isFinishing || isDestroyed) return@launch
        if (mode == 1 && code == 0) ReaInstaller.setEnabled(true)
        bar.progress = if (code == 0) 100 else bar.progress
        refresh()
        pushLog(if (code == 0) getString(R.string.ai_rea_done) else getString(R.string.ai_rea_failed, code))
      }
    }

    install.setOnClickListener { launchJob(1) }
    uninstall.setOnClickListener { launchJob(0) }
    findViewById<View>(R.id.reaExtrasButton).setOnClickListener {
      if (!ReaInstaller.isInstalled()) toast("Install REA dulu.") else launchJob(2)
    }
    findViewById<View>(R.id.reaCleanButton).setOnClickListener { launchJob(4) }
    findViewById<View>(R.id.reaRemoveUbuntuButton).setOnClickListener {
      com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
          .setTitle("Hapus Ubuntu?")
          .setMessage("Semua yang ada di Ubuntu ikut terhapus: REA, Ghidra, JADX, Node/Python (shim), Craft Anything, alat tambahan. SDK, JDK, NDK, dan proyekmu TIDAK terhapus. Bisa dipasang lagi kapan saja.")
          .setPositiveButton("Hapus") { _, _ -> launchJob(5) }
          .setNegativeButton(android.R.string.cancel, null)
          .show()
    }
    findViewById<View>(R.id.reaCraftButton).setOnClickListener {
      if (!ReaInstaller.isInstalled()) toast("Install REA dulu.") else launchJob(3)
    }
    findViewById<View>(R.id.reaDoctorButton).setOnClickListener {
      if (reaBusy) return@setOnClickListener
      if (!ReaInstaller.isInstalled()) { toast("Install REA dulu."); return@setOnClickListener }
      reaBusy = true
      tail.clear(); log.visibility = View.VISIBLE; pushLog("Memeriksa REA, Ghidra, JADX (bridge dinyalakan dulu bila perlu)...")
      lifecycleScope.launch {
        withContext(Dispatchers.IO) {
          runCatching { ReaInstaller.doctor { _, line -> runOnUiThread { pushLog(line) } } }
        }
        reaBusy = false
        refresh()
      }
    }
    refresh()
  }

  /** Uji cepat: berapa tool REA yang siap (lokal selalu, MCP bila Node tersedia). */
  private fun testRea() {
    if (reaBusy) return
    reaBusy = true
    val status = findViewById<android.widget.TextView>(R.id.reaStatus)
    status.setTextColor(getColor(R.color.ai_accent))
    status.text = getString(R.string.ai_rea_testing)
    val root = projectRootOrNull()
    lifecycleScope.launch {
      val result =
          withContext(Dispatchers.IO) {
            ReaBridge.invalidate()
            val all = runCatching { ReaBridge.tools(root) }.getOrElse { emptyList() }
            val local = runCatching { ReaBridge.localToolCount() }.getOrDefault(2)
            all.size to (all.size - local)
          }
      reaBusy = false
      if (isFinishing || isDestroyed) return@launch
      val (count, remote) = result
      if (remote > 0) {
        status.setTextColor(getColor(R.color.ai_ok))
        status.text = getString(R.string.ai_rea_ok, count)
      } else {
        status.setTextColor(getColor(R.color.ai_warning))
        status.text = getString(R.string.ai_rea_local_only, count)
      }
    }
  }

  // ------------------------------------------------------------------ memori & skill

  private fun setupMemoryButtons() {
    findViewById<View>(R.id.memoryButton).setOnClickListener { showJsonDialog("ai-memory.json", R.string.ai_settings_memory_title) }
    findViewById<View>(R.id.skillsButton).setOnClickListener { showJsonDialog("ai-skills.json", R.string.ai_settings_skills_title) }
  }

  private fun projectRootOrNull(): File? =
      try {
        ProjectHelper.getProjectRoot()
      } catch (e: Throwable) {
        null
      }

  private fun showJsonDialog(fileName: String, titleRes: Int) {
    val root = projectRootOrNull()
    if (root == null || !root.exists()) {
      toast(getString(R.string.ai_settings_need_project))
      return
    }
    val file = File(root, ".acs/$fileName")
    val content =
        if (file.exists()) {
          try {
            file.readText()
          } catch (e: Throwable) {
            ""
          }
        } else {
          ""
        }
    val pretty =
        if (content.isBlank()) getString(R.string.ai_settings_empty)
        else {
          try {
            JSONObject(content).toString(2)
          } catch (e: Throwable) {
            content
          }
        }
    MaterialAlertDialogBuilder(this)
        .setTitle(titleRes)
        .setMessage(pretty)
        .setPositiveButton(android.R.string.ok, null)
        .show()
  }

  // ------------------------------------------------------------------ util UI

  private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

  private fun label(text: String, muted: Boolean = false): TextView =
      TextView(this).apply {
        this.text = text
        setPadding(0, dp(8), 0, dp(8))
        textSize = 13f
        if (muted) {
          setTextColor(getColor(R.color.ai_warning))
        }
      }

  private fun row(path: String, note: String?, onRemove: (() -> Unit)?): View =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(6), dp(4), dp(6))
        addView(
            TextView(this@AgentSettingsActivity).apply {
              text = if (note == null) path else "$path\n$note"
              textSize = 12f
              layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
        )
        if (onRemove != null) {
          addView(
              TextView(this@AgentSettingsActivity).apply {
                text = getString(R.string.ai_settings_delete)
                textSize = 12f
                setTextColor(getColor(R.color.ai_danger))
                setPadding(dp(10), dp(6), dp(6), dp(6))
                setOnClickListener { onRemove() }
              }
          )
        }
      }

  private fun toast(msg: String) {
    if (msg.isNotBlank()) {
      Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
  }
}
