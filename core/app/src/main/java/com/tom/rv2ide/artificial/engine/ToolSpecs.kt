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

import org.json.JSONArray
import org.json.JSONObject

/**
 * Definisi tool yang dikirim ke model (format OpenAI `tools`). Semua tool punya parameter tunggal
 * `JSON Schema` sederhana agar kompatibel dengan penyedia OpenAI-compatible mana pun.
 */
object ToolSpecs {

  const val READ_FILE = "read_file"
  const val WRITE_FILE = "write_file"
  const val EDIT_FILE = "edit_file"
  const val LIST_DIR = "list_dir"
  const val GLOB = "glob"
  const val GREP = "grep"
  const val SHELL = "run_shell"
  const val OUTLINE = "project_outline"
  const val MEMORY_SAVE = "memory_save"
  const val MEMORY_READ = "memory_read"
  const val SKILL_SAVE = "skill_save"
  const val SKILL_USE = "skill_use"

  private fun obj(vararg pairs: Pair<String, Any?>): JSONObject =
      JSONObject().apply { pairs.forEach { (k, v) -> put(k, v) } }

  private fun param(type: String, description: String): JSONObject =
      obj("type" to type, "description" to description)

  /** "object" schema dengan daftar properti + daftar wajib. */
  private fun schema(props: List<Pair<String, JSONObject>>, required: List<String>): JSONObject {
    val properties = JSONObject()
    props.forEach { (name, spec) -> properties.put(name, spec) }
    return obj(
        "type" to "object",
        "properties" to properties,
        "required" to JSONArray(required),
        "additionalProperties" to false,
    )
  }

  private fun tool(name: String, description: String, params: JSONObject): JSONObject =
      obj(
          "type" to "function",
          "function" to obj("name" to name, "description" to description, "parameters" to params),
      )

  /** Daftar tool yang tersedia untuk sesi agen. */
  fun all(): JSONArray {
    val arr = JSONArray()

    arr.put(
        tool(
            LIST_DIR,
            "Tampilkan isi sebuah direktori (file dan sub-folder). Gunakan untuk menjelajahi struktur proyek.",
            schema(
                listOf("path" to param("string", "Path absolut atau relatif terhadap root proyek. '.' untuk root.")),
                listOf("path"),
            ),
        )
    )

    arr.put(
        tool(
            GLOB,
            "Cari file berdasarkan pola nama, mis. '**/*.kt' atau 'app/src/main/**/*.xml'. Mengembalikan daftar path.",
            schema(listOf("pattern" to param("string", "Pola glob relatif terhadap root proyek.")), listOf("pattern")),
        )
    )

    arr.put(
        tool(
            READ_FILE,
            "Baca isi sebuah file. Hasil selalu menyertakan nomor baris sehingga kamu bisa menyebut baris error dengan tepat.",
            schema(
                listOf(
                    "path" to param("string", "Path file (absolut atau relatif terhadap root proyek)."),
                    "start_line" to param("integer", "Opsional, baris awal 1-based."),
                    "end_line" to param("integer", "Opsional, baris akhir 1-based (inklusif)."),
                ),
                listOf("path"),
            ),
        )
    )

    arr.put(
        tool(
            GREP,
            "Cari teks/regex di dalam file proyek. Pakai untuk menemukan simbol, pesan error, atau pemakaian fungsi.",
            schema(
                listOf(
                    "pattern" to param("string", "Regex Java/Kotlin yang dicari."),
                    "path" to param("string", "Opsional folder/berkas awal. Default root proyek."),
                    "include" to param("string", "Opsional filter ekstensi, mis. '*.kt'."),
                    "context" to param("integer", "Opsional jumlah baris konteks sebelum & sesudah (0-6)."),
                ),
                listOf("pattern"),
            ),
        )
    )

    arr.put(
        tool(
            WRITE_FILE,
            "Tulis (buat atau timpa seluruh isi) sebuah file. Isi harus kode LENGKAP tanpa penanda markdown.",
            schema(
                listOf(
                    "path" to param("string", "Path file tujuan."),
                    "content" to param("string", "Isi file lengkap."),
                ),
                listOf("path", "content"),
            ),
        )
    )

    arr.put(
        tool(
            EDIT_FILE,
            "Ganti sebagian isi file secara presisi. `old_string` harus unik dan cocok persis termasuk indentasi.",
            schema(
                listOf(
                    "path" to param("string", "Path file."),
                    "old_string" to param("string", "Teks lama yang akan diganti (harus unik)."),
                    "new_string" to param("string", "Teks pengganti."),
                    "replace_all" to param("boolean", "Opsional, ganti semua kemunculan."),
                ),
                listOf("path", "old_string", "new_string"),
            ),
        )
    )

    arr.put(
        tool(
            SHELL,
            "Jalankan perintah shell di dalam proyek (mis. './gradlew :app:assembleDebug', 'ls', 'find'). Pakai hemat; output dibatasi.",
            schema(
                listOf(
                    "command" to param("string", "Perintah shell yang dijalankan dengan bash -c."),
                    "cwd" to param("string", "Opsional direktori kerja. Default root proyek."),
                    "timeout" to param("integer", "Opsional batas waktu detik (default 120, maks 600)."),
                ),
                listOf("command"),
            ),
        )
    )

    arr.put(
        tool(
            OUTLINE,
            "Ringkas struktur proyek: modul Gradle, bahasa yang dipakai, file sumber terbesar, dan berkas konfigurasi. Panggil sekali di awal.",
            schema(listOf("path" to param("string", "Opsional sub-path.")), emptyList()),
        )
    )

    arr.put(
        tool(
            MEMORY_SAVE,
            "Simpan catatan jangka panjang tentang proyek ini (keputusan, konvensi, penyebab bug yang sudah diperbaiki).",
            schema(
                listOf(
                    "key" to param("string", "Judul singkat catatan."),
                    "value" to param("string", "Isi catatan."),
                ),
                listOf("key", "value"),
            ),
        )
    )

    arr.put(
        tool(
            MEMORY_READ,
            "Baca kembali semua catatan memori proyek ini.",
            schema(emptyList(), emptyList()),
        )
    )

    arr.put(
        tool(
            SKILL_SAVE,
            "Simpan sebuah 'skill' (prosedur/langkah penyelesaian masalah yang bisa dipakai ulang).",
            schema(
                listOf(
                    "name" to param("string", "Nama skill."),
                    "body" to param("string", "Isi prosedur langkah demi langkah."),
                ),
                listOf("name", "body"),
            ),
        )
    )

    arr.put(
        tool(
            SKILL_USE,
            "Ambil daftar skill tersimpan, atau isi satu skill bila `name` diberikan.",
            schema(listOf("name" to param("string", "Opsional nama skill.")), emptyList()),
        )
    )

    return arr
  }
}
