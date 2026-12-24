// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.IOException

/** Turns corrections on and off, and shows what Tapling has learned. */
@Composable
fun CorrectionSettings(preferences: Preferences, memory: WordMemory) {
    var corrects by remember { mutableStateOf(preferences.corrects) }
    var showsWords by rememberSaveable { mutableStateOf(false) }
    Column {
        SwitchRow(stringResource(R.string.correct), corrects, style = MaterialTheme.typography.titleMedium) {
            corrects = it
            preferences.corrects = it
        }
        Text(stringResource(R.string.correct_detail), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { showsWords = true }) { Text(stringResource(R.string.learned_words)) }
    }
    if (showsWords) LearnedWordsDialog(memory) { showsWords = false }
}

@Composable
private fun LearnedWordsDialog(memory: WordMemory, onClose: () -> Unit) {
    var words by remember {
        memory.load()
        mutableStateOf(memory.words)
    }
    DisposableEffect(memory) {
        val update = { words = memory.words }
        memory.listen(update)
        onDispose { memory.stopListening(update) }
    }
    var asksToForgetAll by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val saver = rememberLauncherForActivityResult(CreateDocument("text/plain")) { file: Uri? ->
        if (file == null) return@rememberLauncherForActivityResult
        val text = memory.words.joinToString("") { "$it\n" }
        try {
            val stream = context.contentResolver.openOutputStream(file, "wt") ?: throw IOException("no stream")
            stream.use { it.write(text.encodeToByteArray()) }
        } catch (_: IOException) {
            Toast.makeText(context, R.string.learned_words_not_saved, Toast.LENGTH_LONG).show()
        }
    }

    if (asksToForgetAll) {
        AlertDialog(
            onDismissRequest = { asksToForgetAll = false },
            confirmButton = {
                TextButton(onClick = {
                    memory.forgetAll()
                    asksToForgetAll = false
                }) { Text(stringResource(R.string.learned_words_forget_all)) }
            },
            dismissButton = {
                TextButton(onClick = { asksToForgetAll = false }) { Text(stringResource(R.string.cancel)) }
            },
            text = { Text(stringResource(R.string.learned_words_forget_all_question)) },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
        title = { Text(stringResource(R.string.learned_words)) },
        text = {
            if (words.isEmpty()) Text(stringResource(R.string.learned_words_none))
            else Column {
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(words, key = { it }) { word ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(word, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            IconButton(onClick = { memory.forget(word) }) {
                                Icon(painterResource(R.drawable.ic_remove), stringResource(R.string.learned_words_forget, word))
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { runCatching { saver.launch("tapling-words.txt") } }) {
                        Text(stringResource(R.string.learned_words_save))
                    }
                    TextButton(onClick = { asksToForgetAll = true }) {
                        Text(stringResource(R.string.learned_words_forget_all))
                    }
                }
            }
        },
    )
}
