package dev.autom8.ui

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.autom8.Autom8App
import dev.autom8.data.Automation
import dev.autom8.data.UserAddons
import dev.autom8.runtime.Scheduler
import dev.autom8.system.Home
import dev.autom8.system.HomeLayout
import dev.autom8.system.HomeLayout.Item
import dev.autom8.system.HomeLayout.Layout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a home-screen gesture can do, by the name kept in the layout. "run:<id>" runs an automation. */
private val GestureChoices = listOf("drawer" to "Open all apps", "search" to "Search apps", "notifications" to "Notifications", "quickSettings" to "Quick settings",
    "lock" to "Lock the screen", "recents" to "Recent apps", "none" to "Nothing")
private val Gestures = listOf("swipe_up" to "Swipe up", "swipe_down" to "Swipe down", "double_tap" to "Double-tap")
private val GestureDefaults = mapOf("swipe_up" to "drawer", "swipe_down" to "notifications", "double_tap" to "lock")

/** Something being moved: where the finger is, and where on the thing it holds it. */
private class Drag(val item: Item, val fromDrawer: Boolean, val grab: Offset, val start: Offset, val sizePx: Pair<Float, Float>) { var at by mutableStateOf(start) }

/**
 * The `desktop` element: a whole home screen. Pages of a grid you swipe between, a dock, every app in a drawer (swipe up),
 * folders, Android widgets, app shortcuts and automations; touch and hold to move things, or on an empty spot to edit.
 * The layout is kept by Autom8 under [name]. [options] come from the launcher add-on; the person's own choices win.
 * [panel] is what else the launcher's page shows, placed on the grid as its cards.
 */
