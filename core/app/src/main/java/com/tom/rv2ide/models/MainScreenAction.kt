/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.models

import android.view.View
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.tom.rv2ide.resources.R
import java.util.Collections

/**
 * An action button shown on the main screen.
 *
 * @author Akash Yadav
 */
data class MainScreenAction
@JvmOverloads
constructor(
    val id: Int,
    @StringRes val text: Int,
    @DrawableRes val icon: Int,
    var onClick: ((MainScreenAction, View) -> Unit)? = null,
    var onLongClick: ((MainScreenAction, View) -> Boolean)? = null,
) {

  companion object {

    const val ACTION_CREATE_PROJECT = 0
    const val ACTION_OPEN_PROJECT = 1
    const val ACTION_CLONE_REPO = 2
    const val ACTION_OPEN_TERMINAL = 3
    const val ACTION_PREFERENCES = 4
    const val ACTION_DONATE = 5
    const val ACTION_DOCS = 6
    const val ACTION_BACKUP = 7
    const val ACTION_GITHUB = 8
    const val ACTION_INSTALLER = 9
    const val ACTION_DOCTOR = 10
    const val ACTION_LOGCAT = 11
    const val ACTION_WEB = 12
    const val ACTION_PLATFORM = 13
    const val ACTION_AI_CHAT = 14

    /** Get all main screen actions. */
    @JvmStatic
    fun all(): List<MainScreenAction> {
      return mutableListOf<MainScreenAction>().apply {
        val createProject =
            MainScreenAction(ACTION_CREATE_PROJECT, R.string.create_project, R.drawable.ic_add)

        val openProject =
            MainScreenAction(
                ACTION_OPEN_PROJECT,
                R.string.msg_open_existing_project,
                R.drawable.ic_folder,
            )

        val cloneGitRepository =
            MainScreenAction(ACTION_CLONE_REPO, R.string.git_clone_repo, R.drawable.ic_git)

        val openTerminal =
            MainScreenAction(ACTION_OPEN_TERMINAL, R.string.title_terminal, R.drawable.ic_terminal)

        val preferences =
            MainScreenAction(ACTION_PREFERENCES, R.string.msg_preferences, R.drawable.ic_settings)

        val donate = MainScreenAction(ACTION_DONATE, R.string.btn_idecfg, R.drawable.ic_cfg_main)

        val docs = MainScreenAction(ACTION_DOCS, R.string.btn_docs, R.drawable.ic_docs)

        val backup =
            MainScreenAction(ACTION_BACKUP, R.string.btn_backup_restore, R.drawable.ic_folder)

        val installer =
            MainScreenAction(ACTION_INSTALLER, R.string.btn_installer, R.drawable.ic_folder)

        val github =
            MainScreenAction(ACTION_GITHUB, R.string.btn_github, R.drawable.ic_github)

        val doctor = MainScreenAction(ACTION_DOCTOR, R.string.btn_doctor, R.drawable.ic_docs)
        val logcat = MainScreenAction(ACTION_LOGCAT, R.string.btn_logcat, R.drawable.ic_docs)
        val web = MainScreenAction(ACTION_WEB, R.string.btn_web, R.drawable.ic_web_studio)
        val platform = MainScreenAction(ACTION_PLATFORM, R.string.btn_platform, R.drawable.ic_folder)
        // `ai_chat_title` dan `ic_ai_spark` didefinisikan di modul `core:app`, sedangkan berkas ini
        // mengimpor `com.tom.rv2ide.resources.R`. Karena itu dipakai referensi berkualifikasi penuh.
        val aiChat =
            MainScreenAction(
                ACTION_AI_CHAT,
                com.tom.rv2ide.R.string.ai_chat_title,
                com.tom.rv2ide.R.drawable.ic_ai_spark,
            )

        Collections.addAll(
            this,
            createProject,
            openProject,
            cloneGitRepository,
            openTerminal,
            preferences,
            donate,
            backup,
            web,
            logcat,
            aiChat,
            doctor,
            installer,
            github,
            platform,
            docs,
        )
      }
    }
  }
}
