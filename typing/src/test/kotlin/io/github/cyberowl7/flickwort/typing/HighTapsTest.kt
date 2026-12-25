// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HighTapsTest {
    @Test fun `a suggestion is harder to hit right after a key`() {
        assertTrue(HighTaps.isForLetter(above = 9f, sinceKeyMs = 200, isEmpty = false))
        assertFalse(HighTaps.isForLetter(above = 9f, sinceKeyMs = 800, isEmpty = false))
        assertTrue(HighTaps.isForLetter(above = 2f, sinceKeyMs = 800, isEmpty = false))
    }

    @Test fun `the middle of a suggestion always picks it`() {
        assertFalse(HighTaps.isForLetter(above = 24f, sinceKeyMs = 0, isEmpty = false))
        assertFalse(HighTaps.isForLetter(above = 24f, sinceKeyMs = 0, isEmpty = true))
    }

    @Test fun `where nothing else is, more taps are for letters`() {
        assertTrue(HighTaps.isForLetter(above = 15f, sinceKeyMs = 5000, isEmpty = true))
    }
}
