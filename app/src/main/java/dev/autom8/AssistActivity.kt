package dev.autom8

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import dev.autom8.data.UserAddons

/**
 * The phone's assistant gesture, when Autom8 is chosen as the digital assistant app. Autom8 has no assistant of its
 * own: this fires the "Assistant gesture" trigger and opens the page of an add-on that asked to open on it, or the
 * app itself when none did. It is a see-through screen in a task of its own, so whatever app was showing stays
 * showing underneath a floating page. It also asks for the microphone on behalf of a floating page ([ASK_MIC]).
 */
class AssistActivity: ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == ASK_MIC) { requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 7); return }
        runCatching { dev.autom8.runtime.Scheduler.dispatch(this, "assist.invoked", emptyMap()) }
        val page = runCatching { UserAddons.opensOn(autom8.db, "assist") }.getOrNull()
        if (page != null) dev.autom8.ui.AddonNav.open(applicationContext, page.first, page.second, mapOf("from" to "assist"))
        else startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        finish()
    }
    @Deprecated("Deprecated in Java") override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) { super.onRequestPermissionsResult(requestCode, permissions, grantResults); finish() }
    companion object { const val ASK_MIC = "dev.autom8.action.ASK_MIC" }
}
