package dev.autom8.system

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.StatusBarNotification
import dev.autom8.messaging.MessageNotificationAccess

/**
 * Acting on other apps' notifications (needs Notification access): list them, reply through their reply box, press
 * one of their buttons, open, dismiss or snooze them. Notifications are addressed by key (event.key in a
 * Notification received trigger, or from notifications.list).
 */
object NotificationActions {
    /** The connected listener; after an update or restart Android may not have reconnected it yet, so ask it to and wait a moment. */
    private fun listener(): android.service.notification.NotificationListenerService {
        MessageNotificationAccess.current?.let { return it }
        val ctx = appContext ?: error("Turn on Notification access for Autom8 (Settings → Notifications) to act on notifications")
        val granted = android.provider.Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners").orEmpty().contains(ctx.packageName)
        check(granted) { "Turn on Notification access for Autom8 (Settings → Notifications) to act on notifications" }
        runCatching { android.service.notification.NotificationListenerService.requestRebind(android.content.ComponentName(ctx, dev.autom8.runtime.NotificationEvents::class.java)) }
        repeat(40) { MessageNotificationAccess.current?.let { return it }; Thread.sleep(100) }
        error("Android hasn't reconnected Autom8's notification access yet; try again in a moment (or toggle it off and on in Settings → Notifications)")
    }
    fun ensureConnected(context: Context) {
        if (MessageNotificationAccess.current != null) return
        val granted = android.provider.Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty().contains(context.packageName)
        if (granted) runCatching { android.service.notification.NotificationListenerService.requestRebind(android.content.ComponentName(context, dev.autom8.runtime.NotificationEvents::class.java)) }
    }
    @Volatile private var appContext: Context? = null
    fun init(context: Context) { appContext = context.applicationContext }

    private fun find(key: String): StatusBarNotification = listener().activeNotifications.orEmpty().firstOrNull { it.key == key }
        ?: error("That notification is gone (it was dismissed or replaced)")

