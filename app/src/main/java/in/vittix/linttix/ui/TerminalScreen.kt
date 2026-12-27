package `in`.vittix.linttix.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import `in`.vittix.linttix.R
import `in`.vittix.linttix.core.DesktopBackend
import `in`.vittix.linttix.service.LinuxSessionService
import `in`.vittix.linttix.service.SessionKind
import `in`.vittix.linttix.service.SessionRequest
import `in`.vittix.linttix.service.SessionState

/** A key on the extra keys bar: what it shows, and what it sends. */
private class ExtraKey(val label: String, val bytes: String)

private val EXTRA_KEYS = listOf(
    ExtraKey("CTRL+C", "\u0003"),
    ExtraKey("CTRL+D", "\u0004"),
    ExtraKey("TAB", "\t"),
    ExtraKey("ESC", "\u001B"),
    ExtraKey("←", "\u001B[D"),
    ExtraKey("↑", "\u001B[A"),
    ExtraKey("↓", "\u001B[B"),
    ExtraKey("→", "\u001B[C"),
)

/**
 * The rootfs shell: session status, output, a command line and the keys a
 * soft keyboard does not have.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(
    service: LinuxSessionService?,
    backend: DesktopBackend,
    state: SessionState,
    request: SessionRequest?,
    output: List<String>,
    canLaunchDesktop: Boolean,
    onOpenDesktop: () -> Unit,
    onOpenSetup: () -> Unit,
) {
    var command by rememberSaveable { mutableStateOf("") }
    val running = state is SessionState.RUNNING

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.title_with_distro, stringResource(R.string.terminal_title), distroName())) }, actions = { HelpButton() }) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                // Without this the keyboard's height is added on top of the
                // navigation bar the scaffold already padded.
                .consumeWindowInsets(innerPadding)
                .imePadding(),
        ) {
            StatusHeader(
                state = state,
                request = request,
                canLaunchDesktop = canLaunchDesktop,
                onStop = { service?.stopSession() },
                onStartShell = { service?.start(LinuxSessionService.shellRequest(backend)) },
                onOpenDesktop = onOpenDesktop,
                onOpenSetup = onOpenSetup,
            )
            Output(output, Modifier.weight(1f))
            OutlinedTextField(
                value = command,
                onValueChange = { command = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                enabled = running,
                singleLine = true,
                placeholder = { Text(stringResource(R.string.terminal_command_hint)) },
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Send,
                ),
                keyboardActions = KeyboardActions(
                    onSend = {
                        // The PTY echoes the command back; only the line break has to be added.
                        service?.sendInput("$command\n")
                        command = ""
                    },
                ),
            )
            ExtraKeysBar(enabled = running, onKey = { service?.sendInput(it.bytes) })
        }
    }
}

@Composable
private fun StatusHeader(
    state: SessionState,
    request: SessionRequest?,
    canLaunchDesktop: Boolean,
    onStop: () -> Unit,
    onStartShell: () -> Unit,
    onOpenDesktop: () -> Unit,
    onOpenSetup: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            when (state) {
                is SessionState.RUNNING -> Text(
                    text = stringResource(sessionTitle(request?.kind), state.pid),
                    style = MaterialTheme.typography.bodyMedium,
                )
                SessionState.IDLE -> Text(
                    text = stringResource(R.string.status_idle),
                    style = MaterialTheme.typography.bodyMedium,
                )
                is SessionState.EXITED -> Text(
                    text = stringResource(R.string.status_exited, state.exitCode),
                    style = MaterialTheme.typography.bodyMedium,
                )
                is SessionState.KILLED_BY_OS -> {
                    Text(
                        text = stringResource(R.string.status_killed, state.signal),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Text(describeKill(state.signal), style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (state is SessionState.RUNNING) {
                    OutlinedButton(onClick = onStop) { Text(stringResource(R.string.stop)) }
                    if (request?.kind == SessionKind.DESKTOP && canLaunchDesktop) {
                        OutlinedButton(onClick = onOpenDesktop) { Text(stringResource(R.string.show_desktop)) }
                    }
                } else {
                    OutlinedButton(onClick = onStartShell) { Text(stringResource(R.string.start_shell)) }
                    if (canLaunchDesktop) {
                        OutlinedButton(onClick = onOpenDesktop) { Text(stringResource(R.string.launch_desktop)) }
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onOpenSetup) { Text(stringResource(R.string.setup_title)) }
            }
        }
    }
}

private fun sessionTitle(kind: SessionKind?): Int = when (kind) {
    SessionKind.SHELL -> R.string.status_shell_running
    SessionKind.DESKTOP -> R.string.status_desktop_running
    SessionKind.BOOTSTRAP -> R.string.status_setup_running
    null -> R.string.status_running
}

/** Monospace output, dark whatever the theme, following the bottom unless the user scrolled up. */
@Composable
private fun Output(lines: List<String>, modifier: Modifier) {
    val listState = rememberLazyListState()
    val following by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            last == null || last.index >= info.totalItemsCount - 1
        }
    }
    LaunchedEffect(lines) {
        if (following && lines.isNotEmpty()) listState.scrollToItem(lines.lastIndex)
    }
    Surface(modifier = modifier, color = TerminalColors.background, contentColor = TerminalColors.foreground) {
        SelectionContainer {
            LazyColumn(modifier = Modifier.fillMaxSize().padding(8.dp), state = listState) {
                items(count = lines.size) { index ->
                    Text(
                        lines[index],
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        softWrap = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun ExtraKeysBar(enabled: Boolean, onKey: (ExtraKey) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 4.dp),
        ) {
            for (key in EXTRA_KEYS) {
                TextButton(onClick = { onKey(key) }, enabled = enabled) {
                    Text(key.label, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

private object TerminalColors {
    val background = Color(0xFF101418)
    val foreground = Color(0xFFD6E2F0)
}
