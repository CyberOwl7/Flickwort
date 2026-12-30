// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReleaseTest {
    @Test
    fun `only newer releases are updates`() {
        for ((tag, version) in listOf("v0.1.10" to "0.1.9", "v0.2.0" to "0.1.9", "v1.0.0" to "0.9.9", "v0.2.0" to "0.2.0-rc.1")) {
            assertTrue(isNewer(tag, version), "$tag after $version")
        }
        for ((tag, version) in listOf("v0.2.0" to "0.2.0", "v0.1.9" to "0.2.0", "v0.2.0" to "0.3.0-beta.1", "v0.3.0-beta.1" to "0.2.0", "preview" to "0.2.0")) {
            assertFalse(isNewer(tag, version), "$tag after $version")
        }
    }
}
