// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sign

/** The gestures that are turned on. */
data class Gestures(
    /** Gliding from letter to letter types a word. */
    val glides: Boolean = false,
    /** Passing over the space bar while gliding ends the word, and the next one goes on from there without lifting. */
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

    private val lettersEnd = layout.lastRowTop
    private val spaceBegins = lettersEnd + SPACE_DEPTH * layout.rowHeight
    private val passesSpace = gestures.glides && gestures.glidesOn && key.letter != null

    /** Where the word that is drawn now begins in [points]. */
    private var wordStart = 0

    /** Whether the finger is below the letters, and whether it still moves down there, so that the word is not over yet. */
    private var isOnSpace = false
    private var isEnding = false

    /** The words that were ended by going to the space bar, until [takeWords] returns them. */
    private val words = ArrayList<List<PathPoint>>()
    private var hasTakenWords = false

    /**
     * Returns the paths of the words that have ended since the last call, if the stroke is a glide at [timeMs]. Any key in
     * the row of the space bar ends one, because that is where the finger gets to from the letters at the sides.
     *
     * The way to the space bar and back is a part of each path. The engine expects that.
     *
     * @param isLifted whether the finger lifts now, so that the word that it is drawing ends as well
     */
    fun takeWords(timeMs: Long, isLifted: Boolean = false): List<List<PathPoint>> {
        if (kindAt(timeMs) != Kind.GLIDE) return emptyList()
        if (isLifted && (isEnding || !isOnSpace)) endWord()
        val taken = words.toList()
        words.clear()
        hasTakenWords = hasTakenWords || taken.isNotEmpty()
        return taken
    }

    /** What the stroke is if the finger lifts at [timeMs]. */
    fun kindAt(timeMs: Long) = when {
        hasTakenWords -> Kind.GLIDE
        isFlick(timeMs) -> Kind.FLICK
        gestures.glides && key.letter != null && reach >= GLIDE_REACH -> Kind.GLIDE
        else -> Kind.TAP
    }

    fun moveTo(point: PathPoint) {
        val last = points.last()
        if (point.x == last.x && point.y == last.y) return
        points += point
        length += hypot(point.x - last.x, point.y - last.y)
        val start = points.first()
        reach = maxOf(reach, hypot((point.x - start.x) / layout.columnWidth, (point.y - start.y) / layout.rowHeight))
        if (passesSpace) findSpace(point)
    }

    private fun findSpace(point: PathPoint) {
        val lastY = points[points.lastIndex - 1].y
        if (!isOnSpace && point.y >= spaceBegins) {
            isOnSpace = true
            isEnding = true
        } else if (isOnSpace) {
            if (isEnding && point.y <= lastY) endWord(points.lastIndex - 1)
            // the next word begins where the finger turns to go up again, however long it slides along the space bar
            if (!isEnding && point.y >= lastY && point.y >= spaceBegins) wordStart = points.lastIndex
            if (point.y < lettersEnd) isOnSpace = false
        }
    }

    /** Ends a word with the point at [end], which is also the first one of the next word. */
    private fun endWord(end: Int = points.lastIndex) {
        words += points.subList(wordStart, end + 1).toList()
        wordStart = end
        isEnding = false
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

        /**
         * How far below the letters the space bar begins for a gliding finger, in rows. In recorded glides, almost half of
         * the words pass the edge of the letters, but fewer than 1 in 200 get this far.
         */
        const val SPACE_DEPTH = 0.25f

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
