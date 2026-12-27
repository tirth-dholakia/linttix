package `in`.vittix.linttix.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import `in`.vittix.linttix.R
import `in`.vittix.linttix.core.DesktopBackend
import `in`.vittix.linttix.core.Distro
import `in`.vittix.linttix.core.PhoneStorage
import `in`.vittix.linttix.core.SetupProblem
import `in`.vittix.linttix.core.SetupProgress
import `in`.vittix.linttix.core.SetupStage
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
        topBar = { TopAppBar(title = { Text(stringResource(R.string.setup_title)) }, actions = { HelpButton() }) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (!state.isBusy) DistroSelector(state, viewModel::selectDistro)
            when (state.step) {
                SetupStep.CHOOSE_BACKEND, SetupStep.NEEDS_BOOTSTRAP -> {
                    Text(stringResource(R.string.setup_welcome), style = MaterialTheme.typography.titleMedium)
                    BackendSelector(selected = state.backend, onSelect = viewModel::selectBackend)
                    Text(stringResource(R.string.setup_requirements), style = MaterialTheme.typography.bodyMedium)
                    state.statusLine?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    if (state.lowStorage) {
                        Text(stringResource(R.string.setup_low_storage), color = MaterialTheme.colorScheme.error)
                    }
                    if (state.missingBinaries.isNotEmpty()) {
                        ErrorCard(missingBinariesMessage(state.missingBinaries))
                    }
                    if (state.step == SetupStep.CHOOSE_BACKEND) {
                        Button(onClick = viewModel::startInstall, enabled = state.missingBinaries.isEmpty()) {
                            Text(stringResource(R.string.setup_download, state.distro.label))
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
                    KeepScreenOn()
                    StepProgress(state)
                    Text(
                        stringResource(R.string.setup_keep_open),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Details(state.console, Modifier.weight(1f))
                    OutlinedButton(onClick = viewModel::cancel) { Text(stringResource(R.string.setup_cancel)) }
                }

                SetupStep.READY -> {
                    Text(stringResource(R.string.setup_done), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.setup_done_detail, state.backend.title()))
                    Spacer(Modifier.weight(1f))
                    Button(onClick = onLaunchDesktop, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.launch_desktop))
                    }
                    OutlinedButton(onClick = onOpenTerminal) { Text(stringResource(R.string.open_terminal)) }
                    TextButton(onClick = viewModel::startBootstrap) { Text(stringResource(R.string.setup_repair)) }
                    StorageAccess()
                }

                SetupStep.FAILED -> {
                    val advice = when (state.problem) {
                        SetupProblem.NETWORK -> stringResource(R.string.setup_problem_network)
                        SetupProblem.STORAGE -> stringResource(R.string.setup_problem_storage)
                        null -> null
                    }
                    ErrorCard(listOfNotNull(advice, state.error).joinToString("\n\n").ifEmpty { stringResource(R.string.setup_failed) })
                    Details(state.console, Modifier.weight(1f))
                    Button(onClick = viewModel::retry, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.retry)) }
                    OutlinedButton(onClick = onOpenTerminal) { Text(stringResource(R.string.open_terminal)) }
                }
            }
        }
    }
}

/** Offers to show the phone's files inside Debian. */
@Composable
private fun StorageAccess() {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(PhoneStorage.hasAccess(context)) }
    // Android 11 and newer grant this on a settings page, so look again on the way back.
    LifecycleResumeEffect(Unit) {
        granted = PhoneStorage.hasAccess(context)
        onPauseOrDispose {}
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    if (granted) {
        Text(stringResource(R.string.storage_granted), style = MaterialTheme.typography.bodyMedium)
    } else {
        OutlinedButton(
            onClick = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val app = Uri.fromParts("package", context.packageName, null)
                    context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, app))
                } else {
                    request.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
            },
        ) { Text(stringResource(R.string.storage_allow)) }
    }
}

/** A long setup stalls if the phone goes to sleep. */
@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

/** The raw output, for whoever wants it; takes [modifier]'s space either way. */
@Composable
private fun Details(console: List<String>, modifier: Modifier = Modifier) {
    var shown by rememberSaveable { mutableStateOf(false) }
    Column(modifier) {
        if (console.isNotEmpty()) {
            TextButton(onClick = { shown = !shown }) {
                Text(stringResource(if (shown) R.string.setup_hide_details else R.string.setup_show_details))
            }
            if (shown) Console(SetupProgress.readable(console), Modifier.weight(1f))
        }
    }
}

/** One chip per system; a tick marks those already downloaded. */
@Composable
private fun DistroSelector(state: SetupUiState, onSelect: (Distro) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (distro in Distro.entries) {
            FilterChip(
                selected = distro == state.distro,
                onClick = { onSelect(distro) },
                label = { Text(if (distro in state.installed) "${distro.label} ✓" else distro.label) },
            )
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

/** One bar for the whole setup, and the steps with the current one marked. */
@Composable
private fun StepProgress(state: SetupUiState) {
    val progress = state.progress
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.setup_percent, (progress.fraction * 100).toInt()),
            style = MaterialTheme.typography.headlineMedium,
        )
        LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth())
        for (stage in SetupStage.entries) {
            val current = stage == progress.stage
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                    when {
                        current -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        stage < progress.stage -> Text("✓", color = MaterialTheme.colorScheme.primary)
                        else -> Text("○", color = MaterialTheme.colorScheme.outline)
                    }
                }
                Text(
                    stringResource(stage.label),
                    modifier = Modifier.padding(start = 12.dp),
                    style = if (current) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                )
            }
        }
        // Always one line, so that the layout does not jump as it changes.
        Text(
            (if (state.step == SetupStep.BOOTSTRAPPING) progress.detail else state.statusLine).orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val SetupStage.label: Int
    get() = when (this) {
        SetupStage.DOWNLOAD -> R.string.setup_downloading
        SetupStage.UNPACK -> R.string.setup_extracting
        SetupStage.PACKAGE_LISTS -> R.string.setup_lists
        SetupStage.FETCH_PACKAGES -> R.string.setup_fetching
        SetupStage.INSTALL_PACKAGES -> R.string.setup_bootstrapping
        SetupStage.FINISH -> R.string.setup_finishing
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
