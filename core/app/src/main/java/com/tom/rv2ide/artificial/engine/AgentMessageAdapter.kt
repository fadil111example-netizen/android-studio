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
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.tom.rv2ide.R
import io.noties.markwon.Markwon
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.linkify.LinkifyPlugin

/** Satu baris di layar chat. */
data class ChatRow(
    val id: String,
    val kind: Kind,
    val text: String = "",
    val toolName: String = "",
    val toolArgs: String = "",
    val toolOk: Boolean = true,
    val streaming: Boolean = false,
    val filePath: String? = null,
    /** Lampiran yang dikirim pengguna pada baris ini (hanya untuk [Kind.USER]). */
    val attachments: List<ChatAttachment> = emptyList(),
    /** Durasi giliran dalam milidetik; 0 berarti tidak ditampilkan. */
    val durationMs: Long = 0,
) {
  enum class Kind {
    USER,
    TEXT,
    TOOL,
    REASONING,
    ERROR,
  }
}

/**
 * Adapter chat agen.
 *
 * Sengaja memakai [ListAdapter] + `DiffUtil` agar hanya baris yang berubah digambar ulang.
 * Saat streaming, baris terakhir di-update dengan `notifyItemChanged` saja sehingga animasi masuk
 * tidak diputar ulang dan scroll tetap mulus.
 */
