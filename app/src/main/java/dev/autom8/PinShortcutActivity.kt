package dev.autom8

import android.app.Activity
import android.content.pm.LauncherApps
import android.os.Bundle
import android.widget.Toast
import dev.autom8.system.HomeLayout

/** Android sends here when an app asks the home screen to add one of its shortcuts (a web page, a contact, a playlist). */
class PinShortcutActivity: Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching {
            val req = getSystemService(LauncherApps::class.java).getPinItemRequest(intent)
            val s = req?.takeIf { it.isValid && it.requestType == LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT }?.shortcutInfo
            if (s != null && req.accept()) {
                HomeLayout.addPinned(this, s.`package`, s.id, s.shortLabel?.toString().orEmpty())
                Toast.makeText(this, "Added to the home screen", Toast.LENGTH_SHORT).show()
            }
        }
        finish()
    }
}
