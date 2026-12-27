package `in`.vittix.linttix.ui

import android.view.InputDevice
import android.view.MotionEvent
import com.termux.x11.LorieView
import com.termux.x11.input.InputStub
import kotlin.math.hypot

/**
 * Turns touch gestures on the desktop into mouse input, the way a laptop
 * touchpad does:
 *
 *  - one finger drag    moves the pointer
 *  - one finger tap     left click
 *  - two finger tap     right click
 *  - two finger drag    scroll
 *  - tap, then drag     left button held, for drag and drop
 *
 * [Sink] is what the gestures act on; [sinkFor] wires one to a [LorieView].
 * The gesture logic has no Android dependencies and runs on the JVM.
 */
class LorieTouchpadController(private val sink: Sink, private val config: Config = Config()) {

    interface Sink {
        /** Moves the pointer by [dx], [dy] pixels. */
        fun move(dx: Float, dy: Float)

        /** Presses or releases [button], one of the [InputStub] `BUTTON_*` constants, without moving. */
        fun button(button: Int, down: Boolean)

        /**
         * Scrolls by [dx], [dy] in wheel units, 120 per notch, in the X
         * server's convention: positive is up and left.
         */
        fun scroll(dx: Float, dy: Float)
    }

    data class Config(
        /** Finger travel, in pixels, past which a touch stops counting as a tap. */
        val touchSlop: Float = 12f,
        val tapTimeoutMs: Long = 250,
        val doubleTapTimeoutMs: Long = 300,
        /** Pointer travel per finger travel. */
        val pointerSpeed: Float = 1f,
        /** Wheel units per pixel of finger travel; 1 is Termux:X11's own trackpad speed. */
        val scrollSpeed: Float = 1f,
    )

    private enum class Mode {
        /** No fingers down. */
        IDLE,

        /** One finger down: pointer motion, or a tap. */
        POINTER,

        /** Two fingers down: scroll, or a two finger tap. */
        SCROLL,

        /** A scroll ended with a finger still down. It has to lift first, or the pointer would jump. */
        DEAD,
    }

    private class Pointer(val id: Int, var x: Float, var y: Float)

    private val pointers = ArrayList<Pointer>(2)
    private var mode = Mode.IDLE

    private var downTime = 0L
    private var travelled = 0f

    /** A second tap within the double tap interval holds the button instead of clicking. */
    private var dragging = false
    private var lastTapTime = Long.MIN_VALUE
    private var lastTapX = 0f
    private var lastTapY = 0f

    private var scrollX = 0f
    private var scrollY = 0f
    private var scrollStart = 0L
    private var scrollTravelled = 0f

    /** Finger [id] touched down at ([x], [y]); [time] is in milliseconds. */
    fun onDown(id: Int, x: Float, y: Float, time: Long) {
        // Two fingers cover every gesture. A third, or one landing during a
        // dead scroll, is ignored until it lifts again.
        if (pointers.size >= 2 || mode == Mode.DEAD) return
        pointers.add(Pointer(id, x, y))

        when (pointers.size) {
            1 -> {
                // The range check rather than a plain `<=` keeps the very first tap from
                // looking like a double tap: `time - Long.MIN_VALUE` overflows.
                val sinceTap = time - lastTapTime
                val isDoubleTap = sinceTap in 0..config.doubleTapTimeoutMs &&
                    hypot(x - lastTapX, y - lastTapY) <= 2 * config.touchSlop
                if (isDoubleTap) {
                    dragging = true
                    sink.button(InputStub.BUTTON_LEFT, true)
                }
                downTime = time
                travelled = 0f
                mode = Mode.POINTER
            }
            2 -> if (!dragging) {
                mode = Mode.SCROLL
                scrollX = (pointers[0].x + pointers[1].x) / 2
                scrollY = (pointers[0].y + pointers[1].y) / 2
                scrollStart = time
                scrollTravelled = 0f
            }
        }
    }

    fun onMove(id: Int, x: Float, y: Float) {
        val pointer = pointers.firstOrNull { it.id == id } ?: return
        val dx = x - pointer.x
        val dy = y - pointer.y
        pointer.x = x
        pointer.y = y

        when (mode) {
            Mode.POINTER -> {
                travelled += hypot(dx, dy)
                sink.move(dx * config.pointerSpeed, dy * config.pointerSpeed)
            }
            Mode.SCROLL -> {
                val midX = (pointers[0].x + pointers[1].x) / 2
                val midY = (pointers[0].y + pointers[1].y) / 2
                val sx = midX - scrollX
                val sy = midY - scrollY
                scrollX = midX
                scrollY = midY
                scrollTravelled += hypot(sx, sy)
                // Only once it is clearly a scroll, so a two finger tap does not jitter.
                if (scrollTravelled > config.touchSlop) {
                    // The content follows the fingers, as it does on a phone.
                    sink.scroll(sx * config.scrollSpeed, sy * config.scrollSpeed)
                }
            }
            Mode.DEAD, Mode.IDLE -> Unit
        }
    }

