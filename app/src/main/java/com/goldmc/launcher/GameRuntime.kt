package com.goldmc.launcher

import android.content.Context

/** Readiness snapshot for the installed Android/Bionic Java runtime. */
interface GameRuntime {
    fun inspect(): RuntimeStatus
}

data class RuntimeStatus(
    val installed: Boolean,
    val engineName: String,
    val detail: String,
)

class GoldMcRuntime(context: Context) : GameRuntime {
    private val runtimeManager = AndroidJavaRuntimeManager(context)
    private val jvmProvider = InstalledAndroidJvmProvider(context)
    private val nativeBridge = NativeEmbeddedJvmBridge()

    override fun inspect(): RuntimeStatus {
        val installed = runtimeManager.installedRuntimes()
        val processAbi = android.os.Build.SUPPORTED_ABIS.firstOrNull()
        val matching = installed.filter { it.abi == processAbi }.minByOrNull { it.majorVersion }
        val jvmLibrary = jvmProvider.jvmLibraryFile()
        val bridgeLoaded = nativeBridge.isLoaded()
        return RuntimeStatus(
            installed = jvmLibrary != null,
            engineName = "GoldMC Embedded Android Java Runtime",
            detail = when {
                jvmLibrary != null && bridgeLoaded ->
                    "${jvmProvider.runtimeVersion() ?: "Android Java"} (${jvmProvider.runtimeAbi()}) and native host library are present. JNI_CreateJavaVM and the runtime still require device verification."
                jvmLibrary != null ->
                    "${jvmProvider.runtimeVersion() ?: "Android Java"} (${jvmProvider.runtimeAbi()}) is installed, but GoldMC's native JVM bridge is not loaded for this ABI."
                matching != null -> "Runtime ${matching.version} (${matching.abi}) is present, but its libjvm.so could not be located."
                installed.isNotEmpty() -> "A runtime is installed, but none matches this device's ABI."
                else -> "No Android-compatible Java runtime is installed. Install a catalog runtime or import an Android/Bionic JRE matching this device's ABI."
            }
        )
    }
}
