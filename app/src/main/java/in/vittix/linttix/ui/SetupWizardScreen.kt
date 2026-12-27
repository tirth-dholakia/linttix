package `in`.vittix.linttix.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import `in`.vittix.linttix.R
import `in`.vittix.linttix.core.DesktopBackend
import `in`.vittix.linttix.service.LinuxSessionService

/**
 * Welcome screen through to a working desktop: pick a backend, download the
 * rootfs, watch the setup run, launch.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupWizardScreen(
    service: LinuxSessionService?,
    viewModel: SetupViewModel,
    onOpenTerminal: () -> Unit,
    onLaunchDesktop: () -> Unit,
) {
    LaunchedEffect(service) {
        viewModel.attach(service)
        viewModel.onShown()
    }
    val state by viewModel.ui.collectAsStateWithLifecycle()

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.setup_title)) }) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (state.step) {
                SetupStep.CHOOSE_BACKEND, SetupStep.NEEDS_BOOTSTRAP -> {
                    Text(stringResource(R.string.setup_welcome), style = MaterialTheme.typography.titleMedium)
                    BackendSelector(selected = state.backend, onSelect = viewModel::selectBackend)
                    if (state.missingBinaries.isNotEmpty()) {
                        ErrorCard(missingBinariesMessage(state.missingBinaries))
                    }
                    if (state.step == SetupStep.CHOOSE_BACKEND) {
                        Button(onClick = viewModel::startInstall, enabled = state.missingBinaries.isEmpty()) {
                            Text(stringResource(R.string.setup_download))
                        }
                    } else {
                        Button(
                            onClick = viewModel::startBootstrap,
                            enabled = state.missingBinaries.isEmpty(),
                        ) {
                            Text(stringResource(R.string.setup_run_bootstrap, state.backend.title()))
                        }
                    }
                    OutlinedButton(onClick = onOpenTerminal) { Text(stringResource(R.string.open_terminal)) }
                }

                SetupStep.DOWNLOADING, SetupStep.VERIFYING, SetupStep.EXTRACTING, SetupStep.BOOTSTRAPPING -> {
                    StepProgress(state)
                    if (state.step == SetupStep.BOOTSTRAPPING) {
                        Console(state.console, Modifier.weight(1f))
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                }

                SetupStep.READY -> {
                    Text(stringResource(R.string.setup_done), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.setup_done_detail, state.backend.title()))
                    Spacer(Modifier.weight(1f))
                    Button(onClick = onLaunchDesktop) { Text(stringResource(R.string.launch_desktop)) }
                    OutlinedButton(onClick = onOpenTerminal) { Text(stringResource(R.string.open_terminal)) }
                }

                SetupStep.FAILED -> {
                    ErrorCard(state.error ?: stringResource(R.string.setup_failed))
                    if (state.console.isNotEmpty()) {
                        Console(state.console, Modifier.weight(1f))
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    Button(onClick = viewModel::retry) { Text(stringResource(R.string.retry)) }
                    OutlinedButton(onClick = onOpenTerminal) { Text(stringResource(R.string.open_terminal)) }
                }
            }
        }
    }
}

@Composable
private fun DesktopBackend.title(): String = stringResource(
    if (this == DesktopBackend.X11) R.string.backend_x11 else R.string.backend_vnc,
)

@Composable
private fun BackendSelector(selected: DesktopBackend, onSelect: (DesktopBackend) -> Unit) {
    Column {
        for (backend in DesktopBackend.entries) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(
                        selected = backend == selected,
                        role = Role.RadioButton,
                        onClick = { onSelect(backend) },
                    )
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = backend == selected, onClick = null)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(backend.title(), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        stringResource(
                            if (backend == DesktopBackend.X11) R.string.backend_x11_detail else R.string.backend_vnc_detail,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun StepProgress(state: SetupUiState) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val progress = state.progress
        if (progress != null) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        } else {
            CircularProgressIndicator()
        }
        Text(
            when (state.step) {
                SetupStep.DOWNLOADING -> stringResource(R.string.setup_downloading)
                SetupStep.VERIFYING -> stringResource(R.string.setup_verifying)
                SetupStep.EXTRACTING -> stringResource(R.string.setup_extracting)
                else -> stringResource(R.string.setup_bootstrapping)
            },
            style = MaterialTheme.typography.titleMedium,
        )
        val statusLine = state.statusLine
        if (!statusLine.isNullOrEmpty()) {
            Text(statusLine, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ErrorCard(message: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        SelectionContainer {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.setup_failed), style = MaterialTheme.typography.titleSmall)
                HorizontalDivider()
                Text(message, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** Monospace log of the setup session, kept scrolled to the bottom. */
@Composable
internal fun Console(lines: List<String>, modifier: Modifier = Modifier) {
    val listState = rememberLazyListState()
    // A fresh session clears the list; an empty one must not scroll.
    // Keyed on the list, not its size: that stops changing once the buffer is full.
    LaunchedEffect(lines) {
        if (lines.isNotEmpty()) listState.scrollToItem(lines.lastIndex)
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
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
