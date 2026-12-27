package `in`.vittix.linttix.core

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * One child process attached to a pseudo-terminal.
 *
 * Owns the master side; closing it hangs the child up. [pid] leads its own
 * session and process group (see `pty_bridge.cpp`), which is what lets
 * [signal] reach everything the child went on to spawn.
 */
class PtySession internal constructor(val pid: Int, masterFd: Int) : Closeable {
    private val master = ParcelFileDescriptor.adoptFd(masterFd)
    private val rawFd = masterFd

    /** What the child writes; reads block until output or EOF. */
    val output: InputStream = FileInputStream(master.fileDescriptor)

    /** The child's stdin. */
    val input: OutputStream = FileOutputStream(master.fileDescriptor)

    @Volatile
    var isClosed: Boolean = false
        private set

    fun write(bytes: ByteArray) {
        if (!isClosed) input.write(bytes)
    }

    fun resize(rows: Int, columns: Int): Boolean =
        !isClosed && PtyBridge.setWindowSize(rawFd, rows, columns)

    /** Blocks until the child ends; see [PtyBridge.waitFor]. */
    fun waitFor(): Int = PtyBridge.waitFor(pid)

    /**
     * Sends [signal] to the child, or to its whole process group when
     * [processGroup] is set. A process that is already gone is not an error.
     */
    fun signal(signal: Int, processGroup: Boolean = true) {
        val target = if (processGroup) -pid else pid
        try {
            Os.kill(target, signal)
        } catch (e: ErrnoException) {
            if (e.errno != OsConstants.ESRCH) throw e
        }
    }

    override fun close() {
        if (isClosed) return
        isClosed = true
        // The streams share this descriptor, so it is closed once, here.
        master.close()
    }
}
