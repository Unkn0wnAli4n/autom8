package dev.autom8.safety

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.os.ParcelFileDescriptor
import dev.autom8.autom8

/**
 * Android's own backup to the person's Google account (see res/xml/data_extraction_rules.xml for what goes in).
 * Before Android copies the database, everything written is moved into the main file, so the copy is whole.
 */
class GoogleBackup : BackupAgent() {
    override fun onFullBackup(data: FullBackupDataOutput) {
        runCatching { applicationContext.autom8.db.writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() } }
        super.onFullBackup(data)
    }
    override fun onRestoreFinished() {
        // Things tied to the old phone don't carry over.
        runCatching { val db = applicationContext.autom8.db; db.set("settings", "backup.auto", false); db.set("settings", "restoredFromGoogle", System.currentTimeMillis()) }
    }
    // Only full backups are used; the older key-value kind is left empty.
    override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?) {}
    override fun onRestore(data: BackupDataInput?, appVersionCode: Int, newState: ParcelFileDescriptor?) {}
}
