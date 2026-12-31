// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri

/** Lets the user choose who translates, and give Flickwort the key for it. */
@Composable
fun TranslationServices(preferences: Preferences) {
    val keys = TranslationKeys.of(LocalContext.current)
    var chosen by remember { mutableStateOf(OnlineService.entries.find { it.name == preferences.translationService && keys[it] != null }) }
    var edited by rememberSaveable { mutableStateOf<OnlineService?>(null) }
    val choose = { service: OnlineService? ->
        chosen = service
        preferences.translatesOnline = true
        preferences.translationService = service?.name
    }
    Group(stringResource(R.string.translator)) {
        ChoiceRow(stringResource(R.string.translate_on_phone), stringResource(R.string.translate_on_phone_detail), chosen == null) { choose(null) }
        for (service in OnlineService.entries) {
            val detail = if (keys[service] == null) stringResource(service.offer) else stringResource(R.string.translate_key_saved)
            ChoiceRow(service.title, detail, chosen == service) {
                if (chosen == service || keys[service] == null) edited = service else choose(service)
            }
        }
    }
    Note(stringResource(R.string.translator_detail))

    edited?.let { service ->
        AccessDialog(service, keys[service], onDismiss = { edited = null }) { access ->
            keys.set(service, access)
            edited = null
            if (access != null) choose(service) else if (chosen == service) choose(null)
        }
    }
}

/** What it costs. */
private val OnlineService.offer
    get() = when (this) {
        OnlineService.DEEPL -> R.string.translate_deepl
        OnlineService.MICROSOFT -> R.string.translate_microsoft
        OnlineService.GOOGLE -> R.string.translate_google
        OnlineService.LIBRE_TRANSLATE -> R.string.translate_libre
    }

@Composable
private fun ChoiceRow(title: String, detail: String, isChosen: Boolean, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(isChosen, role = Role.RadioButton, onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
    horizontalArrangement = Arrangement.spacedBy(16.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    RadioButton(isChosen, onClick = null)
    RowText(title, detail, Modifier.weight(1f))
}

/** Asks for what [service] needs. It is given to [onSave], or null if the user wants it to be forgotten. */
@Composable
private fun AccessDialog(service: OnlineService, old: Access?, onDismiss: () -> Unit, onSave: (Access?) -> Unit) {
    val context = LocalContext.current
    // not saved when the screen turns, because Android would keep the key
    var key by remember { mutableStateOf(old?.key.orEmpty()) }
    var region by remember { mutableStateOf(old?.region.orEmpty()) }
    var address by remember { mutableStateOf(old?.address.orEmpty()) }
    val hasAddress = service == OnlineService.LIBRE_TRANSLATE
    val readAddress = OnlineService.addressOf(address)
    val access = Access(key.trim(), region.trim().lowercase().replace(" ", ""), if (hasAddress) readAddress.orEmpty() else "")
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(service.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.translate_key_detail, service.title))
                if (hasAddress) {
                    Field(address, R.string.translate_address, KeyboardType.Uri, R.string.translate_address_detail, address.isNotBlank() && readAddress == null) {
                        address = it
                    }
                }
                Field(key, if (hasAddress) R.string.translate_key_optional else R.string.translate_key, KeyboardType.Password) { key = it }
                if (service == OnlineService.MICROSOFT) {
                    Field(region, R.string.translate_region, KeyboardType.Uri, R.string.translate_region_detail) { region = it }
                }
                TextButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, service.page.toUri())) } }) {
                    Text(stringResource(if (hasAddress) R.string.translate_libre_page else R.string.translate_get_key))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(access) }, enabled = service.accepts(access)) { Text(stringResource(R.string.shortcut_save)) }
        },
        dismissButton = {
            Row {
                if (old != null) TextButton(onClick = { onSave(null) }) { Text(stringResource(R.string.translate_forget_key)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

@Composable
private fun Field(value: String, label: Int, type: KeyboardType, detail: Int? = null, isError: Boolean = false, onChange: (String) -> Unit) = OutlinedTextField(
    value = value,
    onValueChange = onChange,
    label = { Text(stringResource(label)) },
    supportingText = detail?.let { { Text(stringResource(it)) } },
    isError = isError,
    visualTransformation = if (type == KeyboardType.Password) PasswordVisualTransformation() else VisualTransformation.None,
    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = type, imeAction = ImeAction.Done),
    singleLine = true,
)
