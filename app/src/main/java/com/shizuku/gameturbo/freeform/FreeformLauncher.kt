package com.shizuku.gameturbo.freeform

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.view.WindowManager
import com.shizuku.gameturbo.data.WindowSizePreset
import com.shizuku.gameturbo.shizuku.ShizukuBridge
import com.shizuku.gameturbo.shizuku.SystemTweaks

object FreeformLauncher {

    private const val WINDOWING_MODE_FREEFORM = 5

    fun getLiveScreenSize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            if (b.width() > 0 && b.height() > 0) {
                return b.width() to b.height()
            }
        }
        val dm = context.resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    fun calculateBounds(context: Context, preset: WindowSizePreset): Rect {
        val (sw, sh) = getLiveScreenSize(context)
        val isLandscape = sw > sh

        // Safe margins (protect status bar / 74px notch / gesture bar)
        val marginX = if (isLandscape) 84 else 20
        val marginTop = if (isLandscape) 24 else 88
        val marginBottom = if (isLandscape) 24 else 48

        val availW = (sw - marginX * 2).coerceAtLeast(280)
        val availH = (sh - marginTop - marginBottom).coerceAtLeast(280)

        val (wRatio, hRatio) = when (preset) {
            WindowSizePreset.MINI -> if (isLandscape) 0.36f to 0.78f else 0.62f to 0.42f
            WindowSizePreset.PHONE -> if (isLandscape) 0.46f to 0.88f else 0.78f to 0.56f
            WindowSizePreset.STANDARD -> if (isLandscape) 0.58f to 0.96f else 0.92f to 0.70f
        }

        val w = (availW * wRatio).toInt().coerceIn(280, availW)
        val h = (availH * hRatio).toInt().coerceIn(280, availH)

        val maxLeft = (sw - marginX - w).coerceAtLeast(marginX)
        val maxTop = (sh - marginBottom - h).coerceAtLeast(marginTop)
        val left = (marginX + (availW - w) / 2).coerceIn(marginX, maxLeft)
        val top = (marginTop + (availH - h) / 2).coerceIn(marginTop, maxTop)
        val right = (left + w).coerceAtMost((sw - marginX).coerceAtLeast(left + 100))
        val bottom = (top + h).coerceAtMost((sh - marginBottom).coerceAtLeast(top + 100))
        return Rect(left, top, right, bottom)
    }

    fun launchInFreeform(context: Context, packageName: String, preset: WindowSizePreset): Boolean {
        val pm = context.packageManager
        val launchIntent = pm.getLaunchIntentForPackage(packageName) ?: return false
        val component = launchIntent.component
        val bounds = calculateBounds(context, preset)

        // Path 1: Shizuku shell launch (most reliable on HyperOS 3 / Android 16)
        if (ShizukuBridge.isConnected() && component != null) {
            SystemTweaks.enableFreeformSystemSupport()
            val compStr = "${component.packageName}/${component.className}"
            if (!compStr.matches(Regex("^[a-zA-Z0-9._/\$]+$"))) return false
            val cmd = "am start --windowingMode $WINDOWING_MODE_FREEFORM -f 0x18000000 -n '$compStr'"
            val res = ShizukuBridge.exec(cmd)
            if (res != null && !res.contains("Error", ignoreCase = true) && !res.startsWith("ERR:")) {
                // Wait briefly for ActivityTaskManager to register the new task on Android 16, then clamp bounds
                try { Thread.sleep(280L) } catch (_: Throwable) {}
                val findCmd = "am stack list 2>/dev/null | grep '$packageName' | head -n 1; " +
                    "dumpsys activity activities 2>/dev/null | grep -E 'Task[{].*$packageName|taskId=.*$packageName' | head -n 2"
                val taskOut = ShizukuBridge.exec(findCmd).orEmpty()
                val tid = Regex("""taskId=(\d+)""").find(taskOut)?.groupValues?.get(1)
                    ?: Regex("""#(\d+)\s+type=""").find(taskOut)?.groupValues?.get(1)
                if (!tid.isNullOrBlank()) {
                    ShizukuBridge.exec("am task resize $tid ${bounds.left} ${bounds.top} ${bounds.right} ${bounds.bottom} 2>/dev/null")
                }
                return true
            }
        }

        // Path 2: Non-root Taskbar trampoline fallback
        return try {
            val trampoline = Intent(context, InvisibleFreeformActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                putExtra(InvisibleFreeformActivity.EXTRA_TARGET_PKG, packageName)
                putExtra(InvisibleFreeformActivity.EXTRA_BOUNDS, bounds)
            }
            context.startActivity(trampoline)
            true
        } catch (_: Throwable) {
            launchDirectWithOptions(context, launchIntent, bounds)
        }
    }

    fun launchDirectWithOptions(context: Context, targetIntent: Intent, bounds: Rect): Boolean {
        return try {
            targetIntent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                    Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT
            )
            targetIntent.putExtra("android.intent.extra.support_freeform_by_developer", true)

            val options = ActivityOptions.makeBasic()
            options.setLaunchBounds(bounds)
            try {
                val method = ActivityOptions::class.java.getMethod(
                    "setLaunchWindowingMode",
                    Int::class.javaPrimitiveType
                )
                method.invoke(options, WINDOWING_MODE_FREEFORM)
            } catch (_: Throwable) {
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                try {
                    options.setShareIdentityEnabled(false)
                } catch (_: Throwable) {
                }
            }
            context.startActivity(targetIntent, options.toBundle())
            true
        } catch (_: Throwable) {
            false
        }
    }
}
