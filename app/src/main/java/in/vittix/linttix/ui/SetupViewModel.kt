package `in`.vittix.linttix.ui

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import `in`.vittix.linttix.core.DesktopBackend
import `in`.vittix.linttix.core.InstallProgress
import `in`.vittix.linttix.core.RootfsManager
import `in`.vittix.linttix.core.Settings
import `in`.vittix.linttix.service.LinuxSessionService
import `in`.vittix.linttix.service.SessionKind
import `in`.vittix.linttix.service.SessionRequest
import `in`.vittix.linttix.service.SessionState
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SetupStep {
    /** Nothing is installed yet: pick a backend and download. */
    CHOOSE_BACKEND,

    /** A rootfs is installed, but not set up for the chosen backend. */
    NEEDS_BOOTSTRAP,

    DOWNLOADING,
    VERIFYING,
    EXTRACTING,
    BOOTSTRAPPING,
    READY,
    FAILED,
}

data class SetupUiState(
    val backend: DesktopBackend = DesktopBackend.X11,
    val step: SetupStep = SetupStep.CHOOSE_BACKEND,
    /** 0..1, or null while an indeterminate step is running. */
    val progress: Float? = null,
    val statusLine: String? = null,
    /** Output of the setup session, as the terminal would show it. */
    val console: List<String> = emptyList(),
    val error: String? = null,
    /** Prebuilt PRoot executables not found; nothing can run until they are in place. */
    val missingBinaries: List<String> = emptyList(),
) {
    val isBusy: Boolean
        get() = step in SetupStep.DOWNLOADING..SetupStep.BOOTSTRAPPING
}

