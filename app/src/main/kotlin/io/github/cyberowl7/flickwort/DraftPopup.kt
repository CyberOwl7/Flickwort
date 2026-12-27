// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.widget.PopupWindow
import android.widget.TextView
import kotlin.math.roundToInt

/** Shows above the [keyboard] what a stroke means while the finger draws it, because it is only written at the end. */
class DraftPopup(private val keyboard: View) {
    private val density = keyboard.resources.displayMetrics.density
    private val shape = GradientDrawable().apply { cornerRadius = CORNER * density }
    private val label = TextView(keyboard.context).apply {
        val (side, top) = (16 * density).roundToInt() to (10 * density).roundToInt()
        setPadding(side, top, side, top)
        textSize = 20f
        maxLines = MOST_LINES
        ellipsize = TextUtils.TruncateAt.START
        background = shape
        elevation = 4 * density
    }
    private val window = PopupWindow(label).apply {
        isTouchable = false
        isClippingEnabled = false // it can be higher than the window of the keyboard
        animationStyle = 0
        elevation = 4 * density
    }

    /** @param settled how many characters at the start will not change any more */
    fun show(text: String, settled: Int, palette: Palette) {
        if (text.isEmpty() || !keyboard.isAttachedToWindow) return hide()
        shape.setColor(palette.popup)
        shape.setStroke(density.roundToInt(), palette.accent)
        label.setTextColor(palette.text)
        label.text = SpannableString(text).apply {
            setSpan(ForegroundColorSpan(palette.accentText), settled.coerceAtMost(length), length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val margin = (MARGIN * density).roundToInt()
        val most = keyboard.width - 2 * margin
        label.measure(MeasureSpec.makeMeasureSpec(most, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
        val place = IntArray(2)
        keyboard.getLocationInWindow(place)
        val x = place[0] + (keyboard.width - label.measuredWidth) / 2
        val y = place[1] - label.measuredHeight - margin
        if (window.isShowing) {
            window.update(x, y, label.measuredWidth, label.measuredHeight)
        } else {
            window.width = label.measuredWidth
            window.height = label.measuredHeight
            window.showAtLocation(keyboard, Gravity.TOP or Gravity.LEFT, x, y)
        }
    }

    fun hide() = window.dismiss()

    private companion object {
        // in dp
        const val CORNER = 14
        const val MARGIN = 8

        const val MOST_LINES = 5
    }
}
