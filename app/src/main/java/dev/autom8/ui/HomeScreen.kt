package dev.autom8.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.autom8.Autom8App
import dev.autom8.data.UserAddons
import dev.autom8.system.Home
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Bumped when apps are installed or removed, so grids list them again. */
internal val homeAppsChanged = mutableIntStateOf(0)

/** The apps on the phone, read once off the main thread and again after an install or removal. */
@Composable internal fun installedApps(): List<Home.App> {
    val context = LocalContext.current
    val apps by produceState(emptyList<Home.App>(), homeAppsChanged.intValue) { value = withContext(Dispatchers.IO) { runCatching { Home.apps(context) }.getOrDefault(emptyList()) } }
    return apps
}

@Composable internal fun AppIcon(app: Home.App, size: Int) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(Home.cachedIcon(app), app) { value = Home.cachedIcon(app) ?: withContext(Dispatchers.IO) { Home.icon(context, app) } }
    Box(Modifier.size(size.dp), contentAlignment = Alignment.Center) { bitmap?.let { Image(it, app.label, Modifier.fillMaxSize()) } }
}

/** One app in a grid: icon, name, and a dot when it has notifications showing. */
@OptIn(ExperimentalFoundationApi::class)
@Composable private fun AppCell(app: Home.App, modifier: Modifier, labels: Boolean, iconSize: Int, badge: Int, onTap: () -> Unit, onHold: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(3.dp)).combinedClickable(onClick = onTap, onLongClick = onHold, onLongClickLabel = "Options").padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            AppIcon(app, iconSize)
            if (badge > 0) Box(Modifier.align(Alignment.TopEnd).size(10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
        }
        if (labels) Text(app.label, style = MaterialTheme.typography.bodySmall.copy(shadow = LocalTextStyle.current.shadow), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp))
    }
}

/**
 * The `apps` element: a grid of apps. {apps = {"package", …}} (all apps when left out), columns, labels, badges, size
 * (icon side in dp), search (a field above that finds any app), title, action (tapping calls it with {package} instead of
 * opening the app) and hold (the same for a long press; otherwise a long press opens the app's info).
 */
@Composable internal fun AppsElement(e: UserAddons.Element, act: (UserAddons.Element, Any?, Map<String, Any?>) -> Unit) {
    val context = LocalContext.current
    val all = installedApps()
    val wanted = (e.data["apps"] as? List<*>)?.map { it.toString() }
    val columns = ((e.data["columns"] as? Number)?.toInt() ?: 4).coerceIn(2, 8)
    val labels = e.data["labels"] != false
    val iconSize = ((e.data["size"] as? Number)?.toInt() ?: 48).coerceIn(24, 96)
    val badges by produceState(emptyMap<String, Int>(), e.data["badges"]) { if (e.data["badges"] != false) while (true) { value = withContext(Dispatchers.IO) { Home.badges() }; delay(5_000) } }
    var query by remember { mutableStateOf("") }
    val search = e.data["search"] == true
    val shown = remember(all, wanted, query) {
        when {
            query.isNotBlank() -> all.filter { it.label.contains(query.trim(), true) }.sortedBy { !it.label.startsWith(query.trim(), true) }
            wanted != null -> wanted.mapNotNull { p -> all.firstOrNull { it.pkg == p } }
            else -> all
        }.take(400)
    }
    fun open(a: Home.App) { e.data["action"]?.let { act(e, it, mapOf("package" to a.pkg)) } ?: Home.launch(context, a); query = "" }
    Column {
        e.text("title").takeIf { it.isNotBlank() }?.let { SectionHeader(it) }
        if (search) {
            val focus = LocalFocusManager.current
            OutlinedTextField(query, { query = it.take(60) }, Modifier.fillMaxWidth().padding(bottom = 8.dp), placeholder = { Text(e.text("hint", 40).ifBlank { "Search apps" }) }, singleLine = true,
                leadingIcon = { Icon(Icons.Outlined.Search, null) }, trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = ""; focus.clearFocus() }) { Icon(Icons.Outlined.Close, "Clear") } },
                shape = RoundedCornerShape(3.dp), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { shown.firstOrNull()?.let { open(it) }; focus.clearFocus() }))
            if (query.isNotBlank() && shown.isEmpty()) Text("No app called that", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(4.dp))
        }
        // While searching, only the matches; otherwise this grid's own apps (when the field is on top of all apps, the field alone).
        if (!(search && wanted == null && query.isBlank() && e.data["list"] == false)) shown.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { a -> key(a.pkg, a.activity) { AppCell(a, Modifier.weight(1f), labels, iconSize, badges[a.pkg] ?: 0, onTap = { open(a) },
                    onHold = { e.data["hold"]?.let { act(e, it, mapOf("package" to a.pkg)) } ?: Home.info(context, a.pkg) }) } }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

private fun UserAddons.Element.text(key: String, max: Int = 200) = data[key]?.toString()?.take(max).orEmpty()

