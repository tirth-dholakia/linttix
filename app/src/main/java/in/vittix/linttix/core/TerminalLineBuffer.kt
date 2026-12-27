package `in`.vittix.linttix.core

/**
 * Turns a stream of terminal output into a bounded list of plain-text lines.
 *
 * MVP terminal emulation, enough to read program output: escape sequences are
 * dropped, CR returns to the start of the pending line so progress bars
 * overwrite themselves, and LF flushes the line. A terminal ends lines with
 * CR LF, so a CR only takes the old text away once new text follows it. Has no dependencies on
 * Android, so it can be exercised on the JVM.
 */
class TerminalLineBuffer(
    private val maxLines: Int = DEFAULT_MAX_LINES,
    private val maxLineLength: Int = DEFAULT_MAX_LINE_LENGTH,
) {
    private enum class Escape { NONE, INTRODUCER, CSI, STRING, INTERMEDIATE }

    private val completed = ArrayDeque<String>()
    private val pending = StringBuilder()
    private var escape = Escape.NONE
    private var returned = false

    /** Completed lines plus the one still being written, oldest first. */
    val lines: List<String>
        get() = if (pending.isEmpty()) completed.toList() else completed + pending.toString()

    /** How many lines fell off the top since the buffer was created or cleared. */
    var droppedLines: Int = 0
        private set

    fun feed(text: CharSequence) {
        for (ch in text) push(ch)
    }

    fun feed(chars: CharArray, length: Int) {
        for (i in 0 until length) push(chars[i])
    }

    fun clear() {
        completed.clear()
        pending.setLength(0)
        escape = Escape.NONE
        returned = false
    }

    private fun push(ch: Char) {
        when (escape) {
            // A CSI sequence ends on its final byte, 0x40..0x7E.
            Escape.CSI -> {
                escape = when {
                    ch == ESC -> Escape.INTRODUCER
                    ch in '@'..'~' -> Escape.NONE
                    else -> Escape.CSI
                }
                return
            }
            // OSC, DCS and the other string sequences end at BEL or at ESC.
            Escape.STRING -> {
                escape = when (ch) {
                    BEL -> Escape.NONE
                    ESC -> Escape.INTRODUCER
                    else -> Escape.STRING
                }
                return
            }
            Escape.INTRODUCER -> {
                escape = when {
                    ch == ESC -> Escape.INTRODUCER
                    ch == '[' -> Escape.CSI
                    ch == ']' || ch == 'P' || ch == 'X' || ch == '^' || ch == '_' -> Escape.STRING
                    // An intermediate byte, as in the charset switch ESC ( B,
                    // is followed by exactly one final byte.
                    ch in ' '..'/' -> Escape.INTERMEDIATE
                    // Anything else is a two-character sequence, e.g. ESC 7.
                    else -> Escape.NONE
                }
                return
            }
            Escape.INTERMEDIATE -> {
                escape = if (ch in ' '..'/') Escape.INTERMEDIATE else if (ch == ESC) Escape.INTRODUCER else Escape.NONE
                return
            }
            Escape.NONE -> Unit
        }

        when {
            ch == ESC -> escape = Escape.INTRODUCER
            ch == '\n' -> flushLine()
            ch == '\r' -> returned = true
            ch == '\b' -> pending.setLength(maxOf(0, pending.length - 1))
            ch < ' ' && ch != '\t' -> Unit
            else -> write(ch)
        }
    }

    private fun write(ch: Char) {
        if (returned) {
            pending.setLength(0)
            returned = false
        }
        if (pending.length < maxLineLength) pending.append(ch)
    }

    private fun flushLine() {
        returned = false
        completed.addLast(pending.toString())
        pending.setLength(0)
        while (completed.size > maxLines) {
            completed.removeFirst()
            droppedLines++
        }
    }

    companion object {
        private const val ESC = '\u001B'
        private const val BEL = '\u0007'

        const val DEFAULT_MAX_LINES = 1000
        const val DEFAULT_MAX_LINE_LENGTH = 4096
    }
}
