package `in`.vittix.linttix.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.IBinder
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.termux.x11.XkbExtractor
import com.termux.x11.XlorieServer
import `in`.vittix.linttix.MainActivity
import `in`.vittix.linttix.R
import `in`.vittix.linttix.core.DesktopBackend
import `in`.vittix.linttix.core.PhoneStorage
import `in`.vittix.linttix.core.ProotCommandBuilder
import `in`.vittix.linttix.core.PtyBridge
import `in`.vittix.linttix.core.PtySession
import `in`.vittix.linttix.core.RootfsManager
import `in`.vittix.linttix.core.Settings
import `in`.vittix.linttix.core.TerminalLineBuffer
import java.io.IOException
import java.io.InputStreamReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What a session is for. Decides the notification text and how the UI treats it. */
enum class SessionKind { SHELL, DESKTOP, BOOTSTRAP }

data class SessionRequest(
    val kind: SessionKind,
    /** The guest's argv, `argv[0]` first. */
    val command: List<String>,
    val environment: Map<String, String> = emptyMap(),
    val cwd: String = "/root",
    /** Value of `DISPLAY` inside the guest; see [DesktopBackend.display]. */
    val display: String = DesktopBackend.X11.display,
)

sealed interface SessionState {
    /** No session: never started, ended, or stopped by the user. */
    data object IDLE : SessionState

    data class RUNNING(val pid: Int, val kind: SessionKind) : SessionState

    data class EXITED(val exitCode: Int) : SessionState

    /**
     * Killed by a signal from outside the session. Android's phantom process
     * killer reports [signal] 9 (`SIGKILL`).
     */
    data class KILLED_BY_OS(val signal: Int) : SessionState
}

/**
 * Runs one guest command at a time on a pseudo-terminal, in the foreground so
 * Android lets it live while the app is off screen.
 *
 * The notification's Stop action is the one control that works from outside
 * the app. Nothing is sticky: if the OS reclaims the service the session is
 * gone, and the user starts a new one.
 */
class LinuxSessionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // Lazy: a service has no context until after its constructor has run.
    private val proot by lazy { ProotCommandBuilder(this) }
    private val rootfs by lazy { RootfsManager(this) }
    private val lines = TerminalLineBuffer(MAX_OUTPUT_LINES)

    private var session: PtySession? = null
    private var pending: SessionRequest? = null
    private var audio: AudioBridge? = null

    /** A desktop session waiting for the X server, before it has a process. */
    private var preparing: Job? = null

    @Volatile
    private var stopRequested = false

    private val outputFlow = MutableStateFlow<List<String>>(emptyList())

    /** Plain-text terminal output of the current or last session, oldest first. */
    val output: StateFlow<List<String>> = outputFlow.asStateFlow()

    private val sessionFlow = MutableStateFlow<SessionState>(SessionState.IDLE)
    val sessionState: StateFlow<SessionState> = sessionFlow.asStateFlow()

    private val requestFlow = MutableStateFlow<SessionRequest?>(null)

    /** The request behind the current or most recent session, or null before the first. */
    val request: StateFlow<SessionRequest?> = requestFlow.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder = LocalBinder()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopSession()
            else -> promoteToForeground()
        }
        return START_NOT_STICKY
    }

    /**
     * Runs [request] in the rootfs. A session already running is stopped and
     * [request] takes its place once it is gone.
     *
     * An X11 desktop first waits for the embedded X server, so it starts after
     * this returns; a failure then shows in [output] and [sessionState].
     *
     * Returns false, with the reason recorded in [output], if the session
     * could not be created.
     */
    fun start(request: SessionRequest): Boolean {
        session?.let {
            // stopSession() drops whatever was queued, so queue afterwards.
            stopSession()
            pending = request
            return true
        }

        if (preparing != null) {
            // Asked again while the X server is still coming up.
            if (request == requestFlow.value) return true
            preparing?.cancel()
            preparing = null
        }

        if (request.kind == SessionKind.DESKTOP && request.display == DesktopBackend.X11.display) {
            startWithXServer(request)
            return true
        }
        return spawn(request)
    }

    /** Brings up the embedded X server, then runs [request] against it. */
    private fun startWithXServer(request: SessionRequest) {
        requestFlow.value = request
        sessionFlow.value = SessionState.IDLE
        synchronized(lines) {
            lines.clear()
            lines.feed("linttix: starting the X server\n")
        }
        publish()

        preparing = scope.launch(Dispatchers.Main) {
            val error = withContext(Dispatchers.IO) { startXServer() }
            preparing = null
            if (error == null) spawn(request) else fail(request, error)
            if (session == null) leaveForeground()
        }
        promoteToForeground()
    }

    /** Returns why the X server is not available, or null once it takes clients. */
    private suspend fun startXServer(): String? {
        try {
            proot.prepare()
            val xkbDir = XkbExtractor.extract(this)
            val legacyDrawing = Settings(this).readLegacyDrawing()
            if (!XlorieServer.start(proot.sharedTmpDir, xkbDir, legacyDrawing)) {
                return "the X server did not start; see logcat"
            }
        } catch (e: IOException) {
            return "could not prepare the X server: ${e.message}"
        } catch (e: ErrnoException) {
            return "could not prepare the X server: ${e.message}"
        }
        val ready = withTimeoutOrNull(X_SERVER_TIMEOUT_MS) {
            while (!XlorieServer.isReady) delay(X_SERVER_POLL_MS)
            true
        }
        return if (ready == true) null else "the X server did not become ready; see logcat"
    }

    private fun spawn(request: SessionRequest): Boolean {
        val command = try {
            val storageDir = PhoneStorage.directory(this)
            if (storageDir != null) PhoneStorage.link(rootfs.rootfsDir)
            proot.build(
                rootfsDir = rootfs.rootfsDir,
                command = request.command,
                environment = request.environment,
                cwd = request.cwd,
                display = request.display,
                storageDir = storageDir,
            )
        } catch (e: Exception) {
            fail(request, e.message ?: e.toString())
            return false
        }

        val started = try {
            PtyBridge.createSubprocess(
                command.executable,
                command.hostCwd,
                command.args.toTypedArray(),
                command.envEntries(),
                DEFAULT_ROWS,
                DEFAULT_COLUMNS,
            )
        } catch (e: IOException) {
            fail(request, "could not start ${command.executable}: ${e.message}")
            return false
        }

        val newSession = PtySession(started[1], started[0])
        session = newSession
        stopRequested = false
        requestFlow.value = request

        synchronized(lines) {
            lines.clear()
            lines.feed("linttix: $ ${request.command.joinToString(" ")}\n")
        }
        publish()
        sessionFlow.value = SessionState.RUNNING(newSession.pid, request.kind)
        promoteToForeground()

        if (request.kind == SessionKind.DESKTOP) audio = AudioBridge().also { it.start() }
        scope.launch { supervise(newSession) }
        return true
    }

    /** Stops the running session, and anything queued to replace it. From the notification or the UI. */
    fun stopSession() {
        pending = null
        preparing?.let {
            it.cancel()
            preparing = null
            scope.launch { leaveForeground() }
        }
        val running = session ?: return
        stopRequested = true
        // TERM gives the guest a chance to clean up; KILL makes sure of it.
        running.signal(OsConstants.SIGTERM)
        scope.launch {
            delay(STOP_GRACE_MS)
            if (session === running) running.signal(OsConstants.SIGKILL)
        }
    }

    fun sendInput(text: String) {
        val running = session ?: return
        scope.launch(Dispatchers.IO) {
            try {
                running.write(text.toByteArray())
            } catch (e: IOException) {
                Log.d(TAG, "input dropped, the session is gone: ${e.message}")
            }
        }
    }

    fun resize(rows: Int, columns: Int) {
        session?.resize(rows, columns)
    }

    fun clearOutput() {
        synchronized(lines) { lines.clear() }
        publish()
    }

    override fun onDestroy() {
        session?.let {
            it.signal(OsConstants.SIGKILL)
            it.close()
        }
        audio?.stop()
        scope.cancel()
        super.onDestroy()
    }

    inner class LocalBinder : Binder() {
        val service: LinuxSessionService get() = this@LinuxSessionService
    }

    /**
     * Reads the PTY until the child ends, then clears up whatever it left
     * behind. The child leads its own process group, so one signal to the
     * group reaches the whole guest tree.
     */
    private suspend fun CoroutineScope.supervise(running: PtySession) {
        val pump = launch(Dispatchers.IO) { pumpOutput(running) }

        val exit = withContext(Dispatchers.IO) { running.waitFor() }

        // The child is gone. Reap its session even if the service is being
        // torn down at this very moment, or the terminal and its processes leak.
        withContext(NonCancellable) {
            // Anything still holding the terminal is an orphan: let it exit
            // on its own for a moment, then make sure of it.
            withTimeoutOrNull(ORPHAN_GRACE_MS) { pump.join() }
            running.signal(OsConstants.SIGKILL)
            withTimeoutOrNull(ORPHAN_GRACE_MS) { pump.join() }
            pump.cancel()
            running.close()
            publish()

            audio?.stop()
            audio = null
            session = null
            sessionFlow.value = when {
                stopRequested -> SessionState.IDLE
                exit == PtyBridge.WAIT_FAILED -> SessionState.EXITED(-1)
                exit < 0 -> SessionState.KILLED_BY_OS(-exit)
                else -> SessionState.EXITED(exit)
            }
        }

        val next = pending
        if (next != null) {
            pending = null
            start(next)
        } else {
            leaveForeground()
        }
    }

    /** Blocks on the PTY; throttles how often the snapshot is published. */
    private fun pumpOutput(running: PtySession) {
        val reader = InputStreamReader(running.output, Charsets.UTF_8)
        val chunk = CharArray(OUTPUT_CHUNK_CHARS)
        var lastPublish = System.nanoTime()
        try {
            while (true) {
                val count = reader.read(chunk)
                if (count < 0) break
                synchronized(lines) { lines.feed(chunk, count) }
                val now = System.nanoTime()
                if (now - lastPublish < PUBLISH_INTERVAL_NS) continue
                publish()
                lastPublish = now
            }
        } catch (e: IOException) {
            // EIO once the slave side is closed: the normal way a PTY ends.
        } finally {
            publish()
        }
    }

    private fun publish() {
        outputFlow.value = synchronized(lines) { lines.lines }
    }

    /** Records why a session could not start, where the terminal shows it. */
    private fun fail(request: SessionRequest, reason: String) {
        synchronized(lines) {
            lines.clear()
            lines.feed("linttix: $reason\n")
        }
        publish()
        requestFlow.value = request
        sessionFlow.value = SessionState.EXITED(START_FAILURE_EXIT_CODE)
    }

    // ---- Foreground bookkeeping --------------------------------------------------------

    private fun promoteToForeground() {
        scope.launch(Dispatchers.Main) {
            ServiceCompat.startForeground(
                this@LinuxSessionService,
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        }
    }

    private suspend fun leaveForeground() {
        withContext(Dispatchers.Main) {
            ServiceCompat.stopForeground(this@LinuxSessionService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun buildNotification(): Notification {
        val running = requestFlow.value?.takeIf { session != null || preparing != null }
        val text = getString(if (running != null) running.kind.titleRes else R.string.notification_idle)

        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        if (running != null) {
            val stop = PendingIntent.getService(
                this,
                1,
                Intent(this, LinuxSessionService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, getString(R.string.notification_stop), stop)
        }
        return builder.build()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply { setShowBadge(false) }
        manager.createNotificationChannel(channel)
    }

    companion object {
        /** Notification action that stops the running session. */
        const val ACTION_STOP = "in.vittix.linttix.action.STOP_SESSION"

        /** Exit code reported for a session that could not be created. */
        const val START_FAILURE_EXIT_CODE = 127

        private const val TAG = "LinuxSessionService"
        private const val CHANNEL_ID = "linux_session"
        private const val NOTIFICATION_ID = 1
        private const val MAX_OUTPUT_LINES = TerminalLineBuffer.DEFAULT_MAX_LINES
        private const val OUTPUT_CHUNK_CHARS = 4096
        private const val DEFAULT_ROWS = 24
        private const val DEFAULT_COLUMNS = 80
        private const val PUBLISH_INTERVAL_NS = 33_000_000L
        private const val STOP_GRACE_MS = 3_000L
        private const val ORPHAN_GRACE_MS = 1_000L
        private const val X_SERVER_TIMEOUT_MS = 15_000L
        private const val X_SERVER_POLL_MS = 50L

        private val SessionKind.titleRes: Int
            get() = when (this) {
                SessionKind.SHELL -> R.string.notification_shell
                SessionKind.DESKTOP -> R.string.notification_desktop
                SessionKind.BOOTSTRAP -> R.string.notification_setup
            }

        /** Starts the service in the foreground. Safe to call while it is already running. */
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, LinuxSessionService::class.java))
        }

        /** A login shell in the rootfs. */
        fun shellRequest(backend: DesktopBackend): SessionRequest = SessionRequest(
            kind = SessionKind.SHELL,
            // Alpine has no bash until the setup has installed it.
            command = listOf("/bin/sh", "-c", "if [ -x /bin/bash ]; then export SHELL=/bin/bash; exec /bin/bash --login; fi; exec /bin/sh -l"),
            display = backend.display,
        )

        /** The XFCE session, through `start-desktop`, which the bootstrap script wrote for [backend]. */
        fun desktopRequest(backend: DesktopBackend): SessionRequest = SessionRequest(
            kind = SessionKind.DESKTOP,
            command = listOf("/${RootfsManager.START_DESKTOP}", backend.mode),
            display = backend.display,
        )
    }
}
