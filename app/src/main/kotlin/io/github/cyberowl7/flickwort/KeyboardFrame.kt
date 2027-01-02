// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.annotation.SuppressLint
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout

/** The [keyboard], and what is above its keys without being drawn by it: the logins, the tools and the preview of the text. */
@SuppressLint("ViewConstructor") // only made in code
class KeyboardFrame(val keyboard: KeyboardView, toolListener: ToolStrip.Listener, previewListener: PreviewStrip.Listener) : FrameLayout(keyboard.context) {
    val logins = LoginStrip(context) { keyboard.hasLogins = it }
    val tools = ToolStrip(keyboard, toolListener)
    val preview = PreviewStrip(keyboard, previewListener)

    /** How much room there is above the [keyboard], for a bar with the tools. */
    private var barHeight = 0

    /** The same for the [preview], which is above that. */
    private var previewHeight = 0

    init {
        addView(keyboard, LayoutParams(LayoutParams.MATCH_PARENT, WRAP_CONTENT))
        addView(logins, LayoutParams(0, 0))
        addView(tools, LayoutParams(0, 0))
        addView(preview, LayoutParams(LayoutParams.MATCH_PARENT, WRAP_CONTENT))
        tools.visibility = GONE
        preview.visibility = GONE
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
        preview.requestLayout() // text can have another size now
        preview.invalidate()
    }

    /** Only the preview itself knows how high it is, and everything else is below it. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (preview.visibility != GONE) preview.measure(widthMeasureSpec, MeasureSpec.UNSPECIFIED)
        val height = if (preview.visibility == GONE) 0 else preview.measuredHeight
        for (view in listOf(keyboard, logins, tools)) (view.layoutParams as LayoutParams).topMargin += height - previewHeight
        previewHeight = height
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun placeTools(place: Rect?) {
        if (place == null) tools.cancel()
        tools.visibility = if (place == null) GONE else VISIBLE
        val barHeight = if (place == null) 0 else -place.top
        if (barHeight != this.barHeight) {
            for (view in listOf(keyboard, logins)) {
                val params = view.layoutParams as LayoutParams
                params.topMargin += barHeight - this.barHeight
                view.layoutParams = params
            }
            this.barHeight = barHeight
        }
        if (place != null) put(tools, place)
    }

    /** The keyboard tells where the tools go while it is laid out itself, which is too late for the layout that is going on. */
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val params = tools.layoutParams as LayoutParams
        if (tools.visibility == GONE || tools.width == params.width && tools.left == params.leftMargin && tools.top == params.topMargin) return
        tools.measure(MeasureSpec.makeMeasureSpec(params.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(params.height, MeasureSpec.EXACTLY))
        tools.layout(params.leftMargin, params.topMargin, params.leftMargin + params.width, params.topMargin + params.height)
    }

    /** Puts [view] at [place], which is measured from the top left of the [keyboard]. */
    @SuppressLint("RtlHardcoded") // the keys are never mirrored
    private fun put(view: View, place: Rect) {
        val params = LayoutParams(place.width(), place.height(), Gravity.TOP or Gravity.LEFT)
        params.leftMargin = place.left
        params.topMargin = place.top + barHeight + previewHeight
        view.layoutParams = params
    }
}
