// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/** A text that was copied at [copiedMs]. */
data class Clip(val text: String, val copiedMs: Long, val isPinned: Boolean = false)

/**
 * The texts that were copied lately. All but the pinned ones are forgotten after [LIFETIME_MS].
 *
 * No two of them are the same. The times are from a clock that never jumps.
 */
class ClipHistory {
    /** The pinned ones first, and the latest first among each. */
    var clips: List<Clip> = emptyList()
        private set

    /** When the next one has to be forgotten, or null if there is none. */
    val nextExpiryMs get() = clips.filter { !it.isPinned }.minOfOrNull { it.copiedMs + LIFETIME_MS }

    /** What [restorePinned] needs to bring the pinned ones back. */
    val storedPinned get() = clips.filter { it.isPinned }.joinToString("\n") { it.text.replace("\\", "\\\\").replace("\n", "\\n") }

    fun add(text: String, copiedMs: Long) {
        if (text.isBlank() || text.length > LONGEST) return
        put(Clip(text, copiedMs, isPinned = clips.any { it.text == text && it.isPinned }))
    }

    /** Pins [text], also if it was not remembered, or lets go of it, which leaves it here for a while. */
    fun setPinned(text: String, isPinned: Boolean, nowMs: Long) = put(Clip(text, nowMs, isPinned))

    fun remove(text: String) {
        clips = clips.filter { it.text != text }
    }

    fun removeUnpinned() {
        clips = clips.filter { it.isPinned }
    }

    fun expire(nowMs: Long) {
        clips = clips.filter { it.isPinned || nowMs - it.copiedMs < LIFETIME_MS }
    }

    /** Adds the pinned ones from [storedPinned]. */
    fun restorePinned(stored: String) {
        for (line in stored.split('\n').filter { it.isNotEmpty() }.reversed()) {
            put(Clip(ESCAPED.replace(line) { if (it.value == "\\n") "\n" else "\\" }, 0, isPinned = true))
        }
    }

    private fun put(clip: Clip) {
        val (pinned, others) = (listOf(clip) + clips.filter { it.text != clip.text }).partition { it.isPinned }
        clips = pinned + others.take(MOST)
    }

    companion object {
        const val LIFETIME_MS = 60 * 60 * 1000L

        /** How many are remembered apart from the pinned ones. */
        const val MOST = 20

        /** Longer texts are not remembered, because they would take too much memory. */
        const val LONGEST = 50_000
        private val ESCAPED = Regex("""\\\\|\\n""")
    }
}
