package com.tom.rv2ide.artificial.agents.custom

import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.concurrent.thread

/** Dialog untuk mengelola penyedia AI kustom: daftar, tambah, ubah, hapus, preset, dan ambil model. */
object CustomProvidersUi {

  private val ui = Handler(Looper.getMainLooper())

  private fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

  fun show(context: Context) {
    val list = CustomProviders.all()
    val labels = ArrayList<String>()
    list.forEach { labels.add("${it.name}  ·  ${if (it.style == "anthropic") "Anthropic" else "OpenAI"}  ·  ${it.models.size} model") }
    labels.add("＋ Tambah penyedia")
    MaterialAlertDialogBuilder(context)
        .setTitle("Penyedia AI kustom")
        .setItems(labels.toTypedArray()) { _, i -> if (i == list.size) edit(context, null) else edit(context, list[i]) }
        .setNegativeButton("Tutup", null)
        .show()
  }

  private fun field(c: Context, hint: String, text: String = "", password: Boolean = false) =
      EditText(c).apply {
        this.hint = hint
        setText(text)
        maxLines = if (password) 1 else 3
        if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
      }

  private fun edit(context: Context, existing: CustomProvider?) {
    val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(context, 20), dp(context, 8), dp(context, 20), 0) }

    val etName = field(context, "Nama (mis. TokenHarbor)", existing?.name.orEmpty())
    val etUrl = field(context, "Base URL, berakhiran /v1", existing?.baseUrl.orEmpty())
    val etKey = field(context, "API key (opsional untuk server lokal)", existing?.apiKey.orEmpty(), password = true)
    val etModels = field(context, "ID model (pisahkan koma)", existing?.models?.joinToString(", ").orEmpty())
    val rbOpenAi = RadioButton(context).apply { text = "OpenAI-compatible"; id = 1001 }
    val rbAnth = RadioButton(context).apply { text = "Anthropic"; id = 1002 }
    val group = RadioGroup(context).apply { orientation = RadioGroup.HORIZONTAL; addView(rbOpenAi); addView(rbAnth) }
    if (existing?.style == "anthropic") rbAnth.isChecked = true else rbOpenAi.isChecked = true

    val presets = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    CustomProviders.presets.forEach { (n, u, s) ->
      presets.addView(
          Button(context).apply {
            text = n
            isAllCaps = false
            textSize = 12f
            setOnClickListener {
              etName.setText(n)
              etUrl.setText(u)
              if (s == "anthropic") rbAnth.isChecked = true else rbOpenAi.isChecked = true
            }
          }
      )
    }
    col.addView(TextView(context).apply { text = "Preset"; textSize = 12f; alpha = 0.7f })
    col.addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(presets) })
    col.addView(etName)
    col.addView(etUrl)
    col.addView(etKey)
    col.addView(
        LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          addView(Button(context).apply {
            text = "Tampilkan"
            isAllCaps = false
            setOnClickListener {
              val shown = (etKey.inputType and InputType.TYPE_TEXT_VARIATION_PASSWORD) == 0
              etKey.inputType = InputType.TYPE_CLASS_TEXT or (if (shown) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
            }
          })
          addView(Button(context).apply {
            text = "Tempel"
            isAllCaps = false
            setOnClickListener {
              val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
              cm.primaryClip?.getItemAt(0)?.text?.let { etKey.setText(it.toString().trim()) }
            }
          })
        }
    )
    col.addView(etModels)
    val status = TextView(context).apply { textSize = 12f; setPadding(0, dp(context, 6), 0, 0) }
    col.addView(Button(context).apply {
      text = "Ambil model (Fetch models)"
      isAllCaps = false
      setOnClickListener {
        val tmp = CustomProvider("tmp", etName.text.toString(), etUrl.text.toString().trim(), etKey.text.toString().trim(), if (rbAnth.isChecked) "anthropic" else "openai", mutableListOf())
        if (tmp.baseUrl.isEmpty()) {
          status.text = "Isi Base URL dulu."
          return@setOnClickListener
        }
        status.text = "Mengambil model ..."
        thread {
          try {
            val ms = CustomProviders.fetchModels(tmp)
            ui.post {
              etModels.setText(ms.joinToString(", "))
              status.text = "✓ ${ms.size} model ditemukan."
            }
          } catch (e: Throwable) {
            ui.post { status.text = "✗ Gagal: ${e.message}" }
          }
        }
      }
    })
    col.addView(Button(context).apply {
      text = "Tes koneksi (kirim pesan uji)"
      isAllCaps = false
      setOnClickListener {
        val tmp = CustomProvider("tmp", etName.text.toString(), etUrl.text.toString().trim(), etKey.text.toString().trim(), if (rbAnth.isChecked) "anthropic" else "openai", mutableListOf())
        val model = etModels.text.toString().split(',', '\n').map { it.trim() }.firstOrNull { it.isNotEmpty() }
        if (tmp.baseUrl.isEmpty() || model == null) {
          status.text = "Isi Base URL dan minimal satu ID model dulu."
          return@setOnClickListener
        }
        status.text = "Mengirim pesan uji ke $model ..."
        thread {
          try {
            val reply = CustomProviders.testChat(tmp, model)
            ui.post { status.text = "✓ Berhasil. Balasan model: " + reply.trim().take(120) }
          } catch (e: Throwable) {
            ui.post { status.text = "✗ Gagal: ${e.message}" }
          }
        }
      }
    })
    col.addView(TextView(context).apply { text = "Gaya API"; textSize = 12f; alpha = 0.7f; setPadding(0, dp(context, 8), 0, 0) })
    col.addView(group)
    col.addView(status)

    val builder =
        MaterialAlertDialogBuilder(context)
            .setTitle(if (existing == null) "Tambah penyedia" else "Ubah penyedia")
            .setView(ScrollView(context).apply { addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) })
            .setPositiveButton(if (existing == null) "Tambah" else "Simpan") { _, _ ->
              val name = etName.text.toString().trim()
              var url = etUrl.text.toString().trim()
              if (name.isEmpty() || !url.startsWith("http")) {
                Toast.makeText(context, "Nama dan Base URL (http/https) wajib diisi.", Toast.LENGTH_LONG).show()
                return@setPositiveButton
              }
              url = url.trimEnd('/')
              val models = etModels.text.toString().split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct().toMutableList()
              val id = existing?.id ?: CustomProviders.idFor(name)
              CustomProviders.upsert(CustomProvider(id, name, url, etKey.text.toString().trim(), if (rbAnth.isChecked) "anthropic" else "openai", models))
              Toast.makeText(context, "Tersimpan: $name (${models.size} model). Pilih penyedia ini di dropdown AI Agent.", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Batal", null)
    if (existing != null) {
      builder.setNeutralButton("Hapus") { _, _ ->
        CustomProviders.remove(existing.id)
        Toast.makeText(context, "${existing.name} dihapus.", Toast.LENGTH_SHORT).show()
      }
    }
    builder.show()
  }
}
