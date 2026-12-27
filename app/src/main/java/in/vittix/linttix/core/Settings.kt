package `in`.vittix.linttix.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The few things Linttix remembers between launches. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val backendState = MutableStateFlow(readBackend())

    /** The system which setup, the terminal and the desktop act on. */
    fun readDistro(): Distro = Distro.fromId(prefs.getString(KEY_DISTRO, null))

    fun setDistro(distro: Distro) {
        prefs.edit().putString(KEY_DISTRO, distro.id).apply()
    }

    /** The backend the desktop was last set up for, as a live value. */
    val backend: StateFlow<DesktopBackend> = backendState.asStateFlow()

    fun readBackend(): DesktopBackend = DesktopBackend.fromMode(prefs.getString(KEY_BACKEND, null))

    fun setBackend(backend: DesktopBackend) {
        prefs.edit().putString(KEY_BACKEND, backend.mode).apply()
        backendState.value = backend
    }

    /**
     * Whether the X server should draw without `AHardwareBuffer`s, for GPU drivers
     * which get those wrong. Read when the server starts.
     */
    fun readLegacyDrawing(): Boolean = prefs.getBoolean(KEY_LEGACY_DRAWING, false)

    fun setLegacyDrawing(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LEGACY_DRAWING, enabled).apply()
    }

    /** Whether a tap clicks where it lands; otherwise the screen works as a touchpad. */
    fun readDirectTouch(): Boolean = prefs.getBoolean(KEY_DIRECT_TOUCH, true)

    fun setDirectTouch(direct: Boolean) {
        prefs.edit().putBoolean(KEY_DIRECT_TOUCH, direct).apply()
    }

    /** How large the X11 desktop is drawn, in percent; one of [DISPLAY_SCALES]. */
    fun readDisplayScale(): Int = prefs.getInt(KEY_DISPLAY_SCALE, DEFAULT_DISPLAY_SCALE)

    fun setDisplayScale(percent: Int) {
        prefs.edit().putInt(KEY_DISPLAY_SCALE, percent).apply()
    }

    companion object {
        val DISPLAY_SCALES = listOf(100, 125, 150, 200, 250)
        private const val DEFAULT_DISPLAY_SCALE = 150
        private const val KEY_DIRECT_TOUCH = "direct_touch"
        private const val KEY_DISPLAY_SCALE = "x11_display_scale"

        const val PREFS_NAME = "linttix"
        const val KEY_DISTRO = "distro"
        const val KEY_BACKEND = "desktop_backend"
        const val KEY_LEGACY_DRAWING = "x11_legacy_drawing"
    }
}