@Composable internal fun Desktop(app: Autom8App, name: String, addon: String, options: Map<String, Any?>, panel: List<UserAddons.Element>, panelName: String, note: String?,
                                 act: (UserAddons.Element, Any?, Map<String, Any?>) -> Unit, reset: Int) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val all = installedApps()
    fun num(k: String, d: Int, lo: Int, hi: Int) = ((options[k] as? Number)?.toInt() ?: d).coerceIn(lo, hi)
    val start = remember(options) { (options["start"] as? Map<*, *>).orEmpty() }
    var layout by remember(name) { mutableStateOf<Layout?>(null) }
    LaunchedEffect(name, HomeLayout.changed.intValue) {
        layout = withContext(Dispatchers.IO) {
            HomeLayout.load(app, name) ?: HomeLayout.fresh(app, num("columns", 4, 1, 8), num("rows", 5, 3, 12), start["panel"] != false,
                (start["apps"] as? List<*>).orEmpty().map { it.toString() }, ((start["panel_rows"] as? Number)?.toInt() ?: 2), options["dock"] != false, num("dock_columns", num("columns", 4, 1, 8), 1, 8)).also { HomeLayout.save(app, name, it) }
        }
    }
    DisposableEffect(name) { HomeLayout.showing = name; onDispose { if (HomeLayout.showing == name) HomeLayout.showing = null } }
    val l = layout ?: return
    fun update(f: (Layout) -> Layout) { val n = f(layout ?: return); layout = n; scope.launch(Dispatchers.IO) { HomeLayout.save(app, name, n) } }
    fun own(k: String) = l.own[k] ?: options[k]
    val columns = ((own("columns") as? Number)?.toInt() ?: 4).coerceIn(1, 8)
    val rows = ((own("rows") as? Number)?.toInt() ?: 5).coerceIn(3, 12)
    val iconSize = ((own("size") as? Number)?.toInt() ?: 52).coerceIn(32, 80)
    val labels = own("labels") != false
    // Without icons every app, folder and automation is its name, in large type.
    val icons = own("icons") != false
    val textSize = ((own("text_size") as? Number)?.toInt() ?: 24).coerceIn(14, 40)
    val centered = own("align") == "center"
    val dockOn = own("dock") != false
    val dockBackground = own("dock_background") != false
    val drawerColumns = ((own("drawer_columns") as? Number)?.toInt() ?: columns).coerceIn(1, 8)
    val dockColumns = ((own("dock_columns") as? Number)?.toInt() ?: columns).coerceIn(1, 8)
    val look = HomeLook(mono = own("icon_style") == "mono" || own("icon_style") == "line", plainFolders = own("folder_style") == "plain", line = own("icon_style") == "line")
    val panelCentered = own("panel_align") == "center"
    // A plain colour in place of the wallpaper: "#rrggbb".
    val backdrop = (own("background") as? String)?.let { runCatching { Color(android.graphics.Color.parseColor(it)) }.getOrNull() }
    val hidden = remember(l.own["hidden"]) { listOf(l.own["hidden"]).flatMap { v -> when (v) { is List<*> -> v.map { it.toString() }; is org.json.JSONArray -> (0 until v.length()).map { v.optString(it) }; else -> emptyList() } }.toSet() }
    val installed = remember(all) { all.associateBy { it.pkg + "/" + it.activity } }
    fun appOf(i: Item) = installed[i.app] ?: all.firstOrNull { it.pkg == i.pkg }
    // Apps that were removed leave their spot empty rather than showing a blank icon.
    val items = remember(l, all) { if (all.isEmpty()) l.items else l.items.filter { i -> when (i.kind) { "app" -> appOf(i) != null; "folder" -> i.apps.any { a -> installed[a] != null || all.any { a.startsWith(it.pkg + "/") } }; else -> true } } }
    val badges by produceState(emptyMap<String, Int>(), options["badges"]) { if (options["badges"] != false) while (true) { value = withContext(Dispatchers.IO) { Home.badges() }; delay(5_000) } }

    // When the launcher's own grid changes (its settings, not the home screen's), what no longer fits moves to a free spot.
    LaunchedEffect(columns, rows, dockColumns) { val g = "$columns/$rows/$dockColumns"; if (l.own["grid"] != g) update { reflow(it, columns, rows, dockColumns).let { r -> r.copy(own = r.own + ("grid" to g)) } } }
    val pager = rememberPagerState { l.pages }
    var drawer by remember { mutableStateOf(false) }
    var searchFirst by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf<Item?>(null) }
    var editing by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<String?>(null) }   // "widget" or "automation"
    var resizing by remember { mutableStateOf<String?>(null) }
    val dragState = remember { mutableStateOf<Drag?>(null) }
    fun say(text: String) { AddonNav.message.value = text }
    fun closeAll() { drawer = false; folder = null; menu = null; editing = false; picking = null; resizing = null }
    LaunchedEffect(reset) { if (reset > 0) { closeAll(); pager.animateScrollToPage(0) } }
    BackHandler { if (drawer || folder != null || menu != null || editing || picking != null || resizing != null) closeAll() else scope.launch { pager.animateScrollToPage(0) } }

    fun open(i: Item) {
        when (i.kind) {
            "app" -> appOf(i)?.let { Home.launch(context, it) } ?: say("That app isn't installed")
            "shortcut" -> if (!HomeLayout.startShortcut(context, i.pkg, i.ref)) say("That shortcut isn't available any more")
            "automation" -> scope.launch { val a = withContext(Dispatchers.IO) { app.db.automation(i.ref) }; if (a == null) say("That automation no longer exists") else { Scheduler.enqueue(context, a); say("Running ${a.name}") } }
            "folder" -> folder = i.id
        }
    }
    fun gesture(g: String) {
        val v = l.own["gesture.$g"] ?: (options["gestures"] as? Map<*, *>)?.get(g) ?: GestureDefaults[g]
        when {
            v is Map<*, *> -> act(UserAddons.Element(addon, "desktop", emptyMap()), v, emptyMap())
            v == "drawer" -> { searchFirst = false; drawer = true }
            v == "search" -> { searchFirst = true; drawer = true }
            v == "notifications" || v == "quickSettings" -> if (!HomeLayout.shade(context, v == "quickSettings")) say("Android didn't open it")
            v == "lock" || v == "recents" -> if (!HomeLayout.global(v.toString())) say("This needs screen control. Turn it on in Autom8's Permissions")
            v is String && v.startsWith("run:") -> scope.launch { val a = withContext(Dispatchers.IO) { app.db.automation(v.removePrefix("run:")) }; if (a == null) say("That automation no longer exists") else Scheduler.enqueue(context, a) }
        }
    }

    // Where the grid and the dock are on screen, for working out where something is dropped.
    var gridAt by remember { mutableStateOf(Offset.Zero) }
    var gridPx by remember { mutableStateOf(0f to 0f) }
    var dockAt by remember { mutableStateOf(Offset.Zero) }
    var dockPx by remember { mutableStateOf(0f to 0f) }
    val cellW = gridPx.first / columns; val cellH = gridPx.second / rows
    val zonePx = with(density) { 64.dp.toPx() }

    fun startDrag(i: Item, coords: LayoutCoordinates?, local: Offset, fromDrawer: Boolean = false) {
        val at = coords?.takeIf { it.isAttached }?.localToRoot(local) ?: return
        val size = if (i.page < 0 || fromDrawer) (cellW to cellH) else (cellW * i.w to cellH * i.h)
        dragState.value = Drag(i, fromDrawer, if (fromDrawer) Offset(cellW / 2, cellH / 2) else local, at, size)
        if (fromDrawer) drawer = false
        folder = null
    }
    fun place(i: Item, page: Int): Item? {
        val spot = HomeLayout.free(l, page, i.w, i.h, columns, rows, i.id) ?: return null
        return i.copy(page = page, x = spot.first, y = spot.second)
    }
    fun dropIn(d: Drag) {
        dragState.value = null
        val p = d.at
        val moved = (p - d.start).getDistance() > with(density) { 14.dp.toPx() }
        val inLayout = l.items.any { it.id == d.item.id }
        if (!moved) { menu = d.item; return }
        // Along the top while dragging: Remove on the left, App info on the right.
        if (p.y < gridAt.y + zonePx) {
            if (p.x < gridAt.x + gridPx.first / 2) { if (inLayout) { if (d.item.kind == "widget") HomeLayout.dropWidget(context, d.item.widget); update { it.copy(items = it.items.filter { x -> x.id != d.item.id }) } } }
            else if (d.item.pkg.isNotBlank()) Home.info(context, d.item.pkg)
            return
        }
        val dropped = d.item
        val inDock = dockOn && p.y >= dockAt.y && p.y <= dockAt.y + dockPx.second
        val page = pager.currentPage
        val target: Pair<Int, Int>; val targetPage: Int
        if (inDock) {
            if (dropped.w > 1 || dropped.h > 1 || dropped.kind in setOf("widget", "panel")) { say("Only apps, folders and shortcuts fit in the dock"); return }
            targetPage = -1; target = ((p.x - dockAt.x) / (dockPx.first / dockColumns)).toInt().coerceIn(0, dockColumns - 1) to 0
        } else {
            targetPage = page
            target = if (dropped.w == 1 && dropped.h == 1) ((p.x - gridAt.x) / cellW).toInt().coerceIn(0, columns - 1) to ((p.y - gridAt.y) / cellH).toInt().coerceIn(0, rows - 1)
            else (((p.x - d.grab.x - gridAt.x) / cellW + 0.5f).toInt().coerceIn(0, columns - dropped.w) to ((p.y - d.grab.y - gridAt.y) / cellH + 0.5f).toInt().coerceIn(0, rows - dropped.h))
        }
        val there = l.items.firstOrNull { it.id != dropped.id && it.covers(targetPage, target.first, target.second) }
        // An app dropped on an app makes a folder; on a folder, goes in it.
        if (there != null && dropped.kind == "app" && dropped.w == 1) {
            if (there.kind == "app") { update { it.copy(items = it.items.filter { x -> x.id != dropped.id && x.id != there.id } + there.copy(id = java.util.UUID.randomUUID().toString(), kind = "folder", label = "Folder", apps = listOf(there.app, dropped.app), pkg = "", activity = "")) }; return }
            if (there.kind == "folder") { update { it.copy(items = it.items.filter { x -> x.id != dropped.id }.map { x -> if (x.id == there.id) x.copy(apps = (x.apps + dropped.app).distinct()) else x }) }; return }
        }
        val moved2 = dropped.copy(page = targetPage, x = target.first, y = target.second)
        if (HomeLayout.fits(l, targetPage, target.first, target.second, dropped.w, dropped.h, if (targetPage < 0) dockColumns else columns, rows, dropped.id)) {
            update { it.copy(items = it.items.filter { x -> x.id != dropped.id } + moved2) }
        } else if (!inLayout) {
            val spot = place(dropped, page) ?: run { say("No room on this page"); return }
            update { it.copy(items = it.items + spot) }
        }
    }
    fun drop(d: Drag) {
        dropIn(d)
        // Pages left empty by the move go, except the first.
        update { lay -> val used = (listOf(0) + lay.items.filter { it.page >= 0 }.map { it.page }).distinct().sorted()
            if (used.size == lay.pages) lay else lay.copy(pages = used.size, items = lay.items.map { if (it.page >= 0) it.copy(page = used.indexOf(it.page)) else it }) }
    }
    // While something is held near the left or right edge, the pages turn; past the last page, a new one is made.
    val dragging = dragState.value
    LaunchedEffect(dragging) {
        val d = dragging ?: return@LaunchedEffect
        val edge = with(density) { 28.dp.toPx() }
        var held = 0
        while (dragState.value === d) {
            delay(100)
            val x = d.at.x
            val side = when { x < gridAt.x + edge -> -1; x > gridAt.x + gridPx.first - edge -> 1; else -> 0 }
            held = if (side == 0) 0 else held + 100
            if (held >= 600) {
                held = 0
                val next = pager.currentPage + side
                val cur = layout ?: break
                if (next >= cur.pages && next < 12 && cur.items.any { it.page == cur.pages - 1 && it.id != d.item.id }) { update { it.copy(pages = it.pages + 1) }; delay(50) }
                if (next in 0 until (layout?.pages ?: 1)) pager.animateScrollToPage(next)
            }
        }
    }

    val dropRef = rememberUpdatedState<(Drag) -> Unit> { drop(it) }
    val gestureRef = rememberUpdatedState<(String) -> Unit> { gesture(it) }
    val startRef = rememberUpdatedState<(Item, LayoutCoordinates?, Offset, Boolean) -> Unit> { a, b, c, d -> startDrag(a, b, c, d) }
    val openRef = rememberUpdatedState<(Item) -> Unit> { open(it) }

    val bindAsk = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r -> HomeLayout.onBound?.invoke(r.resultCode == Activity.RESULT_OK) }
    fun addWidget(info: AppWidgetProviderInfo) {
        val host = HomeLayout.host(context)
        val id = host.allocateAppWidgetId()
        val w = (if (Build.VERSION.SDK_INT >= 31 && info.targetCellWidth > 0) info.targetCellWidth else (info.minWidth / cellW.coerceAtLeast(1f)).toInt() + 1).coerceIn(1, columns)
        val h = (if (Build.VERSION.SDK_INT >= 31 && info.targetCellHeight > 0) info.targetCellHeight else (info.minHeight / cellH.coerceAtLeast(1f)).toInt() + 1).coerceIn(1, rows)
        val page = pager.currentPage
        fun finish(ok: Boolean) {
            if (!ok) { HomeLayout.dropWidget(context, id); return }
            val item = Item(kind = "widget", page = page, x = 0, y = 0, w = w, h = h, widget = id, pkg = info.provider.packageName, label = info.loadLabel(context.packageManager))
            val spot = (listOf(page) + (0 until l.pages)).firstNotNullOfOrNull { p -> place(item, p) }
            if (spot == null) { if (l.pages < 12) update { it.copy(pages = it.pages + 1, items = it.items + item.copy(page = it.pages)) } else { HomeLayout.dropWidget(context, id); say("No room for it") } }
            else update { it.copy(items = it.items + spot) }
        }
        fun configure() {
            if (info.configure == null) { finish(true); return }
            HomeLayout.onConfigured = { ok -> HomeLayout.onConfigured = null; finish(ok) }
            runCatching { host.startAppWidgetConfigureActivityForResult(context as Activity, id, 0, HomeLayout.HOST, null) }.onFailure { HomeLayout.onConfigured = null; finish(true) }
        }
        if (HomeLayout.widgets(context).bindAppWidgetIdIfAllowed(id, info.profile, info.provider, null)) configure()
        else {
            HomeLayout.onBound = { ok -> HomeLayout.onBound = null; if (ok) configure() else HomeLayout.dropWidget(context, id) }
            bindAsk.launch(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile))
        }
    }

    @Composable fun ItemView(i: Item, modifier: Modifier, inDock: Boolean) {
        var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
        val m = modifier.onGloballyPositioned { coords = it }
        val held = dragState.value?.item?.id == i.id
        val cur = rememberUpdatedState(i)
        when (i.kind) {
            "widget" -> WidgetView(i, m.alpha(if (held) 0.3f else 1f), onHold = { at -> startRef.value(cur.value, coords, at, false) })
            "panel" -> Box(m.alpha(if (held) 0.3f else 1f).pointerInput(i.id) { detectTapGestures(onLongPress = { at -> startRef.value(cur.value, coords, at, false) }) }) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp, if (panelCentered) Alignment.CenterVertically else Alignment.Top)) {
                    panel.forEach { e -> AddonElement(e, act) }
                    note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(alpha = 0.8f)) }
                }
            }
            else -> if (!icons) Box(m.alpha(if (held) 0f else 1f).clip(RoundedCornerShape(3.dp)).pointerInput(i.id, i.kind) { detectTapGestures(onTap = { openRef.value(cur.value) }, onLongPress = { at -> startRef.value(cur.value, coords, at, false) }) }.padding(horizontal = 12.dp),
                contentAlignment = if (centered || inDock) Alignment.Center else Alignment.CenterStart) {
                val count = if (i.kind == "folder") i.apps.sumOf { a -> badges[a.substringBefore('/')] ?: 0 } else badges[i.pkg] ?: 0
                NameText(itemLabel(i), if (inDock) (textSize * 0.7f).toInt() else textSize, count > 0 && i.kind != "automation")
            } else Column(m.alpha(if (held) 0f else 1f).clip(RoundedCornerShape(3.dp)).pointerInput(i.id, i.kind) { detectTapGestures(onTap = { openRef.value(cur.value) }, onLongPress = { at -> startRef.value(cur.value, coords, at, false) }) },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Box {
                    ItemIcon(i, iconSize)
                    val count = if (i.kind == "folder") i.apps.sumOf { a -> badges[a.substringBefore('/')] ?: 0 } else badges[i.pkg] ?: 0
                    if (count > 0 && i.kind != "automation") Box(Modifier.align(Alignment.TopEnd).size(10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                }
                if (labels && !inDock) Text(itemLabel(i), style = MaterialTheme.typography.bodySmall.copy(shadow = LocalTextStyle.current.shadow), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp))
            }
        }
    }

    CompositionLocalProvider(LocalHomeLook provides look) {
    Box(Modifier.fillMaxSize().then(if (backdrop != null) Modifier.background(backdrop) else Modifier).pointerInput(Unit) {
        // While something is held, every move goes to it (even as pages turn under it), and letting go drops it.
        awaitPointerEventScope { while (true) {
            val ev = awaitPointerEvent(PointerEventPass.Initial)
            val d = dragState.value ?: continue
            val c = ev.changes.firstOrNull() ?: continue
            c.consume()
            if (c.pressed) d.at = c.position else dropRef.value(d)
        } }
    }) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars).padding(top = 8.dp, bottom = 8.dp)
            .pointerInput(Unit) { var dy = 0f; detectVerticalDragGestures(onDragStart = { dy = 0f }, onDragEnd = { if (dy < -120) gestureRef.value("swipe_up") else if (dy > 120) gestureRef.value("swipe_down") }) { _, d -> dy += d } }) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { gridAt = it.positionInRoot(); gridPx = it.size.width.toFloat() to it.size.height.toFloat() }) {
                val cw = maxWidth / columns; val ch = maxHeight / rows
                HorizontalPager(pager, Modifier.fillMaxSize(), key = { it }, beyondViewportPageCount = 1) { p ->
                    Box(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onDoubleTap = { gestureRef.value("double_tap") }, onLongPress = { editing = true }) })
                        items.filter { it.page == p }.forEach { i ->
                            key(i.id) { ItemView(i, Modifier.offset(cw * i.x, ch * i.y).size(cw * i.w, ch * i.h), false) }
                        }
                    }
                }
                // Where to let go of something to take it off, or to see the app's details.
                if (dragging != null) Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val over = dragging.at.y < gridAt.y + zonePx
                    val left = dragging.at.x < gridAt.x + gridPx.first / 2
                    listOf(Triple(Icons.Outlined.Close, if (dragging.fromDrawer) "Cancel" else "Remove", over && left), Triple(Icons.Outlined.Info, "App info", over && !left)).forEach { (ic, t, on) ->
                        Surface(Modifier.weight(1f).fillMaxHeight().padding(vertical = 8.dp), shape = RoundedCornerShape(3.dp), color = if (on) MaterialTheme.colorScheme.errorContainer else Color.Black.copy(alpha = 0.45f),
                            contentColor = if (on) MaterialTheme.colorScheme.onErrorContainer else Color.White) {
                            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) { Icon(ic, null, Modifier.size(18.dp)); Text(t, Modifier.padding(start = 6.dp)) }
                        }
                    }
                }
            }
            if (l.pages > 1) Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.Center) {
                repeat(l.pages) { p -> Box(Modifier.padding(horizontal = 3.dp).size(if (p == pager.currentPage) 8.dp else 6.dp).clip(CircleShape).background(Color.White.copy(alpha = if (p == pager.currentPage) 0.95f else 0.45f))) }
            }
            if (dockOn) BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(if (icons) iconSize.dp + 24.dp else (textSize + 32).dp).clip(RoundedCornerShape(3.dp))
                .then(if (dockBackground) Modifier.background(Color.White.copy(alpha = 0.14f)) else Modifier)
                .onGloballyPositioned { dockAt = it.positionInRoot(); dockPx = it.size.width.toFloat() to it.size.height.toFloat() }) {
                val sw = maxWidth / dockColumns
                items.filter { it.page == -1 && it.x < dockColumns }.forEach { i -> key(i.id) { ItemView(i, Modifier.offset(sw * i.x, 0.dp).size(sw, maxHeight), true) } }
            }
        }

        // Every app, by name. Touch and hold one to place it on the home screen.
        AnimatedVisibility(drawer, enter = slideInVertically { it / 3 } + fadeIn(), exit = slideOutVertically { it / 3 } + fadeOut()) {
            Drawer(all, hidden, options["drawer_list"] != false, drawerColumns, iconSize, (own("drawer_labels") ?: labels) != false, if (icons) null else textSize to centered, backdrop, badges, searchFirst, onClose = { drawer = false },
                onOpen = { a -> drawer = false; Home.launch(context, a) },
                onHold = { a, coords, at -> startRef.value(Item(kind = "app", page = pager.currentPage, x = 0, y = 0, pkg = a.pkg, activity = a.activity), coords, at, true) })
        }
        folder?.let { id -> items.firstOrNull { it.id == id }?.let { f ->
            FolderView(f, all, iconSize, (own("drawer_labels") ?: labels) != false, if (icons) null else textSize, onClose = { folder = null }, onOpen = { a -> folder = null; Home.launch(context, a) },
                onHold = { a, coords, at ->
                    val rest = f.apps - (a.pkg + "/" + a.activity)
                    update { it.copy(items = it.items.mapNotNull { x -> if (x.id != f.id) x else if (rest.size > 1) x.copy(apps = rest) else rest.firstOrNull()?.let { r -> x.copy(kind = "app", pkg = r.substringBefore('/'), activity = r.substringAfter('/'), apps = emptyList(), label = "") } }) }
                    startRef.value(Item(kind = "app", page = pager.currentPage, x = 0, y = 0, pkg = a.pkg, activity = a.activity), coords, at, true)
                })
        } }
        dragging?.let { d ->
            val (w, h) = d.sizePx
            Box(Modifier.offset { IntOffset((d.at.x - d.grab.x).toInt(), (d.at.y - d.grab.y).toInt()) }.size(with(density) { w.toDp() }, with(density) { h.toDp() }), contentAlignment = Alignment.Center) {
                if (d.item.kind == "widget" || d.item.kind == "panel") Surface(Modifier.fillMaxSize(), shape = RoundedCornerShape(3.dp), color = Color.White.copy(alpha = 0.25f)) {}
                else if (!icons) NameText(itemLabel(d.item), textSize, false)
                else ItemIcon(d.item, iconSize)
            }
        }
    }

    }
    menu?.let { i -> ItemMenu(app, i, "$panelName cards", inLayout = l.items.any { it.id == i.id }, isHidden = i.app in hidden, onDismiss = { menu = null },
        onAdd = { place(i.copy(page = pager.currentPage), pager.currentPage)?.let { s -> update { it.copy(items = it.items + s) } } ?: say("No room on this page") },
        onRemove = { if (i.kind == "widget") HomeLayout.dropWidget(context, i.widget); update { it.copy(items = it.items.filter { x -> x.id != i.id }) } },
        onRename = { t -> update { it.copy(items = it.items.map { x -> if (x.id == i.id) x.copy(label = t.take(30)) else x }) } },
        onResize = { resizing = i.id },
        onHide = { hide -> update { it.copy(own = it.own + ("hidden" to (if (hide) hidden + i.app else hidden - i.app).toList())) } },
        onPinShortcut = { s -> HomeLayout.pin(context, s.`package`, listOf(s.id))
            place(Item(kind = "shortcut", page = pager.currentPage, x = 0, y = 0, pkg = s.`package`, ref = s.id, label = s.shortLabel?.toString().orEmpty()), pager.currentPage)?.let { n -> update { it.copy(items = it.items + n) } } ?: say("No room on this page") },
        onUninstall = { runCatching { context.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${i.pkg}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) }

    resizing?.let { id -> l.items.firstOrNull { it.id == id }?.let { i ->
        AlertDialog(onDismissRequest = { resizing = null }, confirmButton = { TextButton(onClick = { resizing = null }) { Text("Done") } }, title = { Text("Size of ${itemLabel(i)}") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                fun set(w: Int, h: Int) { if (HomeLayout.fits(l, i.page, i.x.coerceAtMost(columns - w), i.y.coerceAtMost(rows - h), w, h, columns, rows, i.id)) update { it.copy(items = it.items.map { x -> if (x.id == id) x.copy(w = w, h = h, x = x.x.coerceAtMost(columns - w), y = x.y.coerceAtMost(rows - h)) else x }) } else say("Something else is in the way") }
                Stepper("Width", i.w, 1, columns) { set(it, i.h) }
                Stepper("Height", i.h, 1, rows) { set(i.w, it) }
            }
        })
    } }

    if (editing) EditSheet(app, l, columns, rows, iconSize, labels, icons, textSize, centered, look.mono, backdrop != null, dockColumns, dockOn, dockBackground, drawerColumns, hasPanel = panel.isNotEmpty() || note != null, panelPlaced = l.items.any { it.kind == "panel" }, panelName = panelName,
        pageEmpty = l.items.none { it.page == pager.currentPage }, gestureOf = { g -> l.own["gesture.$g"] ?: (options["gestures"] as? Map<*, *>)?.get(g) ?: GestureDefaults[g] },
        onDismiss = { editing = false }, onSet = { k, v -> update { it.copy(own = it.own + (k to v)) }; if (k == "columns" || k == "rows" || k == "dock_columns") update { reflow(it, (it.own["columns"] as? Number)?.toInt() ?: columns, (it.own["rows"] as? Number)?.toInt() ?: rows, ((it.own["dock_columns"] ?: options["dock_columns"]) as? Number)?.toInt() ?: (it.own["columns"] as? Number)?.toInt() ?: columns) } },
        onPick = { editing = false; picking = it },
        onAddPage = { editing = false; update { it.copy(pages = (it.pages + 1).coerceAtMost(12)) }; scope.launch { delay(50); pager.animateScrollToPage(l.pages) } },
        onRemovePage = { val p = pager.currentPage; editing = false; update { lay -> lay.copy(pages = (lay.pages - 1).coerceAtLeast(1), items = lay.items.map { if (it.page > p) it.copy(page = it.page - 1) else it }) } },
        onPanel = { editing = false; place(Item(kind = "panel", page = pager.currentPage, x = 0, y = 0, w = columns, h = 2), pager.currentPage)?.let { n -> update { it.copy(items = it.items + n) } } ?: say("No room on this page") })

    when (picking) {
        "widget" -> WidgetPicker(onDismiss = { picking = null }) { info -> picking = null; addWidget(info) }
        "automation" -> AutomationPicker(app, onDismiss = { picking = null }) { a -> picking = null
            place(Item(kind = "automation", page = pager.currentPage, x = 0, y = 0, ref = a.id, label = a.name), pager.currentPage)?.let { n -> update { it.copy(items = it.items + n) } } ?: say("No room on this page") }
    }
}

