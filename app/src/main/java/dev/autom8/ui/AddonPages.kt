@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.autom8.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.ui.graphics.luminance
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.autom8
import dev.autom8.data.UserAddons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Add-on pages and what happens when an add-on's element is tapped. An add-on never draws: its functions return
 * descriptions ({kind = "button", label = …, action = {call = "send"}}) and everything here draws them in the app's
 * own style. A kind or field this version doesn't know is skipped, so newer add-ons still open on older apps.
 */
/** One place add-on pages show: the app's own screen, or the floating panel over other apps. */
class AddonSurface {
    val stack = mutableStateListOf<AddonNav.Request>()
    val busy = mutableStateOf(false)
    val message = mutableStateOf<String?>(null)
    fun back() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }
}

object AddonNav {
    data class Request(val addon: String, val page: String, val args: Map<String, Any?> = emptyMap())
    /** Pages open inside the app. */
    val app = AddonSurface()
    val stack get() = app.stack
    val busy get() = app.busy
    val message get() = app.message
    /** Bumped after an add-on function ran from a tap, so pages and places ask again. */
    val changes = mutableIntStateOf(0)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * Opens an add-on's page. A page marked "float" opens as a panel over whatever app is showing (see [AddonFloat]);
     * any other opens on top of Autom8, bringing it forward when this is called from a script.
     */
    fun open(context: Context, addon: String, page: String, args: Map<String, Any?> = emptyMap()) {
        val floats = runCatching { UserAddons.get(context.autom8.db, addon)?.pages?.firstOrNull { it.id == page }?.float == true }.getOrDefault(false)
        if (floats && AddonFloat.show(context, Request(addon, page, args))) return
        main.post { stack += Request(addon, page, args) }
        if (context !is dev.autom8.MainActivity) runCatching { context.startActivity(Intent(context, dev.autom8.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
    }
    fun back() = app.back()

    /**
     * Does what an element's `action` says: {open = "page", args = {…}} opens one of the add-on's pages,
     * {call = "function", args = {…}} runs one of its functions, {back = true} closes the page. A called function can
     * answer with the same three, plus {toast = "…"}; otherwise the page it was called from is simply filled again.
     * [on] is where it was tapped: pages opened from a floating panel stay in the panel.
     */
    suspend fun act(context: Context, addon: String, action: Any?, extra: Map<String, Any?> = emptyMap(), on: AddonSurface = app) {
        val a = action as? Map<*, *> ?: return
        val args = (a["args"] as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to it.value } + extra
        when {
            a["open"] != null -> on.stack += Request(addon, a["open"].toString(), args)
            a["back"] == true -> on.back()
            a["launch"] != null -> withContext(Dispatchers.Main) { if (!dev.autom8.system.Home.launch(context, a["launch"].toString())) on.message.value = "That app isn't installed" }
            a["call"] != null -> {
                val target = UserAddons.get(context.autom8.db, addon) ?: return
                on.busy.value = true
                val result = withContext(Dispatchers.IO) { runCatching { UserAddons.invoke(context, target, a["call"].toString(), args, 180_000) } }
                on.busy.value = false; changes.intValue++
                result.exceptionOrNull()?.let { on.message.value = dev.autom8.runtime.friendlyError(it.message ?: "That didn't work") }
                (result.getOrNull() as? Map<*, *>)?.let { r -> r["toast"]?.let { on.message.value = it.toString().take(200) }; if (r["open"] != null || r["back"] == true) act(context, addon, r, on = on) }
            }
        }
    }
}

private val ElementIcons: Map<String, ImageVector> = mapOf("payments" to Icons.Outlined.Payments, "chart" to Icons.Outlined.Insights, "bolt" to Icons.Outlined.Bolt, "star" to Icons.Outlined.StarOutline, "time" to Icons.Outlined.Schedule,
    "check" to Icons.Outlined.CheckCircleOutline, "warning" to Icons.Outlined.WarningAmber, "heart" to Icons.Outlined.FavoriteBorder, "message" to Icons.Outlined.ChatBubbleOutline, "sparkle" to Icons.Outlined.AutoAwesome,
    "mic" to Icons.Outlined.Mic, "download" to Icons.Outlined.Download, "history" to Icons.Outlined.History, "record" to Icons.Outlined.FiberManualRecord, "sensors" to Icons.Outlined.Sensors, "delete" to Icons.Outlined.DeleteOutline, "settings" to Icons.Outlined.Settings, "person" to Icons.Outlined.PersonOutline, "note" to Icons.Outlined.StickyNote2, "play" to Icons.Outlined.PlayArrow,
    "add" to Icons.Outlined.Add, "info" to Icons.Outlined.Info, "memory" to Icons.Outlined.Psychology, "open" to Icons.Outlined.OpenInNew,
    "watch" to Icons.Outlined.Watch, "vibration" to Icons.Outlined.Vibration, "camera" to Icons.Outlined.PhotoCamera, "home" to Icons.Outlined.Home, "notifications" to Icons.Outlined.NotificationsNone,
    "phone" to Icons.Outlined.Smartphone, "music" to Icons.Outlined.MusicNote, "place" to Icons.Outlined.Place, "calendar" to Icons.Outlined.CalendarMonth, "mail" to Icons.Outlined.MailOutline, "battery" to Icons.Outlined.BatteryStd,
    "light" to Icons.Outlined.Lightbulb, "sleep" to Icons.Outlined.Bedtime, "pulse" to Icons.Outlined.MonitorHeart, "calm" to Icons.Outlined.SelfImprovement, "assistant" to Icons.Outlined.SmartToy, "layers" to Icons.Outlined.Layers,
    "lock" to Icons.Outlined.Lock, "wifi" to Icons.Outlined.Wifi, "car" to Icons.Outlined.DirectionsCar, "code" to Icons.Outlined.Code, "search" to Icons.Outlined.Search, "package" to Icons.Outlined.Inventory2, "tag" to Icons.Outlined.Sell, "chat" to Icons.Outlined.Chat, "bluetooth" to Icons.Outlined.Bluetooth, "key" to Icons.Outlined.Key, "call" to Icons.Outlined.Call, "walk" to Icons.Outlined.DirectionsWalk, "weather" to Icons.Outlined.WbSunny, "gesture" to Icons.Outlined.Gesture, "draw" to Icons.Outlined.Draw,
    "earbuds" to Icons.Outlined.Earbuds, "earbudsBattery" to Icons.Outlined.EarbudsBattery, "headphones" to Icons.Outlined.Headphones, "headset" to Icons.Outlined.Headset, "speaker" to Icons.Outlined.Speaker,
    "target" to Icons.Outlined.GpsFixed, "focus" to Icons.Outlined.CenterFocusStrong, "radar" to Icons.Outlined.Radar, "timer" to Icons.Outlined.Timer, "alarm" to Icons.Outlined.Alarm,
    "map" to Icons.Outlined.Map, "explore" to Icons.Outlined.Explore, "delivery" to Icons.Outlined.LocalShipping, "savings" to Icons.Outlined.Savings, "fitness" to Icons.Outlined.FitnessCenter,
    "run" to Icons.Outlined.DirectionsRun, "water" to Icons.Outlined.WaterDrop, "food" to Icons.Outlined.Restaurant, "school" to Icons.Outlined.School, "work" to Icons.Outlined.Work, "pets" to Icons.Outlined.Pets,
    "tv" to Icons.Outlined.Tv, "cast" to Icons.Outlined.Cast, "keyboard" to Icons.Outlined.Keyboard, "palette" to Icons.Outlined.Palette, "brush" to Icons.Outlined.Brush, "language" to Icons.Outlined.Language,
    "translate" to Icons.Outlined.Translate, "cloud" to Icons.Outlined.Cloud, "dashboard" to Icons.Outlined.Dashboard, "widgets" to Icons.Outlined.Widgets, "pip" to Icons.Outlined.PictureInPicture,
    "usb" to Icons.Outlined.Usb, "nfc" to Icons.Outlined.Nfc, "router" to Icons.Outlined.Router, "visibility" to Icons.Outlined.Visibility, "flashlight" to Icons.Outlined.FlashlightOn,
    "game" to Icons.Outlined.SportsEsports, "notes" to Icons.Outlined.Notes, "feed" to Icons.Outlined.DynamicFeed, "insights" to Icons.Outlined.Insights)
/** The icon for a category when an add-on has none of its own. */
internal fun categoryIcon(c: String?): ImageVector = when (c) {
    "watch" -> Icons.Outlined.Watch; "health" -> Icons.Outlined.MonitorHeart; "screen" -> Icons.Outlined.Layers; "earbuds" -> Icons.Outlined.Earbuds; "assistant" -> Icons.Outlined.SmartToy
    "messages" -> Icons.Outlined.ChatBubbleOutline; "media" -> Icons.Outlined.MusicNote; "home" -> Icons.Outlined.Home; "places" -> Icons.Outlined.Place; else -> Icons.Outlined.Extension }
internal fun hasIcon(name: String?) = name != null && name in ElementIcons
internal fun icon(name: Any?): ImageVector = ElementIcons[name?.toString()] ?: Icons.Outlined.Extension
private fun UserAddons.Element.text(key: String, max: Int = 200) = data[key]?.toString()?.take(max).orEmpty()

/** What switched-on add-ons put in [place], fetched off the main thread and again when an add-on changes or [refresh] does. */
@Composable internal fun addonElements(app: Autom8App, place: String, args: Map<String, Any?>, refresh: Any? = null): List<UserAddons.Element> {
    val elements by produceState(emptyList<UserAddons.Element>(), place, args, refresh, addonChanges.intValue, AddonNav.changes.intValue) { value = withContext(Dispatchers.IO) { runCatching { UserAddons.render(app, place, args) }.getOrDefault(emptyList()) } }
    return elements
}

/** Draws add-on elements for a place: stat tiles three to a row, then everything else in order. */
@Composable internal fun AddonElements(app: Autom8App, elements: List<UserAddons.Element>, modifier: Modifier = Modifier) {
    if (elements.isEmpty()) return
    val scope = rememberCoroutineScope()
    val act: (UserAddons.Element, Any?, Map<String, Any?>) -> Unit = { e, action, extra -> scope.launch { AddonNav.act(app, e.addon, action, extra) } }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        elements.filter { it.kind == "stat" }.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { e -> StatTile(Modifier.weight(1f), e, act) }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        elements.filter { it.kind != "stat" }.forEach { e -> AddonElement(e, act) }
    }
}

@Composable internal fun StatTile(modifier: Modifier, e: UserAddons.Element, act: (UserAddons.Element, Any?, Map<String, Any?>) -> Unit) {
    val action = e.data["action"]
    Surface(modifier.then(if (action != null) Modifier.clickable { act(e, action, emptyMap()) } else Modifier), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(12.dp)) {
            IconBadge(icon(e.data["icon"]), Accent.Lua, 32)
            Text(e.text("value", 16), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp), maxLines = 1)
            Text(e.text("label", 24), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** One element, in the app's style. Kinds: text, stat, list, button, switch, chat, card, divider, space, html. Anything else draws nothing. */
@Composable internal fun AddonElement(e: UserAddons.Element, act: (UserAddons.Element, Any?, Map<String, Any?>) -> Unit) {
    when (e.kind) {
        "text" -> Text(e.text("text", 4000), style = when (e.text("style")) { "title" -> MaterialTheme.typography.titleLarge; "heading" -> MaterialTheme.typography.titleMedium; "small" -> MaterialTheme.typography.bodySmall; else -> MaterialTheme.typography.bodyLarge },
            color = if (e.text("style") == "small") MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            textAlign = if (e.text("align") == "center") androidx.compose.ui.text.style.TextAlign.Center else null, modifier = if (e.text("align") == "center") Modifier.fillMaxWidth() else Modifier)
        "stat" -> StatTile(Modifier.fillMaxWidth(), e, act)
        "list" -> {
            val rows = (e.data["rows"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }.take(100)
            Column {
                e.text("title", 40).takeIf { it.isNotBlank() }?.let { SectionHeader(it) }
                if (rows.isEmpty()) e.text("empty", 200).takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                else RowGroup { rows.forEachIndexed { i, r ->
                    if (i > 0) RowDivider()
                    ListRow(r["title"]?.toString()?.take(80).orEmpty(), r["detail"]?.toString()?.take(200)?.ifBlank { null }, icon(r["icon"]), Accent.Lua, onClick = r["action"]?.let { a -> { act(e, a, emptyMap()) } },
                        trailing = r["value"]?.toString()?.take(16)?.let { v -> { Text(v, fontWeight = FontWeight.SemiBold) } })
                } }
                e.text("note", 300).takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp)) }
            }
        }
        "button" -> {
            val content: @Composable RowScope.() -> Unit = { e.data["icon"]?.let { Icon(icon(it), null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }; Text(e.text("label", 40)) }
            val click = { act(e, e.data["action"], emptyMap()) }
            when (e.text("style")) {
                "plain" -> OutlinedButton(onClick = click, content = content)
                "danger" -> OutlinedButton(onClick = click, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error), content = content)
                else -> Button(onClick = click, content = content)
            }
        }
        "switch" -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(e.text("label", 80), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Switch(e.data["value"] == true, { act(e, e.data["action"], mapOf("value" to it)) })
        }
        "chat" -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            (e.data["messages"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }.takeLast(200).forEach { m ->
                val mine = m["from"] == "me"
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                    Surface(Modifier.widthIn(max = 320.dp), shape = RoundedCornerShape(3.dp), color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Text(m["text"]?.toString()?.take(8000).orEmpty(), Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
        // A card that asks or tells something, with up to three buttons: {title, text, detail, icon, tone = "ask" | "warning" | "done" | "info", buttons = {{label, style, icon, action}, …}}.
        "card" -> {
            val (bg, fg) = when (e.text("tone")) {
                "warning" -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
                "done" -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
                "info" -> MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurface
                else -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
            }
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = bg, contentColor = fg) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(icon(e.data["icon"] ?: "info"), null, Modifier.padding(top = 2.dp).size(22.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            e.text("title", 80).takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold) }
                            e.text("text", 1500).takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                            e.text("detail", 600).takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = fg.copy(alpha = 0.75f)) }
                        }
                    }
                    val buttons = (e.data["buttons"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }.take(3)
                    if (buttons.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                        buttons.forEach { b ->
                            val label = b["label"]?.toString()?.take(30).orEmpty()
                            val click = { act(e, b["action"], emptyMap()) }
                            val content: @Composable RowScope.() -> Unit = { b["icon"]?.let { Icon(icon(it), null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }; Text(label) }
                            when (b["style"]?.toString()) {
                                "plain" -> TextButton(onClick = click, colors = ButtonDefaults.textButtonColors(contentColor = fg), content = content)
                                "danger" -> Button(onClick = click, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError), content = content)
                                else -> Button(onClick = click, content = content)
                            }
                        }
                    }
                }
            }
        }
        "apps" -> AppsElement(e, act)
        "clock" -> ClockElement(e)
        "place" -> PlaceElement(e)
        "divider" -> HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        "space" -> Spacer(Modifier.height(8.dp))
        "html" -> androidx.compose.runtime.key(e.text("html", 200_000).hashCode() * 31 + e.text("script", 200_000).hashCode()) { HtmlView(e) }
    }
}