    fun onUp(id: Int, x: Float, y: Float, time: Long) {
        val index = pointers.indexOfFirst { it.id == id }
        if (index < 0) return
        pointers.removeAt(index)

        when (mode) {
            Mode.POINTER -> {
                if (dragging) {
                    dragging = false
                    sink.button(InputStub.BUTTON_LEFT, false)
                } else if (time - downTime <= config.tapTimeoutMs && travelled <= config.touchSlop) {
                    click(InputStub.BUTTON_LEFT)
                    lastTapTime = time
                    lastTapX = x
                    lastTapY = y
                }
                mode = Mode.IDLE
            }
            Mode.SCROLL -> {
                val wasTap = time - scrollStart <= config.tapTimeoutMs && scrollTravelled <= config.touchSlop
                if (wasTap) click(InputStub.BUTTON_RIGHT)
                mode = if (pointers.isEmpty()) Mode.IDLE else Mode.DEAD
            }
            Mode.DEAD -> if (pointers.isEmpty()) mode = Mode.IDLE
            Mode.IDLE -> Unit
        }
    }

    /** The gesture was aborted by the system: let go of anything being held. */
    fun cancel() {
        if (dragging) {
            dragging = false
            sink.button(InputStub.BUTTON_LEFT, false)
        }
        pointers.clear()
        mode = Mode.IDLE
    }

    private fun click(button: Int) {
        sink.button(button, true)
        sink.button(button, false)
    }

    // ---- Android input ------------------------------------------------------------------

    /**
     * Touch listener for the desktop view. Always consumes: nothing behind
     * the desktop should react to a touch. A real mouse is passed through.
     */
    fun handleTouchEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            // Buttons arrive through [handleGenericMotionEvent]; here only the motion does.
            if (event.actionMasked == MotionEvent.ACTION_MOVE) trackMouseMotion(event)
            return true
        }

        val time = event.eventTime
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> onDown(event.getPointerId(0), event.x, event.y, time)
            MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                onDown(event.getPointerId(index), event.getX(index), event.getY(index), time)
            }
            MotionEvent.ACTION_MOVE -> for (index in 0 until event.pointerCount) {
                onMove(event.getPointerId(index), event.getX(index), event.getY(index))
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val index = event.actionIndex
                onUp(event.getPointerId(index), event.getX(index), event.getY(index), time)
            }
            MotionEvent.ACTION_UP -> onUp(event.getPointerId(0), event.x, event.y, time)
            MotionEvent.ACTION_CANCEL -> cancel()
            else -> return false
        }
        return true
    }

    /** Hover, wheel and buttons of a real mouse or trackpad. */
    fun handleGenericMotionEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_MOVE -> trackMouseMotion(event)
            MotionEvent.ACTION_SCROLL -> {
                // A notch is 120; Android's axes count down and right as positive.
                val horizontal = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
                val vertical = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                sink.scroll(-horizontal * WHEEL_NOTCH, -vertical * WHEEL_NOTCH)
            }
            MotionEvent.ACTION_BUTTON_PRESS -> sink.button(x11Button(event.actionButton), true)
            MotionEvent.ACTION_BUTTON_RELEASE -> sink.button(x11Button(event.actionButton), false)
            else -> return false
        }
        return true
    }

    private var mouseX = 0f
    private var mouseY = 0f
    private var mouseSeen = false

    private fun trackMouseMotion(event: MotionEvent) {
        if (!mouseSeen) {
            // The first event only tells where the pointer is; there is nothing to move yet.
            mouseSeen = true
        } else {
            sink.move(event.x - mouseX, event.y - mouseY)
        }
        mouseX = event.x
        mouseY = event.y
    }

    private fun x11Button(androidButton: Int): Int = when (androidButton) {
        MotionEvent.BUTTON_PRIMARY -> InputStub.BUTTON_LEFT
        MotionEvent.BUTTON_TERTIARY -> InputStub.BUTTON_MIDDLE
        else -> InputStub.BUTTON_RIGHT
    }

    companion object {
        private const val WHEEL_NOTCH = 120f

        /** Drives [view] the way Termux:X11's own trackpad mode does: relative motion, X11 button numbers. */
        fun sinkFor(view: LorieView): Sink = object : Sink {
            override fun move(dx: Float, dy: Float) {
                view.sendMouseEvent(dx, dy, InputStub.BUTTON_UNDEFINED, false, relative = true)
            }

            override fun button(button: Int, down: Boolean) {
                // Button events carry no motion; the X server ignores x and y for them.
                view.sendMouseEvent(0f, 0f, button, down, relative = true)
            }

            override fun scroll(dx: Float, dy: Float) {
                view.sendMouseWheelEvent(dx, dy)
            }
        }
    }
}
