package `in`.vittix.linttix.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PointerAccelerationTest {
    @Test
    fun `slow is damped, normal is one to one, fast is boosted up to a limit`() {
        assertTrue(pointerAcceleration(2f) < 1f)
        assertEquals(1f, pointerAcceleration(40f), 0f)
        assertTrue(pointerAcceleration(300f) > 1f)
        assertEquals(3.5f, pointerAcceleration(5000f), 0f)
        assertEquals(1f, pointerAcceleration(0f), 0f)
    }
}