    fun describe(context: Context, sbn: StatusBarNotification): Map<String, Any?> {
        val n = sbn.notification; val e = n.extras
        val label = PhoneFeatures.appLabel(context, sbn.packageName)
        // A conversation: who said what (the last few lines), whether it's a group, and whether the newest line is the user's own.
        val style = runCatching { androidx.core.app.NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) }.getOrNull()
        val lines = style?.messages.orEmpty().filter { !it.text.isNullOrBlank() }.takeLast(8)
        val title0 = e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val group = style?.isGroupConversation == true || e.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) || lines.mapNotNull { it.person?.name?.toString() }.distinct().size > 1 || Regex(".+ @ .+|.+: .+").matches(title0) && style?.conversationTitle != null
        return mapOf(
            "conversation" to (style != null), "group" to group, "groupName" to (if (group) (style?.conversationTitle?.toString() ?: title0) else null),
            "sender" to lines.lastOrNull()?.person?.name?.toString(), "lastFromMe" to (lines.isNotEmpty() && lines.last().person == null),
            "thread" to lines.map { (it.person?.name?.toString() ?: "Me") + ": " + it.text.toString().take(300) },
            "summary" to (n.flags and Notification.FLAG_GROUP_SUMMARY != 0),
            "key" to sbn.key, "package" to sbn.packageName, "appName" to label,
            "title" to e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(),
            "text" to (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty().take(2000),
            "time" to sbn.postTime, "ongoing" to sbn.isOngoing, "clearable" to sbn.isClearable,
            "actions" to n.actions.orEmpty().map { it.title?.toString().orEmpty() },
            "canReply" to n.actions.orEmpty().any { a -> a.remoteInputs.orEmpty().any { it.allowFreeFormInput } },
        ) + live(sbn, context)
    }

    /**
     * What an ongoing notification is keeping track of: its category ("alarm", "progress", "navigation", "call",
     * "stopwatch", "transport"…), a clock it shows ({start} counting up from, or {ends} counting down to, in ms
     * since 1970), a bar ({value, max} or indeterminate), and its small line (subText). Empty bits are left out.
     */
    fun live(sbn: android.service.notification.StatusBarNotification, context: Context? = null): Map<String, Any?> {
        val n = sbn.notification; val e = n.extras
        val out = mutableMapOf<String, Any?>("category" to n.category, "subText" to e.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString())
        if (e.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false) && n.`when` > 0) {
            out["clock"] = if (e.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false)) mapOf("ends" to n.`when`) else mapOf("start" to n.`when`)
        }
        val max = e.getInt(Notification.EXTRA_PROGRESS_MAX, 0); val indeterminate = e.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)
        if (max > 0 || indeterminate) out["progress"] = mapOf("value" to e.getInt(Notification.EXTRA_PROGRESS, 0), "max" to max, "indeterminate" to indeterminate)
        if (n.color != 0 && n.color != Notification.COLOR_DEFAULT) out["color"] = String.format("#%06x", n.color and 0xffffff)
        // Longer words and Android 16 live-update details: the short status chip ("5 min"), whether it asks to be shown as live, the bar's marks.
        e.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.takeIf { it.isNotBlank() }?.let { out["bigText"] = it.take(600) }
        e.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()?.takeIf { it.isNotBlank() }?.let { out["bigTitle"] = it.take(200) }
        e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.mapNotNull { it?.toString()?.takeIf { s -> s.isNotBlank() } }?.take(8)?.takeIf { it.isNotEmpty() }?.let { out["lines"] = it }
        e.getCharSequence("android.shortCriticalText")?.toString()?.takeIf { it.isNotBlank() }?.let { out["shortText"] = it.take(40) }
        if (n.flags and 0x00040000 != 0 || e.getBoolean("android.requestPromotedOngoing", false)) out["live"] = true
        e.getString(Notification.EXTRA_TEMPLATE)?.substringAfterLast('$')?.let { out["style"] = it }
        if (n.`when` > 0) out["when"] = n.`when`
        runCatching { @Suppress("DEPRECATION") (e.getParcelableArrayList<android.os.Bundle>("android.progressPoints"))?.mapNotNull { b -> b.getInt("position", -1).takeIf { it >= 0 } }?.takeIf { it.isNotEmpty() }?.let { out["marks"] = it } }
        // Apps that draw their own notification (Clock timers and stopwatches, some recorders) keep the clock and words in that drawing, not in the extras.
        if (context != null && (n.contentView != null || n.bigContentView != null)) runCatching { drawn(context, sbn) }.getOrNull()?.let { d ->
            if (out["clock"] == null) d["clock"]?.let { out["clock"] = it }
            if (out["progress"] == null) d["progress"]?.let { out["progress"] = it }
            val texts = (d["texts"] as? List<*>).orEmpty().map { it.toString() }
            if (e.getCharSequence(Notification.EXTRA_TITLE).isNullOrBlank()) texts.getOrNull(0)?.let { out["title"] = it }
            if (e.getCharSequence(Notification.EXTRA_TEXT).isNullOrBlank()) texts.drop(1).take(3).joinToString(" · ").takeIf { it.isNotBlank() }?.let { out["text"] = it.take(300) }
            if (texts.isNotEmpty()) out["texts"] = texts
        }
        return out.filterValues { it != null }
    }

    private val drawnCache = android.util.LruCache<String, Map<String, Any?>>(24)
    /** What an app's own notification drawing shows: its running clock, its words and its bar (made the way a home screen makes a widget, never shown). */
    private fun drawn(context: Context, sbn: android.service.notification.StatusBarNotification): Map<String, Any?> {
        val id = "${sbn.key}:${sbn.postTime}:${sbn.notification.`when`}"
        drawnCache.get(id)?.let { return it }
        val main = android.os.Looper.getMainLooper()
        var result: Map<String, Any?> = emptyMap()
        val work = Runnable { runCatching {
            val views = sbn.notification.contentView ?: sbn.notification.bigContentView ?: return@runCatching
            val root = views.apply(context, android.widget.FrameLayout(context))
            val texts = mutableListOf<String>(); var clock: Map<String, Any?>? = null; var progress: Map<String, Any?>? = null
            fun walk(v: android.view.View) {
                if (v.visibility != android.view.View.VISIBLE) return
                when (v) {
                    is android.widget.Chronometer -> if (clock == null) {
                        val started = runCatching { android.widget.Chronometer::class.java.getDeclaredField("mStarted").apply { isAccessible = true }.getBoolean(v) }.getOrDefault(true)
                        val shift = v.base - android.os.SystemClock.elapsedRealtime(); val wall = System.currentTimeMillis()
                        val down = android.os.Build.VERSION.SDK_INT >= 24 && v.isCountDown
                        clock = when {
                            !started -> mapOf("paused" to true, "left" to (if (down) shift else -shift).coerceAtLeast(0) / 1000.0, "down" to down)
                            down -> mapOf("ends" to wall + shift)
                            else -> mapOf("start" to wall + shift)
                        }
                    }
                    is android.widget.TextView -> v.text?.toString()?.trim()?.takeIf { it.isNotEmpty() && texts.size < 10 }?.let { texts += it }
                    is android.widget.ProgressBar -> if (progress == null && v.javaClass == android.widget.ProgressBar::class.java) progress = mapOf("value" to v.progress, "max" to v.max, "indeterminate" to v.isIndeterminate)
                }
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(root)
            result = mapOf("clock" to clock, "progress" to progress, "texts" to texts)
        } }
        if (android.os.Looper.myLooper() == main) work.run() else {
            val done = java.util.concurrent.CountDownLatch(1)
            android.os.Handler(main).post { work.run(); done.countDown() }
            done.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        drawnCache.put(id, result)
        return result
    }

    /** Active notifications from other apps, newest first; [app] narrows to one package. */
    fun list(context: Context, app: String?): List<Map<String, Any?>> = also { init(context) }.listener().activeNotifications.orEmpty()
        .filter { it.packageName != context.packageName && (app == null || it.packageName == app) }
        .sortedByDescending { it.postTime }.map { describe(context, it) }

    /** Types [text] into the notification's reply box (the action called [action], else the first that takes text) and sends it. */
    fun reply(context: Context, key: String, text: String, action: String?): Map<String, Any?> {
        init(context)
        require(text.isNotBlank()) { "Nothing to reply" }
        val sbn = find(key)
        val a = sbn.notification.actions.orEmpty().filter { it.remoteInputs.orEmpty().any { r -> r.allowFreeFormInput } }
            .let { list -> action?.let { want -> list.firstOrNull { it.title?.toString().equals(want, true) } } ?: list.firstOrNull() }
            ?: error("This notification has no reply box")
        val intent = Intent(); val results = Bundle()
        a.remoteInputs.orEmpty().forEach { results.putCharSequence(it.resultKey, text) }
        RemoteInput.addResultsToIntent(a.remoteInputs, intent, results)
        a.actionIntent.send(context, 0, intent)
        return mapOf("sent" to true, "action" to a.title?.toString())
    }

    /** Presses one of the notification's buttons by its label ("Mark as read", "Archive", "Snooze"…). */
    fun press(context: Context, key: String, label: String): Map<String, Any?> {
        init(context)
        val sbn = find(key)
        val a = sbn.notification.actions.orEmpty().let { list -> list.firstOrNull { it.title?.toString().equals(label, true) } ?: list.firstOrNull { it.title?.toString()?.contains(label, true) == true } }
            ?: error("No “$label” button. It has: ${sbn.notification.actions.orEmpty().joinToString { it.title.toString() }.ifEmpty { "no buttons" }}")
        a.actionIntent.send()
        return mapOf("pressed" to a.title?.toString())
    }

    /** Opens what the notification opens when tapped. */
    fun open(key: String) {
        val sbn = find(key)
        val pi = sbn.notification.contentIntent ?: error("Tapping this notification does nothing")
        if (android.os.Build.VERSION.SDK_INT >= 34) pi.send(null, 0, null, null, null, null,
            android.app.ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle())
        else pi.send()
        if (sbn.notification.flags and Notification.FLAG_AUTO_CANCEL != 0) runCatching { listener().cancelNotification(key) }
    }

    fun dismiss(key: String) = listener().cancelNotification(key)
    /** The big picture on an app's notification (a player's cover, a sender's face), newest first; null when it has none. */
    fun picture(context: Context, pkg: String): android.graphics.Bitmap? {
        init(context)
        val n = listener().activeNotifications.orEmpty().filter { it.packageName == pkg && it.notification.getLargeIcon() != null }.maxByOrNull { it.postTime } ?: return null
        val d = n.notification.getLargeIcon()?.loadDrawable(context) ?: return null
        (d as? android.graphics.drawable.BitmapDrawable)?.bitmap?.let { return it }
        val w = d.intrinsicWidth.coerceIn(1, 512); val h = d.intrinsicHeight.coerceIn(1, 512)
        return android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888).also { d.setBounds(0, 0, w, h); d.draw(android.graphics.Canvas(it)) }
    }
    fun dismissAll(app: String?) { val l = listener(); l.activeNotifications.orEmpty().filter { it.isClearable && (app == null || it.packageName == app) }.forEach { l.cancelNotification(it.key) } }
    fun snooze(key: String, minutes: Int) = listener().snoozeNotification(key, minutes.coerceIn(1, 24 * 60) * 60_000L)

    @Suppress("unused") private fun PendingIntent.sendQuietly() = runCatching { send() }
}
