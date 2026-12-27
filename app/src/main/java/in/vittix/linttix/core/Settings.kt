package `in`.vittix.linttix.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The few things Linttix remembers between launches. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val backendState = MutableStateFlow(readBackend())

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

    private companion object {
        const val PREFS_NAME = "linttix"
        const val KEY_BACKEND = "desktop_backend"
        const val KEY_LEGACY_DRAWING = "x11_legacy_drawing"
    }
}
