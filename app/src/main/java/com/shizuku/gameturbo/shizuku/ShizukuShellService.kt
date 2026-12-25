package com.shizuku.gameturbo.shizuku

import android.content.Context
import android.os.Process
import androidx.annotation.Keep
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

@Keep
class ShizukuShellService() : IShellService.Stub() {

    @Keep
    constructor(context: Context) : this()

    override fun destroy() {
        exitProcess(0)
    }

    override fun getUid(): Int {
        return Process.myUid()
    }

    override fun exec(command: String?): String {
        if (command.isNullOrBlank()) return ""
        var proc: java.lang.Process? = null
        return try {
            proc = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            try { proc.outputStream.close() } catch (_: Throwable) {}
            val sb = StringBuilder()
            val readerThread = Thread {
                try {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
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
            readerThread.start()
            val finished = proc.waitFor(4, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
            }
            readerThread.join(500)
            sb.toString().trimEnd()
        } catch (e: Throwable) {
            "ERR: ${e.message}"
        } finally {
            try { proc?.inputStream?.close() } catch (_: Throwable) {}
            try { proc?.errorStream?.close() } catch (_: Throwable) {}
            try { proc?.outputStream?.close() } catch (_: Throwable) {}
            try { proc?.destroyForcibly() } catch (_: Throwable) {}
        }
    }
}
