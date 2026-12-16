package dev.autom8.runtime

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import dev.autom8.autom8
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Drawn gestures as triggers. You record a shape once (the Gestures add-on, or the trigger itself); drawing it again runs every automation
 * whose trigger is "Gesture drawn" with that gesture.
 *
 * Where you can draw:
 *  - the edge handle: a slim bar on the side of the screen, over every app. Start on it and draw anywhere.
 *  - the gesture pad: a black screen that opens over the lock screen (from the side button, a tile or a shortcut).
 *    A phone's touch panel is powered down while the screen is really off, so no app can read a drawing then; the pad
 *    is the closest thing: wake it with the side button, draw on the dark screen, and it goes back to sleep.
 *
 * Shapes are compared by resampling both to 32 points, centring and scaling them, and measuring how far apart the
 * points are. Direction matters (a line drawn up isn't a line drawn down), size and position don't.
 */
object Gestures {
    data class Gesture(val name: String, val points: List<Pair<Float, Float>>)
    private const val N = 32

    fun all(context: Context): List<Gesture> = (context.autom8.db.get("settings", "gestures") as? List<*>).orEmpty().mapNotNull { g ->
        val m = g as? Map<*, *> ?: return@mapNotNull null
        val pts = (m["points"] as? List<*>).orEmpty().mapNotNull { p -> (p as? List<*>)?.let { l -> ((l.getOrNull(0) as? Number)?.toFloat() ?: return@let null) to ((l.getOrNull(1) as? Number)?.toFloat() ?: return@let null) } }
        if (pts.size < N) null else Gesture(m["name"].toString(), pts)
    }
    fun names(context: Context) = all(context).map { it.name }
    private fun store(context: Context, list: List<Gesture>) =
        context.autom8.db.set("settings", "gestures", list.map { g -> mapOf("name" to g.name, "points" to g.points.map { listOf(it.first.toDouble(), it.second.toDouble()) }) }.ifEmpty { null })
    /** Saves a drawing under [name] (replacing one with that name). False if it's too small to be a shape. */
    fun save(context: Context, name: String, raw: List<Pair<Float, Float>>): Boolean {
        val pts = normalise(raw) ?: return false
        store(context, all(context).filterNot { it.name.equals(name.trim(), true) } + Gesture(name.trim().take(40), pts)); return true
    }
    fun delete(context: Context, name: String) = store(context, all(context).filterNot { it.name.equals(name, true) })

    private fun length(p: List<Pair<Float, Float>>): Float { var d = 0f; for (i in 1 until p.size) d += hypot(p[i].first - p[i - 1].first, p[i].second - p[i - 1].second); return d }

    /** 32 evenly spaced points, centred on the shape's middle and scaled so its longer side is 1. Null for a tap or a dot. */
    fun normalise(raw: List<Pair<Float, Float>>): List<Pair<Float, Float>>? {
        if (raw.size < 4) return null
        val total = length(raw); if (total < 60f) return null
        val step = total / (N - 1)
        val out = ArrayList<Pair<Float, Float>>(N); out += raw.first()
        var acc = 0f; var prev = raw.first(); var i = 1
        val src = raw.toMutableList()
        while (i < src.size && out.size < N) {
            val cur = src[i]; val d = hypot(cur.first - prev.first, cur.second - prev.second)
            if (acc + d >= step && d > 0f) {
                val t = (step - acc) / d
                val q = (prev.first + t * (cur.first - prev.first)) to (prev.second + t * (cur.second - prev.second))
                out += q; prev = q; acc = 0f
            } else { acc += d; prev = cur; i++ }
        }
        while (out.size < N) out += raw.last()
        val minX = out.minOf { it.first }; val maxX = out.maxOf { it.first }; val minY = out.minOf { it.second }; val maxY = out.maxOf { it.second }
        val size = max(maxX - minX, maxY - minY).coerceAtLeast(1f)
        val cx = out.map { it.first }.average().toFloat(); val cy = out.map { it.second }.average().toFloat()
        return out.map { ((it.first - cx) / size) to ((it.second - cy) / size) }
    }

    /** How alike two normalised shapes are: 1 = identical, 0 = nothing alike. */
    fun score(a: List<Pair<Float, Float>>, b: List<Pair<Float, Float>>): Float {
        var d = 0f; for (i in 0 until N) d += hypot(a[i].first - b[i].first, a[i].second - b[i].second)
        return (1f - (d / N) / (0.5f * sqrt(2f))).coerceIn(0f, 1f)
    }

    /** The saved gesture this drawing is, if it's close enough to one (and clearly closer to it than to the others). */
    fun match(context: Context, raw: List<Pair<Float, Float>>): Pair<Gesture, Float>? {
        val p = normalise(raw) ?: return null
        val ranked = all(context).map { it to score(p, it.points) }.sortedByDescending { it.second }
        val best = ranked.firstOrNull() ?: return null
        if (best.second < 0.74f) return null
        return best
    }

    /** A finished drawing: runs the automations for the gesture it matches. Returns the gesture's name, or null. */
    fun drawn(context: Context, raw: List<Pair<Float, Float>>, from: String): String? {
        val (g, s) = (if (from == "screen") matchStrict(context, raw) else match(context, raw)) ?: return null
        // One drawing can be seen twice (the pad and the screen reader both watch it): it counts once.
        Scheduler.dispatch(context, "gesture.drawn", mapOf("gesture" to g.name, "score" to s.toDouble(), "from" to from), "gesture:${g.name}:${System.currentTimeMillis() / 2500}")
        return g.name
    }

    /**
     * For drawings made anywhere on the screen during normal use, where every scroll and swipe is also "a drawing":
     * only a real shape counts (not a straight swipe), it must be a closer match than usual, and clearly closer to one
     * gesture than to any other.
     */
    fun matchStrict(context: Context, raw: List<Pair<Float, Float>>): Pair<Gesture, Float>? {
        if (raw.size < 8) return null
        val minX = raw.minOf { it.first }; val maxX = raw.maxOf { it.first }; val minY = raw.minOf { it.second }; val maxY = raw.maxOf { it.second }
        val diagonal = hypot(maxX - minX, maxY - minY); if (diagonal < 150f) return null
        if (length(raw) / diagonal < 1.35f) return null                      // a straight (or gently curved) swipe
        val p = normalise(raw) ?: return null
        val ranked = all(context).filter { shape(it.points) }.map { it to score(p, it.points) }.sortedByDescending { it.second }
        val best = ranked.firstOrNull() ?: return null
        if (best.second < 0.82f || (ranked.size > 1 && best.second - ranked[1].second < 0.03f)) return null
        return best
    }
    /** Whether a saved gesture is a real shape (works anywhere on screen) rather than a straight line (handle and pad only). */
    fun shape(points: List<Pair<Float, Float>>): Boolean {
        val minX = points.minOf { it.first }; val maxX = points.maxOf { it.first }; val minY = points.minOf { it.second }; val maxY = points.maxOf { it.second }
        return length(points) / hypot(maxX - minX, maxY - minY).coerceAtLeast(0.001f) >= 1.35f
    }

    // ------------------------------------------------------------ Anywhere on the screen (through Shizuku)

    fun anywhereOn(context: Context) = context.autom8.db.get("settings", "gestures.anywhere") == true
    fun afterWakeOn(context: Context) = context.autom8.db.get("settings", "gestures.afterWake") == true
    @Volatile var anywhereError: String? = null; private set
    @Volatile private var watcher: Thread? = null
    /** Starts or stops reading strokes from the touch panel to match the setting (called every half minute and on changes). */
    @Synchronized fun syncAnywhere(context: Context) {
        val app = context.applicationContext
        val want = anywhereOn(app) && all(app).any { shape(it.points) }
        if (!want) { watcher?.interrupt(); watcher = null; return }
        if (watcher?.isAlive == true) return
        watcher = Thread({
            runCatching {
                dev.autom8.system.ShizukuClient.session(app) { call ->
                    call("touchStart", emptyMap())
                    val pm = app.getSystemService(android.os.PowerManager::class.java)
                    val m = app.resources.displayMetrics
                    try {
                        while (!Thread.currentThread().isInterrupted && anywhereOn(app)) {
                            if (!pm.isInteractive) { Thread.sleep(1500); continue }           // nothing to read while the screen is off
                            val r = call("touchPoll", mapOf("wait" to 2500)) as? Map<*, *>
                            anywhereError = null
                            if (r?.get("alive") == false) call("touchStart", emptyMap())
                            val mx = ((r?.get("maxX") as? Number)?.toFloat() ?: 4095f).coerceAtLeast(1f); val my = ((r?.get("maxY") as? Number)?.toFloat() ?: 4095f).coerceAtLeast(1f)
                            for (stroke in (r?.get("strokes") as? List<*>).orEmpty()) {
                                val pts = (stroke as? List<*>).orEmpty().mapNotNull { p -> (p as? List<*>)?.let { l -> ((l.getOrNull(0) as? Number)?.toFloat() ?: return@let null) / mx * m.widthPixels to ((l.getOrNull(1) as? Number)?.toFloat() ?: return@let null) / my * m.heightPixels } }
                                drawn(app, pts, "screen")?.let { name ->
                                    runCatching { dev.autom8.system.PhoneFeatures.vibrate(app, mapOf("effect" to "click")) }
                                    dev.autom8.system.PhoneFeatures.toast(app, "Gesture: $name", false)
                                }
                            }
                            if (r?.get("waited") != true) Thread.sleep(350)        // an older helper answers at once: pace the asking here
                        }
                    } finally { runCatching { call("touchStop", emptyMap()) } }
                }
            }.onFailure { if (it !is InterruptedException) anywhereError = it.message }
            runCatching { Thread.sleep(30_000) }      // Shizuku not ready or dropped: the next sync starts it again
        }, "gesture-screen").apply { isDaemon = true; start() }
    }
    /** The screen just came on while locked: with "Draw right after waking" on, the dark pad is there for a moment. */
    fun onWake(context: Context) {
        if (!afterWakeOn(context) || all(context).isEmpty()) return
        if (!context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) return
        // Not over a call or an alarm that woke the screen.
        if (context.getSystemService(android.media.AudioManager::class.java).mode != android.media.AudioManager.MODE_NORMAL) return
        runCatching { context.startActivity(Intent(context, GestureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION).putExtra("quick", true)) }
    }

    // ------------------------------------------------------------ The edge handle

    fun handleOn(context: Context) = context.autom8.db.get("settings", "gestures.handle") == true
    /** side: "right" | "left"; position: 0–100 (% down the screen). */
    fun handleSide(context: Context) = context.autom8.db.get("settings", "gestures.handleSide") as? String ?: "right"
    fun handlePosition(context: Context) = ((context.autom8.db.get("settings", "gestures.handlePosition") as? Number)?.toInt() ?: 62).coerceIn(5, 95)

    private val main = Handler(Looper.getMainLooper())
    private var handle: View? = null
    private var trail: TrailView? = null
    private var shownFor: String? = null

    /** Shows, moves or removes the handle to match the settings (call after changing them, and when accessibility connects). */
    fun sync(context: Context) = main.post {
        val service = dev.autom8.system.ScreenAdapter.current
        val want = service != null && handleOn(context) && all(context).isNotEmpty()
        val key = "${handleSide(context)}:${handlePosition(context)}"
        if (handle != null && (!want || key != shownFor || handle?.context !== service)) { runCatching { (handle!!.context.getSystemService(WindowManager::class.java)).removeView(handle) }; handle = null }
        if (!want || handle != null || service == null) return@post
        val wm = service.getSystemService(WindowManager::class.java)
        val d = service.resources.displayMetrics
        val right = handleSide(context) == "right"
        val points = ArrayList<Pair<Float, Float>>()
        val v = object : View(service) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66FFFFFF; style = Paint.Style.FILL }
            val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000; style = Paint.Style.STROKE; strokeWidth = d.density }
            override fun onDraw(c: Canvas) {
                val w = width.toFloat(); val h = height.toFloat(); val bar = 5 * d.density
                val l = if (right) w - bar - 2 * d.density else 2 * d.density
                c.drawRoundRect(l, 0f, l + bar, h, bar, bar, paint); c.drawRoundRect(l, 0f, l + bar, h, bar, bar, edge)
            }
            @Suppress("ClickableViewAccessibility")
            override fun onTouchEvent(e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { points.clear(); points += e.rawX to e.rawY; showTrail(service, wm); trail?.add(e.rawX, e.rawY) }
                    MotionEvent.ACTION_MOVE -> { for (i in 0 until e.historySize) { val x = e.rawX - e.x + e.getHistoricalX(i); val y = e.rawY - e.y + e.getHistoricalY(i); points += x to y; trail?.add(x, y) }; points += e.rawX to e.rawY; trail?.add(e.rawX, e.rawY) }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val drawn = points.toList(); points.clear()
                        val name = if (e.actionMasked == MotionEvent.ACTION_UP) drawn(service.applicationContext, drawn, "handle") else null
                        trail?.finish(name, length(drawn) > 60f) { hideTrail(wm) } ?: hideTrail(wm)
                    }
                }
                return true
            }
        }
        val lp = WindowManager.LayoutParams((22 * d.density).toInt(), (120 * d.density).toInt(), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or (if (right) Gravity.END else Gravity.START); y = (d.heightPixels * handlePosition(context) / 100f - 60 * d.density).toInt().coerceAtLeast(0)
        }
        runCatching { wm.addView(v, lp); handle = v; shownFor = key }
    }

    private fun showTrail(service: Context, wm: WindowManager) {
        if (trail != null) return
        val t = TrailView(service)
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
            if (android.os.Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        runCatching { wm.addView(t, lp); trail = t }
    }
    private fun hideTrail(wm: WindowManager) { trail?.let { runCatching { wm.removeView(it) } }; trail = null }

    /** The line you're drawing, and the gesture's name (or a miss) for a moment when you lift your finger. */
    class TrailView(context: Context) : View(context) {
        private val path = Path(); private var started = false; private var label: String? = null; private var miss = false
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8E7CF0.toInt(); style = Paint.Style.STROKE; strokeWidth = 7 * resources.displayMetrics.density; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 20 * resources.displayMetrics.scaledDensity; textAlign = Paint.Align.CENTER; setShadowLayer(8f, 0f, 2f, Color.BLACK) }
        private val location = IntArray(2)
        fun add(rawX: Float, rawY: Float) { getLocationOnScreen(location); val x = rawX - location[0]; val y = rawY - location[1]; if (!started) { path.moveTo(x, y); started = true } else path.lineTo(x, y); invalidate() }
        fun clear() { path.reset(); started = false; label = null; miss = false; line.color = 0xFF8E7CF0.toInt(); invalidate() }
        fun finish(name: String?, wasShape: Boolean, done: () -> Unit) {
            label = name ?: if (wasShape) "No gesture like that" else null; miss = name == null
            line.color = if (name != null) 0xFF3FB6A8.toInt() else 0x99FF6B6B.toInt(); invalidate()
            postDelayed(done, if (label == null) 60 else 650)
        }
        override fun onDraw(c: Canvas) { c.drawPath(path, line); label?.let { c.drawText(it, width / 2f, height * 0.42f, text) } }
    }

    // ------------------------------------------------------------ The pad's launcher icon (for the side button)

    fun padIcon(context: Context) = context.packageManager.getComponentEnabledSetting(android.content.ComponentName(context, "dev.autom8.GesturePad")) == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    fun setPadIcon(context: Context, on: Boolean) = runCatching { context.packageManager.setComponentEnabledSetting(android.content.ComponentName(context, "dev.autom8.GesturePad"),
        if (on) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED, android.content.pm.PackageManager.DONT_KILL_APP) }
    fun openPad(context: Context) = context.startActivity(Intent(context, GestureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/**
 * The gesture pad: a black, dim screen you draw on. Opens over the lock screen without unlocking it. After a gesture
 * (or 10 seconds of nothing) it closes, and if the phone was asleep or locked when it opened, the screen goes off again.
 */
class GestureActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var wasLocked = false
    /** Opened by itself when the screen woke: there for a few seconds; a tap or doing nothing just shows the lock screen. */
    private var quick = false
    private val idle = Runnable { leave(sleep = !quick) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        wasLocked = getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        quick = intent?.getBooleanExtra("quick", false) == true
        val window0 = if (quick) 3500L else 10_000L
        if (android.os.Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.attributes = window.attributes.apply { screenBrightness = 0.02f; if (android.os.Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.BLACK))
        window.decorView.setBackgroundColor(Color.BLACK)
        if (android.os.Build.VERSION.SDK_INT >= 30) window.insetsController?.let { it.hide(android.view.WindowInsets.Type.systemBars()); it.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE }
        val trail = Gestures.TrailView(this)
        val points = ArrayList<Pair<Float, Float>>()
        val hint = Gestures.names(this).isEmpty()
        val v = object : View(this) {
            private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x44FFFFFF; textSize = 14 * resources.displayMetrics.scaledDensity; textAlign = Paint.Align.CENTER }
            override fun onDraw(c: Canvas) { if (hint) c.drawText("No gestures saved yet (record one with the Gestures add-on)", width / 2f, height * 0.5f, small) }
            @Suppress("ClickableViewAccessibility")
            override fun onTouchEvent(e: MotionEvent): Boolean {
                main.removeCallbacks(idle)
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { points.clear(); trail.clear(); points += e.rawX to e.rawY; trail.add(e.rawX, e.rawY) }
                    MotionEvent.ACTION_MOVE -> { points += e.rawX to e.rawY; trail.add(e.rawX, e.rawY) }
                    MotionEvent.ACTION_UP -> {
                        val drawn = points.toList()
                        val name = Gestures.drawn(applicationContext, drawn, "pad")
                        // In the after-waking pad, a tap (or a scribble that isn't a gesture) means "I just want my phone": get out of the way.
                        val wasTap = drawn.size <= 4
                        trail.finish(name, !wasTap) { if (name != null) leave(sleep = true) else if (quick) leave(sleep = false) else { trail.clear(); main.postDelayed(idle, window0) } }
                    }
                }
                return true
            }
        }
        setContentView(android.widget.FrameLayout(this).apply { setBackgroundColor(Color.BLACK); addView(v, -1, -1); addView(trail, -1, -1) })
        main.postDelayed(idle, window0)
    }
    private fun leave(sleep: Boolean = true) {
        main.removeCallbacks(idle)
        if (isFinishing) return
        finish(); if (quick) overridePendingTransition(0, 0)
        // It was asleep / locked when the pad opened: back to sleep (needs Autom8 UI automation; otherwise the screen times out by itself).
        if (wasLocked && sleep) main.postDelayed({ runCatching { dev.autom8.system.ScreenAdapter.current?.perform("lock") } }, 250)
    }
    override fun onPause() { super.onPause(); if (!isFinishing) { main.removeCallbacks(idle); finish() } }
    override fun onDestroy() { main.removeCallbacks(idle); super.onDestroy() }
}
