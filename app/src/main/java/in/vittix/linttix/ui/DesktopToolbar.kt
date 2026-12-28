package `in`.vittix.linttix.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import `in`.vittix.linttix.R

/** An entry of the toolbar's More menu. */
class MenuAction(val label: String, val onClick: () -> Unit)

/**
 * The floating toolbar of the desktop, in the style of Drishti VNC's session
 * toolbar: round icon buttons, a More menu and a way to stop. It wraps to a
 * second row rather than shrinking its buttons.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DesktopToolbar(
    keyboardVisible: Boolean,
    keysVisible: Boolean,
    directTouch: Boolean,
    systemName: String,
    menu: List<MenuAction>,
    onKeyboard: () -> Unit,
    onKeys: () -> Unit,
    onTouchStyle: () -> Unit,
    onZoom: () -> Unit,
    onFullscreen: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuShown by remember { mutableStateOf(false) }
    var helpShown by rememberSaveable { mutableStateOf(false) }
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 6.dp,
    ) {
        FlowRow(
            modifier = Modifier.padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
        ) {
            ToggleControl(ToolbarIcons.Keyboard, R.string.key_keyboard, keyboardVisible, onKeyboard)
            ToggleControl(ToolbarIcons.ExtraKeys, R.string.key_bar, keysVisible, onKeys)
            Control(
                if (directTouch) ToolbarIcons.Touch else ToolbarIcons.Mouse,
                if (directTouch) R.string.mode_touch else R.string.mode_touchpad,
                onTouchStyle,
            )
            Control(ToolbarIcons.ActualSize, R.string.zoom, onZoom)
            Control(ToolbarIcons.Fullscreen, R.string.fullscreen, onFullscreen)
            VerticalDivider(Modifier.align(Alignment.CenterVertically).padding(horizontal = 2.dp).height(24.dp))
            Box {
                Control(ToolbarIcons.More, R.string.menu, { menuShown = true })
                DropdownMenu(expanded = menuShown, onDismissRequest = { menuShown = false }) {
                    Text(
                        systemName,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                    for (action in menu + MenuAction(stringResource(R.string.help)) { helpShown = true }) {
                        DropdownMenuItem(
                            text = { Text(action.label) },
                            onClick = {
                                menuShown = false
                                action.onClick()
                            },
                        )
                    }
                }
            }
            Control(ToolbarIcons.Disconnect, R.string.stop, onStop, tint = MaterialTheme.colorScheme.error)
        }
    }
    if (helpShown) HelpDialog(onClose = { helpShown = false })
}

@Composable
private fun Control(icon: ImageVector, @StringRes description: Int, onClick: () -> Unit, tint: Color? = null) {
    IconButton(onClick = onClick) {
        Icon(icon, stringResource(description), tint = tint ?: MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ToggleControl(icon: ImageVector, @StringRes description: Int, checked: Boolean, onClick: () -> Unit) {
    FilledIconToggleButton(checked = checked, onCheckedChange = { onClick() }, shape = CircleShape) {
        Icon(icon, stringResource(description))
    }
}
