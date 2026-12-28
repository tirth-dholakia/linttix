package `in`.vittix.linttix.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import `in`.vittix.linttix.R

private val TOPICS = listOf(
    R.string.help_start_title to R.string.help_start_body,
    R.string.help_touch_title to R.string.help_touch_body,
    R.string.help_keys_title to R.string.help_keys_body,
    R.string.help_apps_title to R.string.help_apps_body,
    R.string.help_files_title to R.string.help_files_body,
    R.string.help_sound_title to R.string.help_sound_body,
    R.string.help_trouble_title to R.string.help_trouble_body,
    R.string.help_about_title to R.string.help_about_body,
)

/** Opens the user guide over whatever screen it is on. */
@Composable
fun HelpButton() {
    var shown by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { shown = true }) { Text(stringResource(R.string.help)) }
    if (shown) HelpDialog(onClose = { shown = false })
}

/** The user guide, over the whole screen. */
@Composable
fun HelpDialog(onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        HelpGuide(onClose = onClose)
    }
}

/** One topic open at a time, so the list of them stays in view. */
@Composable
private fun HelpGuide(onClose: () -> Unit) {
    var open by rememberSaveable { mutableStateOf(0) }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.help), style = MaterialTheme.typography.headlineSmall)
                TextButton(onClick = onClose) { Text(stringResource(R.string.help_close)) }
            }
            Column(Modifier.verticalScroll(rememberScrollState())) {
                TOPICS.forEachIndexed { index, (title, body) ->
                    Text(
                        stringResource(title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { open = if (open == index) -1 else index }
                            .padding(vertical = 16.dp),
                    )
                    if (open == index) {
                        Text(stringResource(body), modifier = Modifier.padding(bottom = 16.dp))
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}
