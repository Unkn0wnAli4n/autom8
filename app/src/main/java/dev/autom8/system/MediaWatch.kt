package dev.autom8.system

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * The "media.changed" trigger: something started or stopped playing, the track changed, or the player jumped
 * (a skip back to the start, a seek), or the player sent the cover or length a moment after the title ("art"). Plain progress while a track plays doesn't count: anyone showing a
 * position works it out from `position`, `playing` and `at` in the event.
 *
 * Runs while Autom8 has notification access (Android only lets a notification listener see other apps' players).
 */
object MediaWatch {
    const val TRIGGER = "media.changed"
    private val main = Handler(Looper.getMainLooper())
    private var manager: MediaSessionManager? = null
    private var component: ComponentName? = null
    private var app: Context? = null
    private val watched = mutableMapOf<MediaSession, MediaController.Callback>()
    private var last: Snapshot? = null
    private val pending = Runnable { report() }

    private data class MediaSession(val token: android.media.session.MediaSession.Token)
    private data class Snapshot(val app: String?, val title: String?, val artist: String?, val playing: Boolean, val duration: Long, val art: Boolean, val expected: Long, val stopped: Boolean = false)

    fun start(context: Context) = main.post {
        if (manager != null) return@post
        val c = context.applicationContext; app = c
        val m = c.getSystemService(MediaSessionManager::class.java) ?: return@post
        val comp = ComponentName(c, dev.autom8.runtime.NotificationEvents::class.java)
        runCatching { m.addOnActiveSessionsChangedListener(sessionsChanged, comp, main) }.onFailure { return@post }
        manager = m; component = comp
        follow(runCatching { m.getActiveSessions(comp) }.getOrNull().orEmpty())
    }

    fun stop() = main.post {
        runCatching { manager?.removeOnActiveSessionsChangedListener(sessionsChanged) }
        watched.forEach { (_, cb) -> controllers.remove(cb)?.let { runCatching { it.unregisterCallback(cb) } } }
        watched.clear(); controllers.clear(); manager = null; last = null
    }

    private val controllers = mutableMapOf<MediaController.Callback, MediaController>()
    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { list -> follow(list.orEmpty()); soon(50) }

    private fun follow(list: List<MediaController>) {
        val now = list.map { MediaSession(it.sessionToken) }.toSet()
        watched.keys.filter { it !in now }.forEach { k -> watched.remove(k)?.let { cb -> controllers.remove(cb)?.let { runCatching { it.unregisterCallback(cb) } } } }
        list.filter { MediaSession(it.sessionToken) !in watched }.forEach { c ->
            val cb = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) = soon(160)
                override fun onPlaybackStateChanged(state: PlaybackState?) = soon(50)
                override fun onSessionDestroyed() = soon(30)
            }
            runCatching { c.registerCallback(cb, main) }.onSuccess { watched[MediaSession(c.sessionToken)] = cb; controllers[cb] = c }
        }
    }

    /** Players send several changes at once (title, then cover, then state). Play, pause and a player closing are told almost at once; a new title waits a moment for the rest to arrive (a cover that comes later is told as "art"). */
    private fun soon(ms: Long) { main.removeCallbacks(pending); main.postDelayed(pending, ms) }

    private fun report() {
        val c = app ?: return
        val m = manager ?: return
        val list = runCatching { m.getActiveSessions(component) }.getOrNull().orEmpty()
        val s = PhoneFeatures.pick(list)
        val md = s?.metadata
        val ps = s?.playbackState
        val playing = ps?.state == PlaybackState.STATE_PLAYING
        val ended = ps?.state == PlaybackState.STATE_STOPPED || ps?.state == PlaybackState.STATE_NONE || ps?.state == PlaybackState.STATE_ERROR
        val position = PhoneFeatures.positionMs(ps)
        val duration = md?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 } ?: 0L
        val art = md != null && (md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) != null || md.getBitmap(MediaMetadata.METADATA_KEY_ART) != null || md.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI) != null || md.getString(MediaMetadata.METADATA_KEY_ART_URI) != null)
        val snap = Snapshot(s?.packageName, md?.getString(MediaMetadata.METADATA_KEY_TITLE), md?.getString(MediaMetadata.METADATA_KEY_ARTIST), playing, duration, art, position, s != null && ended)
        val before = last
        // Unchanged except for time passing (or a few hundred ms of drift): not news.
        if (before != null && before.copy(expected = 0) == snap.copy(expected = 0) && kotlin.math.abs(drift(before) - position) < 2500) return
        last = snap.copy(expected = position)
        lastAt = SystemClock.elapsedRealtime()
        if (s == null && before == null) return
        val what = when {
            s == null || snap.title == null || ended -> "stopped"
            before == null || before.app != snap.app || before.title != snap.title || before.artist != snap.artist -> "track"
            before.playing != snap.playing -> if (playing) "playing" else "paused"
            before.art != snap.art || before.duration != snap.duration -> "art"
            else -> "jumped"
        }
        dev.autom8.runtime.Scheduler.dispatch(c, TRIGGER, mapOf(
            "change" to what, "remote" to (s?.playbackInfo?.playbackType == android.media.session.MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE), "app" to s?.packageName, "appName" to s?.packageName?.let { PhoneFeatures.appLabel(c, it) },
            "title" to snap.title, "artist" to snap.artist, "album" to md?.getString(MediaMetadata.METADATA_KEY_ALBUM),
            "playing" to playing, "position" to position / 1000.0, "duration" to if (duration > 0) duration / 1000.0 else null,
            "at" to System.currentTimeMillis(), "canSeek" to ((ps?.actions ?: 0L) and PlaybackState.ACTION_SEEK_TO != 0L)))
    }

    private var lastAt = 0L
    /** Where the last reported track should be by now, if it kept playing. */
    private fun drift(s: Snapshot) = if (s.playing) s.expected + (SystemClock.elapsedRealtime() - lastAt) else s.expected
}
