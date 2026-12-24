@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.autom8.ui

import androidx.compose.ui.graphics.Color
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import dev.autom8.Autom8App
import dev.autom8.data.*
import kotlinx.coroutines.*

private data class Destination(val label: String, val icon: ImageVector, val selectedIcon: ImageVector)
private const val AUTOMATIONS_TAB = 0
private const val ADDONS_TAB = 1
private const val ACTIVITY_TAB = 2
private const val LIBRARY_TAB = 3
internal const val DATA_TAB = 4
private val destinations = listOf(
    Destination("Automations", Icons.Outlined.AccountTree, Icons.Filled.AccountTree),
    Destination("Add-ons", Icons.Outlined.Extension, Icons.Filled.Extension),
    Destination("Activity", Icons.Outlined.History, Icons.Filled.History),
    Destination("Library", Icons.Outlined.LocalLibrary, Icons.Outlined.LocalLibrary),
    Destination("Data", Icons.Outlined.Storage, Icons.Filled.Storage),
)

/** Full-screen pages that sit above the tab shell. */
internal sealed interface Overlay {
    data class Editor(val id: String) : Overlay
    data class Docs(val topic: String? = null) : Overlay
    data object Settings : Overlay
}

@Composable fun Autom8UI(app: Autom8App) {
    var theme by remember { mutableStateOf(app.db.get("settings", "theme") as? String ?: "system") }
    var dynamic by remember { mutableStateOf(app.db.get("settings", "dynamicColor") as? Boolean ?: false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    remember { LookState.open(context); 0 }
    Autom8Theme(theme, dynamic, frame = true) {
        var page by rememberSaveable { mutableIntStateOf(0) }
        // The tabs you came through, so back returns to the one before (like a browser), then to Automations, then leaves.
        val trail = remember { mutableStateListOf<Int>() }
        var shown by remember { mutableIntStateOf(page) }
        var goingBack by remember { mutableStateOf(false) }
        LaunchedEffect(page) {
            if (page != shown) { LookSounds.play("tab"); if (!goingBack) { trail.remove(page); trail.add(shown); while (trail.size > 8) trail.removeAt(0) }; shown = page; goingBack = false }
        }
        var editing by rememberSaveable { mutableStateOf<String?>(null) }
        var docs by rememberSaveable { mutableStateOf<String?>(null) }
        var settings by rememberSaveable { mutableStateOf<String?>(null) }
        var creating by remember { mutableStateOf(false) }
        var aiBuilder by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf<String?>(null) }
        var revision by remember { mutableIntStateOf(0) }
        var inboxOpen by remember { mutableStateOf(false) }
        if (inboxOpen) InboxSheet(app, { inboxOpen = false }) { t -> inboxOpen = false
            when (t) {
                is InboxTarget.Tab -> { settings = null; docs = null; editing = null; page = t.tab }
                is InboxTarget.Settings -> { docs = null; editing = null; settings = t.page }
                is InboxTarget.Automation -> { settings = null; docs = null; editing = t.id }
                is InboxTarget.LibraryItem -> { settings = null; docs = null; editing = null; page = LIBRARY_TAB; dev.autom8.system.Library.open.value = t.id }
            } }
        val scope = rememberCoroutineScope()
        val snack = remember { SnackbarHostState() }
        // "" asks for the Library tab, from a link or after something was removed.
        dev.autom8.MainActivity.settingsPage.value?.let { s -> LaunchedEffect(s) { docs = null; editing = null; settings = s; dev.autom8.MainActivity.settingsPage.value = null } }
        dev.autom8.MainActivity.tab.value?.let { t -> LaunchedEffect(t) { settings = null; docs = null; editing = null; page = t; dev.autom8.MainActivity.tab.value = null } }
        if (dev.autom8.system.Library.open.value == "") LaunchedEffect(Unit) { settings = null; docs = null; editing = null; page = LIBRARY_TAB; dev.autom8.system.Library.open.value = null }
        // Each time the app comes to the front: what's new for the bell (updates, things sent to this phone, notes), without it having to be opened.
        var fronts by remember { mutableIntStateOf(0) }
        val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        DisposableEffect(owner) {
            val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) fronts++ }
            owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
        }
        LaunchedEffect(fronts) { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { dev.autom8.system.Library.check(app) }; runCatching { dev.autom8.system.Library.checkInbox(app) }
            runCatching { if (dev.autom8.system.Updater.available && System.currentTimeMillis() - dev.autom8.system.Updater.state(app).checkedAt > 6 * 3_600_000L) dev.autom8.system.Updater.check(app) } }; dev.autom8.system.Inbox.changed.value++ }
        LaunchedEffect(message) { message?.let { LookSounds.play("message"); snack.showSnackbar(it); message = null } }
        // Reloaded when the database says something changed (or a screen asks), off the main thread; never on a timer.
        val dbVersion by rememberDbVersion(app)
        var flows by remember { mutableStateOf(app.db.automations()) }
        var runs by remember { mutableStateOf(app.db.runs()) }
        LaunchedEffect(dbVersion, revision) {
            delay(150)   // a burst of changes loads once
            val (f, r) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.db.automations() to app.db.runs() }
            flows = f; runs = r
        }
        // What belongs to an add-on (its code and its own scripts) lives on the add-on's page, not in this list.
        val listed = remember(flows) { val inside = UserAddons.hidden(app.db); flows.filter { it.id !in inside } }
        val openDocs: (String?) -> Unit = { docs = it ?: "" }
        // A picked file is asked about before it is added, like one opened from another app (OpenedFileDialog below).
        val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) dev.autom8.MainActivity.opened.value = uri }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            // Screens slide in from the right when going deeper and back out to the left.
            val screen = when { docs != null -> "docs"; editing != null && app.db.automation(editing!!) != null -> "editor:$editing"; settings != null -> "settings"; else -> "main" }
            var screenWas by remember { mutableStateOf(screen) }
            LaunchedEffect(screen) { if (screen != screenWas) { LookSounds.play(if (screen == "main") "back" else "open"); screenWas = screen } }
            androidx.compose.animation.AnimatedContent(screen, label = "screen", transitionSpec = {
                val back = targetState == "main"
                val enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220)) + androidx.compose.animation.slideInHorizontally(androidx.compose.animation.core.spring(stiffness = 400f, dampingRatio = .9f)) { if (back) -it / 5 else it / 4 }
                val exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160)) + androidx.compose.animation.slideOutHorizontally(androidx.compose.animation.core.tween(220)) { if (back) it / 4 else -it / 5 }
                lookTransition(LookState.spec?.motion?.pages, back, enter togetherWith exit, LookState.spec?.motion?.pagesOwn)
            }) { key ->
            val a = if (key.startsWith("editor:")) app.db.automation(key.removePrefix("editor:")) else null
            when {
                key == "docs" -> { BackHandler { docs = null }; DocsScreen(app, docs.orEmpty().ifBlank { null }, onBack = { docs = null }) }
                a != null -> AutomationEditor(app, a, onBack = { editing = null; revision++ }, onActivity = { editing = null; page = ACTIVITY_TAB; revision++ }, onDocs = openDocs)
                key == "settings" -> {
                    SettingsScreen(app, settings.orEmpty().ifBlank { null }, theme, { theme = it; app.db.set("settings", "theme", it) }, dynamic, { dynamic = it; app.db.set("settings", "dynamicColor", it) },
                        onBack = { settings = null }, onDocs = openDocs, onMessage = { message = it }, onOpen = { settings = null; editing = it.id })
                }
                else -> { BackHandler(trail.isNotEmpty() || page != AUTOMATIONS_TAB) { goingBack = true; page = if (trail.isNotEmpty()) trail.removeAt(trail.lastIndex) else AUTOMATIONS_TAB }
                // A wide window (a phone turned sideways, a tablet): the tabs move to a rail on the side, so the height is left for the content.
                val lay = LookState.spec?.layout
                val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600 || lay?.nav == "side"
                // The tabs in the order the theme puts them.
                val order = remember(lay?.tabs) { lay?.tabs?.map { dev.autom8.data.Looks.TABS.indexOf(it) }?.takeIf { it.sorted() == destinations.indices.toList() } ?: destinations.indices.toList() }
                // A theme that arranges the tabs draws them itself, in place of the standard bar.
                val ownTabs = lay != null && (lay.nav != null || lay.navLabels != null || lay.navMark != null) || LookState.spec?.text?.caps?.contains("tabs") == true
                val tabs: @Composable (Boolean) -> Unit = { top -> LookTabs(order.map { i -> Triple(i, destinations[i].label, if (page == i) destinations[i].selectedIcon else destinations[i].icon) }, page, top, lay,
                    badge = { i -> if (i == LIBRARY_TAB) dev.autom8.system.Library.inbox.value.size else 0 }) { page = it } }
                Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                if (wide) {
                    // A slim rail: the page's main action on top, then the tabs sharing the rest of the height, each tappable across its whole share.
                    // On a screen too short for that, the tabs keep a minimum size and the rail scrolls.
                    val short = shortScreen()
                    BoxWithConstraints(Modifier.fillMaxHeight().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)).width(if (short) 64.dp else 76.dp)) {
                    val slot = if (short) 48.dp else 64.dp
                    val fits = maxHeight >= 64.dp + slot * destinations.size
                    Column(Modifier.fillMaxWidth().then(if (fits) Modifier.fillMaxHeight() else Modifier.verticalScroll(rememberScrollState())).padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        // The action's place is kept on every page, so the tabs below never move.
                        Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) { when (page) {
                            AUTOMATIONS_TAB -> SmallFloatingActionButton(onClick = { creating = true }, shape = Square) { Icon(Icons.Outlined.Add, "New automation") }
                            ADDONS_TAB -> SmallFloatingActionButton(onClick = { import.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }, shape = Square) { Icon(Icons.Outlined.FileOpen, "Import an add-on") }
                        } }
                        Spacer(Modifier.height(6.dp))
                        order.forEach { i -> val d = destinations[i]
                            val on = page == i
                            val tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            Column(Modifier.fillMaxWidth().then(if (fits) Modifier.weight(1f) else Modifier.height(slot)).clickable(role = androidx.compose.ui.semantics.Role.Tab) { page = i },
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                Box(Modifier.size(width = 52.dp, height = 32.dp).background(if (on) MaterialTheme.colorScheme.primary.copy(alpha = .12f) else Color.Transparent, Square), contentAlignment = Alignment.Center) {
                                    BadgedBox(badge = { if (i == LIBRARY_TAB && dev.autom8.system.Library.inbox.value.isNotEmpty()) Badge { Text("${dev.autom8.system.Library.inbox.value.size}") } }) { Icon(if (on) d.selectedIcon else d.icon, d.label, tint = tint, modifier = Modifier.size(24.dp)) }
                                }
                                if (!short && lay?.navLabels != "none") Text(LookState.tab(d.label), color = tint, style = MaterialTheme.typography.labelSmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Default, letterSpacing = androidx.compose.ui.unit.TextUnit.Unspecified, fontSize = 11.sp), fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, softWrap = false, modifier = Modifier.padding(top = 3.dp))
                            }
                        }
                    }
                    }
                    VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                // The title bar, which a theme can move to the bottom of the screen.
                val low = lay?.bar == "bottom"
                val bar: @Composable () -> Unit = {
                        val header = LookState.current?.let { l -> l.spec.art.header?.image?.let { l.file(it) to l.spec.art.header } }
                        val barColors = TopAppBarDefaults.topAppBarColors(containerColor = if (header != null) Color.Transparent else MaterialTheme.colorScheme.background)
                        val barInsets = if (low) WindowInsets(0) else if (wide) TopAppBarDefaults.windowInsets.only(WindowInsetsSides.Top + WindowInsetsSides.End) else TopAppBarDefaults.windowInsets
                        val title: @Composable () -> Unit = { LookTitle(LookState.title(destinations[page].label)) }
                        val buttons = remember(lay?.actions) { lay?.actions ?: dev.autom8.data.Looks.ACTIONS }
                        val actions: @Composable RowScope.() -> Unit = { buttons.forEach { b -> when (b) {
                                "docs" -> IconButton(onClick = { openDocs(null) }) { Icon(Icons.AutoMirrored.Outlined.MenuBook, "Docs") }
                                "settings" -> IconButton(onClick = { settings = "" }) { Icon(Icons.Outlined.Settings, "Settings") }
                                "inbox" -> InboxButton(app) { inboxOpen = true }
                                "profile" -> ProfileButton(app)
                        } } }
                        val line = (MaterialTheme.colorScheme.role(LookState.spec?.shape?.lineColour) ?: MaterialTheme.colorScheme.outlineVariant).let { c -> if (LookState.spec?.shape?.lineColour != null) c.copy(alpha = c.alpha * lookPulse(.45f)) else c }
                        Column(if (low) Modifier.background(LocalBackdrop.current?.copy(alpha = .86f) ?: MaterialTheme.colorScheme.background) else Modifier) {
                            if (low) HorizontalDivider(color = line)
                            Box {
                            header?.let { (file, pic) -> LookPicture(file, Modifier.matchParentSize().lookAnim("header"), pic.fit, pic.opacity) }
                            if (lay?.title == "center") CenterAlignedTopAppBar(title = title, actions = actions, colors = barColors, windowInsets = barInsets)
                            else TopAppBar(title = title, actions = actions, colors = barColors, windowInsets = barInsets)
                            }
                            if (!wide && lay?.nav == "top") tabs(true)
                            if (!low) HorizontalDivider(color = line)
                            // At the bottom with no tab bar under it, it keeps clear of the phone's own navigation.
                            else if (wide || lay?.nav == "top") Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                        }
                }
                Scaffold(
                    topBar = { if (!low) bar() },
                    bottomBar = { Column { if (low) bar()
                        if (!wide && lay?.nav == "top") Unit else if (!wide && ownTabs) tabs(false) else if (!wide) {
                        Column { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        NavigationBar(containerColor = MaterialTheme.colorScheme.background, tonalElevation = 0.dp) {
                            destinations.forEachIndexed { i, d ->
                                NavigationBarItem(page == i, { page = i }, icon = { BadgedBox(badge = { if (i == LIBRARY_TAB && dev.autom8.system.Library.inbox.value.isNotEmpty()) Badge { Text("${dev.autom8.system.Library.inbox.value.size}") } }) { Icon(if (page == i) d.selectedIcon else d.icon, d.label) } },
                                    label = { Text(d.label, style = MaterialTheme.typography.labelSmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Default, letterSpacing = androidx.compose.ui.unit.TextUnit.Unspecified), fontWeight = if (page == i) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, softWrap = false) },
                                    colors = NavigationBarItemDefaults.colors(indicatorColor = Color.Transparent, selectedIconColor = MaterialTheme.colorScheme.primary, selectedTextColor = MaterialTheme.colorScheme.primary, unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant, unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant))
                            }
                        } }
                    } } },
                    floatingActionButtonPosition = when (lay?.action) { "center" -> FabPosition.Center; "start" -> FabPosition.Start; else -> FabPosition.End },
                    floatingActionButton = { if (!wide) {
                        androidx.compose.animation.AnimatedVisibility(page == AUTOMATIONS_TAB, enter = androidx.compose.animation.scaleIn(androidx.compose.animation.core.spring(dampingRatio = .6f)) + androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.scaleOut() + androidx.compose.animation.fadeOut()) {
                            if (lay?.actionLabel == false) FloatingActionButton(onClick = { creating = true }, modifier = Modifier.lookAnim("action").pressScale(), shape = Square) { Icon(Icons.Outlined.Add, "New automation") }
                            else ExtendedFloatingActionButton(onClick = { creating = true }, icon = { Icon(Icons.Outlined.Add, null) }, text = { Text("New") }, modifier = Modifier.lookAnim("action").pressScale(), shape = Square)
                        }
                        androidx.compose.animation.AnimatedVisibility(page == ADDONS_TAB, enter = androidx.compose.animation.scaleIn(androidx.compose.animation.core.spring(dampingRatio = .6f)) + androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.scaleOut() + androidx.compose.animation.fadeOut()) {
                            if (lay?.actionLabel == false) FloatingActionButton(onClick = { import.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }, modifier = Modifier.lookAnim("action").pressScale(), shape = Square) { Icon(Icons.Outlined.FileOpen, "Import an add-on") }
                            else ExtendedFloatingActionButton(onClick = { import.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }, icon = { Icon(Icons.Outlined.FileOpen, null) }, text = { Text("Import") }, modifier = Modifier.lookAnim("action").pressScale(), shape = Square)
                        }
                    } },
                    snackbarHost = { SnackbarHost(snack) },
                    containerColor = MaterialTheme.colorScheme.background,
                    contentWindowInsets = if (wide) ScaffoldDefaults.contentWindowInsets.only(WindowInsetsSides.Vertical + WindowInsetsSides.End) else ScaffoldDefaults.contentWindowInsets
                ) { padding ->
                    // The page starts right by the rail; only on very wide screens (tablets) are lines kept from getting too long.
                    val m = Modifier.padding(padding).widthIn(max = 1200.dp)
                    androidx.compose.animation.AnimatedContent(page, label = "tab", transitionSpec = {
                        lookTransition(LookState.spec?.motion?.tabs, order.indexOf(targetState) < order.indexOf(initialState), (androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220, delayMillis = 60)) + androidx.compose.animation.slideInVertically(androidx.compose.animation.core.tween(260)) { it / 24 }) togetherWith androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)), LookState.spec?.motion?.tabsOwn)
                    }) { tab ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) {
                    when (tab) {
                        AUTOMATIONS_TAB -> AutomationsScreen(m, app, listed, runs, onOpen = { editing = it.id }, onCreate = { creating = true }, onChanged = { revision++ }, onMessage = { message = it }, onSettings = { settings = "" })
                        ACTIVITY_TAB -> Column(m) {
                            var insights by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
                            BackHandler(insights) { insights = false }
                            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                                SegmentedButton(!insights, { insights = false }, segShape(0, 2), icon = { Icon(Icons.Outlined.History, null, Modifier.size(18.dp)) }) { Text("Runs") }
                                SegmentedButton(insights, { insights = true }, segShape(1, 2), icon = { Icon(Icons.Outlined.Insights, null, Modifier.size(18.dp)) }) { Text("Insights") }
                            }
                            if (insights) InsightsScreen(Modifier, app, flows, revision, onOpenAutomation = { editing = it.id })
                            else ActivityScreen(Modifier, app, runs, flows, onChanged = { revision++ }, onOpenAutomation = { editing = it }, onSettings = { settings = "history" })
                        }
                        LIBRARY_TAB -> LibraryTab(m, app)
                        DATA_TAB -> DataScreen(m, app, onChanged = { revision++ }, onMessage = { message = it })
                        ADDONS_TAB -> AddonsScreen(m, app, onMessage = { message = it })
                    }
                    }
                    }
                } }
                }
            }
            }
        }
        // Background screen agent: a pill to open the live view, opened directly from its notification too.
        var watching by remember { mutableStateOf(false) }
        LaunchedEffect(dev.autom8.system.HiddenScreen.watchRequest.value) { if (dev.autom8.system.HiddenScreen.watchRequest.value > 0) watching = true }
        if (!watching) Box(Modifier.fillMaxSize().navigationBarsPadding().padding(bottom = 96.dp), contentAlignment = androidx.compose.ui.Alignment.BottomCenter) { AgentPill { watching = true } }
        if (watching) AgentViewer(app) { watching = false }
        // An add-on's page, when one is open, covers the app.
        LookPage { AddonPageHost(app) { message = it } }
        LauncherOffer(app)
        dev.autom8.system.InAppInputHost()
        // The shared library (browse, sign in, share), over everything while it is open.
        LibraryHost(app) { message = it }
        // Switching something on for the first time, and the first launch: what the phone has to allow, one step at a time.
        SetupHost(app) { message = it }
        LaunchedEffect(Unit) { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Setup.welcome(app) } } }
        Setup.goTo.value?.let { where -> LaunchedEffect(where) { Setup.queue.clear(); Setup.goTo.value = null; docs = null; editing = null; settings = where } }
        // A file opened with Autom8 from Files, a browser, a chat or the library: ask, then add it.
        dev.autom8.MainActivity.opened.value?.let { uri -> OpenedFileDialog(app, uri) { text, addon, one -> dev.autom8.system.Library.arrived(app, uri, addon || one != null || (text != null && !text.contains("couldn't") && !text.contains("isn't"))); dev.autom8.MainActivity.opened.value = dev.autom8.system.Library.next()?.let { android.net.Uri.fromFile(it) }; if (addon || one != null) dev.autom8.system.Library.open.value = null; text?.let { message = it }; if (addon) { settings = null; docs = null; editing = null; page = ADDONS_TAB }; one?.let { settings = null; docs = null; editing = null; page = 0 }; revision++ } }
        // The picked theme's opening screen, over the app while it starts.
        LookState.splash.value?.let { l -> LookSplash(l) { LookState.splash.value = null } }
        if (aiBuilder) AiBuilderDialog(app, { aiBuilder = false }) { aiBuilder = false; editing = it.id }
        if (creating) CreateAutomationSheet(app,
            onDismiss = { creating = false },
            onCreated = { creating = false; editing = it.id; revision++ },
            onAi = { creating = false; aiBuilder = true },
            onImport = { creating = false; import.launch(arrayOf("application/json", "application/zip", "application/x-zip-compressed", "text/plain", "application/octet-stream")) })
    }
}

