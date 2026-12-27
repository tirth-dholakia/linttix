package `in`.vittix.linttix.core

/** The steps of a setup, in the order they happen. */
enum class SetupStage { DOWNLOAD, UNPACK, PACKAGE_LISTS, FETCH_PACKAGES, INSTALL_PACKAGES, FINISH }

/**
 * How far a setup has got. [fraction] covers the whole of it, 0..1; [detail]
 * says what is being worked on.
 */
data class SetupProgress(
    val stage: SetupStage = SetupStage.DOWNLOAD,
    val fraction: Float = 0f,
    val detail: String? = null,
) {
    /**
     * Reads the output of `bootstrap-xfce.sh`: its `@@linttix` stage markers
     * and apt's status lines. Never goes backwards, so it is safe to call with
     * a window of the output which has already lost its oldest lines.
     */
    fun after(lines: List<String>): SetupProgress = lines.fold(this) { progress, line -> progress.afterLine(line) }

    private fun afterLine(line: String): SetupProgress {
        if (line.startsWith(MARKER)) {
            return when (line.removePrefix(MARKER).trim()) {
                "lists" -> advance(SetupStage.PACKAGE_LISTS, LISTS_AT, null)
                "packages" -> advance(SetupStage.FETCH_PACKAGES, FETCH_AT, null)
                "finish" -> advance(SetupStage.FINISH, FINISH_AT, null)
                else -> this
            }
        }
        val status = APT_STATUS.find(line) ?: return counted(line)
        val (kind, percent, message) = status.destructured
        val done = (percent.toFloatOrNull() ?: return this).coerceIn(0f, 100f) / 100f
        return when {
            // The package lists report their own download, which is not the packages'.
            stage < SetupStage.FETCH_PACKAGES || stage == SetupStage.FINISH -> this
            kind == "dlstatus" -> advance(SetupStage.FETCH_PACKAGES, FETCH_AT + done * (INSTALL_AT - FETCH_AT), message)
            else -> advance(SetupStage.INSTALL_PACKAGES, INSTALL_AT + done * (FINISH_AT - INSTALL_AT), message)
        }
    }

    /** apk and dnf count what they install instead: `(3/200) Installing …`, `[ 3/200] …`. */
    private fun counted(line: String): SetupProgress {
        if (stage < SetupStage.FETCH_PACKAGES || stage == SetupStage.FINISH) return this
        val (index, total, message) = COUNTED.find(line)?.destructured ?: return this
        val done = (index.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        return advance(SetupStage.INSTALL_PACKAGES, INSTALL_AT + done * (FINISH_AT - INSTALL_AT), message)
    }

    private fun advance(to: SetupStage, at: Float, message: String?): SetupProgress =
        if (to < stage) this else SetupProgress(to, maxOf(fraction, at), message)

    companion object {
        private const val MARKER = "@@linttix "
        private val COUNTED = Regex("""^\s*[(\[]\s*(\d+)/\s*([1-9]\d*)[)\]]\s+((?:Installing|Upgrading|installing|upgrading).*)$""")
        private val APT_STATUS = Regex("""^(dlstatus|pmstatus):.*?:(\d+(?:\.\d+)?):(.*)$""")

        // Shares of the overall bar, roughly in proportion to the time each takes on a phone.
        const val UNPACK_AT = 0.08f
        private const val LISTS_AT = 0.15f
        private const val FETCH_AT = 0.20f
        private const val INSTALL_AT = 0.45f
        private const val FINISH_AT = 0.97f

        /** [lines] without the ones meant for [after] rather than for a reader. */
        fun readable(lines: List<String>): List<String> =
            lines.filterNot { it.startsWith(MARKER) || APT_STATUS.containsMatchIn(it) }
    }
}

/** The usual reasons a setup fails, recognised in its output. */
enum class SetupProblem {
    NETWORK,
    STORAGE,
    ;

    companion object {
        fun find(lines: List<String>): SetupProblem? {
            val tail = lines.takeLast(40)
            return when {
                tail.any { "No space left on device" in it || "not enough free space" in it } -> STORAGE
                tail.any { "Temporary failure resolving" in it || "temporary error" in it || "failed retrieving file" in it || "Could not resolve" in it || "Failed to fetch" in it } -> NETWORK
                else -> null
            }
        }
    }
}
