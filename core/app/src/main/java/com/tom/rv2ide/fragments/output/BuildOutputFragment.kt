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
package com.tom.rv2ide.fragments.output

import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.core.content.ContextCompat
import com.blankj.utilcode.util.ThreadUtils
import com.tom.rv2ide.R
import com.tom.rv2ide.activities.editor.BaseEditorActivity
import com.tom.rv2ide.preferences.internal.BuildPreferences
import com.tom.rv2ide.projects.internal.ProjectManagerImpl
import com.tom.rv2ide.tasks.executeAsync
import com.tom.rv2ide.utils.ApkInstaller
import com.tom.rv2ide.utils.InstallationResultHandler
import com.tom.rv2ide.utils.IntentUtils
import com.tom.rv2ide.utils.flashError
import java.io.File

class BuildOutputFragment : NonEditableEditorFragment() {
  private val unsavedLines: MutableList<String?> = ArrayList()
  private val pendingOutputBuffer = StringBuilder()
  private val flushHandler = Handler(Looper.getMainLooper())
  private var flushPending = false
  private var currentLineCount = 0
  private var lastApk: File? = null

  companion object {
    private const val MAX_LINES = 20000
    private const val TRIM_TO_LINES = 16000
    private const val FLUSH_DELAY_MS = 150L
    private const val BATCH_SIZE = 100
  }

  private val flushRunnable = Runnable {
    flushPending = false
    flushPendingOutput()
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    emptyStateViewModel.emptyMessage.value = getString(R.string.msg_emptyview_buildoutput)
    _binding?.let { b ->
      b.btnInstallApk.setOnClickListener { installLastApk() }
      b.btnShareApk.setOnClickListener { shareLastApk() }
    }
    if (unsavedLines.isNotEmpty()) {
      for (line in unsavedLines) {
        editor?.append("${line!!.trim()}\n")
      }
      unsavedLines.clear()
    }
  }

  override fun clearOutput() {
    super.clearOutput()
    currentLineCount = 0
    lastApk = null
    com.tom.rv2ide.tasks.runOnUiThread { hideResultBanner() }
  }

  /** Dipanggil setelah build selesai: tampilkan ringkasan + aksi APK di atas output build. */
  fun onBuildResult(success: Boolean) {
    if (!success) {
      lastApk = null
      _binding?.let { b ->
        b.buildActionsRow.visibility = View.VISIBLE
        b.buildSummary.text = getString(R.string.build_result_failed)
        b.buildSummaryIcon.setImageResource(R.drawable.ic_error)
        b.buildSummaryIcon.imageTintList =
            ColorStateList.valueOf(ContextCompat.getColor(b.root.context, R.color.ai_danger))
        b.btnInstallApk.visibility = View.GONE
        b.btnShareApk.visibility = View.GONE
      }
      return
    }

    val projectDir = runCatching { ProjectManagerImpl.getInstance().projectDir }.getOrNull()
    if (projectDir == null) {
      hideResultBanner()
      return
    }

    executeAsync({ findNewestApk(projectDir) }) { apk ->
      _binding?.let { b ->
        if (apk == null || !apk.exists()) {
          hideResultBanner()
          return@let
        }
        lastApk = apk
        b.buildActionsRow.visibility = View.VISIBLE
        b.buildSummary.text = getString(R.string.build_result_ready, apk.name)
        b.buildSummaryIcon.setImageResource(R.drawable.ic_ai_check)
        b.buildSummaryIcon.imageTintList =
            ColorStateList.valueOf(ContextCompat.getColor(b.root.context, R.color.ai_ok))
        b.btnInstallApk.visibility = View.VISIBLE
        b.btnShareApk.visibility = View.VISIBLE
      }
    }
  }

  private fun hideResultBanner() {
    _binding?.buildActionsRow?.visibility = View.GONE
  }

  private fun installLastApk() {
    val apk = lastApk ?: return
    if (!apk.exists()) {
      lastApk = null
      hideResultBanner()
      return
    }
    val act = activity as? BaseEditorActivity ?: return
    try {
      ApkInstaller.installApk(
          act,
          InstallationResultHandler.createEditorActivitySender(act),
          apk,
          act.installationSessionCallback(),
      )
    } catch (e: Exception) {
      act.flashError("Gagal memasang APK: ${e.message}")
    }
  }

