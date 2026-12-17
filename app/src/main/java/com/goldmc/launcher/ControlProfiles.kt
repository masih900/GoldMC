package com.goldmc.launcher

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import org.json.JSONArray
import org.json.JSONObject

enum class GameAction {
    FORWARD, BACK, LEFT, RIGHT, JUMP, SNEAK, SPRINT, ATTACK, USE,
    INVENTORY, CHAT, PAUSE, HOTBAR_NEXT, HOTBAR_PREVIOUS
}
data class ControlBinding(val action: GameAction, val source: InputSource, val code: Int, val label: String)
enum class InputSource { TOUCH, KEYBOARD, MOUSE, GAMEPAD }

data class ControlProfile(val name: String, val bindings: List<ControlBinding>) {
    fun validate(): List<String> = buildList {
        if (name.isBlank()) add("Control profile name cannot be empty.")
        val conflicts = bindings.groupBy { it.source to it.code }.filterValues { it.size > 1 }
        conflicts.forEach { (key, values) ->
            add("Input ${key.first}:${key.second} is assigned to multiple actions: ${values.joinToString { it.action.name }}.")
        }
    }

    companion object {
        fun defaultKeyboard() = ControlProfile("Default keyboard", listOf(
            ControlBinding(GameAction.FORWARD, InputSource.KEYBOARD, KeyEvent.KEYCODE_W, "W"),
            ControlBinding(GameAction.BACK, InputSource.KEYBOARD, KeyEvent.KEYCODE_S, "S"),
            ControlBinding(GameAction.LEFT, InputSource.KEYBOARD, KeyEvent.KEYCODE_A, "A"),
            ControlBinding(GameAction.RIGHT, InputSource.KEYBOARD, KeyEvent.KEYCODE_D, "D"),
            ControlBinding(GameAction.JUMP, InputSource.KEYBOARD, KeyEvent.KEYCODE_SPACE, "Space"),
            ControlBinding(GameAction.SNEAK, InputSource.KEYBOARD, KeyEvent.KEYCODE_SHIFT_LEFT, "Left Shift"),
            ControlBinding(GameAction.SPRINT, InputSource.KEYBOARD, KeyEvent.KEYCODE_CONTROL_LEFT, "Left Ctrl"),
            ControlBinding(GameAction.INVENTORY, InputSource.KEYBOARD, KeyEvent.KEYCODE_E, "E"),
            ControlBinding(GameAction.CHAT, InputSource.KEYBOARD, KeyEvent.KEYCODE_T, "T"),
            ControlBinding(GameAction.PAUSE, InputSource.KEYBOARD, KeyEvent.KEYCODE_ESCAPE, "Escape"),
            ControlBinding(GameAction.ATTACK, InputSource.MOUSE, MotionEvent.BUTTON_PRIMARY, "Mouse 1"),
            ControlBinding(GameAction.USE, InputSource.MOUSE, MotionEvent.BUTTON_SECONDARY, "Mouse 2"),
            ControlBinding(GameAction.FORWARD, InputSource.GAMEPAD, KeyEvent.KEYCODE_DPAD_UP, "D-pad Up"),
            ControlBinding(GameAction.BACK, InputSource.GAMEPAD, KeyEvent.KEYCODE_DPAD_DOWN, "D-pad Down"),
            ControlBinding(GameAction.LEFT, InputSource.GAMEPAD, KeyEvent.KEYCODE_DPAD_LEFT, "D-pad Left"),
            ControlBinding(GameAction.RIGHT, InputSource.GAMEPAD, KeyEvent.KEYCODE_DPAD_RIGHT, "D-pad Right"),
            ControlBinding(GameAction.JUMP, InputSource.GAMEPAD, KeyEvent.KEYCODE_BUTTON_A, "Gamepad A"),
            ControlBinding(GameAction.SNEAK, InputSource.GAMEPAD, KeyEvent.KEYCODE_BUTTON_B, "Gamepad B"),
            ControlBinding(GameAction.ATTACK, InputSource.GAMEPAD, KeyEvent.KEYCODE_BUTTON_R1, "Gamepad R1"),
            ControlBinding(GameAction.USE, InputSource.GAMEPAD, KeyEvent.KEYCODE_BUTTON_L1, "Gamepad L1"),
            ControlBinding(GameAction.INVENTORY, InputSource.GAMEPAD, KeyEvent.KEYCODE_BUTTON_Y, "Gamepad Y"),
        ) + GameAction.values().map { ControlBinding(it, InputSource.TOUCH, it.ordinal, "Touch ${it.name}") })
    }
}

/** Persistent, versioned control-profile storage. */
class ControlProfileStore(context: Context) {
    private val prefs = context.getSharedPreferences("goldmc_controls", Context.MODE_PRIVATE)

    fun load(): ControlProfile {
        val raw = prefs.getString("active_profile", null) ?: return ControlProfile.defaultKeyboard()
        return runCatching {
            val root = JSONObject(raw)
            val array = root.getJSONArray("bindings")
            val bindings = (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val action = runCatching { GameAction.valueOf(item.getString("action")) }.getOrNull()
                    ?: return@mapNotNull null
                val source = runCatching { InputSource.valueOf(item.getString("source")) }.getOrNull()
                    ?: return@mapNotNull null
                ControlBinding(action, source, item.optInt("code"), item.optString("label"))
            }
            ControlProfile(root.optString("name", "Custom"), bindings)
        }.getOrElse { ControlProfile.defaultKeyboard() }
    }

