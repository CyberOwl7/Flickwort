// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.annotation.SuppressLint
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout

/** The [keyboard], and what is above its keys without being drawn by it: the logins and the tools. */
@SuppressLint("ViewConstructor") // only made in code
class KeyboardFrame(val keyboard: KeyboardView, toolListener: ToolStrip.Listener) : FrameLayout(keyboard.context) {
    val logins = LoginStrip(context) { keyboard.hasLogins = it }
    val tools = ToolStrip(keyboard, toolListener)

    /** How much room there is above the [keyboard], for a bar with the tools. */
    private var barHeight = 0

    init {
        addView(keyboard, LayoutParams(LayoutParams.MATCH_PARENT, WRAP_CONTENT))
        addView(logins, LayoutParams(0, 0))
        addView(tools, LayoutParams(0, 0))
        tools.visibility = GONE
        keyboard.onLoginPlace = { place ->
            logins.isCovered = place == null
            if (place != null) put(logins, place)
        }
        keyboard.onToolPlace = ::placeTools
        keyboard.onLook = ::followLook
        followLook()
    }

    /** A gradient begins with the same color. */
    private fun followLook() {
        setBackgroundColor(keyboard.palette.background)
        tools.invalidate()
    }

    private fun placeTools(place: Rect?) {
        if (place == null) tools.cancel()
        tools.visibility = if (place == null) GONE else VISIBLE
        val barHeight = if (place == null) 0 else -place.top
        if (barHeight != this.barHeight) {
            this.barHeight = barHeight
            for (view in listOf(keyboard, logins)) {
                val params = view.layoutParams as LayoutParams
                params.topMargin = barHeight
                view.layoutParams = params
            }
        }
        if (place != null) put(tools, place)
    }

    /** The keyboard tells where the tools go while it is laid out itself, which is too late for the layout that is going on. */
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val params = tools.layoutParams as LayoutParams
        if (tools.visibility == GONE || tools.width == params.width && tools.left == params.leftMargin) return
        tools.measure(MeasureSpec.makeMeasureSpec(params.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(params.height, MeasureSpec.EXACTLY))
        tools.layout(params.leftMargin, params.topMargin, params.leftMargin + params.width, params.topMargin + params.height)
    }

    /** Puts [view] at [place], which is measured from the top left of the [keyboard]. */
    @SuppressLint("RtlHardcoded") // the keys are never mirrored
    private fun put(view: View, place: Rect) {
        val params = LayoutParams(place.width(), place.height(), Gravity.TOP or Gravity.LEFT)
        params.leftMargin = place.left
        params.topMargin = place.top + barHeight
        view.layoutParams = params
    }
}
