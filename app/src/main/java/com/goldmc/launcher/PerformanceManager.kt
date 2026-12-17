package com.goldmc.launcher

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.Build
import android.os.PowerManager
import kotlin.math.max
import kotlin.math.min

/** Computes conservative JVM heap targets from current Android memory facts. */
class PerformanceManager(context: Context) {
    data class Snapshot(val totalRamMb: Int, val availableRamMb: Int, val appHeapLimitMb: Int,
                        val recommendedHeapMb: Int, val selectedHeapMb: Int, val lowMemory: Boolean,
                        val thermalStatus: String)
    private val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager

    fun snapshot(requestedMb: Int): Snapshot {
        val info = ActivityManager.MemoryInfo().also(activityManager::getMemoryInfo)
        val total = (info.totalMem / 1_048_576L).coerceAtLeast(512L).toInt()
        val available = (info.availMem / 1_048_576L).coerceAtLeast(256L).toInt()
        val heapLimit = max(256, Runtime.getRuntime().maxMemory().div(1_048_576L).toInt())
        val reserve = if (activityManager.isLowRamDevice) 768 else 1024
        val recommended = min(heapLimit, max(256, min(total - reserve, available - 384)))
        val selected = requestedMb.coerceIn(256, min(heapLimit, max(256, available - 256)))
        return Snapshot(total, available, heapLimit, recommended, selected,
            info.lowMemory || activityManager.isLowRamDevice, thermalStatus())
    }

    fun thermalStatus(): String = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        when (powerManager.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "Normal"
            PowerManager.THERMAL_STATUS_LIGHT -> "Light"
            PowerManager.THERMAL_STATUS_MODERATE -> "Moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "Severe"
            PowerManager.THERMAL_STATUS_CRITICAL -> "Critical"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "Emergency"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "Shutdown imminent"
            else -> "Unknown"
        }
    } else "Not available on this Android version"

    fun processPssMb(): Int = (Debug.getPss() / 1024L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}
