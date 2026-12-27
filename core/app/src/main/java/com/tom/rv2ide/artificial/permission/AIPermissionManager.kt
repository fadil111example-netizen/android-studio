/*
 * This file is part of AndroidCodeStudio.
 * 
 * AndroidCodeStudio is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * 
 * AndroidCodeStudio is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 * 
 * You should have received a copy of the GNU General Public License
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.artificial.permissions

import android.content.Context
import android.content.SharedPreferences
import com.tom.rv2ide.preferences.internal.prefManager
import com.tom.rv2ide.utils.ProjectHelper
import java.io.File

/*
 * @author Mohammed-baqer-null @ https://github.com/Mohammed-baqer-null
*/

/**
 * Menyimpan izin kerja agen AI.
 *
 * Dua hal yang diatur di sini:
 *  - **Auto izinkan semua** ([isAutoApproveAll]): bila aktif, agen boleh membaca, menulis, menghapus,
 *    dan menjalankan shell di direktori yang diizinkan tanpa bertanya. Bila nonaktif, agen harus
 *    meminta konfirmasi lewat UI untuk setiap aksi yang mengubah berkas/menjalankan perintah.
 *  - **Daftar direktori yang diizinkan** ([getAllowedDirectories]): root proyek selalu ditambahkan
 *    otomatis; pengguna bisa menambah mis. `/storage/emulated/0`.
 */
