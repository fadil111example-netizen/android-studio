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
    val title = findViewById<View>(R.id.splashTitle)
    val bar = findViewById<View>(R.id.splashBar)

    // Animasi ringan: hanya alpha + translasi kecil, tanpa alokasi berulang.
    logo.alpha = 0f
    logo.scaleX = 0.86f
    logo.scaleY = 0.86f
    logo.animate()
        .alpha(1f)
        .scaleX(1f)
        .scaleY(1f)
        .setDuration(260)
        .setInterpolator(DecelerateInterpolator())
        .start()

    title.alpha = 0f
    title.translationY = resources.displayMetrics.density * 10f
    title.animate()
        .alpha(1f)
        .translationY(0f)
        .setStartDelay(80)
        .setDuration(240)
        .setInterpolator(DecelerateInterpolator())
        .start()

    bar.scaleX = 0f
    bar.animate()
        .scaleX(1f)
        .setStartDelay(60)
        .setDuration(340)
        .setInterpolator(AccelerateDecelerateInterpolator())
        .start()

    handler.postDelayed(goNext, 360)
  }

  override fun onDestroy() {
    handler.removeCallbacks(goNext)
    super.onDestroy()
  }
}
