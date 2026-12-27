package `in`.vittix.linttix.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import `in`.vittix.linttix.core.Settings

/** Which system this screen is showing. It only changes on the setup screen, so reading once is enough. */
@Composable
fun distroName(): String {
    val context = LocalContext.current
    return remember(context) { Settings(context).readDistro().label }
}
