package dev.autom8.system

import android.accessibilityservice.*
import android.graphics.Path
import android.view.accessibility.*
import android.os.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Optional user-enabled adapter. No default-assistant or other service settings are replaced. */
class ScreenAdapter: AccessibilityService() {
    companion object {
        private val state=androidx.compose.runtime.mutableStateOf<ScreenAdapter?>(null)
        /** The connected service, observable from Compose. */
        var current: ScreenAdapter? get()=state.value; set(v) {state.value=v}
        /** Set at app start so a dropped connection can be repaired on demand. */
        @Volatile var appContext: android.content.Context?=null
        fun requireEnabled(): ScreenAdapter=current ?: appContext?.takeIf {android.os.Looper.myLooper()!=android.os.Looper.getMainLooper() && AccessibilityKeeper.ensure(it)}?.let {current} ?: error("Turn on Autom8 UI automation in Android Accessibility settings, then grant this automation Screen control")
        /** Listed as on in Android settings (it may still be blocked from connecting). */
        fun enabledInSettings(context: android.content.Context)=android.provider.Settings.Secure.getString(context.contentResolver,android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().contains("${context.packageName}/")
    }
    override fun onServiceConnected() {
        current=this;AccessibilityKeeper.markWanted(this)
        runCatching {Overlay.promote(this)}
        runCatching {dev.autom8.runtime.Gestures.sync(applicationContext)}
        // Swipes on the fingerprint sensor (only phones whose sensor reports them: most rear and side sensors, not in-display ones).
        runCatching {
            if(Build.VERSION.SDK_INT>=26 && fingerprintGestureController.isGestureDetectionAvailable) fingerprintGestureController.registerFingerprintGestureCallback(object: FingerprintGestureController.FingerprintGestureCallback() {
                override fun onGestureDetected(gesture: Int) {
                    val direction=when(gesture) {FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_UP->"up";FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_DOWN->"down";FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_LEFT->"left";else->"right"}
                    dev.autom8.runtime.Scheduler.dispatch(applicationContext,"fingerprint.swipe",mapOf("direction" to direction))
                }
            },null)
        }
    }
    /** Whether this phone's fingerprint sensor reports swipes. */
    fun fingerprintSwipes()=runCatching {Build.VERSION.SDK_INT>=26 && fingerprintGestureController.isGestureDetectionAvailable}.getOrDefault(false)
    override fun onDestroy() {if(current===this)current=null;super.onDestroy()}
    override fun onUnbind(intent: android.content.Intent?): Boolean {if(current===this)current=null;return super.onUnbind(intent)}
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        Recorder.onEvent(this, event)
        // Focus mode: a blocked app coming to the front on the real screen goes back home.
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && (Build.VERSION.SDK_INT < 30 || event.displayId == android.view.Display.DEFAULT_DISPLAY)) {}
        // Which app is in front: a real screen of an app (not a dialog, the keyboard or the notification shade) on the phone's own display.
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && (Build.VERSION.SDK_INT < 30 || event.displayId == android.view.Display.DEFAULT_DISPLAY)) {
            val pkg = event.packageName?.toString(); val cls = event.className?.toString()
            if (pkg != null && cls != null && isScreen(pkg, cls)) dev.autom8.runtime.RuntimeService.frontSeen(pkg)
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED || event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) watchText()
    }

    private val screens = HashMap<String, Boolean>()
    private fun isScreen(pkg: String, cls: String): Boolean = screens.getOrPut("$pkg/$cls") { if (screens.size > 400) screens.clear()
        runCatching { packageManager.getActivityInfo(android.content.ComponentName(pkg, cls), 0); true }.getOrDefault(false) }

    // "Text appears on screen" trigger: checks at most every 800 ms, fires when the text appears (not while it stays).
    private var lastTextCheck = 0L
    private val textShown = mutableMapOf<String, Boolean>()
    private fun watchText() {
        val now = System.currentTimeMillis(); if (now - lastTextCheck < 800) return; lastTextCheck = now
        val autos = runCatching { dev.autom8.runtime.TriggerOptions.using(this, "screen.text") }.getOrDefault(emptyList())
        if (autos.isEmpty()) return
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString()
        for (a in autos) {
            val o = dev.autom8.runtime.TriggerOptions.get(this, a.optionsId)
            val text = dev.autom8.runtime.TriggerOptions.text(o, "text"); if (text.isEmpty()) continue
            val app = dev.autom8.runtime.TriggerOptions.text(o, "app")
            val visible = (app.isEmpty() || app == pkg) && root.findAccessibilityNodeInfosByText(text).any { it.isVisibleToUser }
            if (visible && textShown[a.optionsId] != true) dev.autom8.runtime.TriggerOptions.fire(this, a, "screen.text", mapOf("text" to text, "package" to pkg))
            textShown[a.optionsId] = visible
        }
    }
    override fun onInterrupt() {}
    /** PNG of the current screen (Android 11+). */
    fun screenshot(): ByteArray = AgentControls.outOfShot(this) { shot() }
    private fun shot(): ByteArray {
        check(Build.VERSION.SDK_INT>=30) {"Screenshots need Android 11 or newer"}
        val done=CountDownLatch(1);var png:ByteArray?=null;var failure:String?=null
        takeScreenshot(android.view.Display.DEFAULT_DISPLAY,mainExecutor,object:TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                try {
                    val hw=android.graphics.Bitmap.wrapHardwareBuffer(result.hardwareBuffer,result.colorSpace) ?: error("Screenshot buffer unavailable")
                    val soft=hw.copy(android.graphics.Bitmap.Config.ARGB_8888,false);result.hardwareBuffer.close()
                    png=java.io.ByteArrayOutputStream().also {soft.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}.toByteArray()
                } catch(e:Exception) {failure=e.message} finally {done.countDown()}
            }
            override fun onFailure(errorCode: Int) {failure="Android refused the screenshot (code $errorCode)";done.countDown()}
        })
        check(done.await(5,TimeUnit.SECONDS)) {"Screenshot timed out"}
        return png ?: error(failure ?: "Screenshot failed")
    }
    fun perform(action: String): Map<String,Any?> {
        val id=when(action) {"back"->GLOBAL_ACTION_BACK;"home"->GLOBAL_ACTION_HOME;"recents"->GLOBAL_ACTION_RECENTS;"notifications"->GLOBAL_ACTION_NOTIFICATIONS;"quickSettings"->GLOBAL_ACTION_QUICK_SETTINGS;"lock"->{check(Build.VERSION.SDK_INT>=28) {"Lock screen requires Android 9 or later"};GLOBAL_ACTION_LOCK_SCREEN}
            "appDrawer"->{check(Build.VERSION.SDK_INT>=31) {"Opening the app drawer needs Android 12 or later"};GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS}
            "screenshot"->{check(Build.VERSION.SDK_INT>=28) {"Screenshots need Android 9 or later"};GLOBAL_ACTION_TAKE_SCREENSHOT}
            "powerMenu"->GLOBAL_ACTION_POWER_DIALOG;"splitScreen"->GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN
            "closeNotifications"->{check(Build.VERSION.SDK_INT>=31) {"Needs Android 12 or later"};GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE}
            else->error("Unknown global action")}
        check(performGlobalAction(id)) {"Android rejected the global action"};return mapOf("performed" to true)
    }
    fun matches(text: String): List<Map<String,Any?>> {
        require(text.isNotBlank())
        val nodes=rootInActiveWindow?.findAccessibilityNodeInfosByText(text).orEmpty()
        return nodes.filter {it.isVisibleToUser}.take(100).map {mapOf("text" to it.text?.toString(),"description" to it.contentDescription?.toString(),"clickable" to it.isClickable,"package" to it.packageName?.toString())}
    }
    fun click(text: String): Map<String,Any?> {
        require(text.isNotBlank())
        val all=rootInActiveWindow?.findAccessibilityNodeInfosByText(text).orEmpty().filter {it.isVisibleToUser}
        val exact=all.filter {it.text?.toString()==text || it.contentDescription?.toString()==text}
        val matches=if(exact.isNotEmpty())exact else all
        require(matches.size==1) {"Expected one visible match; found ${matches.size}. Refine the text."}
        var node: AccessibilityNodeInfo?=matches.single()
        repeat(8) {if(node?.isClickable!=true)node=node?.parent}
        check(node?.performAction(AccessibilityNodeInfo.ACTION_CLICK)==true) {"Matching element does not accept clicks"}
        return mapOf("performed" to true)
    }
    fun tap(x: Int,y: Int): Map<String,Any?> = AgentControls.passThrough { tapAt(x,y) }
    private fun tapAt(x: Int,y: Int): Map<String,Any?> {
        val metrics=resources.displayMetrics;require(x in 0 until metrics.widthPixels && y in 0 until metrics.heightPixels) {"Coordinates are outside the display"}
        val done=CountDownLatch(1);var completed=false;var accepted=false
        Handler(Looper.getMainLooper()).post {
            val path=Path().apply {moveTo(x.toFloat(),y.toFloat())}
            accepted=dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path,0,60)).build(),object: GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {completed=true;done.countDown()}
                override fun onCancelled(gestureDescription: GestureDescription?) {done.countDown()}
            },null)
            if(!accepted)done.countDown()
        }
        check(done.await(3,TimeUnit.SECONDS) && accepted && completed) {"Gesture was cancelled or rejected"}
        return mapOf("performed" to true)
    }
    // ------------------------------------------------------------ Elements: the app's own UI tree, for robust navigation

    @Volatile private var snapshot: List<AccessibilityNodeInfo> = emptyList()
    @Volatile private var snapshotLabels: List<String> = emptyList()
    @Volatile private var snapshotDisplay: Int? = null

    /** The app window of [display] (null = the real screen). */
    fun rootFor(display: Int?): AccessibilityNodeInfo? {
        if (display == null || Build.VERSION.SDK_INT < 30) return rootInActiveWindow
        val windows = windowsOnAllDisplays.get(display).orEmpty()
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val w = apps.firstOrNull { it.isFocused || it.isActive } ?: apps.maxByOrNull { it.layer } ?: windows.maxByOrNull { it.layer }
        return w?.root
    }

    /** The package of the app in front (null when unknown). */
    fun currentApp(display: Int? = null): String? = rootFor(display)?.packageName?.toString()

    /**
     * Visible, meaningful elements of the active window, numbered for [tapElement]/[type]. Text-only nodes inside a tappable
     * parent are folded into the parent's label, so each entry is something a person would see as one control.
     */
    fun elements(max: Int = 150, display: Int? = null, full: Boolean = false): Map<String, Any?> {
        // An app that has just opened on the background screen takes a moment to have anything to read: wait for it (up to 6 s) rather than fail.
        var root = rootFor(display)
        if (root == null && display != null && android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) { val end = System.currentTimeMillis() + 6000
            while (root == null && System.currentTimeMillis() < end) { Thread.sleep(250); root = rootFor(display) } }
        root ?: error(if (display != null) "Can't read the background screen: nothing appeared on it within 6 seconds (is the phone asleep, or the app refusing to open in the background?)" else "Can't read the screen right now (no active window)")
        val found = ArrayList<AccessibilityNodeInfo>(); val rows = ArrayList<Map<String, Any?>>()
        val m = resources.displayMetrics; val screen = android.graphics.Rect(0, 0, m.widthPixels, m.heightPixels)
        fun label(n: AccessibilityNodeInfo): String {
            val own = listOfNotNull(n.text?.toString(), n.contentDescription?.toString(), if (Build.VERSION.SDK_INT >= 26) n.hintText?.toString() else null).firstOrNull { it.isNotBlank() }
            if (own != null) return if (full) own.trim().take(8000) else own.trim().replace(Regex("\\s+"), " ").take(80)
            val parts = ArrayList<String>()
            fun collect(c: AccessibilityNodeInfo?, depth: Int) {
                if (c == null || depth > 4 || parts.size >= 4) return
                listOfNotNull(c.text?.toString(), c.contentDescription?.toString()).firstOrNull { it.isNotBlank() }?.let { parts += it.trim() }
                for (i in 0 until c.childCount) collect(c.getChild(i), depth + 1)
            }
            for (i in 0 until n.childCount) collect(n.getChild(i), 1)
            return parts.joinToString(" · ").replace(Regex("\\s+"), " ").take(80).ifEmpty { n.viewIdResourceName?.substringAfter(":id/")?.replace('_', ' ').orEmpty() }
        }
        fun visit(n: AccessibilityNodeInfo?, insideTappable: Boolean) {
            if (n == null || found.size >= max || !n.isVisibleToUser) return
            val b = android.graphics.Rect(); n.getBoundsInScreen(b)
            if (b.width() <= 1 || b.height() <= 1 || !b.intersect(screen)) { for (i in 0 until n.childCount) visit(n.getChild(i), insideTappable); return }
            val tappable = n.isClickable || n.isLongClickable
            val actionable = tappable || n.isEditable || n.isScrollable || n.isCheckable
            val hasText = !n.text.isNullOrBlank() || !n.contentDescription.isNullOrBlank()
            if (actionable || (hasText && !insideTappable)) {
                found += n
                val type = n.className?.toString()?.substringAfterLast('.')?.removePrefix("AppCompat")?.removePrefix("Material") ?: "View"
                rows += linkedMapOf("id" to found.size, "text" to label(n), "type" to type,
                    "tap" to tappable, "edit" to n.isEditable, "scroll" to n.isScrollable, "password" to n.isPassword.takeIf { it },
                    "checked" to (if (n.isCheckable) n.isChecked else null), "selected" to n.isSelected.takeIf { it }, "focused" to n.isFocused.takeIf { it }, "enabled" to n.isEnabled,
                    "x" to b.centerX(), "y" to b.centerY(), "bounds" to listOf(b.left, b.top, b.right, b.bottom),
                    "resource" to n.viewIdResourceName?.substringAfter(":id/"))
            }
            for (i in 0 until n.childCount) visit(n.getChild(i), insideTappable || tappable)
        }
        visit(root, false)
        snapshot = found; snapshotDisplay = display; snapshotLabels = rows.map { it["text"]?.toString().orEmpty() }
        val outline = rows.joinToString("\n") { r ->
            val flags = listOfNotNull("tap".takeIf { r["tap"] == true }, "edit".takeIf { r["edit"] == true }, "password".takeIf { r["password"] == true }, "scroll".takeIf { r["scroll"] == true },
                r["checked"]?.let { if (it == true) "on" else "off" }, "selected".takeIf { r["selected"] == true }, "focused".takeIf { r["focused"] == true }, "disabled".takeIf { r["enabled"] == false })
            "[${r["id"]}] ${r["type"]} \"${r["text"]}\" at (${r["x"]},${r["y"]})" + if (flags.isEmpty()) "" else " " + flags.joinToString(",")
        }
        return mapOf("app" to root.packageName?.toString(), "width" to m.widthPixels, "height" to m.heightPixels, "elements" to rows, "outline" to outline, "count" to rows.size)
    }

    private fun element(id: Int): AccessibilityNodeInfo {
        val n = snapshot.getOrNull(id - 1) ?: error("No element $id. Call ui.elements() again: the screen may have changed")
        n.refresh(); return n
    }

    /** Taps element [id] from the last ui.elements(): its click action, a tappable parent, or a gesture at its centre. */
    fun tapElement(id: Int, long: Boolean = false, touch: ((Int, Int, Boolean) -> Unit)? = null): Map<String, Any?> {
        val n = element(id)
        val b = android.graphics.Rect(); n.getBoundsInScreen(b)
        val display = snapshotDisplay
        val before = fingerprint(display)
        sawSignIn = false
        var target: AccessibilityNodeInfo? = n
        repeat(6) { if (target != null && !(if (long) target!!.isLongClickable else target!!.isClickable)) target = target!!.parent }
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        if (target?.performAction(action) == true) {
            // Some apps report the click as handled but ignore it. If nothing changed, touch the screen for real.
            if (waitForChange(display, before, 1200)) {
                // Fingerprint/face prompts open a moment after the button reacts (and on the background screen are cancelled
                // again within ~0.5 s), so keep looking briefly.
                watchForSignIn(id)
                return mapOf("performed" to true, "how" to "action", "changed" to true, "signIn" to sawSignIn, "label" to snapshotLabels.getOrNull(id - 1))
            }
        }
        if (signInPrompt() != null || sawSignIn) return mapOf("performed" to true, "how" to "action", "changed" to true, "signIn" to true, "label" to snapshotLabels.getOrNull(id - 1))
        if (touch != null) touch(b.centerX(), b.centerY(), long) else gesture(b.centerX(), b.centerY(), b.centerX(), b.centerY(), if (long) 700 else 60, display)
        val changed = waitForChange(display, before, 1500)
        watchForSignIn(id)
        return mapOf("performed" to true, "how" to "touch", "changed" to changed, "signIn" to sawSignIn, "label" to snapshotLabels.getOrNull(id - 1))
    }

    /** After tapping something that looks like a sign-in button, watch a little longer for a fingerprint/face prompt. */
    private fun watchForSignIn(id: Int) {
        if (sawSignIn) return
        val label = snapshotLabels.getOrNull(id - 1).orEmpty().lowercase()
        val authish = Regex("sign ?in|log ?in|fingerprint|face|biometric|verify|unlock|authenticat|passkey").containsMatchIn(label)
        val until = System.currentTimeMillis() + if (authish) 3000 else 250
        while (System.currentTimeMillis() < until) { if (signInPrompt() != null) { sawSignIn = true; return }; Thread.sleep(100) }
    }

    /** A cheap signature of what's on [display]: texts and positions of the first few hundred nodes. */
    fun fingerprint(display: Int?): Int {
        val root = rootFor(display) ?: return 0
        var h = root.packageName?.hashCode() ?: 0; var count = 0
        val b = android.graphics.Rect()
        fun visit(x: AccessibilityNodeInfo?, depth: Int) {
            if (x == null || count > 400 || depth > 40) return
            count++
            x.getBoundsInScreen(b)
            h = 31 * h + (x.text?.hashCode() ?: 0) + 7 * (x.contentDescription?.hashCode() ?: 0) + b.top * 3 + b.left + (if (x.isChecked) 1 else 0) + (if (x.isSelected) 2 else 0)
            for (i in 0 until x.childCount) visit(x.getChild(i), depth + 1)
        }
        visit(root, 0)
        return h
    }

    /** True once the screen's fingerprint differs from [before], within [ms]. */
    /** Set when a sign-in prompt was seen while waiting for a tap to take effect (it may already be gone again). */
    @Volatile var sawSignIn = false
    fun waitForChange(display: Int?, before: Int, ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            Thread.sleep(120)
            // A fingerprint/face prompt opens on the real screen, not where the app is: that counts as a reaction.
            if (signInPrompt() != null) { sawSignIn = true; return true }
            if (fingerprint(display) != before) return true
        }
        return false
    }

    /** Types into element [id] (or the focused text box): replaces its text unless [append]; [submit] presses the keyboard's Enter/Send. */
    /** Is the box that type() would fill (element [id], or the focused one) a password box? Saved secrets only go into those. */
    fun isPasswordBox(id: Int?, display: Int? = null): Boolean {
        val root = rootFor(display) ?: return false
        val n = id?.let { runCatching { element(it) }.getOrNull() } ?: root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        return n.isPassword
    }
    fun type(text: String, id: Int?, append: Boolean, submit: Boolean, display: Int? = null): Map<String, Any?> {
        val root = rootFor(display) ?: error("No active window")
        var n = id?.let { element(it) } ?: root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: snapshot.firstOrNull { it.refresh() && it.isEditable && it.isVisibleToUser }
            ?: error("No text box is focused. Tap one first or pass its element id")
        if (!n.isEditable) {
            // A search button or similar: tapping it often opens a new screen with the real text box. Look for it there.
            n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            val until = System.currentTimeMillis() + 2500
            var box: AccessibilityNodeInfo? = null
            while (box == null && System.currentTimeMillis() < until) {
                Thread.sleep(250)
                val r = rootFor(display) ?: continue
                box = r.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable } ?: firstEditable(r)
            }
            n = box ?: error("Tapped it, but no text box appeared to type into")
        }
        if (!n.isFocused) n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val value = if (append) (n.text?.toString().orEmpty().takeIf { !n.isShowingHintText } ?: "") + text else text
        check(n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) })) { "That element doesn't accept text" }
        var submitted = false
        if (submit) { Thread.sleep(150); submitted = Build.VERSION.SDK_INT >= 30 && n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) }
        return mapOf("performed" to true, "submitted" to submitted)
    }

    private fun firstEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var found: AccessibilityNodeInfo? = null
        fun visit(x: AccessibilityNodeInfo?, d: Int) { if (x == null || found != null || d > 40) return; if (x.isEditable && x.isVisibleToUser) { found = x; return }; for (i in 0 until x.childCount) visit(x.getChild(i), d + 1) }
        visit(root, 0); return found
    }

    /** Scrolls element [id] (or the first scrollable area) "down"/"up"/"left"/"right"; falls back to a swipe. */
    fun scroll(direction: String, id: Int?, display: Int? = null): Map<String, Any?> {
        val forward = direction in setOf("down", "right")
        val n = id?.let { element(it) } ?: snapshot.firstOrNull { it.refresh() && it.isScrollable && it.isVisibleToUser }
        if (n != null && n.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) return mapOf("performed" to true, "how" to "action")
        val m = resources.displayMetrics; val cx = m.widthPixels / 2; val cy = m.heightPixels / 2; val dy = m.heightPixels / 3; val dx = m.widthPixels / 3
        return when (direction) {
            "down" -> gesture(cx, cy + dy / 2, cx, cy - dy / 2, 350, display); "up" -> gesture(cx, cy - dy / 2, cx, cy + dy / 2, 350, display)
            "right" -> gesture(cx + dx / 2, cy, cx - dx / 2, cy, 300, display); else -> gesture(cx - dx / 2, cy, cx + dx / 2, cy, 300, display)
        } + mapOf("how" to "gesture")
    }

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long, display: Int? = null) = gesture(x1, y1, x2, y2, ms, display)

    private fun gesture(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long, display: Int? = null): Map<String, Any?> =
        if (display == null) AgentControls.passThrough { stroke(x1, y1, x2, y2, ms, null) } else stroke(x1, y1, x2, y2, ms, display)
    private fun stroke(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long, display: Int?): Map<String, Any?> {
        val m = resources.displayMetrics
        listOf(x1, x2).forEach { require(it in 0 until m.widthPixels) { "x is outside the screen" } }; listOf(y1, y2).forEach { require(it in 0 until m.heightPixels) { "y is outside the screen" } }
        val done = CountDownLatch(1); var completed = false; var accepted = false
        Handler(Looper.getMainLooper()).post {
            val path = Path().apply { moveTo(x1.toFloat(), y1.toFloat()); if (x1 != x2 || y1 != y2) lineTo(x2.toFloat(), y2.toFloat()) }
            val builder = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms.coerceIn(10, 5000)))
            if (display != null && Build.VERSION.SDK_INT >= 30) builder.setDisplayId(display)
            accepted = dispatchGesture(builder.build(), object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) { completed = true; done.countDown() }
                override fun onCancelled(gestureDescription: GestureDescription?) { done.countDown() }
            }, null)
            if (!accepted) done.countDown()
        }
        check(done.await(ms + 3000, TimeUnit.MILLISECONDS) && accepted && completed) { "Gesture was cancelled or rejected" }
        return mapOf("performed" to true)
    }


    // ------------------------------------------------------------ Sign-in prompts (fingerprint / face / PIN)


    /** The system's fingerprint/face/PIN prompt, on any display (it always shows on the real screen), or null. */
    fun signInPrompt(): AccessibilityNodeInfo? {
        val windows = if (Build.VERSION.SDK_INT >= 30) { val all = windowsOnAllDisplays; (0 until all.size()).flatMap { all.valueAt(it) } } else windows
        for (w in windows) {
            val title = w.title?.toString().orEmpty()
            // The shade, status bar, lock screen and nav bar can contain words like "fingerprint" (even Autom8's own notification).
            if (Regex("Notification|StatusBar|Keyguard|NavigationBar|Bouncer|ScreenDecor", RegexOption.IGNORE_CASE).containsMatchIn(title)) continue
            val r = w.root ?: continue
            val pkg = r.packageName?.toString() ?: continue
            if (pkg.contains("biometric")) return r          // Samsung's (and others') dedicated biometric prompt app
            if (pkg != "com.android.systemui") continue
            // Android's own prompt: recognise it by its view ids, not by words.
            var hit = false
            fun visit(n: AccessibilityNodeInfo?, depth: Int) {
                if (n == null || hit || depth > 25) return
                val id = n.viewIdResourceName.orEmpty()
                if (id.contains("biometric") || id.contains("auth_container") || id.contains("credential_")) { hit = true; return }
                for (k in 0 until n.childCount) visit(n.getChild(k), depth + 1)
            }
            visit(r, 0)
            if (hit) return r
        }
        return null
    }

    fun signInPromptInfo(): Map<String, Any?> {
        val r = signInPrompt() ?: return mapOf("showing" to false)
        val texts = mutableListOf<String>()
        fun visit(n: AccessibilityNodeInfo?, depth: Int) { if (n == null || depth > 25 || texts.size > 20) return; listOfNotNull(n.text?.toString(), n.contentDescription?.toString()).filter { it.isNotBlank() }.forEach { texts += it }; for (k in 0 until n.childCount) visit(n.getChild(k), depth + 1) }
        visit(r, 0)
        return mapOf("showing" to true, "app" to r.packageName?.toString(), "texts" to texts.distinct())
    }

    /** Taps the prompt's "use password / PIN / pattern" option (or Cancel, which makes most apps offer their password sign-in). */
    fun chooseSignInAlternative(): Boolean {
        val r = signInPrompt() ?: return false
        val clickable = mutableListOf<AccessibilityNodeInfo>()
        fun visit(n: AccessibilityNodeInfo?, depth: Int) { if (n == null || depth > 25) return; if (n.isClickable && n.isVisibleToUser) clickable += n; for (k in 0 until n.childCount) visit(n.getChild(k), depth + 1) }
        visit(r, 0)
        fun label(n: AccessibilityNodeInfo): String {
            val own = listOfNotNull(n.text, n.contentDescription).joinToString(" ")
            if (own.isNotBlank()) return own.lowercase()
            val sb = StringBuilder(); fun c(x: AccessibilityNodeInfo?, d: Int) { if (x == null || d > 3) return; x.text?.let { sb.append(it).append(' ') }; for (k in 0 until x.childCount) c(x.getChild(k), d + 1) }; c(n, 0)
            return sb.toString().lowercase()
        }
        val pick = clickable.firstOrNull { l -> Regex("password|pin|pattern|account|credential|other").containsMatchIn(label(l)) }
            ?: clickable.firstOrNull { l -> Regex("cancel|not now|close").containsMatchIn(label(l)) }
            ?: return false
        return pick.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    /** Clicks the element labelled [label] on [display] (null = the real screen). */
    fun clickLabel(display: Int?, label: String): Boolean {
        val root = rootFor(display) ?: return false
        val want = label.lowercase()
        var found: AccessibilityNodeInfo? = null
        fun visit(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || found != null || depth > 40) return
            if (listOfNotNull(n.text, n.contentDescription).any { val t = it.toString().lowercase(); t.isNotBlank() && (t == want || (want.isNotBlank() && (want.contains(t) || t.contains(want)))) }) { found = n; return }
            for (k in 0 until n.childCount) visit(n.getChild(k), depth + 1)
        }
        visit(root, 0)
        var t = found ?: return false
        repeat(6) { if (!t.isClickable) t = t.parent ?: return@repeat }
        return t.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    /** Taps a "sign in with fingerprint/face" style button on [display] (used when the original label isn't known). */
    fun clickBiometricButton(display: Int?): Boolean {
        val root = rootFor(display) ?: return false
        var found: AccessibilityNodeInfo? = null
        fun visit(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || found != null || depth > 40) return
            val t = listOfNotNull(n.text, n.contentDescription).joinToString(" ").lowercase()
            if (Regex("fingerprint|face id|face or|biometric|touch id").containsMatchIn(t)) { found = n; return }
            for (k in 0 until n.childCount) visit(n.getChild(k), depth + 1)
        }
        visit(root, 0)
        var t = found ?: return false
        repeat(6) { if (!t.isClickable) t = t.parent ?: return@repeat }
        return t.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }
}
