// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import io.github.cyberowl7.flickwort.typing.Shortcut
import io.github.cyberowl7.flickwort.typing.Shortcuts

/** The user's shortcuts, kept up to date. */
@Composable
fun shortcutsOf(memory: ShortcutMemory): List<Shortcut> {
    var all by remember {
        memory.load()
        mutableStateOf(memory.all)
    }
    DisposableEffect(memory) {
        val update = { all = memory.all }
        memory.listen(update)
        onDispose { memory.stopListening(update) }
    }
    return all
}

/** Shows the user's shortcuts, to add more, change them or delete them. */
@Composable
fun ShortcutsPage(memory: ShortcutMemory, onBack: () -> Unit) = SettingsPage(stringResource(R.string.shortcuts), onBack) {
    val shortcuts = shortcutsOf(memory)

    /** The name of the one that is being changed, an empty text for a new one, or null. */
    var edited by rememberSaveable { mutableStateOf<String?>(null) }

    Note(stringResource(R.string.shortcuts_detail))
    Button(onClick = { edited = "" }, enabled = memory.isLoaded) { Text(stringResource(R.string.shortcut_add)) }
    if (shortcuts.isNotEmpty()) {
        Group {
            for (shortcut in shortcuts) key(shortcut.name) { ShortcutRow(shortcut) { edited = shortcut.name } }
        }
        TryIt()
    }
    Note(stringResource(R.string.shortcuts_privacy))

    edited?.let { name -> ShortcutDialog(memory, memory[name]) { edited = null } }
}

@Composable
private fun ShortcutRow(shortcut: Shortcut, onClick: () -> Unit) = Column(
    Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
) {
    Text(shortcut.name, style = MaterialTheme.typography.bodyLarge)
    Text(
        shortcut.text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodyMedium,
    )
}

/** Changes the shortcut [old], or adds one if that is null. */
@Composable
private fun ShortcutDialog(memory: ShortcutMemory, old: Shortcut?, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(old?.name.orEmpty()) }
    var text by rememberSaveable { mutableStateOf(old?.text.orEmpty()) }
    val isTaken = memory[name].let { it != null && it.name != old?.name }
    val isWrong = name.length > 1 && !Shortcuts.isName(name)
    AlertDialog(
        onDismissRequest = onDismiss,
        // a tap next to it should not throw away a long text
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(if (old == null) R.string.shortcut_new else R.string.shortcut_change)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.trim() },
                    label = { Text(stringResource(R.string.shortcut_name)) },
                    supportingText = {
                        Text(
                            when {
                                isTaken -> stringResource(R.string.shortcut_taken)
                                else -> stringResource(R.string.shortcut_name_detail, Shortcuts.LONGEST_NAME)
                            },
                        )
                    },
                    isError = isTaken || isWrong,
                    // a shortcut is no word, so nothing may correct it
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done, // going to the next field could leave it without the keyboard
                    ),
                    singleLine = true,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(Shortcuts.LONGEST_TEXT) },
                    label = { Text(stringResource(R.string.shortcut_text)) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    minLines = 2,
                    maxLines = 6,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    memory.put(name, text, old?.name)
                    onDismiss()
                },
                enabled = Shortcuts.isName(name) && !isTaken && text.isNotBlank(),
            ) { Text(stringResource(R.string.shortcut_save)) }
        },
        dismissButton = {
            Row {
                if (old != null) {
                    TextButton(
                        onClick = {
                            memory.remove(old.name)
                            onDismiss()
                        },
                    ) { Text(stringResource(R.string.shortcut_delete)) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}
