/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */

package com.tom.rv2ide.artificial.engine

import java.io.File
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sistem plugin Android Code Studio.
 *
 * Satu plugin = satu folder berisi `plugin.json`. Plugin dicari di:
 *  - `~/.acs/plugins/<id>/plugin.json`            (global, dipasang lewat `acs-plugin install`)
 *  - `<proyek>/.acs/plugins/<id>/plugin.json`     (khusus proyek)
 *
 * Contoh `plugin.json`:
 * ```
 * {
 *   "id": "ghidra", "name": "Ghidra Headless", "version": "1.0.0",
 *   "description": "Bedah binary dengan Ghidra",
 *   "prompt": "Gunakan tool ghidra untuk menganalisis binary ELF/APK.",
 *   "tools": [{
 *     "name": "analyze", "description": "Analisis binary",
 *     "command": "bash {{plugin_dir}}/analyze.sh {{path}}",
 *     "timeout": 300,
 *     "parameters": { "path": { "type": "string", "description": "Path binary", "required": true } }
 *   }],
 *   "mcpServers": [{ "id": "main", "command": "npx", "args": ["-y", "some-mcp@latest"], "env": {} }],
 *   "skills": [{ "name": "reverse-apk", "steps": "1. apktool d ..." }]
 * }
 * ```
 * Plugin dimatikan dengan membuat berkas `.disabled` di folder plugin (`acs-plugin disable <id>`).
 */
object PluginManager {

  data class Param(val name: String, val type: String, val description: String, val required: Boolean)

  data class PluginTool(
      val name: String,
      val description: String,
      val command: String,
      val timeoutSec: Int,
      val params: List<Param>,
  )

  data class Plugin(
      val id: String,
      val name: String,
      val version: String,
      val description: String,
      val prompt: String,
      val dir: File,
      val enabled: Boolean,
      val tools: List<PluginTool>,
      val mcp: List<McpStdioBridge.StdioServer>,
      val skills: List<Pair<String, String>>,
  )

  private const val TOOL_PREFIX = "plugin__"

  private fun clean(s: String): String = s.replace(Regex("[^a-zA-Z0-9]"), "_")

  // ------------------------------------------------------------------ pemindaian

  fun all(projectRoot: File? = null): List<Plugin> {
    val dirs = ArrayList<File>()
    dirs.add(AcsEnv.pluginsDir())
    if (projectRoot != null) dirs.add(File(projectRoot, ".acs/plugins"))
    val out = LinkedHashMap<String, Plugin>()
    for (base in dirs) {
      val children = base.listFiles { f -> f.isDirectory } ?: continue
      for (dir in children.sortedBy { it.name }) {
        val p = runCatching { parse(dir) }.getOrNull() ?: continue
        out[p.id] = p
      }
    }
    return out.values.toList()
  }

  fun enabled(projectRoot: File? = null): List<Plugin> = all(projectRoot).filter { it.enabled }

