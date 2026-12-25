// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EmojisTest {
    private val lines = File("../app/src/main/assets/emojis.txt").readLines()

    @Test fun `the list has every group, and tones only where they exist`() {
        val groups = readEmojis(lines.asSequence()) { true }
        assertEquals(9, groups.size)
        assertEquals("😀", groups[0].emojis.first().inTone(3))
        val wave = groups[1].emojis.first()
        assertEquals(listOf("👋", "👋🏻", "👋🏿"), listOf(0, 1, Emoji.TONES).map(wave::inTone))
        assertTrue(groups[7].emojis.any { it.inTone(0) == "#️⃣" }) // not the start of a group
        val all = groups.flatMap { group -> group.emojis.map { it.inTone(0) } }
        assertEquals(all.size, all.toSet().size)
    }

    @Test fun `what the phone can't show is left out`() {
        val groups = readEmojis(sequenceOf("# People", "👋 👋🏻 👋🏼 👋🏽 👋🏾 👋🏿", "🫪", "# Flags", "🏁")) { it != "🫪" && it != "👋🏻" }
        assertEquals(listOf(1, 1), groups.map { it.emojis.size })
        assertFalse(groups[0].emojis.single().hasTones)
    }

    @Test fun `recent emojis come back in order`() {
        val recent = RecentEmojis("")
        listOf("😀", "👋🏽", "❤️", "😀").forEach(recent::use)
        assertEquals(listOf("😀", "❤️", "👋🏽"), RecentEmojis(recent.toString()).all)
        repeat(100) { recent.use("$it") }
        assertEquals(27, recent.all.size)
    }
}
