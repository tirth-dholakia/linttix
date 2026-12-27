package `in`.vittix.linttix.ui

import com.termux.x11.input.InputStub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LorieTouchpadControllerTest {
    /** Every gesture ends up as one of these, in order. */
    private class RecordingSink : LorieTouchpadController.Sink {
        val events = mutableListOf<String>()

        override fun move(dx: Float, dy: Float) {
            events += "move $dx $dy"
        }

        override fun button(button: Int, down: Boolean) {
            events += "button $button $down"
        }

        override fun scroll(dx: Float, dy: Float) {
            events += "scroll $dx $dy"
        }
    }

    private val sink = RecordingSink()
    private val controller = LorieTouchpadController(sink, LorieTouchpadController.Config())

    private fun tap(id: Int, x: Float, y: Float, down: Long, up: Long = down + 50) {
        controller.onDown(id, x, y, down)
        controller.onUp(id, x, y, up)
    }

    @Test
    fun `one finger drag moves the pointer by the finger's travel`() {
        controller.onDown(0, 100f, 100f, 0)
        controller.onMove(0, 110f, 100f)
        controller.onMove(0, 125f, 90f)
        controller.onUp(0, 125f, 90f, 400)
        assertEquals(listOf("move 10.0 0.0", "move 15.0 -10.0"), sink.events)
    }

    @Test
    fun `one finger tap is a left click`() {
        tap(0, 50f, 50f, down = 0)
        assertEquals(listOf("button ${InputStub.BUTTON_LEFT} true", "button ${InputStub.BUTTON_LEFT} false"), sink.events)
    }

    @Test
    fun `a finger held too long is not a tap`() {
        tap(0, 50f, 50f, down = 0, up = 1000)
        assertTrue(sink.events.isEmpty())
    }

    @Test
    fun `a small drift is still a tap, but it does move the pointer`() {
        controller.onDown(0, 50f, 50f, 0)
        controller.onMove(0, 53f, 54f)
        controller.onUp(0, 53f, 54f, 60)
        assertEquals(listOf("move 3.0 4.0", "button 1 true", "button 1 false"), sink.events)
    }

    @Test
    fun `two finger tap is a right click`() {
        controller.onDown(0, 100f, 100f, 0)
        controller.onDown(1, 200f, 200f, 20)
        controller.onUp(0, 100f, 100f, 60)
        controller.onUp(1, 200f, 200f, 80)
        assertEquals(listOf("button ${InputStub.BUTTON_RIGHT} true", "button ${InputStub.BUTTON_RIGHT} false"), sink.events)
    }

    @Test
    fun `two finger drag scrolls only once it is clearly a scroll`() {
        controller.onDown(0, 100f, 100f, 0)
        controller.onDown(1, 200f, 100f, 20)
        controller.onMove(1, 200f, 105f) // the midpoint travels 2.5 px: below the slop
        controller.onMove(1, 200f, 130f) // 15 px further: now it is a scroll
        controller.onMove(0, 130f, 130f) // the midpoint moves 15 right and 15 down
        controller.onUp(0, 130f, 130f, 900)
        controller.onUp(1, 200f, 130f, 950)
        // The 2.5 px that stayed under the slop are not replayed when the scroll starts.
        assertEquals(listOf("scroll 0.0 12.5", "scroll 15.0 15.0"), sink.events)
    }

    @Test
    fun `the finger left after a scroll does nothing until it lifts`() {
        controller.onDown(0, 100f, 100f, 0)
        controller.onDown(1, 200f, 100f, 20)
        controller.onMove(1, 200f, 160f)
        controller.onUp(1, 200f, 160f, 100)
        controller.onMove(0, 400f, 400f)
        controller.onDown(2, 10f, 10f, 150)
        controller.onMove(2, 90f, 90f)
        assertTrue(sink.events.size == 1) // only the scroll so far
        controller.onUp(0, 400f, 400f, 200)
        controller.onUp(2, 90f, 90f, 250)
        // Everything has lifted: the next touch is a fresh gesture.
        tap(0, 10f, 10f, down = 300)
        assertEquals("button 1 true", sink.events[1])
        assertEquals("button 1 false", sink.events[2])
    }

    @Test
    fun `a tap followed by a drag holds the button down`() {
        tap(0, 100f, 100f, down = 0, up = 40)
        controller.onDown(0, 102f, 101f, 200)
        controller.onMove(0, 150f, 150f)
        controller.onMove(0, 190f, 190f)
        controller.onUp(0, 190f, 190f, 800)
        assertEquals(
            listOf(
                "button 1 true", "button 1 false", // the tap
                "button 1 true", // held
                "move 48.0 49.0", "move 40.0 40.0",
                "button 1 false",
            ),
            sink.events,
        )
    }

    @Test
    fun `a third finger changes nothing`() {
        controller.onDown(0, 100f, 100f, 0)
        controller.onDown(1, 200f, 100f, 10)
        controller.onDown(2, 300f, 300f, 20)
        controller.onMove(2, 500f, 500f)
        controller.onUp(2, 500f, 500f, 30)
        assertTrue(sink.events.isEmpty())
    }

    @Test
    fun `canceling releases a held button`() {
        tap(0, 100f, 100f, down = 0, up = 40)
        controller.onDown(0, 100f, 100f, 100)
        controller.cancel()
        assertEquals(listOf("button 1 true", "button 1 false", "button 1 true", "button 1 false"), sink.events)
        // And the controller is back to idle.
        controller.onUp(0, 100f, 100f, 150)
        assertEquals(4, sink.events.size)
    }

    @Test
    fun `an unknown pointer is ignored`() {
        controller.onMove(7, 10f, 10f)
        controller.onUp(7, 10f, 10f, 0)
        assertTrue(sink.events.isEmpty())
    }
}
