/*
 * Adapted from AVNC (https://github.com/gujjwal00/avnc),
 * Copyright (c) 2021-2025 Gaurav Ujjwal.
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package `in`.vittix.linttix.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.ViewConfiguration
import com.termux.x11.LorieView
import com.termux.x11.input.InputStub
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * How much faster than the finger the touchpad pointer moves, for a finger
 * going at [mmPerSecond]: slow for precision, one to one, then ever faster.
 */
internal fun pointerAcceleration(mmPerSecond: Float): Float = when {
    mmPerSecond <= 0f -> 1f
    mmPerSecond < 10f -> 0.07f * mmPerSecond + 0.3f
    mmPerSecond < 80f -> 1f
    else -> 0.0005f * mmPerSecond * mmPerSecond / 80f + 1f
}.coerceIn(0.3f, 3.5f)

/**
 * Touch, touchpad and mouse input for the desktop, with AVNC's gestures:
 *
 *  - tap, double tap       click, double click
 *  - long press            right click
 *  - two finger tap        show the keyboard
 *  - three finger tap      middle click
 *  - double tap and drag   drag with the left button
 *  - pinch                 zoom
 *  - two finger drag       scroll
 *  - one finger drag       move a zoomed picture, else scroll
 *
 * With [directTouch] off the screen is a touchpad: clicks happen at the
 * pointer, and a one finger drag moves it.
 */
class DesktopGestures(private val view: LorieView) {
    var directTouch = true

    private val context: Context = view.context
    private val density = context.resources.displayMetrics.density
    private val dpi = context.resources.displayMetrics.xdpi.coerceAtLeast(1f)

    private var longPressed = false
    private var doubleTapped = false
    private var scrolled = false
    private var fingers = 0
    private var travelled = 0f
    private var downTime = 0L
    private var dragging = false

    private var scrollX = 0f
    private var scrollY = 0f

    private var velocity: VelocityTracker? = null

    /** Where two fingers started, to tell a pinch from a drag by their directions. */
    private val start = FloatArray(4)
    private val now = FloatArray(4)
    private var twoFingers = false

