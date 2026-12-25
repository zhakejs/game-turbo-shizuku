package com.shizuku.gameturbo.telemetry

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.view.Display
import com.shizuku.gameturbo.shizuku.ShizukuBridge
import kotlin.math.roundToInt

data class TelemetrySnapshot(
    val cpuTempC: Float = 0f,
    val gpuTempC: Float = 0f,
    val batteryTempC: Float = 0f,
    val skinTempC: Float = 0f,
    val thermalStatus: Int = 0,
    val cpuLoadPercent: Int = 0,
    val cpuFreqMhz: Int = 0,
    val ramUsedMb: Int = 0,
    val ramTotalMb: Int = 0,
    val ramUsedPercent: Int = 0,
    val fps: Int = 0,
    val activeRefreshHz: Int = 60,
    val foregroundPackage: String = "",
    val shizukuActive: Boolean = false
)

class TelemetryReader(context: Context) {

    private val context: Context = context.applicationContext

    private var prevCpuTotal: Long = -1L
    private var prevCpuIdle: Long = -1L
    private var prevSfFlips: Long = -1L
    private var prevSfTimeMs: Long = -1L
    private var timeStatsInitialized: Boolean = false
    private var lastNonZeroFps: Int = 0

    fun resetBaselines() {
        prevCpuTotal = -1L
        prevCpuIdle = -1L
        prevSfFlips = -1L
        prevSfTimeMs = -1L
        timeStatsInitialized = false
        lastNonZeroFps = 0
    }

    private val thermalRegex = Regex("""Temperature[{]mValue=(-?[0-9.]+),\s*mType=\d+,\s*mName=([A-Z0-9_]+),\s*mStatus=(\d+)\}""")
    private val thermalStatusRegex = Regex("""Thermal Status:\s*(\d+)""")
    private val sfHexRegex = Regex("""Parcel\(\s*([0-9a-fA-F]{8})""")
    private val avgFpsRegex = Regex("""averageFPS\s*=\s*([0-9]+(?:\.[0-9]+)?)""")
    private val fgPkgRegex = Regex("""([a-zA-Z0-9_]+(?:\.[a-zA-Z0-9_]+)+)/""")

