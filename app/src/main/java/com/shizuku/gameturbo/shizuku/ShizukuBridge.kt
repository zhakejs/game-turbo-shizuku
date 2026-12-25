package com.shizuku.gameturbo.shizuku

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.shizuku.gameturbo.BuildConfig
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import java.lang.reflect.Method
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object ShizukuBridge {

    private const val REQUEST_CODE = 1042

    @Volatile
    private var shellService: IShellService? = null

    @Volatile
    private var isBinding = false

    @Volatile
    private var lastBindAttemptMs = 0L

    private val statusListeners = CopyOnWriteArrayList<(Boolean) -> Unit>()
    private val readerExecutor = Executors.newCachedThreadPool { r ->
        Thread(r, "GameTurbo-ShizukuIO").apply { isDaemon = true }
    }

    private val newProcessMethod: Method? by lazy {
        try {
            Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply { isAccessible = true }
        } catch (_: Throwable) {
            null
        }
    }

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
        }
        notifyListeners()
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        bindServiceIfReady()
        notifyListeners()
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

    // Connected if UserService is bound OR direct Shizuku.newProcess is ready with granted permission
    fun isConnected(): Boolean {
        val svc = shellService
        if (svc != null) {
            try {
                if (svc.asBinder().pingBinder()) return true
            } catch (_: Throwable) {
                shellService = null
            }
        }
        return hasPermission() && newProcessMethod != null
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
                notifyListeners()
            } else {
                Shizuku.requestPermission(REQUEST_CODE)
            }
        } catch (_: Throwable) {
            notifyListeners()
        }
    }

    fun bindServiceIfReady() {
        val now = System.currentTimeMillis()
        if (shellService != null) return
        if (isBinding && (now - lastBindAttemptMs) < 5000L) return
        if (!hasPermission()) return
        isBinding = true
        lastBindAttemptMs = now
        try {
            Shizuku.bindUserService(userServiceArgs, connection)
        } catch (_: Throwable) {
            isBinding = false
        }
    }

    fun exec(command: String): String? {
        if (command.isBlank()) return ""
        // Fast path 1: bound UserService
        val svc = shellService
        if (svc != null) {
            try {
                if (svc.asBinder().pingBinder()) {
                    return svc.exec(command)
                }
            } catch (_: Throwable) {
                shellService = null
            }
        }
        // Fast path 2: Direct Shizuku.newProcess (works on HyperOS 3 even if UserService is blocked!)
        if (!hasPermission()) return null
        val method = newProcessMethod ?: return null
        var proc: Process? = null
        return try {
            proc = method.invoke(null, arrayOf("sh", "-c", "($command) 2>&1"), null, null) as? Process
                ?: return null
            try { proc.outputStream.close() } catch (_: Throwable) {}
            val sb = StringBuilder()
            val pRef = proc
            val readFuture = readerExecutor.submit {
                try {
                    BufferedReader(InputStreamReader(pRef.inputStream)).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            if (sb.length < 32768) {
                                sb.append(line).append('\n')
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            val finished = proc.waitFor(4, TimeUnit.SECONDS)
            if (!finished) proc.destroyForcibly()
            try { readFuture.get(500, TimeUnit.MILLISECONDS) } catch (_: Throwable) { readFuture.cancel(true) }
            sb.toString().trimEnd()
        } catch (_: Throwable) {
            null
        } finally {
            try { proc?.inputStream?.close() } catch (_: Throwable) {}
            try { proc?.errorStream?.close() } catch (_: Throwable) {}
            try { proc?.outputStream?.close() } catch (_: Throwable) {}
            try { proc?.destroyForcibly() } catch (_: Throwable) {}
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