/**
 * An add-on's own drawing inside its page: html and script, as in overlay.show, height in dp (default 320). It gets what
 * is published on its channel (live.send, or sound.listen's feed) through autom8.on, and with handler what it sends
 * (autom8.send) calls that function of the add-on, the reply coming back through autom8.on.
 */
@Composable private fun HtmlView(e: UserAddons.Element) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val app = context.applicationContext as Autom8App
    val height = ((e.data["height"] as? Number)?.toInt() ?: 320).coerceIn(60, 1600)
    val channel = (e.data["channel"] as? String)?.takeIf { it.isNotBlank() }
    val handler = (e.data["handler"] as? String)?.takeIf { it.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")) }
    // grab = true: a finger that lands on it stays with it (for drawing), instead of the page scrolling.
    val grab = e.data["grab"] == true
    val dark = androidx.compose.material3.MaterialTheme.colorScheme.background.luminance() < 0.5f
    val config = remember(dark) { org.json.JSONObject().put("dark", dark).put("html", e.data["html"] as? String).put("script", e.data["script"] as? String).put("closeButton", false).put("handler", handler != null).toString() }
    val view = remember { arrayOfNulls<android.webkit.WebView>(1) }
    fun deliver(data: Any?) { val v = view[0] ?: return; val js = "window.autom8&&autom8._deliver(${org.json.JSONObject.quote(dev.autom8.data.Json.encode(data))})"; v.post { runCatching { v.evaluateJavascript(js, null) } } }
    androidx.compose.runtime.DisposableEffect(channel) {
        val sub = channel?.let { dev.autom8.system.Live.subscribe(it) { d -> deliver(d) } }
        onDispose { sub?.close(); view[0]?.let { runCatching { it.destroy() } }; view[0] = null }
    }
    androidx.compose.ui.viewinterop.AndroidView(modifier = Modifier.fillMaxWidth().height(height.dp), factory = { c ->
        val bridge = object {
            @android.webkit.JavascriptInterface fun send(kind: String, json: String) {
                if (handler == null || kind == "error" || kind == "ready" || kind == "tap") { if (kind == "error") android.util.Log.w("Autom8Page", json); return }
                val data = runCatching { dev.autom8.data.Json.decode(json) }.getOrNull()
                Thread { runCatching {
                    val a = UserAddons.get(app.db, e.addon) ?: return@Thread
                    UserAddons.invoke(app, a, handler, mapOf("type" to kind, "data" to data), 25_000)?.let { deliver(it) }
                }.onFailure { android.util.Log.w("Autom8Page", "$handler failed: ${it.message}") } }.start()
            }
            @android.webkit.JavascriptInterface fun config(): String = config
            @android.webkit.JavascriptInterface fun haptic(kind: String) { view[0]?.post { view[0]?.performHapticFeedback(if (kind == "heavy") android.view.HapticFeedbackConstants.LONG_PRESS else android.view.HapticFeedbackConstants.CLOCK_TICK) } }
            // What only an overlay window can do is quietly ignored in a page.
            @android.webkit.JavascriptInterface fun close() {}
            @android.webkit.JavascriptInterface fun resize(w: Double, h: Double, shift: Double) {}
            @android.webkit.JavascriptInterface fun region(x: Double, y: Double, w: Double, h: Double) {}
            @android.webkit.JavascriptInterface fun outside(on: Boolean) {}
            @android.webkit.JavascriptInterface fun focus(on: Boolean) {}
            @android.webkit.JavascriptInterface fun sensors(on: Boolean) {}
        }
        dev.autom8.system.Renderer.webView(c, null, null).apply {
            addJavascriptInterface(bridge, "Autom8Overlay"); view[0] = this
            if (grab) setOnTouchListener { v, ev -> if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) v.parent?.requestDisallowInterceptTouchEvent(true); false }
            loadUrl(dev.autom8.system.Renderer.ORIGIN + "/render/overlay.html")
        }
    })
}

