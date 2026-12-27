package com.termux.x11

/**
 * Loads `libXlorie.so`.
 *
 * Deliberately not done in a static initialiser of [LorieView] or
 * `CmdEntryPoint`: `JNI_OnLoad` looks both classes up, so a thread loading
 * the library while another initialises one of them would deadlock.
 */
internal object XlorieNative {
    private var loaded = false

    @JvmStatic
    @Synchronized
    fun load() {
        if (loaded) return
        System.loadLibrary("Xlorie")
        loaded = true
    }
}
