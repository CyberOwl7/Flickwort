// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sign

/** The gestures that are turned on. */
data class Gestures(
    /** Gliding from letter to letter types a word. */
    val glides: Boolean = false,
    /** Gliding on after a word types the next one, without lifting the finger in between. */
    val glidesOn: Boolean = false,
    /** A short flick down on a key types what holding it does. */
    val flicks: Boolean = false,
    /** Sliding along the space bar moves the cursor. */
    val movesCursor: Boolean = false,
    /** Sliding left from backspace deletes words. */
    val deletesWords: Boolean = false,
    /** Sliding up from the key for symbols opens the number pad. */
    val opensNumberPad: Boolean = false,
)

/** A place that a gliding finger passed, in keyboard pixels. */
data class PathPoint(val x: Float, val y: Float, val timeMs: Long)

/** The capitals that a glided word gets, on top of the ones it always has. The order is known to the Rust engine. */
enum class Capitals { NONE, FIRST, ALL }

/**
 * Tells what a finger does that went down on [key] and may have moved since: a stroke that is not clearly something
 * else is a tap.
 */
class Stroke(private val layout: KeyboardLayout, private val key: Key, private val gestures: Gestures, start: PathPoint) {
    enum class Kind { TAP, FLICK, GLIDE }

    private val points = arrayListOf(start)
    private var length = 0f

    /** The furthest the finger has been from where it started, in keys. */
    private var reach = 0f

    /** Everywhere the finger has been. */
    val path: List<PathPoint> get() = points

    private val joinedPoints = if (layout.isSplit) arrayListOf(start.copy(x = layout.join(start.x, start.y))) else points

    /** When the finger left one half of split keys, until it reaches one again. */
    private var leftMs: Long? = null

    private var wasOnRight = layout.isOnRight(start.x, start.y)
    private var isCrossing = false

    /** How long it was between them. */
    private var gapMs = 0L

    /** The same on [KeyboardLayout.joined] keys: without the way between the two halves, and without the time that took. */
    val joinedPath: List<PathPoint> get() = joinedPoints

    /** What the stroke is if the finger lifts at [timeMs]. */
    fun kindAt(timeMs: Long) = when {
        isFlick(timeMs) -> Kind.FLICK
        gestures.glides && key.letter != null && reach >= GLIDE_REACH -> Kind.GLIDE
        else -> Kind.TAP
    }

    fun moveTo(point: PathPoint) {
        val last = points.last()
        if (point.x == last.x && point.y == last.y) return
        points += point
        if (layout.isSplit) join(point)
        length += hypot(point.x - last.x, point.y - last.y)
        val start = points.first()
        reach = maxOf(reach, hypot((point.x - start.x) / layout.columnWidth, (point.y - start.y) / layout.rowHeight))
    }

    private fun join(point: PathPoint) {
        val x = layout.join(point.x, point.y)
        if (layout.isInGap(point.x, point.y) || isRepeated(point, x)) {
            if (leftMs == null) leftMs = point.timeMs
            return
        }
        leftMs?.let { gapMs += point.timeMs - it }
        leftMs = null
        joinedPoints += PathPoint(x, point.y, point.timeMs - gapMs)
    }

    /**
     * Whether the finger has just reached the other half and is still where it already was on the joined keys, because both
     * halves have the letters in the middle. The path would jump back otherwise.
     */
    private fun isRepeated(point: PathPoint, x: Float): Boolean {
        val isOnRight = layout.isOnRight(point.x, point.y)
        if (isOnRight != wasOnRight) isCrossing = true
        wasOnRight = isOnRight
        val last = joinedPoints.last().x
        isCrossing = isCrossing && if (isOnRight) x < last else x > last
        return isCrossing
    }

    private fun isFlick(timeMs: Long): Boolean {
        if (!gestures.flicks || key.held == null) return false
        val start = points.first()
        val end = points.last()
        val down = end.y - start.y
        val aside = abs(end.x - start.x)
        return down >= FLICK_LEAST * layout.rowHeight && down <= FLICK_MOST * layout.rowHeight &&
            aside <= FLICK_SLOPE * down &&
            length <= FLICK_BEND * hypot(down, aside) &&
            timeMs - start.timeMs <= FLICK_MS
    }

    private companion object {
        /** Less than this can be a tap that slipped. */
        const val GLIDE_REACH = 0.9f

        // in rows of keys
        const val FLICK_LEAST = 0.5f
        const val FLICK_MOST = 1.9f

        /** How far a flick may lean to the side, and how much longer than a straight line it may be. */
        const val FLICK_SLOPE = 0.5f
        const val FLICK_BEND = 1.15f

        /** A glide to a key below takes longer. */
        const val FLICK_MS = 200
    }
}

/** How far a finger has to slide along the space bar or from backspace for what. All distances are in dp. */
object Slides {
    /** Taps can slip this far on such wide keys. */
    const val CURSOR_START = 18f
    const val DELETE_START = 24f

    /** Short enough for a quick flick. */
    const val PAD_START = 18f

    private const val PER_CHARACTER = 9f
    private const val FAST_FROM = 60f
    private const val FASTER = 400f
    private const val PER_WORD = 30f

    /** How many characters to move the cursor by after sliding by [distance], which is negative to the left. */
    fun characters(distance: Float): Int {
        val beyond = (abs(distance) - CURSOR_START).coerceAtLeast(0f)
        val fast = (beyond - FAST_FROM).coerceAtLeast(0f)
        val characters = beyond / PER_CHARACTER + fast * fast / FASTER
        return (sign(distance) * characters).toInt()
    }

    /** How many words to delete after sliding to the left by [distance]. */
    fun words(distance: Float) = if (distance < DELETE_START) 0 else 1 + ((distance - DELETE_START) / PER_WORD).toInt()
}

/**
 * Taps that land a little above the letters, where the suggestions and the buttons are. Fingers land there much more often
 * while they type a letter than to pick something, most of all when the last key was only a moment ago. All distances are
 * in dp.
 */
object HighTaps {
    private const val QUICK_MS = 350
    private const val REACH = 3f
    private const val QUICK_REACH = 10f

    /** Where a tap would do nothing otherwise. */
    private const val EMPTY_REACH = 16f

    /**
     * Whether a tap was meant for a letter in the first row.
     *
     * @param above how far above the letters it was
     * @param sinceKeyMs how long ago the last key was tapped
     * @param isEmpty whether there is nothing to tap there
     */
    fun isForLetter(above: Float, sinceKeyMs: Long, isEmpty: Boolean) = above <= when {
        isEmpty -> EMPTY_REACH
        sinceKeyMs <= QUICK_MS -> QUICK_REACH
        else -> REACH
    }
}

/**
 * Touches in the space that the user wants around the keys, for example because the hand that holds the phone rests there.
 * All distances are in dp.
 */
object StrayTouches {
    /** As far beside a key as fingers land that were meant for it. */
    private const val REACH = 16f

    /**
     * Whether a touch is too far from the keys to count.
     *
     * @param beside how far it is from their left or right end, or less than 0 if it is not beside them
     * @param below how far it is below them, or less than 0
     * @param always how far below them every touch counts, because there is that much space anyway
     */
    fun isStray(beside: Float, below: Float, always: Float) = beside > REACH || below > maxOf(REACH, always)
}
