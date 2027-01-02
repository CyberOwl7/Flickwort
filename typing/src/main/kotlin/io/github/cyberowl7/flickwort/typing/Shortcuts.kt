// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/** The user types [name] to get [text]. */
data class Shortcut(val name: String, val text: String)

/**
 * The user's own shortcuts. No two have the same name, and capitals make no difference in names.
 *
 * @param stored what [toString] returned the last time
 */
class Shortcuts(stored: String = "") {
    private val byName = LinkedHashMap<String, Shortcut>()

    init {
        for (line in stored.lineSequence()) {
            val (name, text) = line.split('\t', limit = 2).takeIf { it.size == 2 } ?: continue
            put(name, text.fromStoredLine())
        }
    }

    /** In alphabetical order. */
    val all get() = byName.values.sortedBy { it.name.lowercase() }

    /** Returns the shortcut with this [name], in any case. */
    operator fun get(name: String): Shortcut? = byName[name.lowercase()]

    /**
     * Adds a shortcut, or changes the one with this [name].
     *
     * @param old the name that it had before, if that may be different
     * @return whether it can be one, see [isName]
     */
    fun put(name: String, text: String, old: String? = null): Boolean {
        val clean = text.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (!isName(name) || clean.isEmpty() || clean.length > LONGEST_TEXT) return false
        old?.let(::remove)
        byName[name.lowercase()] = Shortcut(name, clean)
        return true
    }

    fun remove(name: String) {
        byName.remove(name.lowercase())
    }

    /**
     * Returns the text for what was [typed], or null if that is no shortcut. It begins with a capital if [typed] does,
     * unless that would spoil something like an email address.
     */
    fun expand(typed: String): String? {
        val text = get(typed)?.text ?: return null
        val first = text.takeWhile { !it.isWhitespace() }.trimEnd('.', ',', '!', '?', ':', ';')
        val isPlainWord = first.isNotEmpty() && first.all { it.isLowerCase() || it == '\'' || it == '’' }
        val cased = if (typed.first().isUpperCase() && isPlainWord) text.replaceFirstChar { it.toCapital() } else text
        return cased.takeIf { it != typed }
    }

    override fun toString() = byName.values.joinToString("") { "${it.name}\t${it.text.toStoredLine()}\n" }

    companion object {
        const val LONGEST_NAME = 20
        const val LONGEST_TEXT = 2000

        /** Whether [name] is typed as one word. A single letter would get in the way too often. */
        fun isName(name: String) = name.length in 2..LONGEST_NAME && name.all { it.isLetterOrDigit() }
    }
}
