package `in`.vittix.linttix.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.InputDevice
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.termux.x11.LorieView
import com.termux.x11.XlorieServer
import `in`.vittix.linttix.R
import `in`.vittix.linttix.core.DesktopBackend
import `in`.vittix.linttix.core.Settings
import `in`.vittix.linttix.service.LinuxSessionService
import `in`.vittix.linttix.service.SessionKind
import `in`.vittix.linttix.service.SessionRequest
import `in`.vittix.linttix.service.SessionState
import kotlinx.coroutines.launch

/**
 * The XFCE desktop.
 *
 * In X11 mode the [LorieView] fills the screen and carries touch, mouse and
 * keyboard into the X server, with a key bar and a toolbar underneath. In VNC mode there is nothing to embed: the session is
 * started and the user is pointed at it with a VNC viewer.
 */
@Composable
fun DesktopScreen(
    service: LinuxSessionService?,
    backend: DesktopBackend,
    state: SessionState,
    request: SessionRequest?,
    onOpenTerminal: () -> Unit,
    onOpenSetup: () -> Unit,
) {
    var started by rememberSaveable { mutableStateOf(false) }
    val desktopRunning = state is SessionState.RUNNING && request?.kind == SessionKind.DESKTOP

    fun start() {
        started = true
        service?.start(LinuxSessionService.desktopRequest(backend))
    }

    // Opening the screen is the request to see the desktop: start it once per
    // visit. In X11 mode the service brings the X server up first.
    LaunchedEffect(service, backend, started) {
        if (!started && service != null && !desktopRunning) {
            start()
        }
    }

    // Leaving does not stop the desktop; the session service keeps it running.
    BackHandler(onBack = onOpenTerminal)

    if (backend == DesktopBackend.VNC) {
        VncPane(
            running = desktopRunning,
            endedMessage = desktopEndedMessage(state, request),
            port = 5900 + backend.display.removePrefix(":").toInt(),
            onStart = ::start,
            onStop = { service?.stopSession() },
            onOpenTerminal = onOpenTerminal,
            onOpenSetup = onOpenSetup,
        )
        return
    }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var lorieView by remember { mutableStateOf<LorieView?>(null) }
    val clipboardBridge = remember(lorieView) {
        lorieView?.let { LorieClipboardBridge(context, it) }
    }
    LifecycleResumeEffect(clipboardBridge) {
        clipboardBridge?.onResume(scope)
        onPauseOrDispose { clipboardBridge?.onStop() }
    }

    val settings = remember(context) { Settings(context) }
    var displayScale by remember { mutableStateOf(settings.readDisplayScale()) }
    var directTouch by remember { mutableStateOf(settings.readDirectTouch()) }
    LaunchedEffect(lorieView, displayScale) { lorieView?.setDisplayScale(displayScale) }

    var fullscreen by rememberSaveable { mutableStateOf(false) }
    Immersive(fullscreen)
    BackHandler(enabled = fullscreen) { fullscreen = false }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .imePadding(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            DesktopView(directTouch, onLorieView = { lorieView = it })
            if (fullscreen) {
                FilledTonalIconButton(
                    onClick = { fullscreen = false },
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).alpha(0.6f),
                ) {
                    Icon(ToolbarIcons.ExitFullscreen, stringResource(R.string.exit_fullscreen))
                }
            }
            val endedMessage = desktopEndedMessage(state, request)
            if (endedMessage != null) {
                MessageOverlay(
                    endedMessage,
                    action = {
                        OutlinedButton(onClick = ::start) { Text(stringResource(R.string.restart_desktop)) }
                        OutlinedButton(onClick = onOpenTerminal) { Text(stringResource(R.string.view_log)) }
                    },
                )
            }
        }
        if (!fullscreen) {
            Toolbar(
                view = lorieView,
                directTouch = directTouch,
                onToggleTouch = {
                    directTouch = !directTouch
                    settings.setDirectTouch(directTouch)
                },
                displayScale = displayScale,
                onNextScale = {
                    val scales = Settings.DISPLAY_SCALES
                    displayScale = scales[(scales.indexOf(displayScale) + 1) % scales.size]
                    settings.setDisplayScale(displayScale)
                },
                onFullscreen = { fullscreen = true },
                onStart = ::start,
                onStop = {
                    service?.stopSession()
                    onOpenTerminal()
                },
                onOpenTerminal = onOpenTerminal,
                onOpenSetup = onOpenSetup,
            )
        }
    }
}

/** Hides the status and navigation bars for as long as [enabled]. */
@Composable
private fun Immersive(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, enabled) {
        val window = (view.context as? Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        if (enabled && bars != null) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { if (enabled) bars?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

/** Why the desktop session is not on screen, or null if there is nothing to explain. */
@Composable
private fun desktopEndedMessage(state: SessionState, request: SessionRequest?): String? {
    if (request?.kind != SessionKind.DESKTOP) return null
    return when (state) {
        is SessionState.EXITED -> stringResource(R.string.status_exited, state.exitCode)
        is SessionState.KILLED_BY_OS -> describeKill(state.signal)
        else -> null
    }
}

/** The embedded X server, wired for touch and mouse. */
@Composable
private fun DesktopView(directTouch: Boolean, onLorieView: (LorieView) -> Unit) {
    var gestures by remember { mutableStateOf<DesktopGestures?>(null) }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            LorieView(context).also { view ->
                val input = DesktopGestures(view)
                gestures = input
                // Every touch belongs to the desktop; nothing behind it may react.
                view.setOnTouchListener { _, event -> input.onTouch(event) }
                view.setOnGenericMotionListener { _, event -> input.onGenericMotion(event) }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    // Touch events at display rate instead of batched.
                    view.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_POINTER)
                }
                view.isFocusableInTouchMode = true
                onLorieView(view)
            }
        },
        update = { view ->
            gestures?.directTouch = directTouch
            // A touchpad pointer can leave a zoomed picture; a finger cannot.
            view.setFollowPointer(!directTouch)
        },
    )
}