@Composable private fun CreateAutomationSheet(app: Autom8App, onDismiss: () -> Unit, onCreated: (Automation) -> Unit, onAi: () -> Unit, onImport: () -> Unit) {
    ModalBottomSheet(sheetState = sheetState(), onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerLow, dragHandle = { BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.primary.copy(alpha = .5f)) }) {
        LazyColumnSheet {
            Text("New automation", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text("Every automation has a trigger and steps. You can switch between Blocks, Blueprint and Lua at any time.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
            ActionCard("Start with blocks", "Pick a trigger, then add steps visually.", Icons.Outlined.Widgets, Accent.Logic) { val a = Automation(name = "New automation", source = ""); app.db.save(a); onCreated(a) }
            ActionCard("Start with a blueprint", "Lay out the steps as a map, joined by wires.", Icons.Outlined.AccountTree, Accent.Logic) { val a = Automation(name = "New automation", source = ""); app.db.save(a); app.db.set("settings", "editorMode.${a.id}", "blueprint"); onCreated(a) }
            ActionCard("Start with Lua", "Open the code editor with a starter script.", Icons.Outlined.Code, Accent.Lua) { val a = Automation(name = "New script", source = "-- Runs when the trigger fires.\nlog.info(\"Hello from Autom8\")\n"); app.db.save(a); app.db.set("settings", "editorMode.${a.id}", "lua"); onCreated(a) }
            ActionCard("New module", "Shared functions other automations load with require(\"Name\").", Icons.Outlined.Extension, Accent.Lua) { val a = Automation(name = "MyModule", trigger = dev.autom8.runtime.Modules.TRIGGER, source = dev.autom8.runtime.Modules.STARTER.replace("NAME", "MyModule")); app.db.save(a); app.db.set("settings", "editorMode.${a.id}", "lua"); onCreated(a) }
            ActionCard("Describe it to AI", "Get a paused draft you can review first.", Icons.Outlined.AutoAwesome, Accent.Ai, onAi)
            ActionCard("Import a file", "Open an exported automation, a pack of several, or an add-on.", Icons.Outlined.FileOpen, Accent.Data, onImport)
            ActionCard("Browse the library", "Automations and add-ons other people have shared.", Icons.Outlined.LocalLibrary, Accent.Data) { onDismiss(); dev.autom8.system.Library.open.value = "" }
            SectionHeader("Templates")
            Templates.all.forEach { t -> ActionCard(t.title, t.description, if (t.lua) Icons.Outlined.SmartToy else triggerInfo(t.trigger).icon, if (t.lua) Accent.Ai else Accent.Trigger) { val a = t.create(app); app.db.save(a); if (t.lua) app.db.set("settings", "editorMode.${a.id}", "lua"); if (t.triggerOptions.isNotEmpty()) dev.autom8.runtime.TriggerOptions.set(app, a.id, t.triggerOptions); onCreated(a) } }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable private fun LazyColumnSheet(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.padding(horizontal = 20.dp).verticalScroll(rememberScrollState()), content = content)
}
