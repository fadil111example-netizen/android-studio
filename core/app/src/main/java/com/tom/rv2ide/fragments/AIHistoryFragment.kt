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

package com.tom.rv2ide.fragments

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.tom.rv2ide.R
import com.tom.rv2ide.activities.AgentChatActivity
import com.tom.rv2ide.artificial.engine.AgentRuntime
import com.tom.rv2ide.artificial.engine.AgentSession
import com.tom.rv2ide.utils.ProjectHelper

/**
 * Riwayat sesi AI Agent.
 *
 * Dulu menampilkan `AIAgentManager` lama (daftar percobaan modifikasi berkas). Sekarang membaca
 * [AgentRuntime] sehingga daftar sesi sama dengan yang ada di [AgentChatActivity] dan tetap
 * tersedia walau aktivitas chat sudah ditutup (sesi berjalan di latar belakang).
 */
class AIHistoryFragment : Fragment() {

  private lateinit var list: LinearLayout
  private lateinit var empty: View

  override fun onCreateView(
      inflater: LayoutInflater,
      container: ViewGroup?,
      savedInstanceState: Bundle?,
  ): View = inflater.inflate(R.layout.fragment_ai_history, container, false)

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    list = view.findViewById(R.id.historyList)
    empty = view.findViewById(R.id.historyEmpty)
  }

  override fun onResume() {
    super.onResume()
    refresh()
  }

  private fun refresh() {
    if (!isAdded) return
    list.removeAllViews()
    val ctx = requireContext()
    val sessions = AgentRuntime.sessions(ctx)
    empty.visibility = if (sessions.isEmpty()) View.VISIBLE else View.GONE
    if (sessions.isEmpty()) return

    val activeId = AgentRuntime.current.value?.id
    sessions.forEach { s -> list.addView(row(s, activeId)) }
  }

  private fun row(s: AgentSession, activeId: String?): View {
    val v = LayoutInflater.from(requireContext()).inflate(R.layout.item_ai_provider, list, false)
    v.findViewById<TextView>(R.id.rowTitle).text = s.title
    v.findViewById<TextView>(R.id.rowSubtitle).text = subtitle(s)
    v.findViewById<View>(R.id.dot).alpha =
        if (s.id == activeId) 1f else if (AgentRuntime.isRunning(s.id)) 0.8f else 0.25f
    v.setOnClickListener { open(s.id) }
    v.setOnLongClickListener {
      confirmDelete(s)
      true
    }
    return v
  }

  private fun subtitle(s: AgentSession): String {
    val rel = android.text.format.DateUtils.getRelativeTimeSpanString(s.updatedAt).toString()
    val turns = if (s.turns.size == 1) "1 giliran" else "${s.turns.size} giliran"
    val model = s.model.ifBlank { "model belum dipilih" }
    return "$turns · $model · $rel"
  }

  private fun open(id: String) {
    val root =
        try {
          ProjectHelper.getProjectRoot()
        } catch (e: Throwable) {
          null
        }
    startActivity(AgentChatActivity.intent(requireContext(), root, id))
  }

  private fun confirmDelete(s: AgentSession) {
    com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
        .setTitle(getString(R.string.ai_chat_delete_session))
        .setMessage(s.title)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.ai_settings_delete) { _, _ ->
          AgentRuntime.deleteSession(requireContext(), s.id)
          refresh()
        }
        .show()
  }
}
