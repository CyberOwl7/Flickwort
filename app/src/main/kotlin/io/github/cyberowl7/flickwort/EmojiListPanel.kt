// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.graphics.Paint
import android.text.TextPaint
import io.github.cyberowl7.flickwort.typing.Emoji

/** A list of emojis that shows the skin tones of the one that is held. */
abstract class EmojiListPanel<T : Any>(
    context: Context,
    host: Host,
    private val listener: EmojiPanel.Listener,
    scrollsSideways: Boolean = false,
) : Panel<T>(context, host, scrollsSideways) {
    protected val emojiPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    /** The skin tone that all emojis have. */
    protected var tone = 0

    /** The skin tones to choose from, while they are shown. */
    protected var choice: ToneChoice? = null

    protected fun choose(tone: Int) {
        val emoji = choice?.emoji ?: return
        choice = null
        listener.onTone(tone)
        listener.onEmoji(emoji.inTone(tone))
    }

    protected fun sayTones(choice: ToneChoice, target: (Int) -> T) = (0..Emoji.TONES).mapNotNull {
        val place = choice.placeOf(it)
        say(target(it), choice.emoji.inTone(it), place.left, place.top, place.right, place.bottom, isInList = false, isKey = true)
    }

    override fun reset() {
        choice = null
        super.reset()
    }

    override fun onDrag(x: Float, y: Float) {
        choice?.onDrag(x, y)
        scrollTo(scroll)
    }

    /** Without a slide to one of them, the skin tones stay open for a tap. */
    override fun onRelease() {
        choice?.tone?.let(::choose)
    }
}
