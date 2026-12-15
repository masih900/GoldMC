package com.goldmc.launcher

/**
 * Contract for the future native/Java game execution layer.
 * This first source milestone deliberately does not pretend that Minecraft can launch yet.
 */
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
    data object NotImplemented : RuntimeResult
    data class Failure(val reason: String) : RuntimeResult
}

class GoldMcRuntime : GameRuntime {
    override fun inspect() = RuntimeStatus(
        installed = false,
        engineName = "GoldMC Java Engine",
        detail = "Runtime, game bootstrap and graphics bridge are not integrated in this milestone.",
    )

    override suspend fun prepare(versionId: String): RuntimeResult = RuntimeResult.NotImplemented
    override suspend fun launch(versionId: String, memoryMb: Int): RuntimeResult = RuntimeResult.NotImplemented
}