/** The `clock` element: {time = "HH:mm", date = "EEEE d MMMM" (or false), size = "large" | "medium", align = "start" | "center"}. Ticks by itself. */
@Composable internal fun ClockElement(e: UserAddons.Element) {
    val timeFormat = e.text("time", 20).ifBlank { if (android.text.format.DateFormat.is24HourFormat(LocalContext.current)) "HH:mm" else "h:mm" }
    val dateFormat = if (e.data["date"] == false) null else e.text("date", 30).takeIf { it.isNotBlank() && it != "true" } ?: "EEEE d MMMM"
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val seconds = 's' in timeFormat
    LaunchedEffect(seconds) { while (true) { val step = if (seconds) 1000L else 60_000L; delay(step - System.currentTimeMillis() % step + 20); now = System.currentTimeMillis() } }
    val fmt = { p: String -> runCatching { java.text.SimpleDateFormat(p, java.util.Locale.getDefault()).format(java.util.Date(now)) }.getOrDefault("") }
    val center = e.text("align") == "center"
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (center) Alignment.CenterHorizontally else Alignment.Start) {
        Text(fmt(timeFormat), style = LocalTextStyle.current, fontSize = if (e.text("size") == "medium") 40.sp else 72.sp, fontWeight = FontWeight.Light, lineHeight = if (e.text("size") == "medium") 44.sp else 76.sp)
        dateFormat?.let { Text(fmt(it), style = MaterialTheme.typography.titleMedium.copy(shadow = LocalTextStyle.current.shadow), color = LocalContentColor.current.copy(alpha = 0.85f)) }
    }
}

/** The `place` element: {place = "home.cards"} shows what other switched-on add-ons put in that place of Autom8's screens, here. */
@Composable internal fun PlaceElement(e: UserAddons.Element) {
    val app = LocalContext.current.applicationContext as Autom8App
    val place = e.text("place", 40).takeIf { it in dev.autom8.data.Places.all } ?: return
    AddonElements(app, addonElements(app, place, emptyMap()).filter { it.addon != e.addon })
}

/** The last page each launcher showed, drawn at once while it is asked again. */
private val lastHome = mutableMapOf<String, UserAddons.Page>()

/**
 * The home screen: the picked launcher's home page over the wallpaper, filled again each time it comes back into view,
 * when an add-on changes, and as often as the page asks. [shown] counts returns to it; [reset] counts Home presses while on it.
 */
@Composable internal fun HomeScreen(app: Autom8App, shown: Int, reset: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Until the choice is read, only the wallpaper shows (rather than the plain grid flashing up first).
    val picked by produceState<Pair<Boolean, Home.Launcher?>>(false to null, shown, addonChanges.intValue) { value = true to withContext(Dispatchers.IO) { runCatching { Home.chosen(app) }.getOrNull() } }
    val launcher = picked.second
    val key = launcher?.let { "${it.addon}/${it.page}" }
    var tick by remember { mutableIntStateOf(0) }
    var failed by remember(key) { mutableStateOf<String?>(null) }
    val page by produceState(key?.let { lastHome[it] }, key, shown, tick, AddonNav.changes.intValue) {
        val l = launcher ?: run { value = null; return@produceState }
        val r = withContext(Dispatchers.IO) { runCatching { UserAddons.page(app, l.addon, l.page, mapOf("home" to true)) } }
        r.onSuccess { lastHome[key!!] = it; value = it; failed = null }.onFailure { failed = dev.autom8.runtime.friendlyError(it.message ?: "It didn't answer"); if (lastHome[key!!] == null) value = null }
    }
    (page?.refreshSeconds ?: 0).takeIf { it > 0 }?.let { every -> Polling(every * 1000L) { tick++ } }
    // Pages a launcher opens show in Autom8; everything else it asks for happens here.
    val act: (UserAddons.Element, Any?, Map<String, Any?>) -> Unit = { e, action, extra ->
        val a = action as? Map<*, *>
        if (a?.get("open") != null) AddonNav.open(context, e.addon, a["open"].toString(), (a["args"] as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to it.value } + extra)
        else scope.launch { AddonNav.act(app, e.addon, action, extra) }
    }
    val list = rememberLazyListState()
    LaunchedEffect(reset) { if (reset > 0) list.animateScrollToItem(0) }
    // Light words with a soft shadow, so they read on any wallpaper.
    val shadow = androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = 0.6f), androidx.compose.ui.geometry.Offset(0f, 2f), 6f)
    val elements = page?.elements
    val desktop = elements?.firstOrNull { it.kind == "desktop" }
    val clock = listOf(UserAddons.Element("", "clock", emptyMap()))
    CompositionLocalProvider(LocalContentColor provides Color.White, LocalTextStyle provides LocalTextStyle.current.copy(shadow = shadow)) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.3f))) {
        when {
            // Until the choice is read, only the wallpaper.
            !picked.first -> {}
            launcher == null -> Desktop(app, "plain", "", emptyMap(), clock, "Clock", null, act, reset)
            elements == null && failed == null -> {}
            // A launcher that draws a whole home screen, or one that couldn't open: its own layout, with the reason in place of its cards.
            desktop != null || elements == null -> Desktop(app, key!!, launcher.addon, desktop?.data ?: emptyMap(), elements?.filter { it.kind != "desktop" } ?: clock, launcher.name,
                failed?.let { "${launcher.name} couldn't open: $it" }, act, reset)
            else -> {
                BackHandler { scope.launch { list.animateScrollToItem(0) } }
                LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = WindowInsets.systemBars.asPaddingValues().let { PaddingValues(start = 20.dp, end = 20.dp, top = it.calculateTopPadding() + 32.dp, bottom = it.calculateBottomPadding() + 24.dp) },
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(elements.size, key = { i -> "$key-$i-${elements[i].kind}" }) { i -> AddonElement(elements[i], act) }
                    failed?.let { why -> item { Text("${launcher.name} couldn't open: $why", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                }
            }
        }
        if (AddonNav.busy.value) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.statusBars))
    }
    }
    // What a launcher's function has to say shows briefly at the bottom.
    val text = AddonNav.message.value
    if (text != null) LaunchedEffect(text) { delay(2500); if (AddonNav.message.value == text) AddonNav.message.value = null }
    if (text != null) Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars).padding(24.dp), contentAlignment = Alignment.BottomCenter) {
        Surface(shape = RoundedCornerShape(3.dp), color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface) { Text(text, Modifier.padding(14.dp, 10.dp)) }
    }
}

