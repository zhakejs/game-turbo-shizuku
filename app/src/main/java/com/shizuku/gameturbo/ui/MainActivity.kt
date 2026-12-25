package com.shizuku.gameturbo.ui

import android.Manifest
import androidx.appcompat.app.AlertDialog
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import com.airbnb.lottie.LottieAnimationView
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.shizuku.gameturbo.R
import com.shizuku.gameturbo.data.GameProfileStore
import com.shizuku.gameturbo.overlay.TurboOverlayService
import com.shizuku.gameturbo.shizuku.ShizukuBridge
import com.shizuku.gameturbo.shizuku.SystemTweaks
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var store: GameProfileStore
    private lateinit var tvStatusShizuku: TextView
    private lateinit var tvStatusOverlay: TextView
    private lateinit var btnToggleOverlay: Button
    private lateinit var gameSpaceContainer: LinearLayout
    private lateinit var tvGameSpaceEmpty: TextView
    private lateinit var introSplashOverlay: View
    private lateinit var introLottieView: LottieAnimationView
    private lateinit var introSubText: TextView

    private val worker = Executors.newSingleThreadExecutor()
    private var isLaunchingGame = false

    private val shizukuListener: (Boolean) -> Unit = { connected ->
        runOnUiThread {
            val mode = if (ShizukuBridge.isUsingUserService()) "Service" else "Direct"
            val err = ShizukuBridge.lastError
            tvStatusShizuku.text = if (connected) {
                if (err.isNotEmpty()) "Shizuku: Terhubung ($mode • $err)" else "Shizuku: Terhubung (UID 2000 • $mode)"
            } else if (ShizukuBridge.isShizukuAlive()) {
                if (err.isNotEmpty()) "Shizuku: Aktif ($err) — ketuk tombol di bawah" else "Shizuku: Aktif — ketuk tombol di bawah untuk izin"
            } else {
                "Shizuku: Belum berjalan (buka aplikasi Shizuku dulu)"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = GameProfileStore(this)
        ShizukuBridge.init()

        tvStatusShizuku = findViewById(R.id.tvStatusShizuku)
        tvStatusOverlay = findViewById(R.id.tvStatusOverlay)
        btnToggleOverlay = findViewById(R.id.btnToggleOverlay)
        gameSpaceContainer = findViewById(R.id.gameSpaceContainer)
        tvGameSpaceEmpty = findViewById(R.id.tvGameSpaceEmpty)
        introSplashOverlay = findViewById(R.id.introSplashOverlay)
        introLottieView = findViewById(R.id.introLottieView)
        introSubText = findViewById(R.id.introSubText)

        playIntroSplashAnimation()
        setupLaunchSettingsUi()

        findViewById<View>(R.id.btnPickGames).setOnClickListener {
            showGameSpacePicker()
        }

        findViewById<Button>(R.id.btnConnectShizuku).setOnClickListener {
            ShizukuBridge.requestPermissionOrBind()
        }

        findViewById<Button>(R.id.btnGrantOverlay).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (_: Throwable) {
                    Toast.makeText(this, "Buka Setelan > Aplikasi > Game Turbo > Tampil di atas aplikasi lain", Toast.LENGTH_LONG).show()
                }
            } else {
                Toast.makeText(this, "Izin Overlay sudah aktif", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnGrantDnd).setOnClickListener {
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

        findViewById<Button>(R.id.btnPickDockApps).setOnClickListener {
            showDockAppPicker()
        }

        findViewById<Button>(R.id.btnOpenVoiceStudio).setOnClickListener {
            try {
                startActivity(Intent(this, VoiceStudioActivity::class.java))
            } catch (_: Throwable) {
                Toast.makeText(this, "Gagal membuka Voice Studio", Toast.LENGTH_SHORT).show()
            }
        }

        val swAutoRestore = findViewById<Switch>(R.id.swAutoRestore)
        swAutoRestore.isChecked = store.getAutoRestoreEnabled()
        swAutoRestore.setOnCheckedChangeListener { _, isChecked ->
            store.setAutoRestoreEnabled(isChecked)
        }

        findViewById<Button>(R.id.btnResetFactory).setOnClickListener {
            if (!worker.isShutdown) try { worker.execute {
                val ok = SystemTweaks.resetFactoryDefaults()
                runOnUiThread {
                    Toast.makeText(
                        this,
                        if (ok) "Setelan Hz & performa kembali ke default pabrik" else "Hubungkan Shizuku dulu",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } } catch (_: Throwable) {}
        }

        btnToggleOverlay.setOnClickListener {
            if (TurboOverlayService.isRunning) {
                stopService(Intent(this, TurboOverlayService::class.java))
                btnToggleOverlay.postDelayed({ refreshUiState() }, 200)
            } else {
                if (!Settings.canDrawOverlays(this)) {
                    Toast.makeText(this, "Aktifkan Izin Overlay terlebih dahulu", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                requestPostNotifIfNeeded()
                val svcIntent = Intent(this, TurboOverlayService::class.java)
                try {
                    ContextCompat.startForegroundService(this, svcIntent)
                    btnToggleOverlay.postDelayed({ refreshUiState() }, 250)
                } catch (_: Throwable) {
                    Toast.makeText(this, "Gagal menjalankan layanan overlay — cek izin baterai/notifikasi", Toast.LENGTH_LONG).show()
                }
            }
        }

        ShizukuBridge.addStatusListener(shizukuListener)
        populateGameSpace()
    }

    override fun onResume() {
        super.onResume()
        isLaunchingGame = false
        ShizukuBridge.bindServiceIfReady()
        refreshUiState()
    }

    override fun onDestroy() {
        ShizukuBridge.removeStatusListener(shizukuListener)
        try {
            introLottieView.cancelAnimation()
            introSplashOverlay.animate().cancel()
        } catch (_: Throwable) {
        }
        worker.shutdownNow()
        super.onDestroy()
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
                .withEndAction { introSplashOverlay.visibility = View.GONE }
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

    private fun setupLaunchSettingsUi() {
        val btnBal = findViewById<TextView>(R.id.btnLaunchModeBal)
        val btnPerf = findViewById<TextView>(R.id.btnLaunchModePerf)
        val btnHzAuto = findViewById<TextView>(R.id.btnLaunchHzAuto)
        val btnHz60 = findViewById<TextView>(R.id.btnLaunchHz60)
        val btnHz90 = findViewById<TextView>(R.id.btnLaunchHz90)
        val btnHz120 = findViewById<TextView>(R.id.btnLaunchHz120)
        val swClear = findViewById<Switch>(R.id.swAutoClearRam)

        fun refreshLaunchChips() {
            val isPerf = store.getLaunchPerfMode()
            btnBal.setBackgroundResource(if (!isPerf) R.drawable.bg_chip_active_cyan else R.drawable.bg_chip_dark)
            btnPerf.setBackgroundResource(if (isPerf) R.drawable.bg_chip_active_orange else R.drawable.bg_chip_dark)
            val hz = store.getLaunchTargetHz()
            btnHzAuto.setBackgroundResource(if (hz == 0) R.drawable.bg_chip_active_cyan else R.drawable.bg_chip_dark)
            btnHz60.setBackgroundResource(if (hz == 60) R.drawable.bg_chip_active_cyan else R.drawable.bg_chip_dark)
            btnHz90.setBackgroundResource(if (hz == 90) R.drawable.bg_chip_active_cyan else R.drawable.bg_chip_dark)
            btnHz120.setBackgroundResource(if (hz == 120) R.drawable.bg_chip_active_cyan else R.drawable.bg_chip_dark)
        }

        refreshLaunchChips()
        btnBal.setOnClickListener { store.setLaunchPerfMode(false); refreshLaunchChips() }
        btnPerf.setOnClickListener { store.setLaunchPerfMode(true); refreshLaunchChips() }
        btnHzAuto.setOnClickListener { store.setLaunchTargetHz(0); refreshLaunchChips() }
        btnHz60.setOnClickListener { store.setLaunchTargetHz(60); refreshLaunchChips() }
        btnHz90.setOnClickListener { store.setLaunchTargetHz(90); refreshLaunchChips() }
        btnHz120.setOnClickListener { store.setLaunchTargetHz(120); refreshLaunchChips() }

        swClear.isChecked = store.getAutoClearRamOnLaunch()
        swClear.setOnCheckedChangeListener { _, isChecked ->
            store.setAutoClearRamOnLaunch(isChecked)
        }
    }

    private fun populateGameSpace() {
        if (worker.isShutdown) return
        try {
            worker.execute {
                val pm = packageManager
                val games = store.getGameList()
                val loaded = ArrayList<Triple<String, Drawable, String>>(games.size)
                for (pkg in games) {
                    try {
                        val info = pm.getApplicationInfo(pkg, 0)
                        val icon = pm.getApplicationIcon(info)
                        val label = pm.getApplicationLabel(info).toString()
                        loaded.add(Triple(pkg, icon, label))
                    } catch (_: Throwable) {
                    }
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    gameSpaceContainer.removeAllViews()
                    tvGameSpaceEmpty.visibility = if (loaded.isEmpty()) View.VISIBLE else View.GONE
                    val d = resources.displayMetrics.density
                    for ((pkg, icon, label) in loaded) {
                        val card = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER_HORIZONTAL
                            setBackgroundResource(R.drawable.bg_chip_dark)
                            setPadding((10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt())
                            layoutParams = LinearLayout.LayoutParams((96 * d).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                                marginEnd = (8 * d).toInt()
                            }
                            setOnClickListener { launchGameWithBoost(pkg, label) }
                        }
                        val iv = ImageView(this).apply {
                            layoutParams = LinearLayout.LayoutParams((46 * d).toInt(), (46 * d).toInt())
                            setImageDrawable(icon)
                            scaleType = ImageView.ScaleType.FIT_CENTER
                        }
                        val tv = TextView(this).apply {
                            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                                topMargin = (6 * d).toInt()
                            }
                            gravity = Gravity.CENTER
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            text = label
                            setTextColor(Color.WHITE)
                            textSize = 11f
                        }
                        val pill = TextView(this).apply {
                            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                                topMargin = (5 * d).toInt()
                            }
                            setBackgroundResource(R.drawable.bg_chip_active_cyan)
                            setPadding((10 * d).toInt(), (2 * d).toInt(), (10 * d).toInt(), (2 * d).toInt())
                            text = "Mulai"
                            setTextColor(Color.WHITE)
                            textSize = 10f
                        }
                        card.addView(iv)
                        card.addView(tv)
                        card.addView(pill)
                        gameSpaceContainer.addView(card)
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun launchGameWithBoost(pkg: String, label: String) {
        if (isLaunchingGame) return
        val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
        if (launchIntent == null) {
            Toast.makeText(this, "Game $label tidak ditemukan", Toast.LENGTH_SHORT).show()
            return
        }

        isLaunchingGame = true
        // 1. Pastikan Sidebar Game Turbo aktif sebelum masuk game
        if (Settings.canDrawOverlays(this) && !TurboOverlayService.isRunning) {
            requestPostNotifIfNeeded()
            try {
                ContextCompat.startForegroundService(this, Intent(this, TurboOverlayService::class.java))
            } catch (_: Throwable) {
            }
        }

        // 2. Terapkan setelan masuk game (Mode Performa + Target Hz + Auto Clear RAM) lewat Shizuku
        val isPerf = store.getLaunchPerfMode()
        val targetHz = store.getLaunchTargetHz()
        val clearRam = store.getAutoClearRamOnLaunch()
        if (!worker.isShutdown) {
            try {
                worker.execute {
                    val mode = if (isPerf) SystemTweaks.PerfMode.PERFORMANCE else SystemTweaks.PerfMode.STANDARD
                    SystemTweaks.applyGameMode(pkg, mode)
                    if (targetHz > 0) SystemTweaks.setRefreshRate(targetHz)
                    if (clearRam) SystemTweaks.clearBackgroundSafe()
                }
            } catch (_: Throwable) {
            }
        }

        // 3. Animasi masuk game resmi HyperOS Game Turbo (Lottie startUpAnimation.json)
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
                isLaunchingGame = false
            }, 250L)
        }, 1150L)
    }

    private fun showGameSpacePicker() {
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

                val current = store.getGameList().toMutableSet()
                val labels = apps.map { it.second }.toTypedArray()
                val checked = BooleanArray(apps.size) { idx -> current.contains(apps[idx].first) }

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    AlertDialog.Builder(this)
                        .setTitle("Pilih Game untuk Game Space")
                        .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                            val pkg = apps[which].first
                            if (isChecked) current.add(pkg) else current.remove(pkg)
                        }
                        .setPositiveButton("Simpan") { _, _ ->
                            store.setGameList(current)
                            populateGameSpace()
                            Toast.makeText(this, "Game Space diperbarui (${current.size} game)", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("Batal", null)
                        .show()
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun refreshUiState() {
        val overlayOk = Settings.canDrawOverlays(this)
        tvStatusOverlay.text = if (overlayOk) "Izin Overlay: Aktif" else "Izin Overlay: Belum aktif"
        btnToggleOverlay.text = if (TurboOverlayService.isRunning) {
            "Matikan Sidebar Game Turbo"
        } else {
            "Aktifkan Sidebar Game Turbo"
        }
        shizukuListener(ShizukuBridge.isConnected())
    }

    private fun requestPostNotifIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    2001
                )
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