/** After the grid changes size: whatever no longer fits moves to the first free spot, on a new page if it must. */
private fun reflow(l: Layout, columns: Int, rows: Int, dockColumns: Int = columns): Layout {
    var out = l.copy(items = l.items.filter { i -> if (i.page < 0) i.x < dockColumns else i.x + i.w <= columns && i.y + i.h <= rows })
    l.items.filter { it !in out.items }.forEach { i0 ->
        val i = if (i0.page < 0) i0.copy(page = 0) else i0.copy(w = i0.w.coerceAtMost(columns), h = i0.h.coerceAtMost(rows))
        val spot = (0 until out.pages).firstNotNullOfOrNull { p -> HomeLayout.free(out, p, i.w, i.h, columns, rows)?.let { p to it } }
        out = if (spot != null) out.copy(items = out.items + i.copy(page = spot.first, x = spot.second.first, y = spot.second.second))
        else out.copy(pages = out.pages + 1, items = out.items + i.copy(page = out.pages, x = 0, y = 0))
    }
    return out
}

/** An app's name in place of its icon, with a dot after it when it has notifications. */
@Composable private fun NameText(text: String, size: Int, dot: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = LocalTextStyle.current, fontSize = size.sp, fontWeight = FontWeight.Light, lineHeight = (size * 1.2f).sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (dot) Box(Modifier.padding(start = 8.dp).size(6.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
    }
}

@Composable private fun itemLabel(i: Item): String {
    val all = installedApps()
    return when (i.kind) {
        "app" -> all.firstOrNull { it.pkg == i.pkg && it.activity == i.activity }?.label ?: all.firstOrNull { it.pkg == i.pkg }?.label ?: i.label
        "folder" -> i.label.ifBlank { "Folder" }
        else -> i.label
    }
}

@Composable private fun ItemIcon(i: Item, size: Int) {
    val context = LocalContext.current
    val all = installedApps()
    when (i.kind) {
        "app" -> (all.firstOrNull { it.pkg == i.pkg && it.activity == i.activity } ?: all.firstOrNull { it.pkg == i.pkg })?.let { AppIcon(it, size) } ?: Spacer(Modifier.size(size.dp))
        "shortcut" -> {
            val bitmap by produceState<ImageBitmap?>(HomeLayout.cachedShortcutIcon(i.pkg, i.ref), i.pkg, i.ref) { value = HomeLayout.cachedShortcutIcon(i.pkg, i.ref) ?: withContext(Dispatchers.IO) { HomeLayout.shortcutIcon(context, i.pkg, i.ref) } }
            Box(Modifier.size(size.dp), contentAlignment = Alignment.Center) { bitmap?.let { Image(it, i.label, Modifier.fillMaxSize()) } ?: Icon(Icons.Outlined.Link, null) }
        }
        "automation" -> if (LocalHomeLook.current.mono) Box(Modifier.size(size.dp).border(1.5.dp, Color.White, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Bolt, i.label, Modifier.size((size * 0.5f).dp), tint = Color.White)
        } else Box(Modifier.size(size.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Bolt, i.label, Modifier.size((size * 0.5f).dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        // Plain: up to nine small icons in a square, with nothing behind them.
        "folder" -> if (LocalHomeLook.current.plainFolders) Box(Modifier.size((size * 1.15f).dp), contentAlignment = Alignment.Center) {
            val apps = i.apps.take(9).mapNotNull { a -> all.firstOrNull { it.pkg + "/" + it.activity == a } ?: all.firstOrNull { a.startsWith(it.pkg + "/") } }
            Column(verticalArrangement = Arrangement.spacedBy((size / 14).dp)) { apps.chunked(3).forEach { r -> Row(horizontalArrangement = Arrangement.spacedBy((size / 14).dp)) { r.forEach { AppIcon(it, (size * 0.32f).toInt()) } } } }
        } else Box(Modifier.size(size.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.22f)).padding((size / 10).dp)) {
            val apps = i.apps.take(4).mapNotNull { a -> all.firstOrNull { it.pkg + "/" + it.activity == a } ?: all.firstOrNull { a.startsWith(it.pkg + "/") } }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { apps.chunked(2).forEach { r -> Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) { r.forEach { AppIcon(it, (size * 0.36f).toInt()) } } } }
        }
        else -> Spacer(Modifier.size(size.dp))
    }
}

/** An Android widget, drawn by the app that made it. Touch and hold to move it. */
@Composable private fun WidgetView(i: Item, modifier: Modifier, onHold: (Offset) -> Unit) {
    val context = LocalContext.current
    val info = remember(i.widget) { runCatching { HomeLayout.widgets(context).getAppWidgetInfo(i.widget) }.getOrNull() }
    val density = LocalDensity.current
    Box(modifier.pointerInput(i.id) {
        // Watched before the widget sees the touch, so holding still on it picks it up instead.
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val ended = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) { val c = awaitPointerEvent(PointerEventPass.Initial).changes.first(); if (!c.pressed || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) break }
                true
            }
            if (ended == null) onHold(down.position)
        }
    }) {
        if (info == null) Surface(Modifier.fillMaxSize().padding(4.dp), shape = RoundedCornerShape(3.dp), color = Color.Black.copy(alpha = 0.4f), contentColor = Color.White) {
            Box(contentAlignment = Alignment.Center) { Text("${i.label.ifBlank { "This widget" }} isn't available. Touch and hold to remove it", style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, modifier = Modifier.padding(8.dp)) }
        } else BoxWithConstraints(Modifier.fillMaxSize()) {
            val w = maxWidth; val h = maxHeight
            AndroidView(factory = { ctx -> HomeLayout.host(ctx).createView(ctx, i.widget, info).apply { setPadding(0, 0, 0, 0) } }, Modifier.fillMaxSize(), update = { v ->
                if (Build.VERSION.SDK_INT >= 31) v.updateAppWidgetSize(android.os.Bundle(), listOf(android.util.SizeF(w.value, h.value)))
                else @Suppress("DEPRECATION") v.updateAppWidgetSize(null, w.value.toInt(), h.value.toInt(), w.value.toInt(), h.value.toInt())
            })
        }
    }
}

