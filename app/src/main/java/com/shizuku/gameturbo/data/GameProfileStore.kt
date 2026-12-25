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

    fun getGameList(): List<String> {
        val saved = prefs.getStringSet("game_space_list", null)
        if (saved != null) return saved.toList().sorted()
        val known = loadTopGamesSet()
        val pm = context.packageManager
        return known.filter { pkg ->
            try {
                pm.getLaunchIntentForPackage(pkg) != null
            } catch (_: Throwable) {
                false
            }
        }.sorted()
    }

    fun setGameList(pkgs: Set<String>) {
        prefs.edit().putStringSet("game_space_list", HashSet(pkgs)).apply()
    }

    fun getLaunchPerfMode(): Boolean = prefs.getBoolean("launch_perf_mode", true)

    fun setLaunchPerfMode(perf: Boolean) {
        prefs.edit().putBoolean("launch_perf_mode", perf).apply()
    }

    fun getLaunchTargetHz(): Int = prefs.getInt("launch_target_hz", 0)

    fun setLaunchTargetHz(hz: Int) {
        prefs.edit().putInt("launch_target_hz", hz).apply()
    }

    fun getAutoClearRamOnLaunch(): Boolean = prefs.getBoolean("launch_clear_ram", true)

    fun setAutoClearRamOnLaunch(enabled: Boolean) {
        prefs.edit().putBoolean("launch_clear_ram", enabled).apply()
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

    fun getHandleY(isLandscape: Boolean, defaultY: Int): Int {
        val key = if (isLandscape) "handle_y_land" else "handle_y_port"
        return prefs.getInt(key, defaultY)
    }

    fun setHandleY(isLandscape: Boolean, y: Int) {
        val key = if (isLandscape) "handle_y_land" else "handle_y_port"
        prefs.edit().putInt(key, y).apply()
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
