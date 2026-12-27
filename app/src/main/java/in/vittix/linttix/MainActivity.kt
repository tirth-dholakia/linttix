package `in`.vittix.linttix

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import `in`.vittix.linttix.core.RootfsManager
import `in`.vittix.linttix.core.Settings
import `in`.vittix.linttix.service.LinuxSessionService
import `in`.vittix.linttix.service.SessionRequest
import `in`.vittix.linttix.service.SessionState
import `in`.vittix.linttix.ui.DesktopScreen
import `in`.vittix.linttix.ui.SetupViewModel
import `in`.vittix.linttix.ui.SetupWizardScreen
import `in`.vittix.linttix.ui.TerminalScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Hosts the three screens: setup wizard, terminal and desktop. The session
 * service outlives any one of them; the activity only binds to it.
 */
class MainActivity : ComponentActivity() {
    private val serviceState = MutableStateFlow<LinuxSessionService?>(null)
    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            serviceState.value = (binder as? LinuxSessionService.LocalBinder)?.service
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceState.value = null
        }
    }

    private val requestNotificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        // Nothing follows from the answer: the session runs with or without
        // the notification being visible.
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val settings = Settings(applicationContext)
        val rootfs = RootfsManager(applicationContext)
        setContent {
            LinttixTheme {
                LinttixApp(serviceFlow = serviceState, settings = settings, rootfs = rootfs)
            }
        }
        askForNotificationPermission()
    }

    override fun onStart() {
        super.onStart()
        // Started, not only bound, so that a running session survives the app going off screen.
        LinuxSessionService.start(this)
        bound = bindService(Intent(this, LinuxSessionService::class.java), connection, Context.BIND_AUTO_CREATE)
    }

    override fun onDestroy() {
        if (bound) {
            unbindService(connection)
            bound = false
        }
        // With nothing running, an idle foreground service has no reason to outlive the app.
        val service = serviceState.value
        if (isFinishing && service?.sessionState?.value !is SessionState.RUNNING) {
            stopService(Intent(this, LinuxSessionService::class.java))
        }
        serviceState.value = null
        super.onDestroy()
    }

    private fun askForNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

private enum class Screen { SETUP, TERMINAL, DESKTOP }

@Composable
private fun LinttixApp(serviceFlow: StateFlow<LinuxSessionService?>, settings: Settings, rootfs: RootfsManager) {
    val service by serviceFlow.collectAsStateWithLifecycle()
    val backend by settings.backend.collectAsStateWithLifecycle()

    // Before the service connects, and after it is gone, the session is simply idle.
    val idleSession = remember { MutableStateFlow<SessionState>(SessionState.IDLE) }
    val noOutput = remember { MutableStateFlow<List<String>>(emptyList()) }
    val noRequest = remember { MutableStateFlow<SessionRequest?>(null) }

    val sessionState by (service?.sessionState ?: idleSession).collectAsStateWithLifecycle()
    val output by (service?.output ?: noOutput).collectAsStateWithLifecycle()
    val request by (service?.request ?: noRequest).collectAsStateWithLifecycle()

    var screenName by rememberSaveable { mutableStateOf<String?>(null) }

    // Re-checked whenever a session ends or the screen changes: setup changes the answer.
    val canLaunchDesktop = remember(backend, sessionState, request, screenName) { rootfs.isBootstrapped(backend) }

    val screen = screenName?.let { saved -> Screen.entries.firstOrNull { it.name == saved } }
        ?: if (canLaunchDesktop) Screen.TERMINAL else Screen.SETUP

    when (screen) {
        Screen.SETUP -> {
            // Scoped to the activity, so the wizard keeps its state across screens.
            val application = LocalContext.current.applicationContext as Application
            val setupViewModel: SetupViewModel = viewModel(key = "setup") { SetupViewModel(application) }
            SetupWizardScreen(
                service = service,
                viewModel = setupViewModel,
                onOpenTerminal = { screenName = Screen.TERMINAL.name },
                onLaunchDesktop = { screenName = Screen.DESKTOP.name },
            )
        }
        Screen.TERMINAL -> TerminalScreen(
            service = service,
            backend = backend,
            state = sessionState,
            request = request,
            output = output,
            canLaunchDesktop = canLaunchDesktop,
            onOpenDesktop = { screenName = Screen.DESKTOP.name },
            onOpenSetup = { screenName = Screen.SETUP.name },
        )
        Screen.DESKTOP -> DesktopScreen(
            service = service,
            backend = backend,
            state = sessionState,
            request = request,
            onOpenTerminal = { screenName = Screen.TERMINAL.name },
            onOpenSetup = { screenName = Screen.SETUP.name },
        )
    }
}

@Composable
private fun LinttixTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colorScheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}
