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
    class Shown(val id: String, val run: String?, val view: WebView, val wm: WindowManager, val events: LinkedBlockingQueue<Map<String, Any?>>, val keep: Boolean, val owner: String? = null) {
        @Volatile var closed = false
        var display: android.hardware.display.DisplayManager.DisplayListener? = null
        var sensors: android.hardware.SensorEventListener? = null
    }

    /** Streams the phone's motion (accelerometer, gyroscope, orientation) into the page about 30 times a second, in screen coordinates. */
    private fun sensors(context: Context, s: Shown, on: Boolean) {
        val sm = context.getSystemService(android.hardware.SensorManager::class.java)
        s.sensors?.let { sm.unregisterListener(it); s.sensors = null }
        if (!on || s.closed) return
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
    fun cameraArea(context: Context, padding: Int, dx: Int, dy: Int, size: Int? = null): android.graphics.Rect {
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
        if (area != null) config.put("still", true).put("closeButton", false)
        val (host, type) = windowType(context)
        val events = LinkedBlockingQueue<Map<String, Any?>>()
        val ready = CountDownLatch(1)
        var error: Throwable? = null
        main.post {
            try {
                val wm = host.getSystemService(WindowManager::class.java)
                lateinit var entry: Shown
                val bridge = object {
                    @JavascriptInterface fun send(kind: String, json: String) {
                        val data = runCatching { Json.decode(json) }.getOrNull()
                        if (kind == "error") android.util.Log.w("Autom8Overlay", "$id: $data")
                        events.offer(mapOf("type" to kind, "data" to data))
                    }
                    @JavascriptInterface fun close() { main.post { close(id) } }
                    @JavascriptInterface fun config(): String = config.toString()
                    @JavascriptInterface fun sensors(on: Boolean) { main.post { shown[id]?.let { sensors(host, it, on) } } }
                }
                val view = Renderer.webView(host, null, null).apply { addJavascriptInterface(bridge, "Autom8Overlay") }
                val flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or (if (touch) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, type, flags, PixelFormat.TRANSLUCENT).apply {
                    if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    if (Build.VERSION.SDK_INT >= 31 && !touch) alpha = 0.8f   // Android 12+ only lets touches pass through overlays at ≤ 0.8 opacity
                    if (area != null) { val r = cameraArea(host, padding, dx, dy, size); gravity = android.view.Gravity.TOP or android.view.Gravity.START; x = r.left; y = r.top; width = r.width(); height = r.height() }
                }
                wm.addView(view, lp)
                view.loadUrl(Renderer.ORIGIN + "/render/overlay.html")
                entry = Shown(id, run, view, wm, events, args["keep"] == true || seconds != null, owner)
                shown[id] = entry
                if (area != null) {
                    // The hole moves when the phone turns: follow it.
                    val dm = host.getSystemService(android.hardware.display.DisplayManager::class.java)
                    val l = object : android.hardware.display.DisplayManager.DisplayListener {
                        override fun onDisplayAdded(displayId: Int) {}
                        override fun onDisplayRemoved(displayId: Int) {}
                        override fun onDisplayChanged(displayId: Int) {
                            if (entry.closed || displayId != android.view.Display.DEFAULT_DISPLAY) return
                            runCatching { val r = cameraArea(host, padding, dx, dy, size); if (lp.x != r.left || lp.y != r.top) { lp.x = r.left; lp.y = r.top; lp.width = r.width(); lp.height = r.height(); wm.updateViewLayout(view, lp) } }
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
        val js = "autom8._deliver(${JSONObject.quote(Json.encode(data))})"
        main.post { s.view.evaluateJavascript(js, null) }
    }

    fun close(id: String) {
        val s = shown.remove(id) ?: return
        s.closed = true
        s.sensors?.let { l -> runCatching { s.view.context.getSystemService(android.hardware.SensorManager::class.java).unregisterListener(l) } }; s.sensors = null
        s.display?.let { l -> runCatching { s.view.context.getSystemService(android.hardware.display.DisplayManager::class.java).unregisterDisplayListener(l) } }; s.display = null
        s.events.offer(mapOf("type" to "closed"))
        main.post { runCatching { s.wm.removeView(s.view) }; runCatching { s.view.destroy() } }
    }

    fun closeAll() = shown.keys.toList().forEach { close(it) }

    /** Called when a run ends: closes its overlays unless they were shown with keep = true or are timed. */
    fun finishRun(run: String) = shown.values.filter { it.run == run && !it.keep }.forEach { close(it.id) }

    /** Closes what an automation left on screen: when it is turned off, deleted, stopped or its script changes. */
    fun closeOwned(owner: String) = shown.values.filter { it.owner == owner }.forEach { close(it.id) }

    fun ids(): List<String> = shown.keys.toList()
}
