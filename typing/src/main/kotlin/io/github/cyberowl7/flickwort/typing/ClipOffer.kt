// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/** Decides whether the text that was copied last is offered above the keys. The times are from the clock on the wall. */
class ClipOffer {
    private var closedMs: Long? = null

    /** Whether to offer the text that was copied at [copiedMs]. */
    fun isOpen(copiedMs: Long, nowMs: Long) = copiedMs != closedMs && timeLeft(copiedMs, nowMs) > 0

    fun timeLeft(copiedMs: Long, nowMs: Long): Long {
        val age = nowMs - copiedMs
        // the clock can have been set back since, and then nobody knows how old the text is
        return if (age < -CLOCK_SLACK_MS) 0 else LIFETIME_MS - age.coerceAtLeast(0)
    }

    /** Stops offering the text that was copied at [copiedMs]. The same text can be copied again. */
    fun close(copiedMs: Long) {
        closedMs = copiedMs
    }

    companion object {
        /** Long enough to find the right chat, and too short to be in the way for long. */
        const val LIFETIME_MS = 5 * 60 * 1000L
        private const val CLOCK_SLACK_MS = 1000L

        /** How much of the text before the cursor is needed for [fits]. */
        const val COMPARED = 200

        /**
         * Whether it makes sense to paste [text].
         *
         * @param page the first page of the text field, which tells what goes in there
         * @param before the text before the cursor, at least the last [COMPARED] characters
         * @param isKeyPresses whether the app takes lines as commands, like a terminal
         */
        fun fits(text: String, page: Page, before: String, isKeyPresses: Boolean): Boolean {
            if (page != Page.LETTERS && (text.none { it.isDigit() } || text.any { it.isLetter() })) return false
            // the user should see that there is more than one line before a terminal runs them
            if (isKeyPresses && '\n' in text.trimEnd()) return false
            // it was copied right here, or has just been pasted with the menu of the app
            return !before.endsWith(text.takeLast(COMPARED))
        }
    }
}
