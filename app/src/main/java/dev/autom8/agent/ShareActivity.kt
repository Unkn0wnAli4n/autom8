package dev.autom8.agent

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import dev.autom8.autom8
import dev.autom8.runtime.Scheduler
import dev.autom8.runtime.TriggerSlots

/**
 * "Share → Autom8" from any app: the text, link or picture that was shared goes to an automation with the
 * "Shared to Autom8" trigger (event.text, event.url, event.subject, event.uri, event.from). One such automation: it
 * runs straight away. Several: you pick. None: it says how to make one.
 */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty(); val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
        @Suppress("DEPRECATION") val uri = (intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM))?.toString().orEmpty()
        val url = Regex("https?://\\S+").find(text)?.value.orEmpty()
        val from = referrer?.takeIf { it.scheme == "android-app" }?.host.orEmpty()
        val payload = mapOf("text" to text, "url" to url, "subject" to subject, "uri" to uri, "type" to (intent.type ?: ""), "from" to from)
        val takers = TriggerSlots.all(this).filter { it.trigger == "share.received" }.distinctBy { it.id }
        fun run(a: dev.autom8.data.Automation) { Scheduler.enqueue(this, a, "share.received", payload); Toast.makeText(this, "Sent to ${a.name}", Toast.LENGTH_SHORT).show(); finish() }
        when {
            text.isBlank() && uri.isBlank() -> { Toast.makeText(this, "There was nothing to share", Toast.LENGTH_SHORT).show(); finish() }
            takers.size == 1 -> run(takers[0])
            takers.isNotEmpty() -> AlertDialog.Builder(this).setTitle("Send to which automation?").setItems(takers.map { it.name + if (it.enabled) "" else " (off)" }.toTypedArray()) { _, i -> run(takers[i]) }.setOnCancelListener { finish() }.show()
            else -> AlertDialog.Builder(this).setTitle("Nothing takes shared things yet").setMessage("Give an automation the “Shared to Autom8” trigger and it will receive what you share: the text, any link in it, or a picture.")
                    .setPositiveButton("OK") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
        }
    }
}