  private fun shareLastApk() {
    val apk = lastApk ?: return
    if (!apk.exists()) {
      lastApk = null
      hideResultBanner()
      return
    }
    val ctx = context ?: return
    try {
      IntentUtils.shareFile(ctx, apk, "application/vnd.android.package-archive")
    } catch (e: Exception) {
      (activity as? BaseEditorActivity)?.flashError("Gagal membagikan APK: ${e.message}")
    }
  }

  /**
   * Cari APK terbaru di folder outputs/apk milik modul root maupun subproyek satu level
   * (tanpa menjelajah seluruh proyek agar tetap cepat).
   */
  private fun findNewestApk(projectDir: File): File? {
    val apkDirs = ArrayList<File>(4)
    File(projectDir, "build/outputs/apk").takeIf { it.isDirectory }?.let { apkDirs.add(it) }
    projectDir.listFiles()?.forEach { child ->
      if (child.isDirectory && !child.name.startsWith(".") && child.name != "build") {
        File(child, "build/outputs/apk").takeIf { it.isDirectory }?.let { apkDirs.add(it) }
      }
    }
    var newest: File? = null
    for (dir in apkDirs) {
      dir.walkTopDown().forEach { f ->
        if (f.isFile && f.extension.equals("apk", ignoreCase = true)) {
          if (newest == null || f.lastModified() > newest!!.lastModified()) {
            newest = f
          }
        }
      }
    }
    return newest
  }

  override fun onDestroyView() {
    flushHandler.removeCallbacks(flushRunnable)
    pendingOutputBuffer.clear()
    editor?.release()
    super.onDestroyView()
  }

  fun appendOutput(output: String?) {
    // Check if build output is disabled
    if (!BuildPreferences.isBuildOutputEnabled) {
      return
    }

    // Filter out unwanted messages
    if (shouldFilterOutput(output)) {
      return
    }

    if (editor == null) {
      unsavedLines.add(output)
      return
    }

    val message =
        if (output == null || output.endsWith("\n")) {
          output ?: ""
        } else {
          "${output}\n"
        }

    synchronized(pendingOutputBuffer) { pendingOutputBuffer.append(message) }

    // Schedule flush if not already pending
    if (!flushPending) {
      flushPending = true
      flushHandler.postDelayed(flushRunnable, FLUSH_DELAY_MS)
    }
  }

  private fun shouldFilterOutput(output: String?): Boolean {
    if (output == null) return false
    
    val trimmedOutput = output.trim()
    
    // Filter: "Starting a Gradle Daemon, ...., use --status for details"
    if (trimmedOutput.startsWith("Starting a Gradle Daemon") && 
        trimmedOutput.contains("use --status for details")) {
      return true
    }
    
    // Filter: WARNING about android.aapt2FromMavenOverride
    if (trimmedOutput.startsWith("WARNING:") && 
        trimmedOutput.contains("android.aapt2FromMavenOverride") &&
        trimmedOutput.contains("is experimental")) {
      return true
    }
    
    return false
  }

  private fun flushPendingOutput() {
    val textToAppend: String
    synchronized(pendingOutputBuffer) {
      if (pendingOutputBuffer.isEmpty()) {
        return
      }
      textToAppend = pendingOutputBuffer.toString()
      pendingOutputBuffer.clear()
    }

    ThreadUtils.runOnUiThread {
      editor?.let { ed ->
        val newLines = textToAppend.count { it == '\n' }
        currentLineCount += newLines

        // Append in batches to reduce UI operations
        val lines = textToAppend.lines()
        lines.chunked(BATCH_SIZE).forEach { chunk ->
          ed.append(chunk.joinToString("\n") + if (chunk.last().isNotEmpty()) "\n" else "")
        }

        // Trim if exceeds max lines
        if (currentLineCount > MAX_LINES) {
          trimExcessLines()
        }

        emptyStateViewModel.isEmpty.value = false
      }
    }
  }

  private fun trimExcessLines() {
    editor?.let { ed ->
      try {
        val text = ed.text?.toString() ?: return
        val lines = text.lines()

        if (lines.size > MAX_LINES) {
          val trimmedLines = lines.takeLast(TRIM_TO_LINES)
          val linesToRemove = lines.size - TRIM_TO_LINES
          val newText =
              "... [${linesToRemove} lines trimmed for performance] ...\n\n" +
                  trimmedLines.joinToString("\n")

          ed.setText(newText)
          currentLineCount = TRIM_TO_LINES
        }
      } catch (e: Exception) {
        // Fail silently if trimming doesn't work
      }
    }
  }
}