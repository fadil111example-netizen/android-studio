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
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Satu langkah di dalam satu giliran agen (teks model, panggilan tool, atau hasil tool). */
data class Step(
    val kind: Kind,
    val text: String = "",
    val toolName: String = "",
    val toolArgs: String = "",
    val toolOk: Boolean = true,
    val at: Long = System.currentTimeMillis(),
) {
  enum class Kind {
    /** Teks yang di-stream dari model. */
    TEXT,
    /** Model meminta menjalankan tool. */
    TOOL_CALL,
    /** Hasil eksekusi tool. */
    TOOL_RESULT,
    /** Pesan kesalahan yang ramah. */
    ERROR,
  }
}

/** Satu giliran: permintaan pengguna + semua langkah agen menjawabnya. */
data class Turn(
    val user: String,
    val steps: MutableList<Step> = mutableListOf(),
    var done: Boolean = false,
    val startedAt: Long = System.currentTimeMillis(),
    /** Ringkasan lampiran untuk ditampilkan ulang saat sesi dimuat. */
    val attachments: MutableList<ChatAttachment> = mutableListOf(),
)

/** Sesi percakapan agen, dipersist ke disk agar tetap hidup saat layar ditutup. */
class AgentSession(
    var id: String,
    var title: String,
    var projectRoot: String,
    var providerId: String,
    var model: String,
    val turns: MutableList<Turn> = mutableListOf(),
    var updatedAt: Long = System.currentTimeMillis(),
) {

  fun toJson(): JSONObject =
      JSONObject().apply {
        put("id", id)
        put("title", title)
        put("projectRoot", projectRoot)
        put("providerId", providerId)
        put("model", model)
        put("updatedAt", updatedAt)
        val arr = JSONArray()
        turns.forEach { t ->
          val st = JSONArray()
          t.steps.forEach { s ->
            st.put(
                JSONObject()
                    .put("kind", s.kind.name)
                    .put("text", s.text)
                    .put("toolName", s.toolName)
                    .put("toolArgs", s.toolArgs)
                    .put("toolOk", s.toolOk)
                    .put("at", s.at)
            )
          }
          arr.put(
              JSONObject()
                  .put("user", t.user)
                  .put("done", t.done)
                  .put("startedAt", t.startedAt)
                  .put("steps", st)
                  .put("attachments", attachmentsJson(t))
          )
        }
        put("turns", arr)
      }

  /** Lampiran disimpan sebagai metadata ringan (tanpa base64 gambar agar berkas sesi tetap kecil). */
  private fun attachmentsJson(t: Turn): JSONArray {
    val a = JSONArray()
    t.attachments.forEach { at ->
      a.put(
          JSONObject()
              .put("name", at.name)
              .put("kind", at.kind.name)
              .put("bytes", at.bytes)
              .put("entries", at.entries)
      )
    }
    return a
  }

  companion object {
    fun fromJson(o: JSONObject): AgentSession {
      val s =
          AgentSession(
              id = o.optString("id"),
              title = o.optString("title", "Sesi baru"),
              projectRoot = o.optString("projectRoot"),
              providerId = o.optString("providerId"),
              model = o.optString("model"),
              updatedAt = o.optLong("updatedAt", System.currentTimeMillis()),
          )
      val turns = o.optJSONArray("turns")
      if (turns != null) {
        for (i in 0 until turns.length()) {
          val to = turns.optJSONObject(i) ?: continue
          val t = Turn(to.optString("user"), done = to.optBoolean("done", true), startedAt = to.optLong("startedAt"))
          val atts = to.optJSONArray("attachments")
          if (atts != null) {
            for (k in 0 until atts.length()) {
              val ao = atts.optJSONObject(k) ?: continue
              val kind =
                  try {
                    ChatAttachment.Kind.valueOf(ao.optString("kind", "FILE"))
                  } catch (e: Throwable) {
                    ChatAttachment.Kind.FILE
                  }
              t.attachments.add(
                  ChatAttachment(
                      name = ao.optString("name"),
                      kind = kind,
                      bytes = ao.optInt("bytes"),
                      entries = ao.optInt("entries"),
                  )
              )
            }
          }
          val steps = to.optJSONArray("steps")
          if (steps != null) {
            for (j in 0 until steps.length()) {
              val so = steps.optJSONObject(j) ?: continue
              val kind =
                  try {
                    Step.Kind.valueOf(so.optString("kind", "TEXT"))
                  } catch (e: Throwable) {
                    Step.Kind.TEXT
                  }
              t.steps.add(
                  Step(
                      kind = kind,
                      text = so.optString("text"),
                      toolName = so.optString("toolName"),
                      toolArgs = so.optString("toolArgs"),
                      toolOk = so.optBoolean("toolOk", true),
                      at = so.optLong("at"),
                  )
              )
            }
          }
          s.turns.add(t)
        }
      }
      return s
    }
  }
}

/** Menyimpan & memuat sesi dari `filesDir/ai_sessions/`. */
object AgentSessionStore {

  private fun dir(ctx: Context): File = File(ctx.filesDir, "ai_sessions").apply { mkdirs() }

  private fun fileFor(ctx: Context, id: String): File = File(dir(ctx), "$id.json")

  fun list(ctx: Context): List<AgentSession> {
    val files = dir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
    return files
        .mapNotNull { f ->
          try {
            AgentSession.fromJson(JSONObject(f.readText()))
          } catch (e: Throwable) {
            null
          }
        }
        .sortedByDescending { it.updatedAt }
  }

  fun load(ctx: Context, id: String): AgentSession? =
      try {
        val f = fileFor(ctx, id)
        if (!f.isFile) null else AgentSession.fromJson(JSONObject(f.readText()))
      } catch (e: Throwable) {
        null
      }

  fun save(ctx: Context, session: AgentSession) {
    try {
      session.updatedAt = System.currentTimeMillis()
      fileFor(ctx, session.id).writeText(session.toJson().toString())
    } catch (e: Throwable) {
      // penyimpanan gagal tidak boleh mematikan agen
    }
  }

  fun delete(ctx: Context, id: String) {
    try {
      fileFor(ctx, id).delete()
    } catch (e: Throwable) {}
  }

  fun newId(): String = "s" + System.currentTimeMillis().toString(36)
}
