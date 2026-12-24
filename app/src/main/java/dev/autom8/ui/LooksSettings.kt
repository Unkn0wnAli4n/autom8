package dev.autom8.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.data.Looks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val ThemesPageInfo = SettingsPage("themes", "Themes", "Themes from the Library", Icons.Outlined.Palette, Accent.Logic)
internal val IconsPageInfo = SettingsPage("icons", "Icons", "Icon packs for Autom8 and for your apps", Icons.Outlined.Category, Accent.Logic)

/** Opens the Library tab showing only [kind]. */
private fun findInLibrary(kind: String) {
    dev.autom8.system.Library.showKind.value = kind
    dev.autom8.MainActivity.tab.value = 3
}

/** The built-in theme picked in Appearance, without wallpaper colours: what a downloaded theme is laid over. */
@Composable private fun pickedScheme(app: Autom8App): ColorScheme {
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    val id = remember(Looks.changes.intValue) { app.db.get("settings", "theme") as? String ?: "system" }
    return Themes.firstOrNull { it.id == id }?.scheme ?: if (dark) Autom8Dark else Autom8Light
}

/** A card like the built-in theme previews: a page, a panel and three colour dots, drawn in [s] with the theme's own corners. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable private fun LookCard(label: String, caption: String?, chosen: Boolean, onClick: () -> Unit, onLongClick: (() -> Unit)? = null, inside: @Composable BoxScope.() -> Unit) {
    Column(Modifier.width(84.dp).clip(Rounded).combinedClickable(role = androidx.compose.ui.semantics.Role.RadioButton, onClickLabel = "Use $label", onClick = onClick, onLongClick = onLongClick).padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(76.dp, 92.dp).clip(Rounded).border(if (chosen) 2.dp else 1.dp, if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, Rounded)) {
            inside()
            if (chosen) Icon(Icons.Outlined.CheckCircle, null, Modifier.align(Alignment.BottomEnd).padding(5.dp).size(18.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center, fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal,
            color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        caption?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
    }
}

@Composable private fun ThemeFace(s: ColorScheme, l: LookState.Loaded?) {
    val panel = l?.spec?.panels?.let { RoundedCornerShape(minOf(it, 10f).dp) } ?: RoundedCornerShape(5.dp)
    val heads = l?.fonts?.get("headings") ?: l?.fonts?.get("body")
    Column(Modifier.fillMaxSize().background(s.background).padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (heads != null) Text("Aa", color = s.onSurface, fontFamily = heads, fontWeight = l?.spec?.headingWeight?.let { FontWeight(it) } ?: FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
        else Box(Modifier.size(22.dp, 6.dp).clip(CircleShape).background(s.onSurface))
        Box(Modifier.fillMaxWidth().height(20.dp).clip(panel).background(s.surfaceContainerHigh)
            .then(if (l?.spec?.outlines == false) Modifier else Modifier.border(1.dp, s.outlineVariant, panel)))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { listOf(s.primary, s.secondary, s.tertiary).forEach { Box(Modifier.size(11.dp).clip(CircleShape).background(it)) } }
    }
}

@Composable private fun RemoveDialog(name: String, onDismiss: () -> Unit, onRemove: () -> Unit) = AppDialog(onDismissRequest = onDismiss, icon = { Icon(Icons.Outlined.Delete, null) },
    title = { Text("Remove $name?") }, text = { Text("It goes from this phone. You can install it again from the Library.") },
    confirmButton = { Button(onClick = onRemove) { Text("Remove") } }, dismissButton = { OutlinedButton(onClick = onDismiss) { Text("Cancel") } })

@Composable private fun PackDetails(p: Looks.Pack, what: String, onRemove: () -> Unit) {
    RowGroup(Modifier.padding(top = 10.dp)) {
        ListRow(p.name, listOfNotNull(what, "version ${p.version}", p.author.takeIf { it.isNotBlank() }?.let { "by $it" }).joinToString(" · "),
            below = p.description.takeIf { it.isNotBlank() }?.let { d -> { Text(d, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
            trailing = { TextButton(onClick = onRemove, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Remove") } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ThemesPage(modifier: Modifier, app: Autom8App, onMessage: (String) -> Unit) {
    val at = Looks.changes.intValue
    val packs by produceState<List<Pair<Looks.Pack, LookState.Loaded?>>?>(null, at) { value = withContext(Dispatchers.IO) { Looks.list(app, Looks.THEME).map { it to LookState.loaded(it) } } }
    val picked = remember(at) { Looks.picked(app.db, Looks.PICK_THEME) }
    var removing by remember { mutableStateOf<Looks.Pack?>(null) }
    val base = pickedScheme(app)
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 0.dp, 16.dp, 32.dp)) {
        Text("A full theme brings its own colours. A style theme changes corners, fonts and outlines, and keeps the colours of the theme you pick in Appearance.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        SectionHeader("Downloaded")
        val list = packs ?: run { Busy(); return@Column }
        if (list.isEmpty()) Callout("No themes yet. Themes you install from the Library appear here, ready to use.", icon = Icons.Outlined.Palette)
        else RowGroup {
            FlowRow(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LookCard("Built-in", "No download", picked == null, { Looks.pick(app.db, Looks.PICK_THEME, null) }) { ThemeFace(base, null) }
                list.forEach { (p, l) ->
                    LookCard(p.name, if (l?.spec?.full == true) "Full theme" else "Style", p.id == picked, { Looks.pick(app.db, Looks.PICK_THEME, p.id); onMessage("${p.name} is on") }, { removing = p }) {
                        ThemeFace(lookScheme(base, l), l) }
                }
            }
        }
        list.firstOrNull { it.first.id == picked }?.let { (p, l) -> PackDetails(p, if (l?.spec?.full == true) "Full theme" else "Style theme") { removing = p } }
        if (list.firstOrNull { it.first.id == picked }?.second?.spec?.sounds?.isNotEmpty() == true) {
            var on by remember { mutableStateOf(app.db.get("settings", Looks.SOUNDS_OFF) != true) }
            RowGroup(Modifier.padding(top = 10.dp)) { ListRow("Theme sounds", "Short sounds at taps and when screens change. They follow your phone's own sound setting.", Icons.Outlined.VolumeUp, Accent.Logic,
                trailing = { Switch(on, { on = it; if (it) app.db.removeValue("settings", Looks.SOUNDS_OFF) else app.db.set("settings", Looks.SOUNDS_OFF, true); Looks.changes.intValue++; if (it) LookSounds.play("tap") }) }) }
        }
        // An icon pack added from a file: named here so it can be taken off again.
        val at2 = Looks.changes.intValue
        remember(at2) { Looks.pickedIcons(app.db)?.let { Looks.get(app, Looks.ICONS, it) } }?.let { pack ->
            RowGroup(Modifier.padding(top = 10.dp)) { ListRow("${pack.name} icons", "An icon pack in use. It comes before any icons a theme brings.", Icons.Outlined.Category, Accent.Logic,
                trailing = { TextButton(onClick = { Looks.remove(app, Looks.ICONS, pack.id); onMessage("Removed ${pack.name}") }) { Text("Remove") } }) }
        }
        if (list.isNotEmpty()) Text("Touch and hold a theme to remove it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
        OutlinedButton(onClick = { findInLibrary(Looks.THEME) }, modifier = Modifier.padding(top = 16.dp)) { Icon(Icons.Outlined.LocalLibrary, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Find themes in the Library") }
    }
    removing?.let { p -> RemoveDialog(p.name, { removing = null }) { Looks.remove(app, Looks.THEME, p.id); removing = null; onMessage("Removed ${p.name}") } }
}

/** Icons the previews show first, when the pack has them. */
private val SampleIcons = listOf("Settings", "Home", "AccountTree", "Extension", "History", "Bolt", "Search", "Notifications", "PlayArrow", "Storage")

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun IconsPage(modifier: Modifier, app: Autom8App, onMessage: (String) -> Unit) {
    val at = Looks.changes.intValue
    class Shown(val pack: Looks.Pack, val ui: List<LookIcons.Swap>, val apps: List<androidx.compose.ui.graphics.ImageBitmap>, val uiCount: Int, val appCount: Int)
    val packs by produceState<List<Shown>?>(null, at) { value = withContext(Dispatchers.IO) {
        val installed = runCatching { dev.autom8.system.Home.apps(app).map { it.pkg }.toSet() }.getOrDefault(emptySet())
        Looks.list(app, Looks.ICONS).map { p ->
            val ui = p.files("ui"); val apps = p.files("apps")
            val tint = p.manifest.optBoolean("tint", true)
            val plain = ui.filter { '.' !in it.name.substringBeforeLast('.') }
            val byName = plain.associateBy { it.name.substringBeforeLast('.') }
            val sample = (SampleIcons.mapNotNull { byName[it] } + plain + ui).distinct().take(6).mapNotNull { LookIcons.fromFile(it, tint) }
            val appSample = apps.sortedBy { it.name.substringBeforeLast('.') !in installed }.take(6).mapNotNull { f -> runCatching { android.graphics.BitmapFactory.decodeFile(f.path)?.let { android.graphics.Bitmap.createScaledBitmap(it, 64, 64, true).asImageBitmap() } }.getOrNull() }
            Shown(p, sample, appSample, ui.size, apps.size)
        } } }
    val picked = remember(at) { Looks.pickedIcons(app.db) }
    val themed = remember(at) { LookState.load(app)?.pack?.takeIf { it.files("ui").isNotEmpty() || it.files("apps").isNotEmpty() } }
    var removing by remember { mutableStateOf<Looks.Pack?>(null) }

    @Composable fun Grid(items: List<@Composable () -> Unit>) = Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(9.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), maxItemsInEachRow = 3) { items.forEach { Box(Modifier.size(15.dp)) { it() } } }
    }
    @Composable fun Swatch(s: LookIcons.Swap) = when (s) {
        is LookIcons.Vector -> androidx.compose.material3.Icon(s.v, null, Modifier.fillMaxSize(), tint = MaterialTheme.colorScheme.onSurface)
        is LookIcons.Picture -> androidx.compose.material3.Icon(s.b, null, Modifier.fillMaxSize(), tint = if (s.tint) MaterialTheme.colorScheme.onSurface else Color.Unspecified)
    }
    val defaults = listOf(Icons.Outlined.Settings, Icons.Outlined.Home, Icons.Outlined.AccountTree, Icons.Outlined.Extension, Icons.Outlined.History, Icons.Outlined.Bolt)

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 0.dp, 16.dp, 32.dp)) {
        Text("An icon pack changes Autom8's own icons and the icons of your apps where Autom8 shows them. Icons a pack doesn't have stay as they are. A theme can bring icons too; a pack you pick here comes first.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        val list = packs ?: run { Busy(); return@Column }
        SectionHeader("Icon pack")
        RowGroup { FlowRow(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            LookCard(if (themed != null) "Theme's own" else "Built-in", themed?.name, picked == null, { Looks.pickIcons(app.db, null) }) { Grid(defaults.map { v -> { Icon(v, null, Modifier.fillMaxSize(), tint = MaterialTheme.colorScheme.onSurface) } }) }
            list.forEach { s -> LookCard(s.pack.name, "${s.uiCount + s.appCount} icons", s.pack.id == picked, { Looks.pickIcons(app.db, s.pack.id); onMessage("${s.pack.name} is on") }, { removing = s.pack }) {
                val cells = mutableListOf<@Composable () -> Unit>()
                s.ui.take(if (s.apps.isEmpty()) 6 else 3).forEach { sw -> cells += { Swatch(sw) } }
                s.apps.take(if (s.ui.isEmpty()) 6 else 3).forEach { b -> cells += { androidx.compose.foundation.Image(b, null, Modifier.fillMaxSize()) } }
                Grid(cells) } }
        } }
        if (list.isEmpty()) Text("Icon packs you install from the Library appear here.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
        list.firstOrNull { it.pack.id == picked }?.let { s -> PackDetails(s.pack, listOfNotNull(if (s.uiCount > 0) "${s.uiCount} Autom8 icons" else null, if (s.appCount > 0) "${s.appCount} app icons" else null).joinToString(", ")) { removing = s.pack } }
        if (list.isNotEmpty()) Text("Touch and hold a pack to remove it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
        OutlinedButton(onClick = { findInLibrary(Looks.ICONS) }, modifier = Modifier.padding(top = 16.dp)) { Icon(Icons.Outlined.LocalLibrary, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Find icon packs in the Library") }
    }
    removing?.let { p -> RemoveDialog(p.name, { removing = null }) { Looks.remove(app, Looks.ICONS, p.id); removing = null; onMessage("Removed ${p.name}") } }
}
