package com.shizuku.gameturbo.shizuku

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.shizuku.gameturbo.BuildConfig
import rikka.shizuku.Shizuku
import java.util.concurrent.CopyOnWriteArrayList

object ShizukuBridge {

    private const val REQUEST_CODE = 1042

    @Volatile
    private var shellService: IShellService? = null

    @Volatile
    private var isBinding = false

    @Volatile
    private var lastBindAttemptMs = 0L

    private val statusListeners = CopyOnWriteArrayList<(Boolean) -> Unit>()

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(BuildConfig.APPLICATION_ID, ShizukuShellService::class.java.name)
    )
        .daemon(false)
        .processNameSuffix("shell")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            isBinding = false
            shellService = if (binder != null && binder.pingBinder()) {
                IShellService.Stub.asInterface(binder)
            } else {
                null
            }
            notifyListeners()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            isBinding = false
            shellService = null
            notifyListeners()
        }
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == REQUEST_CODE && grantResult == PackageManager.PERMISSION_GRANTED) {
            bindServiceIfReady()
        } else {
            notifyListeners()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        bindServiceIfReady()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        shellService = null
        isBinding = false
        notifyListeners()
    }

    @Volatile
    private var initialized = false

    fun init() {
        if (initialized) return
        initialized = true
        try {
            Shizuku.addRequestPermissionResultListener(permissionListener)
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
        } catch (_: Throwable) {
        }
    }

    fun addStatusListener(listener: (Boolean) -> Unit) {
        statusListeners.add(listener)
        listener(isConnected())
    }

    fun removeStatusListener(listener: (Boolean) -> Unit) {
        statusListeners.remove(listener)
    }

    fun isShizukuAlive(): Boolean {
        return try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
    }

    fun hasPermission(): Boolean {
        if (!isShizukuAlive()) return false
        return try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    fun isConnected(): Boolean {
        val svc = shellService ?: return false
        return try {
            svc.asBinder().pingBinder()
        } catch (_: Throwable) {
            shellService = null
            false
        }
    }

    fun requestPermissionOrBind() {
        init()
        if (!isShizukuAlive()) {
            notifyListeners()
            return
        }
        try {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                bindServiceIfReady()
            } else {
                Shizuku.requestPermission(REQUEST_CODE)
            }
        } catch (_: Throwable) {
            notifyListeners()
        }
    }

    fun bindServiceIfReady() {
        val now = System.currentTimeMillis()
        if (isConnected()) return
        if (isBinding && (now - lastBindAttemptMs) < 5000L) return
        if (!hasPermission()) return
        isBinding = true
        lastBindAttemptMs = now
        try {
            Shizuku.bindUserService(userServiceArgs, connection)
        } catch (_: Throwable) {
            isBinding = false
            notifyListeners()
        }
    }

    fun exec(command: String): String? {
        if (!isConnected()) {
            bindServiceIfReady()
            return null
        }
        return try {
            shellService?.exec(command)
        } catch (_: Throwable) {
            shellService = null
            notifyListeners()
            null
        }
    }

    private fun notifyListeners() {
        val connected = isConnected()
        for (l in statusListeners) {
            try {
                l(connected)
            } catch (_: Throwable) {
            }
        }
    }
}
