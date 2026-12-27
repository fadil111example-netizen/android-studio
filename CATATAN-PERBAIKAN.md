# Catatan Perbaikan

Perbaikan ini fokus pada bug nyata yang ditemukan lewat pembacaan kode. Belum dikompilasi
(lingkungan perbaikan tidak punya Android SDK/Gradle), jadi jalankan build lewat GitHub Actions
atau `./gradlew :core:app:assembleDebug` dulu.

1. Folder /sdcard/StudioProjek hilang: `Environment.ensureProjectsDir()` dipanggil ulang di setiap
   Activity.onResume, setelah izin diberikan, dan saat setup tools.
2. `android.jar` dibuat sebagai FOLDER (bukan file) sehingga tidak pernah diekstrak: diperbaiki.
3. `ToolsManager.init`: tiap langkah setup dijaga sendiri (satu gagal tidak menghentikan yang lain).
4. AI: `readUtf8LineStrict` -> `readUtf8Line` (EOFException di akhir stream), "null" pada
   reasoning/tool call, tool call ber-index sama (Gemini/OpenRouter) tidak lagi digabung.
5. AI Agent shell: deadlock output >64 KB, env JAVA_HOME/LD_LIBRARY_PATH ikut diset.
6. Web Studio: MIME .mjs/.wasm, ServerSocket reuseAddress sebelum bind, path traversal
   sibling-folder, pb.start() tanpa try/catch.
7. MainActivity: pernyataan `app` nyasar dihapus.

## V2
Lihat `PERBAIKAN-V2.md` (terminal kit & runtime terbaru, sesi AI mandiri, MCP/REA, plugin, Web Studio, tema baru).
