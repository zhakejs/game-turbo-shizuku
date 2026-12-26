package com.shizuku.gameturbo.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.shizuku.gameturbo.R
import com.shizuku.gameturbo.data.GameProfileStore
import com.shizuku.gameturbo.data.WindowSizePreset
import com.shizuku.gameturbo.freeform.FreeformLauncher
import com.shizuku.gameturbo.shizuku.ShizukuBridge
import com.shizuku.gameturbo.shizuku.SystemTweaks
import com.shizuku.gameturbo.shizuku.VoiceChangerController
import com.shizuku.gameturbo.telemetry.TelemetryReader
import com.shizuku.gameturbo.telemetry.TelemetrySnapshot
import com.shizuku.gameturbo.ui.MainActivity
import com.shizuku.gameturbo.ui.VoiceStudioActivity
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs

class TurboOverlayService : Service() {

    companion object {
        const val CHANNEL_ID = "gameturbo_overlay_channel"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.shizuku.gameturbo.STOP_OVERLAY"

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private lateinit var windowManager: WindowManager
    private lateinit var store: GameProfileStore
    private lateinit var telemetryReader: TelemetryReader

    private var handleView: View? = null
    private var handleParams: WindowManager.LayoutParams? = null
    private var panelView: View? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var isMiniMode: Boolean = false
    private var isClosingPanel: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val iconCache = ConcurrentHashMap<String, Pair<Drawable, CharSequence>>()

    private var currentPerfMode = SystemTweaks.PerfMode.STANDARD
    @Volatile
    private var refreshRateLocked = false
    @Volatile
    private var selectedHz = 0
    private var dndEnabled = false
    private var selectedPreset = WindowSizePreset.PHONE
    private var activeGamePkg = ""
    private var lastDetectedGamePkg = ""
    private var thermalGuardTriggered = false

    private fun runBg(block: () -> Unit) {
        if (worker.isShutdown) return
        try {
            worker.execute {
                try {
                    block()
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    private var screenReceiverRegistered = false
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    mainHandler.removeCallbacks(pollRunnable)
                    if (panelView != null && !isMiniMode) {
                        removePanel(animated = false)
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    if (isRunning && panelView != null) {
                        mainHandler.removeCallbacks(pollRunnable)
                        mainHandler.post(pollRunnable)
                    }
                }
            }
        }
    }

    // Polling HANYA jalan saat panelView terbuka & layar menyala; saat garis idle = 0% CPU & 0 shell call
    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isRunning || panelView == null) return
            runBg {
                val snap = telemetryReader.sample()
                mainHandler.post {
                    if (isRunning && panelView != null) updatePanelUi(snap)
                }
            }
            val delayMs = if (isMiniMode) 2500L else 1500L
            mainHandler.postDelayed(this, delayMs)
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        store = GameProfileStore(this)
        selectedPreset = store.getDefaultWindowPreset()
        telemetryReader = TelemetryReader(this)
        ShizukuBridge.init()
        ShizukuBridge.bindServiceIfReady()

        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            screenReceiverRegistered = true
        } catch (_: Throwable) {
        }

