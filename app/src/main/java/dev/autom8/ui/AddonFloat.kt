@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.autom8.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.lifecycle.*
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.autom8.autom8
import dev.autom8.data.UserAddons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * An add-on page that floats over every app (a page with "float": true). It opens as a panel at the bottom of the
 * screen, so the app above it can still be used, and shrinks to a bubble that can be dragged anywhere; drag the
 * bubble to the bottom of the screen, or long-press it, to close. The add-on only describes the page, as for any
 * page; this draws it. Runs as a foreground service so listening keeps working while another app is in front.
 */
class AddonFloat : Service(), LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    override val viewModelStore = ViewModelStore()
    private var wm: WindowManager? = null
    private var view: ComposeView? = null
    private var lp: WindowManager.LayoutParams? = null
    private val surface = AddonSurface()
    private val mini = mutableStateOf(false)
    private val listening = mutableStateOf(false)
    private val heard = mutableStateOf("")
    private val keyboard = mutableIntStateOf(0)
    private var recognizer: SpeechRecognizer? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() { super.onCreate(); saved.performRestore(null); registry.currentState = Lifecycle.State.CREATED }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CLOSE) { close(); return START_NOT_STICKY }
        foreground()
        val request = pending.also { pending = null }
        if (request != null) {
            // Asked for again while open (the assistant gesture a second time): the same page comes back to the front.
            if (surface.stack.lastOrNull()?.let { it.addon == request.addon && it.page == request.page } == true) surface.stack[surface.stack.lastIndex] = request
            else { surface.stack.clear(); surface.stack += request }
        }
        if (surface.stack.isEmpty()) { close(); return START_NOT_STICKY }
        // The window can be taken away without this knowing (the accessibility service restarting): put it back.
        // Asked for again: the window is made afresh, because Android can take an overlay away without telling its owner.
        view?.let { v -> runCatching { wm?.removeViewImmediate(v) }; view = null }
        if (view == null && !open()) return START_NOT_STICKY
        mini.value = false; mode(false); again.intValue++
        android.util.Log.i(TAG, "shown ${surface.stack.lastOrNull()?.let { it.addon + "." + it.page }}")
        return START_NOT_STICKY
    }

    private fun foreground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("addon-float", "Add-on panel (while open)", NotificationManager.IMPORTANCE_LOW))
        val close = PendingIntent.getService(this, 1, Intent(this, AddonFloat::class.java).setAction(ACTION_CLOSE), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = NotificationCompat.Builder(this, "addon-float").setSmallIcon(dev.autom8.R.drawable.ic_autom8).setContentTitle("An Autom8 add-on is open over your apps")
            .setContentText("Tap Close to put it away").setOngoing(true).addAction(0, "Close", close).build()
        val mic = Build.VERSION.SDK_INT >= 30 && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        runCatching { if (mic) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else error("no mic") }
            .recoverCatching { if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(ID, n) }
    }

    private fun open(): Boolean {
        val host: Context = dev.autom8.system.ScreenAdapter.current ?: this
        val type = if (host !== this) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        if (host === this && !Settings.canDrawOverlays(this)) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return false }
        val w = host.getSystemService(WindowManager::class.java).also { wm = it }
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.BOTTOM; softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE; windowAnimations = android.R.style.Animation_InputMethod }
        lp = params
        val app = autom8
        val v = ComposeView(host).apply {
            setViewTreeLifecycleOwner(this@AddonFloat); setViewTreeSavedStateRegistryOwner(this@AddonFloat); setViewTreeViewModelStoreOwner(this@AddonFloat)
            setContent {
                Autom8Theme(app.db.get("settings", "theme") as? String ?: "system", app.db.get("settings", "dynamicColor") as? Boolean ?: false) {
                    if (surface.stack.isEmpty()) LaunchedEffect(Unit) { close() } else if (mini.value) Bubble() else Panel()
                }
            }
            // While the typing box has the keyboard: Back puts the keyboard away first.
            isFocusableInTouchMode = true
            setOnKeyListener { _, code, e -> if (code == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP) { focus(false); true } else false }
        }
        view = v
        // Floating windows aren't resized for the keyboard: measure it so the panel can lift its typing box above it.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(v) { _, insets ->
            val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
            val nav = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
            insetKeyboard = (ime - nav).coerceAtLeast(0); updateKeyboard(); insets
        }
        w.addView(v, params)
        registry.currentState = Lifecycle.State.RESUMED
        showing = true
        return true
    }

    private var insetKeyboard = 0
    private var a11yKeyboard = 0
    private fun updateKeyboard() { val k = maxOf(insetKeyboard, a11yKeyboard); if (k != keyboard.intValue) keyboard.intValue = k }
    // Where the keyboard is, from the accessibility service's view of the screen's windows (floating windows often get no keyboard insets).
    private val kbPoll = object : Runnable {
        override fun run() {
            val a = dev.autom8.system.ScreenAdapter.current
            val screen = resources.displayMetrics.heightPixels
            val ime = runCatching { a?.windows?.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let { w ->
                val b = android.graphics.Rect(); w.getBoundsInScreen(b); if (b.height() > screen / 8) (screen - b.top).coerceAtLeast(0) else 0 } }.getOrNull() ?: 0
            if (ime != a11yKeyboard) { a11yKeyboard = ime; updateKeyboard() }
            handler.postDelayed(this, 150)
        }
    }

    private fun close() {
        handler.removeCallbacksAndMessages(null)
        runCatching { recognizer?.destroy() }; recognizer = null; listening.value = false
        view?.let { v -> runCatching { wm?.removeViewImmediate(v) } }; view = null
        surface.stack.clear(); showing = false
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    private fun mode(small: Boolean) {
        val v = view ?: return; val p = lp ?: return
        if (small) {
            val m = resources.displayMetrics
            focus(false)
            p.width = WindowManager.LayoutParams.WRAP_CONTENT; p.height = WindowManager.LayoutParams.WRAP_CONTENT
            p.gravity = Gravity.TOP or Gravity.END; p.x = (m.widthPixels * 0.04f).toInt(); p.y = (m.heightPixels * 0.12f).toInt()
        } else { p.width = WindowManager.LayoutParams.MATCH_PARENT; p.height = WindowManager.LayoutParams.WRAP_CONTENT; p.gravity = Gravity.BOTTOM; p.x = 0; p.y = 0 }
        runCatching { wm?.updateViewLayout(v, p) }
    }

    /** Typing needs keyboard focus; the rest of the time the window never takes it, so the app underneath keeps its own. */
    private fun focus(on: Boolean) {
        val v = view ?: return; val p = lp ?: return
        val has = p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE == 0
        if (has == on) return
        p.flags = if (on) p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() else p.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        handler.removeCallbacks(kbPoll)
        if (on) handler.post(kbPoll) else { insetKeyboard = 0; a11yKeyboard = 0; keyboard.intValue = 0; getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0) }
        runCatching { wm?.updateViewLayout(v, p) }
    }

    private fun move(dx: Float, dy: Float) {
        val v = view ?: return; val p = lp ?: return
        if (p.gravity and Gravity.TOP != Gravity.TOP) return
        p.x += if (p.gravity and Gravity.END == Gravity.END) -dx.toInt() else dx.toInt(); p.y += dy.toInt()
        runCatching { wm?.updateViewLayout(v, p) }
    }

    /** Dropped near the bottom of the screen: closed, like a chat head. Otherwise it slides to the nearer edge. */
    private fun drop() {
        val p = lp ?: return; val v = view ?: return
        val m = resources.displayMetrics
        if (p.y > m.heightPixels * 0.82f) { close(); return }
        p.y = p.y.coerceIn((m.heightPixels * 0.04f).toInt(), (m.heightPixels * 0.8f).toInt())
        val right = p.gravity and Gravity.END == Gravity.END
        val left = if (right) m.widthPixels - p.x - v.width else p.x
        val toRight = left + v.width / 2 > m.widthPixels / 2
        if (toRight != right) { p.gravity = Gravity.TOP or (if (toRight) Gravity.END else Gravity.START); p.x = if (toRight) m.widthPixels - left - v.width else left }
        android.animation.ValueAnimator.ofInt(p.x, (m.widthPixels * 0.02f).toInt()).apply {
            duration = 220; interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { p.x = it.animatedValue as Int; runCatching { wm?.updateViewLayout(v, p) } }
            start()
        }
    }

    /** Listens once with the phone's own speech recogniser and hands over what was said. */
    private fun listen(onText: (String) -> Unit) {
        if (listening.value) { runCatching { recognizer?.stopListening() }; return }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // A floating window can't ask for a permission itself: a see-through screen of Autom8's asks, then goes away.
            surface.message.value = "Allow the microphone, then tap the mic again."
            runCatching { startActivity(Intent(this, dev.autom8.AssistActivity::class.java).setAction(dev.autom8.AssistActivity.ASK_MIC).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }; return }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { surface.message.value = "This phone has no speech recogniser set up."; return }
        runCatching { recognizer?.destroy() }
        val r = SpeechRecognizer.createSpeechRecognizer(this).also { recognizer = it }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(b: Bundle?) { listening.value = false; heard.value = ""; b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(onText) }
            override fun onPartialResults(b: Bundle?) { b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { heard.value = it } }
            override fun onError(error: Int) { listening.value = false; heard.value = "" }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        listening.value = true; heard.value = ""
        runCatching { r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM).putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)) }
            .onFailure { listening.value = false; surface.message.value = "Couldn't start listening." }
    }

    // ------------------------------------------------------------ What it draws

    @Composable private fun Bubble() {
        val pulse by rememberInfiniteTransition(label = "bubble").animateFloat(1f, 1.12f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "pulse")
        val lively = surface.busy.value || listening.value
        Surface(Modifier.padding(6.dp).size(58.dp).scale(if (lively) pulse else 1f).clip(CircleShape)
            .pointerInput(Unit) { detectDragGestures(onDragEnd = { drop() }) { change, drag -> change.consume(); move(drag.x, drag.y) } }
            .pointerInput(Unit) { detectTapGestures(onTap = { mini.value = false; mode(false) }, onLongPress = { close() }) },
            shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, shadowElevation = 6.dp) {
            Box(contentAlignment = Alignment.Center) { Icon(icon(bubbleIcon.value), "Open", tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(28.dp)) }
        }
    }

    @Composable private fun Panel() {
        val request = surface.stack.lastOrNull() ?: return
        val scope = rememberCoroutineScope()
        val app = autom8
        key(request, surface.stack.size) {
            var tick by remember { mutableIntStateOf(0) }
            val loaded by produceState<Result<UserAddons.Page>?>(null, AddonNav.changes.intValue, tick) { value = withContext(Dispatchers.IO) { runCatching { UserAddons.page(app, request.addon, request.page, request.args) } } }
            val page = loaded?.getOrNull()
            LaunchedEffect(page?.refreshSeconds) { val every = page?.refreshSeconds ?: 0; if (every > 0) while (true) { delay(every * 1000L); tick++ } }
            LaunchedEffect(page?.bubble) { page?.bubble?.let { bubbleIcon.value = it } }
            val act: (UserAddons.Element, Any?, Map<String, Any?>) -> Unit = { e, action, extra -> scope.launch { AddonNav.act(app, e.addon, action, extra, surface) } }
            val input = page?.input
            fun send(text: String, spoken: Boolean) { scope.launch {
                AddonNav.act(app, request.addon, input?.get("action"), mapOf("text" to text, "spoken" to spoken), surface)
                // A spoken conversation carries on: it listens again once the answer is done.
                if (spoken && input?.get("continue") == true && !mini.value && view != null) listen { send(it, true) }
            } }
            // {listen = true}: starts listening as the panel opens, and each time it is asked for again.
            LaunchedEffect(input != null, again.intValue) { if (input?.get("voice") == true && input["listen"] == true && !surface.busy.value) listen { send(it, true) } }
            val keyboardDp = with(LocalDensity.current) { keyboard.intValue.toDp() }
            val tall = LocalConfiguration.current.screenHeightDp
            Surface(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp + keyboardDp).navigationBarsPadding(), shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, shadowElevation = 10.dp, tonalElevation = 2.dp) {
                Column(Modifier.heightIn(max = (tall * 0.62f).dp)) {
                    Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (surface.stack.size > 1) IconButton(onClick = { surface.back() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } else Spacer(Modifier.width(14.dp))
                        Text(page?.title?.ifBlank { null } ?: UserAddons.get(app.db, request.addon)?.name.orEmpty(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1)
                        IconButton(onClick = { mini.value = true; mode(true) }) { Icon(Icons.Outlined.Remove, "Shrink to a bubble") }
                        IconButton(onClick = { close() }) { Icon(Icons.Outlined.Close, "Close") }
                    }
                    if (surface.busy.value) LinearProgressIndicator(Modifier.fillMaxWidth())
                    when {
                        loaded == null -> Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        page == null -> Text(dev.autom8.runtime.friendlyError(loaded?.exceptionOrNull()?.message ?: "The add-on didn't answer."), Modifier.padding(20.dp), color = MaterialTheme.colorScheme.error)
                        else -> {
                            val list = rememberLazyListState()
                            val chat = page.elements.sumOf { e -> if (e.kind == "chat") (e.data["messages"] as? List<*>)?.size ?: 0 else 0 }
                            LaunchedEffect(chat, page.elements.size) { if (chat > 0 && page.elements.isNotEmpty()) list.scrollToItem(page.elements.lastIndex, Int.MAX_VALUE / 2) }
                            LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(), state = list, contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(page.elements.size) { i -> AddonElement(page.elements[i], act) }
                            }
                        }
                    }
                    surface.message.value?.let { m ->
                        Text(m, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).background(MaterialTheme.colorScheme.inverseSurface, RoundedCornerShape(12.dp)).padding(12.dp), color = MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.bodyMedium)
                        LaunchedEffect(m) { delay(5000); if (surface.message.value == m) surface.message.value = null }
                    }
                    if (input != null) {
                        var text by remember { mutableStateOf("") }
                        val field = remember { FocusRequester() }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                OutlinedTextField(text, { text = it.take(4000) }, placeholder = { Text(if (listening.value) heard.value.ifBlank { "Listening…" } else input["hint"]?.toString()?.take(60) ?: "Type here", maxLines = 2) },
                                    modifier = Modifier.fillMaxWidth().focusRequester(field), shape = RoundedCornerShape(24.dp), maxLines = 3, enabled = !surface.busy.value)
                                // The window only takes the keyboard when the box is tapped.
                                if (lp?.flags?.and(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0 || keyboard.intValue == 0) Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures {
                                    focus(true); view?.requestFocus(); runCatching { field.requestFocus() }
                                    view?.postDelayed({ getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(view?.findFocus() ?: view, 0) }, 200)
                                } })
                            }
                            if (input["voice"] == true) IconButton(onClick = { listen { send(it, true) } }, enabled = !surface.busy.value) {
                                Icon(if (listening.value) Icons.Outlined.GraphicEq else Icons.Outlined.Mic, if (listening.value) "Stop listening" else "Speak", tint = if (listening.value) MaterialTheme.colorScheme.primary else LocalContentColor.current) }
                            IconButton(onClick = { val t = text.trim(); if (t.isNotEmpty()) { text = ""; focus(false); send(t, false) } }, enabled = !surface.busy.value && text.isNotBlank()) { Icon(Icons.AutoMirrored.Outlined.Send, "Send") }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() { if (showing) close(); registry.currentState = Lifecycle.State.DESTROYED; viewModelStore.clear(); super.onDestroy() }

    companion object {
        const val ID = 4311
        private const val TAG = "Autom8Float"
        const val ACTION_CLOSE = "dev.autom8.addon.float.CLOSE"
        @Volatile var showing = false; private set
        @Volatile private var pending: AddonNav.Request? = null
        /** Bumped each time the panel is asked for, so a page that listens on opening listens again. */
        private val again = mutableIntStateOf(0)
        private val bubbleIcon = mutableStateOf("sparkle")

        /** Opens (or brings back) the floating panel on [request]. False when Autom8 isn't allowed to draw over other apps. */
        fun show(context: Context, request: AddonNav.Request): Boolean {
            if (dev.autom8.system.ScreenAdapter.current == null && !Settings.canDrawOverlays(context)) return false
            pending = request
            val i = Intent(context, AddonFloat::class.java)
            return runCatching { if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i); true }.getOrDefault(false)
        }
        fun close(context: Context) { if (showing) runCatching { context.startService(Intent(context, AddonFloat::class.java).setAction(ACTION_CLOSE)) } }
    }
}
