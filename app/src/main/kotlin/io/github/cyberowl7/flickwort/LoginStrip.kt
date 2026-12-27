// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewTreeObserver
import android.view.inputmethod.InlineSuggestion
import android.view.inputmethod.InlineSuggestionInfo
import android.view.inputmethod.InlineSuggestionsRequest
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.inline.InlineContentView
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.ImageViewStyle
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi

/** The [keyboard], and the logins above its keys. */
@SuppressLint("ViewConstructor") // only made in code
class KeyboardFrame(val keyboard: KeyboardView) : FrameLayout(keyboard.context) {
    val logins = LoginStrip(context) { keyboard.hasLogins = it }

    init {
        addView(keyboard, LayoutParams(LayoutParams.MATCH_PARENT, WRAP_CONTENT))
        addView(logins, LayoutParams(0, 0))
        keyboard.onLoginPlace = ::placeLogins
    }

    @SuppressLint("RtlHardcoded") // the keys are never mirrored
    private fun placeLogins(place: Rect?) {
        logins.isCovered = place == null
        if (place == null) return
        val params = LayoutParams(place.width(), place.height(), Gravity.TOP or Gravity.LEFT)
        params.leftMargin = place.left
        params.topMargin = place.top
        logins.layoutParams = params
    }
}

/**
 * The logins, addresses and codes that the user's password manager offers for a text field.
 *
 * Flickwort never learns what they say. Android draws them in another process, and also handles the taps on them.
 *
 * @param onChange called with whether there are any now
 */
@SuppressLint("ViewConstructor")
class LoginStrip(context: Context, private val onChange: (Boolean) -> Unit) : HorizontalScrollView(context) {
    private val row = LinearLayout(context).apply { gravity = Gravity.CENTER }
    private val gap = (GAP * resources.displayMetrics.density).toInt()

    private var logins: List<View> = emptyList()

    /** Whether something else is shown here now. */
    var isCovered = false
        set(value) {
            if (value == field) return
            field = value
            fillRow()
        }

    /** Counts what was sent, because it takes a while until it can be shown and more can come before that. */
    private var latest = 0
    private val clip = Rect()
    private val clipBeforeDrawing = ViewTreeObserver.OnPreDrawListener {
        clipLogins()
        true
    }

    init {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true // so that a few are in the middle
        overScrollMode = OVER_SCROLL_NEVER
        addView(row, LayoutParams(WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        visibility = GONE
    }

    /** Shows the logins among [suggestions] once all of them are ready. The old ones stay until then, so that nothing flickers. */
    @RequiresApi(Build.VERSION_CODES.R)
    fun show(suggestions: List<InlineSuggestion>) {
        // Android also offers its own things this way, such as answers to messages, which would take the place of the words
        val logins = suggestions.filter { it.info.source == InlineSuggestionInfo.SOURCE_AUTOFILL }
        if (logins.isEmpty()) return clear()
        val request = ++latest
        val views = arrayOfNulls<InlineContentView>(logins.size)
        var missing = logins.size
        val size = Size(WRAP_CONTENT, (HEIGHT * resources.displayMetrics.density).toInt())
        for ((index, login) in logins.withIndex()) {
            login.inflate(context, size, context.mainExecutor) { view ->
                views[index] = view // null if it failed
                missing--
                if (missing == 0 && request == latest) replace(views.filterNotNull())
            }
        }
    }

    /** Takes all logins away, for example because they belong to another text field. */
    fun clear() {
        latest++
        replace(emptyList())
    }

    private fun replace(views: List<View>) {
        if (views.isEmpty() && logins.isEmpty()) return
        logins = views
        fillRow()
        scrollTo(0, 0)
        onChange(views.isNotEmpty())
    }

    private fun fillRow() {
        // Android would go on showing them if this view was only invisible
        row.removeAllViews()
        // or it would take the taps on the suggestions below it
        visibility = if (isCovered || logins.isEmpty()) GONE else VISIBLE
        if (isCovered) return
        for (view in logins) {
            val params = LinearLayout.LayoutParams(view.layoutParams) // Android has set its size, which it can't measure
            params.setMargins(gap, 0, gap, 0)
            row.addView(view, params)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(clipBeforeDrawing)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(clipBeforeDrawing)
        super.onDetachedFromWindow()
    }

    /** The logins are windows of their own, so without this they would cover the buttons next to them while they scroll. */
    private fun clipLogins() {
        for (index in 0 until row.childCount) {
            val view = row.getChildAt(index)
            clip.set(scrollX, 0, scrollX + width, height)
            clip.offset(-row.left - view.left, -row.top - view.top)
            if (clip != view.clipBounds) view.clipBounds = clip
        }
    }

    companion object {
        // sizes in dp
        private const val HEIGHT = 36
        private const val LEAST_WIDTH = 36
        private const val MOST_WIDTH = 240
        private const val GAP = 3
        private const val ICON = 20

        /** More than anyone scrolls through. Each is a window of its own. */
        private const val MOST_LOGINS = 10

        /** Asks for logins that look like a part of the keyboard. */
        @SuppressLint("RestrictedApi") // the builders are public, but inherit from classes that are not
        @RequiresApi(Build.VERSION_CODES.R)
        fun request(context: Context, palette: Palette): InlineSuggestionsRequest {
            val density = context.resources.displayMetrics.density
            fun px(dp: Int) = (dp * density).toInt()
            fun text(color: Int, size: Float) = TextViewStyle.Builder()
                .setTextColor(color)
                .setTextSize(TypedValue.COMPLEX_UNIT_DIP, size) // like the suggestions
                .setTypeface("sans-serif", Typeface.NORMAL)
                .setLayoutMargin(px(4), 0, px(4), 0)
                .build()
            val chip = ViewStyle.Builder()
                .setBackground(Icon.createWithResource(context, R.drawable.login).setTint(palette.key))
                .setPadding(px(8), 0, px(8), 0)
                .build()
            // icons of websites and people keep their colors
            val icon = ImageViewStyle.Builder().setMaxWidth(px(ICON)).setMaxHeight(px(ICON)).build()
            val symbol = ImageViewStyle.Builder().setMaxWidth(px(ICON)).setMaxHeight(px(ICON))
                .setTintList(ColorStateList.valueOf(palette.faint)).build()
            val style = InlineSuggestionUi.newStyleBuilder()
                .setChipStyle(chip)
                .setSingleIconChipStyle(chip)
                .setStartIconStyle(icon)
                .setEndIconStyle(symbol)
                .setSingleIconChipIconStyle(icon)
                .setTitleStyle(text(palette.text, 15f))
                .setSubtitleStyle(text(palette.faint, 13f))
                .build()
            val spec = InlinePresentationSpec.Builder(Size(px(LEAST_WIDTH), px(HEIGHT)), Size(px(MOST_WIDTH), px(HEIGHT)))
                .setStyle(UiVersions.newStylesBuilder().addStyle(style).build())
                .build()
            return InlineSuggestionsRequest.Builder(listOf(spec)).setMaxSuggestionCount(MOST_LOGINS).build()
        }
    }
}
