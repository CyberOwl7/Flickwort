// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/**
 * Where a few words next to each other are, so that all of them can be read.
 *
 * @param edges where each word's place begins, and where the last one ends. The first one is 0
 * @param scales how much smaller than usual each word is, 1 if it is not
 */
class WordPlaces private constructor(val edges: List<Float>, val scales: List<Float>) {
    companion object {
        /** How small words can get, and the best one, which people read first. */
        const val SMALLEST = 0.7f
        const val SMALLEST_BEST = 0.82f

        /** The most that a word next to the best one takes, so that the best one is always in the middle of the room. */
        private const val MOST_BESIDE = 0.44f
        private const val STEP = 0.02f

        /**
         * Gives each word the room it needs. Short words leave theirs to long ones, and if that is not enough, all get smaller.
         *
         * @param widths of the words from left to right at their usual size, or 0 where there is none
         * @param best which of them is the best one
         * @param margin what each word needs in addition
         * @param least the least that the place of a word takes, so that fingers hit it
         * @return null if the words don't fit at all
         */
        fun of(widths: List<Float>, best: Int, room: Float, margin: Float, least: Float): WordPlaces? {
            fun scale(index: Int, scale: Float) = if (index == best) maxOf(scale, SMALLEST_BEST) else scale
            fun needs(scale: Float) = widths.mapIndexed { index, width ->
                val need = if (width == 0f) 0f else maxOf(least, width * scale(index, scale) + margin)
                if (index == best) need else need.coerceAtMost(room * MOST_BESIDE)
            }

            var scale = 1f
            while (needs(scale).sum() > room) {
                if (scale <= SMALLEST) return null
                scale = maxOf(scale - STEP, SMALLEST)
            }
            val equal = level(needs(scale), room)
            val beside = equal.map { it.coerceAtMost(room * MOST_BESIDE) }
            val places = beside.mapIndexed { index, place -> if (index == best) room - (beside.sum() - place) else place }
            return WordPlaces(places.runningFold(0f, Float::plus), List(widths.size) { scale(it, scale) })
        }

        /** Shares what is left of the [room], so that the places are as equal as the [needs] allow. */
        private fun level(needs: List<Float>, room: Float): List<Float> {
            var left = room
            var count = needs.size
            var level = left / count
            for (need in needs.sortedDescending()) {
                if (need <= level) break
                left -= need
                count--
                level = if (count == 0) 0f else left / count
            }
            return needs.map { maxOf(it, level) }
        }
    }
}
