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
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.artificial.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/**
 * Lampiran yang dikirim pengguna bersama pesan.
 *
 * [text] berisi isi yang sudah diubah menjadi teks (berkas kode, daftar isi ZIP, ringkasan folder).
 * [imageBase64] hanya terisi untuk gambar dan dipakai model vision.
 */
data class ChatAttachment(
    val name: String,
    val kind: Kind,
    val text: String = "",
    val imageBase64: String? = null,
    val bytes: Int = 0,
    val entries: Int = 0,
) {
  enum class Kind {
    FILE,
    IMAGE,
    FOLDER,
    ARCHIVE,
  }

  /** Label singkat untuk chip lampiran. */
  val sizeLabel: String
    get() =
        when {
          bytes <= 0 -> ""
          bytes < 1024 -> "$bytes B"
          bytes < 1024 * 1024 -> "${bytes / 1024} KB"
          else -> String.format("%.1f MB", bytes / 1024.0 / 1024.0)
        }
}

/**
 * Membaca lampiran apa pun menjadi sesuatu yang bisa dipahami model.
 *
 * Semua pembacaan dilakukan di luar thread UI (dipanggil dari IO) dan dibatasi ukurannya agar
 * konteks model tidak meledak serta aplikasi tetap ringan di ponsel.
 */
object AttachmentReader {

  /** Batas teks yang dikirim ke model per lampiran. */
  const val MAX_TEXT = 220_000

  /** Batas ukuran berkas yang mau dibaca sebagai teks. */
  const val MAX_FILE_BYTES = 4L * 1024 * 1024

  /** Batas gambar (setelah dikompres ulang). */
  private const val MAX_IMAGE_EDGE = 1280

  /** Batas jumlah entri yang dibaca dari ZIP/folder. */
  private const val MAX_ENTRIES = 400

  private val codeExts =
      setOf(
          "kt", "kts", "java", "xml", "gradle", "properties", "json", "md", "txt", "yml", "yaml",
          "toml", "js", "ts", "tsx", "jsx", "html", "htm", "css", "scss", "py", "rb", "go", "rs",
          "c", "h", "cc", "cpp", "hpp", "cs", "php", "sh", "bat", "sql", "pro", "cmake", "so",
          "smali", "dex", "kt.dts", "txt", "csv", "log", "ini", "conf", "env", "gitignore",
      )

  private val skipDirs =
      setOf(
          "build", ".gradle", ".git", ".idea", "node_modules", ".cxx", "intermediates",
          "generated", "composite-builds", ".kotlin", "__pycache__", ".dart_tool",
      )

  /** Baca berkas dari [uri]. Menentukan gambar/teks/ZIP secara otomatis. */
  fun fromUri(ctx: Context, uri: Uri): ChatAttachment {
    val name = displayName(ctx, uri)
    val size = sizeOf(ctx, uri)
    val lower = name.lowercase()

    if (isImage(lower)) {
      val base64 = readImage(ctx, uri)
      return ChatAttachment(name = name, kind = ChatAttachment.Kind.IMAGE, imageBase64 = base64, bytes = size.toInt())
    }

    if (lower.endsWith(".zip") || lower.endsWith(".jar") || lower.endsWith(".aar") || lower.endsWith(".apk")) {
      return fromZip(ctx, uri, name, size)
    }

    val text =
        if (size > MAX_FILE_BYTES) {
          "Berkas terlalu besar untuk dibaca penuh (${size / 1024} KB). Minta pengguna memilih berkas lain " +
              "atau sebutkan bagian yang ingin dilihat."
        } else {
          runCatching { readText(ctx, uri) }.getOrElse { "Gagal membaca berkas: ${it.message}" }
        }

    return ChatAttachment(
        name = name,
        kind = ChatAttachment.Kind.FILE,
        text = text.take(MAX_TEXT),
        bytes = size.toInt(),
    )
  }

  /** Baca folder proyek: daftar berkas + isi berkas teks terpenting. */
  fun fromFolder(dir: File, maxFiles: Int = 60): ChatAttachment {
    val sb = StringBuilder()
    val files = ArrayList<File>()
    collectFiles(dir, files, skipDirs, maxFiles * 4)

    sb.appendLine("DAFTAR FOLDER: ${dir.absolutePath}")
    sb.appendLine("Total berkas ditemukan: ${files.size}")
    sb.appendLine()
    sb.appendLine("STRUKTUR:")
    files.take(MAX_ENTRIES).forEach { f ->
      val rel = f.absolutePath.removePrefix(dir.absolutePath).trimStart('/')
      sb.appendLine("  $rel (${f.length()} B)")
    }
    sb.appendLine()
    sb.appendLine("ISI BERKAS PENTING:")
    var used = 0
    for (f in files) {
      if (used >= maxFiles) break
      val ext = f.extension.lowercase()
      if (ext !in codeExts) continue
      if (f.length() > MAX_FILE_BYTES) continue
      val body = runCatching { f.readText() }.getOrNull() ?: continue
      if (body.isBlank()) continue
      val rel = f.absolutePath.removePrefix(dir.absolutePath).trimStart('/')
      val block = "\n--- $rel ---\n" + body.take(8000)
      if (sb.length + block.length > MAX_TEXT) break
      sb.append(block)
      used++
    }
    return ChatAttachment(
        name = dir.name,
        kind = ChatAttachment.Kind.FOLDER,
        text = sb.toString().take(MAX_TEXT),
        entries = files.size,
    )
  }

