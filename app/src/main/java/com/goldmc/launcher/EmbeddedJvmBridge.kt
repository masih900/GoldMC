package com.goldmc.launcher

import java.io.File

/**
 * Runs the Java main class in-process so SAF proxy descriptors remain visible to the JVM.
 * GLFW owns EGL/context lifecycle; the Android Surface is handed to its native platform backend.
 */
interface EmbeddedJvmBridge {
    fun isLoaded(): Boolean
    fun start(
        javaHome: File,
        jvmLibrary: File,
        mainClass: String,
        jvmArguments: Array<String>,
        gameArguments: Array<String>,
        classpath: String,
        workingDirectory: File,
        windowSurface: android.view.Surface
    ): Result<Int>
    fun requestStop()
}

class NativeEmbeddedJvmBridge : EmbeddedJvmBridge {
    private fun nativeLibraryDirectory(): String =
        GoldMcApplicationContext.applicationContext.applicationInfo.nativeLibraryDir
    private val loaded = runCatching { System.loadLibrary("goldmc_jvm"); true }.getOrDefault(false)

    override fun isLoaded(): Boolean = loaded

    override fun start(
        javaHome: File,
        jvmLibrary: File,
        mainClass: String,
        jvmArguments: Array<String>,
        gameArguments: Array<String>,
        classpath: String,
        workingDirectory: File,
        windowSurface: android.view.Surface
    ): Result<Int> {
        if (!loaded) return Result.failure(IllegalStateException(
            "GoldMC's native embedded-JVM library is not packaged for this ABI."
        ))
        require(javaHome.isDirectory) { "Java home is not a directory." }
        require(jvmLibrary.isFile && jvmLibrary.name == "libjvm.so") { "Android libjvm.so is missing." }
        require(mainClass.isNotBlank() && !mainClass.contains('/')) { "Invalid Minecraft main class." }
        require(workingDirectory.isDirectory) { "Game working directory is unavailable." }
        return runCatching {
            nativeStart(javaHome.absolutePath, jvmLibrary.absolutePath, mainClass,
                jvmArguments, gameArguments, classpath, workingDirectory.absolutePath,
                File(nativeLibraryDirectory()).absolutePath, windowSurface)
        }
    }

    override fun requestStop() {
        if (loaded) runCatching { nativeStop() }
    }

    private external fun nativeStart(
        javaHome: String, jvmLibrary: String, mainClass: String,
        jvmArguments: Array<String>, gameArguments: Array<String>,
        classpath: String, workingDirectory: String, nativeLibraryDirectory: String,
        windowSurface: android.view.Surface
    ): Int
    private external fun nativeStop()
}


/** Android input and Surface lifecycle bridge to the native GLFW Android platform. */
object NativeGraphicsInputBridge {
    private val loaded = runCatching { System.loadLibrary("goldmc_jvm"); true }.getOrDefault(false)
    fun isNativeBackendLoaded(): Boolean = loaded

    fun setSurface(surface: android.view.Surface?) {
        if (loaded) runCatching { nativeSetSurface(surface) }
    }
    fun pushRawKey(androidKeyCode: Int, pressed: Boolean, metaState: Int, codepoint: Int) {
        if (loaded) runCatching { nativePushRawKey(androidKeyCode, if (pressed) 1 else 0, metaState, codepoint) }
    }
    fun pushButton(action: String, pressed: Boolean) {
        if (loaded) runCatching { nativePushButton(action, pressed) }
    }
    fun pushPointer(dx: Float, dy: Float) {
        if (loaded && dx.isFinite() && dy.isFinite()) runCatching { nativePushPointer(dx, dy) }
    }
    fun pushScroll(amount: Float) {
        if (loaded && amount.isFinite()) runCatching { nativePushScroll(amount) }
    }
    fun notifyGamepadConnected() {
        if (loaded) runCatching { nativeNotifyGamepadConnected() }
    }
    fun pushGamepadButton(button: Int, pressed: Boolean) {
        if (loaded && button in 0..14) runCatching { nativePushGamepadButton(button, pressed) }
    }
    fun resetGamepad() {
        if (loaded) runCatching { nativeResetGamepad() }
    }
    fun pushGamepadAxes(leftX: Float, leftY: Float, rightX: Float, rightY: Float, leftTrigger: Float, rightTrigger: Float) {
        if (loaded) runCatching { nativePushGamepadAxes(leftX, leftY, rightX, rightY, leftTrigger.coerceIn(0f, 1f), rightTrigger.coerceIn(0f, 1f)) }
    }
    fun pushResize(width: Int, height: Int) {
        if (loaded && width > 0 && height > 0) runCatching { nativePushResize(width, height) }
    }

    private external fun nativeSetSurface(surface: android.view.Surface?)
    private external fun nativePushButton(action: String, pressed: Boolean)
    private external fun nativePushRawKey(androidKeyCode: Int, action: Int, metaState: Int, codepoint: Int)
    private external fun nativePushPointer(dx: Float, dy: Float)
    private external fun nativePushScroll(amount: Float)
    private external fun nativePushResize(width: Int, height: Int)
    private external fun nativeNotifyGamepadConnected()
    private external fun nativePushGamepadButton(button: Int, pressed: Boolean)
    private external fun nativePushGamepadAxes(leftX: Float, leftY: Float, rightX: Float, rightY: Float, leftTrigger: Float, rightTrigger: Float)
    private external fun nativeResetGamepad()
}


object GoldMcApplicationContext {
    @Volatile lateinit var applicationContext: android.content.Context
        private set
    fun initialize(context: android.content.Context) { applicationContext = context.applicationContext }
}
