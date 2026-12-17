package com.goldmc.launcher

import android.net.Uri

data class LaunchRequest(
    val versionId: String,
    val metadataUri: Uri,
    val clientJarUri: Uri?,
    val gameRootUri: Uri,
    val requestedMemoryMb: Int,
    val width: Int? = null,
    val height: Int? = null,
)

data class LaunchDiagnostic(val code: String, val message: String, val blocking: Boolean)
data class PreparedLaunch(
    val request: LaunchRequest,
    val inspection: MinecraftVersionInspector.Inspection,
    val diagnostics: List<LaunchDiagnostic>,
)

/** Must be backed by an Android/Bionic JVM, not a desktop Linux JRE. */
interface AndroidJvmProvider {
    fun isAvailable(): Boolean
    fun javaExecutableDescription(): String
}
interface GraphicsBackend {
    val id: String
    /** True when the platform backend is packaged/loadable, not proof of game compatibility. */
    fun isAvailable(): Boolean
}
interface MinecraftProcessEngine {
    suspend fun prepare(request: LaunchRequest): Result<PreparedLaunch>
    suspend fun start(plan: PreparedLaunch): Result<Unit>
    suspend fun stop()
}
class LaunchReadiness(private val jvm: AndroidJvmProvider, private val graphics: GraphicsBackend) {
    fun diagnostics(plan: PreparedLaunch): List<LaunchDiagnostic> = buildList {
        plan.inspection.issues.forEach { add(LaunchDiagnostic("GAME_FILES", it, true)) }
        if (!jvm.isAvailable()) add(LaunchDiagnostic("ANDROID_JVM_MISSING",
            "No Android/Bionic Java VM provider is connected. A desktop Linux JRE cannot be used.", true))
        if (!graphics.isAvailable()) add(LaunchDiagnostic("GRAPHICS_BACKEND_MISSING",
            "No Android graphics translation backend is connected yet.", true))
    }
}