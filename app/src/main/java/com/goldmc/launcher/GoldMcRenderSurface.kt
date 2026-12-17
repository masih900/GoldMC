package com.goldmc.launcher

import android.content.Context
import android.graphics.PixelFormat
import android.util.AttributeSet
import android.view.SurfaceHolder
import android.view.Surface
import kotlin.concurrent.withLock
import android.view.SurfaceView

/** Android window surface registry. GLFW owns EGL and receives the native window from this Surface. */
class GoldMcRenderSurface @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    SurfaceView(context, attrs), SurfaceHolder.Callback {
    init {
        holder.setFormat(PixelFormat.RGBA_8888)
        holder.addCallback(this)
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        GoldMcSurfaceRegistry.publish(holder.surface)
        NativeGraphicsInputBridge.setSurface(holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        NativeGraphicsInputBridge.pushResize(width, height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        NativeGraphicsInputBridge.setSurface(null)
        GoldMcSurfaceRegistry.clear(holder.surface)
    }

    override fun onDetachedFromWindow() {
        NativeGraphicsInputBridge.setSurface(null)
        GoldMcSurfaceRegistry.clear(holder.surface)
        super.onDetachedFromWindow()
    }
}

/** Passes the Android Surface to the embedded JVM launcher without creating a competing EGL context. */
object GoldMcSurfaceRegistry {
    private val lock = java.util.concurrent.locks.ReentrantLock()
    private val changed = lock.newCondition()
    @Volatile private var current: Surface? = null

    fun publish(surface: Surface) = lock.withLock {
        if (surface.isValid) current = surface
        changed.signalAll()
    }

    fun clear(surface: Surface) = lock.withLock {
        if (current === surface) current = null
        changed.signalAll()
    }

    fun awaitSurface(timeoutMs: Long): Surface = lock.withLock {
        var remaining = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (current?.isValid != true) {
            check(remaining > 0L) { "Game display surface was not created within ${timeoutMs}ms." }
            remaining = changed.awaitNanos(remaining)
        }
        current!!.also { check(it.isValid) { "Game display surface was destroyed before launch." } }
    }
}
