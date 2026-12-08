package dev.autom8.system

import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.runtime.mutableStateOf
import dev.autom8.autom8

/**
 * Records what the person does in other apps (via Autom8 UI automation) so the screen agent can replay it.
 * Steps use labels and resource ids, not coordinates, so replays survive small layout changes.
 * Password fields are never recorded: they become a type_secret step to fill in.
 */
object Recorder {
    data class Step(val action: String, val label: String? = null, val resource: String? = null, val app: String? = null, val text: String? = null, val direction: String? = null) {
        fun toMap() = mapOf("action" to action, "label" to label, "resource" to resource, "app" to app, "text" to text, "direction" to direction).filterValues { it != null }
    }
    val recording = mutableStateOf(false)
    val count = mutableStateOf(0)
    private val steps = mutableListOf<Step>()
    private var lastApp: String? = null
    private const val NS = "recordings"
    private val ignored = setOf("dev.autom8", "com.android.systemui", "com.sec.android.app.launcher", "com.google.android.apps.nexuslauncher", "com.samsung.android.biometrics.app.setting")

    fun start(context: Context) {
        steps.clear(); lastApp = null; count.value = 0; recording.value = true
        RecordingNotice.show(context)
    }

    /** Stops and saves the recording as [name] (default "Recording N"). Returns its name, or null if nothing was recorded. */
    fun stop(context: Context, name: String? = null): String? {
        recording.value = false; RecordingNotice.hide(context)
        if (steps.isEmpty()) return null
        val db = context.autom8.db
        val existing = db.values(NS).keys
        val n = (name?.trim()?.ifEmpty { null } ?: "Recording ${existing.size + 1}").let { base -> var x = base; var i = 2; while (x in existing) x = "$base $i".also { i++ }; x }
        db.set(NS, n, mapOf("name" to n, "created" to System.currentTimeMillis(), "steps" to steps.map { it.toMap() }))
        steps.clear()
        return n
    }

    fun all(context: Context): List<Map<String, Any?>> = context.autom8.db.values(NS).values.mapNotNull { it as? Map<*, *> }.map { m -> m.entries.associate { it.key.toString() to it.value } }.sortedByDescending { (it["created"] as? Number)?.toLong() ?: 0 }
    fun get(context: Context, name: String): Map<String, Any?>? = (context.autom8.db.get(NS, name) as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value }
    fun delete(context: Context, name: String) = context.autom8.db.removeValue(NS, name)
    fun rename(context: Context, from: String, to: String) { val r = get(context, from) ?: return; context.autom8.db.set(NS, to, r + mapOf("name" to to)); delete(context, from) }

    private fun label(n: AccessibilityNodeInfo?): String? {
        n ?: return null
        listOfNotNull(n.text, n.contentDescription, if (android.os.Build.VERSION.SDK_INT >= 26) n.hintText else null).firstOrNull { it.isNotBlank() }?.let { return it.toString().trim().take(80) }
        val parts = mutableListOf<String>()
        fun visit(x: AccessibilityNodeInfo?, d: Int) { if (x == null || d > 4 || parts.size >= 3) return; listOfNotNull(x.text, x.contentDescription).firstOrNull { it.isNotBlank() }?.let { parts += it.toString().trim() }; for (i in 0 until x.childCount) visit(x.getChild(i), d + 1) }
        for (i in 0 until n.childCount) visit(n.getChild(i), 1)
        return parts.joinToString(" · ").take(80).ifEmpty { null }
    }

    private fun add(step: Step) {
        // Typing into the same field again replaces the previous text step (only the final text matters).
        val prev = steps.lastOrNull()
        if (step.action == "type" && prev?.action == "type" && prev.resource == step.resource && prev.label == step.label) steps[steps.lastIndex] = step
        else if (step.action == "scroll" && prev?.action == "scroll" && prev.direction == step.direction && prev.resource == step.resource) return
        else steps += step
        count.value = steps.size
    }

    fun onEvent(context: Context, e: AccessibilityEvent) {
        if (!recording.value) return
        val pkg = e.packageName?.toString() ?: return
        if (pkg in ignored || pkg.contains("launcher")) return
        if (pkg != lastApp && e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) { add(Step("open_app", app = pkg)); lastApp = pkg; return }
        if (pkg != lastApp) { add(Step("open_app", app = pkg)); lastApp = pkg }
        val src = e.source
        val res = src?.viewIdResourceName?.substringAfter(":id/")
        when (e.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> add(Step("tap", label(src) ?: e.text.joinToString(" ").ifBlank { null }, res, pkg))
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> add(Step("long_press", label(src) ?: e.text.joinToString(" ").ifBlank { null }, res, pkg))
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                val field = src?.let { if (android.os.Build.VERSION.SDK_INT >= 26) it.hintText?.toString() else null } ?: res
                if (e.isPassword || src?.isPassword == true) add(Step("type_secret", field, res, pkg))
                else add(Step("type", field, res, pkg, e.text.joinToString("").take(2000)))
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                val dir = when { e.scrollDeltaY > 0 -> "down"; e.scrollDeltaY < 0 -> "up"; e.scrollDeltaX > 0 -> "right"; e.scrollDeltaX < 0 -> "left"; e.toIndex > 0 && e.fromIndex > 0 -> "down"; else -> null }
                if (dir != null) add(Step("scroll", resource = res, app = pkg, direction = dir))
            }
        }
    }
}

/** "Recording your actions — Stop" while recording. */
object RecordingNotice {
    private const val ID = 4120
    fun show(context: Context) {
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("recording", "Screen recording for replays", android.app.NotificationManager.IMPORTANCE_LOW))
        val stop = android.app.PendingIntent.getBroadcast(context, ID, android.content.Intent(context, RecordingStopReceiver::class.java), android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val open = android.app.PendingIntent.getActivity(context, ID + 1, android.content.Intent(context, dev.autom8.MainActivity::class.java).putExtra("recordings", true).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP), android.app.PendingIntent.FLAG_IMMUTABLE)
        nm.notify(ID, androidx.core.app.NotificationCompat.Builder(context, "recording").setSmallIcon(dev.autom8.R.drawable.ic_autom8).setContentTitle("Recording your steps")
            .setContentText("Do the task in any app, then tap Stop. Passwords aren't recorded.").setOngoing(true).setContentIntent(open).addAction(0, "Stop", stop).build())
    }
    fun hide(context: Context) = context.getSystemService(android.app.NotificationManager::class.java).cancel(ID)
}

class RecordingStopReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: android.content.Intent) {
        val name = Recorder.stop(context)
        android.widget.Toast.makeText(context, if (name != null) "Saved “$name” (Settings → Screen agent)" else "Nothing was recorded", android.widget.Toast.LENGTH_LONG).show()
    }
}
