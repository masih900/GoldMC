package com.goldmc.launcher

enum class GameAction {
    FORWARD, BACK, LEFT, RIGHT, JUMP, SNEAK, SPRINT, ATTACK, USE,
    INVENTORY, CHAT, PAUSE, HOTBAR_NEXT, HOTBAR_PREVIOUS
}
data class ControlBinding(val action: GameAction, val source: InputSource, val code: Int, val label: String)
enum class InputSource { TOUCH, KEYBOARD, MOUSE, GAMEPAD }
data class ControlProfile(val name: String, val bindings: List<ControlBinding>) {
    fun validate(): List<String> = buildList {
        if (name.isBlank()) add("Control profile name cannot be empty.")
        if (bindings.groupBy { it.action }.any { it.value.size > 1 }) {
            add("Some game actions have multiple bindings; define conflict behavior before activation.")
        }
    }
    companion object {
        fun defaultKeyboard() = ControlProfile("Default keyboard", listOf(
            ControlBinding(GameAction.FORWARD, InputSource.KEYBOARD, 51, "W"),
            ControlBinding(GameAction.BACK, InputSource.KEYBOARD, 47, "S"),
            ControlBinding(GameAction.LEFT, InputSource.KEYBOARD, 29, "A"),
            ControlBinding(GameAction.RIGHT, InputSource.KEYBOARD, 32, "D"),
            ControlBinding(GameAction.JUMP, InputSource.KEYBOARD, 62, "Space"),
            ControlBinding(GameAction.SNEAK, InputSource.KEYBOARD, 59, "Left Shift"),
            ControlBinding(GameAction.INVENTORY, InputSource.KEYBOARD, 37, "E"),
            ControlBinding(GameAction.PAUSE, InputSource.KEYBOARD, 111, "Escape")
        ))
    }
}
interface GameInputSink {
    fun setPressed(action: GameAction, pressed: Boolean)
    fun movePointer(deltaX: Float, deltaY: Float)
    fun scroll(amount: Float)
}