@Composable private fun Drawer(all: List<Home.App>, hidden: Set<String>, list: Boolean, columns: Int, iconSize: Int, labels: Boolean, names: Pair<Int, Boolean>?, backdrop: Color?, badges: Map<String, Int>, searchFirst: Boolean,
                               onClose: () -> Unit, onOpen: (Home.App) -> Unit, onHold: (Home.App, LayoutCoordinates?, Offset) -> Unit) {
    var query by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val ask = remember { FocusRequester() }
    LaunchedEffect(searchFirst) { if (searchFirst) runCatching { ask.requestFocus() } }
    val shown = remember(all, query, hidden, list) {
        if (query.isBlank()) if (list) all.filter { (it.pkg + "/" + it.activity) !in hidden } else emptyList()
        else all.filter { it.label.contains(query.trim(), true) }.sortedBy { !it.label.startsWith(query.trim(), true) }
    }
    val grid = rememberLazyGridState()
    // Pulling down past the top of the list closes it.
    val pull = remember { object : NestedScrollConnection { var pulled = 0f
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset { if (available.y > 0) { pulled += available.y; if (pulled > 220) { pulled = 0f; onClose() } } else pulled = 0f; return Offset.Zero }
    } }
    Box(Modifier.fillMaxSize().background(backdrop ?: Color.Black.copy(alpha = if (names != null) 0.97f else 0.9f))) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars).imePadding().padding(horizontal = 12.dp)) {
            Box(Modifier.fillMaxWidth().height(28.dp).pointerInput(Unit) { var dy = 0f; detectVerticalDragGestures(onDragStart = { dy = 0f }, onDragEnd = { if (dy > 80) onClose() }) { _, d -> dy += d } }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(36.dp, 4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.5f)))
            }
            OutlinedTextField(query, { query = it.take(60) }, Modifier.fillMaxWidth().focusRequester(ask).padding(bottom = 8.dp), placeholder = { Text("Search apps") }, singleLine = true,
                leadingIcon = { Icon(Icons.Outlined.Search, null) }, trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = ""; focus.clearFocus() }) { Icon(Icons.Outlined.Close, "Clear") } },
                shape = RoundedCornerShape(3.dp), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { shown.firstOrNull()?.let(onOpen); focus.clearFocus() }))
            if (query.isNotBlank() && shown.isEmpty()) Text("No app called that", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(4.dp))
            LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxSize().nestedScroll(pull), state = grid) {
                items(shown, key = { it.pkg + "/" + it.activity }) { a ->
                    var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
                    if (names != null) Box(Modifier.fillMaxWidth().onGloballyPositioned { coords = it }.clip(RoundedCornerShape(3.dp)).pointerInput(a) { detectTapGestures(onTap = { onOpen(a) }, onLongPress = { at -> focus.clearFocus(); onHold(a, coords, at) }) }.padding(horizontal = 12.dp, vertical = 10.dp),
                        contentAlignment = if (names.second) Alignment.Center else Alignment.CenterStart) { NameText(a.label, (names.first * 0.8f).toInt(), (badges[a.pkg] ?: 0) > 0) }
                    else Column(Modifier.onGloballyPositioned { coords = it }.clip(RoundedCornerShape(3.dp)).pointerInput(a) { detectTapGestures(onTap = { onOpen(a) }, onLongPress = { at -> focus.clearFocus(); onHold(a, coords, at) }) }.padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Box { AppIcon(a, iconSize); if ((badges[a.pkg] ?: 0) > 0) Box(Modifier.align(Alignment.TopEnd).size(10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary)) }
                        if (labels) Text(a.label, style = MaterialTheme.typography.bodySmall.copy(shadow = LocalTextStyle.current.shadow), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp))
                    }
                }
            }
        }
    }
}

