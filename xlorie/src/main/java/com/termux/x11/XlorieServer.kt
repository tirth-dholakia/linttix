package com.termux.x11

import android.os.Handler
import android.os.HandlerThread
import android.system.Os
import android.util.Log
import android.view.Surface
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The X server, running inside the app process on display `:0`.
 *
 * X.Org keeps its state in globals and cannot be started twice, so there is
 * one server per process: it starts on the first [start] and lives until the
 * process dies. For the same reason a fatal server error ends the app.
 */
object XlorieServer {
    const val DISPLAY = ":0"

    private const val TAG = "XlorieServer"
    private const val START_TIMEOUT_SECONDS = 10L

    /** Looper thread the server is started from; its choreographer paces the redraws. */
    private var thread: HandlerThread? = null

    @Volatile
    var isStarted: Boolean = false
        private set

    /** Whether the running server draws without `AHardwareBuffer`s; meaningful once [isStarted]. */
    @Volatile
    var legacyDrawing: Boolean = false
        private set

    /** True once a view can connect and X clients are being accepted. */
    val isReady: Boolean get() = isStarted && CmdEntryPoint.ready()

    /**
     * Starts the server, or does nothing when it is already running (whatever
     * [legacyDrawing] says then). Returns false if it could not be started.
     *
     * The socket is created at `tmpDir/.X11-unix/X0`, so [tmpDir] is the
     * directory bound to the guest's `/tmp`. [xkbDir] is the directory
     * [XkbExtractor] returns. Returns before the server is [isReady]. Blocks,
     * so call it off the main thread.
     */
    @Synchronized
    fun start(tmpDir: File, xkbDir: File, legacyDrawing: Boolean): Boolean {
        if (isStarted) return true

        File(tmpDir, ".X11-unix").mkdirs()
        Os.setenv("TMPDIR", tmpDir.absolutePath, true)
        Os.setenv("XKB_CONFIG_ROOT", xkbDir.absolutePath, true)

        val args = buildList {
            add(DISPLAY)
            // A reset after the last client leaves would drop the view's connection.
            add("-noreset")
            add("-nolisten")
            add("tcp")
            if (legacyDrawing) add("-legacy-drawing")
        }.toTypedArray()

        val looper = thread ?: HandlerThread("XlorieServerThread").also {
            it.start()
            thread = it
        }
        val done = CountDownLatch(1)
        var started = false
        Handler(looper.looper).post {
            try {
                XlorieNative.load()
                started = CmdEntryPoint.start(args)
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "libXlorie.so could not be loaded", e)
            }
            // The native side has returned: publish even if the caller gave up waiting.
            if (started) {
                this.legacyDrawing = legacyDrawing
                isStarted = true
            }
            done.countDown()
        }
        return done.await(START_TIMEOUT_SECONDS, TimeUnit.SECONDS) && started
    }

    /** A socket connected to the server, for [LorieView.connect], or -1. The caller owns it. */
    @JvmName("openConnection")
    internal fun openConnection(): Int = if (isReady) CmdEntryPoint.getXConnection().detachFd() else -1

    // Before the server is ready there is no renderer thread to take a surface,
    // and the native call would wait for one forever.
    @JvmName("windowChanged")
    internal fun windowChanged(surface: Surface?) {
        if (isReady) CmdEntryPoint.windowChanged(surface)
    }

    @JvmName("cursorWindowChanged")
    internal fun cursorWindowChanged(surface: Surface?) {
        if (isReady) CmdEntryPoint.cursorWindowChanged(surface)
    }
}
