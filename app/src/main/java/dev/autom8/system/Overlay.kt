package dev.autom8.system

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import dev.autom8.data.Json
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Full-screen web overlays drawn on top of every app: effects, particles, physics, custom HTML/JS, optionally
 * interactive. Drawn as an accessibility overlay when Autom8 UI automation is on, otherwise as a "display over other
 * apps" window. Events from the page (autom8.send) queue up for overlay.wait; overlay.send reaches autom8.on.
 * Overlays a run opened close when the run ends (unless keep = true).
 */
object Overlay {
    class Shown(val id: String, val run: String?, val view: WebView, val wm: WindowManager, val events: LinkedBlockingQueue<Map<String, Any?>>, val keep: Boolean, val owner: String? = null,
                val args: Map<*, *>? = null, val trusted: Boolean = false) {
        @Volatile var closed = false
        /** The last thing sent to the page, to bring it back as it was if it has to be drawn again. */
        @Volatile var last: Any? = null
        var display: android.hardware.display.DisplayManager.DisplayListener? = null
        /** A window under this one that blurs what is behind it, for a page that asked for blur. */
        var pane: android.app.Dialog? = null
        var sensors: android.hardware.SensorEventListener? = null
        /** The page asked for motion; kept while the screen is off so it comes back on with the screen. */
        @Volatile var wantsSensors = false
        /** Time on a lit screen, for Energy: when it last came into view (0 while dark) and the total so far. */
        @Volatile var litSince = 0L
        @Volatile var litMs = 0L
    }