/** The key bar, and under it the floating toolbar. */
@Composable
private fun Toolbar(
    view: LorieView?,
    directTouch: Boolean,
    onToggleTouch: () -> Unit,
    displayScale: Int,
    onNextScale: () -> Unit,
    onFullscreen: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenSetup: () -> Unit,
) {
    var keysShown by rememberSaveable { mutableStateOf(true) }
    var confirmStop by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val settings = remember(context) { Settings(context) }
    var legacyDrawing by remember { mutableStateOf(settings.readLegacyDrawing()) }
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    // The X server cannot be restarted inside a running process.
    fun toggleLegacyDrawing() {
        legacyDrawing = !legacyDrawing
        settings.setLegacyDrawing(legacyDrawing)
        if (XlorieServer.isStarted && XlorieServer.legacyDrawing != legacyDrawing) {
            Toast.makeText(context, R.string.legacy_drawing_restart, Toast.LENGTH_LONG).show()
        }
    }

    Column(Modifier.fillMaxWidth().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (keysShown) Surface(color = MaterialTheme.colorScheme.surfaceVariant) { KeyBar(view) }
        DesktopToolbar(
            keyboardVisible = keyboardVisible,
            keysVisible = keysShown,
            directTouch = directTouch,
            systemName = distroName(),
            menu = listOf(
                MenuAction(stringResource(R.string.restart_desktop), onStart),
                MenuAction(stringResource(R.string.view_log), onOpenTerminal),
                MenuAction(stringResource(R.string.setup_title), onOpenSetup),
                MenuAction((if (legacyDrawing) "✓ " else "") + stringResource(R.string.legacy_drawing), ::toggleLegacyDrawing),
            ),
            onKeyboard = { view?.toggleKeyboardVisible() },
            onKeys = { keysShown = !keysShown },
            onTouchStyle = {
                Toast.makeText(context, if (directTouch) R.string.mode_touchpad else R.string.mode_touch, Toast.LENGTH_SHORT).show()
                onToggleTouch()
            },
            onZoom = {
                onNextScale()
                // The new size is not known here until the next composition.
                val scales = Settings.DISPLAY_SCALES
                val next = scales[(scales.indexOf(displayScale) + 1) % scales.size]
                Toast.makeText(context, context.getString(R.string.display_scale, next), Toast.LENGTH_SHORT).show()
            },
            onFullscreen = onFullscreen,
            onStop = { confirmStop = true },
            modifier = Modifier.padding(4.dp),
        )
    }
    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text(stringResource(R.string.stop_desktop_title)) },
            text = { Text(stringResource(R.string.stop_desktop_detail)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmStop = false
                    onStop()
                }) { Text(stringResource(R.string.stop)) }
            },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text(stringResource(R.string.setup_cancel_short)) } },
        )
    }
}

/** The VNC backend runs a server inside the rootfs; viewing it is up to a VNC client. */
@Composable
private fun VncPane(
    running: Boolean,
    endedMessage: String?,
    port: Int,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenSetup: () -> Unit,
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.title_with_distro, stringResource(R.string.vnc_title), distroName()),
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            text = when {
                running -> stringResource(R.string.vnc_running, port)
                endedMessage != null -> endedMessage
                else -> stringResource(R.string.vnc_idle)
            },
            style = MaterialTheme.typography.bodyLarge,
        )
        Button(onClick = { openVncViewer(context, port) }, enabled = running) {
            Text(stringResource(R.string.vnc_open_viewer))
        }
        if (running) {
            OutlinedButton(onClick = onStop) { Text(stringResource(R.string.stop)) }
        } else {
            OutlinedButton(onClick = onStart) { Text(stringResource(R.string.restart_desktop)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onOpenTerminal) { Text(stringResource(R.string.view_log)) }
            TextButton(onClick = onOpenSetup) { Text(stringResource(R.string.setup_title)) }
            HelpButton()
        }
    }
}

/** Hands `vnc://127.0.0.1:<port>` to whichever app handles VNC links, if there is one. */
private fun openVncViewer(context: Context, port: Int) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("vnc://127.0.0.1:$port"))
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, R.string.vnc_no_viewer, Toast.LENGTH_LONG).show()
    }
}

@Composable
private fun MessageOverlay(message: String, action: (@Composable () -> Unit)? = null) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceVariant,
            tonalElevation = 4.dp,
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(message, style = MaterialTheme.typography.bodyLarge)
                action?.invoke()
            }
        }
    }
}
