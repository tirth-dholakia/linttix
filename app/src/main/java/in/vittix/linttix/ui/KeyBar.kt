/*
 * Adapted from AVNC (https://github.com/gujjwal00/avnc),
 * Copyright (c) 2021-2025 Gaurav Ujjwal.
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package `in`.vittix.linttix.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.termux.x11.LorieView
import com.termux.x11.input.InputStub
import `in`.vittix.linttix.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private class Key(val label: String, val code: Int, val modifier: Boolean = false)

private enum class Held { ONCE, LOCKED }

private fun mod(label: String, code: Int) = Key(label, code, modifier = true)

/** AVNC's layout, two keys to a column, followed by the less used ones. */
private val COLUMNS: List<List<Key>> = listOf(
    listOf(Key("Esc", InputStub.KEY_ESC), mod("Super", InputStub.KEY_LEFTMETA)),
    listOf(Key("Tab", InputStub.KEY_TAB), mod("Ctrl", InputStub.KEY_LEFTCTRL)),
    listOf(mod("Shift", InputStub.KEY_LEFTSHIFT), mod("Alt", InputStub.KEY_LEFTALT)),
    listOf(Key("Home", InputStub.KEY_HOME), Key("←", InputStub.KEY_LEFT)),
    listOf(Key("↑", InputStub.KEY_UP), Key("↓", InputStub.KEY_DOWN)),
    listOf(Key("End", InputStub.KEY_END), Key("→", InputStub.KEY_RIGHT)),
    listOf(Key("PgUp", InputStub.KEY_PAGEUP), Key("PgDn", InputStub.KEY_PAGEDOWN)),
    listOf(Key("Ins", 110), Key("Del", InputStub.KEY_DELETE)),
) +
    // evdev numbers F11 and F12 apart from the first ten.
    ((59..68) + 87 + 88).mapIndexed { index, code -> Key("F${index + 1}", code) }.chunked(2)

private const val KEY_TAP_MS = 40L
private const val REPEAT_DELAY_MS = 400L
private const val REPEAT_EVERY_MS = 60L

/**
 * The keys a phone keyboard lacks. A modifier tapped applies to the next key
 * typed; long pressed, it stays down until tapped again. Other keys repeat
 * while held. The last column of the bar is a box to type or paste into.
 */
@Composable
fun KeyBar(view: LorieView?) {
    val held = remember(view) { mutableStateMapOf<Int, Held>() }
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }

    fun release(code: Int) {
        held.remove(code)
        view?.sendKeyEvent(0, code, false)
    }

    // Typing lets one-shot modifiers go; leaving lets go of all of them.
    DisposableEffect(view) {
        view?.setOnTypedListener { held.filterValues { it == Held.ONCE }.keys.toList().forEach(::release) }
        onDispose {
            view?.setOnTypedListener(null)
            held.keys.toList().forEach(::release)
        }
    }

    fun press(key: Key, lock: Boolean) {
        if (held.containsKey(key.code)) {
            release(key.code)
        } else {
            view?.sendKeyEvent(0, key.code, true)
            held[key.code] = if (lock) Held.LOCKED else Held.ONCE
        }
    }

    fun tap(code: Int) {
        view?.sendKeyEvent(0, code, true)
        scope.launch {
            delay(KEY_TAP_MS)
            view?.sendKeyEvent(0, code, false)
        }
    }

    Column {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            for (column in COLUMNS) {
                Column {
                    for (key in column) {
                        KeyCap(
                            key.label,
                            held = held[key.code],
                            modifier = if (key.modifier) {
                                Modifier.pointerInput(view) {
                                    detectTapGestures(onTap = { press(key, false) }, onLongPress = { press(key, true) })
                                }
                            } else {
                                repeating { tap(key.code) }
                            },
                        )
                    }
                }
            }
        }
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            placeholder = { Text(stringResource(R.string.key_text_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(
                onSend = {
                    if (text.isEmpty()) tap(InputStub.KEY_ENTER) else view?.sendTextEvent(text.toByteArray())
                    text = ""
                },
            ),
            trailingIcon = {
                TextButton(onClick = { tap(InputStub.KEY_ENTER) }) { Text("↵") }
            },
        )
    }
}

/** Acts on touch down, and again and again for as long as the finger stays. */
@Composable
private fun repeating(action: () -> Unit): Modifier {
    val current by rememberUpdatedState(action)
    val scope = rememberCoroutineScope()
    return Modifier.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val repeat = scope.launch {
                delay(REPEAT_DELAY_MS)
                while (true) {
                    current()
                    delay(REPEAT_EVERY_MS)
                }
            }
            // Cancelled when the row is scrolled instead: then nothing is typed.
            val up = waitForUpOrCancellation()
            val repeated = up != null && up.uptimeMillis - down.uptimeMillis > REPEAT_DELAY_MS
            repeat.cancel()
            if (up != null && !repeated) current()
        }
    }
}

@Composable
private fun KeyCap(label: String, held: Held?, modifier: Modifier) {
    val colours = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 52.dp, minHeight = 36.dp)
            .background(if (held != null) colours.primary else colours.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (held == Held.LOCKED) "$label •" else label,
            color = if (held != null) colours.onPrimary else colours.onSurfaceVariant,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
    }
}
