// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.app.backup.BackupAgent.FLAG_CLIENT_SIDE_ENCRYPTION_ENABLED
import android.app.backup.BackupAgent.FLAG_DEVICE_TO_DEVICE_TRANSFER
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackupTest {
    @Test
    fun `nothing is copied unless the user allows it`() {
        assertFalse(isBackupAllowed(byUser = false, FLAG_DEVICE_TO_DEVICE_TRANSFER))
        assertFalse(isBackupAllowed(byUser = false, FLAG_CLIENT_SIDE_ENCRYPTION_ENABLED))
    }

    @Test
    fun `allowed copies go to another phone or are encrypted`() {
        assertTrue(isBackupAllowed(byUser = true, FLAG_DEVICE_TO_DEVICE_TRANSFER))
        assertTrue(isBackupAllowed(byUser = true, FLAG_CLIENT_SIDE_ENCRYPTION_ENABLED))
        assertFalse(isBackupAllowed(byUser = true, 0))
    }
}
