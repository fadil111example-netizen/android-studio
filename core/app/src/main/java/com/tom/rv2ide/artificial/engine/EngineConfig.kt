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

/** Pengaturan penyedia yang dipakai runtime (dibaca dari preferensi tiap giliran). */
data class EngineConfig(
    val providerId: String,
    val providerName: String,
    val model: String,
    val baseUrl: String,
    val apiKey: String,
    val style: String,
    val reasoningEffort: String,
) {
  val isAnthropic: Boolean
    get() = style == "anthropic"
}

/** Nilai `reasoning_effort` yang didukung dan labelnya untuk UI. */
object ReasoningEffort {
  const val OFF = "off"
  const val LOW = "low"
  const val MEDIUM = "medium"
  const val HIGH = "high"

  val options = listOf(OFF, LOW, MEDIUM, HIGH)

  fun label(value: String): String =
      when (value) {
        OFF -> "Mati (tercepat)"
        LOW -> "Rendah"
        HIGH -> "Tinggi (paling teliti)"
        else -> "Sedang"
      }

  fun current(): String {
    val v = com.tom.rv2ide.preferences.internal.prefManager.getString("ai_reasoning_effort", MEDIUM)
    return if (v in options) v else MEDIUM
  }

  fun set(value: String) {
    com.tom.rv2ide.preferences.internal.prefManager.putString(
        "ai_reasoning_effort",
        if (value in options) value else MEDIUM,
    )
  }
}

/** Ringkasan kesiapan agen untuk ditampilkan di UI ("siap" / "belum ada kunci"). */
data class AgentReadiness(val ready: Boolean, val providerName: String, val model: String, val hint: String)

object AgentConfigCheck {
  fun check(ctx: Context): AgentReadiness {
    val cfg = AgentRuntime.readConfig(ctx)
        ?: return AgentReadiness(
            false,
            "",
            "",
            "Belum ada penyedia siap. Buka Pengaturan AI Agent → tambah endpoint → ambil model.",
        )
    if (cfg.baseUrl.isBlank()) {
      return AgentReadiness(false, cfg.providerName, cfg.model, "Base URL kosong untuk ${cfg.providerName}.")
    }
    if (cfg.model.isBlank()) {
      return AgentReadiness(false, cfg.providerName, "", "Model belum dipilih untuk ${cfg.providerName}.")
    }
    if (cfg.apiKey.isBlank() && !cfg.baseUrl.contains("127.0.0.1") && !cfg.baseUrl.contains("localhost")) {
      return AgentReadiness(false, cfg.providerName, cfg.model, "API key kosong untuk ${cfg.providerName}.")
    }
    return AgentReadiness(true, cfg.providerName, cfg.model, "Siap dipakai.")
  }
}
