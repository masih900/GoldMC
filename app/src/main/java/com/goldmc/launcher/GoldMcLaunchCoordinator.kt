package com.goldmc.launcher

import android.content.Context
import java.io.File

/** Joins version inspection, Microsoft identity, Android runtime checks and the embedded JVM engine. */
class GoldMcLaunchCoordinator(context: Context) {
    data class PreparedSession(
        val plan: MinecraftLaunchPlanBuilder.LaunchPlan,
        val workingDirectory: File,
        val blockingReasons: List<String>,
        val warnings: List<String>,
    ) {
        val canLaunch: Boolean get() = blockingReasons.isEmpty()
    }

    private val appContext = context.applicationContext
    private val directories = GameDirectoryManager(appContext)
    private val inspector = MinecraftVersionInspector(appContext.contentResolver, directories)
    private val planBuilder = MinecraftLaunchPlanBuilder(appContext.contentResolver, directories, inspector)
    private val runtime = InstalledAndroidJvmProvider(appContext)
    private val performance = PerformanceManager(appContext)
    private val engine = AndroidMinecraftExecutionEngine(appContext)

    fun prepare(
        version: GameDirectoryManager.ImportedVersion,
        memoryMb: Int,
        session: MinecraftSession?,
    ): PreparedSession {
        val working = if (version.gameRootUri.scheme == "file") {
            File(version.gameRootUri.path ?: error("Installed game directory has no filesystem path.")).canonicalFile
        } else {
            File(appContext.filesDir, "goldmc-sessions/${safeName(version.id)}")
        }
        check(working.mkdirs() || working.isDirectory) { "Could not create GoldMC session directory." }
        val memorySnapshot = performance.snapshot(memoryMb)
        val safeHeapMb = minOf(memorySnapshot.selectedHeapMb, memorySnapshot.recommendedHeapMb)
        val plan = planBuilder.build(
            version = version,
            memoryMb = safeHeapMb,
            playerName = session?.playerName ?: "Player",
            accessToken = session?.accessToken,
            playerUuid = session?.playerUuid,
            gameDirectoryPath = working.absolutePath,
            clientId = BuildConfig.MICROSOFT_CLIENT_ID,
        )
        val blockers = plan.diagnostics.filter { it.blocking }.map { "${it.code}: ${it.message}" }.toMutableList()
        if (runtime.jvmLibraryFile(plan.requiredJavaMajor) == null) {
            blockers += "ANDROID_JVM_MISSING: No ABI-matched Android/Bionic Java ${plan.requiredJavaMajor}+ runtime is installed."
        }
        if (!engine.isReady(plan.requiredJavaMajor)) blockers += "NATIVE_JVM_BRIDGE_MISSING: GoldMC's embedded JVM host or compatible runtime is not loaded."
        val warnings = plan.diagnostics.filterNot { it.blocking }.map { it.message }.toMutableList()
        if (safeHeapMb < memoryMb) {
            warnings += "Requested heap ${memoryMb}MB was reduced to ${safeHeapMb}MB using the current Android memory snapshot."
        }
        if (memorySnapshot.lowMemory) warnings += "Android reports low-memory conditions; GoldMC selected a conservative JVM heap."
        if (memorySnapshot.thermalStatus in setOf("Severe", "Critical", "Emergency", "Shutdown imminent")) {
            warnings += "Android reports a ${memorySnapshot.thermalStatus.lowercase()} thermal state; gameplay may throttle or become unstable. Allow the device to cool before launching."
        }
        return PreparedSession(plan, working, blockers.distinct(), warnings)
    }

    suspend fun launch(prepared: PreparedSession): Result<AndroidMinecraftExecutionEngine.ResultInfo> {
        if (!prepared.canLaunch) return Result.failure(IllegalStateException(prepared.blockingReasons.joinToString("\n")))
        return engine.launch(prepared.plan, prepared.workingDirectory)
    }

    fun stop() = engine.stop()
    fun isRunning(): Boolean = engine.isRunning()

    private fun safeName(value: String): String = value.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80).ifBlank { "minecraft" }
}
