package com.shizuku.gameturbo.data

import android.content.Context
import org.json.JSONObject

enum class WindowSizePreset(val label: String) {
    MINI("Mini"),
    PHONE("Phone"),
    STANDARD("Standard")
}

class GameProfileStore(context: Context) {

    private val context: Context = context.applicationContext

    private val prefs = context.getSharedPreferences("gameturbo_prefs", Context.MODE_PRIVATE)

    fun getDockApps(): List<String> {
        val saved = prefs.getStringSet("dock_apps", null)
        if (!saved.isNullOrEmpty()) return saved.toList().sorted()
        val defaults = listOf(
            "com.whatsapp",
            "com.google.android.youtube",
            "com.android.chrome",
            "org.telegram.messenger",
            "com.discord"
        )
        val pm = context.packageManager
        return defaults.filter { pkg ->
            try {
                pm.getLaunchIntentForPackage(pkg) != null
            } catch (_: Throwable) {
                false
            }
        }
    }

    fun setDockApps(pkgs: Set<String>) {
        prefs.edit().putStringSet("dock_apps", HashSet(pkgs)).apply()
    }

    fun getWindowPreset(pkg: String): WindowSizePreset {
        val name = prefs.getString("win_size_$pkg", null) ?: return getDefaultWindowPreset()
        return try {
            WindowSizePreset.valueOf(name)
        } catch (_: Throwable) {
            getDefaultWindowPreset()
        }
    }

    fun setWindowPreset(pkg: String, preset: WindowSizePreset) {
        prefs.edit().putString("win_size_$pkg", preset.name).apply()
    }

    fun getDefaultWindowPreset(): WindowSizePreset {
        val name = prefs.getString("win_size_default", WindowSizePreset.PHONE.name)
        return try {
            WindowSizePreset.valueOf(name ?: WindowSizePreset.PHONE.name)
        } catch (_: Throwable) {
            WindowSizePreset.PHONE
        }
    }

    fun setDefaultWindowPreset(preset: WindowSizePreset) {
        prefs.edit().putString("win_size_default", preset.name).apply()
    }

    fun getAutoRestoreEnabled(): Boolean = prefs.getBoolean("auto_restore", true)

    fun setAutoRestoreEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("auto_restore", enabled).apply()
    }

    fun loadTopGamesSet(): Set<String> {
        return try {
            val raw = context.assets.open("top_200_games.json").bufferedReader().use { it.readText() }
            val json = JSONObject(raw)
            val arr = json.optJSONArray("packageNames") ?: return emptySet()
            val set = HashSet<String>(arr.length() + 6)
            for (i in 0 until arr.length()) {
                val p = arr.optString(i)
                if (p.isNotBlank()) set.add(p)
            }
            set.add("com.mobile.legends")
            set.add("com.roblox.client")
            set.add("com.dts.freefireth")
            set.add("com.tencent.ig")
            set.add("com.miHoYo.GenshinImpact")
            set
        } catch (_: Throwable) {
            setOf("com.mobile.legends", "com.roblox.client")
        }
    }
}
