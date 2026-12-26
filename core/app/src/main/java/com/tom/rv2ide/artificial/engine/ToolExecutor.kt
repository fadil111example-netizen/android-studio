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

import com.tom.rv2ide.artificial.permissions.AIPermissionManager
import com.tom.rv2ide.utils.Environment
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Menjalankan tool yang diminta model. Semua akses berkas dibatasi oleh [AIPermissionManager].
 *
 * Hasil selalu berupa teks ringkas yang dikirim balik ke model sebagai pesan `tool`.
 */
class ToolExecutor(
    private val root: File,
    private val perms: AIPermissionManager,
    private val onFileWritten: (path: String, summary: String) -> Unit = { _, _ -> },
    /** Router tool MCP: (nama unik, argumen) -> hasil teks. `null` bila MCP tidak aktif. */
    private val mcpRouter: ((String, JSONObject) -> String)? = null,
) {

  /** Batas jumlah karakter yang dikirim balik ke model supaya konteks tidak meledak. */
  private val maxOutput = 48_000

  private val skipDirs =
      setOf(
          "build",
          ".gradle",
          ".git",
          ".idea",
          "node_modules",
          ".cxx",
          "intermediates",
          "generated",
          "composite-builds",
      )

  private val sourceExts =
      setOf(
          "kt",
          "kts",
          "java",
          "xml",
          "gradle",
          "toml",
          "properties",
          "json",
          "md",
          "js",
          "ts",
          "html",
          "css",
          "cpp",
          "c",
          "h",
          "smali",
          "yaml",
          "yml",
      )

  // ------------------------------------------------------------------ util path

  private fun resolve(path: String): File {
    val p = path.trim().ifEmpty { "." }
    val f = File(p)
    return if (f.isAbsolute) f else File(root, p)
  }

  private fun rel(path: String): String {
    val abs = resolve(path).canonicalPath
    val r = root.canonicalPath
    return if (abs.startsWith("$r/")) abs.removePrefix("$r/") else abs
  }

  private fun clamp(text: String): String =
      if (text.length <= maxOutput) text
      else text.take(maxOutput) + "\n… (output dipotong, ${text.length - maxOutput} karakter disembunyikan)"

  private fun walkProject(start: File = root, maxFiles: Int = 8000): List<File> {
    val out = ArrayList<File>()
    fun walk(dir: File) {
      if (out.size >= maxFiles) return
      val children = dir.listFiles() ?: return
      for (c in children) {
        if (out.size >= maxFiles) return
        if (c.isDirectory) {
          if (c.name in skipDirs || c.name.startsWith(".git")) continue
          walk(c)
        } else {
          out.add(c)
        }
      }
    }
    walk(start)
    return out
  }

  private fun looksBinary(f: File): Boolean {
    val ext = f.extension.lowercase()
    if (ext in sourceExts) return false
    return ext in setOf("png", "jpg", "jpeg", "webp", "gif", "apk", "aar", "jar", "zip", "so", "dex", "jks", "keystore", "ttf", "otf", "mp3", "mp4", "webm")
  }

  private fun numbered(lines: List<String>, start: Int): String =
      buildString {
        for ((i, line) in lines.withIndex()) {
          append((start + i).toString().padStart(5, ' '))
          append(" │ ")
          append(line)
          append('\n')
        }
      }

  // ------------------------------------------------------------------ eksekusi

  suspend fun execute(name: String, args: JSONObject): String =
      withContext(Dispatchers.IO) {
        try {
          when (name) {
            ToolSpecs.LIST_DIR -> listDir(args)
            ToolSpecs.GLOB -> glob(args)
            ToolSpecs.READ_FILE -> readFile(args)
            ToolSpecs.GREP -> grep(args)
            ToolSpecs.WRITE_FILE -> writeFile(args)
            ToolSpecs.EDIT_FILE -> editFile(args)
            ToolSpecs.SHELL -> shell(args)
            ToolSpecs.OUTLINE -> outline(args)
            ToolSpecs.MEMORY_SAVE -> memorySave(args)
            ToolSpecs.MEMORY_READ -> memoryRead()
            ToolSpecs.SKILL_SAVE -> skillSave(args)
            ToolSpecs.SKILL_USE -> skillUse(args)
            else ->
                if (name.startsWith("mcp__")) mcpCall(name, args)
                else "ERROR: tool '$name' tidak dikenal."
          }
        } catch (e: Throwable) {
          "ERROR menjalankan $name: ${e.javaClass.simpleName}: ${e.message}"
        }
      }

  // ------------------------------------------------------------------ MCP

  private fun mcpCall(name: String, args: JSONObject): String {
    val router = mcpRouter ?: return "ERROR: tidak ada server MCP yang aktif."
    return try {
      router(name, args)
    } catch (e: Throwable) {
      "ERROR MCP $name: ${e.javaClass.simpleName}: ${e.message}"
    }
  }

  // ------------------------------------------------------------------ baca / jelajah

  private fun listDir(args: JSONObject): String {
    val dir = resolve(args.optString("path", "."))
    if (!dir.exists()) return "ERROR: '$dir' tidak ada."
    if (!dir.isDirectory) return "ERROR: '$dir' bukan direktori."
    val entries = dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name })) ?: emptyList()
    if (entries.isEmpty()) return "(direktori kosong) $dir"
    return buildString {
      appendLine("Isi ${rel(args.optString("path", "."))} (${entries.size} entri):")
      entries.take(400).forEach { f ->
        if (f.isDirectory) appendLine("  📁 ${f.name}/")
        else appendLine("  📄 ${f.name}  (${f.length()} B)")
      }
      if (entries.size > 400) appendLine("  … dan ${entries.size - 400} entri lain")
    }
  }

  private fun glob(args: JSONObject): String {
    val pattern = args.optString("pattern").trim()
    if (pattern.isEmpty()) return "ERROR: 'pattern' wajib diisi."
    val regex = globToRegex(pattern)
    val hits = walkProject().filter { regex.matches(rel(it.path)) || regex.containsMatchIn(rel(it.path)) }
    if (hits.isEmpty()) return "Tidak ada file yang cocok dengan '$pattern'."
    return buildString {
      appendLine("${hits.size} file cocok dengan '$pattern':")
      hits.take(300).forEach { appendLine("  ${rel(it.path)}") }
      if (hits.size > 300) appendLine("  … dan ${hits.size - 300} file lain")
    }
  }

  private fun globToRegex(pattern: String): Regex {
    val sb = StringBuilder()
    var i = 0
    while (i < pattern.length) {
      val c = pattern[i]
      when {
        c == '*' && i + 1 < pattern.length && pattern[i + 1] == '*' -> {
          sb.append(".*")
          i++
          if (i + 1 < pattern.length && pattern[i + 1] == '/') i++
        }
        c == '*' -> sb.append("[^/]*")
        c == '?' -> sb.append("[^/]")
        c in "\\.[]{}()+-^$|" -> sb.append('\\').append(c)
        else -> sb.append(c)
      }
      i++
    }
    return Regex(sb.toString())
  }

  private fun readFile(args: JSONObject): String {
    val path = args.optString("path").trim()
    if (path.isEmpty()) return "ERROR: 'path' wajib diisi."
    val f = resolve(path)
    if (!f.exists()) return "ERROR: file '$path' tidak ditemukan. Cari dulu dengan glob/grep."
    if (f.isDirectory) return "ERROR: '$path' adalah direktori, gunakan list_dir."
    if (!perms.canRead(f.absolutePath)) return "ERROR: izin baca ditolak untuk '$path'."
    if (looksBinary(f)) return "ERROR: '$path' tampak berupa berkas biner (${f.length()} B)."
    if (f.length() > 1_500_000) return "ERROR: file terlalu besar (${f.length()} B). Pakai start_line/end_line."
    val text = f.readText()
    val lines = text.lines()
    val start = args.optInt("start_line", 0).coerceAtLeast(0)
    val end = args.optInt("end_line", 0)
    val sliced =
        when {
          start > 0 && end >= start -> {
            val from = (start - 1).coerceIn(0, (lines.size - 1).coerceAtLeast(0))
            val to = end.coerceIn(from + 1, lines.size)
            lines.subList(from, to)
          }
          start > 0 -> lines.drop(start - 1)
          else -> lines
        }
    val offset = if (start > 0) start else 1
    return clamp(
        buildString {
          appendLine("FILE: ${f.absolutePath}  (${lines.size} baris, ${f.length()} B)")
          append(numbered(sliced, offset))
        }
    )
  }

  private fun grep(args: JSONObject): String {
    val pattern = args.optString("pattern").trim()
    if (pattern.isEmpty()) return "ERROR: 'pattern' wajib diisi."
    val base = resolve(args.optString("path", "."))
    val include = args.optString("include").trim()
    val ctx = args.optInt("context", 0).coerceIn(0, 6)
    val regex =
        try {
          Regex(pattern)
        } catch (e: Throwable) {
          try {
            Regex(Regex.escape(pattern))
          } catch (e2: Throwable) {
            return "ERROR: pola tidak valid: ${e.message}"
          }
        }
    val includeRegex =
        if (include.isBlank()) null
        else {
          val p = if (include.contains('*')) include else "*.$include"
          globToRegex(p)
        }

    val files = if (base.isFile) listOf(base) else walkProject(base)
    val sb = StringBuilder()
    var matches = 0
    var scanned = 0

    outer@ for (f in files) {
      if (looksBinary(f) || f.length() > 800_000) continue
      if (includeRegex != null && !includeRegex.matches(f.name)) continue
      scanned++
      val lines =
          try {
            f.readLines()
          } catch (e: Throwable) {
            continue
          }
      for ((idx, line) in lines.withIndex()) {
        if (!regex.containsMatchIn(line)) continue
        matches++
        if (matches > 600) {
          sb.appendLine("… hasil dipotong setelah 600 kecocokan.")
          break@outer
        }
        val r = rel(f.path)
        if (ctx == 0) {
          sb.appendLine("$r:${idx + 1}: ${line.trim().take(240)}")
        } else {
          sb.appendLine("$r:${idx + 1}:")
          val from = (idx - ctx).coerceAtLeast(0)
          val to = (idx + ctx + 1).coerceAtMost(lines.size)
          for (k in from until to) {
            val mark = if (k == idx) ">" else " "
            sb.appendLine("  $mark ${(k + 1).toString().padStart(4, ' ')} │ ${lines[k].take(240)}")
          }
        }
      }
    }

    if (matches == 0) return "Tidak ada kecocokan untuk '$pattern' ($scanned file dipindai)."
    return clamp("${matches} kecocokan di $scanned file:\n" + sb.toString())
  }

  // ------------------------------------------------------------------ tulis / edit

  private fun writeFile(args: JSONObject): String {
    val path = args.optString("path").trim()
    val content = args.optString("content")
    if (path.isEmpty()) return "ERROR: 'path' wajib diisi."
    val f = resolve(path)
    if (!perms.canWrite(f.absolutePath)) return "ERROR: izin tulis ditolak untuk '${f.absolutePath}'."
    if (content.toByteArray().size > AIPermissionManager.MAX_WRITE_BYTES) {
      return "ERROR: isi file terlalu besar (>${AIPermissionManager.MAX_WRITE_BYTES} B)."
    }
    f.parentFile?.mkdirs()
    val existed = f.exists()
    if (existed && perms.isAutoBackupEnabled()) {
      try {
        val bak = File(f.parentFile, f.name + ".aibak")
        f.copyTo(bak, overwrite = true)
      } catch (e: Throwable) {
        // backup tidak fatal
      }
    }
    f.writeText(content)
    val summary = if (existed) "diperbarui" else "dibuat"
    onFileWritten(f.absolutePath, summary)
    val lineCount = content.count { it == '\n' } + 1
    return "OK: ${f.absolutePath} ${summary} ($lineCount baris, ${f.length()} B)."
  }

  private fun editFile(args: JSONObject): String {
    val path = args.optString("path").trim()
    val oldStr = args.optString("old_string")
    val newStr = args.optString("new_string")
    val all = args.optBoolean("replace_all", false)
    if (path.isEmpty()) return "ERROR: 'path' wajib diisi."
    if (oldStr.isEmpty()) return "ERROR: 'old_string' tidak boleh kosong; gunakan write_file untuk menimpa seluruh file."
    val f = resolve(path)
    if (!f.exists()) return "ERROR: file '$path' tidak ditemukan."
    if (!perms.canWrite(f.absolutePath)) return "ERROR: izin tulis ditolak untuk '${f.absolutePath}'."
    val text = f.readText()
    val occurrences = Regex(Regex.escape(oldStr)).findAll(text).count()
    if (occurrences == 0) {
      return "ERROR: 'old_string' tidak ditemukan di '$path'. Baca file dulu dengan read_file (perhatikan indentasi)."
    }
    if (occurrences > 1 && !all) {
      return "ERROR: 'old_string' muncul $occurrences kali. Perpanjang konteks agar unik atau set replace_all=true."
    }
    val updated = if (all) text.replace(oldStr, newStr) else text.replaceFirst(oldStr, newStr)
    if (perms.isAutoBackupEnabled()) {
      try {
        f.copyTo(File(f.parentFile, f.name + ".aibak"), overwrite = true)
      } catch (e: Throwable) {}
    }
    f.writeText(updated)
    onFileWritten(f.absolutePath, "diedit")
    val oldLines = text.lines().size
    val newLines = updated.lines().size
    return "OK: ${f.absolutePath} diedit (${occurrences} penggantian, $oldLines → $newLines baris)."
  }

  // ------------------------------------------------------------------ shell

  private suspend fun shell(args: JSONObject): String = withContext(Dispatchers.IO) {
    if (!perms.isShellAllowed()) return@withContext "ERROR: eksekusi shell dinonaktifkan di pengaturan AI Agent."
    val command = args.optString("command").trim()
    if (command.isEmpty()) return@withContext "ERROR: 'command' wajib diisi."
    val cwd = resolve(args.optString("cwd", "."))
    if (!cwd.isDirectory) return@withContext "ERROR: direktori kerja '${cwd.absolutePath}' tidak ada."
    val timeout = args.optInt("timeout", 120).coerceIn(5, 600)

    val candidates = listOf(Environment.BASH_SHELL, File("/system/bin/sh"), File("/bin/sh"))
    val bash = candidates.firstOrNull { it != null && it.exists() }
    if (bash == null) return@withContext "ERROR: shell tidak tersedia."

    val pb = ProcessBuilder(bash.absolutePath, "-c", command)
    pb.directory(cwd)
    pb.redirectErrorStream(true)
    try {
      val env = pb.environment()
      // JAVA_HOME, LD_LIBRARY_PATH, GRADLE_USER_HOME, TMPDIR, dll. agar java/gradle/node/python jalan.
      Environment.putEnvironment(env, false)
      env["HOME"] = Environment.HOME.absolutePath
      env["PREFIX"] = Environment.PREFIX.absolutePath
      env["PATH"] =
          listOf(
                  Environment.BIN_DIR.absolutePath,
                  File(Environment.PREFIX, "bin").absolutePath,
                  "/system/bin",
                  "/system/xbin",
                  "/vendor/bin",
              )
              .distinct()
              .joinToString(":")
      env["TMPDIR"] = File(Environment.PREFIX, "tmp").absolutePath
      env["LANG"] = "en_US.UTF-8"
      env["ANDROID_HOME"] = Environment.ANDROID_HOME.absolutePath
    } catch (e: Throwable) {
      // sebagian Environment mungkin belum siap; abaikan
    }

    val process =
        try {
          pb.start()
        } catch (e: Throwable) {
          return@withContext "ERROR: gagal menjalankan shell: ${e.message}"
        }
    // Baca output SECARA PARALEL. Dulu waitFor() dipanggil dulu, sehingga perintah dengan output
    // > 64 KB (mis. gradle/npm install) macet karena pipe penuh lalu kena timeout.
    val buffer = StringBuilder()
    val reader =
        Thread {
              try {
                process.inputStream.bufferedReader().use { r ->
                  val chunk = CharArray(4096)
                  while (true) {
                    val n = r.read(chunk)
                    if (n < 0) break
                    synchronized(buffer) {
                      // Sisakan ekor output terbaru saat terlalu besar.
                      if (buffer.length > 2_000_000) buffer.delete(0, 1_000_000)
                      buffer.append(chunk, 0, n)
                    }
                  }
                }
              } catch (e: Throwable) {}
            }
            .apply {
              isDaemon = true
              start()
            }
    val finished = process.waitFor(timeout.toLong(), TimeUnit.SECONDS)
    if (!finished) {
      try {
        process.destroyForcibly()
      } catch (e: Throwable) {}
      reader.join(500)
      val partial = synchronized(buffer) { buffer.toString() }
      return@withContext clamp(
          "ERROR: perintah melebihi batas $timeout detik dan dihentikan.\n$partial".trimEnd()
      )
    }
    reader.join(2000)
    val output = synchronized(buffer) { buffer.toString() }
    val code = process.exitValue()
    clamp("exit=$code\n$output".trimEnd())
  }

  // ------------------------------------------------------------------ outline proyek

  private fun outline(args: JSONObject): String {
    val base = resolve(args.optString("path", "."))
    val files = walkProject(base)
    val byExt = files.groupBy { it.extension.lowercase().ifEmpty { "(tanpa ekstensi)" } }
    val gradleMods =
        files.filter {
          (it.name == "build.gradle" || it.name == "build.gradle.kts") &&
              it.parentFile != base &&
              !it.path.contains("/build/")
        }

    val sb = StringBuilder()
    sb.appendLine("ROOT: ${base.absolutePath}")
    sb.appendLine("Total file sumber: ${files.size}")

    val languages =
        byExt.entries
            .filter { it.key in sourceExts }
            .sortedByDescending { it.value.size }
            .take(10)
            .joinToString(", ") { "${it.key}=${it.value.size}" }
    if (languages.isNotEmpty()) sb.appendLine("Komposisi: $languages")

    if (gradleMods.isNotEmpty()) {
      sb.appendLine("Modul Gradle: ${gradleMods.joinToString(", ") { rel(it.parentFile.path) }.take(600)}")
    }

    val settings = files.firstOrNull { it.name.startsWith("settings.gradle") }
    if (settings != null) {
      val text =
          try {
            settings.readText()
          } catch (e: Throwable) {
            ""
          }
      val includeRegex = Regex("""include\s*\(?([^\n)]+)""")
      includeRegex.findAll(text).take(3).forEach { m -> sb.appendLine("settings: ${m.value.trim().take(300)}") }
    }

    val manifests = files.filter { it.name == "AndroidManifest.xml" && !it.path.contains("/build/") }
    if (manifests.isNotEmpty()) {
      sb.appendLine("Manifest: ${manifests.joinToString(", ") { rel(it.path) }.take(400)}")
    }

    val biggest = files.filter { !looksBinary(it) }.sortedByDescending { it.length() }.take(12)
    if (biggest.isNotEmpty()) {
      sb.appendLine("File sumber terbesar:")
      biggest.forEach { sb.appendLine("  ${rel(it.path)} (${it.length()} B)") }
    }

    // Petunjuk lokasi kode utama supaya agen tahu harus mulai membaca di mana.
    val activityDirs =
        files.filter { it.name.endsWith("Activity.kt") || it.name.endsWith("Activity.java") }
            .map { rel(it.path) }
            .take(8)
    if (activityDirs.isNotEmpty()) {
      sb.appendLine("Activity terdeteksi:")
      activityDirs.forEach { sb.appendLine("  $it") }
    }

    return clamp(sb.toString())
  }

  // ------------------------------------------------------------------ memori & skill

  private fun memoryFile(): File = File(root, ".acs/ai-memory.json")

  private fun readMemoryMap(): MutableList<Pair<String, String>> {
    val f = memoryFile()
    if (!f.isFile) return mutableListOf()
    return try {
      val arr = org.json.JSONArray(f.readText())
      (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        val k = o.optString("key")
        if (k.isBlank()) null else k to o.optString("value")
      }.toMutableList()
    } catch (e: Throwable) {
      mutableListOf()
    }
  }

  private fun persistMemory(list: List<Pair<String, String>>) {
    val f = memoryFile()
    f.parentFile?.mkdirs()
    val arr = org.json.JSONArray()
    list.forEach { (k, v) -> arr.put(JSONObject().put("key", k).put("value", v)) }
    f.writeText(arr.toString())
  }

  private fun memorySave(args: JSONObject): String {
    val key = args.optString("key").trim()
    val value = args.optString("value").trim()
    if (key.isEmpty() || value.isEmpty()) return "ERROR: 'key' dan 'value' wajib diisi."
    val list = readMemoryMap()
    val idx = list.indexOfFirst { it.first.equals(key, true) }
    if (idx >= 0) list[idx] = key to value else list.add(key to value)
    persistMemory(list.takeLast(200))
    return "OK: memori '$key' disimpan (${list.size} catatan)."
  }

  private fun memoryRead(): String {
    val list = readMemoryMap()
    if (list.isEmpty()) return "Belum ada catatan memori untuk proyek ini."
    return clamp(buildString {
      appendLine("MEMORI PROYEK (${list.size} catatan):")
      list.forEach { (k, v) -> appendLine("• $k: ${v.take(400)}") }
    })
  }

  private fun skillFile(): File = File(root, ".acs/ai-skills.json")

  private fun readSkills(): MutableList<Pair<String, String>> {
    val f = skillFile()
    if (!f.isFile) return mutableListOf()
    return try {
      val arr = org.json.JSONArray(f.readText())
      (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        val k = o.optString("name")
        if (k.isBlank()) null else k to o.optString("body")
      }.toMutableList()
    } catch (e: Throwable) {
      mutableListOf()
    }
  }

  private fun skillSave(args: JSONObject): String {
    val name = args.optString("name").trim()
    val body = args.optString("body").trim()
    if (name.isEmpty() || body.isEmpty()) return "ERROR: 'name' dan 'body' wajib diisi."
    val list = readSkills()
    val idx = list.indexOfFirst { it.first.equals(name, true) }
    if (idx >= 0) list[idx] = name to body else list.add(name to body)
    val f = skillFile()
    f.parentFile?.mkdirs()
    val arr = org.json.JSONArray()
    list.takeLast(100).forEach { (k, v) -> arr.put(JSONObject().put("name", k).put("body", v)) }
    f.writeText(arr.toString())
    return "OK: skill '$name' disimpan (${list.size} skill)."
  }

  private fun skillUse(args: JSONObject): String {
    val name = args.optString("name").trim()
    val list = readSkills()
    if (list.isEmpty()) return "Belum ada skill tersimpan."
    if (name.isBlank()) {
      return "SKILL TERSIMPAN:\n" + list.joinToString("\n") { "• ${it.first}" }
    }
    val hit = list.firstOrNull { it.first.equals(name, true) }
        ?: list.firstOrNull { it.first.contains(name, true) }
        ?: return "Skill '$name' tidak ada. Tersedia: ${list.joinToString(", ") { it.first }}"
    return clamp("SKILL: ${hit.first}\n\n${hit.second}")
  }
}
