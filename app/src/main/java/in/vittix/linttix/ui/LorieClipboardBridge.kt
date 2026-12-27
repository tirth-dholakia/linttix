package `in`.vittix.linttix.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import com.termux.x11.LorieView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the Android clipboard and the X11 `CLIPBOARD` selection in step, in
 * both directions, for as long as the desktop screen is resumed.
 *
 * Each hand-over is remembered, so what one side echoes back is not sent
 * straight back to it; that is what keeps the two from looping.
 */
class LorieClipboardBridge(
    context: Context,
    private val x11: LorieView,
    private val resumeDelayMs: Long = RESUME_FOCUS_DELAY_MS,
) {
    private val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private var resumeJob: Job? = null

    /** Last text this side handed to X11. */
    private var lastSentToX11: String? = null

    /** Last text X11 handed to this side. */
    private var lastSetOnAndroid: String? = null

    private val androidListener = ClipboardManager.OnPrimaryClipChangedListener { pushAndroidToX11() }

    /**
     * Call on `ON_RESUME`.
     *
     * Android only lets the focused window at the clipboard, and focus lands
     * a moment after resume, so the first read is delayed.
     */
    fun onResume(scope: CoroutineScope) {
        onStop()
        x11.setClipboardListener { utf8 -> copyToAndroid(String(utf8, Charsets.UTF_8)) }
        x11.setClipboardSyncEnabled(true, true)
        clipboard.addPrimaryClipChangedListener(androidListener)
        resumeJob = scope.launch {
            delay(resumeDelayMs)
            pushAndroidToX11()
        }
    }

    /** Call on `ON_PAUSE`. */
    fun onStop() {
        clipboard.removePrimaryClipChangedListener(androidListener)
        resumeJob?.cancel()
        resumeJob = null
        x11.setClipboardSyncEnabled(false, false)
        x11.setClipboardListener(null)
    }

    private fun copyToAndroid(text: String) {
        if (text.isEmpty() || text == lastSentToX11 || tooLarge(text)) return
        lastSetOnAndroid = text
        lastSentToX11 = null
        clipboard.setPrimaryClip(ClipData.newPlainText("X11 clipboard", text))
    }

    private fun pushAndroidToX11() {
        // Null outside the focused window, which is normal until focus arrives.
        val clip = clipboard.primaryClip ?: return
        if (clip.itemCount == 0) return
        val text = clip.getItemAt(0).coerceToText(null)?.toString() ?: return
        if (text.isEmpty() || text == lastSetOnAndroid || text == lastSentToX11 || tooLarge(text)) return
        lastSentToX11 = text
        // What X11 last copied is no longer what either side holds.
        lastSetOnAndroid = null
        x11.sendClipboardEvent(text.toByteArray(Charsets.UTF_8))
    }

    /** Clipboard text crosses a binder, as UTF-16, and a transaction holds about 1 MB. */
    private fun tooLarge(text: String): Boolean {
        val large = text.length > MAX_CLIP_BYTES / Char.SIZE_BYTES
        if (large) Log.w(TAG, "clipboard text of ${text.length} characters not synced: over $MAX_CLIP_BYTES bytes")
        return large
    }

    private companion object {
        const val TAG = "LorieClipboardBridge"

        /** How long the window takes to become the focused one after a resume. */
        const val RESUME_FOCUS_DELAY_MS = 400L

        const val MAX_CLIP_BYTES = 512 * 1024
    }
}
