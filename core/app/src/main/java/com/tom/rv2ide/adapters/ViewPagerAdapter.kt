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

package com.tom.rv2ide.adapters

import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.tom.rv2ide.fragments.AIHistoryFragment
import com.tom.rv2ide.fragments.AgentLauncherFragment

/**
 * Tab panel AI Agent di sidebar.
 *
 * [TAB_CHAT] adalah peluncur ringan; percakapan penuh punya layarnya sendiri
 * ([com.tom.rv2ide.activities.AgentChatActivity]). [TAB_HISTORY] menampilkan riwayat sesi dari
 * `AgentRuntime`. Tidak ada lagi ketergantungan pada `AIAgentManager` lama.
 */
class ViewPagerAdapter(fragmentActivity: FragmentActivity) : FragmentStateAdapter(fragmentActivity) {

  companion object {
    const val TAB_CHAT = 0
    const val TAB_HISTORY = 1
  }

  override fun getItemCount(): Int = 2

  override fun createFragment(position: Int): Fragment =
      when (position) {
        TAB_CHAT -> AgentLauncherFragment()
        TAB_HISTORY -> AIHistoryFragment()
        else -> throw IllegalArgumentException("Invalid position: $position")
      }
}
