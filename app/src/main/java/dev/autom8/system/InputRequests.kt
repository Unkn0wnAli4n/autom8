package dev.autom8.system

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import dev.autom8.R
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * input.ask: an automation asks the user something and waits. Text, numbers, yes/no and short choices can be answered
 * from the notification; anything else (images, photos, audio, video, files) opens [InputActivity].
 */
object InputRequests {
    data class Request(val id: String, val automation: String, val prompt: String, val kind: String, val choices: List<String>, val placeholder: String?) {
        @Volatile var answer: Any? = null
        @Volatile var answered = false
        val done = CountDownLatch(1)
    }
    private val pending = ConcurrentHashMap<String, Request>()
    const val CHANNEL = "input"
    const val KEY_TEXT = "answer"
    val MEDIA = setOf("image", "photo", "audio", "video", "file", "any")

    /** Questions shown inside Autom8 because it was on screen when they were asked (observable from Compose). */
    val inApp = androidx.compose.runtime.mutableStateListOf<Request>()
    /** Resumed Autom8 screens (MainActivity); when > 0, questions appear in the app instead of as a notification. */
    @Volatile var foreground = 0

    fun get(id: String): Request? = pending[id]
    fun isAnswered(id: String) = pending[id]?.answered != false
    fun all(): List<Request> = pending.values.toList()

    /** Called by the notification, its buttons or [InputActivity]. Null means skipped. */
    fun answer(context: Context, id: String, value: Any?) {
        val r = pending[id] ?: return
        r.answer = value; r.answered = true; r.done.countDown()
        android.os.Handler(android.os.Looper.getMainLooper()).post { inApp.remove(r) }
        context.getSystemService(NotificationManager::class.java).cancel(id.hashCode())
    }

    /** Posts the question and blocks until it's answered, skipped, cancelled or [waitMs] runs out (returns null). */
    fun ask(context: Context, automation: String, prompt: String, kind: String, choices: List<String>, placeholder: String?, waitMs: Long, check: () -> Unit): Any? {
        require(prompt.isNotBlank()) { "input.ask needs a prompt" }
        require(kind != "choice" || choices.isNotEmpty()) { "Choice questions need choices = {\"A\", \"B\"}" }
        val r = Request(UUID.randomUUID().toString(), automation, prompt.take(500), kind, choices.take(20), placeholder)
        pending[r.id] = r
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        try {
            // In the app: show the sheet there. Otherwise (or if the app is left), use a notification.
            var posted = false
            if (foreground > 0) main.post { inApp.add(r) } else { post(context, r); posted = true }
            val end = System.nanoTime() + waitMs * 1_000_000
            while (!r.done.await(100, TimeUnit.MILLISECONDS)) {
                check(); if (System.nanoTime() >= end) return null
                if (!posted && foreground == 0) { runCatching { post(context, r) }; posted = true }
            }
            return r.answer
        } finally {
            main.post { inApp.remove(r) }
            pending.remove(r.id)
            context.getSystemService(NotificationManager::class.java).cancel(r.id.hashCode())
        }
    }

    private fun post(context: Context, r: Request) {
        val manager = context.getSystemService(NotificationManager::class.java)
        check(manager.areNotificationsEnabled()) { "input.ask needs Autom8 notifications to be allowed" }
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Questions from automations", NotificationManager.IMPORTANCE_HIGH).apply { description = "When an automation asks you for something" })
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(context, r.id.hashCode(), Intent(context, InputActivity::class.java).putExtra("id", r.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK), flags)
        fun button(label: String, value: String, code: Int) = NotificationCompat.Action(0, label, PendingIntent.getBroadcast(context, r.id.hashCode() + code,
            Intent(context, InputReceiver::class.java).putExtra("id", r.id).putExtra("value", value), flags))
        val b = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_autom8).setContentTitle(r.prompt).setContentText("${r.automation} is asking · tap to answer")
            .setStyle(NotificationCompat.BigTextStyle().bigText(r.prompt)).setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open).setAutoCancel(false).setOngoing(true)
        when (r.kind) {
            "text", "number" -> {
                val reply = PendingIntent.getBroadcast(context, r.id.hashCode() + 1, Intent(context, InputReceiver::class.java).putExtra("id", r.id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                b.addAction(NotificationCompat.Action.Builder(0, "Answer", reply).addRemoteInput(RemoteInput.Builder(KEY_TEXT).setLabel(r.placeholder ?: if (r.kind == "number") "A number" else "Your answer").build()).build())
            }
            "yesno" -> { b.addAction(button("Yes", "true", 2)); b.addAction(button("No", "false", 3)) }
            "choice" -> if (r.choices.size <= 3) r.choices.forEachIndexed { i, c -> b.addAction(button(c.take(20), c, 4 + i)) }
        }
        b.addAction(button("Skip", "\u0000skip", 9))
        manager.notify(r.id.hashCode(), b.build())
    }
}

/** Notification replies and buttons. */
class InputReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: return
        val r = InputRequests.get(id) ?: return
        val typed = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(InputRequests.KEY_TEXT)?.toString()
        val raw = typed ?: intent.getStringExtra("value")
        val value: Any? = when {
            raw == null || raw == "\u0000skip" -> null
            r.kind == "yesno" -> raw == "true"
            r.kind == "number" -> raw.trim().toDoubleOrNull()?.let { if (it == Math.floor(it) && !it.isInfinite()) it.toLong() else it }
                ?: run { // not a number: ask again in the app
                    context.startActivity(Intent(context, InputActivity::class.java).putExtra("id", id).putExtra("error", "“$raw” isn't a number").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return
                }
            else -> raw
        }
        InputRequests.answer(context, id, value)
    }
}