/**
 * Drives the setup wizard: download, verify, unpack, then the XFCE bootstrap
 * inside the rootfs, which runs through the session service so its output can
 * be shown live.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SetupViewModel(application: Application) : ViewModel() {
    private val rootfs = RootfsManager(application)
    private val settings = Settings(application)

    private val serviceState = MutableStateFlow<LinuxSessionService?>(null)
    private val mutableUi = MutableStateFlow(SetupUiState(backend = settings.readBackend()))
    val ui: StateFlow<SetupUiState> = mutableUi.asStateFlow()

    private var retryAction: (() -> Unit)? = null

    init {
        observeService()
        refresh()
    }

    /** Connects the wizard to the session service as it comes and goes. */
    fun attach(service: LinuxSessionService?) {
        serviceState.value = service
    }

    /**
     * Re-reads what is on disk. Call whenever the wizard becomes visible.
     * A failure stays on screen: the service reconnects on every rotation, and
     * that must not wipe out what went wrong.
     */
    fun onShown() {
        if (!mutableUi.value.isBusy && mutableUi.value.step != SetupStep.FAILED) refresh()
    }

    fun selectBackend(backend: DesktopBackend) {
        settings.setBackend(backend)
        mutableUi.update { it.copy(backend = backend, error = null) }
    }

    /** Download, verify and unpack the rootfs; the bootstrap follows on its own. */
    fun startInstall() {
        if (mutableUi.value.isBusy) return
        retryAction = ::startInstall
        val missing = rootfs.missingBinaries()
        if (missing.isNotEmpty()) {
            fail(missingBinariesMessage(missing))
            return
        }
        viewModelScope.launch {
            rootfs.install().collect(::onInstallProgress)
        }
    }

    /** Runs the bundled bootstrap script for the selected backend. */
    fun startBootstrap() {
        if (mutableUi.value.isBusy) return
        runBootstrap()
    }

    /** [startBootstrap] without its guard: an install that has just finished still counts as busy. */
    private fun runBootstrap() {
        retryAction = ::startBootstrap
        val service = serviceState.value
        if (service == null) {
            fail("The session service is not connected yet. Try again in a moment.")
            return
        }
        mutableUi.update { it.copy(step = SetupStep.BOOTSTRAPPING, progress = null, statusLine = null, error = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val backend = mutableUi.value.backend
            try {
                rootfs.stageBootstrapScript()
            } catch (e: IOException) {
                fail("Could not stage the setup script: ${e.message}")
                return@launch
            }
            service.start(
                SessionRequest(
                    kind = SessionKind.BOOTSTRAP,
                    command = rootfs.bootstrapCommand(backend),
                    display = backend.display,
                ),
            )
        }
    }

    /** Repeats whatever step failed. */
    fun retry() {
        retryAction?.invoke()
    }

    private fun refresh() {
        viewModelScope.launch(Dispatchers.IO) {
            val backend = settings.readBackend()
            val step = when {
                !rootfs.isInstalled() -> SetupStep.CHOOSE_BACKEND
                rootfs.isBootstrapped(backend) -> SetupStep.READY
                else -> SetupStep.NEEDS_BOOTSTRAP
            }
            mutableUi.update {
                it.copy(
                    backend = backend,
                    step = step,
                    progress = null,
                    statusLine = null,
                    error = null,
                    missingBinaries = rootfs.missingBinaries(),
                )
            }
        }
    }

    private fun onInstallProgress(progress: InstallProgress) {
        when (progress) {
            is InstallProgress.Downloading -> {
                val total = progress.totalBytes
                mutableUi.update {
                    it.copy(
                        step = SetupStep.DOWNLOADING,
                        progress = total?.let { totalBytes -> progress.downloadedBytes.toFloat() / totalBytes },
                        statusLine = buildString {
                            append(formatBytes(progress.downloadedBytes))
                            append(" of ")
                            append(total?.let(::formatBytes) ?: "unknown size")
                            append(" · ")
                            append(formatBytes(progress.bytesPerSecond))
                            append("/s")
                        },
                    )
                }
            }
            InstallProgress.Verifying -> mutableUi.update {
                it.copy(step = SetupStep.VERIFYING, progress = null, statusLine = "Verifying the checksum")
            }
            InstallProgress.Extracting -> mutableUi.update {
                it.copy(step = SetupStep.EXTRACTING, progress = null, statusLine = "Unpacking Debian. This takes a few minutes.")
            }
            is InstallProgress.Completed -> runBootstrap()
            is InstallProgress.Failed -> fail(progress.message)
        }
    }

    private data class SessionSnapshot(val request: SessionRequest?, val state: SessionState, val output: List<String>)

    private fun observeService() {
        viewModelScope.launch {
            serviceState.flatMapLatest { service ->
                if (service == null) {
                    flowOf(null)
                } else {
                    combine(service.request, service.sessionState, service.output) { request, state, output ->
                        SessionSnapshot(request, state, output)
                    }
                }
            }.collect { snapshot -> onSession(snapshot) }
        }
    }

    /** Only the setup session concerns the wizard; shells and desktops pass by unnoticed. */
    private fun onSession(snapshot: SessionSnapshot?) {
        val request = snapshot?.request ?: return
        if (request.kind != SessionKind.BOOTSTRAP) return

        when (val state = snapshot.state) {
            is SessionState.RUNNING -> mutableUi.update {
                it.copy(step = SetupStep.BOOTSTRAPPING, progress = null, statusLine = null, console = snapshot.output)
            }
            SessionState.IDLE -> mutableUi.update {
                it.copy(step = SetupStep.NEEDS_BOOTSTRAP, progress = null, console = snapshot.output, statusLine = "Setup was stopped.")
            }
            is SessionState.EXITED -> finishBootstrap(state.exitCode, snapshot.output)
            is SessionState.KILLED_BY_OS -> fail(describeKill(state.signal), snapshot.output)
        }
    }

    private fun finishBootstrap(exitCode: Int, console: List<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            // The exit code alone is not trusted: the stamp is what the script writes last.
            val bootstrapped = exitCode == 0 && rootfs.isBootstrapped(mutableUi.value.backend)
            if (bootstrapped) {
                mutableUi.update {
                    it.copy(step = SetupStep.READY, console = console, error = null, statusLine = null, progress = null)
                }
            } else {
                fail("Setup exited with code $exitCode.", console)
            }
        }
    }

    private fun fail(message: String, console: List<String> = mutableUi.value.console) {
        mutableUi.update {
            it.copy(step = SetupStep.FAILED, error = message, console = console, progress = null, statusLine = null)
        }
    }
}

/** Why a session that is no longer running ended. Null while it is running or was stopped by the user. */
internal fun describeSessionEnd(state: SessionState): String? = when (state) {
    is SessionState.EXITED -> "The session ended with exit code ${state.exitCode}."
    is SessionState.KILLED_BY_OS -> describeKill(state.signal)
    SessionState.IDLE, is SessionState.RUNNING -> null
}

/** What a kill by signal means to the user. */
internal fun describeKill(signal: Int): String = if (signal == 9) {
    """
    Android killed the session with SIGKILL. On Android 12 and newer the phantom process killer limits how many processes an app may have; a desktop session easily runs past the limit.

    Turn it off under Developer options > "Disable child process restrictions", or from a computer:
    adb shell device_config put activity_manager max_phantom_processes 2147483647
    adb shell device_config set_sync_disabled_for_tests persistent
    adb shell settings put global settings_enable_monitor_phantom_procs false
    """.trimIndent()
} else {
    "The session was killed by signal $signal."
}

internal fun missingBinariesMessage(missing: List<String>): String =
    "The prebuilt PRoot executables are not in the APK: ${missing.joinToString()}. " +
        "Place them in app/src/main/jniLibs/arm64-v8a/ and rebuild; see the README there."

internal fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}