    private val detector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                click(InputStub.BUTTON_LEFT, e.x, e.y)
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (doubleTapped || scrolled || fingers > 1) return
                longPressed = true
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                click(InputStub.BUTTON_RIGHT, e.x, e.y)
            }
        },
    )

    private val scaler = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (angleBetweenFingers() > PINCH_ANGLE) view.zoomBy(detector.scaleFactor, detector.focusX, detector.focusY)
                return true
            }
        },
    ).apply { isQuickScaleEnabled = false }

    private var lastTapTime = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var lastX = 0f
    private var lastY = 0f

    @SuppressLint("ClickableViewAccessibility")
    fun onTouch(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            // Buttons arrive through [onGenericMotion]; here only the motion does.
            if (event.actionMasked == MotionEvent.ACTION_MOVE) moveTo(event.x, event.y)
            return true
        }
        val tracker = velocity ?: VelocityTracker.obtain().also { velocity = it }
        tracker.addMovement(event)
        detector.onTouchEvent(event)
        trackTwoFingers(event)
        scaler.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                reset()
                fingers = 1
                downTime = event.eventTime
                doubleTapped = event.eventTime - lastTapTime < ViewConfiguration.getDoubleTapTimeout() &&
                    hypot(event.x - lastTapX, event.y - lastTapY) < DOUBLE_TAP_SLOP * density
                lastX = event.x
                lastY = event.y
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                fingers = maxOf(fingers, event.pointerCount)
                anchor(event)
            }
            MotionEvent.ACTION_POINTER_UP -> anchor(event, leaving = event.actionIndex)
            MotionEvent.ACTION_MOVE -> move(event, tracker)
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    button(InputStub.BUTTON_LEFT, false)
                } else if (!scrolled && !longPressed) {
                    val quick = event.eventTime - downTime < ViewConfiguration.getDoubleTapTimeout()
                    when {
                        fingers == 2 && quick -> view.toggleKeyboardVisible()
                        fingers == 3 && quick -> click(InputStub.BUTTON_MIDDLE, lastX, lastY)
                        // The detector confirms neither of two quick taps, so both click here.
                        fingers == 1 && doubleTapped -> {
                            click(InputStub.BUTTON_LEFT, lastTapX, lastTapY)
                            click(InputStub.BUTTON_LEFT, lastTapX, lastTapY)
                            lastTapTime = 0L
                        }
                        fingers == 1 -> {
                            lastTapTime = event.eventTime
                            lastTapX = event.x
                            lastTapY = event.y
                        }
                    }
                }
                reset()
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) button(InputStub.BUTTON_LEFT, false)
                reset()
            }
        }
        return true
    }

    /** Hover, wheel and buttons of a real mouse or trackpad. */
    fun onGenericMotion(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_MOVE -> moveTo(event.x, event.y)
            // A notch is 120; Android's axes count down and right as positive.
            MotionEvent.ACTION_SCROLL -> view.sendMouseWheelEvent(
                -event.getAxisValue(MotionEvent.AXIS_HSCROLL) * WHEEL_NOTCH,
                -event.getAxisValue(MotionEvent.AXIS_VSCROLL) * WHEEL_NOTCH,
            )
            MotionEvent.ACTION_BUTTON_PRESS -> button(x11Button(event.actionButton), true)
            MotionEvent.ACTION_BUTTON_RELEASE -> button(x11Button(event.actionButton), false)
            else -> return false
        }
        return true
    }

    private fun move(event: MotionEvent, tracker: VelocityTracker) {
        val x = centre(event) { event.getX(it) }
        val y = centre(event) { event.getY(it) }
        val dx = x - scrollX
        val dy = y - scrollY
        if (fingers == 1 && !scrolled) {
            // The long press has already clicked; moving on afterwards does nothing.
            if (longPressed || hypot(event.x - lastX, event.y - lastY) <= ViewConfiguration.get(context).scaledTouchSlop) return
            scrolled = true
            if (doubleTapped) {
                // Drag from where the finger first landed.
                if (directTouch) moveTo(lastX, lastY)
                button(InputStub.BUTTON_LEFT, true)
                dragging = true
            }
            scrollX = event.x
            scrollY = event.y
            return
        }
        scrollX = x
        scrollY = y
        travelled += hypot(dx, dy)

        when {
            fingers == 1 && !directTouch -> {
                tracker.computeCurrentVelocity(1000)
                val speed = hypot(tracker.xVelocity, tracker.yVelocity) * MM_PER_INCH / dpi
                val factor = pointerAcceleration(speed)
                view.sendMouseEvent(dx * factor, dy * factor, InputStub.BUTTON_UNDEFINED, false, true)
            }
            dragging -> moveTo(x, y)
            fingers == 1 && view.isZoomed -> view.panBy(dx, dy)
            fingers >= 2 && travelled < TWO_FINGER_SLOP * density -> Unit
            else -> {
                if (fingers >= 2) {
                    scrolled = true
                    if (angleBetweenFingers() > SWIPE_ANGLE) return
                }
                // The wheel acts on whatever is under the pointer.
                if (directTouch) moveTo(x, y)
                view.sendMouseWheelEvent(dx, dy)
            }
        }
    }

    private fun centre(event: MotionEvent, axis: (Int) -> Float): Float {
        var sum = 0f
        for (i in 0 until event.pointerCount) sum += axis(i)
        return sum / event.pointerCount
    }

    /** Restarts the distance measure when the number of fingers changes. */
    private fun anchor(event: MotionEvent, leaving: Int = -1) {
        val indices = (0 until event.pointerCount).filter { it != leaving }
        scrollX = indices.map { event.getX(it) }.average().toFloat()
        scrollY = indices.map { event.getY(it) }.average().toFloat()
    }

    private fun trackTwoFingers(event: MotionEvent) {
        if (event.pointerCount != 2 || event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
            twoFingers = false
            return
        }
        for (i in 0..1) {
            now[i * 2] = event.getX(i)
            now[i * 2 + 1] = event.getY(i)
        }
        if (!twoFingers) now.copyInto(start)
        twoFingers = true
    }

    /** Degrees between the two fingers' directions: near 0 for a drag, near 180 for a pinch. */
    private fun angleBetweenFingers(): Double {
        if (!twoFingers) return 0.0
        fun direction(i: Int) = Math.toDegrees(atan2((now[i + 1] - start[i + 1]).toDouble(), (now[i] - start[i]).toDouble()))
        val difference = abs(direction(0) - direction(2))
        return minOf(difference, 360 - difference)
    }

    private fun moveTo(x: Float, y: Float) {
        val point = view.toScreen(x, y)
        view.sendMouseEvent(point.x, point.y, InputStub.BUTTON_UNDEFINED, false, false)
    }

    private fun click(button: Int, x: Float, y: Float) {
        if (directTouch) moveTo(x, y)
        button(button, true)
        button(button, false)
    }

    private fun button(button: Int, down: Boolean) {
        // Button events carry no motion; the X server ignores x and y for them.
        view.sendMouseEvent(0f, 0f, button, down, true)
    }

    private fun x11Button(androidButton: Int): Int = when (androidButton) {
        MotionEvent.BUTTON_PRIMARY -> InputStub.BUTTON_LEFT
        MotionEvent.BUTTON_TERTIARY -> InputStub.BUTTON_MIDDLE
        else -> InputStub.BUTTON_RIGHT
    }

    private fun reset() {
        longPressed = false
        doubleTapped = false
        scrolled = false
        dragging = false
        fingers = 0
        travelled = 0f
    }

    private companion object {
        const val WHEEL_NOTCH = 120f
        const val MM_PER_INCH = 25.4f
        const val DOUBLE_TAP_SLOP = 100f
        const val TWO_FINGER_SLOP = 8f
        const val SWIPE_ANGLE = 30.0
        const val PINCH_ANGLE = 45.0
    }
}
