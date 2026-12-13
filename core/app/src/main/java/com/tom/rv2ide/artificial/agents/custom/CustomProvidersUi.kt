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

package com.tom.rv2ide.artificial.agents.custom

import android.content.Context
import android.content.Intent

/**
 * Pintu masuk lama untuk mengelola penyedia AI kustom.
 *
 * Sebelumnya membangun dialog sendiri dengan `EditText` programatik tanpa pencarian model. Sekarang
 * seluruh alur (tambah penyedia, ambil model, pemilih model dengan filter gratis, tes koneksi)
 * ditangani [com.tom.rv2ide.activities.AgentSettingsActivity] yang memakai layout baru.
 */
object CustomProvidersUi {

  /** Buka layar pengaturan AI Agent. `context` boleh dari Activity maupun dari Preference. */
  fun show(context: Context) {
    val intent =
        Intent(context, com.tom.rv2ide.activities.AgentSettingsActivity::class.java).apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    try {
      context.startActivity(intent)
    } catch (e: Throwable) {
      // Jangan pernah membuat klik preferensi menjadi crash.
      android.widget.Toast.makeText(
              context,
              "Gagal membuka pengaturan AI: ${e.message}",
              android.widget.Toast.LENGTH_SHORT,
          )
          .show()
    }
  }
}
