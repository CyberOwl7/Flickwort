// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ClipOfferTest {
    private val offer = ClipOffer()

    private fun fits(text: String, page: Page = Page.LETTERS, before: String = "", isKeyPresses: Boolean = false) =
        ClipOffer.fits(text, page, before, isKeyPresses)

    @Test fun `a text is offered for a few minutes`() {
        assertTrue(offer.isOpen(1000, 1000))
        assertTrue(offer.isOpen(1000, 999 + ClipOffer.LIFETIME_MS))
        assertFalse(offer.isOpen(1000, 1000 + ClipOffer.LIFETIME_MS))
        assertEquals(ClipOffer.LIFETIME_MS - 500, offer.timeLeft(1000, 1500))
    }

    @Test fun `a text from the future is not offered`() {
        assertTrue(offer.isOpen(1010, 1000))
        assertFalse(offer.isOpen(60_000, 1000))
    }

    @Test fun `what was pasted or closed does not come back until it is copied again`() {
        offer.close(1000)
        assertFalse(offer.isOpen(1000, 1500))
        assertTrue(offer.isOpen(2000, 2500))
    }

    @Test fun `number fields only get numbers`() {
        assertTrue(fits("123 456", Page.NUMBER))
        assertTrue(fits("+49 (30) 12-34", Page.PHONE))
        assertFalse(fits("Hauptstraße 12", Page.NUMBER))
        assertFalse(fits("...", Page.PHONE))
        assertTrue(fits("Hauptstraße 12"))
    }

    @Test fun `a terminal gets no hidden lines`() {
        assertFalse(fits("ls\nrm notes", isKeyPresses = true))
        assertTrue(fits("ls -l", isKeyPresses = true))
        assertTrue(fits("ls\nrm notes"))
    }

    @Test fun `nothing is offered right behind itself`() {
        assertFalse(fits("folder", before = "the blue folder"))
        assertTrue(fits("folder", before = "the blue folder "))
        val long = "word ".repeat(100)
        assertFalse(fits(long, before = long.takeLast(ClipOffer.COMPARED)))
    }
}