class AIPermissionManager(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("ai_permissions", Context.MODE_PRIVATE)

    companion object {
        /** Ruang kerja sesi AI yang sedang berjalan (diisi oleh AgentRuntime sebelum tiap giliran). */
        @Volatile
        var sessionWorkspace: String? = null

        private const val KEY_FILE_WRITE_ENABLED = "file_write_enabled"
        private const val KEY_ALLOWED_DIRECTORIES = "allowed_directories"
        private const val KEY_REQUIRE_CONFIRMATION = "require_confirmation"
        private const val KEY_AUTO_BACKUP = "auto_backup"
        private const val KEY_AUTO_APPROVE_ALL = "auto_approve_all"
        private const val KEY_ALLOW_SHELL = "allow_shell"
        private const val KEY_ALLOW_READ_ANYWHERE = "allow_read_anywhere"

        /** Batas ukuran file yang boleh ditulis agen supaya tidak menghabiskan memori. */
        const val MAX_WRITE_BYTES = 4 * 1024 * 1024
    }

    // ------------------------------------------------------------------ tulis berkas

    /** Apakah agen boleh mengubah berkas sama sekali. */
    fun isFileWriteEnabled(): Boolean = prefs.getBoolean(KEY_FILE_WRITE_ENABLED, true)

    fun setFileWriteEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FILE_WRITE_ENABLED, enabled).apply()
    }

    // ------------------------------------------------------------------ auto izinkan

    /** Toggle "auto izinkan semua" di pengaturan AI Agent. */
    fun isAutoApproveAll(): Boolean = prefs.getBoolean(KEY_AUTO_APPROVE_ALL, false)

    fun setAutoApproveAll(enabled: Boolean) {
        prefs.edit()
            .putBoolean(KEY_AUTO_APPROVE_ALL, enabled)
            // Auto izinkan berarti juga tidak perlu konfirmasi per aksi.
            .putBoolean(KEY_REQUIRE_CONFIRMATION, !enabled)
            .apply()
    }

    /** Apakah agen boleh menjalankan perintah shell. */
    fun isShellAllowed(): Boolean = prefs.getBoolean(KEY_ALLOW_SHELL, true)

    fun setShellAllowed(allowed: Boolean) {
        prefs.edit().putBoolean(KEY_ALLOW_SHELL, allowed).apply()
    }

    /** Apakah baca file di luar direktori yang diizinkan diperbolehkan (mis. /storage/emulated/0). */
    fun isReadAnywhereAllowed(): Boolean = prefs.getBoolean(KEY_ALLOW_READ_ANYWHERE, false)

    fun setReadAnywhereAllowed(allowed: Boolean) {
        prefs.edit().putBoolean(KEY_ALLOW_READ_ANYWHERE, allowed).apply()
    }

    // ------------------------------------------------------------------ konfirmasi

    /**
     * Apakah aksi yang mengubah berkas/menjalankan shell harus dikonfirmasi pengguna.
     * Bernilai `false` bila auto izinkan aktif.
     */
    fun requiresConfirmation(): Boolean {
        if (isAutoApproveAll()) return false
        return prefs.getBoolean(KEY_REQUIRE_CONFIRMATION, true)
    }

    fun setRequireConfirmation(required: Boolean) {
        prefs.edit().putBoolean(KEY_REQUIRE_CONFIRMATION, required).apply()
    }

    // ------------------------------------------------------------------ backup

    fun isAutoBackupEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_BACKUP, true)

    fun setAutoBackup(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_BACKUP, enabled).apply()
    }

    // ------------------------------------------------------------------ direktori

    fun getAllowedDirectories(): Set<String> = prefs.getStringSet(KEY_ALLOWED_DIRECTORIES, emptySet()) ?: emptySet()

    fun addAllowedDirectory(path: String) {
        val current = getAllowedDirectories().toMutableSet()
        current.add(normalize(path))
        prefs.edit().putStringSet(KEY_ALLOWED_DIRECTORIES, current).apply()
    }

    fun removeAllowedDirectory(path: String) {
        val current = getAllowedDirectories().toMutableSet()
        current.remove(normalize(path))
        prefs.edit().putStringSet(KEY_ALLOWED_DIRECTORIES, current).apply()
    }

    fun setAllowedDirectories(dirs: Collection<String>) {
        prefs.edit().putStringSet(KEY_ALLOWED_DIRECTORIES, dirs.map { normalize(it) }.toSet()).apply()
    }

    private fun normalize(path: String): String =
        try {
            File(path).canonicalPath.trimEnd('/')
        } catch (e: Throwable) {
            path.trimEnd('/')
        }

    /** Apakah `path` berada di dalam salah satu direktori yang diizinkan (atau root proyek). */
    fun isPathAllowed(filePath: String): Boolean {
        // "Auto izinkan semua" berarti seluruh berkas boleh diakses tanpa cek direktori.
        if (isAutoApproveAll()) return true
        val target = normalize(filePath)
        val dirs = effectiveDirectories()
        if (dirs.isEmpty()) return false
        return dirs.any { dir ->
            val d = normalize(dir)
            target == d || target.startsWith("$d/")
        }
    }

    /**
     * Direktori yang benar-benar dipakai: daftar tersimpan + root proyek aktif.
     * Root proyek selalu boleh supaya agen bisa langsung bekerja tanpa setup tambahan.
     */
    private fun effectiveDirectories(): Set<String> {
        val out = getAllowedDirectories().toMutableSet()
        // Sesi AI bersifat MANDIRI: bila sesi punya ruang kerja sendiri, hanya itu (plus daftar izin
        // pengguna) yang berlaku — bukan proyek yang kebetulan sedang terbuka di editor.
        val ws = sessionWorkspace
        if (!ws.isNullOrBlank()) {
            out.add(normalize(ws))
            return out
        }
        try {
            val root = ProjectHelper.getProjectRoot()
            if (root != null && root.exists()) {
                out.add(normalize(root.absolutePath))
                return out
            }
        } catch (e: Throwable) {
            // proyek belum dibuka
        }
        // Proyek belum dibuka: izinkan folder proyek default supaya sesi agen tetap bisa dipakai.
        try {
            val projects = com.tom.rv2ide.utils.Environment.PROJECTS_DIR
            if (projects != null && projects.exists()) out.add(normalize(projects.absolutePath))
        } catch (e: Throwable) {}
        return out
    }

    /** Apakah `path` boleh ditulis: harus diizinkan dan (auto izinkan atau tulis diaktifkan). */
    fun canWrite(filePath: String): Boolean = isFileWriteEnabled() && isPathAllowed(filePath)

    /** Apakah `path` boleh dibaca. */
    fun canRead(filePath: String): Boolean = isReadAnywhereAllowed() || isPathAllowed(filePath)

    fun clearAllPermissions() {
        prefs.edit().clear().apply()
    }
}
