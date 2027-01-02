// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.annotation.StringRes
import androidx.core.graphics.ColorUtils
import io.github.cyberowl7.flickwort.typing.KeyAction
import kotlin.math.min

/** What the keys look like, apart from their colors. */
enum class KeyShape(@param:StringRes val title: Int, /** in dp */ val corner: Float) {
    SOFT(R.string.shape_soft, 7f),
    ROUND(R.string.shape_round, 23f),
    SQUARE(R.string.shape_square, 1.5f),

    /** Like the keys of a real keyboard, with an edge below that is gone while they are pressed. */
    RAISED(R.string.shape_raised, 7f),
    OUTLINED(R.string.shape_outlined, 9f),

    /** Letters straight on the background. */
    FLAT(R.string.shape_flat, 9f),
}

/** What a key is for, as far as its color is concerned. */
enum class KeyKind { LETTER, SPACE, FUNCTION, ENTER }

val KeyAction.kind get() = when (this) {
    KeyAction.Enter -> KeyKind.ENTER
    KeyAction.Space -> KeyKind.SPACE
    is KeyAction.Type -> KeyKind.LETTER
    else -> KeyKind.FUNCTION
}

/** Draws [text] around [x], [y]. The [paint] says how it is aligned to the sides. */
fun Canvas.drawCentered(text: String, x: Float, y: Float, paint: Paint) =
    drawText(text, x, y - (paint.ascent() + paint.descent()) / 2, paint)

/** Returns how much larger icons are if text is [textScale] times as large. They are easier to tell apart, and have less room. */
fun iconScale(textScale: Float) = 1 + (textScale - 1) / 2

/** Draws icons in any color. */
class Icons(private val context: Context) {
    private val density = context.resources.displayMetrics.density
    private val loaded = HashMap<Int, Drawable>()

    /** How much larger than usual they are, see [iconScale]. */
    var scale = 1f

    fun draw(canvas: Canvas, id: Int, x: Float, y: Float, color: Int) {
        val icon = loaded.getOrPut(id) { context.getDrawable(id)!!.mutate() }
        val half = (SIZE * scale * density / 2).toInt()
        icon.setTint(color)
        icon.setBounds(x.toInt() - half, y.toInt() - half, x.toInt() + half, y.toInt() + half)
        icon.draw(canvas)
    }

    private companion object {
        const val SIZE = 23 // in dp
    }
}

/** Draws the background and the keys without their labels, for the keyboard and for small pictures of it. */
class KeyPainter(private val palette: Palette, private val look: Look) {
    private val shape = look.shape
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val face = RectF()

    private val gradient = Paint()
    private var gradientHeight = 0f

    fun drawBackground(canvas: Canvas, width: Float, height: Float) {
        if (palette.isGradient && height != gradientHeight) {
            gradientHeight = height
            gradient.shader = LinearGradient(0f, 0f, 0f, height, palette.background, palette.backgroundEnd, Shader.TileMode.CLAMP)
        }
        if (gradient.shader == null) gradient.color = palette.background
        canvas.drawRect(0f, 0f, width, height, gradient)
    }

    /** Takes the space around a key off its [place], where one dp has [unit] pixels. More than half of a small key is left. */
    fun inset(place: RectF, unit: Float) =
        place.inset(min(look.keyGap / 2f * unit, place.width() * MOST_GAP), min(look.rowGap / 2f * unit, place.height() * MOST_GAP))

    /**
     * Draws a key that fills [bounds].
     *
     * @param unit how many pixels a dp has, or less to draw a small picture
     * @param glow how much of the color of a pressed key is left after it was let go, from 0 to 1
     * @return how far down its label moves
     */
    fun drawKey(canvas: Canvas, bounds: RectF, kind: KeyKind, isPressed: Boolean, unit: Float, glow: Float = 0f): Float {
        val rest = when {
            isPressed -> palette.pressed
            kind == KeyKind.ENTER -> palette.accent
            kind == KeyKind.FUNCTION -> palette.functionKey
            else -> palette.key
        }
        val color = if (glow > 0) ColorUtils.blendARGB(rest, palette.pressed, glow) else rest
        val glowing = ColorUtils.setAlphaComponent(palette.pressed, (glow * 255).toInt())
        val corner = min(shape.corner * unit, min(bounds.width(), bounds.height()) / 2)
        face.set(bounds)
        fill.color = color
        when (shape) {
            KeyShape.SOFT, KeyShape.ROUND, KeyShape.SQUARE -> canvas.drawRoundRect(face, corner, corner, fill)
            KeyShape.RAISED -> {
                val edge = EDGE * unit
                if (isPressed) {
                    face.top += edge
                } else {
                    fill.color = ColorUtils.blendARGB(color, BLACK, EDGE_SHADE)
                    canvas.drawRoundRect(face, corner, corner, fill)
                    fill.color = color
                    face.bottom -= edge
                }
                canvas.drawRoundRect(face, corner, corner, fill)
                return if (isPressed) edge / 2 else -edge / 2
            }
            KeyShape.OUTLINED -> {
                if (kind != KeyKind.ENTER && kind != KeyKind.FUNCTION && !isPressed) fill.color = glowing
                canvas.drawRoundRect(face, corner, corner, fill)
                if (kind != KeyKind.ENTER) {
                    line.color = ColorUtils.setAlphaComponent(palette.faint, OUTLINE_ALPHA)
                    line.strokeWidth = unit
                    face.inset(unit / 2, unit / 2)
                    canvas.drawRoundRect(face, corner, corner, line)
                }
            }
            KeyShape.FLAT -> when {
                isPressed || kind == KeyKind.ENTER -> canvas.drawRoundRect(face, corner, corner, fill)
                kind == KeyKind.SPACE -> { // needs something to aim for
                    face.inset(0f, face.height() * 0.2f)
                    canvas.drawRoundRect(face, corner, corner, fill)
                }
                glow > 0 -> {
                    fill.color = glowing
                    canvas.drawRoundRect(face, corner, corner, fill)
                }
            }
        }
        return 0f
    }

    /** The color of the label on a key that [drawKey] drew. */
    fun labelColor(kind: KeyKind, isPressed: Boolean) = when {
        isPressed -> palette.text
        kind == KeyKind.ENTER -> palette.onAccent
        kind == KeyKind.FUNCTION && shape != KeyShape.FLAT -> palette.functionText
        else -> palette.text
    }

    private companion object {
        /** The most of a key that the space on each side of it takes. */
        const val MOST_GAP = 0.2f
        const val BLACK = 0xFF000000.toInt()
        const val EDGE = 2.5f // in dp
        const val EDGE_SHADE = 0.28f
        const val OUTLINE_ALPHA = 0x99
    }
}
