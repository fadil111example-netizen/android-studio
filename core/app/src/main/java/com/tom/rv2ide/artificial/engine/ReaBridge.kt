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

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Integrasi **REA — Reverse Engineer Anything** (https://github.com/morluto/rea).
 *
 * REA diekspos sebagai server MCP `rea` lewat [McpStdioBridge]. Tool-nya diberi awalan nama
 * `mcp__rea__…` sehingga kompatibel dengan router tool yang sudah ada, tanpa menyentuh atau
 * menimpa server MCP milik pengguna.
 *
 * Bila REA (Node/npx) tidak tersedia di perangkat, kelas ini tetap menyediakan satu tool
 * bawaan [LOCAL_ANALYZE] berbasis ZIP/DEX/string scan supaya kemampuan analisis dasar selalu
 * ada tanpa dependensi eksternal.
 */
object ReaBridge {

  /** Tool lokal yang selalu tersedia (tanpa Node.js). */
  const val LOCAL_ANALYZE = "mcp__rea__local_analyze"

  const val LOCAL_SCAN = "mcp__rea__local_scan"

  private val localTools: List<McpTool> =
      listOf(
          McpTool(
              name = "local_analyze",
              description =
                  "Analisis berkas aplikasi/arsip tanpa tool eksternal: APK/AAR/JAR/ZIP/DEX. " +
                      "Menampilkan struktur internal, kelas/berkas menarik, string penting, dan " +
                      "petunjuk cara kerja. Pakai ini dulu sebelum memanggil tool REA lain.",
              inputSchema =
                  JSONObject()
                      .put("type", "object")
                      .put(
                          "properties",
                          JSONObject()
                              .put(
                                  "path",
                                  JSONObject()
                                      .put("type", "string")
                                      .put("description", "Path absolut atau relatif ke root proyek."),
                              )
                              .put(
                                  "query",
                                  JSONObject()
                                      .put("type", "string")
                                      .put("description", "Kata kunci opsional, mis. nama fitur/simbol."),
                              ),
                      )
                      .put("required", JSONArray().put("path"))
                      .toString(),
              serverId = "rea",
          ),
          McpTool(
              name = "local_scan",
              description =
                  "Pindai folder proyek untuk berkas binary/arsip yang bisa dianalisis, " +
                      "lalu laporkan kandidat terbaik (APK, AAR, JAR, .so, .dex).",
              inputSchema =
                  JSONObject()
                      .put("type", "object")
                      .put(
                          "properties",
                          JSONObject()
                              .put(
                                  "dir",
                                  JSONObject()
                                      .put("type", "string")
                                      .put("description", "Folder yang dipindai; default root proyek."),
                              ),
                      )
                      .put("required", JSONArray())
                      .toString(),
              serverId = "rea",
          ),
      )

  /** Jumlah tool lokal yang selalu tersedia (tanpa Node.js). */
  fun localToolCount(): Int = localTools.size

  @Volatile private var remoteCache: List<McpTool>? = null

  @Volatile private var remoteChecked = false

  /** Waktu kegagalan terakhir; kegagalan tidak lagi di-cache selamanya (dicoba ulang tiap 30 dtk). */
  @Volatile private var lastFailureAt = 0L

  /** Semua tool REA: lokal selalu ada, remote (MCP) bila Node tersedia. */
  fun tools(workDir: File? = null): List<McpTool> {
    val out = ArrayList(localTools)
    out.addAll(remoteTools(workDir))
    return out
  }

  private fun str(desc: String) = JSONObject().put("type", "string").put("description", desc)

  /** Perantara mode ringkas: model mencari lalu memanggil tool REA, tidak membaca ratusan sekaligus. */
  private val metaTools: List<McpTool> =
      listOf(
          McpTool(
              "find",
              "Cari tool REA yang relevan (nama, deskripsi, skema argumen) dengan kata kunci, mis. " +
                  "'strings', 'procedures', 'decompile', 'segments'. Lalu jalankan lewat mcp__rea__call.",
              JSONObject()
                  .put("type", "object")
                  .put("properties", JSONObject().put("query", str("Kata kunci pencarian tool")))
                  .put("required", JSONArray().put("query"))
                  .toString(),
              "rea",
          ),
          McpTool(
              "call",
              "Jalankan satu tool REA dengan nama persis dari mcp__rea__find dan arguments sesuai skemanya.",
              JSONObject()
                  .put("type", "object")
                  .put(
                      "properties",
                      JSONObject()
                          .put("name", str("Nama tool REA persis"))
                          .put("arguments", JSONObject().put("type", "object").put("description", "Argumen tool")),
                  )
                  .put("required", JSONArray().put("name"))
                  .toString(),
              "rea",
          ),
      )

  /** Nonaktif -> kosong; terpasang + ringkas -> lokal + find/call; selain itu -> semua tool. */
  private fun specTools(workDir: File?): List<McpTool> {
    if (ReaInstaller.isDisabled()) return emptyList()
    if (ReaInstaller.isEnabled() && ReaInstaller.isCompact()) return localTools + metaTools
    return tools(workDir)
  }

  /** Spesifikasi tool untuk model. Tidak pernah melempar; kalau gagal, hanya tool lokal. */
  fun toolSpecs(workDir: File? = null): JSONArray {
    val arr = JSONArray()
    specTools(workDir).forEach { t ->
      val params = runCatching { JSONObject(t.inputSchema) }.getOrElse { JSONObject().put("type", "object") }
      arr.put(
          JSONObject()
              .put("type", "function")
              .put(
                  "function",
                  JSONObject()
                      .put("name", t.qualifiedName)
                      .put("description", t.description.take(900))
                      .put("parameters", params),
              )
      )
    }
    return arr
  }

  /** Coba hubungi server MCP REA; hasil di-cache agar tidak start Node berkali-kali. */
  private fun remoteTools(workDir: File?): List<McpTool> {
    if (remoteChecked) {
      if (remoteCache != null || System.currentTimeMillis() - lastFailureAt < 30_000L) {
        return remoteCache ?: emptyList()
      }
    }
    synchronized(this) {
      if (remoteChecked && (remoteCache != null || System.currentTimeMillis() - lastFailureAt < 30_000L)) {
        return remoteCache ?: emptyList()
      }
      if (ReaInstaller.isEnabled()) {
        val viaBridge =
            runCatching { if (ReaInstaller.ensureBridge()) McpClient.listTools(bridgeServer) else null }
                .getOrNull()
        remoteCache = viaBridge?.map { it.copy(serverId = "rea") }
        if (viaBridge == null) lastFailureAt = System.currentTimeMillis()
        remoteChecked = true
        return remoteCache ?: emptyList()
      }
      val server = McpStdioBridge.find("rea")
      if (server == null) {
        remoteChecked = true
        return emptyList()
      }
      val list =
          runCatching { McpStdioBridge.listTools(server, workDir?.absolutePath) }.getOrNull()
      remoteCache = list?.map { it.copy(serverId = "rea") }
      if (list == null) lastFailureAt = System.currentTimeMillis()
      remoteChecked = true
      return remoteCache ?: emptyList()
    }
  }

  fun invalidate() {
    remoteChecked = false
    remoteCache = null
    lastFailureAt = 0L
  }

  /** Router untuk nama `mcp__rea__*`. */
  fun route(qualifiedName: String, args: JSONObject, root: File?): String {
    if (!qualifiedName.startsWith("mcp__rea__")) {
      return "ERROR: server MCP tidak ditemukan untuk tool ini."
    }
    if (ReaInstaller.isDisabled()) {
      return "ERROR: REA sedang dinonaktifkan. Aktifkan di Pengaturan AI Agent > Reverse engineering (REA)."
    }
    val name = qualifiedName.removePrefix("mcp__rea__")
    return when (name) {
      "local_analyze" -> localAnalyze(args, root)
      "local_scan" -> localScan(args, root)
      "find" -> findTools(args.optString("query"), root)
      "call" -> callTool(args, root)
      else -> routeRemote(name, args, root)
    }
  }

  private fun findTools(query: String, root: File?): String {
    val all = remoteTools(root)
    if (all.isEmpty()) return "Tool REA lengkap belum tersedia. " + hint()
    val words = query.lowercase().split(Regex("[^a-z0-9_]+")).filter { it.length >= 2 }
    val ranked =
        all.map { t ->
              val hay = (t.name + " " + t.description).lowercase()
              t to words.count { hay.contains(it) }
            }
            .filter { words.isEmpty() || it.second > 0 }
            .sortedByDescending { it.second }
            .take(10)
    if (ranked.isEmpty()) return "Tidak ada tool cocok untuk '$query'. Coba kata kunci lain (total ${all.size} tool)."
    val sb = StringBuilder("TOOL REA COCOK (${ranked.size} dari ${all.size}); jalankan dengan mcp__rea__call:\n")
    ranked.forEach { (t, _) ->
      sb.appendLine("- ${t.name}: ${t.description.replace('\n', ' ').take(160)}")
      sb.appendLine("  skema: ${t.inputSchema.take(700)}")
    }
    return sb.toString()
  }

  private fun callTool(args: JSONObject, root: File?): String {
    val name = args.optString("name").removePrefix("mcp__rea__")
    if (name.isBlank()) return "ERROR: argumen 'name' wajib diisi (lihat mcp__rea__find)."
    if (name == "find" || name == "call") return "ERROR: 'call' hanya untuk tool REA, bukan find/call."
    val raw = args.opt("arguments")
    val inner =
        when (raw) {
          is JSONObject -> raw
          is String -> runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
          else -> JSONObject()
        }
    return when (name) {
      "local_analyze" -> localAnalyze(inner, root)
      "local_scan" -> localScan(inner, root)
      else -> routeRemote(name, inner, root)
    }
  }

  private val bridgeServer = McpServer("rea", "REA", ReaInstaller.BRIDGE_URL)

  private fun routeRemote(name: String, args: JSONObject, root: File?): String {
    if (ReaInstaller.isEnabled()) {
      if (!ReaInstaller.ensureBridge()) {
        return "ERROR: Nexus Bridge (Ubuntu proot) belum berjalan. Log: ${ReaInstaller.bridgeLog().absolutePath}"
      }
      return try {
        McpClient.call(bridgeServer, name, args, true)
      } catch (e: Throwable) {
        "ERROR REA ($name): ${e.message}"
      }
    }
    val server =
        McpStdioBridge.find("rea")
            ?: return "ERROR: server REA tidak tersedia. " + hint()
    return try {
      McpStdioBridge.call(server, name, args, root?.absolutePath)
    } catch (e: Throwable) {
      "ERROR REA ($name): ${e.message}. " + hint()
    }
  }

  private fun hint(): String =
      "Pasang Node.js (di Terminal: acs-runtime install node) agar tool REA lengkap (bedah binary, " +
          "JS/Electron, .NET, website) bisa dipakai. Tool local_analyze & local_scan tetap berfungsi."

  // ------------------------------------------------------------------ tool lokal

  private fun localAnalyze(args: JSONObject, root: File?): String {
    val path = args.optString("path")
    if (path.isBlank()) return "ERROR: argumen 'path' wajib diisi."
    val file = File(path).let { if (it.isAbsolute) it else File(root ?: File("."), path) }
    if (!file.exists()) return "ERROR: berkas tidak ditemukan: ${file.absolutePath}"

    val lower = file.name.lowercase()
    val isArchive =
        lower.endsWith(".apk") ||
            lower.endsWith(".aar") ||
            lower.endsWith(".jar") ||
            lower.endsWith(".zip") ||
            lower.endsWith(".xapk") ||
            lower.endsWith(".apks")
    if (!isArchive) {
      return "ERROR: analisis lokal hanya mendukung APK/AAR/JAR/ZIP. Untuk berkas lain gunakan " +
          "read_file (teks) atau tool REA eksternal."
    }

    val query = args.optString("query").lowercase()
    val sb = StringBuilder()
    sb.appendLine("ANALISIS: ${file.name} (${file.length() / 1024} KB)")
    sb.appendLine()

    val entries = ArrayList<String>()
    val interesting = ArrayList<String>()
    val strings = LinkedHashSet<String>()

    runCatching {
      java.util.zip.ZipFile(file).use { zip ->
        val en = zip.entries()
        var count = 0
        while (en.hasMoreElements() && count < 4000) {
          val e = en.nextElement()
          if (e.isDirectory) continue
          count++
          entries.add(e.name)
          val n = e.name
          if (n.startsWith("classes") && n.endsWith(".dex")) interesting.add(n)
          if (n.endsWith(".so")) interesting.add(n)
          if (n == "AndroidManifest.xml" || n == "META-INF/MANIFEST.MF") interesting.add(n)
          if (n.startsWith("assets/") && (n.endsWith(".json") || n.endsWith(".js") || n.endsWith(".html"))) {
            interesting.add(n)
          }
          // Cari string penting di berkas teks kecil & manifest biner.
          val ext = n.substringAfterLast('.', "").lowercase()
          if ((ext == "xml" || ext == "json" || ext == "js" || ext == "txt" || ext == "properties") &&
              e.size in 1..200_000) {
            runCatching {
                  zip.getInputStream(e).bufferedReader().readText().let { body ->
                    if (query.isNotBlank() && !body.lowercase().contains(query)) return@runCatching
                    Regex("[\"'>]([A-Za-z0-9_./:@-]{6,90})[\"'<]")
                        .findAll(body)
                        .take(40)
                        .forEach { m -> if (strings.size < 400) strings.add(m.groupValues[1]) }
                  }
                }
                .getOrNull()
          }
        }
        sb.appendLine("TOTAL ENTRI: $count")
        sb.appendLine()
        sb.appendLine("BERKAS PENTING:")
        interesting.distinct().take(80).forEach { sb.appendLine("  $it") }
        sb.appendLine()

        if (query.isNotBlank()) {
          sb.appendLine("COCOK DENGAN '${args.optString("query")}':")
          entries.filter { it.lowercase().contains(query) }.take(60).forEach { sb.appendLine("  $it") }
          sb.appendLine()
        }

        if (strings.isNotEmpty()) {
          sb.appendLine("STRING MENARIK:")
          strings.take(120).forEach { sb.appendLine("  $it") }
          sb.appendLine()
        }

        sb.appendLine("LANGKAH LANJUT:")
        sb.appendLine("- Baca AndroidManifest.xml untuk aktivitas/izin (unzip -p <apk> AndroidManifest.xml).")
        sb.appendLine("- Baca classes*.dex dengan tool REA (dex) untuk daftar kelas & method.")
        sb.appendLine("- Cari nama fitur dengan query agar hasil lebih sempit.")
      }
    }
        .onFailure { e ->
          return "ERROR membaca arsip: ${e.message}"
        }

    return sb.toString().take(60_000)
  }

  private fun localScan(args: JSONObject, root: File?): String {
    val dirArg = args.optString("dir")
    val dir =
        if (dirArg.isBlank()) root ?: return "ERROR: root proyek tidak diketahui."
        else File(dirArg).let { if (it.isAbsolute) it else File(root ?: File("."), dirArg) }
    if (!dir.isDirectory) return "ERROR: folder tidak ditemukan: ${dir.absolutePath}"

    val found = ArrayList<Pair<String, Long>>()
    val skip = setOf(".git", "build", ".gradle", "node_modules", ".idea", ".cxx", "__pycache__")
    val stack = ArrayDeque<File>()
    stack.add(dir)
    var visited = 0
    while (stack.isNotEmpty() && visited < 20_000) {
      val cur = stack.removeLast()
      visited++
      val children = runCatching { cur.listFiles() }.getOrNull() ?: continue
      for (c in children) {
        if (c.isDirectory) {
          if (c.name !in skip) stack.add(c)
        } else {
          val n = c.name.lowercase()
          if (n.endsWith(".apk") || n.endsWith(".aar") || n.endsWith(".jar") || n.endsWith(".zip") ||
              n.endsWith(".so") || n.endsWith(".dex") || n.endsWith(".xapk")) {
            found.add(c.absolutePath to c.length())
          }
        }
      }
    }
    if (found.isEmpty()) {
      return "Tidak ada kandidat binary/arsip di ${dir.absolutePath}. " +
          "Letakkan APK/AAR/JAR/ZIP di proyek lalu panggil lagi."
    }
    val sb = StringBuilder()
    sb.appendLine("KANDIDAT ANALISIS DI ${dir.absolutePath} (${found.size}):")
    found.sortedByDescending { it.second }.take(60).forEach { (p, size) ->
      sb.appendLine("  ${p.removePrefix(dir.absolutePath).trimStart('/')}  (${size / 1024} KB)")
    }
    sb.appendLine()
    sb.appendLine("Panggil local_analyze dengan salah satu path di atas untuk membedahnya.")
    return sb.toString()
  }
}