  private fun parse(dir: File): Plugin? {
    val manifest = File(dir, "plugin.json")
    if (!manifest.isFile) return null
    val o = JSONObject(manifest.readText())
    val id = clean(o.optString("id", dir.name).ifBlank { dir.name })
    val tools = ArrayList<PluginTool>()
    o.optJSONArray("tools")?.let { arr ->
      for (i in 0 until arr.length()) {
        val t = arr.optJSONObject(i) ?: continue
        val name = clean(t.optString("name"))
        val cmd = t.optString("command")
        if (name.isBlank() || cmd.isBlank()) continue
        val params = ArrayList<Param>()
        t.optJSONObject("parameters")?.let { po ->
          for (key in po.keys()) {
            val pd = po.optJSONObject(key) ?: continue
            params.add(
                Param(
                    key,
                    pd.optString("type", "string"),
                    pd.optString("description"),
                    pd.optBoolean("required", false),
                )
            )
          }
        }
        tools.add(
            PluginTool(
                name = name,
                description = t.optString("description"),
                command = cmd,
                timeoutSec = t.optInt("timeout", 120).coerceIn(5, 1800),
                params = params,
            )
        )
      }
    }
    val servers = ArrayList<McpStdioBridge.StdioServer>()
    o.optJSONArray("mcpServers")?.let { arr ->
      for (i in 0 until arr.length()) {
        val m = arr.optJSONObject(i) ?: continue
        val command = m.optString("command")
        if (command.isBlank()) continue
        val args = ArrayList<String>()
        m.optJSONArray("args")?.let { a -> for (k in 0 until a.length()) args.add(a.optString(k)) }
        val env = HashMap<String, String>()
        m.optJSONObject("env")?.let { e -> for (key in e.keys()) env[key] = e.optString(key) }
        val sid = clean(id + "_" + m.optString("id", "main"))
        servers.add(McpStdioBridge.StdioServer(id = sid, command = command, args = args, env = env))
      }
    }
    val skills = ArrayList<Pair<String, String>>()
    o.optJSONArray("skills")?.let { arr ->
      for (i in 0 until arr.length()) {
        val s = arr.optJSONObject(i) ?: continue
        skills.add(s.optString("name") to s.optString("steps"))
      }
    }
    return Plugin(
        id = id,
        name = o.optString("name", id),
        version = o.optString("version", "0"),
        description = o.optString("description"),
        prompt = o.optString("prompt"),
        dir = dir,
        enabled = !File(dir, ".disabled").exists(),
        tools = tools,
        mcp = servers,
        skills = skills,
    )
  }

  // ------------------------------------------------------------------ integrasi MCP

  /** Server MCP stdio milik plugin aktif (dipakai [McpStdioBridge.find]). */
  fun mcpServers(): List<McpStdioBridge.StdioServer> =
      try {
        enabled().flatMap { it.mcp }
      } catch (e: Throwable) {
        emptyList()
      }

  private val mcpCache = HashMap<String, Pair<Long, List<McpTool>>>()

  private fun mcpTools(server: McpStdioBridge.StdioServer, root: File?): List<McpTool> {
    synchronized(mcpCache) {
      val c = mcpCache[server.id]
      if (c != null && System.currentTimeMillis() - c.first < 120_000L) return c.second
    }
    val list = runCatching { McpStdioBridge.listTools(server, root?.absolutePath) }.getOrNull()
    synchronized(mcpCache) {
      // kegagalan hanya di-cache singkat supaya instalasi runtime baru langsung terdeteksi
      val ttlShift = if (list == null) 100_000L else 0L
      mcpCache[server.id] = (System.currentTimeMillis() - ttlShift) to (list ?: emptyList())
    }
    return list ?: emptyList()
  }

  fun invalidate() {
    synchronized(mcpCache) { mcpCache.clear() }
  }

  // ------------------------------------------------------------------ spesifikasi untuk model

  fun toolSpecs(projectRoot: File?): JSONArray {
    val arr = JSONArray()
    for (p in enabled(projectRoot)) {
      for (t in p.tools) {
        val props = JSONObject()
        val req = JSONArray()
        for (pa in t.params) {
          props.put(
              pa.name,
              JSONObject().put("type", pa.type.ifBlank { "string" }).put("description", pa.description),
          )
          if (pa.required) req.put(pa.name)
        }
        val params =
            JSONObject().put("type", "object").put("properties", props).put("required", req)
        arr.put(
            JSONObject()
                .put("type", "function")
                .put(
                    "function",
                    JSONObject()
                        .put("name", "${TOOL_PREFIX}${p.id}__${t.name}")
                        .put("description", "[plugin ${p.name}] ${t.description}".take(900))
                        .put("parameters", params),
                )
        )
      }
      for (server in p.mcp) {
        val tools = mcpTools(server, projectRoot)
        val specs = McpStdioBridge.toolSpecs(server, tools)
        for (i in 0 until specs.length()) arr.put(specs.getJSONObject(i))
      }
    }
    return arr
  }

  /** Teks tambahan untuk system prompt: instruksi + skill dari plugin aktif. */
  fun promptExtra(projectRoot: File?): String {
    val list = enabled(projectRoot)
    if (list.isEmpty()) return ""
    return buildString {
      appendLine()
      appendLine("PLUGIN AKTIF:")
      for (p in list) {
        appendLine("- ${p.name} v${p.version}: ${p.description}".trim())
        if (p.prompt.isNotBlank()) appendLine("  Petunjuk: ${p.prompt.trim()}")
        for ((n, steps) in p.skills) if (n.isNotBlank()) appendLine("  Skill '$n': ${steps.trim()}")
      }
    }
  }