    fun sample(): TelemetrySnapshot {
        if (!ShizukuBridge.isConnected()) {
            return TelemetrySnapshot(
                batteryTempC = readBatteryTempApi(),
                activeRefreshHz = readLiveDisplayHz(),
                shizukuActive = false
            )
        }

        if (!timeStatsInitialized) {
            ShizukuBridge.exec("dumpsys SurfaceFlinger --timestats -clear -enable 2>/dev/null")
            timeStatsInitialized = true
        }

        val batchCmd = buildString {
            append("echo __STAT__; head -n 1 /proc/stat 2>/dev/null; ")
            append("echo __FREQ__; cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq 2>/dev/null; ")
            append("echo __MEM__; head -n 3 /proc/meminfo 2>/dev/null; ")
            append("echo __TS__; dumpsys SurfaceFlinger --timestats -dump 2>/dev/null | grep 'averageFPS' | head -n 48; ")
            append("dumpsys SurfaceFlinger --timestats -clear -enable 2>/dev/null >/dev/null; ")
            append("echo __LAT__; dumpsys SurfaceFlinger --latency 2>/dev/null | tail -n 32; ")
            append("echo __SF__; service call SurfaceFlinger 1013 2>/dev/null; ")
            append("echo __TH__; dumpsys thermalservice 2>/dev/null | grep -E 'Thermal Status:|Current temperatures from HAL:|Temperature[{]' ; ")
            append("echo __HZ__; settings get system peak_refresh_rate 2>/dev/null; ")
            append("echo __FG__; dumpsys window displays 2>/dev/null | grep -E 'mCurrentFocus|mFocusedApp' | head -n 6")
        }

        val nowMs = System.currentTimeMillis()
        val out = ShizukuBridge.exec(batchCmd) ?: return TelemetrySnapshot(
            batteryTempC = readBatteryTempApi(),
            activeRefreshHz = readLiveDisplayHz(),
            shizukuActive = false
        )

        val sections = splitSections(out)
        val cpuPct = parseCpuPercent(sections["STAT"].orEmpty())
        val cpuMhz = parseCpuMhz(sections["FREQ"].orEmpty())
        val (ramUsed, ramTotal, ramPct) = parseMemInfo(sections["MEM"].orEmpty())

        // 3-tier Android 16 / HyperOS 3 FPS reader:
        // 1. SurfaceFlinger --timestats (Android 14/15/16 official live FPS)
        // 2. SurfaceFlinger --latency (128-frame nanosecond presentation timestamps)
        // 3. Legacy SurfaceFlinger 1013 pageflip counter
        val tsFps = parseTimeStatsFps(sections["TS"].orEmpty())
        val latFps = if (tsFps > 0) 0 else parseLatencyFps(sections["LAT"].orEmpty())
        val sfFps = if (tsFps > 0 || latFps > 0) 0 else parseSurfaceFlingerFps(sections["SF"].orEmpty(), nowMs)
        val rawFps = when {
            tsFps > 0 -> tsFps
            latFps > 0 -> latFps
            else -> sfFps
        }
        val fps = if (rawFps > 0) {
            lastNonZeroFps = rawFps
            rawFps
        } else {
            lastNonZeroFps
        }

        val thermal = parseThermalHal(sections["TH"].orEmpty(), 0f)
        val rawHz = sections["HZ"].orEmpty().trim().toFloatOrNull()?.roundToInt() ?: 0
        val hz = if (rawHz in 30..144) rawHz else readLiveDisplayHz()
        val fgPkg = parseForegroundPkg(sections["FG"].orEmpty())

        return TelemetrySnapshot(
            cpuTempC = thermal.cpu,
            gpuTempC = thermal.gpu,
            batteryTempC = thermal.battery,
            skinTempC = thermal.skin,
            thermalStatus = thermal.status,
            cpuLoadPercent = cpuPct,
            cpuFreqMhz = cpuMhz,
            ramUsedMb = ramUsed,
            ramTotalMb = ramTotal,
            ramUsedPercent = ramPct,
            fps = fps,
            activeRefreshHz = hz,
            foregroundPackage = fgPkg,
            shizukuActive = true
        )
    }

    private fun parseTimeStatsFps(tsRaw: String): Int {
        var best = 0f
        for (m in avgFpsRegex.findAll(tsRaw)) {
            val v = m.groupValues[1].toFloatOrNull() ?: continue
            if (v > best && v <= 144f) best = v
        }
        return best.roundToInt().coerceIn(0, 144)
    }

    private fun parseLatencyFps(latRaw: String): Int {
        val timestamps = ArrayList<Long>(32)
        for (line in latRaw.lines()) {
            val parts = line.trim().split('\t', ' ').filter { it.isNotEmpty() }
            if (parts.size >= 2) {
                val ts = parts[1].toLongOrNull() ?: continue
                if (ts > 1_000_000_000L && ts != Long.MAX_VALUE) {
                    timestamps.add(ts)
                }
            }
        }
        if (timestamps.size < 2) return 0
        val first = timestamps.first()
        val last = timestamps.last()
        val spanNs = last - first
        if (spanNs <= 50_000_000L || spanNs > 5_000_000_000L) return 0
        val fps = ((timestamps.size - 1) * 1_000_000_000.0 / spanNs).roundToInt()
        return fps.coerceIn(1, 144)
    }

