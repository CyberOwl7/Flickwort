// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.os.ParcelFileDescriptor

/**
 * Lets Android copy the learned words, the shortcuts and the settings, but only if the user allows it.
 *
 * Android calls this for backups and when the user moves to a new phone. Which files are copied is in
 * data_extraction_rules.xml, and in backup_rules.xml for Android 11 and older.
 */
class Backup : BackupAgent() {
    override fun onFullBackup(data: FullBackupDataOutput) {
        if (isBackupAllowed(Preferences(this).allowsBackup, data.transportFlags)) super.onFullBackup(data)
    }

    // only for backups of single values, which Flickwort doesn't use
    override fun onBackup(old: ParcelFileDescriptor?, data: BackupDataOutput?, new: ParcelFileDescriptor?) = Unit

    override fun onRestore(data: BackupDataInput?, version: Int, new: ParcelFileDescriptor?) = Unit
}

/** Learned words and shortcuts are private, so they only go directly to another phone or to where nobody else can read them. */
fun isBackupAllowed(byUser: Boolean, transportFlags: Int): Boolean {
    val isSafe = BackupAgent.FLAG_DEVICE_TO_DEVICE_TRANSFER or BackupAgent.FLAG_CLIENT_SIDE_ENCRYPTION_ENABLED
    return byUser && transportFlags and isSafe != 0
}
