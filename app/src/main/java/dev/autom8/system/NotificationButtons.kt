package dev.autom8.system

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import dev.autom8.autom8
import dev.autom8.data.resolve
import dev.autom8.runtime.Scheduler
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Buttons on notifications.post. A press either wakes a script waiting with `wait = seconds`, runs another automation
 * (`run = automations.X`), or runs the posting automation again with event.button set.
 */
object NotificationButtons {
    data class Button(val label: String, val id: String, val runId: String?, val reply: Boolean, val input: Any?)
    private class Waiter { val latch = CountDownLatch(1); @Volatile var button: String? = null; @Volatile var text: String? = null }
    private val waiting = ConcurrentHashMap<Int, Waiter>()
    private val buttons = ConcurrentHashMap<String, Button>()
    const val KEY_TEXT = "reply"

    fun parse(raw: Any?, resolveAutomation: (Any?) -> String): List<Button> {
        val list = (raw as? Map<*, *>)?.entries?.sortedBy { (it.key as? Number)?.toInt() ?: 0 }?.map { it.value } ?: (raw as? List<*>) ?: return emptyList()
        require(list.size <= 3) { "Android shows at most 3 notification buttons" }
        return list.map { b ->
            val m = b as? Map<*, *> ?: mapOf("label" to b.toString())
            val label = m["label"]?.toString()?.take(40) ?: error("Each button needs a label")
            Button(label, m["id"]?.toString() ?: label, m["run"]?.let(resolveAutomation), m["reply"] == true, m["input"])
        }
    }

    /** Adds the buttons to [b] for notification [notifId] posted by automation [owner]. */
    fun attach(context: Context, b: NotificationCompat.Builder, notifId: Int, owner: String, title: String, list: List<Button>) {
        list.forEachIndexed { i, btn ->
            val key = "$notifId:$i"; buttons[key] = btn
            val intent = Intent(context, NotificationButtonReceiver::class.java).putExtra("key", key).putExtra("notif", notifId).putExtra("owner", owner).putExtra("title", title)
                .putExtra("button", btn.id).putExtra("run", btn.runId)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (btn.reply) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE
            val pi = PendingIntent.getBroadcast(context, notifId * 4 + i, intent, flags)
            val action = NotificationCompat.Action.Builder(0, btn.label, pi)
            if (btn.reply) action.addRemoteInput(RemoteInput.Builder(KEY_TEXT).setLabel(btn.label).build())
            b.addAction(action.build())
        }
    }

    /** Blocks until a button on [notifId] is pressed or [seconds] pass. Returns {button, text} or null. */
    fun await(notifId: Int, seconds: Int, check: () -> Unit): Map<String, Any?>? {
        val w = Waiter(); waiting[notifId] = w
        try {
            val end = System.currentTimeMillis() + seconds * 1000L
            while (!w.latch.await(150, TimeUnit.MILLISECONDS)) { check(); if (System.currentTimeMillis() > end) return null }
            return mapOf("button" to w.button, "text" to w.text)
        } finally { waiting.remove(notifId) }
    }

    fun press(context: Context, intent: Intent) {
        val notif = intent.getIntExtra("notif", 0)
        val button = intent.getStringExtra("button") ?: return
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_TEXT)?.toString()
        val btn = buttons[intent.getStringExtra("key")]
        context.getSystemService(android.app.NotificationManager::class.java).cancel(notif)
        // A script waiting on this notification gets the press.
        waiting[notif]?.let { w -> w.button = button; w.text = text; w.latch.countDown(); return }
        val db = context.autom8.db
        val target = intent.getStringExtra("run") ?: intent.getStringExtra("owner") ?: return
        val a = db.automation(target) ?: return
        val payload = mutableMapOf<String, Any?>("button" to button, "notification" to intent.getStringExtra("title"), "source" to "notification")
        text?.let { payload["text"] = it }
        btn?.input?.let { payload["input"] = it }
        Scheduler.enqueue(context, a, "manual", payload)
    }
}

/** Notification icons from an emoji/character, an image asset or "none". */
object NotificationIcons {
    private fun glyph(text: String, size: Int, color: Int): android.graphics.Bitmap {
        val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = size * 0.8f; textAlign = android.graphics.Paint.Align.CENTER; this.color = color; typeface = android.graphics.Typeface.DEFAULT_BOLD }
        val y = size / 2f - (p.descent() + p.ascent()) / 2
        android.graphics.Canvas(bmp).drawText(text, size / 2f, y, p)
        return bmp
    }
    private fun asset(context: Context, value: Any?, registry: dev.autom8.core.Registry, size: Int): android.graphics.Bitmap? = runCatching {
        val store = context.autom8.assets
        val a = store.resolve(registry, value); require(a.kind == "image") { "${a.name} is not an image" }
        android.graphics.BitmapFactory.decodeFile(store.file(a).path)?.let { android.graphics.Bitmap.createScaledBitmap(it, size, size * it.height / it.width.coerceAtLeast(1), true) }
    }.getOrNull()

    /** Small status-bar icon: "none" (blank), an emoji/character, an image asset, or null for the Autom8 icon. */
    fun small(context: Context, value: Any?, registry: dev.autom8.core.Registry): androidx.core.graphics.drawable.IconCompat? = when {
        value == null || value == "autom8" -> null
        value == "none" -> androidx.core.graphics.drawable.IconCompat.createWithBitmap(android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888))
        value is String && value.length <= 4 && !value.startsWith("assets.") -> androidx.core.graphics.drawable.IconCompat.createWithBitmap(glyph(value, 96, android.graphics.Color.WHITE))
        else -> asset(context, value, registry, 96)?.let { androidx.core.graphics.drawable.IconCompat.createWithBitmap(it) }
    }
    /** Large colour picture on the right: an emoji/character or an image asset. */
    fun large(context: Context, value: Any?, registry: dev.autom8.core.Registry): android.graphics.Bitmap? = when {
        value == null -> null
        value is String && value.length <= 4 && !value.startsWith("assets.") -> glyph(value, 192, android.graphics.Color.WHITE)
        else -> asset(context, value, registry, 192)
    }
}

class NotificationButtonReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = NotificationButtons.press(context, intent)
}
