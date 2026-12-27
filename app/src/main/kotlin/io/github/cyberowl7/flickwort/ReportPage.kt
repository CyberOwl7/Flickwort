// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.cyberowl7.flickwort.typing.TypingReport
import io.github.cyberowl7.flickwort.typing.TypingReport.Change
import io.github.cyberowl7.flickwort.typing.TypingReport.Kind
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@get:StringRes
private val Kind.title get() = when (this) {
    Kind.UNDONE -> R.string.report_undone
    Kind.GLIDED -> R.string.report_glided
    Kind.FIXED -> R.string.report_fixed
}

/** One line of numbers in the report, with more about it. */
private class Numbers(val title: String, val detail: String)

private fun numbersOf(report: TypingReport, context: Context): List<Numbers> {
    val resources = context.resources
    return listOf(
        Numbers(
            resources.getQuantityString(R.plurals.report_words, report.words, report.words),
            context.getString(R.string.report_words_glided, report.glides),
        ),
        Numbers(
            resources.getQuantityString(R.plurals.report_corrections, report.corrections, report.corrections),
            context.getString(R.string.report_corrections_undone, report.total(Kind.UNDONE)),
        ),
        Numbers(
            context.getString(R.string.report_by_hand),
            context.getString(R.string.report_by_hand_detail, report.total(Kind.GLIDED), report.total(Kind.FIXED)),
        ),
    )
}

private fun sinceOf(report: TypingReport, context: Context): String {
    val format = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(context.resources.configuration.locales[0])
    return context.getString(R.string.report_since, format.format(LocalDate.ofEpochDay(report.since)))
}

/** The whole report to share. It has nothing that the page doesn't show. */
private fun textOf(report: TypingReport, context: Context) = buildString {
    appendLine(context.getString(R.string.report_shared_title, BuildConfig.VERSION_NAME))
    appendLine(sinceOf(report, context))
    for (numbers in numbersOf(report, context)) appendLine("${numbers.title}: ${numbers.detail}")
    for (kind in Kind.entries) {
        val changes = report.changes(kind).ifEmpty { continue }
        appendLine()
        appendLine(context.getString(kind.title))
        for (change in changes) {
            append(context.getString(R.string.report_change, change.wrong, change.right))
            appendLine(if (change.times > 1) " (${change.times})" else "")
        }
    }
}

/** Shows what Flickwort got wrong for the user, if they want that to be written down. */
@Composable
fun ReportPage(preferences: Preferences, memory: ReportMemory, onBack: () -> Unit) =
    SettingsPage(stringResource(R.string.report), onBack) {
        val context = LocalContext.current
        var isOn by remember { mutableStateOf(preferences.keepsReport) }
        var asksToDelete by rememberSaveable { mutableStateOf(false) }
        val report = reportOf(memory)?.takeIf { !it.isEmpty }

        Group {
            SwitchRow(stringResource(R.string.report_keep), isOn, stringResource(R.string.report_keep_detail)) {
                isOn = it
                preferences.keepsReport = it
            }
        }
        Note(stringResource(R.string.report_privacy))
        if (report == null) {
            if (isOn) Note(stringResource(R.string.report_empty))
            return@SettingsPage
        }
        Group(sinceOf(report, context)) {
            for (numbers in numbersOf(report, context)) {
                RowText(numbers.title, numbers.detail, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp))
            }
        }
        for (kind in Kind.entries) {
            val changes = report.changes(kind).ifEmpty { continue }
            Group(stringResource(kind.title)) {
                for (change in changes) key(change.wrong, change.right) { ChangeRow(change) { memory.remove(kind, change) } }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { share(textOf(report, context), context) }) { Text(stringResource(R.string.report_share)) }
            TextButton(onClick = { asksToDelete = true }) { Text(stringResource(R.string.report_delete)) }
        }
        Note(stringResource(R.string.report_share_detail))

        if (asksToDelete) {
            ForgetDialog(
                stringResource(R.string.report_delete_question),
                onDismiss = { asksToDelete = false },
                confirm = stringResource(R.string.report_delete),
                onForget = memory::startOver,
            )
        }
    }

@Composable
private fun ChangeRow(change: Change, onRemove: () -> Unit) {
    val text = stringResource(R.string.report_change, change.wrong, change.right)
    val times = if (change.times > 1) pluralStringResource(R.plurals.report_times, change.times, change.times) else null
    WordRow(text, stringResource(R.string.report_remove, text), times, onRemove)
}

/** A copy of the report in [memory], kept up to date. */
@Composable
fun reportOf(memory: ReportMemory): TypingReport? {
    var report by remember {
        memory.load()
        mutableStateOf(memory.copy())
    }
    DisposableEffect(memory) {
        val update = { report = memory.copy() }
        memory.listen(update)
        onDispose { memory.stopListening(update) }
    }
    return report
}

/** Lets the user choose an app to send [text] with. */
private fun share(text: String, context: Context) {
    val sending = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(sending, null))
}
