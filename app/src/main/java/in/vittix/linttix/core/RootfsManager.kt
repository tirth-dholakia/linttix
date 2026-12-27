package `in`.vittix.linttix.core

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import kotlin.concurrent.thread
import kotlin.coroutines.resume

sealed interface InstallProgress {
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long?, val bytesPerSecond: Long) : InstallProgress

    data object Verifying : InstallProgress

    data object Extracting : InstallProgress

    data class Completed(val rootfsDir: File) : InstallProgress

    data class Failed(val message: String, val cause: Throwable? = null) : InstallProgress
}

/**
 * Puts the rootfs of each [Distro] in place and keeps track of what is installed.
 *
 * Nothing here runs a shell inside the rootfs; [in.vittix.linttix.service.LinuxSessionService]
 * does that. Extraction does go through proot, see [ProotCommandBuilder.extractCommand].
 */
class RootfsManager(private val context: Context) {
    private val proot = ProotCommandBuilder(context)

    private val settings = Settings(context)

    /** The rootfs of the distro chosen now. */
    val rootfsDir: File get() = directory(settings.readDistro())

    private fun directory(distro: Distro) = File(context.filesDir, "rootfs/${distro.id}")
    private val downloadDir: File get() = File(context.cacheDir, "rootfs")

    fun isInstalled(distro: Distro = settings.readDistro()): Boolean = isRootfsComplete(directory(distro))

    fun missingBinaries(): List<String> = proot.missingBinaries()

    /** True once the bootstrap script has set the rootfs up for [backend]. */
    fun isBootstrapped(backend: DesktopBackend): Boolean =
        File(rootfsDir, START_DESKTOP).canExecute() &&
            runCatching { File(rootfsDir, BACKEND_STAMP).readText().trim() }.getOrNull() == backend.mode

    /**
     * Downloads, verifies, unpacks and publishes a rootfs archive.
     *
     * The rootfs appears at [rootfsDir] in one rename or not at all. Collect
     * in a cancellable scope to stop a download in flight.
     */
    fun install(distro: Distro = settings.readDistro()): Flow<InstallProgress> = flow {
        val archive = File(downloadDir, "${distro.id}.tar.xz")
        val target = directory(distro)
        val staging = File(target.parentFile, "${distro.id}.tmp")
        download(distro.url, archive, distro.sha256)
        emit(InstallProgress.Extracting)
        extract(archive, staging)
        publish(staging, target)
        archive.delete()
        emit(InstallProgress.Completed(target))
    }.flowOn(Dispatchers.IO).catch { cause ->
        emit(InstallProgress.Failed(cause.message ?: cause.toString(), cause))
    }

    /** Copies the bundled setup script to where the guest sees it: `/tmp/bootstrap-xfce.sh`. */
    fun stageBootstrapScript(): File {
        proot.prepare()
        val target = File(proot.sharedTmpDir, BOOTSTRAP_SCRIPT)
        context.assets.open(BOOTSTRAP_SCRIPT).use { input ->
            target.outputStream().use { input.copyTo(it) }
        }
        return target
    }

    /** The guest command that sets the rootfs up for [backend]. Run it through the session service. */
    fun bootstrapCommand(backend: DesktopBackend): List<String> =
        listOf("/bin/sh", "/tmp/$BOOTSTRAP_SCRIPT", backend.mode)

