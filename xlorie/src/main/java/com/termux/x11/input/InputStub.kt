package com.termux.x11.input

/**
 * Input surface of a [com.termux.x11.LorieView].
 *
 * Mirrors `com.termux.x11.input.InputStub` in Termux:X11, so app code written
 * against it keeps compiling when the real sources replace the stubs.
 *
 * Button numbers are X11 pointer buttons. Key codes are Linux evdev codes:
 * the X server feeds them to its virtual keyboard device unchanged.
 */
interface InputStub {
    /**
     * Pointer motion or a button state change.
     *
     * With [relative] set, [x] and [y] are deltas and [whichButton] may be
     * [BUTTON_UNDEFINED] (motion only). Otherwise they are absolute screen
     * coordinates.
     */
    fun sendMouseEvent(x: Float, y: Float, whichButton: Int, buttonDown: Boolean, relative: Boolean)

    /**
     * Wheel motion in wheel units, 120 per notch, in the X server's
     * convention: positive is up and left.
     */
    fun sendMouseWheelEvent(deltaX: Float, deltaY: Float)

    /**
     * A key press or release. [scanCode] is the hardware scan code, 0 when
     * unknown; [keyCode] is a `KEY_*` evdev code. Returns true when handed to
     * a connected X server.
     */
    fun sendKeyEvent(scanCode: Int, keyCode: Int, keyDown: Boolean): Boolean

    /** UTF-8 text typed through an IME; sent as keysyms, not key codes. */
    fun sendTextEvent(utf8Bytes: ByteArray)

    companion object {
        const val BUTTON_UNDEFINED = 0
        const val BUTTON_LEFT = 1
        const val BUTTON_MIDDLE = 2
        const val BUTTON_RIGHT = 3
        const val BUTTON_SCROLL = 4

        // Linux evdev key codes (uapi/linux/event-code.h).
        const val KEY_ESC = 1
        const val KEY_1 = 2
        const val KEY_9 = 10
        const val KEY_0 = 11
        const val KEY_MINUS = 12
        const val KEY_EQUAL = 13
        const val KEY_BACKSPACE = 14
        const val KEY_TAB = 15
        const val KEY_Q = 16
        const val KEY_P = 25
        const val KEY_LEFTBRACE = 26
        const val KEY_RIGHTBRACE = 27
        const val KEY_ENTER = 28
        const val KEY_LEFTCTRL = 29
        const val KEY_A = 30
        const val KEY_L = 38
        const val KEY_SEMICOLON = 39
        const val KEY_APOSTROPHE = 40
        const val KEY_GRAVE = 41
        const val KEY_LEFTSHIFT = 42
        const val KEY_BACKSLASH = 43
        const val KEY_Z = 44
        const val KEY_M = 50
        const val KEY_COMMA = 51
        const val KEY_DOT = 52
        const val KEY_SLASH = 53
        const val KEY_RIGHTSHIFT = 54
        const val KEY_LEFTALT = 56
        const val KEY_SPACE = 57
        const val KEY_CAPSLOCK = 58
        const val KEY_F1 = 59
        const val KEY_F12 = 88
        const val KEY_KPENTER = 96
        const val KEY_RIGHTCTRL = 97
        const val KEY_RIGHTALT = 100
        const val KEY_HOME = 102
        const val KEY_UP = 103
        const val KEY_PAGEUP = 104
        const val KEY_LEFT = 105
        const val KEY_RIGHT = 106
        const val KEY_END = 107
        const val KEY_DOWN = 108
        const val KEY_PAGEDOWN = 109
        const val KEY_INSERT = 110
        const val KEY_DELETE = 111
        const val KEY_LEFTMETA = 125
        const val KEY_RIGHTMETA = 126
    }
}
