package com.ecogreen.paw.core

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import java.io.File

data class CoreInfo(val index: Int, val maxKhz: Long, val curKhz: Long, val tier: String)
data class HardwareReport(
    val device: String, val model: String, val manufacturer: String, val soc: String,
    val android: String, val sdk: Int, val kernel: String, val abis: String,
    val cores: List<CoreInfo>, val totalRam: Long, val availRam: Long, val lowMemory: Boolean,
    val storageFree: Long, val storageTotal: Long, val batteryPct: Int, val batteryTempC: Float,
    val charging: Boolean, val thermal: String, val thermalHeadroom: Float,
    val cpuFeatures: String, val processPssKb: Long, val uptimeH: Double
) {
    fun summary(): String = buildString {
        appendLine("$manufacturer $model ($device) · $soc")
        appendLine("Android $android (API $sdk) · kernel $kernel · ABI $abis")
        appendLine("CPU: ${cores.size} cores — " + cores.groupBy { it.tier }
            .entries.joinToString { "${it.value.size}× ${it.key} @ up to ${"%.2f".format(it.value.maxOf { c -> c.maxKhz } / 1e6)} GHz" })
        appendLine("Features: $cpuFeatures")
        appendLine("RAM: ${fmtBytes(availRam)} free of ${fmtBytes(totalRam)}${if (lowMemory) " (LOW MEMORY)" else ""}")
        appendLine("Storage: ${fmtBytes(storageFree)} free of ${fmtBytes(storageTotal)}")
        appendLine("Battery: $batteryPct%${if (charging) " (charging)" else ""}, ${"%.1f".format(batteryTempC)}°C")
        append("Thermal: $thermal" + if (thermalHeadroom >= 0) ", headroom ${"%.2f".format(thermalHeadroom)}" else "")
    }
}