    private suspend fun FlowCollector<InstallProgress>.download(url: String, target: File, sha256: String?) {
        downloadDir.mkdirs()
        val partial = File(downloadDir, target.name + ".part")
        partial.delete()

        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = true
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", USER_AGENT)

            val status = connection.responseCode
            if (status !in 200..299) throw IOException("HTTP $status fetching $url")

            val total = connection.contentLengthLong.takeIf { it > 0 }
            val digest = sha256?.let { MessageDigest.getInstance("SHA-256") }
            var downloaded = 0L
            var windowStart = System.nanoTime()
            var windowBytes = 0L

            connection.inputStream.use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(DOWNLOAD_CHUNK_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest?.update(buffer, 0, read)
                        downloaded += read
                        windowBytes += read

                        val now = System.nanoTime()
                        if (now - windowStart < PROGRESS_INTERVAL_NS) continue
                        emit(InstallProgress.Downloading(downloaded, total, windowBytes * NANOS_PER_SECOND / (now - windowStart)))
                        windowStart = now
                        windowBytes = 0
                    }
                }
            }
            emit(InstallProgress.Downloading(downloaded, total, 0))

            if (digest != null) {
                emit(InstallProgress.Verifying)
                val actual = digest.digest().toHex()
                if (!actual.equals(sha256, ignoreCase = true)) {
                    partial.delete()
                    throw IOException("Checksum mismatch for $target.name: expected $sha256, got $actual")
                }
            }
            if (!partial.renameTo(target)) throw IOException("Could not move $partial to $target")
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun extract(archive: File, staging: File) {
        proot.requireBinaries()
        staging.deleteRecursively()
        if (!staging.mkdirs()) throw IOException("Could not create $staging")

        val result = runToEnd(proot.extractCommand(archive, staging), proot.extractEnvironment())
        if (result.exitCode != 0) {
            throw IOException("Extraction failed with exit code ${result.exitCode}.\n${result.tail.joinToString("\n")}")
        }
        if (!isRootfsComplete(staging)) {
            throw IOException("The archive did not unpack into a usable rootfs (no /etc or /usr/bin/env).")
        }
    }

    /** Swaps [staging] in for [target] with a rename, keeping the old tree until that has worked. */
    private fun publish(staging: File, target: File) {
        target.parentFile?.mkdirs()
        val previous = File(target.parentFile, target.name + ".old")
        previous.deleteRecursively()

        val hadPrevious = target.exists()
        if (hadPrevious && !target.renameTo(previous)) throw IOException("Could not move the existing rootfs aside")
        if (!staging.renameTo(target)) {
            if (hadPrevious) previous.renameTo(target)
            throw IOException("Could not move the new rootfs into place")
        }
        previous.deleteRecursively()
    }

    private data class ProcessResult(val exitCode: Int, val tail: List<String>)

    /**
     * Runs [command] to the end and keeps its last few lines of output.
     * Cancelling the caller kills the command.
     */
    private suspend fun runToEnd(command: List<String>, env: Map<String, String>): ProcessResult =
        suspendCancellableCoroutine { continuation ->
            val process = ProcessBuilder(command).apply {
                environment().clear()
                environment().putAll(env)
            }.start()
            continuation.invokeOnCancellation { process.destroyForcibly() }
            thread(name = "linttix-extract", isDaemon = true) {
                try {
                    val tail = ArrayDeque<String>()
                    process.inputStream.bufferedReader().useLines { lines ->
                        for (line in lines) {
                            Log.i(TAG, "extract: $line")
                            if (tail.size >= TAIL_LINES) tail.removeFirst()
                            tail.addLast(line)
                        }
                    }
                    continuation.resume(ProcessResult(process.waitFor(), tail.toList()))
                } catch (e: Exception) {
                    continuation.resume(ProcessResult(-1, listOf(e.toString())))
                }
            }
        }

    companion object {
        /** Bundled in assets; copied into the rootfs's `/tmp` before it runs. */
        const val BOOTSTRAP_SCRIPT = "bootstrap-xfce.sh"

        /** Written by the bootstrap script: the desktop entry point. */
        const val START_DESKTOP = "usr/local/bin/start-desktop"

        /** Written by the bootstrap script: which backend start-desktop was generated for. */
        private const val BACKEND_STAMP = "etc/linttix-backend"

        private const val TAG = "RootfsManager"
        private const val USER_AGENT = "Linttix/0.1 (Android)"
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val DOWNLOAD_CHUNK_BYTES = 64 * 1024
        private const val PROGRESS_INTERVAL_NS = 150_000_000L
        private const val NANOS_PER_SECOND = 1_000_000_000L
        private const val TAIL_LINES = 15

        private fun isRootfsComplete(dir: File): Boolean =
            File(dir, "etc").isDirectory && isPresent(File(dir, "usr/bin/env")) && isPresent(File(dir, "bin/sh"))

        /** Without following links: an absolute one points inside the guest, not the phone. */
        private fun isPresent(file: File): Boolean = Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}
