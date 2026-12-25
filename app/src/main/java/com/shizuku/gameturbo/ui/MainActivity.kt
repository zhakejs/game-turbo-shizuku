package com.shizuku.gameturbo.ui

import android.Manifest
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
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

    private val worker = Executors.newSingleThreadExecutor()

    private val shizukuListener: (Boolean) -> Unit = { connected ->
        runOnUiThread {
            tvStatusShizuku.text = if (connected) {
                "Shizuku: Terhubung (UID 2000 siap)"
            } else if (ShizukuBridge.isShizukuAlive()) {
                "Shizuku: Aktif — ketuk tombol di bawah untuk izin"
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

        findViewById<Button>(R.id.btnGrantAccessibility).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: Throwable) {
                Toast.makeText(this, "Buka Setelan > Aksesibilitas > Aplikasi yang didownload", Toast.LENGTH_LONG).show()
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
            startActivity(Intent(this, VoiceStudioActivity::class.java))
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
                ContextCompat.startForegroundService(this, svcIntent)
                btnToggleOverlay.postDelayed({ refreshUiState() }, 250)
            }
        }

        ShizukuBridge.addStatusListener(shizukuListener)
    }

    override fun onResume() {
        super.onResume()
        ShizukuBridge.bindServiceIfReady()
        refreshUiState()
    }

    override fun onDestroy() {
        ShizukuBridge.removeStatusListener(shizukuListener)
        worker.shutdownNow()
        super.onDestroy()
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
