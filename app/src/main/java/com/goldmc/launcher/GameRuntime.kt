package com.goldmc.launcher

import android.content.Context

/** Contract for game execution; installation and process launching are separate milestones. */
interface GameRuntime {
    fun inspect(): RuntimeStatus
    suspend fun prepare(versionId: String): RuntimeResult
    suspend fun launch(versionId: String, memoryMb: Int): RuntimeResult
}

data class RuntimeStatus(
    val installed: Boolean,
    val engineName: String,
    val detail: String,
)

sealed interface RuntimeResult {
    data class Failure(val reason: String) : RuntimeResult
}

class GoldMcRuntime(context: Context) : GameRuntime {
    private val runtimeManager = AndroidJavaRuntimeManager(context)

    override fun inspect(): RuntimeStatus {
        val installed = runtimeManager.installedRuntimes()
        val matching = installed.firstOrNull { it.abi in android.os.Build.SUPPORTED_ABIS }
        return RuntimeStatus(
            installed = matching != null,
            engineName = "GoldMC Android Java Runtime",
            detail = when {
                matching != null -> "Runtime ${matching.version} (${matching.abi}) is installed. Game bootstrap and graphics bridge are still required."
                installed.isNotEmpty() -> "A runtime is installed, but none matches this device's ABI."
                else -> "No Android-compatible Java runtime is installed. Runtime catalog and game execution integration are still pending."
            }
        )
    }

    override suspend fun prepare(versionId: String): RuntimeResult =
        RuntimeResult.Failure("Minecraft version installation is not implemented yet.")

    override suspend fun launch(versionId: String, memoryMb: Int): RuntimeResult =
        RuntimeResult.Failure("Minecraft process launching and graphics integration are not implemented yet.")
}
