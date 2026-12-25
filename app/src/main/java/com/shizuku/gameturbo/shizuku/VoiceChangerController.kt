package com.shizuku.gameturbo.shizuku

import android.content.Context
import android.media.AudioManager

object VoiceChangerController {

    enum class VoiceMode(val id: Int, val label: String) {
        OFF(0, "Off"),
        GIRL(1, "Cewek"),
        WOMAN(2, "Wanita"),
        CARTOON(3, "Kartun"),
        ROBOT(4, "Robot"),
        MAN(5, "Pria")
    }

    fun apply(context: Context, mode: VoiceMode, targetPackage: String): Boolean {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            if (mode == VoiceMode.OFF) {
                am.setParameters("misound_voice_change_switch=off;")
                return true
            }
            val uid = resolveUid(context, targetPackage)
            val safePkg = targetPackage.trim().takeIf { it.matches(Regex("^[a-zA-Z0-9._]+$")) }.orEmpty()
            val params = buildString {
                append("misound_voice_change_switch=on;")
                append("misound_voice_change_mode=").append(mode.id).append(";")
                if (safePkg.isNotEmpty()) {
                    // Exact parameter spelling used by HyperOS SecurityCenter DSP
                    append("misound_voice_change_pcakge=").append(safePkg).append(";")
                }
                if (uid > 0) {
                    append("misound_voice_change_uid=").append(uid).append(";")
                }
            }
            am.setParameters(params)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun disable(context: Context) {
        apply(context, VoiceMode.OFF, "")
    }

    private fun resolveUid(context: Context, pkg: String): Int {
        if (pkg.isBlank()) return -1
        return try {
            context.packageManager.getApplicationInfo(pkg, 0).uid
        } catch (_: Throwable) {
            -1
        }
    }
}