  /** Baca semua berkas teks di dalam ZIP tanpa menulis ke disk (aman & cepat). */
  private fun fromZip(ctx: Context, uri: Uri, name: String, size: Long): ChatAttachment {
    val sb = StringBuilder()
    var count = 0
    val contentResolver = ctx.contentResolver
    runCatching {
      contentResolver.openInputStream(uri)?.use { input ->
        ZipInputStream(input.buffered()).use { zip ->
          var entry = zip.nextEntry
          while (entry != null && count < MAX_ENTRIES) {
            val entryName = entry.name
            if (!entry.isDirectory && entryName.isNotBlank() && !isSkipped(entryName)) {
              val ext = entryName.substringAfterLast('.', "").lowercase()
              if (ext in codeExts) {
                val body =
                    runCatching {
                          val buf = ByteArrayOutputStream()
                          val chunk = ByteArray(8 * 1024)
                          var total = 0L
                          while (true) {
                            val read = zip.read(chunk)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_FILE_BYTES) break
                            buf.write(chunk, 0, read)
                          }
                          buf.toString("UTF-8")
                        }
                        .getOrNull()
                if (!body.isNullOrBlank() && sb.length < MAX_TEXT) {
                  val block = "\n--- $entryName (${entry.size} B) ---\n" + body.take(6000)
                  if (sb.length + block.length <= MAX_TEXT) sb.append(block)
                }
              }
              count++
            }
            zip.closeEntry()
            entry = zip.nextEntry
          }
        }
      }
    }
        .onFailure { e ->
          sb.appendLine("Gagal membaca arsip: ${e.message}")
        }

    val header =
        buildString {
          appendLine("ARSIP: $name (${size / 1024} KB)")
          appendLine("Entri teks yang dibaca: $count")
          appendLine()
        }
    return ChatAttachment(
        name = name,
        kind = ChatAttachment.Kind.ARCHIVE,
        text = (header + sb.toString()).take(MAX_TEXT),
        bytes = size.toInt(),
        entries = count,
    )
  }

  private fun isSkipped(path: String): Boolean {
    val parts = path.split('/')
    return parts.any { it in skipDirs }
  }

  private fun collectFiles(dir: File, out: MutableList<File>, skip: Set<String>, limit: Int) {
    val stack = ArrayDeque<File>()
    stack.add(dir)
    while (stack.isNotEmpty() && out.size < limit) {
      val cur = stack.removeLast()
      val children = runCatching { cur.listFiles() }.getOrNull() ?: continue
      for (c in children) {
        if (c.isDirectory) {
          if (c.name !in skip) stack.add(c)
        } else if (c.length() < MAX_FILE_BYTES) {
          out.add(c)
        }
      }
    }
  }

  private fun isImage(lower: String): Boolean =
      lower.endsWith(".png") ||
          lower.endsWith(".jpg") ||
          lower.endsWith(".jpeg") ||
          lower.endsWith(".webp") ||
          lower.endsWith(".gif") ||
          lower.endsWith(".bmp") ||
          lower.endsWith(".heic")

  /** Baca gambar, perkecil bila perlu, lalu encode base64 (JPEG 82%). */
  private fun readImage(ctx: Context, uri: Uri): String? {
    val resolver = ctx.contentResolver
    val bounds =
        BitmapFactory.Options().apply {
          inJustDecodeBounds = true
        }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    var scale = 1
    while (bounds.outWidth / scale > MAX_IMAGE_EDGE || bounds.outHeight / scale > MAX_IMAGE_EDGE) {
      scale *= 2
    }
    val opts =
        BitmapFactory.Options().apply {
          inSampleSize = scale
        }
    val bitmap =
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
    if (!bitmap.isRecycled) bitmap.recycle()
    return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
  }

  private fun readText(ctx: Context, uri: Uri): String =
      ctx.contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() }.orEmpty()

  private fun displayName(ctx: Context, uri: Uri): String {
    runCatching {
      ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
          val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
          if (idx >= 0) return c.getString(idx) ?: "lampiran"
        }
      }
    }
    return uri.lastPathSegment?.substringAfterLast('/') ?: "lampiran"
  }

  private fun sizeOf(ctx: Context, uri: Uri): Long {
    runCatching {
      ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
          val idx = c.getColumnIndex(OpenableColumns.SIZE)
          if (idx >= 0 && !c.isNull(idx)) return c.getLong(idx)
        }
      }
    }
    return 0
  }
}
