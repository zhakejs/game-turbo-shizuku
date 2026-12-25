package com.shizuku.gameturbo.shizuku

import android.app.NotificationManager
import android.content.Context

object SystemTweaks {

    enum class PerfMode { OFF, STANDARD, PERFORMANCE, BATTERY }

    fun setRefreshRate(hz: Int): Boolean {
        val cmd = if (hz <= 0) {
            "settings put system min_refresh_rate 60; " +
            "settings put system peak_refresh_rate 120; " +
            "settings put system user_refresh_rate 120; " +
            "settings put secure miui_refresh_rate 120"
        } else {
            val safeHz = when (hz) {
                60, 90, 120 -> hz
                else -> 60
            }
            "settings put system min_refresh_rate $safeHz; " +
            "settings put system peak_refresh_rate $safeHz; " +
            "settings put system user_refresh_rate $safeHz; " +
            "settings put secure miui_refresh_rate $safeHz"
        }
        return ShizukuBridge.exec(cmd) != null
    }

    fun applyGameMode(targetPkg: String, mode: PerfMode, downscaleRatio: String? = null): Boolean {
        val sb = StringBuilder()
        val safePkg = sanitizePkg(targetPkg)

        when (mode) {
            PerfMode.PERFORMANCE -> {
                sb.append("settings put system speed_mode 1; ")
                sb.append("settings put secure speed_mode_enable 1; ")
                sb.append("settings put system screen_game_mode 1; ")
                sb.append("settings put secure gb_boosting 1; ")
                if (safePkg.isNotEmpty()) {
                    sb.append("settings put secure gb_boosting_pkg_name ").append(safePkg).append("; ")
                    sb.append("cmd game mode performance ").append(safePkg).append("; ")
                    val safeRatio = downscaleRatio?.trim()?.takeIf { it.matches(Regex("""^0\.[3-9][0-9]?$""")) }
                    if (safeRatio != null) {
                        sb.append("cmd game set --downscale ").append(safeRatio).append(" ").append(safePkg).append("; ")
                    }
                }
                sb.append("cmd power set-fixed-performance-mode-enabled true")
            }
            PerfMode.BATTERY -> {
                sb.append("settings put system speed_mode 0; ")
                sb.append("settings put secure speed_mode_enable 0; ")
                sb.append("settings put system screen_game_mode 1; ")
                sb.append("settings put secure gb_boosting 0; ")
                if (safePkg.isNotEmpty()) {
                    sb.append("cmd game mode battery ").append(safePkg).append("; ")
                }
                sb.append("cmd power set-fixed-performance-mode-enabled false")
            }
            PerfMode.STANDARD -> {
                sb.append("settings put system speed_mode 0; ")
                sb.append("settings put secure speed_mode_enable 0; ")
                sb.append("settings put system screen_game_mode 1; ")
                sb.append("settings put secure gb_boosting 0; ")
                if (safePkg.isNotEmpty()) {
                    sb.append("settings put secure gb_boosting_pkg_name ").append(safePkg).append("; ")
                    sb.append("cmd game mode standard ").append(safePkg).append("; ")
                    sb.append("cmd game set --downscale disable ").append(safePkg).append("; ")
                }
                sb.append("cmd power set-fixed-performance-mode-enabled false")
            }
            PerfMode.OFF -> {
                sb.append("settings put system speed_mode 0; ")
                sb.append("settings put secure speed_mode_enable 0; ")
                sb.append("settings put system screen_game_mode 0; ")
                sb.append("settings put secure gb_boosting 0; ")
                sb.append("settings put secure gb_boosting_pkg_name null; ")
                if (safePkg.isNotEmpty()) {
                    sb.append("cmd game mode standard ").append(safePkg).append("; ")
                    sb.append("cmd game set --downscale disable ").append(safePkg).append("; ")
                }
                sb.append("cmd power set-fixed-performance-mode-enabled false")
            }
        }
        return ShizukuBridge.exec(sb.toString()) != null
    }

    fun enableFreeformSystemSupport(): Boolean {
        val cmd = "settings put global enable_freeform_support 1; " +
            "settings put global force_resizable_activities 1; settings put global enable_non_resizable_multi_window 1"
        return ShizukuBridge.exec(cmd) != null
    }

    fun clearBackgroundSafe(): Boolean {
        val cmd = "am kill-all; pm trim-caches 512M"
        return ShizukuBridge.exec(cmd) != null
    }

    fun resetFactoryDefaults(lastGamePkg: String = ""): Boolean {
        val safePkg = sanitizePkg(lastGamePkg)
        val sb = StringBuilder()
        sb.append("settings put system min_refresh_rate 60; ")
        sb.append("settings put system peak_refresh_rate 120; ")
        sb.append("settings put system user_refresh_rate 120; ")
        sb.append("settings put secure miui_refresh_rate 120; ")
        sb.append("settings put system speed_mode 0; ")
        sb.append("settings put secure speed_mode_enable 0; ")
        sb.append("settings put system screen_game_mode 0; ")
        sb.append("settings put secure gb_boosting 0; ")
        sb.append("settings put secure gb_boosting_pkg_name null; ")
        sb.append("cmd power set-fixed-performance-mode-enabled false")
        if (safePkg.isNotEmpty()) {
            sb.append("; cmd game mode standard ").append(safePkg)
            sb.append("; cmd game set --downscale disable ").append(safePkg)
        }
        return ShizukuBridge.exec(sb.toString()) != null
    }

    fun setDndEnabled(context: Context, enable: Boolean): Boolean {
        return try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (!nm.isNotificationPolicyAccessGranted) return false
            nm.setInterruptionFilter(
                if (enable) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                else NotificationManager.INTERRUPTION_FILTER_ALL
            )
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun sanitizePkg(pkg: String): String {
        val trimmed = pkg.trim()
        return if (trimmed.matches(Regex("^[a-zA-Z0-9._]+$"))) trimmed else ""
    }
}
