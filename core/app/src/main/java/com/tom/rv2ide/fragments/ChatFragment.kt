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

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.tom.rv2ide.R
import com.tom.rv2ide.artificial.agents.AIAgentManager

/**
 * Kompatibilitas: dulu ini adalah tab chat sempit di sidebar yang memantau preferensi setiap
 * 200–500 ms dan mengetik kode ke editor. Sekarang chat punya layarnya sendiri
 * ([com.tom.rv2ide.activities.AgentChatActivity]) dan agen berjalan di latar belakang, jadi fragmen
 * ini hanya menampilkan peluncur ringan tanpa polling.
 *
 * @author Mohammed-baqer-null @ https://github.com/Mohammed-baqer-null
 */
class ChatFragment : Fragment() {

  @Suppress("unused") private lateinit var aiAgent: AIAgentManager

  companion object {
    fun newInstance(aiAgent: AIAgentManager): ChatFragment =
        ChatFragment().apply { this.aiAgent = aiAgent }
  }

  override fun onCreateView(
      inflater: LayoutInflater,
      container: ViewGroup?,
      savedInstanceState: Bundle?,
  ): View = inflater.inflate(R.layout.fragment_agent_launcher, container, false)
}