/** The add-on page on top of the stack, full screen over the app. Shows nothing when no page is open. */
@Composable internal fun AddonPageHost(app: Autom8App, onMessage: (String) -> Unit) {
    // What an add-on has to say shows on its page when one is open (the app's own message bar is underneath it).
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { snapshotFlow { AddonNav.message.value }.collect { text -> if (text != null) { AddonNav.message.value = null; if (AddonNav.stack.isEmpty()) onMessage(text) else snack.showSnackbar(text) } } }
    val request = AddonNav.stack.lastOrNull() ?: return
    BackHandler { AddonNav.back() }
    val scope = rememberCoroutineScope()
    key(request, AddonNav.stack.size) {
        var tick by remember { mutableIntStateOf(0) }
        val loaded by produceState<Result<UserAddons.Page>?>(null, AddonNav.changes.intValue, tick) { value = withContext(Dispatchers.IO) { runCatching { UserAddons.page(app, request.addon, request.page, request.args) } } }
        val page = loaded?.getOrNull()
        (page?.refreshSeconds ?: 0).takeIf { it > 0 }?.let { every -> Polling(every * 1000L) { tick++ } }
        val act: (UserAddons.Element, Any?, Map<String, Any?>) -> Unit = { e, action, extra -> scope.launch { AddonNav.act(app, e.addon, action, extra) } }
        Scaffold(
            topBar = { Column {
                TopAppBar(title = { Text(page?.title?.ifBlank { null } ?: UserAddons.get(app.db, request.addon)?.name.orEmpty(), fontWeight = FontWeight.SemiBold) },
                    navigationIcon = { IconButton(onClick = { AddonNav.back() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } }, colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
                if (AddonNav.busy.value) LinearProgressIndicator(Modifier.fillMaxWidth())
            } },
            bottomBar = { page?.input?.let { input -> InputBar(input, enabled = !AddonNav.busy.value) { text -> scope.launch { AddonNav.act(app, request.addon, input["action"], mapOf("text" to text)) } } } },
            snackbarHost = { SnackbarHost(snack) },
            containerColor = MaterialTheme.colorScheme.background
        ) { padding ->
            when {
                loaded == null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                page == null -> EmptyState(Icons.Outlined.ErrorOutline, "This page couldn't open", dev.autom8.runtime.friendlyError(loaded?.exceptionOrNull()?.message ?: "The add-on didn't answer."), Modifier.padding(padding), action = "Try again", onAction = { tick++ })
                // A launcher's home page opened inside the app: what it is, and one tap to make it the home screen.
                page.elements.any { it.kind == "desktop" } -> LauncherIntro(app, Modifier.padding(padding), dev.autom8.system.Home.Launcher(request.addon, request.page, UserAddons.get(app.db, request.addon)?.name.orEmpty()))
                else -> {
                    val list = rememberLazyListState()
                    // A conversation stays at its newest message.
                    val chat = page.elements.sumOf { e -> if (e.kind == "chat") (e.data["messages"] as? List<*>)?.size ?: 0 else 0 }
                    // Stat tiles that follow each other sit side by side, three to a row.
                    val rows = remember(page.elements) { buildList<List<UserAddons.Element>> { page.elements.forEach { e -> val last = lastOrNull(); if (e.kind == "stat" && last != null && last.first().kind == "stat" && last.size < 3) set(lastIndex, last + e) else add(listOf(e)) } } }
                    LaunchedEffect(chat, rows.size) { if (chat > 0 && rows.isNotEmpty()) list.scrollToItem(rows.lastIndex, Int.MAX_VALUE / 2) }
                    LazyColumn(Modifier.fillMaxSize().padding(padding), state = list, contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(rows.size) { i ->
                            val row = rows[i]
                            if (row.first().kind == "stat") Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { row.forEach { e -> StatTile(Modifier.weight(1f), e, act) }; repeat(3 - row.size) { Spacer(Modifier.weight(1f)) } }
                            else AddonElement(row.first(), act)
                        }
                    }
                }
            }
        }
    }
}

/** The bar at the bottom of a page that asked for one ({input = {hint, action, voice, listen}}): type, or speak with the phone's own speech recogniser. */
@Composable private fun InputBar(input: Map<String, Any?>, enabled: Boolean, onSend: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    val voice = input["voice"] == true
    val listen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(onSend)
    }
    val speak = { runCatching { listen.launch(Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)) }; Unit }
    // {listen = true}: start listening as the page opens (the assistant gesture).
    LaunchedEffect(Unit) { if (voice && input["listen"] == true) speak() }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(text, { text = it.take(4000) }, placeholder = { Text(input["hint"]?.toString()?.take(60) ?: "Type here") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(3.dp), maxLines = 4, enabled = enabled)
            if (voice) IconButton(onClick = speak, enabled = enabled) { Icon(Icons.Outlined.Mic, "Speak") }
            IconButton(onClick = { val t = text.trim(); if (t.isNotEmpty()) { text = ""; onSend(t) } }, enabled = enabled && text.isNotBlank()) { Icon(Icons.AutoMirrored.Outlined.Send, "Send") }
        }
    }
}
