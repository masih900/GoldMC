package com.goldmc.launcher

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.MotionEvent
import android.widget.FrameLayout
import android.widget.TextView

/** On-screen Minecraft controls. Buttons emit actions; rendering/input injection is supplied by the game bridge. */
class GameControlOverlay(context: Context, private val router: GameInputRouter) : FrameLayout(context) {
    private fun control(label: String, action: GameAction, width: Int = 58, height: Int = 52): TextView =
        TextView(context).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setBackgroundColor(0x88333333.toInt())
            isClickable = true
            isFocusable = false
            var activePointerId = MotionEvent.INVALID_POINTER_ID
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        activePointerId = event.getPointerId(0)
                        router.onTouchAction(action, true)
                    }
                    MotionEvent.ACTION_POINTER_UP -> {
                        if (event.getPointerId(event.actionIndex) == activePointerId) {
                            router.onTouchAction(action, false)
                            activePointerId = MotionEvent.INVALID_POINTER_ID
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (activePointerId != MotionEvent.INVALID_POINTER_ID) router.onTouchAction(action, false)
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                    }
                }
                true
            }
            layoutParams = LayoutParams(width, height)
        }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        // The empty regions of the screen become a drag-to-look surface. HUD buttons
        // are added afterwards and remain on top, so they keep their own touch targets.
        addView(TouchLookPad(context, router), LayoutParams(-1, -1))
        val dpad = FrameLayout(context)
        val specs = listOf(
            Triple("▲", GameAction.FORWARD, Gravity.TOP or Gravity.CENTER_HORIZONTAL),
            Triple("▼", GameAction.BACK, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL),
            Triple("◀", GameAction.LEFT, Gravity.CENTER_VERTICAL or Gravity.START),
            Triple("▶", GameAction.RIGHT, Gravity.CENTER_VERTICAL or Gravity.END),
        )
        specs.forEach { (label, action, gravity) ->
            val view = control(label, action, 48, 46)
            val params = LayoutParams(48, 46, gravity)
            when (gravity) {
                Gravity.TOP or Gravity.CENTER_HORIZONTAL -> params.topMargin = 0
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL -> params.bottomMargin = 0
                Gravity.CENTER_VERTICAL or Gravity.START -> params.leftMargin = 0
                else -> params.rightMargin = 0
            }
            dpad.addView(view, params)
        }
        addView(dpad, LayoutParams(148, 140, Gravity.START or Gravity.BOTTOM).apply {
            leftMargin = 18; bottomMargin = 18
        })
        val actions = FrameLayout(context)
        val buttons = listOf(
            Triple("JUMP", GameAction.JUMP, Gravity.TOP or Gravity.END),
            Triple("SNEAK", GameAction.SNEAK, Gravity.BOTTOM or Gravity.END),
            Triple("HIT", GameAction.ATTACK, Gravity.CENTER_VERTICAL or Gravity.END),
            Triple("USE", GameAction.USE, Gravity.CENTER_VERTICAL or Gravity.START),
        )
        buttons.forEach { (label, action, gravity) ->
            val view = control(label, action, 62, 52)
            actions.addView(view, LayoutParams(62, 52, gravity))
        }
        addView(actions, LayoutParams(150, 170, Gravity.END or Gravity.BOTTOM).apply {
            rightMargin = 18; bottomMargin = 18
        })
        val inventory = control("INV", GameAction.INVENTORY, 56, 42)
        addView(inventory, LayoutParams(56, 42, Gravity.TOP or Gravity.END).apply {
            topMargin = 18; rightMargin = 18
        })
    }

    override fun onDetachedFromWindow() {
        router.releaseAll()
        super.onDetachedFromWindow()
    }

    private class TouchLookPad(context: Context, private val router: GameInputRouter) : View(context) {
        private var activePointerId = MotionEvent.INVALID_POINTER_ID
        private var lastX = 0f
        private var lastY = 0f
        private val sensitivity = 1.15f

        init { isClickable = true }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePointerId = event.getPointerId(0)
                    lastX = event.getX(0)
                    lastY = event.getY(0)
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (event.getPointerId(event.actionIndex) == activePointerId) {
                        val replacement = if (event.actionIndex == 0) 1 else 0
                        if (replacement < event.pointerCount) {
                            activePointerId = event.getPointerId(replacement)
                            lastX = event.getX(replacement)
                            lastY = event.getY(replacement)
                        } else activePointerId = MotionEvent.INVALID_POINTER_ID
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val index = event.findPointerIndex(activePointerId)
                    if (index >= 0) {
                        val x = event.getX(index)
                        val y = event.getY(index)
                        router.onPointerDelta((x - lastX) * sensitivity, (y - lastY) * sensitivity)
                        lastX = x
                        lastY = y
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    return true
                }
            }
            return true
        }
    }
}