  // ------------------------------------------------------------------ eksekusi

  /** Nama MCP plugin? (`mcp__<serverId>__tool`) */
  private fun findMcpServer(qualified: String): McpStdioBridge.StdioServer? {
    val body = qualified.removePrefix("mcp__")
    val sep = body.indexOf("__")
    if (sep <= 0) return null
    val key = body.substring(0, sep)
    return mcpServers().firstOrNull { clean(it.id) == key }
  }

  /** Mengembalikan `null` bila [name] bukan milik plugin (supaya router lain bisa mencoba). */
  fun route(name: String, args: JSONObject, root: File?, shellAllowed: Boolean): String? {
    if (name.startsWith("mcp__")) {
      val server = findMcpServer(name) ?: return null
      val tool = name.removePrefix("mcp__").substringAfter("__")
      return try {
        McpStdioBridge.call(server, tool, args, root?.absolutePath)
      } catch (e: Throwable) {
        "ERROR plugin MCP ($tool): ${e.message}"
      }
    }
    if (!name.startsWith(TOOL_PREFIX)) return null
    if (!shellAllowed) return "ERROR: eksekusi shell dinonaktifkan di pengaturan AI Agent."
    val rest = name.removePrefix(TOOL_PREFIX)
    val sep = rest.indexOf("__")
    if (sep <= 0) return "ERROR: nama tool plugin tidak valid: $name"
    val pid = rest.substring(0, sep)
    val tname = rest.substring(sep + 2)
    val plugin = enabled(root).firstOrNull { it.id == pid } ?: return "ERROR: plugin '$pid' tidak aktif."
    val tool = plugin.tools.firstOrNull { it.name == tname } ?: return "ERROR: tool '$tname' tidak ada di plugin '$pid'."
    return runTool(plugin, tool, args, root)
  }

  private fun runTool(plugin: Plugin, tool: PluginTool, args: JSONObject, root: File?): String {
    var cmd = tool.command
    cmd = cmd.replace("{{plugin_dir}}", AcsEnv.quote(plugin.dir.absolutePath))
    cmd = cmd.replace("{{project}}", AcsEnv.quote(root?.absolutePath ?: plugin.dir.absolutePath))
    for (p in tool.params) {
      val v = if (args.has(p.name)) args.opt(p.name)?.toString().orEmpty() else ""
      if (p.required && v.isBlank()) return "ERROR: parameter '${p.name}' wajib diisi."
      cmd = cmd.replace("{{${p.name}}}", AcsEnv.quote(v))
    }
    if (cmd.contains("{{")) {
      cmd = cmd.replace(Regex("\\{\\{[a-zA-Z0-9_]+\\}\\}"), "''")
    }
    val workDir = if (root != null && root.isDirectory) root else plugin.dir
    val pb = AcsEnv.processFor(cmd, workDir)
    pb.redirectErrorStream(true)
    pb.environment()["ACS_PLUGIN_DIR"] = plugin.dir.absolutePath
    pb.environment()["ACS_PROJECT"] = root?.absolutePath.orEmpty()
    val process =
        try {
          pb.start()
        } catch (e: Throwable) {
          return "ERROR: gagal menjalankan plugin: ${e.message}"
        }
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
                      if (buffer.length > 1_000_000) buffer.delete(0, 500_000)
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
    val finished = process.waitFor(tool.timeoutSec.toLong(), TimeUnit.SECONDS)
    if (!finished) {
      runCatching { process.destroyForcibly() }
      reader.join(500)
      return "ERROR: plugin melebihi batas ${tool.timeoutSec} detik.\n" +
          synchronized(buffer) { buffer.toString().takeLast(20_000) }
    }
    reader.join(2000)
    val out = synchronized(buffer) { buffer.toString() }.takeLast(40_000)
    return "exit=${process.exitValue()}\n$out".trimEnd()
  }
}