@Composable private fun FolderView(f: Item, all: List<Home.App>, iconSize: Int, labels: Boolean, names: Int?, onClose: () -> Unit, onOpen: (Home.App) -> Unit, onHold: (Home.App, LayoutCoordinates?, Offset) -> Unit) {
    val apps = f.apps.mapNotNull { a -> all.firstOrNull { it.pkg + "/" + it.activity == a } ?: all.firstOrNull { a.startsWith(it.pkg + "/") } }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).pointerInput(Unit) { detectTapGestures(onTap = { onClose() }) }, contentAlignment = Alignment.Center) {
        Surface(Modifier.fillMaxWidth(0.86f).pointerInput(Unit) { detectTapGestures { } }, shape = RoundedCornerShape(3.dp), color = Color(0xFF1C1D20), contentColor = Color.White) {
            Column(Modifier.padding(16.dp)) {
                Text(f.label.ifBlank { "Folder" }, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 12.dp))
                if (names != null) apps.forEach { a -> var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
                    Box(Modifier.fillMaxWidth().onGloballyPositioned { coords = it }.pointerInput(a) { detectTapGestures(onTap = { onOpen(a) }, onLongPress = { at -> onHold(a, coords, at) }) }.padding(vertical = 10.dp)) { NameText(a.label, (names * 0.8f).toInt(), false) }
                } else apps.chunked(4).forEach { r -> Row(Modifier.fillMaxWidth()) {
                    r.forEach { a -> var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
                        Column(Modifier.weight(1f).onGloballyPositioned { coords = it }.pointerInput(a) { detectTapGestures(onTap = { onOpen(a) }, onLongPress = { at -> onHold(a, coords, at) }) }.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            AppIcon(a, iconSize)
                            if (labels) Text(a.label, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                    repeat(4 - r.size) { Spacer(Modifier.weight(1f)) }
                } }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ItemMenu(app: Autom8App, i: Item, panelName: String, inLayout: Boolean, isHidden: Boolean, onDismiss: () -> Unit, onAdd: () -> Unit, onRemove: () -> Unit, onRename: (String) -> Unit, onResize: () -> Unit,
                                 onHide: (Boolean) -> Unit, onPinShortcut: (android.content.pm.ShortcutInfo) -> Unit, onUninstall: () -> Unit) {
    val context = LocalContext.current
    val shortcuts by produceState(emptyList<android.content.pm.ShortcutInfo>(), i.pkg) { if (i.kind == "app" && i.pkg.isNotBlank()) value = withContext(Dispatchers.IO) { HomeLayout.shortcuts(context, i.pkg) } }
    var renaming by remember { mutableStateOf(false) }
    var label by remember { mutableStateOf(i.label) }
    ModalBottomSheet(sheetState = sheetState(), onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text(if (i.kind == "panel") panelName else itemLabel(i), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
            @Composable fun row(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, onClick: () -> Unit) = ListItem(headlineContent = { Text(text) }, leadingContent = { Icon(icon, null) },
                modifier = Modifier.clickable { onClick() }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
            shortcuts.forEach { s ->
                ListItem(headlineContent = { Text(s.shortLabel?.toString().orEmpty()) }, leadingContent = { Icon(Icons.Outlined.Link, null) },
                    trailingContent = { IconButton(onClick = { onPinShortcut(s); onDismiss() }) { Icon(Icons.Outlined.PushPin, "Put on home screen") } },
                    modifier = Modifier.clickable { HomeLayout.startShortcut(context, s.`package`, s.id); onDismiss() }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
            }
            if (shortcuts.isNotEmpty()) HorizontalDivider(Modifier.padding(vertical = 4.dp))
            if (!inLayout) row(Icons.Outlined.AddCircleOutline, "Add to home screen") { onAdd(); onDismiss() }
            if (i.kind == "folder") {
                if (renaming) OutlinedTextField(label, { label = it.take(30) }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(3.dp), label = { Text("Name") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { onRename(label); onDismiss() }))
                else row(Icons.Outlined.Edit, "Rename") { renaming = true }
            }
            if (i.kind == "widget" || i.kind == "panel") row(Icons.Outlined.OpenInFull, "Resize") { onResize(); onDismiss() }
            if (i.kind == "app") {
                row(Icons.Outlined.Info, "App info") { Home.info(context, i.pkg); onDismiss() }
                row(if (isHidden) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff, if (isHidden) "Show in all apps" else "Hide in all apps (search still finds it)") { onHide(!isHidden); onDismiss() }
                row(Icons.Outlined.Delete, "Uninstall") { onUninstall(); onDismiss() }
            }
            if (inLayout) row(Icons.Outlined.Close, "Remove from home screen") { onRemove(); onDismiss() }
        }
    }
}

@Composable private fun Stepper(label: String, value: Int, min: Int, max: Int, onChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        IconButton(onClick = { onChange((value - 1).coerceAtLeast(min)) }, enabled = value > min) { Icon(Icons.Outlined.Remove, "Less") }
        Text("$value", Modifier.widthIn(min = 24.dp), textAlign = TextAlign.Center)
        IconButton(onClick = { onChange((value + 1).coerceAtMost(max)) }, enabled = value < max) { Icon(Icons.Outlined.Add, "More") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun EditSheet(app: Autom8App, l: Layout, columns: Int, rows: Int, iconSize: Int, labels: Boolean, icons: Boolean, textSize: Int, centered: Boolean, mono: Boolean, plainBackground: Boolean, dockColumns: Int, dock: Boolean, dockBackground: Boolean, drawerColumns: Int,
                                  hasPanel: Boolean, panelPlaced: Boolean, panelName: String, pageEmpty: Boolean, gestureOf: (String) -> Any?,
                                  onDismiss: () -> Unit, onSet: (String, Any?) -> Unit, onPick: (String) -> Unit, onAddPage: () -> Unit, onRemovePage: () -> Unit, onPanel: () -> Unit) {
    val context = LocalContext.current
    val automations by produceState(emptyList<Automation>()) { value = withContext(Dispatchers.IO) { runCatching { app.db.automations() }.getOrDefault(emptyList()) } }
    ModalBottomSheet(sheetState = sheetState(), onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            @Composable fun row(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, onClick: () -> Unit) = ListItem(headlineContent = { Text(text) }, leadingContent = { Icon(icon, null) },
                modifier = Modifier.clickable { onClick() }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
            if (HomeLayout.widgetsSupported()) row(Icons.Outlined.Widgets, "Widgets") { onPick("widget") }
            row(Icons.Outlined.Bolt, "Automation") { onPick("automation") }
            if (hasPanel && !panelPlaced) row(Icons.Outlined.ViewAgenda, "$panelName cards") { onPanel() }
            row(Icons.Outlined.Wallpaper, "Wallpaper") { onDismiss(); runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SET_WALLPAPER), "Wallpaper").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            row(Icons.Outlined.AddBox, "Add a page") { onAddPage() }
            if (pageEmpty && l.pages > 1) row(Icons.Outlined.Delete, "Remove this page") { onRemovePage() }
            row(Icons.Outlined.Settings, "Home screen settings") { onDismiss(); runCatching { context.startActivity(Intent(context, dev.autom8.MainActivity::class.java).putExtra("settings", "home").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            SectionHeader("Layout")
            Stepper("Columns", columns, 1, 8) { onSet("columns", it) }
            Stepper("Rows", rows, 3, 12) { onSet("rows", it) }
            Stepper("Columns in all apps", drawerColumns, 1, 8) { onSet("drawer_columns", it) }
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) { Text("App icons", Modifier.weight(1f)); Switch(icons, { onSet("icons", it) }) }
            if (icons) {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) { Text("Line icons", Modifier.weight(1f)); Switch(mono, { onSet("icon_style", if (it) "line" else "normal") }) }
                Text("Icon size: $iconSize", Modifier.padding(top = 8.dp))
                Slider(iconSize.toFloat(), { onSet("size", it.toInt()) }, valueRange = 32f..80f)
            } else {
                Text("Text size: $textSize", Modifier.padding(top = 8.dp))
                Slider(textSize.toFloat(), { onSet("text_size", it.toInt()) }, valueRange = 14f..40f)
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) { Text("Centred", Modifier.weight(1f)); Switch(centered, { onSet("align", if (it) "center" else "start") }) }
            }
            listOf(Triple("labels", "App names", labels).takeIf { icons }, Triple("dock", "Dock", dock), Triple("dock_background", "Dock background", dockBackground).takeIf { dock }).filterNotNull().forEach { (k, t, v) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) { Text(t, Modifier.weight(1f)); Switch(v, { onSet(k, it) }) }
            }
            if (dock) Stepper("Apps in the dock", dockColumns, 1, 8) { onSet("dock_columns", it) }
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) { Text("Black background", Modifier.weight(1f)); Switch(plainBackground, { onSet("background", if (it) "#000000" else "wallpaper") }) }
            SectionHeader("Gestures")
            Gestures.forEach { (g, title) ->
                var open by remember { mutableStateOf(false) }
                val now = gestureOf(g)
                val shown = when { now is Map<*, *> -> "Set by the launcher"; now is String && now.startsWith("run:") -> "Run " + (automations.firstOrNull { it.id == now.removePrefix("run:") }?.name ?: "an automation"); else -> GestureChoices.firstOrNull { it.first == now }?.second ?: "Nothing" }
                Box {
                    ListItem(headlineContent = { Text(title) }, supportingContent = { Text(shown) }, modifier = Modifier.clickable { open = true }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
                    DropdownMenu(open, { open = false }) {
                        GestureChoices.forEach { (k, t) -> DropdownMenuItem(text = { Text(t) }, onClick = { open = false; onSet("gesture.$g", k) }) }
                        automations.take(30).forEach { a -> DropdownMenuItem(text = { Text("Run ${a.name}") }, onClick = { open = false; onSet("gesture.$g", "run:${a.id}") }) }
                    }
                }
            }
            if (gestureOf("double_tap") == "lock" || gestureOf("swipe_up") == "recents") Text("Locking the screen and recent apps need screen control, in Autom8's Permissions.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun WidgetPicker(onDismiss: () -> Unit, onPick: (AppWidgetProviderInfo) -> Unit) {
    val context = LocalContext.current
    val providers by produceState<List<AppWidgetProviderInfo>?>(null) { value = withContext(Dispatchers.IO) { HomeLayout.providers(context) } }
    val pm = context.packageManager
    val byApp = remember(providers) { providers.orEmpty().groupBy { it.provider.packageName }.entries.map { (p, list) -> (runCatching { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() }.getOrDefault(p)) to list }.sortedBy { it.first.lowercase() } }
    ModalBottomSheet(sheetState = sheetState(), onDismissRequest = onDismiss) {
        Text("Widgets", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp))
        if (providers == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
        else if (byApp.isEmpty()) Text("No app on this phone offers widgets", Modifier.padding(16.dp))
        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().heightIn(max = 560.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            byApp.forEach { (label, list) ->
                item(key = label) { Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp)) }
                list.forEach { info -> item(key = info.provider.flattenToString()) {
                    val size = if (Build.VERSION.SDK_INT >= 31 && info.targetCellWidth > 0) "${info.targetCellWidth} × ${info.targetCellHeight}" else null
                    ListItem(headlineContent = { Text(info.loadLabel(pm)) }, supportingContent = size?.let { { Text(it) } }, leadingContent = { Icon(Icons.Outlined.Widgets, null) },
                        modifier = Modifier.clickable { onPick(info) }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
                } }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun AutomationPicker(app: Autom8App, onDismiss: () -> Unit, onPick: (Automation) -> Unit) {
    val automations by produceState<List<Automation>?>(null) { value = withContext(Dispatchers.IO) { runCatching { app.db.automations() }.getOrDefault(emptyList()) } }
    ModalBottomSheet(sheetState = sheetState(), onDismissRequest = onDismiss) {
        Text("Put an automation on the home screen", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp))
        if (automations?.isEmpty() == true) Text("You don't have any automations yet", Modifier.padding(16.dp))
        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().heightIn(max = 560.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(automations.orEmpty().size) { n -> val a = automations!![n]
                ListItem(headlineContent = { Text(a.name) }, leadingContent = { Icon(Icons.Outlined.Bolt, null) }, modifier = Modifier.clickable { onPick(a) }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
            }
        }
    }
}