object Hardware {
    fun probe(context: Context): HardwareReport {
        val am = context.getSystemService(ActivityManager::class.java)
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val stat = StatFs(Environment.getDataDirectory().path)
        val batt = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batt?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batt?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val temp = (batt?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val status = batt?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val pm = context.getSystemService(PowerManager::class.java)
        val thermalStatus = if (Build.VERSION.SDK_INT >= 29) pm.currentThermalStatus else -1
        val headroom = if (Build.VERSION.SDK_INT >= 30) runCatching { pm.getThermalHeadroom(10) }.getOrDefault(-1f) else -1f
        val pss = runCatching { am.getProcessMemoryInfo(intArrayOf(android.os.Process.myPid()))[0].totalPss.toLong() }.getOrDefault(0)

        val cores = mutableListOf<CoreInfo>()
        val cpuDir = File("/sys/devices/system/cpu")
        val indices = (cpuDir.listFiles { f -> f.name.matches(Regex("cpu\\d+")) } ?: emptyArray())
            .mapNotNull { it.name.removePrefix("cpu").toIntOrNull() }.sorted()
            .ifEmpty { (0 until Runtime.getRuntime().availableProcessors()).toList() }
        val raw = indices.map { i ->
            fun read(p: String) = runCatching { File(cpuDir, "cpu$i/cpufreq/$p").readText().trim().toLong() }.getOrDefault(0L)
            Triple(i, read("cpuinfo_max_freq"), read("scaling_cur_freq"))
        }
        val maxKhz = raw.maxOfOrNull { it.second } ?: 0
        for ((i, mx, cur) in raw) {
            // Tier by measured max frequency relative to the fastest core — never by index.
            val tier = when {
                maxKhz == 0L -> "unknown"
                mx >= maxKhz * 0.97 -> "prime (X-class)"
                mx >= maxKhz * 0.72 -> "performance (A7-class)"
                else -> "efficiency (A5-class)"
            }
            cores += CoreInfo(i, mx, cur, tier)
        }
        val cpuInfo = runCatching { File("/proc/cpuinfo").readText() }.getOrDefault("")
        val hardware = Regex("(?m)^Hardware\\s*:\\s*(.+)$").find(cpuInfo)?.groupValues?.get(1)?.trim()
        val soc = listOfNotNull(
            if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER + " " + Build.SOC_MODEL else null,
            hardware
        ).firstOrNull { it.isNotBlank() && !it.contains("unknown", true) } ?: Build.HARDWARE

        return HardwareReport(
            device = Build.DEVICE, model = Build.MODEL, manufacturer = Build.MANUFACTURER,
            soc = soc, android = Build.VERSION.RELEASE, sdk = Build.VERSION.SDK_INT,
            kernel = System.getProperty("os.version") ?: "unknown",
            abis = Build.SUPPORTED_ABIS.joinToString(", "),
            cores = cores, totalRam = mem.totalMem, availRam = mem.availMem, lowMemory = mem.lowMemory,
            storageFree = stat.availableBytes, storageTotal = stat.totalBytes,
            batteryPct = if (level >= 0) level * 100 / scale else -1,
            batteryTempC = temp,
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
            thermal = thermalName(thermalStatus), thermalHeadroom = headroom,
            cpuFeatures = NativeBridge.cpuFeatures(),
            processPssKb = pss, uptimeH = SystemClock.elapsedRealtime() / 3_600_000.0
        )
    }

    fun thermalName(s: Int) = when (s) {
        PowerManager.THERMAL_STATUS_NONE -> "NORMAL"
        PowerManager.THERMAL_STATUS_LIGHT -> "WARM (light)"
        PowerManager.THERMAL_STATUS_MODERATE -> "WARM (moderate)"
        PowerManager.THERMAL_STATUS_SEVERE -> "HOT (severe)"
        PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
        else -> "unknown"
    }

    /** Adaptive guardrails: measured thermal/battery state → effective threads/ctx.
     *  Returns (threads, ctx, note). Never overrides Samsung thermal protection. */
    fun adapt(cfg: GenConfig, hw: HardwareReport): Triple<Int, Int, String> {
        var threads = cfg.threads; var ctx = cfg.ctx; val notes = mutableListOf<String>()
        when {
            hw.thermal.startsWith("CRITICAL") || hw.thermal.startsWith("EMERGENCY") -> {
                threads = 1; ctx = minOf(ctx, 1024); notes += "thermal critical: inference throttled to 1 thread / 1K ctx"
            }
            hw.thermal.startsWith("HOT") -> {
                threads = minOf(threads, 2); ctx = minOf(ctx, 2048); notes += "hot: threads capped at 2, ctx 2K"
            }
            hw.thermal.startsWith("WARM") -> {
                threads = minOf(threads, 4); notes += "warm: threads capped at 4"
            }
        }
        if (!hw.charging && hw.batteryPct in 0..cfg.batteryFloorPct) {
            threads = minOf(threads, 2); notes += "battery ≤${cfg.batteryFloorPct}%: threads capped at 2"
        }
        if (hw.lowMemory) { ctx = minOf(ctx, 2048); notes += "low memory: ctx capped at 2K" }
        val perfCores = hw.cores.count { !it.tier.startsWith("efficiency") }
        if (perfCores in 1..9 && threads > perfCores + 2) {
            threads = perfCores + 2; notes += "threads capped near performance-core count ($perfCores)"
        }
        return Triple(threads.coerceIn(1, 10), ctx.coerceIn(512, 16384), notes.joinToString("; "))
    }

    fun recommend(cfg: GenConfig, hw: HardwareReport): String {
        val perf = hw.cores.count { it.tier.contains("performance") || it.tier.contains("prime") }
        return buildString {
            append("Measured: ${hw.cores.size} cores ($perf performance-class), ${fmtBytes(hw.availRam)} RAM free, thermal ${hw.thermal}. ")
            append(when {
                hw.availRam > 3_500_000_000 -> "A 3B Q4_K_M at 4K context is workable; 1.5B will feel fastest sustained."
                hw.availRam > 2_200_000_000 -> "1.5B Q4_K_M at 4K context is the sweet spot right now."
                hw.availRam > 1_200_000_000 -> "0.5–1B Q4_K_M recommended with current free RAM."
                else -> "Close other apps; start with SmolLM2 360M Q4_K_M."
            })
            append(" Start at ${minOf(4, maxOf(2, perf))} threads and let the optimizer benchmark 2/3/4/6 on your silicon.")
        }
    }
}