        startForegroundSafely()
        if (Settings.canDrawOverlays(this)) {
            attachHandle()
        } else {
            Toast.makeText(this, "Izin tampil di atas aplikasi lain belum aktif", Toast.LENGTH_SHORT).show()
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        if (screenReceiverRegistered) {
            try {
                unregisterReceiver(screenReceiver)
            } catch (_: Throwable) {
            }
            screenReceiverRegistered = false
        }
        mainHandler.removeCallbacksAndMessages(null)
        removePanel(animated = false)
        removeHandle()
        val shouldRestore = store.getAutoRestoreEnabled() && (currentPerfMode != SystemTweaks.PerfMode.OFF || refreshRateLocked)
        val pkgToReset = lastDetectedGamePkg
        if (shouldRestore) {
            Thread {
                SystemTweaks.resetFactoryDefaults(pkgToReset)
            }.start()
        }
        iconCache.clear()
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        handleView?.let { hv ->
            handleParams?.let { hp ->
                val (swLive, shLive) = FreeformLauncher.getLiveScreenSize(this)
                val isLand = swLive > shLive
                val minY = if (isLand) 36 else 120
                val maxY = (shLive - 140).coerceAtLeast(minY + 40)
                val defaultY = if (isLand) (shLive * 0.58f).toInt() else (shLive * 0.42f).toInt()
                hp.y = store.getHandleY(isLand, defaultY).coerceIn(minY, maxY)
                try {
                    windowManager.updateViewLayout(hv, hp)
                } catch (_: Throwable) {
                }
            }
        }
        if (panelView != null) {
            removePanel(animated = false)
            showPanel()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundSafely() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.channel_overlay_name),
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)

        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, TurboOverlayService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_game_turbo)
            .setContentTitle("Game Turbo Standby")
            .setContentText("Hanya garis tepi aktif (0% beban). Ketuk untuk cek performa.")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Matikan", stopIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun baseOverlayFlags(focusable: Boolean): Int {
        val base = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        return if (focusable) base else (base or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
    }

    private fun applyCutoutMode(params: WindowManager.LayoutParams) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun attachHandle() {
        if (handleView != null) return
        val v = LayoutInflater.from(this).inflate(R.layout.overlay_handle, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            baseOverlayFlags(focusable = false),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            val (swInit, shInit) = FreeformLauncher.getLiveScreenSize(this@TurboOverlayService)
            val isLandInit = swInit > shInit
            val defaultY = if (isLandInit) (shInit * 0.58f).toInt() else (shInit * 0.42f).toInt()
            val maxYInit = (shInit - 140).coerceAtLeast(100)
            y = store.getHandleY(isLandInit, defaultY).coerceIn(36, maxYInit)
            applyCutoutMode(this)
        }

        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var swipedOpen = false
        var movedVert = false

        v.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    swipedOpen = false
                    movedVert = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (!swipedOpen && dx > 36f && abs(dx) > abs(dy)) {
                        swipedOpen = true
                        togglePanel()
                        return@setOnTouchListener true
                    }
                    if (abs(dy) > 14f) {
                        movedVert = true
                        val (_, shLive) = FreeformLauncher.getLiveScreenSize(this)
                        val maxY = (shLive - 140).coerceAtLeast(100)
                        params.y = (startY + dy.toInt()).coerceIn(36, maxY)
                        try {
                            windowManager.updateViewLayout(v, params)
                        } catch (_: Throwable) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (movedVert) {
                        val (swNow, shNow) = FreeformLauncher.getLiveScreenSize(this)
                        store.setHandleY(swNow > shNow, params.y)
                    } else if (!swipedOpen) {
                        togglePanel()
                    }
                    true
                }
                else -> false
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            v.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                if (view.width > 0 && view.height > 0) {
                    view.systemGestureExclusionRects = listOf(Rect(0, 0, view.width, view.height))
                }
            }
        }
        try {
            windowManager.addView(v, params)
            handleView = v
            handleParams = params
        } catch (_: Throwable) {
        }
    }

    private fun removeHandle() {
        handleView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Throwable) {
            }
        }
        handleView = null
        handleParams = null
    }

    private fun togglePanel() {
        if (panelView != null) {
            removePanel()
        } else {
            showPanel()
        }
    }

    private fun showPanel() {
        if (panelView != null) return
        if (!ShizukuBridge.isConnected()) {
            ShizukuBridge.bindServiceIfReady()
        }

        val themedCtx = ContextThemeWrapper(this, R.style.Theme_GameTurbo)
        val v = LayoutInflater.from(themedCtx).inflate(R.layout.overlay_panel, null)
        val (sw, sh) = FreeformLauncher.getLiveScreenSize(this)
        val isLandscape = sw > sh
        val maxW = (sw - 24).coerceAtLeast(320)
        val panelWidth = (sw * if (isLandscape) 0.48f else 0.90f)
            .toInt()
            .coerceIn(320, maxW.coerceAtMost(760))
        val maxH = (sh - if (isLandscape) 40 else 140).coerceAtLeast(320)
        val panelHeight = (if (isLandscape) maxH else (sh * 0.56f).toInt()).coerceIn(320, maxH)

        val initX = if (isLandscape) 48 else ((sw - panelWidth) / 2).coerceAtLeast(12)
        val initY = if (isLandscape) 20 else 120
        val params = WindowManager.LayoutParams(
            panelWidth,
            panelHeight,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            baseOverlayFlags(focusable = false),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initX
            y = initY
            applyCutoutMode(this)
        }

        isMiniMode = false
        panelParams = params
        bindPanelButtons(v)
        attachPanelDragAndOutsideClose(v, params)
        populateDockApps(v)
        updateModeVisuals(v)

        try {
            v.translationX = -panelWidth.toFloat()
            v.scaleX = 0.96f
            v.alpha = 0f
            windowManager.addView(v, params)
            panelView = v
            isClosingPanel = false
            v.animate()
                .translationX(0f)
                .scaleX(1f)
                .alpha(1f)
                .setDuration(200L)
                .setInterpolator(DecelerateInterpolator(2.0f))
                .start()
            telemetryReader.resetBaselines()
            mainHandler.removeCallbacks(pollRunnable)
            mainHandler.post(pollRunnable)
        } catch (_: Throwable) {
        }
    }

    private fun removePanel(animated: Boolean = true) {
        mainHandler.removeCallbacks(pollRunnable)
        val view = panelView ?: return
        if (!animated) {
            isClosingPanel = false
            view.animate().cancel()
            try {
                windowManager.removeView(view)
            } catch (_: Throwable) {
            }
            panelView = null
            panelParams = null
            iconCache.clear()
            return
        }
        if (isClosingPanel) return
        isClosingPanel = true
        val slideDist = (panelParams?.width ?: view.width.coerceAtLeast(320)).toFloat()
        view.animate().cancel()
        view.animate()
            .translationX(-slideDist)
            .alpha(0f)
            .setDuration(150L)
            .setInterpolator(AccelerateInterpolator(1.6f))
            .withEndAction {
                try {
                    windowManager.removeView(view)
                } catch (_: Throwable) {
                }
                if (panelView === view) {
                    panelView = null
                    panelParams = null
                    iconCache.clear()
                }
                isClosingPanel = false
            }
            .start()
    }

    private fun animateButtonTap(target: View) {
        target.animate().cancel()
        target.animate()
            .scaleX(0.90f)
            .scaleY(0.90f)
            .setDuration(60L)
            .withEndAction {
                target.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(100L)
                    .setInterpolator(DecelerateInterpolator(2f))
                    .start()
            }
            .start()
    }

    private fun applyPerfMode(v: View, mode: SystemTweaks.PerfMode, clearRam: Boolean = false) {
        currentPerfMode = mode
        updateModeVisuals(v)
        val pkg = activeGamePkg
        val msg = when (mode) {
            SystemTweaks.PerfMode.OFF -> "Mode Mati (Normal)"
            SystemTweaks.PerfMode.STANDARD -> "Mode Seimbang aktif"
            SystemTweaks.PerfMode.PERFORMANCE -> if (clearRam) "Mode Nyala aktif + RAM dibersihkan" else "Mode Nyala (Performa) aktif"
            SystemTweaks.PerfMode.BATTERY -> "Mode Hemat aktif"
        }
        runBg {
            val ok = SystemTweaks.applyGameMode(pkg, mode)
            if (ok && clearRam) SystemTweaks.clearBackgroundSafe()
            mainHandler.post {
                Toast.makeText(
                    this,
                    if (ok) msg else "Shizuku belum terhubung",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun bindPanelButtons(v: View) {
        v.findViewById<View>(R.id.btnModeOff).setOnClickListener { btn ->
            animateButtonTap(btn)
            applyPerfMode(v, SystemTweaks.PerfMode.OFF)
        }
        v.findViewById<View>(R.id.btnModeStd).setOnClickListener { btn ->
            animateButtonTap(btn)
            applyPerfMode(v, SystemTweaks.PerfMode.STANDARD)
        }
        v.findViewById<View>(R.id.btnModeOn).setOnClickListener { btn ->
            animateButtonTap(btn)
            applyPerfMode(v, SystemTweaks.PerfMode.PERFORMANCE)
        }

        v.findViewById<TextView>(R.id.btnBoostAction).setOnClickListener { btn ->
            animateButtonTap(btn)
            val turnOn = (currentPerfMode != SystemTweaks.PerfMode.PERFORMANCE)
            applyPerfMode(
                v,
                if (turnOn) SystemTweaks.PerfMode.PERFORMANCE else SystemTweaks.PerfMode.STANDARD,
                clearRam = turnOn
            )
        }

        v.findViewById<View>(R.id.btnModePerf).setOnClickListener { btn ->
            animateButtonTap(btn)
            applyPerfMode(v, SystemTweaks.PerfMode.PERFORMANCE)
        }

        v.findViewById<View>(R.id.btnModeBalanced).setOnClickListener { btn ->
            animateButtonTap(btn)
            applyPerfMode(v, SystemTweaks.PerfMode.STANDARD)
        }

        updateHzVisuals(v)
        v.findViewById<View>(R.id.btnHz60).setOnClickListener { applyHz(60, v) }
        v.findViewById<View>(R.id.btnHz90).setOnClickListener { applyHz(90, v) }
        v.findViewById<View>(R.id.btnHz120).setOnClickListener { applyHz(120, v) }
        v.findViewById<View>(R.id.btnHzAuto).setOnClickListener { applyHz(0, v) }

        v.findViewById<View>(R.id.btnClearRam).setOnClickListener { btn ->
            animateButtonTap(btn)
            runBg {
                val ok = SystemTweaks.clearBackgroundSafe()
                mainHandler.post {
                    Toast.makeText(
                        this,
                        if (ok) "RAM & cache background dibersihkan" else "Butuh Shizuku untuk clear RAM",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        val btnDnd = v.findViewById<View>(R.id.btnDnd)
        val icBgDnd = v.findViewById<View>(R.id.icBgDnd)
        val tvLblDnd = v.findViewById<TextView>(R.id.tvLblDnd)
        icBgDnd.setBackgroundResource(if (dndEnabled) R.drawable.bg_circle_active_blue else R.drawable.bg_circle_dark)
        tvLblDnd.setTextColor(Color.parseColor(if (dndEnabled) "#1C7EFF" else "#A5AAB2"))
        btnDnd.setOnClickListener { btn ->
            animateButtonTap(btn)
            val target = !dndEnabled
            val ok = SystemTweaks.setDndEnabled(this, target)
            if (ok) {
                dndEnabled = target
                icBgDnd.setBackgroundResource(if (dndEnabled) R.drawable.bg_circle_active_blue else R.drawable.bg_circle_dark)
                tvLblDnd.setTextColor(Color.parseColor(if (dndEnabled) "#1C7EFF" else "#A5AAB2"))
            }
            Toast.makeText(
                this,
                if (ok) (if (dndEnabled) "Mode Fokus (DND) aktif" else "Mode Fokus dimatikan")
                else "Aktifkan izin DND di Dashboard dulu",
                Toast.LENGTH_SHORT
            ).show()
        }

        // Klik Pengubah suara -> langsung tutup overlay (0 render di belakang) & buka Voice Studio
        v.findViewById<View>(R.id.btnVoiceWrap).setOnClickListener {
            removePanel(animated = false)
            try {
                startActivity(
                    Intent(this, VoiceStudioActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Throwable) {
            }
        }

        v.findViewById<View>(R.id.btnScreenshot).setOnClickListener {
            removePanel(animated = false)
            mainHandler.postDelayed({
                runBg {
                    val ok = ShizukuBridge.exec("input keyevent 120") != null
                    if (!ok) {
                        mainHandler.post {
                            Toast.makeText(this, "Shizuku belum terhubung", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }, 180L)
        }

        // Klik Setelan -> tutup overlay dulu lalu buka Dashboard
        v.findViewById<View>(R.id.btnSettings).setOnClickListener {
            removePanel(animated = false)
            try {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Throwable) {
            }
        }

        v.findViewById<View>(R.id.btnResetAll).setOnClickListener { btn ->
            animateButtonTap(btn)
            currentPerfMode = SystemTweaks.PerfMode.OFF
            refreshRateLocked = false
            selectedHz = 0
            updateHzVisuals(v)
            if (dndEnabled) {
                if (SystemTweaks.setDndEnabled(this, false)) {
                    dndEnabled = false
                    icBgDnd.setBackgroundResource(R.drawable.bg_circle_dark)
                    tvLblDnd.setTextColor(Color.parseColor("#A5AAB2"))
                }
            }
            runBg { VoiceChangerController.disable(applicationContext) }
            updateModeVisuals(v)
            val pkg = lastDetectedGamePkg
            runBg {
                val ok = SystemTweaks.resetFactoryDefaults(pkg)
                mainHandler.post {
                    Toast.makeText(
                        this,
                        if (ok) "Semua setelan dikembalikan ke default (Mati)" else "Shizuku belum terhubung",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        val tvPreset = v.findViewById<TextView>(R.id.tvWindowPreset)
        tvPreset.text = selectedPreset.label
        tvPreset.setOnClickListener {
            val values = WindowSizePreset.entries
            selectedPreset = values[(selectedPreset.ordinal + 1) % values.size]
            store.setDefaultWindowPreset(selectedPreset)
            tvPreset.text = selectedPreset.label
        }
    }

    private fun updateMiniVisual(v: View, mini: Boolean) {
        isMiniMode = mini
        v.findViewById<View>(R.id.leftDockColumn).visibility = if (mini) View.GONE else View.VISIBLE
        v.findViewById<View>(R.id.modeAccentLine).visibility = if (mini) View.GONE else View.VISIBLE
        v.findViewById<View>(R.id.panelBodyScroll).visibility = if (mini) View.GONE else View.VISIBLE
        v.findViewById<View>(R.id.tvMiniTempLine).visibility = if (mini) View.VISIBLE else View.GONE
    }

    private fun attachPanelDragAndOutsideClose(v: View, params: WindowManager.LayoutParams) {
        v.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE && !isMiniMode) {
                removePanel()
                true
            } else {
                false
            }
        }

        val header = v.findViewById<View>(R.id.panelHeaderBar)
        var startX = 0
        var startY = 0
        var downX = 0f
        var downY = 0f
        header.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    downX = event.rawX
                    downY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val (sw, sh) = FreeformLauncher.getLiveScreenSize(this)
                    val curW = if (params.width > 0) params.width else v.width.coerceAtLeast(240)
                    val curH = if (params.height > 0) params.height else v.height.coerceAtLeast(110)
                    params.x = (startX + (event.rawX - downX).toInt())
                        .coerceIn(0, (sw - curW - 8).coerceAtLeast(0))
                    params.y = (startY + (event.rawY - downY).toInt())
                        .coerceIn(16, (sh - curH - 16).coerceAtLeast(16))
                    try {
                        windowManager.updateViewLayout(v, params)
                    } catch (_: Throwable) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val totalDx = event.rawX - downX
                    if (totalDx < -90f && params.x <= 24) {
                        removePanel()
                    }
                    true
                }
                else -> false
            }
        }

        val grip = v.findViewById<View>(R.id.resizeCornerGrip)
        var startW = 0
        var startH = 0
        var rDownX = 0f
        var rDownY = 0f
        grip.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startW = if (params.width > 0) params.width else v.width
                    startH = if (params.height > 0) params.height else v.height
                    rDownX = event.rawX
                    rDownY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val (sw, sh) = FreeformLauncher.getLiveScreenSize(this)
                    val maxW = (sw - params.x - 12).coerceAtLeast(280)
                    val maxH = (sh - params.y - 16).coerceAtLeast(172)
                    val newW = (startW + (event.rawX - rDownX).toInt()).coerceIn(280, maxW)
                    val newH = (startH + (event.rawY - rDownY).toInt()).coerceIn(168, maxH)
                    params.width = newW
                    params.height = newH
                    val shouldMini = newH < 260 || newW < 380
                    if (shouldMini != isMiniMode) {
                        updateMiniVisual(v, shouldMini)
                    }
                    try {
                        windowManager.updateViewLayout(v, params)
                    } catch (_: Throwable) {
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun updateHzVisuals(v: View) {
        v.findViewById<View>(R.id.btnHz60).setBackgroundResource(
            if (selectedHz == 60) R.drawable.bg_chip_active_cyan else R.drawable.bg_chip_dark
        )
        v.findViewById<View>(R.id.btnHz90).setBackgroundResource(
            if (selectedHz == 90) R.drawable.bg_chip_active_cyan else R.drawable.bg_chip_dark
        )
        v.findViewById<View>(R.id.btnHz120).setBackgroundResource(
            if (selectedHz == 120) R.drawable.bg_chip_active_cyan else R.drawable.bg_chip_dark
        )
        v.findViewById<View>(R.id.btnHzAuto).setBackgroundResource(
            if (selectedHz == 0) R.drawable.bg_chip_active_cyan else R.drawable.bg_chip_dark
        )
    }

    private fun applyHz(hz: Int, v: View) {
        runBg {
            val ok = SystemTweaks.setRefreshRate(hz)
            if (ok) {
                refreshRateLocked = (hz > 0)
                selectedHz = hz
            }
            val label = if (hz == 0) "Auto (60-120 Hz)" else "$hz Hz terkunci"
            mainHandler.post {
                if (ok && panelView === v) updateHzVisuals(v)
                Toast.makeText(
                    this,
                    if (ok) "Refresh rate: $label" else "Shizuku belum terhubung",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun populateDockApps(v: View) {
        val container = v.findViewById<LinearLayout>(R.id.dockAppContainer)
        container.removeAllViews()
        val dockApps = store.getDockApps()
        val iconSize = (36 * resources.displayMetrics.density).toInt()
        val pad = (7 * resources.displayMetrics.density).toInt()

        runBg {
            val pm = packageManager
            val loaded = ArrayList<Triple<String, Drawable, CharSequence>>(dockApps.size)
            for (pkg in dockApps) {
                try {
                    val cached = iconCache[pkg]
                    if (cached != null) {
                        loaded.add(Triple(pkg, cached.first, cached.second))
                    } else {
                        val appInfo = pm.getApplicationInfo(pkg, 0)
                        val icon = pm.getApplicationIcon(appInfo)
                        val label = pm.getApplicationLabel(appInfo)
                        iconCache[pkg] = icon to label
                        loaded.add(Triple(pkg, icon, label))
                    }
                } catch (_: Throwable) {
                }
            }
            mainHandler.post {
                if (!isRunning || panelView !== v) return@post
                container.removeAllViews()
                for ((pkg, icon, label) in loaded) {
                    val iv = ImageView(this@TurboOverlayService).apply {
                        layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                            bottomMargin = pad
                        }
                        setImageDrawable(icon)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        contentDescription = label
                        setOnClickListener {
                            val effectivePreset = selectedPreset
                            store.setWindowPreset(pkg, effectivePreset)
                            // Tutup panel langsung tanpa sisa render sebelum buka aplikasi
                            removePanel(animated = false)
                            runBg {
                                val ok = FreeformLauncher.launchInFreeform(this@TurboOverlayService, pkg, effectivePreset)
                                if (!ok) {
                                    mainHandler.post {
                                        Toast.makeText(
                                            this@TurboOverlayService,
                                            "Gagal membuka $pkg dalam mode Freeform",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            }
                        }
                    }
                    container.addView(iv)
                }
            }
        }
    }

    private fun updateModeVisuals(v: View) {
        val headerBg = v.findViewById<ImageView>(R.id.imgHeaderBg)
        val accentLine = v.findViewById<View>(R.id.modeAccentLine)
        val icPerf = v.findViewById<View>(R.id.icBgPerf)
        val icBal = v.findViewById<View>(R.id.icBgBalanced)
        val tvPerf = v.findViewById<TextView>(R.id.tvLblPerf)
        val tvBal = v.findViewById<TextView>(R.id.tvLblBalanced)
        val tvSwitchLbl = v.findViewById<TextView>(R.id.tvModeSwitchLabel)
        val btnOff = v.findViewById<TextView>(R.id.btnModeOff)
        val btnStd = v.findViewById<TextView>(R.id.btnModeStd)
        val btnOn = v.findViewById<TextView>(R.id.btnModeOn)
        val btnBoost = v.findViewById<TextView>(R.id.btnBoostAction)
        val graph = v.findViewById<RealtimeGraphView>(R.id.realtimeGraph)

        when (currentPerfMode) {
            SystemTweaks.PerfMode.OFF -> {
                tvSwitchLbl.text = "Mati"
                tvSwitchLbl.setTextColor(Color.parseColor("#8A94A6"))
                accentLine.setBackgroundColor(Color.parseColor("#8A94A6"))
                btnOff.setBackgroundResource(R.drawable.bg_inner_grid_card)
                btnOff.setTextColor(Color.parseColor("#FFFFFF"))
                btnStd.setBackgroundResource(R.drawable.bg_chip_dark)
                btnStd.setTextColor(Color.parseColor("#8A94A6"))
                btnOn.setBackgroundResource(R.drawable.bg_chip_dark)
                btnOn.setTextColor(Color.parseColor("#8A94A6"))
                btnBoost.text = "Boost"
                btnBoost.setTextColor(Color.parseColor("#1C7EFF"))
                graph.setThemeColor("#8A94A6")
                headerBg.setImageResource(R.drawable.bg_panel_balanced)
                icPerf.setBackgroundResource(R.drawable.bg_circle_dark)
                icBal.setBackgroundResource(R.drawable.bg_circle_dark)
                tvPerf.setTextColor(Color.parseColor("#A5AAB2"))
                tvBal.setTextColor(Color.parseColor("#A5AAB2"))
            }
            SystemTweaks.PerfMode.PERFORMANCE -> {
                tvSwitchLbl.text = "Nyala"
                tvSwitchLbl.setTextColor(Color.parseColor("#FF7A18"))
                accentLine.setBackgroundColor(Color.parseColor("#FF7A18"))
                btnOff.setBackgroundResource(R.drawable.bg_chip_dark)
                btnOff.setTextColor(Color.parseColor("#8A94A6"))
                btnStd.setBackgroundResource(R.drawable.bg_chip_dark)
                btnStd.setTextColor(Color.parseColor("#8A94A6"))
                btnOn.setBackgroundResource(R.drawable.bg_chip_active_orange)
                btnOn.setTextColor(Color.parseColor("#FFFFFF"))
                btnBoost.text = "Hentikan"
                btnBoost.setTextColor(Color.parseColor("#FF7A18"))
                graph.setThemeColor("#FF7A18")
                headerBg.setImageResource(R.drawable.bg_panel_perf)
                icPerf.setBackgroundResource(R.drawable.bg_circle_active_orange)
                icBal.setBackgroundResource(R.drawable.bg_circle_dark)
                tvPerf.setTextColor(Color.parseColor("#FF7A18"))
                tvBal.setTextColor(Color.parseColor("#A5AAB2"))
            }
            else -> {
                tvSwitchLbl.text = "Seimbang"
                tvSwitchLbl.setTextColor(Color.parseColor("#1C7EFF"))
                accentLine.setBackgroundColor(Color.parseColor("#1C7EFF"))
                btnOff.setBackgroundResource(R.drawable.bg_chip_dark)
                btnOff.setTextColor(Color.parseColor("#8A94A6"))
                btnStd.setBackgroundResource(R.drawable.bg_chip_active_cyan)
                btnStd.setTextColor(Color.parseColor("#FFFFFF"))
                btnOn.setBackgroundResource(R.drawable.bg_chip_dark)
                btnOn.setTextColor(Color.parseColor("#8A94A6"))
                btnBoost.text = "Boost"
                btnBoost.setTextColor(Color.parseColor("#1C7EFF"))
                graph.setThemeColor("#1C7EFF")
                headerBg.setImageResource(R.drawable.bg_panel_balanced)
                icPerf.setBackgroundResource(R.drawable.bg_circle_dark)
                icBal.setBackgroundResource(R.drawable.bg_circle_active_blue)
                tvPerf.setTextColor(Color.parseColor("#A5AAB2"))
                tvBal.setTextColor(Color.parseColor("#1C7EFF"))
            }
        }
    }

    private fun updatePanelUi(snap: TelemetrySnapshot) {
        val fg = snap.foregroundPackage
        if (fg.isNotBlank() && fg != packageName) {
            activeGamePkg = fg
            lastDetectedGamePkg = fg
        }

        if (currentPerfMode == SystemTweaks.PerfMode.PERFORMANCE &&
            (snap.cpuTempC >= 82f || snap.batteryTempC >= 45f)
        ) {
            if (!thermalGuardTriggered) {
                thermalGuardTriggered = true
                currentPerfMode = SystemTweaks.PerfMode.STANDARD
                val pkg = activeGamePkg
                runBg { SystemTweaks.applyGameMode(pkg, SystemTweaks.PerfMode.STANDARD) }
                panelView?.let { updateModeVisuals(it) }
                Toast.makeText(
                    this,
                    "Pengaman Suhu: HP panas, otomatis kembali ke Mode Seimbang",
                    Toast.LENGTH_LONG
                ).show()
            }
        } else if (snap.cpuTempC in 1f..74f && snap.batteryTempC in 1f..42f) {
            thermalGuardTriggered = false
        }

        val v = panelView ?: return
        v.findViewById<TextView>(R.id.tvFpsValue).text = "${snap.fps} FPS"
        v.findViewById<TextView>(R.id.tvHzStatus).text = "${snap.activeRefreshHz}Hz"
        v.findViewById<TextView>(R.id.tvCpuLoad).text = "CPU ${snap.cpuLoadPercent}% • ${snap.cpuFreqMhz}MHz"
        v.findViewById<TextView>(R.id.tvRamLoad).text =
            if (snap.ramTotalMb > 0) "${snap.ramUsedPercent}% (${snap.ramUsedMb}/${snap.ramTotalMb}MB)" else "--"

        val tvCpuTemp = v.findViewById<TextView>(R.id.tvCpuTemp)
        tvCpuTemp.text = String.format(Locale.US, "CPU %.1f°C | GPU %.1f°C", snap.cpuTempC, snap.gpuTempC)
        tvCpuTemp.setTextColor(
            when {
                snap.cpuTempC >= 78f -> Color.parseColor("#FF4444")
                snap.cpuTempC >= 65f -> Color.parseColor("#FFAA00")
                else -> Color.parseColor("#00FF9D")
            }
        )

        v.findViewById<TextView>(R.id.tvBattTemp).text =
            String.format(Locale.US, "BAT %.1f°C", snap.batteryTempC)
        v.findViewById<TextView>(R.id.tvMiniTempLine).text =
            String.format(Locale.US, "%d FPS • CPU %.1f°C • BAT %.1f°C", snap.fps, snap.cpuTempC, snap.batteryTempC)

        v.findViewById<TextView>(R.id.tvShizukuBadge).text =
            if (snap.shizukuActive) "Shizuku ON" else "Shizuku OFF"

        v.findViewById<RealtimeGraphView>(R.id.realtimeGraph)
            .addSample(snap.fps, snap.cpuLoadPercent, snap.cpuTempC)
    }
}
