package com.shizuku.gameturbo.freeform

import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity

class InvisibleFreeformActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TARGET_PKG = "extra_target_pkg"
        const val EXTRA_BOUNDS = "extra_bounds"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra(EXTRA_TARGET_PKG)
        val bounds: Rect? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_BOUNDS, Rect::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_BOUNDS)
        }

        if (!pkg.isNullOrBlank()) {
            val targetIntent = packageManager.getLaunchIntentForPackage(pkg)
            if (targetIntent != null) {
                val finalBounds = bounds ?: Rect(100, 140, 620, 1080)
                FreeformLauncher.launchDirectWithOptions(this, targetIntent, finalBounds)
            }
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