/** Settings → Home screen: whether Autom8 is the home app, and which launcher it shows. */
@Composable internal fun HomeSettings(modifier: Modifier, app: Autom8App, onMessage: (String) -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(owner) { val o = androidx.lifecycle.LifecycleEventObserver { _, ev -> if (ev == androidx.lifecycle.Lifecycle.Event.ON_RESUME) tick++ }; owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) } }
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { tick++ }
    fun pick() {
        val role = if (android.os.Build.VERSION.SDK_INT >= 29) app.getSystemService(android.app.role.RoleManager::class.java)?.takeIf { it.isRoleAvailable(android.app.role.RoleManager.ROLE_HOME) && !it.isRoleHeld(android.app.role.RoleManager.ROLE_HOME) } else null
        runCatching { if (role != null) ask.launch(role.createRequestRoleIntent(android.app.role.RoleManager.ROLE_HOME)) else app.startActivity(Home.pickerIntent()) }.onFailure { onMessage("Choose the home app in Android's settings: Apps, Default apps, Home app") }
    }
    val on = remember(tick) { Home.on(app) }
    val default = remember(tick) { Home.isDefault(app) }
    val launchers by produceState(emptyList<Home.Launcher>(), tick, addonChanges.intValue) { value = withContext(Dispatchers.IO) { Home.launchers(app) } }
    val chosen by produceState<Home.Launcher?>(null, tick, addonChanges.intValue) { value = withContext(Dispatchers.IO) { Home.chosen(app) } }
    Page(modifier) {
        Text("Make your own home screen: a launcher add-on decides what's on it, and it can change with your day, like work apps during a shift or music controls when earbuds connect.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        RowGroup {
            ListRow("Use Autom8 as home screen", when { default -> "The Home button opens it"; on -> "Ready. Choose Autom8 as the home app to start using it"; else -> "Your phone's own home screen is in use" },
                Icons.Outlined.Home, if (default) runColor("succeeded") else Accent.Device, trailing = {
                    Switch(on, { v -> if (v) { Home.setOn(app, true); tick++; pick() } else { Home.setOn(app, false); tick++; onMessage("Your phone's own home screen is back") } })
                })
            if (on && !default) { RowDivider(); ListRow("Choose the home app", "Android asks which home screen the Home button opens", Icons.Outlined.TouchApp, Accent.Device, onClick = { pick() }) }
        }
        SectionHeader("Launcher")
        RowGroup {
            val plain = chosen == null
            ListRow("Plain", "Pages, dock, widgets and every app, with the time", Icons.Outlined.Apps, Accent.Device,
                onClick = { Home.choose(app, null); tick++ }, trailing = { RadioButton(plain, { Home.choose(app, null); tick++ }) })
            launchers.forEach { l ->
                RowDivider()
                val picked = chosen == l
                ListRow(l.name, "Launcher add-on", icon(UserAddons.get(app.db, l.addon)?.icon?.ifBlank { null } ?: "home"), Accent.Lua, onClick = { Home.choose(app, l); tick++ }, trailing = { RadioButton(picked, { Home.choose(app, l); tick++ }) })
            }
        }
        if (launchers.isEmpty()) Text("Launcher add-ons from the Library, or your own, appear here once they're installed and switched on.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("With any home screen other than your phone's own, swiping home and the recent apps view can look simpler. Switch this off to go back at any time.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    }
}
