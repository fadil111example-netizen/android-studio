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
import com.tom.rv2ide.activities.AgentSettingsActivity
import com.tom.rv2ide.artificial.engine.AgentConfigCheck
import com.tom.rv2ide.artificial.engine.AgentRuntime
import com.tom.rv2ide.utils.ProjectHelper

/**
 * Panel AI Agent di sidebar.
 *
 * Tab chat lama diganti dengan peluncur ringan: membuka layar chat penuh ([AgentChatActivity])
 * tempat percakapan, streaming kode, dan riwayat sesi ditampilkan dengan nyaman.
 */
class AgentLauncherFragment : Fragment() {

  private lateinit var status: TextView
  private lateinit var sessionList: LinearLayout

  override fun onCreateView(
      inflater: LayoutInflater,
      container: ViewGroup?,
      savedInstanceState: Bundle?,
  ): View = inflater.inflate(R.layout.fragment_agent_launcher, container, false)

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    status = view.findViewById(R.id.sidebarStatus)
    sessionList = view.findViewById(R.id.sidebarSessionList)

    view.findViewById<View>(R.id.sidebarOpenChat).setOnClickListener { openChat(null) }
    view.findViewById<View>(R.id.sidebarSettings).setOnClickListener {
      startActivity(Intent(requireContext(), AgentSettingsActivity::class.java))
    }
  }

  override fun onResume() {
    super.onResume()
    refresh()
  }

  private fun refresh() {
    val readiness = AgentConfigCheck.check(requireContext())
    status.text =
        if (readiness.ready) "${readiness.providerName} · ${readiness.model}"
        else readiness.hint

    sessionList.removeAllViews()
    val sessions = AgentRuntime.sessions(requireContext()).take(6)
    if (sessions.isEmpty()) {
      sessionList.addView(
          TextView(requireContext()).apply {
            text = getString(R.string.ai_chat_empty_title)
            textSize = 12f
            alpha = 0.7f
            setPadding(6, 6, 6, 6)
          }
      )
      return
    }

    val activeId = AgentRuntime.current.value?.id
    sessions.forEach { s ->
      val row =
          LayoutInflater.from(requireContext())
              .inflate(R.layout.item_ai_provider, sessionList, false)
      row.findViewById<TextView>(R.id.rowTitle).text = s.title
      row.findViewById<TextView>(R.id.rowSubtitle).text =
          android.text.format.DateUtils.getRelativeTimeSpanString(s.updatedAt).toString()
      row.findViewById<View>(R.id.dot).alpha = if (s.id == activeId) 1f else 0.3f
      row.setOnClickListener { openChat(s.id) }
      sessionList.addView(row)
    }
  }

  private fun openChat(sessionId: String?) {
    val root =
        try {
          ProjectHelper.getProjectRoot()
        } catch (e: Throwable) {
          null
        }
    startActivity(AgentChatActivity.intent(requireContext(), root, sessionId))
  }
}
