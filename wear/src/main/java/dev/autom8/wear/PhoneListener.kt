package dev.autom8.wear

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.VibrationEffect
import android.os.Vibrator
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject

/** Everything the phone sends the watch: things to do (buzz, show, ask, speak, measure) and what to keep (the list of automations, which sensors to watch). */
class PhoneListener : WearableListenerService() {
    override fun onMessageReceived(e: MessageEvent) {
        val o = runCatching { JSONObject(String(e.data)) }.getOrDefault(JSONObject())
        when (e.path.removePrefix("/a8/")) {
            // A long answer comes in pieces (one message can only carry so much).
            "piece" -> Link.piece(o)?.let { Link.answered(it) }
            "reply" -> Link.answered(o)
            "vibrate" -> buzz(this, o)
            "play" -> runCatching { Sound.fromPhone(this, o) }
            // Try the time buzz now, with the settings as they are on the phone this moment (and a made-up time if given).
            "taptime" -> runCatching { TapTime.buzz(this, o.optJSONObject("settings") ?: Link.config(this).optJSONObject("tapTime") ?: JSONObject(), o.optInt("hour", -1).takeIf { it >= 0 }, o.optInt("minute", -1).takeIf { it >= 0 }) }
            // The phone carries a newer copy of this app: fetch it and install it.
            "update" -> Update.offered(applicationContext, o)
            "notify", "ask", "find" -> startActivity(Intent(this, AlertActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("kind", e.path.removePrefix("/a8/")).putExtra("data", o.toString()))
            "speak" -> Voice.say(applicationContext, o.optString("text"))
            "measure" -> SensorService.measure(this, o.optString("id"))
            "status" -> Thread { Link.send(applicationContext, "status", Status.now(applicationContext).put("id", o.optString("id"))) }.start()
        }
    }
    override fun onDataChanged(events: DataEventBuffer) {
        for (ev in events) {
            val item = ev.dataItem; val map = runCatching { DataMapItem.fromDataItem(item).dataMap }.getOrNull() ?: continue
            when (item.uri.path) {
                // Only what actually changed is acted on: redrawing the tile and restarting the sensors each cost a wake-up.
                "/a8/automations" -> { val json = map.getString("json", "[]"); fun shape(j: String?) = Link.automationsShape(j)
                    val changed = shape(json) != shape(getSharedPreferences("autom8", MODE_PRIVATE).getString("automations", "[]"))
                    Link.saveAutomations(this, json); if (changed) runCatching { androidx.wear.tiles.TileService.getUpdater(this).requestUpdate(QuickTile::class.java) } }
                // Sound files an add-on plays on the watch (see Sound.Clips).
                "/a8/sounds" -> runCatching { Sound.Clips.sync(this, map) }
                "/a8/config" -> { val json = map.getString("json", "{}"); val was = Link.config(this).toString(); Link.saveConfig(this, json)
                    if (runCatching { JSONObject(json).toString() }.getOrDefault(json) == was) continue
                    SensorService.sync(this); PassiveService.sync(this); runCatching { androidx.wear.tiles.TileService.getUpdater(this).requestUpdate(QuickTile::class.java) } }
            }
        }
    }
    companion object {
        fun buzz(c: Context, o: JSONObject) {
            val v = c.getSystemService(Vibrator::class.java)
            val p = o.optJSONArray("pattern")
            val effect = if (p != null && p.length() > 0) VibrationEffect.createWaveform(longArrayOf(0) + (0 until p.length()).map { p.optLong(it).coerceIn(0, 5000) }.toLongArray(), -1)
                else VibrationEffect.createOneShot(o.optLong("ms", 350).coerceIn(20, 5000), VibrationEffect.DEFAULT_AMPLITUDE)
            runCatching { v.vibrate(effect) }
        }
    }
}

/** After the watch restarts (or the app is updated): pick the sensors back up. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        SensorService.sync(context); PassiveService.sync(context)
        // Just updated: the phone is told which version is here now (it stops offering the update, and sends its settings again).
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) { val app = context.applicationContext; val wait = goAsync()
            Thread { runCatching { Link.send(app, "hello", Status.now(app)) }; wait.finish() }.start() }
    }
}

/** The watch's own state, for the phone (watch.status() and the Watch page in Autom8). */
object Status {
    fun now(c: Context): JSONObject {
        val bm = c.getSystemService(android.os.BatteryManager::class.java)
        val p = c.getSharedPreferences("autom8", Context.MODE_PRIVATE)
        return JSONObject().put("battery", bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)).put("charging", bm.isCharging)
            .put("onWrist", if (p.contains("onWrist")) p.getBoolean("onWrist", true) else JSONObject.NULL)
            .put("heartRate", p.getInt("hr", 0).takeIf { it > 0 } ?: JSONObject.NULL).put("heartRateAt", p.getLong("hrAt", 0))
            .put("steps", p.getInt("steps", -1).takeIf { it >= 0 } ?: JSONObject.NULL).put("model", android.os.Build.MODEL).put("time", System.currentTimeMillis())
            .put("version", Update.version(c)).put("versionName", runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull() ?: "").put("canUpdate", true).put("tapBinary", true).put("play", Sound.VERSION).put("tapSound", true).put("tapCancel", true).put("speaker", c.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_AUDIO_OUTPUT)).put("amplitude", runCatching { c.getSystemService(android.os.Vibrator::class.java).hasAmplitudeControl() }.getOrDefault(false))
            .put("liftBy", p.getString("liftBy", "")).put("lift", TapTime.last(c) ?: JSONObject.NULL)
    }
}

/** The watch speaking (its own text-to-speech), for watch.speak(). */
object Voice {
    private var tts: android.speech.tts.TextToSpeech? = null
    @Volatile private var ready = false
    fun say(c: Context, text: String) {
        if (text.isBlank()) return
        val t = tts
        if (t != null && ready) { t.speak(text.take(900), android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "a8"); return }
        tts = android.speech.tts.TextToSpeech(c.applicationContext) { status -> if (status == android.speech.tts.TextToSpeech.SUCCESS) { ready = true; tts?.speak(text.take(900), android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "a8") } }
    }
}