class AgentMessageAdapter(
    private val markwon: Markwon,
    private val onOpenFile: (path: String, line: Int) -> Unit,
    private val onCopy: (String) -> Unit,
) : ListAdapter<ChatRow, RecyclerView.ViewHolder>(DIFF) {

  /** Tool yang sedang terbuka; dipertahankan saat daftar di-refresh. */
  private val expandedTools = HashSet<String>()

  private val expandedReasoning = HashSet<String>()

  override fun getItemViewType(position: Int): Int = getItem(position).kind.ordinal

  override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
    val inflater = LayoutInflater.from(parent.context)
    return when (ChatRow.Kind.entries[viewType]) {
      ChatRow.Kind.USER -> UserVH(inflater.inflate(R.layout.item_agent_user, parent, false))
      ChatRow.Kind.TEXT -> TextVH(inflater.inflate(R.layout.item_agent_text, parent, false))
      ChatRow.Kind.TOOL -> ToolVH(inflater.inflate(R.layout.item_agent_tool, parent, false))
      ChatRow.Kind.REASONING -> ReasoningVH(inflater.inflate(R.layout.item_agent_reasoning, parent, false))
      ChatRow.Kind.ERROR -> ErrorVH(inflater.inflate(R.layout.item_agent_error, parent, false))
    }
  }

  override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
    val row = getItem(position)
    when (holder) {
      is UserVH -> holder.bind(row)
      is TextVH -> holder.bind(row)
      is ToolVH -> holder.bind(row)
      is ReasoningVH -> holder.bind(row)
      is ErrorVH -> holder.bind(row)
    }
  }

  /**
   * Animasi masuk yang murah: hanya diputar sekali saat baris benar-benar dipasang ke jendela.
   * Karena streaming memakai `notifyItemChanged` (baris tidak dilepas), animasi ini tidak diputar
   * ulang pada setiap delta teks.
   */
  override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
    super.onViewAttachedToWindow(holder)
    if (holder.itemView.animation != null) return
    try {
      holder.itemView.animation =
          android.view.animation.AnimationUtils.loadAnimation(
              holder.itemView.context,
              R.anim.ai_row_in,
          )
    } catch (e: Throwable) {
      // Animasi bersifat opsional; jangan pernah menggagalkan render chat.
    }
  }

  // ------------------------------------------------------------------ holder

  inner class UserVH(view: View) : RecyclerView.ViewHolder(view) {
    private val text: TextView = view.findViewById(R.id.userText)
    private val attachments: android.widget.LinearLayout = view.findViewById(R.id.userAttachments)

    fun bind(row: ChatRow) {
      text.text = row.text
      attachments.removeAllViews()
      if (row.attachments.isEmpty()) {
        attachments.visibility = View.GONE
        return
      }
      attachments.visibility = View.VISIBLE
      val inflater = LayoutInflater.from(itemView.context)
      row.attachments.forEach { at ->
        val chip = inflater.inflate(R.layout.item_ai_attachment, attachments, false)
        chip.findViewById<ImageView>(R.id.attachIcon).setImageResource(iconFor(at.kind))
        chip.findViewById<TextView>(R.id.attachName).text = at.name
        val ctx = itemView.context
        chip.findViewById<TextView>(R.id.attachMeta).text =
            when (at.kind) {
              ChatAttachment.Kind.ARCHIVE -> ctx.getString(R.string.ai_attach_zip_entries, at.entries)
              ChatAttachment.Kind.FOLDER -> ctx.getString(R.string.ai_attach_folder_entries, at.entries)
              else -> at.sizeLabel
            }
        // Chip di riwayat tidak bisa dihapus.
        chip.findViewById<View>(R.id.attachRemove).visibility = View.GONE
        chip.isEnabled = false
        attachments.addView(chip)
      }
    }

    private fun iconFor(kind: ChatAttachment.Kind): Int =
        when (kind) {
          ChatAttachment.Kind.IMAGE -> R.drawable.ic_ai_image
          ChatAttachment.Kind.FOLDER -> R.drawable.ic_ai_folder
          ChatAttachment.Kind.ARCHIVE -> R.drawable.ic_ai_zip
          ChatAttachment.Kind.FILE -> R.drawable.ic_ai_file
        }
  }

  inner class TextVH(view: View) : RecyclerView.ViewHolder(view) {
    private val text: TextView = view.findViewById(R.id.agentText)
    private val copy: View = view.findViewById(R.id.copyButton)

    fun bind(row: ChatRow) {
      // Saat streaming, tampilkan teks polos agar tiap delta tetap ringan (tanpa parse markdown
      // ulang di main thread). Markdown penuh dirender sekali saat pesan selesai.
      val rendered =
          if (row.streaming) {
            row.text + "▍"
          } else {
            try {
              markwon.toMarkdown(row.text)
            } catch (e: Throwable) {
              row.text
            }
          }
      text.text = rendered
      copy.setOnClickListener { onCopy(row.text) }
      copy.alpha = if (row.streaming) 0.35f else 1f
    }
  }
  inner class ToolVH(view: View) : RecyclerView.ViewHolder(view) {
    private val header: View = view.findViewById(R.id.toolHeader)
    private val name: TextView = view.findViewById(R.id.toolName)
    private val summary: TextView = view.findViewById(R.id.toolSummary)
    private val status: ImageView = view.findViewById(R.id.toolStatus)
    private val progress: View = view.findViewById(R.id.toolProgress)
    private val chevron: ImageView = view.findViewById(R.id.toolChevron)
    private val bodyScroll: View = view.findViewById(R.id.toolBodyScroll)
    private val body: TextView = view.findViewById(R.id.toolBody)
    private val openFileRow: View = view.findViewById(R.id.openFileRow)
    private val openFileText: TextView = view.findViewById(R.id.openFileText)

    fun bind(row: ChatRow) {
      name.text = toolLabel(row.toolName)
      val firstLine = row.text.lineSequence().firstOrNull().orEmpty()
      summary.text = if (row.streaming) context().getString(R.string.ai_chat_tool_running) else firstLine.take(220)

      if (row.streaming) {
        progress.visibility = View.VISIBLE
        status.visibility = View.GONE
      } else {
        progress.visibility = View.GONE
        status.visibility = View.VISIBLE
        status.setImageResource(if (row.toolOk) R.drawable.ic_ai_check else R.drawable.ic_close)
        status.imageTintList =
            itemView.context.getColorStateList(if (row.toolOk) R.color.ai_ok else R.color.ai_danger)
        summary.text = when {
          firstLine.isBlank() -> itemView.context.getString(if (row.toolOk) R.string.ai_chat_tool_ok else R.string.ai_chat_tool_fail)
          else -> firstLine.take(220)
        }
      }

      val expanded = expandedTools.contains(row.id)
      bodyScroll.visibility = if (expanded) View.VISIBLE else View.GONE
      chevron.rotation = if (expanded) 90f else 0f
      body.text = if (row.text.length > 60000) row.text.take(60000) + "\n…" else row.text

      header.setOnClickListener {
        val nowExpanded = !expandedTools.contains(row.id)
        if (nowExpanded) expandedTools.add(row.id) else expandedTools.remove(row.id)
        // Animasikan tinggi secara ringan.
        bodyScroll.visibility = if (nowExpanded) View.VISIBLE else View.GONE
        chevron.animate().rotation(if (nowExpanded) 90f else 0f).setDuration(150).start()
      }

      // Baris "buka berkas" untuk tool yang menyentuh satu berkas.
      val path = extractPath(row.toolArgs)
      if (path != null) {
        openFileRow.visibility = View.VISIBLE
        openFileText.text = path.substringAfterLast('/')
        openFileRow.setOnClickListener { onOpenFile(path, 1) }
      } else {
        openFileRow.visibility = View.GONE
      }
    }

    private fun toolLabel(name: String): String =
        when (name) {
          ToolSpecs.READ_FILE -> "read_file"
          ToolSpecs.WRITE_FILE -> "write_file"
          ToolSpecs.EDIT_FILE -> "edit_file"
          ToolSpecs.LIST_DIR -> "list_dir"
          ToolSpecs.GLOB -> "glob"
          ToolSpecs.GREP -> "grep"
          ToolSpecs.SHELL -> "run_shell"
          ToolSpecs.OUTLINE -> "project_outline"
          else -> name
        }

    private fun context(): Context = itemView.context

    /** Ambil nilai `path` dari JSON argumen dengan cara sederhana tanpa parser penuh. */
    private fun extractPath(args: String): String? {
      if (args.isBlank()) return null
      val idx = args.indexOf("\"path\"")
      if (idx < 0) return null
      val colon = args.indexOf(':', idx)
      if (colon < 0) return null
      val quoteStart = args.indexOf('"', colon)
      if (quoteStart < 0) return null
      val quoteEnd = args.indexOf('"', quoteStart + 1)
      if (quoteEnd < 0) return null
      val value = args.substring(quoteStart + 1, quoteEnd)
      return value.takeIf { it.isNotBlank() && it.length < 300 }
    }
  }

  inner class ReasoningVH(view: View) : RecyclerView.ViewHolder(view) {
    private val text: TextView = view.findViewById(R.id.reasoningText)
    private val chevron: ImageView = view.findViewById(R.id.reasoningChevron)
    private val header: View = view.findViewById(R.id.reasoningHeader)

    fun bind(row: ChatRow) {
      val expanded = expandedReasoning.contains(row.id)
      text.visibility = if (expanded) View.VISIBLE else View.GONE
      chevron.rotation = if (expanded) 90f else 0f
      text.text = row.text
      header.setOnClickListener {
        val now = !expandedReasoning.contains(row.id)
        if (now) expandedReasoning.add(row.id) else expandedReasoning.remove(row.id)
        text.visibility = if (now) View.VISIBLE else View.GONE
        chevron.animate().rotation(if (now) 90f else 0f).setDuration(150).start()
      }
    }
  }

  inner class ErrorVH(view: View) : RecyclerView.ViewHolder(view) {
    private val text: TextView = view.findViewById(R.id.errorText)

    fun bind(row: ChatRow) {
      text.text = row.text
    }
  }

  companion object {
    private val DIFF =
        object : DiffUtil.ItemCallback<ChatRow>() {
          override fun areItemsTheSame(old: ChatRow, new: ChatRow): Boolean = old.id == new.id

          override fun areContentsTheSame(old: ChatRow, new: ChatRow): Boolean =
              old.text == new.text &&
                  old.streaming == new.streaming &&
                  old.toolOk == new.toolOk &&
                  old.kind == new.kind &&
                  old.attachments == new.attachments
        }
  }
}
