package com.goldmc.launcher

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** In-process JVM coordinator; SAF descriptors stay open for the entire VM lifetime. */
class AndroidMinecraftExecutionEngine(
    context: Context,
    private val runtimeProvider: InstalledAndroidJvmProvider = InstalledAndroidJvmProvider(context),
    private val safBridge: SafClasspathBridge = SafClasspathBridge(context),
    private val jvm: EmbeddedJvmBridge = NativeEmbeddedJvmBridge(),
) {
    private val appContext = context.applicationContext.also(GoldMcApplicationContext::initialize)
    private val running = AtomicBoolean(false)
    private var openedClasspath: List<SafClasspathBridge.OpenDocument> = emptyList()
    @Volatile private var lastFailure: String? = null

    data class ResultInfo(val exitCode: Int, val mainClass: String, val classpathEntries: Int, val runtimeAbi: String?)
    fun isRunning(): Boolean = running.get()
    fun lastError(): String? = lastFailure

    fun isReady(requiredJavaMajor: Int = 8): Boolean =
        jvm.isLoaded() && runtimeProvider.jvmLibraryFile(requiredJavaMajor)?.isFile == true

    suspend fun launch(plan: MinecraftLaunchPlanBuilder.LaunchPlan, appGameDirectory: File): Result<ResultInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                check(running.compareAndSet(false, true)) { "A Minecraft session is already running." }
                try {
                    lastFailure = null
                    check(jvm.isLoaded()) { "GoldMC native JVM bridge is not loaded for this ABI." }
                    val mainClass = plan.mainClass ?: error("Minecraft main class is missing.")
                    val blocking = plan.diagnostics.filter { it.blocking }
                    check(blocking.isEmpty()) { blocking.joinToString("; ") { it.message } }
                    val runtimeRoot = runtimeProvider.runtimeDirectory(plan.requiredJavaMajor)
                        ?: error("No Android/Bionic Java ${plan.requiredJavaMajor}+ runtime matching this device is installed.")
                    val jvmLibrary = runtimeProvider.jvmLibraryFile(plan.requiredJavaMajor)
                        ?: error("Java ${plan.requiredJavaMajor}+ runtime libjvm.so is missing.")
                    check(appGameDirectory.mkdirs() || appGameDirectory.isDirectory) { "Could not create private working directory." }
                    openedClasspath = safBridge.openClasspath(plan.classpathDocuments)
                    val classpath = openedClasspath.joinToString(File.pathSeparator) { it.processLocalPath }
                    check(classpath.isNotBlank()) { "No local Minecraft classpath JARs were found." }
                    val javaHome = findJavaHome(runtimeRoot, jvmLibrary)
                    val effectiveJvmArgs = plan.jvmArguments.toMutableList().apply {
                        removeAll { it.startsWith("-Djava.class.path=") || it.startsWith("-Djava.library.path=") }
                        add("-Djava.library.path=${runtimeRoot.absolutePath}/lib:${runtimeRoot.absolutePath}/lib/server")
                        add("-Duser.home=${appContext.filesDir.absolutePath}")
                    }
                    // GLFW creates and owns the EGL context when Minecraft requests its window.
                    // The Android Surface is published to GLFW before the embedded main class starts.
                    val windowSurface = GoldMcSurfaceRegistry.awaitSurface(15_000L)
                    val exitCode = jvm.start(javaHome, jvmLibrary, mainClass, effectiveJvmArgs.toTypedArray(),
                        plan.gameArguments.toTypedArray(), classpath, appGameDirectory, windowSurface).getOrThrow()
                    check(exitCode == 0) { "Minecraft main class exited with code $exitCode." }
                    ResultInfo(exitCode, mainClass, openedClasspath.size, runtimeProvider.runtimeAbi(plan.requiredJavaMajor))
                } catch (error: Throwable) {
                    lastFailure = error.message ?: error::class.java.simpleName
                    throw error
                } finally {
                    openedClasspath.asReversed().forEach { runCatching { it.close() } }
                    openedClasspath = emptyList()
                    running.set(false)
                }
            }
        }

    fun stop() = jvm.requestStop()

    private fun findJavaHome(root: File, library: File): File {
        var current: File? = library.parentFile
        while (current != null && current != root.parentFile) {
            if (File(current, "release").isFile) return current
            current = current.parentFile
        }
        return root
    }
}