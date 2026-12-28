/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */

package com.tom.rv2ide.managers;

import android.content.Context;
import android.content.res.AssetManager;

import com.tom.rv2ide.utils.Environment;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Memasang "ACS terminal kit" (acs-distro, acs-runtime, acs-plugin, acs-doctor, hook pkg, katalog
 * plugin) dari assets ke prefix terminal.
 *
 * <p>Dipanggil dari {@link ToolsManager#init} (setiap start aplikasi) DAN setelah bootstrap Termux
 * selesai: bootstrap menghapus & mengekstrak ulang $PREFIX, sehingga kit harus dipasang ulang.
 * Pemasangan idempotent dan dijaga stempel versi.
 */
public final class AcsKitInstaller {

  private static final Logger LOG = LoggerFactory.getLogger(AcsKitInstaller.class);

  /** Naikkan angka ini setiap isi kit berubah agar terpasang ulang. */
  public static final String KIT_VERSION = "7";

  private static final String ASSET_DIR = "data/common/acs-kit";
  private static final String[] BIN_SCRIPTS = {"acs-distro", "acs-runtime", "acs-plugin", "acs-doctor"};

  private AcsKitInstaller() {}

  public static synchronized void install(Context context) {
    try {
      final File prefix = Environment.PREFIX;
      final File home = Environment.HOME;
      if (prefix == null || home == null) {
        return;
      }
      final File binDir = new File(prefix, "bin");
      // Bootstrap belum diekstrak (bin/bash belum ada): pasang nanti setelah bootstrap selesai,
      // kalau tidak folder ini akan terhapus oleh pemasang bootstrap.
      if (!new File(binDir, "bash").exists()) {
        LOG.info("Bootstrap belum siap; ACS kit ditunda.");
        return;
      }

      final File acs = new File(home, ".acs");
      final File stamp = new File(acs, "kit.version");
      final File marker = new File(binDir, "acs-runtime");
      if (stamp.isFile() && marker.isFile() && KIT_VERSION.equals(readText(stamp).trim())) {
        return;
      }

      final AssetManager assets = context.getAssets();
      final String prefixPath = prefix.getAbsolutePath();
      final String homePath = home.getAbsolutePath();

      for (String name : BIN_SCRIPTS) {
        copyAsset(assets, ASSET_DIR + "/" + name, new File(binDir, name), prefixPath, homePath, true);
      }

      final File profileD = new File(prefix, "etc/profile.d");
      //noinspection ResultOfMethodCallIgnored
      profileD.mkdirs();
      copyAsset(assets, ASSET_DIR + "/acs-kit.sh", new File(profileD, "acs-kit.sh"), prefixPath,
          homePath, false);

      copyTree(assets, ASSET_DIR + "/plugin-catalog", new File(acs, "plugin-catalog"), prefixPath,
          homePath);

      //noinspection ResultOfMethodCallIgnored
      new File(acs, "shims").mkdirs();
      writeText(stamp, KIT_VERSION);
      LOG.info("ACS kit v{} terpasang.", KIT_VERSION);
    } catch (Throwable t) {
      LOG.error("Gagal memasang ACS kit", t);
    }
  }

  private static void copyTree(AssetManager assets, String assetPath, File dest, String prefix,
      String home) throws IOException {
    final String[] children = assets.list(assetPath);
    if (children != null && children.length > 0) {
      //noinspection ResultOfMethodCallIgnored
      dest.mkdirs();
      for (String child : children) {
        copyTree(assets, assetPath + "/" + child, new File(dest, child), prefix, home);
      }
    } else {
      copyAsset(assets, assetPath, dest, prefix, home, dest.getName().endsWith(".sh"));
    }
  }

  private static void copyAsset(AssetManager assets, String assetPath, File dest, String prefix,
      String home, boolean executable) throws IOException {
    final byte[] raw;
    try (InputStream in = assets.open(assetPath)) {
      raw = readAll(in);
    }
    // LF saja & ganti penampung prefix/home agar shebang menunjuk ke bash aplikasi ini.
    String text = new String(raw, StandardCharsets.UTF_8).replace("\r\n", "\n");
    text = text.replace("@PREFIX@", prefix).replace("@HOME@", home);
    final File parent = dest.getParentFile();
    if (parent != null) {
      //noinspection ResultOfMethodCallIgnored
      parent.mkdirs();
    }
    writeText(dest, text);
    if (executable) {
      //noinspection ResultOfMethodCallIgnored
      dest.setExecutable(true, false);
      //noinspection ResultOfMethodCallIgnored
      dest.setReadable(true, false);
    }
  }

  private static byte[] readAll(InputStream in) throws IOException {
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    final byte[] buf = new byte[8192];
    int n;
    while ((n = in.read(buf)) > 0) {
      out.write(buf, 0, n);
    }
    return out.toByteArray();
  }

  private static String readText(File f) throws IOException {
    try (InputStream in = new java.io.FileInputStream(f)) {
      return new String(readAll(in), StandardCharsets.UTF_8);
    }
  }

  private static void writeText(File f, String text) throws IOException {
    final File parent = f.getParentFile();
    if (parent != null && !parent.exists()) {
      //noinspection ResultOfMethodCallIgnored
      parent.mkdirs();
    }
    try (FileOutputStream out = new FileOutputStream(f)) {
      out.write(text.getBytes(StandardCharsets.UTF_8));
    }
  }
}
