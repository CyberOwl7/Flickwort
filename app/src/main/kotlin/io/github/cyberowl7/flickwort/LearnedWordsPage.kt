// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.IOException

/** The words in [memory], kept up to date. */
@Composable
fun learnedWords(memory: WordMemory): List<String> {
    var words by remember {
        memory.load()
        mutableStateOf(memory.words)
    }
    DisposableEffect(memory) {
        val update = { words = memory.words }
        memory.listen(update)
        onDispose { memory.stopListening(update) }
    }
    return words
}

/** Shows what Flickwort has learned, to save it or to forget it. */
@Composable
fun LearnedWordsPage(memory: WordMemory, onBack: () -> Unit) = SettingsPage(stringResource(R.string.learned_words), onBack) {
    val words = learnedWords(memory)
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

    Note(stringResource(if (words.isEmpty()) R.string.learned_words_none else R.string.learned_words_detail))
    if (words.isNotEmpty()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { runCatching { saver.launch("flickwort-words.txt") } }) {
                Text(stringResource(R.string.learned_words_save))
            }
            TextButton(onClick = { asksToForgetAll = true }) {
                Text(stringResource(R.string.learned_words_forget_all))
            }
        }
        Group {
            for (word in words) key(word) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(word, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    IconButton(onClick = { memory.forget(word) }) {
                        Icon(painterResource(R.drawable.ic_remove), stringResource(R.string.learned_words_forget, word))
                    }
                }
            }
        }
    }

    if (asksToForgetAll) {
        ForgetDialog(stringResource(R.string.learned_words_forget_all_question), { asksToForgetAll = false }, memory::forgetAll)
    }
}

/** Asks a [question] before something is forgotten for good. */
@Composable
fun ForgetDialog(question: String, onDismiss: () -> Unit, onForget: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    confirmButton = {
        TextButton(onClick = {
            onForget()
            onDismiss()
        }) { Text(stringResource(R.string.learned_words_forget_all)) }
    },
    dismissButton = {
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
    },
    text = { Text(question) },
)
