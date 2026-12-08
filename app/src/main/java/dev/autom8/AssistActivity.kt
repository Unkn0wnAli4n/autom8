package dev.autom8

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import dev.autom8.data.UserAddons

/**
 * The phone's assistant gesture, when Autom8 is chosen as the digital assistant app. Autom8 has no assistant of its
 * own: this fires the "Assistant gesture" trigger and opens the page of an add-on that asked to open on it, or the
 * app itself when none did.
 */
class AssistActivity: ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { dev.autom8.runtime.Scheduler.dispatch(this, "assist.invoked", emptyMap()) }
        val page = runCatching { UserAddons.opensOn(autom8.db, "assist") }.getOrNull()
        if (page != null) dev.autom8.ui.AddonNav.open(this, page.first, page.second, mapOf("from" to "assist"))
        else startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        finish()
    }
}
