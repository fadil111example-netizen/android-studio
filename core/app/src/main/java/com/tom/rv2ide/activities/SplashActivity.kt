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

package com.tom.rv2ide.activities

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import com.tom.rv2ide.R

/**
 * Layar pembuka singkat.
 *
 * System splash (Android 12+) sudah menampilkan logo, jadi layar ini hanya memainkan animasi halus
 * ±320 ms sambil menyiapkan intent, kemudian langsung pindah. Tidak ada pekerjaan berat di sini:
 * startup tetap "sat set".
 *
 * @author Akash Yadav
 */
class SplashActivity : Activity() {

  private val handler = Handler(Looper.getMainLooper())

  /** Tampilkan layar maksimal ~520 ms; setelah itu pindah sesuai status onboarding. */
  private val goNext =
      Runnable {
        if (!isFinishing) {
          startActivity(Intent(this, OnboardingActivity::class.java))
          @Suppress("DEPRECATION") overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
          finish()
        }
      }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.activity_splash)

    val logo = findViewById<View>(R.id.splashLogo)
    val glow = findViewById<View>(R.id.splashGlow)
    val ring = findViewById<View>(R.id.splashRing)
    val title = findViewById<View>(R.id.splashTitle)
    val tagline = findViewById<View>(R.id.splashTagline)
    val bar = findViewById<View>(R.id.splashBar)
    val badge = findViewById<View>(R.id.splashBadge)
    val footer = findViewById<View>(R.id.splashFooter)
    val status = findViewById<View>(R.id.splashStatus)

    // Glow: denyut alpha pelan (2 siklus) lalu berhenti, jadi tidak memakan CPU terus-menerus.
    glow.alpha = 0f
    glow.animate().alpha(1f).setDuration(320).start()
    glow.animate()
        .alpha(0.62f)
        .setStartDelay(320)
        .setDuration(1400)
        .withEndAction {
          glow.animate().alpha(1f).setDuration(700).start()
        }
        .start()

    // Cincin berputar pelan; dibatalkan di onDestroy agar tidak ada animasi nyangkut.
    ring.alpha = 0f
    ring.animate().alpha(1f).setDuration(300).start()
    ring.animate().rotation(360f).setDuration(2400).start()

    // Logo: masuk dengan skala + alpha.
    logo.alpha = 0f
    logo.scaleX = 0.82f
    logo.scaleY = 0.82f
    logo.animate()
        .alpha(1f)
        .scaleX(1f)
        .scaleY(1f)
        .setDuration(300)
        .setInterpolator(DecelerateInterpolator())
        .start()

    // Judul + tagline masuk berurutan.
    title.alpha = 0f
    title.translationY = resources.displayMetrics.density * 12f
    title.animate()
        .alpha(1f)
        .translationY(0f)
        .setStartDelay(70)
        .setDuration(260)
        .setInterpolator(DecelerateInterpolator())
        .start()

    tagline.alpha = 0f
    tagline.animate().alpha(0.7f).setStartDelay(150).setDuration(240).start()

    // Bar kemajuan tumbuh dari 0 ke penuh.
    bar.scaleX = 0f
    bar.animate()
        .scaleX(1f)
        .setStartDelay(60)
        .setDuration(600)
        .setInterpolator(AccelerateDecelerateInterpolator())
        .start()

    badge.alpha = 0f
    badge.translationY = resources.displayMetrics.density * 8f
    badge.animate()
        .alpha(1f)
        .translationY(0f)
        .setStartDelay(220)
        .setDuration(260)
        .setInterpolator(DecelerateInterpolator())
        .start()

    footer.alpha = 0f
    footer.animate().alpha(0.45f).setStartDelay(300).setDuration(240).start()

    status.alpha = 0f
    status.animate().alpha(0.5f).setStartDelay(180).setDuration(240).start()

    handler.postDelayed(goNext, 560)
  }

  override fun onDestroy() {
    handler.removeCallbacks(goNext)
    findViewById<View>(R.id.splashRing)?.animate()?.cancel()
    findViewById<View>(R.id.splashGlow)?.animate()?.cancel()
    super.onDestroy()
  }
}