    /**
     * Screen off: every overlay page is hidden and paused (no animation frames, timers slowed) and its sensors stop.
     * Screen on: they show and run again as they were.
     */
    @Volatile private var dark = false
    private var screenWatch: android.content.BroadcastReceiver? = null
    private fun watchScreen(context: Context) {
        if (screenWatch != null) return
        val app = context.applicationContext
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                dark = i.action == android.content.Intent.ACTION_SCREEN_OFF
                shown.values.forEach { s -> if (!s.closed) rest(app, s, dark) }
            }
        }
        app.registerReceiver(r, android.content.IntentFilter().apply { addAction(android.content.Intent.ACTION_SCREEN_OFF); addAction(android.content.Intent.ACTION_SCREEN_ON) })
        screenWatch = r
        dark = !app.getSystemService(android.os.PowerManager::class.java).isInteractive
    }
    private fun rest(context: Context, s: Shown, off: Boolean) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (off) { if (s.litSince > 0) s.litMs += now - s.litSince; s.litSince = 0 } else if (s.litSince == 0L) s.litSince = now
        main.post {
            if (s.closed) return@post
            if (off) { s.view.visibility = android.view.View.INVISIBLE; s.view.onPause() } else { s.view.onResume(); s.view.visibility = android.view.View.VISIBLE }
        }
        sensors(context, s, !off && s.wantsSensors, keepWish = true)
    }

    /** Streams the phone's motion (accelerometer, gyroscope, orientation) into the page about 30 times a second, in screen coordinates. */
    private fun sensors(context: Context, s: Shown, on: Boolean, keepWish: Boolean = false) {
        if (!keepWish) s.wantsSensors = on
        val sm = context.getSystemService(android.hardware.SensorManager::class.java)
        s.sensors?.let { sm.unregisterListener(it); s.sensors = null }
        if (!on || s.closed || dark) return
        val acc = FloatArray(3); val gyro = FloatArray(3); val rot = FloatArray(9); val ori = FloatArray(3); var hasRot = false; var last = 0L
        val listener = object : android.hardware.SensorEventListener {
            override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) {}
            override fun onSensorChanged(e: android.hardware.SensorEvent) {
                when (e.sensor.type) {
                    android.hardware.Sensor.TYPE_ACCELEROMETER -> e.values.copyInto(acc, 0, 0, 3)
                    android.hardware.Sensor.TYPE_GYROSCOPE -> e.values.copyInto(gyro, 0, 0, 3)
                    android.hardware.Sensor.TYPE_GAME_ROTATION_VECTOR -> { android.hardware.SensorManager.getRotationMatrixFromVector(rot, e.values); android.hardware.SensorManager.getOrientation(rot, ori); hasRot = true }
                }
                val now = System.currentTimeMillis(); if (now - last < 33) return; last = now
                // Device axes → screen axes for the current rotation, so "down" on the page is down in the real world.
                @Suppress("DEPRECATION") val turn = runCatching { s.wm.defaultDisplay.rotation }.getOrDefault(0)
                val (ax, ay) = when (turn) { 1 -> -acc[1] to acc[0]; 2 -> -acc[0] to -acc[1]; 3 -> acc[1] to -acc[0]; else -> acc[0] to acc[1] }
                val js = "fx._sensor({ax:%.3f,ay:%.3f,az:%.3f,gx:%.3f,gy:%.3f,gz:%.3f,azimuth:%.1f,pitch:%.1f,roll:%.1f})".format(java.util.Locale.ROOT, ax, ay, acc[2], gyro[0], gyro[1], gyro[2],
                    if (hasRot) Math.toDegrees(ori[0].toDouble()) else 0.0, if (hasRot) Math.toDegrees(ori[1].toDouble()) else 0.0, if (hasRot) Math.toDegrees(ori[2].toDouble()) else 0.0)
                main.post { if (!s.closed) s.view.evaluateJavascript(js, null) }
            }
        }
        listOf(android.hardware.Sensor.TYPE_ACCELEROMETER, android.hardware.Sensor.TYPE_GYROSCOPE, android.hardware.Sensor.TYPE_GAME_ROTATION_VECTOR).forEach { t ->
            sm.getDefaultSensor(t)?.let { sm.registerListener(listener, it, android.hardware.SensorManager.SENSOR_DELAY_GAME) }
        }
        s.sensors = listener
    }
    /**
     * The square around the front camera hole, in screen pixels for the current rotation, grown by [padding] (or exactly [size] wide) and nudged by [dx], [dy].
     * The cutout's outline is exact where the phone gives one; its bounding box often runs up to the screen edge, so for that
     * the hole is taken to be a circle as wide as the box's short side, at the end away from the edge.
     */
    fun cameraArea(context: Context, padding: Int, dx: Int, dy: Int, size: Int? = null, withPhone: Boolean = false): android.graphics.Rect {
        // A nudge is set with the phone upright. [withPhone] keeps it pointing the same way on the phone itself when the screen turns,
        // so a ring lined up in portrait stays lined up in landscape.
        @Suppress("DEPRECATION") val turn = if (withPhone) runCatching { context.getSystemService(WindowManager::class.java).defaultDisplay.rotation }.getOrDefault(0) else 0
        val (dx, dy) = when (turn) { android.view.Surface.ROTATION_90 -> dy to -dx; android.view.Surface.ROTATION_180 -> -dx to -dy; android.view.Surface.ROTATION_270 -> -dy to dx; else -> dx to dy }
        check(Build.VERSION.SDK_INT >= 30) { "area = \"camera\" needs Android 11 or newer" }
        val wm = context.getSystemService(WindowManager::class.java)
        val cutout = wm.currentWindowMetrics.windowInsets.displayCutout ?: error("This screen has no camera cutout")
        val screen = wm.currentWindowMetrics.bounds
        var cx: Float; var cy: Float; var r: Float
        val outline = android.graphics.RectF()
        if (Build.VERSION.SDK_INT >= 31) cutout.cutoutPath?.computeBounds(outline, true)
        val box = cutout.boundingRects.firstOrNull() ?: error("This screen has no camera cutout")
        if (!outline.isEmpty && outline.width() < screen.width() / 3f && outline.height() < screen.height() / 3f && kotlin.math.abs(outline.width() - outline.height()) < outline.width() * 0.35f) {
            cx = outline.centerX(); cy = outline.centerY(); r = maxOf(outline.width(), outline.height()) / 2f
        } else {
            r = minOf(box.width(), box.height()) / 2f
            cx = when { box.width() <= box.height() -> box.exactCenterX(); box.left <= 0 -> box.right - r; box.right >= screen.width() -> box.left + r; else -> box.exactCenterX() }
            cy = when { box.height() <= box.width() -> box.exactCenterY(); box.top <= 0 -> box.bottom - r; box.bottom >= screen.height() -> box.top + r; else -> box.exactCenterY() }
        }
        val half = (size?.let { it / 2f } ?: (r + padding)).toInt().coerceIn(4, 600)
        return android.graphics.Rect(cx.toInt() - half + dx, cy.toInt() - half + dy, cx.toInt() + half + dx, cy.toInt() + half + dy)
    }

    private val shown = ConcurrentHashMap<String, Shown>()
    private val main = Handler(Looper.getMainLooper())
    /** Page → add-on calls, one at a time. */
    private val calls = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun windowType(context: Context): Pair<Context, Int> {
        ScreenAdapter.current?.let { return it to WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY }
        check(Settings.canDrawOverlays(context)) { "Overlays need Autom8 UI automation (Settings → Accessibility) or “Display over other apps” for Autom8" }
        return context to WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    }

    /** Shows an overlay; returns its id. args: html, script, effect, options, touch, seconds, closeButton, keep, id. */
    fun show(context: Context, args: Map<*, *>, run: String?, owner: String? = null): String {
        val id = (args["id"] as? String)?.take(60) ?: java.util.UUID.randomUUID().toString().take(8)
        close(id)
        val touch = args["touch"] == true
        val seconds = (args["seconds"] as? Number)?.toDouble()
        val config = JSONObject().put("sensors", args["sensors"] == true).put("html", args["html"] as? String).put("script", args["script"] as? String).put("effect", args["effect"] as? String)
            .put("options", (args["options"] as? Map<*, *>)?.let { JSONObject(Json.encode(it)) }).put("closeButton", args["closeButton"] ?: touch)
        val area = (args["area"] as? String)?.also { require(it == "camera") { "area can be \"camera\"" } }
        val padding = (args["padding"] as? Number)?.toInt()?.coerceIn(-300, 400) ?: 12; val size = (args["size"] as? Number)?.toInt()?.coerceIn(8, 1200); val dx = (args["dx"] as? Number)?.toInt()?.coerceIn(-500, 500) ?: 0; val dy = (args["dy"] as? Number)?.toInt()?.coerceIn(-500, 500) ?: 0
        // area = "camera" with width and height: a box that wide and tall, centred on the hole and starting just above it (for a pill that grows out of the hole).
        var boxW = (args["width"] as? Number)?.toInt()?.coerceIn(8, 2000); var boxH = (args["height"] as? Number)?.toInt()?.coerceIn(8, 2000); var boxShift = 0
        // A point on the screen (pixels) the box hangs from in place of the camera, when the page asks: for when the phone is on its side.
        var anchor: android.graphics.Point? = null
        var pane: android.app.Dialog? = null
        fun place(c: Context): android.graphics.Rect {
            val w = boxW; val h = boxH
            if (w == null || h == null) return cameraArea(c, padding, dx, dy, size, withPhone = true)
            val hole = anchor?.let { android.graphics.Rect(it.x, it.y, it.x, it.y) } ?: cameraArea(c, padding, dx, dy, null)
            return android.graphics.Rect(hole.centerX() - w / 2 + boxShift, hole.top, hole.centerX() + w / 2 + boxShift, hole.top + h)
        }
        // handler = "function": what the page sends (autom8.send) calls that function of the add-on that drew it, with {type, data};
        // what it returns goes back to the page (autom8.on). That is how a kept overlay has buttons without a script waiting on it.
        val handler = (args["handler"] as? String)?.takeIf { it.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")) }
        val db = (context.applicationContext as dev.autom8.Autom8App).db
        val addon = if (handler != null) (owner?.let { dev.autom8.data.UserAddons.owner(db, it) } ?: error("handler is for add-ons: only an add-on's own code can use it")) else null
        if (handler != null) config.put("handler", true)
        if (area != null) config.put("still", true).put("closeButton", false)
        val (host, type) = windowType(context)
        val events = LinkedBlockingQueue<Map<String, Any?>>()
        val ready = CountDownLatch(1)
        var error: Throwable? = null
        main.post {
            try {
                val wm = host.getSystemService(WindowManager::class.java)
                lateinit var entry: Shown
                lateinit var view: WebView
                val bridge = object {
                    @JavascriptInterface fun send(kind: String, json: String) {
                        val data = runCatching { Json.decode(json) }.getOrNull()
                        if (kind == "error") android.util.Log.w("Autom8Overlay", "$id: $data")
                        if (handler != null && addon != null) {
                            if (kind == "error" || kind == "ready" || kind == "tap") return
                            calls.execute { runCatching {
                                val a = dev.autom8.data.UserAddons.get(db, addon) ?: return@execute
                                val back = dev.autom8.data.UserAddons.invoke(context.applicationContext, a, handler, mapOf("type" to kind, "data" to data), 25_000)
                                if (back != null && shown[id]?.closed == false) send(id, back)
                            }.onFailure { android.util.Log.w("Autom8Overlay", "$id: $handler failed: ${it.message}") } }
                            return
                        }
                        events.offer(mapOf("type" to kind, "data" to data))
                    }
                    @JavascriptInterface fun close() { main.post { close(id) } }
                    /** area = "camera" with width and height: the page changes its window's size (CSS pixels), and how far it sits to the right of centred on the hole. */
                    @JavascriptInterface fun resize(w: Double, h: Double, shift: Double) { main.post { runCatching {
                        if (area == null || boxW == null || entry.closed) return@post
                        val d = host.resources.displayMetrics.density
                        boxW = (w * d).toInt().coerceIn(8, 2400); boxH = (h * d).toInt().coerceIn(8, 2400); boxShift = (shift * d).toInt().coerceIn(-1200, 1200)
                        val r = place(host); val p = view.layoutParams as WindowManager.LayoutParams
                        p.x = r.left; p.y = r.top; p.width = r.width(); p.height = r.height(); wm.updateViewLayout(view, p)
                    } } }
                    /** blur = true: blurs what is behind this part of the window (CSS pixels, with rounded corners), like frosted glass. Zero width takes the blur away. Android 12+, where the phone allows blur. */
                    @JavascriptInterface fun blur(x: Double, y: Double, w: Double, h: Double, radius: Double) { main.post { runCatching {
                        val win = pane?.window ?: return@post; if (entry.closed || Build.VERSION.SDK_INT < 31) return@post
                        val d = host.resources.displayMetrics.density; val p = view.layoutParams as WindowManager.LayoutParams; val on = w > 0 && h > 0
                        win.setBackgroundDrawable(android.graphics.drawable.GradientDrawable().apply { setColor(0x01000000); cornerRadius = (radius * d).toFloat() })
                        win.attributes = win.attributes.apply { this.x = if (on) p.x + (x * d).toInt() else 0; this.y = if (on) p.y + (y * d).toInt() else 0; width = if (on) (w * d).toInt() else 1; height = if (on) (h * d).toInt() else 1 }
                        win.setBackgroundBlurRadius(if (on) (26 * d).toInt() else 0)
                    }.onFailure { android.util.Log.w("Autom8Overlay", "$id: blur failed: ${it.message}") } } }
                    /**
                     * blur = true, drawn by the accessibility service: a picture of this part of the screen as it is now (CSS pixels of the screen), for a page that bends or blurs what is behind it like glass.
                     * It arrives at autom8.backdrop's promise as a data: address, or null. [res] is picture pixels for each CSS pixel (0.5 to 2). With [behind] (Android 14+) the picture is of the
                     * app under the overlay alone, so it can be asked for again while the page covers that part of the screen; null where that app doesn't fill the area itself (a home screen over its wallpaper).
                     */
                    @JavascriptInterface fun backdrop(x: Double, y: Double, w: Double, h: Double) = backdropAt(x, y, w, h, 2.0, false)
                    @JavascriptInterface fun backdropAt(x: Double, y: Double, w: Double, h: Double, res: Double, behind: Boolean) { main.post {
                        fun back(v: String?) = main.post { if (!entry.closed) view.evaluateJavascript("autom8._backdrop && autom8._backdrop(${if (v == null) "null" else JSONObject.quote(v)})", null) }
                        runCatching {
                            val svc = ScreenAdapter.current; if (args["blur"] != true || svc == null || Build.VERSION.SDK_INT < 30 || entry.closed) { back(null); return@post }
                            val d = host.resources.displayMetrics.density
                            // Where the picture's own corner is on the screen (a window's picture starts at the window).
                            var ox = 0; var oy = 0
                            val got = object : android.accessibilityservice.AccessibilityService.TakeScreenshotCallback {
                                override fun onSuccess(result: android.accessibilityservice.AccessibilityService.ScreenshotResult) { Thread { runCatching {
                                    val hw = android.graphics.Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace) ?: error("no picture")
                                    val all = hw.copy(android.graphics.Bitmap.Config.ARGB_8888, false); result.hardwareBuffer.close()
                                    val l = ((x * d).toInt() - ox).coerceIn(0, all.width - 1); val t = ((y * d).toInt() - oy).coerceIn(0, all.height - 1)
                                    val cw = (w * d).toInt().coerceIn(1, all.width - l); val ch = (h * d).toInt().coerceIn(1, all.height - t)
                                    val part = android.graphics.Bitmap.createBitmap(all, l, t, cw, ch)
                                    val k = (res.coerceIn(0.5, 2.0).toFloat() / d).coerceAtMost(1f); val small = if (k < 1f) android.graphics.Bitmap.createScaledBitmap(part, (cw * k).toInt().coerceAtLeast(1), (ch * k).toInt().coerceAtLeast(1), true) else part
                                    // A window that is see-through here shows something this picture doesn't have.
                                    if (behind) for (i in 0 until 9) if (android.graphics.Color.alpha(small.getPixel((small.width - 1) * (i % 3) / 2, (small.height - 1) * (i / 3) / 2)) < 250) error("see-through")
                                    val out = java.io.ByteArrayOutputStream(); small.compress(android.graphics.Bitmap.CompressFormat.JPEG, if (behind) 70 else 82, out)
                                    back("data:image/jpeg;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP))
                                }.onFailure { back(null) } }.start() }
                                override fun onFailure(errorCode: Int) { back(null) }
                            }
                            if (behind) {
                                if (Build.VERSION.SDK_INT < 34) { back(null); return@post }
                                val area = android.graphics.Rect((x * d).toInt(), (y * d).toInt(), ((x + w) * d).toInt(), ((y + h) * d).toInt()); val b = android.graphics.Rect()
                                // Front to back: the first app window that covers the area.
                                val win = svc.windows.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && run { it.getBoundsInScreen(b); b.left <= area.left + 2 && b.right >= area.right - 2 && b.top <= maxOf(0, area.top) + 2 && b.bottom >= area.bottom - 2 } }
                                if (win == null) { back(null); return@post }
                                win.getBoundsInScreen(b); ox = b.left; oy = b.top
                                svc.takeScreenshotOfWindow(win.id, svc.mainExecutor, got)
                            } else svc.takeScreenshot(android.view.Display.DEFAULT_DISPLAY, svc.mainExecutor, got)
                        }.onFailure { back(null) }
                    } }
                    /** area = "camera" with width and height: the box hangs from this point of the screen (CSS pixels: its middle across, its top) in place of the camera. A negative x goes back to the camera. */
                    @JavascriptInterface fun anchor(x: Double, y: Double) { main.post { runCatching {
                        if (area == null || boxW == null || entry.closed) return@post
                        val d = host.resources.displayMetrics.density
                        anchor = if (x < 0) null else android.graphics.Point((x * d).toInt(), (y * d).toInt().coerceAtLeast(0))
                        val r = place(host); val p = view.layoutParams as WindowManager.LayoutParams
                        p.x = r.left; p.y = r.top; p.width = r.width(); p.height = r.height(); wm.updateViewLayout(view, p)
                    } } }
                    /** A touch overlay says which part of its window takes touches (CSS pixels); everything else in the window lets them through. Zero width means the whole window again. Android 13+. */
                    @JavascriptInterface fun region(x: Double, y: Double, w: Double, h: Double) { main.post { runCatching {
                        if (!touch || entry.closed || Build.VERSION.SDK_INT < 33) return@post
                        val d = host.resources.displayMetrics.density
                        val area = if (w <= 0 || h <= 0) null else android.graphics.Region((x * d).toInt(), (y * d).toInt(), ((x + w) * d).toInt(), ((y + h) * d).toInt())
                        view.rootSurfaceControl?.setTouchableRegion(area)
                    }.onFailure { android.util.Log.w("Autom8Overlay", "$id: region failed: ${it.message}") } } }
                    /** A touch overlay stops (false) or starts again (true) taking touches anywhere in its window, for while it shows nothing to touch. Any Android version. */
                    @JavascriptInterface fun touchable(on: Boolean) { main.post { runCatching {
                        if (!touch || entry.closed) return@post
                        val p = view.layoutParams as WindowManager.LayoutParams
                        val flags = if (on) p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv() else p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        if (flags != p.flags) { p.flags = flags; wm.updateViewLayout(view, p) }
                    }.onFailure { android.util.Log.w("Autom8Overlay", "$id: touchable failed: ${it.message}") } } }
                    /** A small touch of feedback from the phone's own haptics (follows the phone's touch-feedback setting): tick, click, heavy, ok, no. */
                    @JavascriptInterface fun haptic(kind: String) { main.post { runCatching {
                        if (entry.closed) return@post
                        val kinds = android.view.HapticFeedbackConstants.CONTEXT_CLICK
                        val code: Int = when (kind) {
                            "click" -> kinds; "heavy" -> android.view.HapticFeedbackConstants.LONG_PRESS
                            "ok" -> if (Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.CONFIRM else kinds
                            "no" -> if (Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.REJECT else android.view.HapticFeedbackConstants.LONG_PRESS
                            else -> android.view.HapticFeedbackConstants.CLOCK_TICK }
                        view.performHapticFeedback(code)
                    } } }
                    /** While on, a touch anywhere outside this overlay's touchable part also tells the page ({outside: true} to autom8.on). The touch still goes where it was aimed. */
                    @JavascriptInterface fun outside(on: Boolean) { main.post { runCatching {
                        if (!touch || entry.closed) return@post
                        val p = view.layoutParams as WindowManager.LayoutParams; val f = WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                        val next = if (on) p.flags or f else p.flags and f.inv()
                        if (next != p.flags) { p.flags = next; wm.updateViewLayout(view, p) }
                    } } }
                    /** Lets the page take the keyboard (for a text box), or give it back. */
                    @JavascriptInterface fun focus(on: Boolean) { main.post { runCatching {
                        if (!touch || entry.closed) return@post
                        val p = view.layoutParams as WindowManager.LayoutParams
                        p.flags = if (on) p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() else p.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        wm.updateViewLayout(view, p); if (on) view.requestFocus()
                    } } }
                    @JavascriptInterface fun config(): String = config.toString()
                    @JavascriptInterface fun sensors(on: Boolean) { main.post { shown[id]?.let { sensors(host, it, on) } } }
                }
                view = Renderer.webView(host, null, null).apply { addJavascriptInterface(bridge, "Autom8Overlay") }
                if (touch) view.setOnTouchListener { _, e -> if (e.actionMasked == android.view.MotionEvent.ACTION_OUTSIDE) runCatching { send(id, mapOf("outside" to true)) }; false }
                val flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or (if (touch) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, type, flags, PixelFormat.TRANSLUCENT).apply {
                    if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    // Android 12+ only lets touches pass through an ordinary overlay at ≤ 0.8 opacity; one drawn by the accessibility service is trusted and can be solid.
                    if (Build.VERSION.SDK_INT >= 31 && !touch && type != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) alpha = 0.8f
                    // Only a trusted (accessibility) window may sit solid over things and still let touches through around its touchable part.
                    if (touch && Build.VERSION.SDK_INT >= 33 && type == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) config.put("region", true)
                    if (area != null) { val r = place(host)
                        // Where the hole is inside this window, for the page (autom8.hole = {x, y, r} in CSS pixels).
                        runCatching { val h = cameraArea(host, 0, dx, dy, null); val d = host.resources.displayMetrics.density.toDouble(); config.put("hole", JSONObject().put("x", (h.exactCenterX() - r.left) / d).put("y", (h.exactCenterY() - r.top) / d).put("r", h.width() / 2.0 / d).put("left", r.left / d).put("top", r.top / d)) }
                        gravity = android.view.Gravity.TOP or android.view.Gravity.START; x = r.left; y = r.top; width = r.width(); height = r.height() }
                }
                // The blurring window goes up first, so it sits under the page and never blurs the page itself.
                if (args["blur"] == true && Build.VERSION.SDK_INT >= 31 && wm.isCrossWindowBlurEnabled) runCatching {
                    val dlg = android.app.Dialog(host, android.R.style.Theme_Translucent_NoTitleBar)
                    dlg.window?.apply {
                        setType(type)
                        addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
                        clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND); setWindowAnimations(0)
                        setBackgroundDrawable(android.graphics.drawable.GradientDrawable().apply { setColor(0x01000000) })
                        attributes = attributes.apply { gravity = android.view.Gravity.TOP or android.view.Gravity.START; x = 0; y = 0; width = 1; height = 1
                            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
                    }
                    dlg.setContentView(android.view.View(host)); dlg.show(); pane = dlg; config.put("blur", true)
                }.onFailure { android.util.Log.w("Autom8Overlay", "$id: no blur: ${it.message}") }
                // The picture of what is behind works without the blurring window too: on phones that don't allow blur across windows the page blurs the picture itself.
                if (args["blur"] == true && ScreenAdapter.current != null && Build.VERSION.SDK_INT >= 30) { config.put("backdrop", true); if (Build.VERSION.SDK_INT >= 34) config.put("backdropBehind", true) }
                runCatching {
                    val am = host.getSystemService(android.app.ActivityManager::class.java); val mem = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
                    if (am.isLowRamDevice || mem.totalMem < 4_500_000_000L || Runtime.getRuntime().availableProcessors() <= 4) config.put("slow", true)
                }
                wm.addView(view, lp)
                view.loadUrl(Renderer.ORIGIN + "/render/overlay.html")
                entry = Shown(id, run, view, wm, events, args["keep"] == true || seconds != null, owner, args, type == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
                shown[id] = entry; entry.pane = pane
                watchScreen(host); if (dark) rest(host, entry, true) else entry.litSince = android.os.SystemClock.elapsedRealtime()
                if (area != null) {
                    // The hole moves when the phone turns: follow it.
                    val dm = host.getSystemService(android.hardware.display.DisplayManager::class.java)
                    val l = object : android.hardware.display.DisplayManager.DisplayListener {
                        override fun onDisplayAdded(displayId: Int) {}
                        override fun onDisplayRemoved(displayId: Int) {}
                        override fun onDisplayChanged(displayId: Int) {
                            if (entry.closed || displayId != android.view.Display.DEFAULT_DISPLAY) return
                            runCatching { val r = place(host); if (lp.x != r.left || lp.y != r.top) { lp.x = r.left; lp.y = r.top; lp.width = r.width(); lp.height = r.height(); wm.updateViewLayout(view, lp) } }
                        }
                    }
                    dm.registerDisplayListener(l, main); entry.display = l
                }
                if (seconds != null) main.postDelayed({ if (shown[id] === entry) close(id) }, (seconds.coerceIn(0.2, 3600.0) * 1000).toLong())
            } catch (t: Throwable) { error = t } finally { ready.countDown() }
        }
        check(ready.await(5, TimeUnit.SECONDS)) { "The overlay didn't open" }
        error?.let { throw IllegalStateException("Couldn't draw over the screen: ${it.message}", it) }
        return id
    }

    /** Next event from the page: {type, data}; {type = "closed"} once it's closed; null after [seconds]. */
    fun waitEvent(id: String, seconds: Double?, cancelled: () -> Boolean): Map<String, Any?>? {
        val s = shown[id] ?: return mapOf("type" to "closed")
        val until = System.nanoTime() + ((seconds ?: 3600.0) * 1e9).toLong()
        while (System.nanoTime() < until) {
            check(!cancelled()) { "Execution cancelled" }
            s.events.poll(100, TimeUnit.MILLISECONDS)?.let { return it }
            if (s.closed) return mapOf("type" to "closed")
        }
        return null
    }

    fun send(id: String, data: Any?) {
        val s = shown[id] ?: error("No overlay called $id (it was closed)")
        s.last = data
        val js = "autom8._deliver(${JSONObject.quote(Json.encode(data))})"
        main.post { s.view.evaluateJavascript(js, null) }
    }

    /**
     * Autom8's accessibility service has just connected. Overlays that stay up and were drawn before it (after the phone
     * restarts, or the app is updated) are ordinary windows: under the status bar and not fully solid. Draw them again on
     * top, as they were, with the last thing their page was sent.
     */
    fun promote(context: Context) {
        val app = context.applicationContext
        main.postDelayed({
            for (s in shown.values.toList()) {
                if (s.trusted || !s.keep || s.closed || s.args == null) continue
                Thread {
                    runCatching {
                        show(app, s.args, s.run, s.owner)
                        val last = s.last ?: return@runCatching
                        Thread.sleep(1500)                       // once the new page has loaded
                        shown[s.id]?.takeIf { it.last == null }?.let { send(it.id, last) }
                    }
                }.start()
            }
        }, 400)
    }

    fun close(id: String) {
        val s = shown.remove(id) ?: return
        s.closed = true
        runCatching {
            val c = s.view.context.applicationContext
            val lit = s.litMs + (if (s.litSince > 0) android.os.SystemClock.elapsedRealtime() - s.litSince else 0L)
            (s.owner ?: s.run?.let { (c as dev.autom8.Autom8App).db.run(it)?.automationId })?.let { o -> Thread { dev.autom8.runtime.Energy.record(c, o, 0, 0, 0, screenMs = lit) }.start() }
        }
        s.sensors?.let { l -> runCatching { s.view.context.getSystemService(android.hardware.SensorManager::class.java).unregisterListener(l) } }; s.sensors = null
        s.display?.let { l -> runCatching { s.view.context.getSystemService(android.hardware.display.DisplayManager::class.java).unregisterDisplayListener(l) } }; s.display = null
        s.events.offer(mapOf("type" to "closed"))
        main.post { runCatching { s.pane?.dismiss() }; s.pane = null; runCatching { s.wm.removeView(s.view) }; runCatching { s.view.destroy() } }
    }

    fun closeAll() = shown.keys.toList().forEach { close(it) }

    /** Called when a run ends: closes its overlays unless they were shown with keep = true or are timed. */
    fun finishRun(run: String) = shown.values.filter { it.run == run && !it.keep }.forEach { close(it.id) }

    /** Closes what an automation left on screen: when it is turned off, deleted, stopped or its script changes. */
    fun closeOwned(owner: String) = shown.values.filter { it.owner == owner }.forEach { close(it.id) }
    /** Who has something on screen now (owner automation ids, or the automation of the run that showed it). */
    fun showing(): List<String> = shown.values.mapNotNull { it.owner ?: it.run?.let { r -> runCatching { (it.view.context.applicationContext as dev.autom8.Autom8App).db.run(r)?.automationId }.getOrNull() } }.distinct()

    fun ids(): List<String> = shown.keys.toList()
}
