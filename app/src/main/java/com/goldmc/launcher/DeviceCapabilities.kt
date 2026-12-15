package com.goldmc.launcher

import android.app.ActivityManager
import android.content.Context
import android.os.Build

/** Hardware facts used to select a safe runtime/rendering configuration. */
data class DeviceCapabilities(
    val androidVersion: String,
    val sdkInt: Int,
    val supportedAbis: List<String>,
    val primaryAbi: String,
    val totalMemoryMb: Long?,
    val lowRamDevice: Boolean,
    val supported64Bit: Boolean,
) {
    companion object {
        fun detect(context: Context): DeviceCapabilities {
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memory = ActivityManager.MemoryInfo().also(activityManager::getMemoryInfo)
            val abis = Build.SUPPORTED_ABIS.toList()
            return DeviceCapabilities(
                androidVersion = Build.VERSION.RELEASE ?: "Unknown",
                sdkInt = Build.VERSION.SDK_INT,
                supportedAbis = abis,
                primaryAbi = abis.firstOrNull() ?: "unknown",
                totalMemoryMb = if (memory.totalMem > 0) memory.totalMem / (1024 * 1024) else null,
                lowRamDevice = activityManager.isLowRamDevice,
                supported64Bit = abis.any { it.contains("64") },
            )
        }
    }

    fun recommendedMemoryMb(): Int {
        val total = totalMemoryMb ?: 2048L
        val reserve = if (lowRamDevice) 1024L else 1536L
        return (total - reserve).coerceIn(512L, 4096L).toInt()
    }

    fun compatibilitySummary(): String = when {
        sdkInt < 26 -> "Android version is below GoldMC's Android 8.0 minimum."
        supportedAbis.isEmpty() -> "Could not identify this device's CPU architecture."
        else -> "Device detected. A compatible game runtime and graphics backend are still required."
    }
}
