package `in`.vittix.linttix.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalLineBufferTest {
    private val buffer = TerminalLineBuffer()

    @Test
    fun `lines split on newline and the pending line is included`() {
        buffer.feed("one\ntwo\npar")
        assertEquals(listOf("one", "two", "par"), buffer.lines)
        buffer.feed("tial\n")
        assertEquals(listOf("one", "two", "partial"), buffer.lines)
    }

    @Test
    fun `carriage return overwrites the pending line`() {
        buffer.feed("Progress 10%\rProgress 50%\rProgress 100%\n")
        assertEquals(listOf("Progress 100%"), buffer.lines)
    }

    @Test
    fun `a terminal's CR LF keeps the line`() {
        buffer.feed("first\r\nsecond\r\n")
        assertEquals(listOf("first", "second"), buffer.lines)
    }

    @Test
    fun `a trailing carriage return leaves the text on screen`() {
        buffer.feed("Progress 50%\r")
        assertEquals(listOf("Progress 50%"), buffer.lines)
    }

    @Test
    fun `color codes are stripped`() {
        buffer.feed("\u001B[1;32m[linttix]\u001B[0m done\n")
        assertEquals(listOf("[linttix] done"), buffer.lines)
    }

    @Test
    fun `an escape sequence split across reads is still stripped`() {
        buffer.feed("ok \u001B[3")
        assertEquals(listOf("ok "), buffer.lines)
        buffer.feed("1mred\n")
        assertEquals(listOf("ok red"), buffer.lines)
    }

    @Test
    fun `window title sequences are stripped, ended by bell or by ESC`() {
        buffer.feed("\u001B]0;title\u0007after bell\n")
        buffer.feed("\u001B]2;other\u001B\\after st\n")
        assertEquals(listOf("after bell", "after st"), buffer.lines)
    }

    @Test
    fun `two character sequences are stripped`() {
        buffer.feed("a\u001B7b\u001B8c\u001BMd\n")
        assertEquals(listOf("abcd"), buffer.lines)
    }

    @Test
    fun `sequences with an intermediate byte are stripped, whole`() {
        // A charset switch, as less, vim and reset(1) emit on exit.
        buffer.feed("a\u001B(Bb\u001B)0c\u001B#8d\n")
        assertEquals(listOf("abcd"), buffer.lines)
    }

    @Test
    fun `string sequences other than OSC are stripped`() {
        buffer.feed("a\u001BP1\$r.m&t\u001B\\b\u001B_Xignored\u0007c\n")
        assertEquals(listOf("abc"), buffer.lines)
    }

    @Test
    fun `backspace erases and other control characters are dropped`() {
        buffer.feed("abc\b\bX\u0007Y\tZ\n")
        assertEquals(listOf("aXY\tZ"), buffer.lines)
    }

    @Test
    fun `the oldest lines fall off once the limit is reached`() {
        val small = TerminalLineBuffer(maxLines = 3)
        for (i in 1..5) small.feed("line $i\n")
        assertEquals(listOf("line 3", "line 4", "line 5"), small.lines)
        assertEquals(2, small.droppedLines)
    }

    @Test
    fun `a very long line is cut off`() {
        val small = TerminalLineBuffer(maxLineLength = 5)
        small.feed("abcdefghij\n")
        assertEquals(listOf("abcde"), small.lines)
    }

    @Test
    fun `the buffer only reads the given length of a char array`() {
        buffer.feed("tail\nXX".toCharArray(), 5)
        assertEquals(listOf("tail"), buffer.lines)
    }

    @Test
    fun `clear forgets lines and any half received escape sequence`() {
        buffer.feed("old\n\u001B[")
        buffer.clear()
        assertTrue(buffer.lines.isEmpty())
        buffer.feed("31mnew\n")
        assertEquals(listOf("31mnew"), buffer.lines)
    }
}
