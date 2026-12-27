package `in`.vittix.linttix.core

import java.io.IOException

/**
 * JNI bindings to the native PTY bridge (`libpty_bridge.so`).
 *
 * Names and signatures are fixed by the exported JNI symbols in
 * `pty_bridge.cpp`; none of these methods may be overloaded.
 */
object PtyBridge {
    init {
        System.loadLibrary("pty_bridge")
    }

    /**
     * Forks [cmd] onto a new pseudo-terminal and returns `[masterFd, childPid]`.
     *
     * The caller owns `masterFd`. [envVars] is the child's whole environment,
     * as `KEY=VALUE` entries, and [args] is argv with `argv[0]` first.
     *
     * @throws IOException if the pseudo-terminal or the process could not be created
     */
    @Throws(IOException::class)
    external fun createSubprocess(
        cmd: String,
        cwd: String,
        args: Array<String>,
        envVars: Array<String>,
        rows: Int,
        columns: Int,
    ): IntArray

    /** Applies a new terminal size to the master side. */
    external fun setWindowSize(masterFd: Int, rows: Int, columns: Int): Boolean

    /**
     * Blocks until the child ends.
     *
     * @return the exit status (0..255), or the negated signal number when the
     * child was killed, so `-9` is a `SIGKILL` from the OS; [WAIT_FAILED]
     * when the child could not be observed at all.
     */
    external fun waitFor(pid: Int): Int

    /** Neither an exit status (0..255) nor a negated signal (-1..-64). */
    val WAIT_FAILED: Int = Int.MIN_VALUE
}
