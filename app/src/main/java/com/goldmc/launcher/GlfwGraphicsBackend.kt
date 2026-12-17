package com.goldmc.launcher

/** Reports whether GoldMC's GLFW/GL4ES native backend is packaged and loadable for this ABI. */
class GlfwGraphicsBackend : GraphicsBackend {
    override val id: String = "GLFW 3.5 Android + GL4ES"
    override fun isAvailable(): Boolean = NativeGraphicsInputBridge.isNativeBackendLoaded()
}
