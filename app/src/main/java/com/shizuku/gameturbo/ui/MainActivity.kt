package com.shizuku.gameturbo.ui

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.airbnb.lottie.LottieAnimationView
import com.airbnb.lottie.LottieCompositionFactory
import com.shizuku.gameturbo.R
import com.shizuku.gameturbo.data.GameProfileStore
import com.shizuku.gameturbo.overlay.TurboOverlayService
import com.shizuku.gameturbo.shizuku.ShizukuBridge
import com.shizuku.gameturbo.shizuku.SystemTweaks
import com.shizuku.gameturbo.telemetry.TelemetryReader
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private data class AppEntry(val pkg: String, val label: String, val icon: Drawable)

    private lateinit var store: GameProfileStore
    private lateinit var telemetry: TelemetryReader

    private lateinit var viewGameSpace: View
    private lateinit var viewAddGames: View
    private lateinit var viewSettings: View
    private lateinit var introSplashOverlay: View
    private lateinit var introLottieView: LottieAnimationView
    private lateinit var introSubText: TextView

    private lateinit var tvTopBattery: TextView
    private lateinit var tvTopCpu: TextView
    private lateinit var tvTopShizuku: TextView
    private lateinit var gameListLeftContainer: LinearLayout
    private lateinit var ivSelectedGameIcon: ImageView
    private lateinit var tvSelectedGameName: TextView
    private lateinit var tvSelectedGameSub: TextView
    private lateinit var chipQuickMode: TextView
    private lateinit var chipQuickHz: TextView
    private lateinit var chipQuickSidebar: TextView

    private lateinit var etSearchApps: EditText
    private lateinit var tvAddedCount: TextView
    private lateinit var tvUnaddedCount: TextView
    private lateinit var addedGamesContainer: LinearLayout
    private lateinit var unaddedGamesContainer: LinearLayout

    private lateinit var tabSetGeneral: TextView
    private lateinit var tabSetPerf: TextView
    private lateinit var tabSetDnd: TextView
    private lateinit var paneSetGeneral: View
    private lateinit var paneSetPerf: View
    private lateinit var paneSetDnd: View
    private lateinit var swGameTurboSidebar: Switch
    private lateinit var tvSetShizukuStatus: TextView
    private lateinit var tvSetOverlayStatus: TextView

    private val worker = Executors.newSingleThreadExecutor()
    private var isLaunchingGame = false
    private var suppressSidebarSwitch = false

    private var loadedGames: List<AppEntry> = emptyList()
    private var allInstalledApps: List<AppEntry> = emptyList()
    private var selectedGamePkg: String = ""

    private val shizukuListener: (Boolean) -> Unit = { connected ->
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            val mode = if (ShizukuBridge.isUsingUserService()) "Service" else "Direct"
            val err = ShizukuBridge.lastError
            val shortText = when {
                connected -> "Shizuku ON ($mode)"
                ShizukuBridge.isShizukuAlive() -> "Shizuku: Ketuk Izin"
                else -> "Shizuku OFF"
            }
            val fullText = when {
                connected -> if (err.isNotEmpty()) "Shizuku: Terhubung ($mode • $err)" else "Shizuku: Terhubung (UID 2000 • $mode)"
                ShizukuBridge.isShizukuAlive() -> if (err.isNotEmpty()) "Shizuku: Aktif ($err) — ketuk Hubungkan" else "Shizuku: Aktif — ketuk Hubungkan untuk izin"
                else -> "Shizuku: Belum berjalan (buka Shizuku dulu)"
            }
            tvTopShizuku.text = shortText
            tvTopShizuku.setTextColor(Color.parseColor(if (connected) "#00E676" else "#FF9800"))
            tvSetShizukuStatus.text = fullText
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = GameProfileStore(this)
        telemetry = TelemetryReader(this)
        ShizukuBridge.init()

        bindViews()
        setupListeners()
        playIntroSplashAnimation()
        ShizukuBridge.addStatusListener(shizukuListener)
        reloadGameSpace()
        refreshTopStats()
    }

    override fun onResume() {
        super.onResume()
        isLaunchingGame = false
        ShizukuBridge.bindServiceIfReady()
        refreshUiState()
        refreshTopStats()
    }

    private fun releaseAddGamesMemory() {
        allInstalledApps = emptyList()
        addedGamesContainer.removeAllViews()
        unaddedGamesContainer.removeAllViews()
    }

    private fun releaseLottieMemory() {
        try {
            introLottieView.cancelAnimation()
            introLottieView.setImageDrawable(null)
            LottieCompositionFactory.clearCache(this)
        } catch (_: Throwable) {
        }
    }

    override fun onStop() {
        super.onStop()
        releaseAddGamesMemory()
        releaseLottieMemory()
    }

    override fun onDestroy() {
        ShizukuBridge.removeStatusListener(shizukuListener)
        try {
            introSplashOverlay.animate().cancel()
        } catch (_: Throwable) {
        }
        releaseAddGamesMemory()
        releaseLottieMemory()
        loadedGames = emptyList()
        worker.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            viewAddGames.visibility == View.VISIBLE -> showMainGameSpace()
            viewSettings.visibility == View.VISIBLE -> showMainGameSpace()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    private fun bindViews() {
        viewGameSpace = findViewById(R.id.viewGameSpace)
        viewAddGames = findViewById(R.id.viewAddGames)
        viewSettings = findViewById(R.id.viewSettings)
        introSplashOverlay = findViewById(R.id.introSplashOverlay)
        introLottieView = findViewById(R.id.introLottieView)
        introSubText = findViewById(R.id.introSubText)

        tvTopBattery = findViewById(R.id.tvTopBattery)
        tvTopCpu = findViewById(R.id.tvTopCpu)
        tvTopShizuku = findViewById(R.id.tvTopShizuku)
        gameListLeftContainer = findViewById(R.id.gameListLeftContainer)
        ivSelectedGameIcon = findViewById(R.id.ivSelectedGameIcon)
        tvSelectedGameName = findViewById(R.id.tvSelectedGameName)
        tvSelectedGameSub = findViewById(R.id.tvSelectedGameSub)
        chipQuickMode = findViewById(R.id.chipQuickMode)
        chipQuickHz = findViewById(R.id.chipQuickHz)
        chipQuickSidebar = findViewById(R.id.chipQuickSidebar)

        etSearchApps = findViewById(R.id.etSearchApps)
        tvAddedCount = findViewById(R.id.tvAddedCount)
        tvUnaddedCount = findViewById(R.id.tvUnaddedCount)
        addedGamesContainer = findViewById(R.id.addedGamesContainer)
        unaddedGamesContainer = findViewById(R.id.unaddedGamesContainer)

        tabSetGeneral = findViewById(R.id.tabSetGeneral)
        tabSetPerf = findViewById(R.id.tabSetPerf)
        tabSetDnd = findViewById(R.id.tabSetDnd)
        paneSetGeneral = findViewById(R.id.paneSetGeneral)
        paneSetPerf = findViewById(R.id.paneSetPerf)
        paneSetDnd = findViewById(R.id.paneSetDnd)
        swGameTurboSidebar = findViewById(R.id.swGameTurboSidebar)
        tvSetShizukuStatus = findViewById(R.id.tvSetShizukuStatus)
        tvSetOverlayStatus = findViewById(R.id.tvSetOverlayStatus)
    }

    private fun setupListeners() {
        tvTopShizuku.setOnClickListener { ShizukuBridge.requestPermissionOrBind() }
        findViewById<View>(R.id.btnTopAddGame).setOnClickListener { openAddGamesScreen() }
        findViewById<View>(R.id.btnTopSettings).setOnClickListener { openSettingsScreen() }
        findViewById<View>(R.id.btnBackFromAddGames).setOnClickListener { showMainGameSpace() }
        findViewById<View>(R.id.btnBackFromSettings).setOnClickListener { showMainGameSpace() }

        findViewById<View>(R.id.btnPlaySelectedGame).setOnClickListener {
            val chosen = loadedGames.firstOrNull { it.pkg == selectedGamePkg } ?: loadedGames.firstOrNull()
            if (chosen == null) {
                openAddGamesScreen()
            } else {
                launchGameWithBoost(chosen.pkg, chosen.label)
            }
        }

        chipQuickMode.setOnClickListener {
            store.setLaunchPerfMode(!store.getLaunchPerfMode())
            refreshUiState()
        }

        chipQuickHz.setOnClickListener {
            val next = when (store.getLaunchTargetHz()) {
                0 -> 60
                60 -> 90
                90 -> 120
                else -> 0
            }
            store.setLaunchTargetHz(next)
            refreshUiState()
        }

        chipQuickSidebar.setOnClickListener { toggleOverlaySidebar() }

        etSearchApps.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderAddGamesColumns(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        // Settings tabs
        tabSetGeneral.setOnClickListener { selectSettingsTab(0) }
        tabSetPerf.setOnClickListener { selectSettingsTab(1) }
        tabSetDnd.setOnClickListener { selectSettingsTab(2) }

        swGameTurboSidebar.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSidebarSwitch) return@setOnCheckedChangeListener
            if (isChecked != TurboOverlayService.isRunning) {
                toggleOverlaySidebar()
            }
        }

        findViewById<View>(R.id.btnSetConnectShizuku).setOnClickListener {
            ShizukuBridge.requestPermissionOrBind()
        }
        findViewById<View>(R.id.btnSetAddGames).setOnClickListener { openAddGamesScreen() }
        findViewById<View>(R.id.btnSetPickDock).setOnClickListener { showDockAppPicker() }
        findViewById<View>(R.id.btnSetVoiceStudio).setOnClickListener {
            try {
                startActivity(Intent(this, VoiceStudioActivity::class.java))
            } catch (_: Throwable) {
                Toast.makeText(this, "Gagal membuka Voice Studio", Toast.LENGTH_SHORT).show()
            }
        }

        val swLaunchPerf = findViewById<Switch>(R.id.swSetLaunchPerf)
        swLaunchPerf.isChecked = store.getLaunchPerfMode()
        swLaunchPerf.setOnCheckedChangeListener { _, checked ->
            if (suppressSidebarSwitch) return@setOnCheckedChangeListener
            store.setLaunchPerfMode(checked)
            refreshUiState()
        }

        val swClear = findViewById<Switch>(R.id.swSetAutoClearRam)
        swClear.isChecked = store.getAutoClearRamOnLaunch()
        swClear.setOnCheckedChangeListener { _, checked ->
            store.setAutoClearRamOnLaunch(checked)
        }

        val swRestore = findViewById<Switch>(R.id.swSetAutoRestore)
        swRestore.isChecked = store.getAutoRestoreEnabled()
        swRestore.setOnCheckedChangeListener { _, checked ->
            store.setAutoRestoreEnabled(checked)
        }

        findViewById<View>(R.id.btnSetHzAuto).setOnClickListener { store.setLaunchTargetHz(0); refreshUiState() }
        findViewById<View>(R.id.btnSetHz60).setOnClickListener { store.setLaunchTargetHz(60); refreshUiState() }
        findViewById<View>(R.id.btnSetHz90).setOnClickListener { store.setLaunchTargetHz(90); refreshUiState() }
        findViewById<View>(R.id.btnSetHz120).setOnClickListener { store.setLaunchTargetHz(120); refreshUiState() }

        findViewById<View>(R.id.btnSetResetFactory).setOnClickListener {
            if (!worker.isShutdown) try {
                worker.execute {
                    val ok = SystemTweaks.resetFactoryDefaults()
                    runOnUiThread {
                        Toast.makeText(
                            this,
                            if (ok) "Setelan Hz & performa kembali ke default pabrik" else "Hubungkan Shizuku dulu",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } catch (_: Throwable) {
            }
        }

        findViewById<View>(R.id.btnSetGrantOverlay).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                try {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                    )
                } catch (_: Throwable) {
                    Toast.makeText(this, "Buka Setelan > Aplikasi > Game Turbo > Tampil di atas aplikasi lain", Toast.LENGTH_LONG).show()
                }
            } else {
                Toast.makeText(this, "Izin Overlay sudah aktif", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<View>(R.id.btnSetGrantDnd).setOnClickListener {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (!nm.isNotificationPolicyAccessGranted) {
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                } catch (_: Throwable) {
                    Toast.makeText(this, "Buka Setelan > Akses Jangan Ganggu untuk Game Turbo", Toast.LENGTH_LONG).show()
                }
            } else {
                Toast.makeText(this, "Izin Mode Fokus (DND) sudah aktif", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showMainGameSpace() {
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(etSearchApps.windowToken, 0)
        } catch (_: Throwable) {
        }
        viewAddGames.visibility = View.GONE
        viewSettings.visibility = View.GONE
        viewGameSpace.visibility = View.VISIBLE
        releaseAddGamesMemory()
        reloadGameSpace()
        refreshUiState()
    }

    private fun openAddGamesScreen() {
        viewGameSpace.visibility = View.GONE
        viewSettings.visibility = View.GONE
        viewAddGames.visibility = View.VISIBLE
        etSearchApps.setText("")
        loadAllAppsForPicker()
    }

    private fun openSettingsScreen() {
        viewGameSpace.visibility = View.GONE
        viewAddGames.visibility = View.GONE
        viewSettings.visibility = View.VISIBLE
        selectSettingsTab(0)
        refreshUiState()
    }

    private fun selectSettingsTab(index: Int) {
        val tabs = listOf(tabSetGeneral, tabSetPerf, tabSetDnd)
        val panes = listOf(paneSetGeneral, paneSetPerf, paneSetDnd)
        tabs.forEachIndexed { idx, tv ->
            val active = (idx == index)
            tv.setBackgroundResource(if (active) R.drawable.bg_tab_selected_navy else 0)
            tv.setTextColor(Color.parseColor(if (active) "#2088FF" else "#8A95A5"))
            panes[idx].visibility = if (active) View.VISIBLE else View.GONE
        }
    }

    private fun toggleOverlaySidebar() {
        if (TurboOverlayService.isRunning) {
            stopService(Intent(this, TurboOverlayService::class.java))
            viewGameSpace.postDelayed({ refreshUiState() }, 220L)
        } else {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Aktifkan Izin Overlay dulu di Setelan > Jangan ganggu", Toast.LENGTH_SHORT).show()
                refreshUiState()
                return
            }
            requestPostNotifIfNeeded()
            try {
                ContextCompat.startForegroundService(this, Intent(this, TurboOverlayService::class.java))
                viewGameSpace.postDelayed({ refreshUiState() }, 260L)
            } catch (_: Throwable) {
                Toast.makeText(this, "Gagal menjalankan layanan overlay", Toast.LENGTH_SHORT).show()
                refreshUiState()
            }
        }
    }

    private fun refreshTopStats(scheduleFollowUp: Boolean = true) {
        val battIntent = try {
            registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Throwable) {
            null
        }
        val level = battIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 0
        tvTopBattery.text = "BAT $pct%"

        if (!worker.isShutdown) try {
            worker.execute {
                val snap = telemetry.sample()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    tvTopCpu.text = "CPU ${snap.cpuLoadPercent}%"
                    if (scheduleFollowUp && snap.cpuLoadPercent == 0 && snap.shizukuActive) {
                        viewGameSpace.postDelayed({
                            if (!isFinishing && !isDestroyed && viewGameSpace.visibility == View.VISIBLE) {
                                refreshTopStats(scheduleFollowUp = false)
                            }
                        }, 950L)
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun reloadGameSpace() {
        if (worker.isShutdown) return
        try {
            worker.execute {
                val pm = packageManager
                val games = store.getGameList()
                val loaded = ArrayList<AppEntry>(games.size)
                for (pkg in games) {
                    try {
                        val info = pm.getApplicationInfo(pkg, 0)
                        val icon = pm.getApplicationIcon(info)
                        val label = pm.getApplicationLabel(info).toString()
                        loaded.add(AppEntry(pkg, label, icon))
                    } catch (_: Throwable) {
                    }
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    loadedGames = loaded
                    if (loaded.none { it.pkg == selectedGamePkg }) {
                        selectedGamePkg = loaded.firstOrNull()?.pkg.orEmpty()
                    }
                    renderLeftGameList()
                    renderSelectedGameShowcase()
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun renderLeftGameList() {
        gameListLeftContainer.removeAllViews()
        val d = resources.displayMetrics.density
        if (loadedGames.isEmpty()) {
            val empty = TextView(this).apply {
                text = "Belum ada game.\nKetuk + di kanan atas."
                setTextColor(Color.parseColor("#8A95A5"))
                textSize = 12f
                setPadding((8 * d).toInt(), (16 * d).toInt(), (8 * d).toInt(), (16 * d).toInt())
            }
            gameListLeftContainer.addView(empty)
            return
        }
        for (item in loadedGames) {
            val isSel = (item.pkg == selectedGamePkg)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(if (isSel) R.drawable.bg_game_row_selected else 0)
                setPadding((10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (4 * d).toInt() }
                setOnClickListener {
                    selectedGamePkg = item.pkg
                    renderLeftGameList()
                    renderSelectedGameShowcase()
                }
            }
            val iconPx = ((if (isSel) 38 else 30) * d).toInt()
            val iv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(iconPx, iconPx)
                setImageDrawable(item.icon)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            val tv = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = (10 * d).toInt()
                }
                text = item.label
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(Color.parseColor(if (isSel) "#FFFFFF" else "#8A94A6"))
                textSize = if (isSel) 13f else 11.5f
            }
            row.addView(iv)
            row.addView(tv)
            gameListLeftContainer.addView(row)
        }
    }

    private fun renderSelectedGameShowcase() {
        val sel = loadedGames.firstOrNull { it.pkg == selectedGamePkg }
        if (sel == null) {
            ivSelectedGameIcon.setImageResource(R.drawable.ic_launcher_game_turbo)
            tvSelectedGameName.text = "Belum ada game"
            tvSelectedGameSub.text = "Ketuk + di kanan atas untuk menambah game"
        } else {
            ivSelectedGameIcon.setImageDrawable(sel.icon)
            tvSelectedGameName.text = sel.label
            tvSelectedGameSub.text = sel.pkg
        }
    }

    private fun loadAllAppsForPicker() {
        if (worker.isShutdown) return
        try {
            worker.execute {
                val pm = packageManager
                val mainIntent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
                val apps = pm.queryIntentActivities(mainIntent, 0)
                    .distinctBy { it.activityInfo.packageName }
                    .filter { it.activityInfo.packageName != packageName }
                    .mapNotNull { ri ->
                        try {
                            val pkg = ri.activityInfo.packageName
                            val label = ri.loadLabel(pm).toString()
                            val icon = ri.loadIcon(pm)
                            AppEntry(pkg, label, icon)
                        } catch (_: Throwable) {
                            null
                        }
                    }
                    .sortedBy { it.label.lowercase() }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    allInstalledApps = apps
                    etSearchApps.hint = "Cari di antara ${apps.size} apl"
                    renderAddGamesColumns(etSearchApps.text?.toString().orEmpty())
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun renderAddGamesColumns(query: String) {
        val q = query.trim().lowercase()
        val currentSet = store.getGameList().toMutableSet()
        val filtered = if (q.isEmpty()) allInstalledApps else allInstalledApps.filter {
            it.label.lowercase().contains(q) || it.pkg.lowercase().contains(q)
        }
        val added = filtered.filter { currentSet.contains(it.pkg) }
        val unadded = filtered.filter { !currentSet.contains(it.pkg) }

        tvAddedCount.text = "${added.size} permainan ditambahkan"
        tvUnaddedCount.text = "${unadded.size} permainan belum ditambahkan"

        addedGamesContainer.removeAllViews()
        unaddedGamesContainer.removeAllViews()
        val d = resources.displayMetrics.density

        fun buildAppRow(entry: AppEntry, checked: Boolean): View {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (7 * d).toInt(), 0, (7 * d).toInt())
            }
            val iv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams((32 * d).toInt(), (32 * d).toInt())
                setImageDrawable(entry.icon)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            val tv = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = (10 * d).toInt()
                    marginEnd = (8 * d).toInt()
                }
                text = entry.label
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(Color.WHITE)
                textSize = 13f
            }
            val sw = Switch(this).apply {
                isChecked = checked
                setOnCheckedChangeListener { _, isNowChecked ->
                    val updated = store.getGameList().toMutableSet()
                    if (isNowChecked) updated.add(entry.pkg) else updated.remove(entry.pkg)
                    store.setGameList(updated)
                    viewAddGames.post {
                        if (!isFinishing && !isDestroyed) {
                            renderAddGamesColumns(etSearchApps.text?.toString().orEmpty())
                        }
                    }
                }
            }
            row.addView(iv)
            row.addView(tv)
            row.addView(sw)
            return row
        }

        for (e in added) addedGamesContainer.addView(buildAppRow(e, true))
        for (e in unadded) unaddedGamesContainer.addView(buildAppRow(e, false))
    }

    private fun refreshUiState() {
        val isPerf = store.getLaunchPerfMode()
        chipQuickMode.text = if (isPerf) "Performa" else "Seimbang"
        chipQuickMode.setBackgroundResource(if (isPerf) R.drawable.bg_chip_active_orange else R.drawable.bg_chip_active_cyan)

        val hz = store.getLaunchTargetHz()
        chipQuickHz.text = if (hz == 0) "Auto Hz" else "${hz}Hz"

        val sidebarOn = TurboOverlayService.isRunning
        chipQuickSidebar.text = if (sidebarOn) "Sidebar: ON" else "Sidebar: OFF"
        chipQuickSidebar.setBackgroundResource(if (sidebarOn) R.drawable.bg_chip_active_cyan else R.drawable.bg_chip_dark)

        suppressSidebarSwitch = true
        swGameTurboSidebar.isChecked = sidebarOn
        findViewById<Switch>(R.id.swSetLaunchPerf).isChecked = isPerf
        suppressSidebarSwitch = false
        findViewById<View>(R.id.btnSetHzAuto).setBackgroundResource(if (hz == 0) R.drawable.bg_chip_active_cyan else R.drawable.bg_chip_dark)
        findViewById<View>(R.id.btnSetHz60).setBackgroundResource(if (hz == 60) R.drawable.bg_chip_active_cyan else R.drawable.bg_chip_dark)
        findViewById<View>(R.id.btnSetHz90).setBackgroundResource(if (hz == 90) R.drawable.bg_chip_active_cyan else R.drawable.bg_chip_dark)
        findViewById<View>(R.id.btnSetHz120).setBackgroundResource(if (hz == 120) R.drawable.bg_chip_active_cyan else R.drawable.bg_chip_dark)

        val overlayOk = Settings.canDrawOverlays(this)
        tvSetOverlayStatus.text = if (overlayOk) "Izin Overlay: Aktif" else "Izin Overlay: Belum aktif"
        shizukuListener(ShizukuBridge.isConnected())
    }

    private fun playIntroSplashAnimation() {
        introSplashOverlay.visibility = View.VISIBLE
        introSplashOverlay.alpha = 1f
        introSubText.text = "Memuat Game Space..."
        var dismissed = false
        fun dismissSplash() {
            if (dismissed || isFinishing || isDestroyed) return
            dismissed = true
            introLottieView.cancelAnimation()
            introSplashOverlay.animate()
                .alpha(0f)
                .setDuration(220L)
                .withEndAction {
                    introSplashOverlay.visibility = View.GONE
                    releaseLottieMemory()
                }
                .start()
        }
        introSplashOverlay.setOnClickListener { dismissSplash() }
        try {
            introLottieView.removeAllAnimatorListeners()
            introLottieView.imageAssetsFolder = "gamebooster_start_lottie/images"
            introLottieView.setAnimation("gamebooster_start_lottie/startUpAnimation.json")
            introLottieView.speed = 1.45f
            introLottieView.repeatCount = 0
            introLottieView.addAnimatorListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    dismissSplash()
                }
            })
            introLottieView.playAnimation()
        } catch (_: Throwable) {
            dismissSplash()
        }
        introSplashOverlay.postDelayed({ dismissSplash() }, 2100L)
    }

    private fun launchGameWithBoost(pkg: String, label: String) {
        if (isLaunchingGame) return
        val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
        if (launchIntent == null) {
            Toast.makeText(this, "Game $label tidak ditemukan", Toast.LENGTH_SHORT).show()
            return
        }
        isLaunchingGame = true

        if (Settings.canDrawOverlays(this) && !TurboOverlayService.isRunning) {
            requestPostNotifIfNeeded()
            try {
                ContextCompat.startForegroundService(this, Intent(this, TurboOverlayService::class.java))
            } catch (_: Throwable) {
            }
        }

        val isPerf = store.getLaunchPerfMode()
        val targetHz = store.getLaunchTargetHz()
        val clearRam = store.getAutoClearRamOnLaunch()
        Thread {
            try {
                val mode = if (isPerf) SystemTweaks.PerfMode.PERFORMANCE else SystemTweaks.PerfMode.STANDARD
                SystemTweaks.applyGameMode(pkg, mode)
                if (targetHz > 0) SystemTweaks.setRefreshRate(targetHz)
                if (clearRam) SystemTweaks.clearBackgroundSafe()
            } catch (_: Throwable) {
            }
        }.start()

        introSplashOverlay.visibility = View.VISIBLE
        introSplashOverlay.alpha = 1f
        introSplashOverlay.setOnClickListener(null)
        introSubText.text = "Mempercepat $label..."
        try {
            introLottieView.removeAllAnimatorListeners()
            introLottieView.imageAssetsFolder = "gamebooster_start_lottie/images"
            introLottieView.setAnimation("gamebooster_start_lottie/startUpAnimation.json")
            introLottieView.speed = 2.0f
            introLottieView.repeatCount = 0
            introLottieView.playAnimation()
        } catch (_: Throwable) {
        }

        introSplashOverlay.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            introLottieView.cancelAnimation()
            try {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launchIntent)
                @Suppress("DEPRECATION")
                overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
            } catch (_: Throwable) {
            }
            introSplashOverlay.postDelayed({
                introSplashOverlay.visibility = View.GONE
                releaseLottieMemory()
                isLaunchingGame = false
                if (!isFinishing && !isDestroyed) {
                    finish()
                }
            }, 250L)
        }, 1150L)
    }

    private fun requestPostNotifIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2001)
            }
        }
    }

    private fun showDockAppPicker() {
        if (worker.isShutdown) return
        try {
            worker.execute {
                val pm = packageManager
                val mainIntent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
                val apps = pm.queryIntentActivities(mainIntent, 0)
                    .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                    .distinctBy { it.first }
                    .filter { it.first != packageName }
                    .sortedBy { it.second.lowercase() }

                val current = store.getDockApps().toMutableSet()
                val labels = apps.map { it.second }.toTypedArray()
                val checked = BooleanArray(apps.size) { idx -> current.contains(apps[idx].first) }

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    AlertDialog.Builder(this)
                        .setTitle("Pilih Aplikasi Dock Multitasking")
                        .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                            val pkg = apps[which].first
                            if (isChecked) current.add(pkg) else current.remove(pkg)
                        }
                        .setPositiveButton("Simpan") { _, _ ->
                            store.setDockApps(current)
                            Toast.makeText(this, "Dock diperbarui (${current.size} aplikasi)", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("Batal", null)
                        .show()
                }
            }
        } catch (_: Throwable) {
        }
    }
}
