package com.goldmc.launcher

import android.os.Bundle
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.view.View
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat

/** Full-screen Android game surface with touch, keyboard, mouse and controller event routing. */
class GameDisplayActivity : ComponentActivity() {
    private var renderSurface: GoldMcRenderSurface? = null
    private lateinit var inputRouter: GameInputRouter
    private var lastMouseX = Float.NaN
    private var lastMouseY = Float.NaN
    private lateinit var audioManager: AudioManager
    private lateinit var sessionStopper: GoldMcLaunchCoordinator
    private var audioFocusRequest: AudioFocusRequest? = null
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        // The native mixer will consume this state once the audio backend is connected.
        GoldMcAudioState.focused = change > 0
        if (change <= 0 && ::inputRouter.isInitialized) inputRouter.releaseAll()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sessionStopper = GoldMcLaunchCoordinator(this)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // GLFW receives a close request on its own event loop before the Android
                // Surface is destroyed; the embedded JVM can then unwind its game loop.
                sessionStopper.stop()
                finish()
            }
        })
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        configureAudioFocus()
        enterImmersiveMode()
        val profile = ControlProfileStore(this).load()
        inputRouter = GameInputRouter(object : GameInputSink {
            override fun setPressed(action: GameAction, pressed: Boolean) {
                NativeGraphicsInputBridge.pushButton(action.name, pressed)
            }
            override fun movePointer(deltaX: Float, deltaY: Float) {
                NativeGraphicsInputBridge.pushPointer(deltaX, deltaY)
            }
            override fun scroll(amount: Float) {
                NativeGraphicsInputBridge.pushScroll(amount)
            }
        }, profile)
        val root = FrameLayout(this)
        renderSurface = GoldMcRenderSurface(this)
        root.addView(renderSurface, FrameLayout.LayoutParams(-1, -1))
        root.addView(GameControlOverlay(this, inputRouter), FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.isFromSource(android.view.InputDevice.SOURCE_GAMEPAD) ||
            event.isFromSource(android.view.InputDevice.SOURCE_JOYSTICK)) {
            NativeGraphicsInputBridge.notifyGamepadConnected()
            gamepadButtonIndex(event.keyCode)?.let { button ->
                NativeGraphicsInputBridge.pushGamepadButton(button, event.action == KeyEvent.ACTION_DOWN)
            }
            return if (::inputRouter.isInitialized && inputRouter.onKeyEvent(event)) true else super.dispatchKeyEvent(event)
        }
        if (event.isFromSource(android.view.InputDevice.SOURCE_KEYBOARD)) {
            NativeGraphicsInputBridge.pushRawKey(
                event.keyCode,
                event.action == KeyEvent.ACTION_DOWN,
                event.metaState,
                if (event.action == KeyEvent.ACTION_DOWN) event.unicodeChar else 0,
            )
            return true
        }
        return if (::inputRouter.isInitialized && inputRouter.onKeyEvent(event)) true else super.dispatchKeyEvent(event)
    }


    private fun gamepadButtonIndex(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_A -> 0
        KeyEvent.KEYCODE_BUTTON_B -> 1
        KeyEvent.KEYCODE_BUTTON_X -> 2
        KeyEvent.KEYCODE_BUTTON_Y -> 3
        KeyEvent.KEYCODE_BUTTON_L1 -> 4
        KeyEvent.KEYCODE_BUTTON_R1 -> 5
        KeyEvent.KEYCODE_BUTTON_SELECT -> 6
        KeyEvent.KEYCODE_BUTTON_START -> 7
        KeyEvent.KEYCODE_BUTTON_MODE -> 8
        KeyEvent.KEYCODE_BUTTON_THUMBL -> 9
        KeyEvent.KEYCODE_BUTTON_THUMBR -> 10
        KeyEvent.KEYCODE_DPAD_UP -> 11
        KeyEvent.KEYCODE_DPAD_RIGHT -> 12
        KeyEvent.KEYCODE_DPAD_DOWN -> 13
        KeyEvent.KEYCODE_DPAD_LEFT -> 14
        else -> null
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (!::inputRouter.isInitialized) return super.dispatchGenericMotionEvent(event)
        if (event.isFromSource(android.view.InputDevice.SOURCE_JOYSTICK) ||
            event.isFromSource(android.view.InputDevice.SOURCE_GAMEPAD)) {
            NativeGraphicsInputBridge.notifyGamepadConnected()
        }
        if (event.isFromSource(android.view.InputDevice.SOURCE_MOUSE)) {
            when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_MOVE -> {
                    val x = event.getAxisValue(MotionEvent.AXIS_X)
                    val y = event.getAxisValue(MotionEvent.AXIS_Y)
                    if (!lastMouseX.isNaN() && !lastMouseY.isNaN()) inputRouter.onPointerDelta(x - lastMouseX, y - lastMouseY)
                    lastMouseX = x; lastMouseY = y
                    return true
                }
                MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
                    val pressed = event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS
                    inputRouter.onMouseButton(event.actionButton, pressed)
                    return true
                }
                MotionEvent.ACTION_SCROLL -> {
                    inputRouter.onScroll(event.getAxisValue(MotionEvent.AXIS_VSCROLL)); return true
                }
            }
        }
        if ((event.isFromSource(android.view.InputDevice.SOURCE_JOYSTICK) ||
             event.isFromSource(android.view.InputDevice.SOURCE_GAMEPAD)) && event.action == MotionEvent.ACTION_MOVE) {
            val horizontal = event.getAxisValue(MotionEvent.AXIS_X)
            val vertical = event.getAxisValue(MotionEvent.AXIS_Y)
            val lookHorizontal = listOf(event.getAxisValue(MotionEvent.AXIS_Z), event.getAxisValue(MotionEvent.AXIS_RX))
                .maxByOrNull { kotlin.math.abs(it) } ?: 0f
            val lookVertical = listOf(event.getAxisValue(MotionEvent.AXIS_RZ), event.getAxisValue(MotionEvent.AXIS_RY))
                .maxByOrNull { kotlin.math.abs(it) } ?: 0f
            val leftTrigger = maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE))
            val rightTrigger = maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS))
            NativeGraphicsInputBridge.pushGamepadAxes(horizontal, vertical, lookHorizontal, lookVertical, leftTrigger, rightTrigger)
            inputRouter.onGamepadAxes(horizontal, vertical, lookHorizontal, lookVertical, leftTrigger, rightTrigger, event.deviceId)
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onResume() {
        super.onResume()
        enterImmersiveMode()
        requestGameAudioFocus()
    }

    override fun onPause() {
        NativeGraphicsInputBridge.resetGamepad()
        if (::inputRouter.isInitialized) inputRouter.releaseAll()
        abandonGameAudioFocus()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus && ::inputRouter.isInitialized) inputRouter.releaseAll()
    }

    override fun onDestroy() {
        if (::sessionStopper.isInitialized) sessionStopper.stop()
        if (::inputRouter.isInitialized) inputRouter.releaseAll()
        abandonGameAudioFocus()
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        renderSurface = null
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun enterImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        }
    }

    private fun configureAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build())
                .setOnAudioFocusChangeListener(audioFocusListener)
                .setWillPauseWhenDucked(false)
                .build()
        }
    }

    @Suppress("DEPRECATION")
    private fun requestGameAudioFocus() {
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioManager.requestAudioFocus(audioFocusRequest!!)
        } else {
            audioManager.requestAudioFocus(audioFocusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
        GoldMcAudioState.focused = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    @Suppress("DEPRECATION")
    private fun abandonGameAudioFocus() {
        if (!::audioManager.isInitialized) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) audioFocusRequest?.let(audioManager::abandonAudioFocusRequest)
        else audioManager.abandonAudioFocus(audioFocusListener)
        GoldMcAudioState.focused = false
    }
}

/** Audio focus state for the future native game mixer; this does not itself render sound. */
object GoldMcAudioState {
    @Volatile var focused: Boolean = false
}

