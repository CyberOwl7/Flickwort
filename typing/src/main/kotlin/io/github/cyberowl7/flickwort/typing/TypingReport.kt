// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/**
 * What went wrong while the user typed, and how often. It has single words, but nothing about where or when they were
 * written.
 *
 * @param stored what [toString] returned the last time
 * @param today the day on which a new report begins, in days since 1970
 */
class TypingReport(stored: String = "", today: Long = 0) : Reporter {
    enum class Kind {
        /** Flickwort corrected a word that was right. */
        UNDONE,

        /** Flickwort made the wrong word of a glide. */
        GLIDED,

        /** The user fixed another word by hand. */
        FIXED,
    }

    /** The user replaced [wrong] with [right] this many [times]. */
    data class Change(val wrong: String, val right: String, val times: Int)

    /** The changes of each kind, with the latest last. */
    private val changes = Kind.entries.associateWith { LinkedHashMap<Pair<String, String>, Change>() }

    /** How often there was a change of each kind, also of those that are not listed. */
    private val totals = Kind.entries.associateWithTo(HashMap()) { 0 }

    /** The day on which this report began, in days since 1970. */
    var since = today
        private set
    var words = 0
        private set
    var glides = 0
        private set
    var corrections = 0
        private set

    val isEmpty get() = words == 0 && totals.values.all { it == 0 }

    init {
        for (line in stored.lineSequence()) {
            val parts = line.split('\t')
            val number = parts.last().toIntOrNull()?.takeIf { it >= 0 } ?: continue
            val kind = Kind.entries.find { it.name == parts[0] }
            when {
                kind != null && parts.size == 2 -> totals[kind] = number
                kind != null && parts.size == 4 -> put(kind, Change(parts[1], parts[2], number))
                parts.size != 2 -> continue
                parts[0] == SINCE -> since = number.toLong()
                parts[0] == WORDS -> words = number
                parts[0] == GLIDES -> glides = number
                parts[0] == CORRECTIONS -> corrections = number
            }
        }
    }

    /** How often there was a change of this [kind]. */
    fun total(kind: Kind) = totals.getValue(kind)

    /** The changes of this [kind], with the most frequent and then the latest first. */
    fun changes(kind: Kind) = changes.getValue(kind).values.reversed().sortedByDescending { it.times }

    override fun onWord(isGlided: Boolean) {
        words++
        if (isGlided) glides++
    }

    override fun onCorrection() {
        corrections++
    }

    override fun onUndone(typed: String, correction: String) = add(Kind.UNDONE, correction, typed)

    override fun onFixed(old: String, new: String, isGlided: Boolean) = add(if (isGlided) Kind.GLIDED else Kind.FIXED, old, new)

    private fun add(kind: Kind, wrong: String, right: String) {
        totals[kind] = total(kind) + 1
        if (!isStorable(wrong) || !isStorable(right)) return
        val all = changes.getValue(kind)
        val old = all.remove(keyOf(wrong, right))
        if (all.size >= MOST) all.remove(all.entries.minBy { it.value.times }.key) // the oldest of the rarest
        put(kind, Change(wrong, right, (old?.times ?: 0) + 1))
    }

    private fun put(kind: Kind, change: Change) {
        changes.getValue(kind)[keyOf(change.wrong, change.right)] = change
    }

    /** Takes [change] off the list. */
    fun remove(kind: Kind, change: Change) {
        changes.getValue(kind).remove(keyOf(change.wrong, change.right))
    }

    /** Takes everything with one of [words] off the lists. Returns whether there was anything. */
    fun forget(words: Collection<String>): Boolean {
        val forgotten = words.mapTo(HashSet()) { it.lowercase() }
        val hasAny = { change: Change ->
            "${change.wrong} ${change.right}".lowercase().split(' ').any { it in forgotten }
        }
        return changes.values.map { it.values.removeAll(hasAny) }.any { it }
    }

    override fun toString() = buildString {
        for ((name, number) in listOf(SINCE to since, WORDS to words, GLIDES to glides, CORRECTIONS to corrections)) {
            append("$name\t$number\n")
        }
        for ((kind, total) in totals.toSortedMap()) append("$kind\t$total\n")
        for ((kind, all) in changes) for (change in all.values) append("$kind\t${change.wrong}\t${change.right}\t${change.times}\n")
    }

    private companion object {
        const val SINCE = "since"
        const val WORDS = "words"
        const val GLIDES = "glides"
        const val CORRECTIONS = "corrections"

        /** How many different changes to keep of each kind. */
        const val MOST = 100
        const val LONGEST = 40

        /** Capitals only matter if they are all that was changed. */
        fun keyOf(wrong: String, right: String) =
            if (wrong.equals(right, ignoreCase = true)) wrong to right else wrong.lowercase() to right.lowercase()

        /** One word, or two with the space between them. Numbers and codes could be secrets. */
        fun isStorable(text: String) = text.length <= LONGEST && text.split(' ').let { words ->
            words.size <= 2 && words.all { word -> word.any { it.isLetter() } && word.all { it.isLetter() || it == '\'' || it == '’' } }
        }
    }
}
