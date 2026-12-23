package dev.autom8.system

import android.Manifest
import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.os.*
import android.provider.AlarmClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Phone features beyond the basics: edge lighting, haptics, torch, screen, clipboard, media, Do Not Disturb, alarms. */
object PhoneFeatures {
    private val main = Handler(Looper.getMainLooper())
    private fun list(v: Any?): List<Any?> = (v as? Map<*, *>)?.entries?.sortedBy { (it.key as? Number)?.toInt() ?: 0 }?.map { it.value } ?: (v as? List<*>) ?: emptyList()

    // ------------------------------------------------------------ Edge lighting

    /** A glowing border following the screen's rounded corners, drawn as an accessibility overlay above every app. */
    private class EdgeView(context: Context, val colors: IntArray, val line: Float, val style: String, val radius: Float) : View(context) {
        var phase = 0f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.STROKE; strokeWidth = line; strokeCap = Paint.Cap.ROUND }
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.STROKE; strokeWidth = line * 3; maskFilter = BlurMaskFilter(line * 2, BlurMaskFilter.Blur.NORMAL) }
        init { setLayerType(LAYER_TYPE_SOFTWARE, null) }
        override fun onDraw(c: Canvas) {
            val w = getWidth().toFloat(); val h = getHeight().toFloat()
            val inset = line / 2
            val r = RectF(inset, inset, w - inset, h - inset)
            val path = Path().apply { addRoundRect(r, radius, radius, Path.Direction.CW) }
            val shader: Shader = when (style) {
                "rainbow", "flow" -> SweepGradient(w / 2f, h / 2f, if (style == "rainbow") intArrayOf(0xFFFF5252.toInt(), 0xFFFFD740.toInt(), 0xFF69F0AE.toInt(), 0xFF40C4FF.toInt(), 0xFFB388FF.toInt(), 0xFFFF5252.toInt())
                    else (colors.toList() + listOf(Color.TRANSPARENT, Color.TRANSPARENT) + colors.first()).toIntArray(), null).apply { setLocalMatrix(Matrix().apply { setRotate(phase * 360f, w / 2f, h / 2f) }) }
                else -> if (colors.size > 1) SweepGradient(w / 2f, h / 2f, (colors.toList() + colors.first()).toIntArray(), null) else LinearGradient(0f, 0f, 1f, 1f, colors[0], colors[0], Shader.TileMode.CLAMP)
            }
            val alpha = when (style) { "pulse" -> (0.35f + 0.65f * (0.5f + 0.5f * Math.sin(phase * Math.PI * 2 * 2).toFloat())); else -> 1f }
            glow.shader = shader; paint.shader = shader
            glow.alpha = (alpha * 160).toInt(); paint.alpha = (alpha * 255).toInt()
            c.drawPath(path, glow); c.drawPath(path, paint)
        }
    }

    fun edgeLight(context: Context, args: Map<*, *>): Map<String, Any?> {
        val service = ScreenAdapter.current ?: error("Edge lighting draws over other apps through Autom8 UI automation: turn it on in Settings → Accessibility")
        val colors = (list(args["colors"]).ifEmpty { listOf(args["color"] ?: "#8e7cf0") }).map { Renderer.color(it) }.toIntArray()
        val seconds = ((args["seconds"] as? Number)?.toDouble() ?: 4.0).coerceIn(0.5, 60.0)
        val width = ((args["width"] as? Number)?.toFloat() ?: 10f).coerceIn(2f, 60f)
        val style = (args["style"] as? String ?: "pulse").lowercase().also { require(it in setOf("pulse", "solid", "flow", "rainbow")) { "style is pulse, solid, flow or rainbow" } }
        if (args["wake"] == true) wake(context, seconds)
        val m = service.resources.displayMetrics
        val radius = (if (Build.VERSION.SDK_INT >= 31) service.getSystemService(WindowManager::class.java).currentWindowMetrics.windowInsets.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat() else null) ?: (m.density * 40)
        val done = CountDownLatch(1)
        main.post {
            val wm = service.getSystemService(WindowManager::class.java)
            val view = EdgeView(service, colors, width, style, radius)
            val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
                if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            runCatching { wm.addView(view, lp) }.onFailure { done.countDown(); return@post }
            ValueAnimator.ofFloat(0f, (seconds / 1.5).toFloat()).apply {
                duration = (seconds * 1000).toLong(); interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener { view.phase = (it.animatedValue as Float) % 1f; view.alpha = if (it.animatedFraction > 0.9f) (1 - it.animatedFraction) * 10 else minOf(1f, it.animatedFraction * 12); view.invalidate() }
                addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(a: android.animation.Animator) { runCatching { wm.removeView(view) }; done.countDown() } })
                start()
            }
        }
        if (args["wait"] == true) done.await((seconds * 1000).toLong() + 2000, TimeUnit.MILLISECONDS)
        return mapOf("shown" to true)
    }

    // ------------------------------------------------------------ Haptics, torch, screen

    fun vibrate(context: Context, args: Map<*, *>): Map<String, Any?> {
        val v = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java).defaultVibrator else @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)
        check(v.hasVibrator()) { "No vibrator is available" }
        val effect = args["effect"] as? String
        val amplitude = (args["strength"] as? Number)?.let { (it.toDouble().coerceIn(0.0, 1.0) * 254 + 1).toInt() } ?: VibrationEffect.DEFAULT_AMPLITUDE
        val e = when {
            effect != null -> VibrationEffect.createPredefined(when (effect) { "click" -> VibrationEffect.EFFECT_CLICK; "double" -> VibrationEffect.EFFECT_DOUBLE_CLICK; "heavy" -> VibrationEffect.EFFECT_HEAVY_CLICK; "tick" -> VibrationEffect.EFFECT_TICK; else -> error("effect is click, double, heavy or tick") })
            args["pattern"] != null -> {
                val p = list(args["pattern"]).map { (it as Number).toLong().coerceIn(0, 5000) }; require(p.isNotEmpty() && p.sum() <= 30_000) { "pattern: on/off milliseconds, up to 30 s in total" }
                val timings = (listOf(0L) + p).toLongArray()
                VibrationEffect.createWaveform(timings, IntArray(timings.size) { if (it % 2 == 1) amplitude else 0 }, -1)
            }
            else -> VibrationEffect.createOneShot(((args["milliseconds"] as? Number)?.toLong() ?: 300).coerceIn(1, 5000), amplitude)
        }
        v.vibrate(e); return mapOf("vibrated" to true)
    }

    private fun torchCamera(context: Context): Pair<CameraManager, String> {
        require(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) { "Camera permission required in Settings → Permissions" }
        val m = context.getSystemService(CameraManager::class.java)
        return m to (m.cameraIdList.firstOrNull { m.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true } ?: error("No torch available"))
    }

    /** Torch on/off with an optional brightness 0–1 (Android 13+ phones with adjustable torches). */
    fun torch(context: Context, on: Boolean, level: Double?): Map<String, Any?> {
        val (m, id) = torchCamera(context)
        val max = if (Build.VERSION.SDK_INT >= 33) m.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1 else 1
        if (on && level != null && max > 1 && Build.VERSION.SDK_INT >= 33) m.turnOnTorchWithStrengthLevel(id, (level.coerceIn(0.0, 1.0) * (max - 1) + 1).toInt())
        else m.setTorchMode(id, on)
        return mapOf("on" to on, "levels" to max)
    }

    fun flash(context: Context, args: Map<*, *>, check: () -> Unit): Map<String, Any?> {
        val times = ((args["times"] as? Number)?.toInt() ?: 3).coerceIn(1, 50)
        val on = ((args["on"] as? Number)?.toLong() ?: 150).coerceIn(30, 3000); val off = ((args["off"] as? Number)?.toLong() ?: 150).coerceIn(30, 3000)
        val (m, id) = torchCamera(context)
        try { repeat(times) { check(); m.setTorchMode(id, true); Thread.sleep(on); m.setTorchMode(id, false); Thread.sleep(off) } } finally { runCatching { m.setTorchMode(id, false) } }
        return mapOf("flashed" to times)
    }

    @Suppress("DEPRECATION")
    fun wake(context: Context, seconds: Double): Map<String, Any?> {
        val pm = context.getSystemService(PowerManager::class.java)
        if (!pm.isInteractive) pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE, "autom8:wake").acquire((seconds * 1000).toLong().coerceIn(500, 600_000))
        return mapOf("screenOn" to true)
    }

    fun toast(context: Context, text: String, long: Boolean) { main.post { android.widget.Toast.makeText(context, text.take(500), if (long) android.widget.Toast.LENGTH_LONG else android.widget.Toast.LENGTH_SHORT).show() } }

    // ------------------------------------------------------------ Clipboard

    fun setClipboard(context: Context, text: String) {
        val done = CountDownLatch(1)
        main.post { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Autom8", text)); done.countDown() }
        done.await(3, TimeUnit.SECONDS)
    }
    /** Android only lets the app in front (or the keyboard) read the clipboard; from the background this is usually empty. */
    fun getClipboard(context: Context): String? {
        val done = CountDownLatch(1); var text: String? = null
        main.post { text = context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString(); done.countDown() }
        done.await(3, TimeUnit.SECONDS); return text
    }

    // ------------------------------------------------------------ Media

    private fun sessions(context: Context) = runCatching {
        context.getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(context, dev.autom8.runtime.NotificationEvents::class.java))
    }.getOrElse { error("Media control needs Autom8's notification access (Settings → Messaging → step 1)") }

    /** The player that matters: one that is playing, else the newest. */
    fun pick(list: List<android.media.session.MediaController>): android.media.session.MediaController? =
        list.firstOrNull { it.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING } ?: list.firstOrNull()

    /** Where the track is now: players report a position at a moment, and it moves on while playing. */
    fun positionMs(ps: android.media.session.PlaybackState?): Long {
        ps ?: return 0
        val base = ps.position.coerceAtLeast(0)
        if (ps.state != android.media.session.PlaybackState.STATE_PLAYING || ps.lastPositionUpdateTime <= 0) return base
        return base + ((android.os.SystemClock.elapsedRealtime() - ps.lastPositionUpdateTime) * ps.playbackSpeed.coerceAtLeast(0f)).toLong()
    }

    /** Jumps in what is playing: to [seconds] from the start, or by [by] seconds (negative goes back). */
    fun seek(context: Context, seconds: Double?, by: Double?): Map<String, Any?> {
        val s = pick(sessions(context)) ?: error("Nothing is playing")
        val now = positionMs(s.playbackState)
        val duration = s.metadata?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 }
        var to = when { seconds != null -> (seconds * 1000).toLong(); by != null -> now + (by * 1000).toLong(); else -> error("Give seconds (where to) or by (how far)") }
        to = to.coerceAtLeast(0); if (duration != null) to = to.coerceAtMost(duration - 500)
        if ((s.playbackState?.actions ?: 0L) and android.media.session.PlaybackState.ACTION_SEEK_TO == 0L) error("${appLabel(context, s.packageName)} doesn't allow jumping within a track")
        s.transportControls.seekTo(to)
        return mapOf("position" to to / 1000.0, "app" to s.packageName)
    }

    fun media(context: Context, action: String): Map<String, Any?> {
        val code = when (action) { "play" -> KeyEvent.KEYCODE_MEDIA_PLAY; "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE; "toggle" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE; "next" -> KeyEvent.KEYCODE_MEDIA_NEXT; "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS; "stop" -> KeyEvent.KEYCODE_MEDIA_STOP; else -> error("Unknown media action") }
        val session = pick(sessions(context))
        if (session != null) {
            val t = session.transportControls
            when (action) { "play" -> t.play(); "pause" -> t.pause(); "next" -> t.skipToNext(); "previous" -> t.skipToPrevious(); "stop" -> t.stop()
                else -> if (session.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING) t.pause() else t.play() }
        } else {
            val am = context.getSystemService(AudioManager::class.java)
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        return mapOf("sent" to action, "app" to session?.packageName)
    }

    /** An app's name as its icon is labelled; when Android won't say (an app with no launcher icon), the last word of its package, capitalised: never "com.x.y". */
    fun appLabel(context: Context, pkg: String): String =
        runCatching { context.packageManager.let { pm -> pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } }.getOrNull()?.takeIf { it.isNotBlank() && it != pkg }
            ?: pkg.substringAfterLast('.').replace('_', ' ').replaceFirstChar { it.uppercase() }.ifBlank { pkg }

    private fun dataUri(bitmap: android.graphics.Bitmap, size: Int, jpeg: Boolean): String {
        val side = size.coerceIn(16, 512); val scale = side.toFloat() / maxOf(bitmap.width, bitmap.height, 1)
        val small = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true) else bitmap
        val out = java.io.ByteArrayOutputStream()
        small.compress(if (jpeg) android.graphics.Bitmap.CompressFormat.JPEG else android.graphics.Bitmap.CompressFormat.PNG, 82, out)
        return "data:image/" + (if (jpeg) "jpeg" else "png") + ";base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
    }

    /** An app's icon as a small picture a page can show (a data: address); null when Android won't give it. */
    fun appIcon(context: Context, pkg: String, size: Int): Map<String, Any?>? = runCatching {
        val side = size.coerceIn(16, 512)
        val b = dev.autom8.data.Looks.appBitmap(context, pkg, side) ?: android.graphics.Bitmap.createBitmap(side, side, android.graphics.Bitmap.Config.ARGB_8888).also { b ->
            val d = context.packageManager.getApplicationIcon(pkg); d.setBounds(0, 0, side, side); d.draw(android.graphics.Canvas(b)) }
        mapOf("icon" to dataUri(b, side, false), "name" to appLabel(context, pkg))
    }.getOrNull()

    /** The cover of what is playing, as a small picture a page can show; null when there is none. Players differ in where they put it: the session's picture, an address to it, or only the big picture on their notification. */
    fun art(context: Context, size: Int): Map<String, Any?>? {
        val s = pick(sessions(context)) ?: return null; val md = s.metadata
        var b: android.graphics.Bitmap? = md?.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(android.media.MediaMetadata.METADATA_KEY_ART) ?: md?.getBitmap(android.media.MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (b == null) for (key in listOf(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART_URI, android.media.MediaMetadata.METADATA_KEY_ART_URI, android.media.MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)) {
            val uri = md?.getString(key)?.takeIf { it.startsWith("content://") || it.startsWith("android.resource://") } ?: continue
            b = runCatching { context.contentResolver.openInputStream(android.net.Uri.parse(uri))?.use { android.graphics.BitmapFactory.decodeStream(it) } }.getOrNull(); if (b != null) break
        }
        if (b == null) b = runCatching { NotificationActions.picture(context, s.packageName) }.getOrNull()
        return runCatching { mapOf("art" to dataUri(b ?: return null, size, true)) }.getOrNull()
    }

    /** Opens the app that is playing, at what it is playing where the player says how. */
    fun openPlayer(context: Context): Map<String, Any?> {
        val s = pick(sessions(context)) ?: error("Nothing is playing")
        val sent = runCatching { s.sessionActivity?.send(); s.sessionActivity != null }.getOrDefault(false)
        if (!sent) context.startActivity((context.packageManager.getLaunchIntentForPackage(s.packageName) ?: error("Can't open ${appLabel(context, s.packageName)}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        return mapOf("opened" to true, "app" to s.packageName)
    }

    fun nowPlaying(context: Context): Map<String, Any?>? {
        val s = pick(sessions(context)) ?: return null
        val md = s.metadata
        return mapOf("remote" to (s.playbackInfo?.playbackType == android.media.session.MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE), "app" to s.packageName, "appName" to appLabel(context, s.packageName), "title" to md?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE), "artist" to md?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST),
            "album" to md?.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM), "playing" to (s.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING),
            "position" to s.playbackState?.let { positionMs(it) / 1000.0 }, "canSeek" to ((s.playbackState?.actions ?: 0L) and android.media.session.PlaybackState.ACTION_SEEK_TO != 0L), "duration" to md?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 }?.div(1000.0))
    }

    // ------------------------------------------------------------ Do Not Disturb, alarms, state

    fun dnd(context: Context, mode: String): Map<String, Any?> {
        Habits.ours()
        val filter = when (mode) { "off" -> NotificationManager.INTERRUPTION_FILTER_ALL; "priority" -> NotificationManager.INTERRUPTION_FILTER_PRIORITY; "alarms" -> NotificationManager.INTERRUPTION_FILTER_ALARMS; "silent", "total" -> NotificationManager.INTERRUPTION_FILTER_NONE; else -> error("mode is off, priority, alarms or silent") }
        val nm = context.getSystemService(NotificationManager::class.java)
        val listener = dev.autom8.messaging.MessageNotificationAccess.current
        when {
            nm.isNotificationPolicyAccessGranted -> nm.setInterruptionFilter(filter)
            listener != null -> listener.requestInterruptionFilter(filter)
            else -> error("Allow Autom8 Do Not Disturb access (Android Settings → Notifications → Do Not Disturb → App access), or give it notification access")
        }
        return mapOf("mode" to mode)
    }

    fun alarm(context: Context, args: Map<*, *>): Map<String, Any?> {
        val intent = if (args["seconds"] != null) Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, (args["seconds"] as Number).toInt().coerceIn(1, 86_400))
        else Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, (args["hour"] as? Number)?.toInt() ?: error("Give hour and minute (or seconds for a timer)")).putExtra(AlarmClock.EXTRA_MINUTES, (args["minute"] as? Number)?.toInt() ?: 0)
            .apply { (args["days"] as? Map<*, *>)?.values?.map { (it as Number).toInt() }?.let { putExtra(AlarmClock.EXTRA_DAYS, ArrayList(it.map { d -> d % 7 + 1 })) } }
        intent.putExtra(AlarmClock.EXTRA_MESSAGE, args["label"]?.toString() ?: "Autom8").putExtra(AlarmClock.EXTRA_SKIP_UI, args["show"] != true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return mapOf("requested" to true)
    }

    /** Whether the torch is on now (kept up to date by Android, whoever switched it). */
    @Volatile var torchOn = false; private set
    @Volatile private var torchWatched = false
    /** Follows the torch (no camera permission needed) for device.state().flashlight, toggling, and the Flashlight on / off triggers. */
    fun watchTorch(context: Context) {
        if (torchWatched) return; torchWatched = true
        runCatching {
            val app = context.applicationContext
            app.getSystemService(CameraManager::class.java).registerTorchCallback(object : CameraManager.TorchCallback() {
                private var known = false
                override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                    val changed = known && enabled != torchOn
                    torchOn = enabled; known = true
                    if (changed) runCatching { dev.autom8.runtime.Scheduler.dispatch(app, if (enabled) "flashlight.on" else "flashlight.off", mapOf("on" to enabled)) }
                }
            }, main)
        }.onFailure { torchWatched = false }
    }

    /** Whether any app has a camera open right now. */
    val cameraInUse: Boolean get() = camerasOpen.isNotEmpty()
    private val camerasOpen = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var cameraWatched = false
    /** Follows every camera (no camera permission needed) for device.state().cameraInUse and the Camera in use / Camera released triggers. */
    fun watchCamera(context: Context) {
        if (cameraWatched) return; cameraWatched = true
        runCatching {
            val app = context.applicationContext
            app.getSystemService(CameraManager::class.java).registerAvailabilityCallback(object : CameraManager.AvailabilityCallback() {
                private fun changed(was: Boolean, camera: String) {
                    val now = cameraInUse
                    if (now != was) runCatching { dev.autom8.runtime.Scheduler.dispatch(app, if (now) "camera.inUse" else "camera.released", mapOf("inUse" to now, "camera" to camera)) }
                }
                override fun onCameraUnavailable(cameraId: String) { val was = cameraInUse; camerasOpen.add(cameraId); changed(was, cameraId) }
                override fun onCameraAvailable(cameraId: String) { val was = cameraInUse; camerasOpen.remove(cameraId); changed(was, cameraId) }
            }, main)
        }.onFailure { cameraWatched = false }
    }

    private fun global(context: Context, key: String, d: Int = 0) = runCatching { android.provider.Settings.Global.getInt(context.contentResolver, key, d) }.getOrDefault(d)
    private fun system(context: Context, key: String, d: Int = 0) = runCatching { android.provider.Settings.System.getInt(context.contentResolver, key, d) }.getOrDefault(d)

    fun state(context: Context): Map<String, Any?> {
        watchTorch(context); watchCamera(context)
        val pm = context.getSystemService(PowerManager::class.java); val km = context.getSystemService(KeyguardManager::class.java)
        val am = context.getSystemService(AudioManager::class.java); val nm = context.getSystemService(NotificationManager::class.java)
        val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        val bm = context.getSystemService(BatteryManager::class.java)
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = runCatching { cm.getNetworkCapabilities(cm.activeNetwork) }.getOrNull()
        fun percent(stream: Int) = runCatching { val max = am.getStreamMaxVolume(stream); if (max > 0) am.getStreamVolume(stream) * 100 / max else 0 }.getOrDefault(0)
        val wifi = runCatching { context.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java) }.getOrNull()
        val bluetooth = runCatching { context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter }.getOrNull()
        val night = context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val call = am.mode
        return mapOf("screenOn" to pm.isInteractive, "locked" to km.isKeyguardLocked, "powerSave" to pm.isPowerSaveMode,
            "headphones" to outputs.any { it in setOf(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES, android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_BLE_HEADSET) },
            "musicPlaying" to am.isMusicActive, "doNotDisturb" to (nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL),
            "orientation" to if (context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) "landscape" else "portrait",
            "thermal" to if (Build.VERSION.SDK_INT >= 29) pm.currentThermalStatus else null, "model" to Build.MODEL, "android" to Build.VERSION.RELEASE,
            // Switches
            "flashlight" to torchOn, "cameraInUse" to cameraInUse,
            "wifi" to (wifi?.isWifiEnabled == true), "wifiConnected" to (caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true), "wifiName" to dev.autom8.runtime.RuntimeService.currentSsid,
            "bluetooth" to runCatching { bluetooth?.isEnabled == true }.getOrDefault(false),
            "bluetoothAudio" to outputs.any { it == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET || it == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO },
            "mobileData" to (global(context, "mobile_data", 1) == 1), "airplaneMode" to (global(context, android.provider.Settings.Global.AIRPLANE_MODE_ON) == 1),
            "location" to runCatching { context.getSystemService(android.location.LocationManager::class.java).isLocationEnabled }.getOrDefault(false),
            "nfc" to runCatching { android.nfc.NfcAdapter.getDefaultAdapter(context)?.isEnabled == true }.getOrDefault(false),
            "vpn" to (runCatching { Vpn.status(context)["connected"] == true }.getOrDefault(false)),
            "network" to when { caps == null -> "offline"; caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"; caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"; else -> "other" },
            "online" to (caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true),
            "darkMode" to night, "autoRotate" to (system(context, android.provider.Settings.System.ACCELEROMETER_ROTATION) == 1),
            "brightness" to (system(context, android.provider.Settings.System.SCREEN_BRIGHTNESS, 128) * 100 / 255), "autoBrightness" to (system(context, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE) == 1),
            "screenTimeout" to system(context, android.provider.Settings.System.SCREEN_OFF_TIMEOUT, 30000) / 1000,
            // Power and sound
            "battery" to bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), "charging" to bm.isCharging,
            "ringer" to when (am.ringerMode) { AudioManager.RINGER_MODE_SILENT -> "silent"; AudioManager.RINGER_MODE_VIBRATE -> "vibrate"; else -> "normal" },
            "volume" to percent(AudioManager.STREAM_MUSIC), "ringVolume" to percent(AudioManager.STREAM_RING), "alarmVolume" to percent(AudioManager.STREAM_ALARM),
            "micMuted" to am.isMicrophoneMute, "speakerphone" to (@Suppress("DEPRECATION") am.isSpeakerphoneOn),
            "inCall" to (call == AudioManager.MODE_IN_CALL || call == AudioManager.MODE_IN_COMMUNICATION), "ringing" to (call == AudioManager.MODE_RINGTONE),
            // What's in front
            "app" to runCatching { ScreenAdapter.current?.currentApp() }.getOrNull(),
            "idle" to pm.isDeviceIdleMode)
    }
}
