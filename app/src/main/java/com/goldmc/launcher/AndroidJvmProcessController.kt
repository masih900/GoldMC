package com.goldmc.launcher

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicReference

/**
 * Owns one child JVM process and drains both output streams so Minecraft cannot deadlock
 * on a full pipe. The executable must belong to an installed Android/Bionic runtime.
 */
class AndroidJvmProcessController(private val runtimeRoot: File) {
    data class RunningProcess internal constructor(
        val process: Process,
        val startedAtMs: Long,
    )

    private val current = AtomicReference<RunningProcess?>(null)

    @Synchronized
    fun start(
        javaExecutable: File,
        arguments: List<String>,
        workingDirectory: File,
        environment: Map<String, String> = emptyMap(),
        onOutput: (String, Boolean) -> Unit = { _, _ -> },
        onExit: (Int) -> Unit = {},
    ): Result<RunningProcess> = runCatching {
        check(current.get() == null) { "A Minecraft JVM process is already running." }
        val executable = javaExecutable.canonicalFile
        val root = runtimeRoot.canonicalFile
        require(executable.path.startsWith(root.path + File.separator) && executable.isFile && executable.canExecute()) {
            "Java executable must be inside the installed GoldMC runtime."
        }
        require(workingDirectory.isDirectory) { "JVM working directory does not exist." }
        require(arguments.none { it.indexOf('\u0000') >= 0 }) { "JVM arguments contain an invalid null byte." }

        val builder = ProcessBuilder(listOf(executable.absolutePath) + arguments)
            .directory(workingDirectory)
            .redirectErrorStream(false)
        builder.environment().putAll(environment)
        val process = builder.start()
        val running = RunningProcess(process, System.currentTimeMillis())
        check(current.compareAndSet(null, running)) {
            process.destroyForcibly()
            "A Minecraft JVM process was started concurrently."
        }

        drain(process.inputStream, false, onOutput)
        drain(process.errorStream, true, onOutput)
        Thread({
            val exitCode = runCatching { process.waitFor() }.getOrDefault(-1)
            current.compareAndSet(running, null)
            onExit(exitCode)
        }, "GoldMC-JVM-Watcher").apply { isDaemon = true; start() }
        running
    }

    @Synchronized
    fun stop(gracePeriodMs: Long = 2500): Boolean {
        val running = current.getAndSet(null) ?: return false
        val process = running.process
        if (!process.isAlive) return true
        process.destroy()
        if (!process.waitFor(gracePeriodMs.coerceIn(0, 15000), java.util.concurrent.TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            process.waitFor()
        }
        return true
    }

    fun isRunning(): Boolean = current.get()?.process?.isAlive == true

    private fun drain(
        stream: java.io.InputStream,
        isError: Boolean,
        onOutput: (String, Boolean) -> Unit,
    ) {
        Thread({
            runCatching {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).useLines { lines ->
                    lines.forEach { line -> onOutput(line, isError) }
                }
            }
        }, if (isError) "GoldMC-JVM-Stderr" else "GoldMC-JVM-Stdout")
            .apply { isDaemon = true; start() }
    }
}

/** Discovers the installed libjvm.so for the embedded Android JVM host. */
class InstalledAndroidJvmProvider(context: android.content.Context) : AndroidJvmProvider {
    private val manager = AndroidJavaRuntimeManager(context)

    fun selectedRuntime(requiredJavaMajor: Int = 8): AndroidJavaRuntimeManager.InstalledRuntime? {
        val processAbi = android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: return null
        return manager.installedRuntimes()
            .filter { it.abi == processAbi && it.majorVersion >= requiredJavaMajor }
            .minByOrNull { it.majorVersion }
    }

    fun runtimeDirectory(requiredJavaMajor: Int = 8): File? =
        selectedRuntime(requiredJavaMajor)?.directory?.takeIf { it.isDirectory }

    fun jvmLibraryFile(requiredJavaMajor: Int = 8): File? {
        val root = runtimeDirectory(requiredJavaMajor)?.canonicalFile ?: return null
        return root.walkTopDown().maxDepth(7).firstOrNull { file ->
            if (!file.isFile || file.name != "libjvm.so") return@firstOrNull false
            runCatching { file.canonicalFile.path.startsWith(root.path + File.separator) }.getOrDefault(false)
        }
    }

    fun runtimeVersion(requiredJavaMajor: Int = 8): String? = selectedRuntime(requiredJavaMajor)?.version
    fun runtimeAbi(requiredJavaMajor: Int = 8): String? = selectedRuntime(requiredJavaMajor)?.abi

    override fun isAvailable(): Boolean = jvmLibraryFile()?.isFile == true

    override fun javaExecutableDescription(): String = jvmLibraryFile()?.absolutePath
        ?: "No ABI-matched Android/Bionic Java $8+ runtime is installed."
}
