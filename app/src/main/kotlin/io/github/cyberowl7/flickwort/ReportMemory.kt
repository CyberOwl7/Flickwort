// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.annotation.SuppressLint
import android.content.Context
import io.github.cyberowl7.flickwort.typing.Reporter
import io.github.cyberowl7.flickwort.typing.TypingReport
import java.time.LocalDate

/**
 * Keeps the typing report on the phone, for the keyboard and the settings screen. Only for the main thread.
 *
 * It shows single words that the user wrote, so it is only kept if they want that, and backups never have it, see
 * data_extraction_rules.xml.
 */
class ReportMemory private constructor(context: Context) : Reporter {
    private val preferences = Preferences(context)
    private val stored = StoredText(context, "typing_report.txt")
    private val listeners = mutableSetOf<() -> Unit>()
    private var isStored = true

    /** Null as long as it can't be read, which it can't be before the phone was unlocked once. */
    private var report: TypingReport? = null

    /** Reads the report if that is possible by now. */
    fun load() {
        if (report != null) return
        report = TypingReport(stored.read() ?: return, today())
        listeners.forEach { it() }
    }

    /** Returns the report as it is now, or null if that is unknown. */
    fun copy() = report?.let { TypingReport(it.toString()) }

    override fun onWord(isGlided: Boolean) = add { it.onWord(isGlided) }

    override fun onCorrection() = add { it.onCorrection() }

    override fun onUndone(typed: String, correction: String) = add { it.onUndone(typed, correction) }

    override fun onFixed(old: String, new: String, isGlided: Boolean) = add { it.onFixed(old, new, isGlided) }

    /** Something comes with every word, so it is only stored with [store]. */
    private fun add(change: (TypingReport) -> Unit) {
        if (!preferences.keepsReport) return // the user may have turned it off since the text field was opened
        change(report ?: return)
        isStored = false
    }

    /** Stores what is new. */
    fun store() {
        if (isStored) return
        isStored = true
        stored.write(report.toString())
        listeners.forEach { it() }
    }

    fun remove(kind: TypingReport.Kind, change: TypingReport.Change) {
        report?.remove(kind, change) ?: return
        storeNow()
    }

    /** Takes everything with one of [words] out of the lists. */
    fun forget(words: Collection<String>) {
        load()
        if (report?.forget(words) == true) storeNow()
    }

    /** Begins a new report. Nothing is left of the old one. */
    fun startOver() {
        if (report == null) return
        report = TypingReport(today = today())
        storeNow()
    }

    private fun storeNow() {
        isStored = false
        store()
    }

    /** Calls [listener] whenever the [report] changes, until [stopListening]. */
    fun listen(listener: () -> Unit) {
        listeners += listener
    }

    fun stopListening(listener: () -> Unit) {
        listeners -= listener
    }

    companion object {
        private fun today() = LocalDate.now().toEpochDay()

        @SuppressLint("StaticFieldLeak") // it is the application's context
        private var shared: ReportMemory? = null

        fun of(context: Context) = shared ?: ReportMemory(context.applicationContext).also { shared = it }
    }
}
