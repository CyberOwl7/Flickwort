// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StrayTouchesTest {
    @Test fun `touches on the keys and a little beside them count`() {
        assertFalse(StrayTouches.isStray(beside = -20f, below = -50f, always = 4f))
        assertFalse(StrayTouches.isStray(beside = 12f, below = -50f, always = 4f))
        assertFalse(StrayTouches.isStray(beside = -20f, below = 12f, always = 4f))
    }

    @Test fun `a hand that rests at the edge does not type`() {
        assertTrue(StrayTouches.isStray(beside = 25f, below = -50f, always = 4f))
        assertTrue(StrayTouches.isStray(beside = -20f, below = 40f, always = 4f))
    }

    @Test fun `the space for Android's bar counts as it always did`() =
        assertFalse(StrayTouches.isStray(beside = -20f, below = 40f, always = 52f))
}