    fun save(profile: ControlProfile): Result<Unit> = runCatching {
        require(profile.validate().isEmpty()) { profile.validate().joinToString("\\n") }
        val root = JSONObject().put("schema", 1).put("name", profile.name)
        val array = JSONArray()
        profile.bindings.forEach { binding ->
            array.put(JSONObject()
                .put("action", binding.action.name)
                .put("source", binding.source.name)
                .put("code", binding.code)
                .put("label", binding.label))
        }
        root.put("bindings", array)
        check(prefs.edit().putString("active_profile", root.toString()).commit()) {
            "Could not save control profile."
        }
    }
}

/** Adapter that translates Android key, mouse and touch events into game actions. */
class GameInputRouter(
    private val sink: GameInputSink,
    private var profile: ControlProfile = ControlProfile.defaultKeyboard(),
) {
    private val activeSources = mutableMapOf<GameAction, MutableSet<String>>()
    private val mouseBindings get() = profile.bindings.filter { it.source == InputSource.MOUSE }

    fun setProfile(next: ControlProfile): Result<Unit> {
        val errors = next.validate()
        if (errors.isNotEmpty()) return Result.failure(IllegalArgumentException(errors.joinToString("\\n")))
        releaseAll()
        profile = next
        return Result.success(Unit)
    }

    fun onKeyEvent(event: KeyEvent): Boolean {
        val binding = profile.bindings.firstOrNull {
            it.code == event.keyCode &&
                (it.source == InputSource.KEYBOARD || it.source == InputSource.GAMEPAD)
        } ?: return false
        val source = "${binding.source}:${event.deviceId}:${event.keyCode}"
        when (event.action) {
            KeyEvent.ACTION_DOWN -> press(binding.action, source)
            KeyEvent.ACTION_UP -> release(binding.action, source)
        }
        return true
    }

    fun onMouseButton(buttonCode: Int, pressedNow: Boolean): Boolean {
        val binding = mouseBindings.firstOrNull { it.code == buttonCode } ?: return false
        val source = "MOUSE:$buttonCode"
        if (pressedNow) press(binding.action, source) else release(binding.action, source)
        return true
    }

    fun onPointerDelta(deltaX: Float, deltaY: Float) = sink.movePointer(deltaX, deltaY)

    /** Maps the left stick to movement, right stick to camera look, and triggers to actions. */
    fun onGamepadAxes(
        horizontal: Float,
        vertical: Float,
        lookHorizontal: Float = 0f,
        lookVertical: Float = 0f,
        leftTrigger: Float = 0f,
        rightTrigger: Float = 0f,
        deviceId: Int = 0,
        deadZone: Float = 0.18f,
        triggerThreshold: Float = 0.55f,
    ) {
        fun normalized(value: Float): Float = if (value.isFinite() && kotlin.math.abs(value) >= deadZone) value.coerceIn(-1f, 1f) else 0f
        val x = normalized(horizontal)
        val y = normalized(vertical)
        setAxis(GameAction.LEFT, x < 0f, "PAD:$deviceId:LEFT")
        setAxis(GameAction.RIGHT, x > 0f, "PAD:$deviceId:RIGHT")
        setAxis(GameAction.FORWARD, y < 0f, "PAD:$deviceId:FORWARD")
        setAxis(GameAction.BACK, y > 0f, "PAD:$deviceId:BACK")

        val lookX = normalized(lookHorizontal)
        val lookY = normalized(lookVertical)
        if (lookX != 0f || lookY != 0f) sink.movePointer(lookX * 14f, lookY * 14f)

        setAxis(GameAction.USE, leftTrigger.isFinite() && leftTrigger >= triggerThreshold, "PAD:$deviceId:LEFT_TRIGGER")
        setAxis(GameAction.ATTACK, rightTrigger.isFinite() && rightTrigger >= triggerThreshold, "PAD:$deviceId:RIGHT_TRIGGER")
    }

    private fun setAxis(action: GameAction, active: Boolean, source: String = "PAD_AXIS:$action") {
        if (active) press(action, source) else release(action, source)
    }
    fun onScroll(amount: Float) = sink.scroll(amount)
    fun onTouchAction(action: GameAction, isPressed: Boolean) {
        if (profile.bindings.any { it.source == InputSource.TOUCH && it.action == action }) {
            val source = "TOUCH:$action"
            if (isPressed) press(action, source) else release(action, source)
        }
    }

    fun releaseAll() {
        activeSources.keys.toList().forEach { sink.setPressed(it, false) }
        activeSources.clear()
    }

    private fun press(action: GameAction, source: String) {
        val sources = activeSources.getOrPut(action) { mutableSetOf() }
        if (sources.add(source) && sources.size == 1) sink.setPressed(action, true)
    }

    private fun release(action: GameAction, source: String) {
        val sources = activeSources[action] ?: return
        if (sources.remove(source) && sources.isEmpty()) {
            activeSources.remove(action)
            sink.setPressed(action, false)
        }
    }
}

interface GameInputSink {
    fun setPressed(action: GameAction, pressed: Boolean)
    fun movePointer(deltaX: Float, deltaY: Float)
    fun scroll(amount: Float)
}