    private fun splitSections(raw: String): Map<String, String> {
        val map = mutableMapOf<String, StringBuilder>()
        var currentKey = ""
        for (line in raw.lines()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("__") && trimmed.endsWith("__") && trimmed.length <= 12) {
                currentKey = trimmed.removePrefix("__").removeSuffix("__")
                map[currentKey] = StringBuilder()
            } else if (currentKey.isNotEmpty()) {
                map[currentKey]?.append(line)?.append('\n')
            }
        }
        return map.mapValues { it.value.toString() }
    }

    private fun parseCpuPercent(statLine: String): Int {
        val parts = statLine.trim().split(Regex("\\s+"))
        if (parts.size < 5 || parts[0] != "cpu") return 0
        val nums = parts.drop(1).mapNotNull { it.toLongOrNull() }
        if (nums.size < 4) return 0
        val idle = nums[3] + (nums.getOrNull(4) ?: 0L)
        val total = nums.sum()
        val prevT = prevCpuTotal
        val prevI = prevCpuIdle
        prevCpuTotal = total
        prevCpuIdle = idle
        if (prevT < 0 || total <= prevT) return 0
        val deltaTotal = total - prevT
        val deltaIdle = (idle - prevI).coerceAtLeast(0L)
        val busy = (deltaTotal - deltaIdle).coerceAtLeast(0L)
        return ((busy * 100L) / deltaTotal).toInt().coerceIn(0, 100)
    }

    private fun parseCpuMhz(freqRaw: String): Int {
        val khz = freqRaw.trim().toLongOrNull() ?: return 0
        return (khz / 1000L).toInt()
    }

    private fun parseMemInfo(memRaw: String): Triple<Int, Int, Int> {
        var totalKb = 0L
        var availKb = 0L
        for (line in memRaw.lines()) {
            when {
                line.startsWith("MemTotal:") -> {
                    totalKb = line.replace(Regex("[^0-9]"), "").toLongOrNull() ?: 0L
                }
                line.startsWith("MemAvailable:") -> {
                    availKb = line.replace(Regex("[^0-9]"), "").toLongOrNull() ?: 0L
                }
            }
        }
        if (totalKb <= 0L) return Triple(0, 0, 0)
        val usedKb = (totalKb - availKb).coerceAtLeast(0L)
        val usedMb = (usedKb / 1024L).toInt()
        val totalMb = (totalKb / 1024L).toInt()
        val pct = ((usedKb * 100L) / totalKb).toInt().coerceIn(0, 100)
        return Triple(usedMb, totalMb, pct)
    }

    private fun parseSurfaceFlingerFps(sfRaw: String, nowMs: Long): Int {
        val match = sfHexRegex.find(sfRaw) ?: return 0
        val flips = match.groupValues[1].toLongOrNull(16) ?: return 0
        val prevF = prevSfFlips
        val prevT = prevSfTimeMs
        prevSfFlips = flips
        prevSfTimeMs = nowMs
        if (prevF < 0 || prevT < 0 || nowMs <= prevT) return 0
        val deltaFlips = flips - prevF
        val deltaSec = (nowMs - prevT) / 1000.0
        if (deltaFlips < 0 || deltaSec <= 0.05 || deltaSec > 5.0) return 0
        return (deltaFlips / deltaSec).roundToInt().coerceIn(0, 144)
    }

    private data class ThermalData(
        val cpu: Float,
        val gpu: Float,
        val battery: Float,
        val skin: Float,
        val status: Int
    )

    private fun parseThermalHal(raw: String, batteryFallback: Float): ThermalData {
        var cpu = 0f
        var gpu = 0f
        var batt = batteryFallback
        var skin = 0f
        val status = thermalStatusRegex.find(raw)?.groupValues?.get(1)?.toIntOrNull() ?: 0

        val halIdx = raw.indexOf("Current temperatures from HAL:")
        val targetBlock = if (halIdx >= 0) raw.substring(halIdx) else raw

        for (m in thermalRegex.findAll(targetBlock)) {
            val value = m.groupValues[1].toFloatOrNull() ?: continue
            val name = m.groupValues[2]
            when (name) {
                "CPU" -> cpu = value
                "GPU" -> gpu = value
                "BATTERY" -> batt = value
                "SKIN" -> skin = value
                "SOC" -> if (cpu == 0f) cpu = value
            }
        }
        if (gpu == 0f) gpu = cpu
        if (batt <= 0f) batt = readBatteryTempApi()
        return ThermalData(cpu, gpu, batt, skin, status)
    }

    private fun parseForegroundPkg(raw: String): String {
        for (line in raw.lines()) {
            val pkg = fgPkgRegex.find(line)?.groupValues?.get(1) ?: continue
            if (pkg != context.packageName && pkg != "com.android.systemui") {
                return pkg
            }
        }
        return ""
    }

    private fun readLiveDisplayHz(): Int {
        return try {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val hz = dm?.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate?.roundToInt() ?: 60
            if (hz in 30..144) hz else 60
        } catch (_: Throwable) {
            60
        }
    }

    private fun readBatteryTempApi(): Float {
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
            tempTenths / 10f
        } catch (_: Throwable) {
            0f
        }
    }
}
