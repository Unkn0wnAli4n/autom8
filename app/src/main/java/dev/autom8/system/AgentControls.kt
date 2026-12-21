package dev.autom8.system

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.runtime.mutableStateOf
import dev.autom8.Autom8App
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Stop and Take over buttons drawn over other apps while the screen agent works, on the real screen or the background one.
 * Hidden while Autom8 itself is open (it has its own controls there). With "Hide the buttons from the agent" on, they are
 * left out of the agent's screenshots, and its taps always pass through them.
 */
object AgentControls {
    data class Active(val automationId: String, val name: String, val task: String)

    val active = mutableStateOf<Active?>(null)
    /** The person has taken over the real screen: the agent's next action waits until they hand back. */
    val paused = mutableStateOf(false)

    private val main = Handler(Looper.getMainLooper())
    private var view: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var manager: WindowManager? = null
    private var takeOver: TextView? = null
    private var label: TextView? = null

    private fun setting(context: Context, key: String, default: Boolean): Boolean =
        ((context.applicationContext as Autom8App).db.get("settings", key) as? Boolean) ?: default
    fun enabled(context: Context) = setting(context, "agent.controls", true)
    fun hiddenFromAgent(context: Context) = setting(context, "agent.controls.hidden", true)

    fun begin(context: Context, automationId: String, name: String, task: String) {
        active.value = Active(automationId, name, task); paused.value = false
        refresh(context)
    }

    fun end(context: Context, automationId: String) {
        if (active.value?.automationId != automationId) return
        active.value = null; paused.value = false
        refresh(context)
    }

    /** Waits while the person is in control of the real screen. */
    fun awaitControl(check: () -> Unit) { while (paused.value) { check(); Thread.sleep(150) } }

    /** Shows or removes the buttons for the current state: an agent running, Autom8 not in front. */
    fun refresh(context: Context) = main.post {
        val a = active.value
        val want = a != null && InputRequests.foreground == 0 && enabled(context)
        if (!want) { remove(); return@post }
        if (view == null) add(context.applicationContext)
        val inControl = paused.value || HiddenScreen.paused.value
        label?.text = if (inControl) "You're in control" else "${a!!.name} is working"
        takeOver?.text = if (inControl) "Hand back" else "Take over"
    }

    private fun add(context: Context) {
        val (host, type) = ScreenAdapter.current?.let { it to WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY }
            ?: if (Settings.canDrawOverlays(context)) context to WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else return
        val d = context.resources.displayMetrics.density
        fun pill(color: Int) = GradientDrawable().apply { cornerRadius = 20 * d; setColor(color) }
        fun button(text: String, color: Int, onClick: () -> Unit) = TextView(host).apply {
            this.text = text; setTextColor(0xFFFFFFFF.toInt()); textSize = 14f; typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt()); background = pill(color)
            setOnClickListener { onClick() }
        }
        val row = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt()); background = pill(0xE6202124.toInt())
            elevation = 6 * d
        }
        label = TextView(host).apply { setTextColor(0xFFFFFFFF.toInt()); textSize = 13f; maxLines = 1; maxWidth = (150 * d).toInt(); ellipsize = android.text.TextUtils.TruncateAt.END }
        row.addView(label)
        val gap = { View(host).apply { layoutParams = LinearLayout.LayoutParams((8 * d).toInt(), 1) } }
        row.addView(gap())
        takeOver = button("Take over", 0xFF3D5AFE.toInt()) { toggle(context) }
        row.addView(takeOver)
        row.addView(gap())
        row.addView(button("Stop", 0xFFD93025.toInt()) { stop(context) })
        val bottom = (context.applicationContext as Autom8App).db.get("settings", "agent.controls.where") == "bottom"
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL or if (bottom) Gravity.BOTTOM else Gravity.TOP
            y = ((if (bottom) 96 else 40) * d).toInt()
        }
        val wm = host.getSystemService(WindowManager::class.java)
        runCatching { wm.addView(row, lp) }.onFailure { return }
        view = row; params = lp; manager = wm
    }

    private fun remove() {
        view?.let { v -> runCatching { manager?.removeView(v) } }
        view = null; params = null; manager = null; takeOver = null; label = null
    }

    private fun toggle(context: Context) {
        val a = active.value ?: return
        val hidden = HiddenScreen.active()?.takeIf { it.automationId == a.automationId }
        if (hidden != null) {
            HiddenScreen.paused.value = !HiddenScreen.paused.value
            // Taking over the background screen happens in its live view.
            if (HiddenScreen.paused.value) context.startActivity(Intent(context, dev.autom8.MainActivity::class.java).putExtra("agent", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } else paused.value = !paused.value
        refresh(context)
    }

    private fun stop(context: Context) {
        val a = active.value ?: return
        paused.value = false; HiddenScreen.paused.value = false
        dev.autom8.runtime.Scheduler.cancel(context.applicationContext as Autom8App, a.automationId)
        active.value = null
        refresh(context)
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) { block(); return }
        val done = CountDownLatch(1)
        main.post { try { block() } finally { done.countDown() } }
        done.await(1, TimeUnit.SECONDS)
    }

    /** Runs [capture] with the buttons out of the picture, when they are hidden from the agent. */
    fun <T> outOfShot(context: Context, capture: () -> T): T {
        val v = view
        if (v == null || !hiddenFromAgent(context)) return capture()
        onMain { v.visibility = View.INVISIBLE }
        Thread.sleep(60)
        try { return capture() } finally { onMain { if (view === v) v.visibility = View.VISIBLE } }
    }

    /** Runs a gesture with the buttons letting touches through, so the agent can't press them by accident. */
    fun <T> passThrough(gesture: () -> T): T {
        val v = view; val lp = params; val wm = manager
        if (v == null || lp == null || wm == null) return gesture()
        onMain { lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE; runCatching { wm.updateViewLayout(v, lp) } }
        try { return gesture() } finally { onMain { if (view === v) { lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv(); runCatching { wm.updateViewLayout(v, lp) } } } }
    }
}
