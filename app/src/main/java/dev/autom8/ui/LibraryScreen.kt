package dev.autom8.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.shape.CircleShape
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.autom8.Autom8App
import dev.autom8.system.Library
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun size(n: Long) = when { n < 1024 -> "$n B"; n < 1024 * 1024 -> "%.1f KB".format(n / 1024.0); else -> "%.1f MB".format(n / 1048576.0) }
/** "Phone", "Watch", "Phone + watch": where an item works. */
private fun deviceLabel(it: Library.Item): String? = it.devices.filter { d -> d in setOf("phone", "watch", "earbuds") }.joinToString(" + ").replaceFirstChar { c -> c.uppercase() }.ifBlank { null }
private fun kindName(kind: String, count: Int = 1) = when (kind) { "addon" -> "Add-on"; "theme" -> "Theme"; "icons" -> "Icon pack"; else -> if (count > 1) "$count automations" else "Automation" }
private fun kindLabel(it: Library.Item) = if (it.kind == "automation") kindName(it.kind, it.count) else kindName(it.kind) + (if (it.version.isNotBlank()) " ${it.version}" else "")
private fun libraryKindIcon(kind: String) = when (kind) { "addon" -> Icons.Outlined.Extension; "theme" -> Icons.Outlined.Palette; "icons" -> Icons.Outlined.Category; else -> Icons.Outlined.AccountTree }
private fun rated(it: Library.Item) = it.rating?.let { r -> "%.1f of 5 (%d)".format(r, it.ratings) }

/** What a namespace an item calls is, in words; Autom8's plumbing (data, time, logs…) and other add-ons are left out. */
private val UseNames = mapOf("notifications" to "Notifications", "location" to "Location", "bluetooth" to "Bluetooth", "audio" to "Volume", "sound" to "Sounds",
    "media" to "Media", "tts" to "Speech", "http" to "Internet", "net" to "Network", "webhook" to "Internet", "ui" to "Screen control", "overlay" to "Draws on screen",
    "watch" to "Watch", "health" to "Health", "calendar" to "Calendar", "sms" to "Texts", "messages" to "Messages", "whatsapp" to "WhatsApp", "discord" to "Discord",
    "phone" to "Calls", "contacts" to "Contacts", "people" to "Contacts", "apps" to "Apps", "android" to "Other apps", "usb" to "USB", "nfc" to "NFC", "ai" to "AI",
    "agent" to "AI", "camera" to "Camera", "qr" to "Camera", "sensors" to "Sensors", "device" to "Phone controls", "clipboard" to "Clipboard", "alarms" to "Alarms",
    "system" to "System settings", "shizuku" to "Shizuku", "gestures" to "Gestures", "email" to "Email", "recordings" to "Recordings", "vpn" to "VPN", "live" to "Live voice")
private fun usesLabels(it: Library.Item) = it.uses.map { u -> u.substringBefore('.') }.mapNotNull { UseNames[it] }.distinct()
private fun deviceName(d: String) = when (d) { "phone" -> "Phone"; "watch" -> "Watch"; "earbuds" -> "Earbuds"; else -> d.replaceFirstChar { it.uppercase() } }
private fun categories(it: Library.Item) = dev.autom8.data.AddonCategories.of(it.categories, it.devices, it.uses, it.triggers, 3)
/** Its own icon when it names one this app has, else one for what it is about. */
@Composable private fun itemIcon(it: Library.Item) = if (hasIcon(it.icon)) icon(it.icon) else if (it.kind == "addon") categoryIcon(categories(it).firstOrNull()) else libraryKindIcon(it.kind)
private fun tooNew(it: Library.Item) = (it.api ?: 0) > dev.autom8.data.UserAddons.API
private fun triggersText(it: Library.Item): String? = it.triggers.distinct().takeIf { t -> t.isNotEmpty() }?.let { t ->
    t.take(3).joinToString(", ") { x -> triggerLabel(x) } + (if (t.size > 3) " and ${t.size - 3} more" else "") }

/** Every tag for an item: kind, devices, then its state (verified, installed, private, flagged, needs a newer Autom8). */
@OptIn(ExperimentalLayoutApi::class)
@Composable private fun Tags(it: Library.Item, have: Int?) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Tag(kindName(it.kind, it.count), libraryKindIcon(it.kind), when (it.kind) { "addon" -> MaterialTheme.colorScheme.primary; "theme", "icons" -> Accent.Logic; else -> Accent.Trigger })
        it.devices.filter { d -> d in setOf("phone", "watch", "earbuds") }.forEach { d ->
            Tag(deviceName(d), when (d) { "watch" -> Icons.Outlined.Watch; "earbuds" -> Icons.Outlined.Headphones; else -> Icons.Outlined.PhoneAndroid }) }
        categories(it).filter { c -> c != "watch" && c != "earbuds" }.forEach { c -> Tag(dev.autom8.data.AddonCategories.label(c), categoryIcon(c)) }
        if (it.verified) Tag("Verified", Icons.Outlined.VerifiedUser, Accent.Logic)
        if (have != null) Tag(if (it.latest > have) "Update available" else "Installed", if (it.latest > have) Icons.Outlined.Download else Icons.Outlined.CheckCircleOutline, if (it.latest > have) Accent.Trigger else Accent.Logic)
        if (it.private) Tag("Private", Icons.Outlined.Lock)
        if (it.risk >= 2) Tag("Flagged", Icons.Outlined.WarningAmber, MaterialTheme.colorScheme.error)
        if (tooNew(it)) Tag("Needs Autom8 ${it.needsApp.ifBlank { "update" }}", Icons.Outlined.SystemUpdate, MaterialTheme.colorScheme.error)
    }
}
private fun web(app: Autom8App, url: String) { runCatching { app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
private fun back() {
    val open = Library.open.value
    when { Library.account.value -> Library.account.value = false; Library.sharing.value != null -> Library.sharing.value = null; else -> Library.open.value = null }
}

/**
 * The shared library, over the whole app while it is open ([Library.open]) or while something is being shared
 * ([Library.sharing]): browse and search what people shared, read one before installing it, review it, sign in,
 * share your own.
 */
@Composable internal fun LibraryHost(app: Autom8App, onMessage: (String) -> Unit) {
    val open = Library.open.value; val sharing = Library.sharing.value
    val account = Library.account.value
    if (open.isNullOrEmpty() && sharing == null && !account) return
    val user = remember(Library.changed.intValue) { Library.username(app) }
    BackHandler { back() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { back() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
                Text(when { account -> "Account"; sharing != null -> "Share to the library"; else -> "Library" }, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(start = 4.dp))
                if (!account) ProfileButton(app, "library_account")
            }
            when {
                account -> Account(app, user, onMessage) { Library.account.value = false }
                sharing != null -> if (user == null) Account(app, null, onMessage) {} else ShareForm(app, sharing, onMessage)
                open!!.startsWith("@") -> Profile(app, open.drop(1), user, onMessage)
                open.startsWith("#") -> ShelfView(app, open.drop(1), user, onMessage, onSignIn = { Library.account.value = true })
                else -> Detail(app, open, user, onMessage, onSignIn = { Library.account.value = true })
            }
        }
    }
}

/** A round profile picture: the person's own, or their initial, or a plain figure for nobody in particular. */
@Composable internal fun Avatar(url: String, name: String, size: Int) {
    val picture by produceState<ImageBitmap?>(null, url) { value = if (url.isBlank()) null else withContext(Dispatchers.IO) { Library.picture(url)?.let { runCatching { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() } } }
    Box(Modifier.size(size.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        val p = picture
        when { p != null -> Image(p, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            name.isNotBlank() -> Text(name.take(1).uppercase(), fontSize = (size * .45f).sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            else -> Icon(Icons.Outlined.PersonOutline, null, Modifier.size((size * .62f).dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** The account, at the top right: signed out it opens sign-in, signed in it opens the profile. */
@Composable internal fun ProfileButton(app: Autom8App, tag: String = "profile") {
    val user = remember(Library.changed.intValue) { Library.username(app) }
    val avatar = remember(Library.changed.intValue) { Library.avatar(app) }
    IconButton(onClick = { if (user == null) Library.account.value = true else { Library.sharing.value = null; Library.open.value = "@$user" } }, modifier = Modifier.testTag(tag).semantics { contentDescription = if (user == null) "Sign in" else "Profile" }) {
        Avatar(if (user == null) "" else avatar, user.orEmpty(), 30) }
}

/** A photo from the phone as a square JPEG small enough to send. */
private fun squared(app: Autom8App, uri: Uri): ByteArray? = runCatching {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    app.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1; while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 512) sample *= 2
    val full = app.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
    val side = minOf(full.width, full.height)
    val crop = android.graphics.Bitmap.createBitmap(full, (full.width - side) / 2, (full.height - side) / 2, side, side)
    val small = if (side > 512) android.graphics.Bitmap.createScaledBitmap(crop, 512, 512, true) else crop
    java.io.ByteArrayOutputStream().also { small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
}.getOrNull()

@Composable internal fun Busy() = Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) }
@Composable private fun Failed(text: String, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant); TextButton(onClick = onRetry) { Text("Try again") }
    }
}
@Composable private fun Thin() = HorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .6f))

/** Cards for a list of shared things, as used in the list, on a profile and under the account. */
@Composable private fun ItemRows(items: List<Library.Item>, showAuthor: Boolean = true, trailing: (@Composable (Library.Item) -> Unit)? = null, onOpen: (Library.Item) -> Unit = { Library.open.value = it.id }) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Library.changed.intValue   // installed marks follow what was just added
    RowGroup { items.forEachIndexed { i, it ->
        if (i > 0) RowDivider()
        val have = Library.installedVersion(context, it.id)
        Row(Modifier.fillMaxWidth().clickable { onOpen(it) }.padding(horizontal = 16.dp, vertical = 14.dp)) {
            IconBadge(itemIcon(it), if (it.risk >= 2) MaterialTheme.colorScheme.error else when (it.kind) { "addon" -> Accent.Lua; "theme", "icons" -> Accent.Logic; else -> Accent.Trigger }, 40)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(it.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (it.version.isNotBlank()) Text("  " + it.version, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = FontFamily.Monospace)
                }
                Text(listOfNotNull(if (showAuthor) "by ${it.author}" else null, "updated ${relativeTime(it.updated)}").joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val about = it.note.ifBlank { it.description }
                if (about.isNotBlank()) Text(about, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Tags(it, have)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (it.rating != null) { Stars(Math.round(it.rating).toInt(), 13); Text(" %.1f (%d)".format(it.rating, it.ratings), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    else Text("Not rated yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(listOfNotNull("${it.downloads} installed", size(it.size), if (it.versions > 1) "${it.versions} versions" else null).joinToString(" · ", prefix = "  ·  "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val inside = listOfNotNull(usesLabels(it).takeIf { u -> u.isNotEmpty() }?.let { u -> "Uses " + u.take(5).joinToString(", ") + (if (u.size > 5) " and more" else "") },
                    triggersText(it)?.let { t -> "Reacts to $t" })
                if (inside.isNotEmpty()) Text(inside.joinToString("\n"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            trailing?.let { t -> Spacer(Modifier.width(8.dp)); t(it) }
        }
    } }
}

/** The Library tab: search and browse what people shared. */
@Composable internal fun LibraryTab(modifier: Modifier, app: Autom8App) {
    var query by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf("new") }
    var device by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var again by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<Result<Library.Page>?>(null) }
    Library.showKind.value?.let { k -> LaunchedEffect(k) { kind = k; page = 1; Library.open.value = null; Library.showKind.value = null } }
    LaunchedEffect(query, kind, sort, device, page, again) {
        if (query.isNotEmpty()) delay(350)   // while typing
        result = null
        result = withContext(Dispatchers.IO) { runCatching { Library.items(app, query.trim(), kind, sort, page, device) } }
    }
    val account = Library.changed.intValue
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { runCatching { Library.check(app, now = true) } } }
    LaunchedEffect(account) { withContext(Dispatchers.IO) { runCatching { Library.checkInbox(app) } } }
    var shelves by remember { mutableStateOf<Result<Pair<List<Library.Shelf>, Int>>?>(null) }
    LaunchedEffect(kind, page, again) { if (kind == "collections") { shelves = null; shelves = withContext(Dispatchers.IO) { runCatching { Library.collections(app, page) } } } }
    val inbox = Library.inbox.value
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(LookState.margin, 10.dp, LookState.margin, 32.dp)) {
        // The parts of the page in the order the theme in use puts them. Updates are in the bell at the top.
        LookState.parts("library").forEach { part -> when (part) { "inbox" ->
        if (inbox.isNotEmpty()) item("inbox") {
            SectionHeader("Sent to this phone", Modifier.testTag("library_inbox"))
            RowGroup { inbox.forEachIndexed { i, e ->
                if (i > 0) RowDivider()
                ListRow(e.item.name, listOfNotNull(kindLabel(e.item), "sent ${relativeTime(e.at)}").joinToString(" · "), Icons.Outlined.PhoneAndroid, MaterialTheme.colorScheme.primary,
                    onClick = { Library.open.value = e.item.id }, trailing = { IconButton(onClick = { Thread { Library.dismiss(app, e.box) }.start(); Library.inbox.value = Library.inbox.value.filter { x -> x.box != e.box } }) { Icon(Icons.Outlined.Close, "Dismiss") } })
            } }
            Spacer(Modifier.height(14.dp))
        }
        "search" ->
        item("search") {
            OutlinedTextField(query, { query = it.take(60); page = 1 }, modifier = Modifier.fillMaxWidth().testTag("library_search"), singleLine = true, placeholder = { Text("Search the library") }, leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = if (query.isNotEmpty()) ({ IconButton(onClick = { query = ""; page = 1 }) { Icon(Icons.Outlined.Close, "Clear search") } }) else null)
            // One row: what, which device, in what order.
            Row(Modifier.padding(top = 8.dp).sideScroll(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DropFilter(listOf("" to "Everything", "automation" to "Automations", "addon" to "Add-ons", "theme" to "Themes", "icons" to "Icon packs", "collections" to "Collections"), kind, { kind = it; page = 1 }, title = "Show")
                if (kind != "collections") DropFilter(listOf("" to "Any device", "phone" to "Phone", "watch" to "Watch", "earbuds" to "Earbuds"), device, { device = it; page = 1 }, title = "Device")
                if (kind != "collections") DropFilter(listOf("new" to "Newest", "updated" to "Recently updated", "top" to "Top rated", "downloads" to "Most installed"), sort, { sort = it; page = 1 }, title = "Order")
            }
            Spacer(Modifier.height(10.dp))
        }
        "results" -> {
        val r = result
        val sh = shelves
        if (kind == "collections") when {
            sh == null -> item("busy") { Busy() }
            sh.isFailure -> item("failed") { Failed(sh.exceptionOrNull()?.message ?: "The library can't be reached right now.") { again++ } }
            sh.getOrThrow().first.isEmpty() -> item("none") { EmptyState(Icons.Outlined.CollectionsBookmark, "No collections yet", "Collections are sets of automations and add-ons that go well together. Make one on the website.") }
            else -> {
                val (list, pages) = sh.getOrThrow()
                item("shelves") { RowGroup { list.forEachIndexed { i, c ->
                    if (i > 0) RowDivider()
                    ListRow(c.title, listOfNotNull(if (c.featured) "Featured" else null, "${c.count} ${if (c.count == 1) "item" else "items"}", "by ${c.author}").joinToString(" · ") +
                        (c.description.takeIf { d -> d.isNotBlank() }?.let { d -> "\n" + d.take(120) } ?: c.preview.takeIf { p -> p.isNotEmpty() }?.let { p -> "\n" + p.joinToString(", ") } ?: ""),
                        Icons.Outlined.CollectionsBookmark, Accent.Logic, onClick = { Library.open.value = "#" + c.id })
                } } }
                if (pages > 1) item("pages") { Pager(page, pages) { page = it } }
            }
        } else when {
            r == null -> item("busy") { Busy() }
            r.isFailure -> item("failed") { Failed(r.exceptionOrNull()?.message ?: "The library can't be reached right now.") { again++ } }
            r.getOrThrow().items.isEmpty() -> item("none") { EmptyState(Icons.Outlined.LocalLibrary, if (query.isBlank()) "Nothing shared yet" else "Nothing matches", if (query.isBlank()) "Be the first to share something." else "Try a different search.") }
            else -> {
                val p = r.getOrThrow()
                item("list") { ItemRows(p.items) }
                if (p.pages > 1) item("pages") { Pager(p.page, p.pages) { page = it } }
            }
        }
        } } }
    }
}

/** A panel that starts closed: its name, and its content once opened. */
/** One collection: what is in it, each with the collection's note, and installing it all at once. */
@Composable private fun ShelfView(app: Autom8App, id: String, user: String?, onMessage: (String) -> Unit, onSignIn: () -> Unit) {
    var again by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val loaded by produceState<Result<Library.Shelf>?>(null, id, again) { value = withContext(Dispatchers.IO) { runCatching { Library.collection(app, id) } } }
    val r = loaded ?: run { Busy(); return }
    val c = r.getOrNull() ?: run { Failed(r.exceptionOrNull()?.message ?: "That couldn't be loaded.") { again++ }; return }
    Library.changed.intValue
    val missing = c.items.filter { Library.installedVersion(app, it.id) == null }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 4.dp, 16.dp, 32.dp)) {
        Text(c.title, style = MaterialTheme.typography.headlineSmall)
        Text(listOfNotNull("Collection", if (c.featured) "Featured" else null, "${c.items.size} ${if (c.items.size == 1) "item" else "items"}", "by ${c.author}").joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        if (c.description.isNotBlank()) Text(c.description, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 12.dp))
        Button(enabled = !busy && missing.isNotEmpty(), modifier = Modifier.padding(top = 14.dp).testTag("shelf_install"), onClick = {
            if (user == null) { onSignIn(); return@Button }
            busy = true
            scope.launch {
                val said = runCatching { withContext(Dispatchers.IO) {
                    val deps = missing.drop(1).map { i -> Library.Dep(i.id, i.name, i.kind, i.author, i.version, i.addonId, true) }
                    val file = Library.fetch(app, missing.first(), null, deps)
                    withContext(Dispatchers.Main) { dev.autom8.MainActivity.opened.value = Uri.fromFile(file) }; null as String?
                } }.getOrElse { e -> e.message ?: "That didn't work" }
                busy = false; said?.let(onMessage)
            }
        }) { Icon(Icons.Outlined.Download, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
            Text(if (user == null) "Sign in to install" else if (missing.isEmpty()) "All installed" else if (missing.size == c.items.size) "Install all" else "Install the ${missing.size} you don't have") }
        Spacer(Modifier.height(14.dp))
        ItemRows(c.items)
        TextButton(onClick = { web(app, c.url) }, modifier = Modifier.padding(top = 8.dp)) { Text("Open on the website") }
    }
}

@Composable private fun Fold(name: String, kind: String, note: String? = null, content: @Composable () -> Unit) {
    var shown by rememberSaveable(name, kind) { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = Square, color = MaterialTheme.colorScheme.surfaceContainerLow, border = rule()) {
        Column {
            Row(Modifier.fillMaxWidth().clickable { shown = !shown }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Icon(if (shown) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (shown) "Hide" else "Show", Modifier.padding(start = 6.dp))
            }
            if (shown) content()
        }
    }
}

/** Code as the block editor reads it, to look at: each step on a line, what is inside a step set in under it. */
@Composable private fun BlockOutline(blocks: List<dev.autom8.workflow.Block>, depth: Int) {
    if (depth > 12) return
    blocks.take(300).forEach { b ->
        val c = blockColor(b)
        Row(Modifier.fillMaxWidth().padding(start = (depth * 14).dp, top = 3.dp, bottom = 3.dp).border(1.dp, c.copy(alpha = .45f), Square).background(c.copy(alpha = .07f)).padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(blockIcon(b), null, tint = c, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(8.dp))
            Text(blockTitle(b) { t -> triggerLabel(t) }, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        b.children?.let { BlockOutline(it, depth + 1) }
        if (b.otherwise.isNotEmpty()) {
            Text("Otherwise", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = (depth * 14 + 10).dp, top = 2.dp, bottom = 2.dp))
            BlockOutline(b.otherwise, depth + 1)
        }
    }
    if (blocks.size > 300) Text("${blocks.size - 300} more", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = (depth * 14).dp, top = 4.dp))
}

/** Asks what is wrong and sends the report. */
@Composable private fun ReportDialog(what: String, onDismiss: () -> Unit, onSend: (String) -> Unit) {
    var reason by remember { mutableStateOf("") }
    AppDialog(onDismissRequest = onDismiss, title = { Text("Report $what") }, text = { OutlinedTextField(reason, { reason = it.take(300) }, label = { Text("Reason") }, minLines = 3, modifier = Modifier.fillMaxWidth().testTag("report_reason")) },
        confirmButton = { TextButton(enabled = reason.isNotBlank(), onClick = { onSend(reason.trim()) }) { Text("Send") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable private fun Pager(page: Int, pages: Int, onPage: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        TextButton(onClick = { onPage(page - 1) }, enabled = page > 1) { Text("Earlier") }
        Text("$page of $pages", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp))
        TextButton(onClick = { onPage(page + 1) }, enabled = page < pages) { Text("Later") }
    }
}

@Composable private fun Stars(rating: Int, size: Int = 18, onRate: ((Int) -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) { (1..5).forEach { n ->
        val icon = if (n <= rating) Icons.Filled.Star else Icons.Outlined.StarOutline
        val tint = if (n <= rating) Accent.Trigger else MaterialTheme.colorScheme.onSurfaceVariant
        if (onRate != null) IconButton(onClick = { onRate(n) }, modifier = Modifier.size((size + 18).dp)) { Icon(icon, "$n of 5", Modifier.size(size.dp), tint = tint) }
        else Icon(icon, null, Modifier.size(size.dp), tint = tint)
    } }
}

@Composable private fun Profile(app: Autom8App, name: String, user: String?, onMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var reporting by remember { mutableStateOf(false) }
    var blocking by remember { mutableStateOf(false) }
    var again by remember { mutableIntStateOf(0) }
    val loaded by produceState<Result<Library.Person>?>(null, name, again) { value = null; value = withContext(Dispatchers.IO) { runCatching { Library.person(app, name) } } }
    val r = loaded ?: run { Busy(); return }
    val p = r.getOrNull() ?: run { Failed(r.exceptionOrNull()?.message ?: "That couldn't be loaded.") { again++ }; return }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 4.dp, 16.dp, 32.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(p.avatar, p.username, 64); Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p.username, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).padding(end = 10.dp))
                    if (p.role == "owner" || p.role == "admin") StatusPill(if (p.role == "owner") "Owner" else "Admin", Accent.Logic)
                }
                Text("Joined ${relativeTime(p.joined)} · ${p.items.size} shared · ${p.downloads} installs", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
            }
        }
        if (user != null && user.equals(p.username, true)) OutlinedButton(onClick = { Library.account.value = true }, modifier = Modifier.padding(top = 12.dp).testTag("profile_edit"), shape = Square,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) { Icon(Icons.Outlined.Edit, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Edit profile") }
        else if (user != null) Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            TextButton(onClick = { blocking = true }, contentPadding = PaddingValues(0.dp), modifier = Modifier.testTag("profile_block")) { Text(if (p.blocked) "Unblock" else "Block") }
            TextButton(onClick = { reporting = true }, contentPadding = PaddingValues(0.dp), modifier = Modifier.testTag("profile_report")) { Text("Report user") }
        }
        if (p.blocked) Callout("You blocked ${p.username}, so their items and reviews are hidden from you.", Modifier.padding(top = 8.dp))
        if (p.bio.isNotBlank()) Text(p.bio, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 12.dp))
        SectionHeader("Shared")
        if (p.items.isEmpty()) Text("Nothing shared yet.", color = MaterialTheme.colorScheme.onSurfaceVariant) else ItemRows(p.items, showAuthor = false)
    }
    if (blocking) ConfirmDialog(if (p.blocked) "Unblock ${p.username}?" else "Block ${p.username}?",
        if (p.blocked) "Their items and reviews show again." else "Their items and reviews are hidden from you everywhere in the Library. They aren't told.",
        if (p.blocked) "Unblock" else "Block", onDismiss = { blocking = false }) { blocking = false
        scope.launch { onMessage(runCatching { withContext(Dispatchers.IO) { Library.block(app, p.username, !p.blocked) }; again++; if (p.blocked) "Unblocked" else "Blocked" }.getOrElse { e -> e.message ?: "That didn't work" }) } }
    if (reporting) ReportDialog(p.username, { reporting = false }) { reason -> reporting = false
        scope.launch { onMessage(runCatching { withContext(Dispatchers.IO) { Library.reportUser(app, p.username, reason) }; "Report sent" }.getOrElse { e -> e.message ?: "That didn't work" }) } }
}

@Composable private fun Detail(app: Autom8App, id: String, user: String?, onMessage: (String) -> Unit, onSignIn: () -> Unit) {
    val scope = rememberCoroutineScope()
    var again by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var reporting by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val loaded by produceState<Result<Library.Item>?>(null, id, again, user) { value = withContext(Dispatchers.IO) { runCatching { Library.item(app, id) } } }
    val r = loaded ?: run { Busy(); return }
    val it = r.getOrNull() ?: run { Failed(r.exceptionOrNull()?.message ?: "That couldn't be loaded.") { again++ }; return }
    fun act(reload: Boolean = false, work: suspend () -> String?) { busy = true; scope.launch { val said = runCatching { withContext(Dispatchers.IO) { work() } }.getOrElse { e -> e.message ?: "That didn't work" }; busy = false; said?.let(onMessage); if (reload) again++ } }
    var asking by remember { mutableStateOf<List<Library.Dep>?>(null) }
    val have = remember(it.id, Library.changed.intValue) { Library.installedVersion(app, it.id) }
    fun fetch(version: Int?, with: List<Library.Dep>) = act { val file = Library.fetch(app, it, version, with); withContext(Dispatchers.Main) { dev.autom8.MainActivity.opened.value = Uri.fromFile(file) }; null }
    fun install(version: Int? = null) {
        if (user == null) { onSignIn(); return }
        // What it needs that this phone doesn't have yet.
        val need = it.requires.filter { d -> d.available && if (d.addonId.isNotBlank()) dev.autom8.data.UserAddons.get(app.db, d.addonId) == null else app.db.automations().none { a -> a.name == d.name } }
        if (need.isEmpty()) fetch(version, emptyList()) else asking = need
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 4.dp, 16.dp, 32.dp)) {
        Text(it.name, style = MaterialTheme.typography.headlineSmall)
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text((if (it.version.isNotBlank()) "Version ${it.version} · " else "") + "by ", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(it.author, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { Library.open.value = "@" + it.author })
            Text(" · ${it.downloads} installed", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Stars(Math.round(it.rating ?: 0.0).toInt(), 16); Spacer(Modifier.width(8.dp))
            Text(rated(it) ?: "Not rated yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(" · updated ${relativeTime(it.updated)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box(Modifier.padding(top = 10.dp)) { Tags(it, have) }
        if (tooNew(it)) Callout("It needs Autom8 ${it.needsApp.ifBlank { "with add-on level ${it.api}" }} or newer. Update Autom8 first, in Settings.", Modifier.padding(top = 10.dp), icon = Icons.Outlined.SystemUpdate, color = MaterialTheme.colorScheme.error)
        if (it.description.isNotBlank()) Text(it.description, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 12.dp))

        // What an automatic read of the code found. The worst first.
        it.warnings.filter { w -> w.level == "high" }.forEach { w -> Callout(w.text, Modifier.padding(top = 10.dp), icon = Icons.Outlined.WarningAmber, color = MaterialTheme.colorScheme.error) }
        it.warnings.filter { w -> w.level == "medium" }.forEach { w -> Callout(w.text, Modifier.padding(top = 10.dp), icon = Icons.Outlined.Info, color = Accent.Trigger) }
        if (it.kind == "theme" || it.kind == "icons") Callout("${if (it.kind == "theme") "A theme" else "An icon pack"} holds no code: it only changes how Autom8 looks. Once installed, it's in Settings, under Appearance.", Modifier.padding(top = 10.dp), icon = libraryKindIcon(it.kind))
        else Callout(if (it.verified) "Checked by the Autom8 library team. It's still worth a look before you install." else "Shared by ${it.author}. Review the code before you install.", Modifier.padding(top = 10.dp), icon = if (it.verified) Icons.Outlined.VerifiedUser else Icons.Outlined.Shield)

        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(enabled = !busy, modifier = Modifier.testTag("library_install"), onClick = { install() }) {
                if (busy) { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) } else { Icon(Icons.Outlined.Download, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }
                Text(if (user == null) "Sign in to install" else if (have == null) "Install" else if (it.latest > have) "Update" else "Reinstall") }
            if (it.canRemove) OutlinedButton(onClick = { removing = true }, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Remove") }
            if (user != null && !it.mine) TextButton(onClick = { reporting = true }) { Text("Report") }
        }
        if (user != null) TextButton(onClick = { act { Library.send(app, it.id); "Sent. Open the Library tab on your other phone to install it." } }, enabled = !busy, modifier = Modifier.testTag("library_send")) {
            Icon(Icons.Outlined.PhoneAndroid, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Send to my other phone") }
        if (it.howto.isNotBlank()) {
            SectionHeader("How to use")
            Surface(Modifier.fillMaxWidth(), shape = Square, color = MaterialTheme.colorScheme.surfaceContainerLow, border = rule()) { Text(it.howto, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp)) }
        }
        if (it.mine) Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("Private"); Text("Only visible to you", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Switch(it.private, { on -> act(reload = true) { Library.edit(app, it.id, private = on); if (on) "Now private" else "Now public" } }, enabled = !busy)
        }

        val details = listOfNotNull("Made for" to it.devices.filter { d -> d in setOf("phone", "watch", "earbuds") }.joinToString(", ") { d -> deviceName(d) }.ifBlank { "Phone" },
            it.needsApp.takeIf { n -> n.isNotBlank() }?.let { n -> "Works with" to "Autom8 $n or newer" },
            "Updated" to relativeTime(it.updated), "First shared" to relativeTime(it.created), "Size" to size(it.size),
            (if (it.versions > 1) "Versions" to "${it.versions}" else null),
            listOfNotNull(if (it.pagesCount > 0) (if (it.pagesCount == 1) "1 page" else "${it.pagesCount} pages") else null, if (it.settingsCount > 0) (if (it.settingsCount == 1) "1 setting" else "${it.settingsCount} settings") else null,
                if (it.scriptsCount > 0) (if (it.scriptsCount == 1) "1 thing it does by itself" else "${it.scriptsCount} things it does by itself") else null).takeIf { x -> x.isNotEmpty() }?.let { x -> "Inside" to x.joinToString(", ") },
            if (it.needsCount > 0) "Needs" to (if (it.needsCount == 1) "1 other add-on" else "${it.needsCount} other add-ons") else null)
        SectionHeader("Details"); RowGroup { details.forEachIndexed { i, f -> if (i > 0) Thin(); ListRow(f.first, f.second) } }

        val facts = listOfNotNull(it.access.takeIf { a -> a.isNotEmpty() }?.let { a -> "Access it asks for" to a.joinToString { k -> AccessNames[k] ?: k } },
            usesLabels(it).takeIf { a -> a.isNotEmpty() }?.let { a -> "Uses" to a.joinToString() },
            it.triggers.distinct().takeIf { a -> a.isNotEmpty() }?.let { a -> (if (a.size == 1) "Trigger" else "Triggers") to a.joinToString { t -> triggerLabel(t) } }) +
            it.warnings.filter { w -> w.level == "info" }.map { w -> "Network" to w.text }
        if (facts.isNotEmpty()) { SectionHeader("What it uses"); RowGroup { facts.forEachIndexed { i, f -> if (i > 0) Thin(); ListRow(f.first, f.second) } } }

        if (it.requires.isNotEmpty()) {
            SectionHeader("Requires")
            RowGroup { it.requires.forEachIndexed { i, d ->
                if (i > 0) Thin()
                if (d.available) ListRow(d.name, listOfNotNull(kindName(d.kind), d.version.takeIf { v -> v.isNotBlank() }, "by ${d.author}").joinToString(" · "), onClick = { Library.open.value = d.id })
                else ListRow(d.name, "Not in the library")
            } }
        }
        if (it.usedBy.isNotEmpty()) {
            SectionHeader("Used by")
            RowGroup { it.usedBy.forEachIndexed { i, (id, name) -> if (i > 0) Thin(); ListRow(name, onClick = { Library.open.value = id }) } }
        }
        if (it.history.size > 1 || it.history.any { v -> v.notes.isNotBlank() }) {
            SectionHeader("Versions")
            RowGroup { it.history.forEachIndexed { i, v ->
                if (i > 0) Thin()
                ListRow((v.version.ifBlank { "Version ${v.n}" }) + (if (i == 0) " (newest)" else ""), listOf(relativeTime(v.created), size(v.size)).joinToString(" · ") + (if (v.notes.isNotBlank()) "\n" + v.notes else ""),
                    onClick = { install(v.n) }, trailing = if (it.mine && it.history.size > 1) ({ IconButton(onClick = { act(reload = true) { Library.removeVersion(app, it.id, v.n); "Version removed" } }) { Icon(Icons.Outlined.DeleteOutline, "Remove this version") } }) else ({ Icon(Icons.Outlined.Download, "Install this version", tint = MaterialTheme.colorScheme.onSurfaceVariant) }))
            } }
        }

        ReviewsSection(app, it, user, onMessage, onSignIn) { again++ }

        if (!it.private) {
            val open by produceState(0, it.id) { value = withContext(Dispatchers.IO) { runCatching { Library.openSuggestions(app, it.id) }.getOrDefault(0) } }
            SectionHeader("Suggested changes")
            RowGroup { ListRow(if (open == 0) "Suggest a change" else "$open waiting for ${if (it.mine) "your answer" else "the author"}",
                if (it.mine) "People can suggest changes to the code. Accepting one makes it a new version." else "Found a fix or an improvement? Suggest it to ${it.author} on the website.",
                Icons.Outlined.RateReview, Accent.Lua, onClick = { web(app, it.url + "#suggestions") }) }
        }

        if (it.sources.isNotEmpty()) {
            SectionHeader("Blocks")
            it.sources.forEach { (name, text, _) -> Fold(name, "blocks") {
                val blocks = remember(text) { runCatching { dev.autom8.workflow.Workflow.parse(text.take(60_000)) }.getOrDefault(emptyList()) }
                Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) { BlockOutline(blocks, 0) }
            } }
            SectionHeader("Code", action = "On the website", onAction = { web(app, it.url) })
            it.sources.forEach { (name, text, cut) -> Fold(name, "code", size(text.length.toLong())) {
                val part = text.take(24_000)
                val colored = remember(part) { if (name.endsWith(".json")) androidx.compose.ui.text.AnnotatedString(part) else runCatching { LuaHighlight.highlight(part) }.getOrDefault(androidx.compose.ui.text.AnnotatedString(part)) }
                Text(colored, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp, softWrap = false, modifier = Modifier.horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 14.dp))
                if (cut || part.length < text.length) Text("The rest is on the website.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, bottom = 12.dp))
            } }
        }
    }
    if (reporting) ReportDialog(it.name, { reporting = false }) { reason -> reporting = false; act { Library.report(app, it.id, reason); "Report sent" } }
    asking?.let { need ->
        AppDialog(onDismissRequest = { asking = null }, title = { Text("Install what it needs?") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("${it.name} requires:")
                need.forEach { d -> Text("${d.name}  ·  by ${d.author}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium) }
            }
        }, confirmButton = { TextButton(onClick = { asking = null; fetch(null, need) }, modifier = Modifier.testTag("deps_all")) { Text(if (need.size == 1) "Install both" else "Install all") } },
            dismissButton = { TextButton(onClick = { asking = null; fetch(null, emptyList()) }, modifier = Modifier.testTag("deps_skip")) { Text("Only this") } })
    }
    if (removing) ConfirmDialog("Remove ${it.name}?", "This removes it from the library, including all versions and reviews.", "Remove", onDismiss = { removing = false }) {
        removing = false; act { Library.remove(app, it.id); withContext(Dispatchers.Main) { Library.open.value = null }; "Removed from the library" } }
}

@Composable private fun ReviewsSection(app: Autom8App, it: Library.Item, user: String?, onMessage: (String) -> Unit, onSignIn: () -> Unit, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    var page by remember(it.id) { mutableIntStateOf(1) }
    var again by remember { mutableIntStateOf(0) }
    var writing by remember { mutableStateOf(false) }
    var reporting by remember { mutableStateOf<String?>(null) }
    val loaded by produceState<Result<Library.Reviews>?>(null, it.id, page, again, user) { value = withContext(Dispatchers.IO) { runCatching { Library.reviews(app, it.id, page) } } }
    fun act(work: () -> Unit, said: String) { scope.launch { runCatching { withContext(Dispatchers.IO) { work() } }.onSuccess { onMessage(said); again++; onChanged() }.onFailure { e -> onMessage(e.message ?: "That didn't work") } } }
    SectionHeader("Reviews", action = if (it.mine) null else if (it.myReview != null) "Edit review" else "Write a review", onAction = { if (user == null) onSignIn() else writing = true })
    val rs = loaded?.getOrNull()
    when {
        loaded == null -> Busy()
        rs == null -> Text(loaded?.exceptionOrNull()?.message ?: "Reviews couldn't be loaded.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        rs.reviews.isEmpty() -> Text("No reviews yet.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
        else -> {
            RowGroup { rs.reviews.forEachIndexed { i, r ->
                if (i > 0) Thin()
                Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Avatar(r.avatar, r.user, 22); Spacer(Modifier.width(8.dp))
                        Text(r.user, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { Library.open.value = "@" + r.user }.padding(end = 8.dp))
                        Stars(r.rating, 14); Spacer(Modifier.weight(1f))
                        Text(relativeTime(r.created), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (r.mine || r.canRemove) IconButton(onClick = { act({ Library.removeReview(app, it.id, if (r.mine) null else r.user) }, "Review removed") }, modifier = Modifier.size(36.dp)) { Icon(Icons.Outlined.DeleteOutline, "Remove this review", Modifier.size(18.dp)) }
                        else if (user != null) IconButton(onClick = { reporting = r.user }, modifier = Modifier.size(36.dp)) { Icon(Icons.Outlined.Flag, "Report this review", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                        else Spacer(Modifier.width(10.dp))
                    }
                    if (r.text.isNotBlank()) Text(r.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp, end = 10.dp))
                }
            } }
            if (rs.pages > 1) Pager(rs.page, rs.pages) { page = it }
        }
    }
    reporting?.let { who -> ReportDialog("$who's review", { reporting = null }) { reason -> reporting = null
        scope.launch { onMessage(runCatching { withContext(Dispatchers.IO) { Library.reportReview(app, it.id, who, reason) }; "Report sent" }.getOrElse { e -> e.message ?: "That didn't work" }) } } }
    if (writing) {
        var rating by remember { mutableIntStateOf(it.myReview?.first ?: 0) }
        var text by remember { mutableStateOf(it.myReview?.second ?: "") }
        AppDialog(onDismissRequest = { writing = false }, title = { Text("Your review") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Stars(rating, 26) { rating = it }
                OutlinedTextField(text, { text = it.take(1000) }, label = { Text("Review (optional)") }, minLines = 3, modifier = Modifier.fillMaxWidth().testTag("review_text"))
            }
        }, confirmButton = { TextButton(enabled = rating in 1..5, onClick = { writing = false; act({ Library.review(app, it.id, rating, text.trim()) }, "Review saved") }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { writing = false }) { Text("Cancel") } })
    }
}

@Composable private fun ShareForm(app: Autom8App, s: Library.Share, onMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var title by remember(s) { mutableStateOf(s.name) }
    var description by remember(s) { mutableStateOf(s.description) }
    var private by remember(s) { mutableStateOf(false) }
    var target by remember(s) { mutableStateOf("") }      // "" = something new, otherwise the id of the item this becomes a new version of
    var notes by remember(s) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val mine by produceState<List<Library.Item>>(emptyList(), s) { value = withContext(Dispatchers.IO) { runCatching { Library.mine(app).items.filter { (it.kind == "addon") == s.addon } }.getOrDefault(emptyList()) } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 8.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text((if (s.addon) "Add-on" else "Automation") + " · " + size(s.bytes.size.toLong()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (mine.isNotEmpty()) Choice("Share as", target, listOf("" to "Something new") + mine.map { it.id to "A new version of ${it.name}" }) { target = it; error = null }
        if (target.isEmpty()) {
            OutlinedTextField(title, { title = it.take(100) }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("share_title"))
            OutlinedTextField(description, { description = it.take(400) }, label = { Text("What it does") }, minLines = 3, modifier = Modifier.fillMaxWidth().testTag("share_description"))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("Private"); Text("Only visible to you", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Switch(private, { private = it }, modifier = Modifier.testTag("share_private"))
            }
        } else OutlinedTextField(notes, { notes = it.take(400) }, label = { Text("What changed") }, minLines = 2, modifier = Modifier.fillMaxWidth().testTag("share_notes"))
        if (!private || target.isNotEmpty()) Callout("Anyone can view and install this. Remove personal details from the code first.", icon = Icons.Outlined.Public)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(enabled = !busy && (target.isNotEmpty() || title.isNotBlank()), modifier = Modifier.testTag("share_send"), onClick = {
            busy = true; error = null
            scope.launch { val r = withContext(Dispatchers.IO) { runCatching { if (target.isEmpty()) Library.share(app, s, title.trim(), description.trim(), private) else Library.update(app, target, s, notes.trim()) } }; busy = false
                r.onSuccess { Library.sharing.value = null; Library.open.value = it.id; onMessage(if (target.isEmpty()) "Shared to the library" else "New version shared") }.onFailure { error = it.message ?: "That didn't work" } }
        }) { if (busy) { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }; Text(if (target.isEmpty()) "Share" else "Share the new version") }
    }
}

@Composable private fun Secret(value: String, label: String, tag: String, help: String? = null, onChange: (String) -> Unit) { val pwHidden = rememberHidden()
    OutlinedTextField(value, { onChange(it.take(200)) }, label = { Text(label) }, singleLine = true, visualTransformation = pwHidden.mask, trailingIcon = { Eye(pwHidden) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth().testTag(tag), supportingText = help?.let { { Text(it) } }) }
@Composable private fun CodeField(value: String, onChange: (String) -> Unit) =
    OutlinedTextField(value, { onChange(it.filter(Char::isDigit).take(6)) }, label = { Text("6-digit code") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth().testTag("account_code"))

@Composable private fun Account(app: Autom8App, user: String?, onMessage: (String) -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun run(done: () -> Unit = {}, failed: (Throwable) -> Boolean = { false }, work: () -> Unit) { busy = true; error = null
        scope.launch { val r = withContext(Dispatchers.IO) { runCatching(work) }; busy = false; r.onSuccess { done() }.onFailure { if (!failed(it)) error = it.message ?: "That didn't work" } } }
    @Composable fun Go(label: String, enabled: Boolean, tag: String = "account_go", onClick: () -> Unit) = Button(enabled = !busy && enabled, modifier = Modifier.testTag(tag), onClick = onClick) {
        if (busy) { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }; Text(label) }
    val config by produceState<Library.Config?>(null) { value = withContext(Dispatchers.IO) { runCatching { Library.config(app) }.getOrNull() } }

    if (user == null) {
        // "in": sign in. "new": make an account. "code": the emailed code that finishes a new account. "forgot" then "reset": a new password by emailed code.
        var mode by rememberSaveable { mutableStateOf("in") }
        var name by rememberSaveable { mutableStateOf("") }
        var email by rememberSaveable { mutableStateOf("") }
        var sentTo by rememberSaveable { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        var again by remember { mutableStateOf("") }
        var code by remember { mutableStateOf("") }
        var accepted by rememberSaveable { mutableStateOf(false) }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 8.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (mode == "in" || mode == "new") SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(mode == "in", { mode = "in"; error = null }, segShape(0, 2)) { Text("Sign in") }
                SegmentedButton(mode == "new", { mode = "new"; error = null }, segShape(1, 2)) { Text("New account") }
            }
            when (mode) {
                "in" -> {
                    OutlinedTextField(name, { name = it.take(254) }, label = { Text("Username or email") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("account_name"))
                    Secret(password, "Password", "account_password") { password = it }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Go("Sign in", name.isNotBlank() && password.isNotEmpty()) {
                        run({ password = ""; onMessage("Signed in"); onDone() }, failed = { e -> ((e as? Library.Refused)?.pending)?.let { p -> name = p; sentTo = "your email"; mode = "code"; true } ?: false }) { Library.signIn(app, name, password) } }
                    TextButton(onClick = { mode = "forgot"; error = null }) { Text("Forgot password?") }
                    if (config?.google == true) OutlinedButton(onClick = { web(app, "${Library.SITE}/auth/google?app=1") }) { Text("Continue with Google") }
                }
                "new" -> {
                    OutlinedTextField(name, { name = it.take(20) }, label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("account_name"), supportingText = { Text("3 to 20 letters, numbers or underscores") })
                    OutlinedTextField(email, { email = it.take(254) }, label = { Text("Email") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth().testTag("account_email"), supportingText = { Text("We'll email you a code to confirm it") })
                    Secret(password, "Password", "account_password", "At least 10 characters") { password = it }
                    Secret(again, "Password again", "account_again") { again = it }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(accepted, { accepted = it }, modifier = Modifier.testTag("account_accept"))
                        Text("I agree to the Terms and Conditions and the Privacy Policy", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).clickable { accepted = !accepted })
                    }
                    Row { TextButton(onClick = { web(app, config?.terms ?: "${Library.SITE}/terms") }) { Text("Terms and Conditions") }; TextButton(onClick = { web(app, config?.privacy ?: "${Library.SITE}/privacy") }) { Text("Privacy Policy") } }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Go("Create account", name.isNotBlank() && email.isNotBlank() && password.isNotEmpty() && accepted) {
                        if (password != again) error = "The two passwords are not the same." else { var shown = ""; run({ sentTo = shown; code = ""; mode = "code" }) { shown = Library.signUp(app, name, email, password, accepted) } } }
                    if (config?.google == true) OutlinedButton(onClick = { web(app, "${Library.SITE}/auth/google?app=1") }) { Text("Continue with Google") }
                }
                "code" -> {
                    Text("Enter the 6-digit code sent to $sentTo.", style = MaterialTheme.typography.bodyMedium)
                    CodeField(code) { code = it }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Go("Verify", code.length == 6) { run({ password = ""; again = ""; onMessage("Account ready"); onDone() }) { Library.verify(app, name, code) } }
                    Row { TextButton(enabled = !busy, onClick = { run({ onMessage("Sent again") }) { Library.resend(app, name) } }) { Text("Resend code") }; TextButton(onClick = { mode = "in"; error = null }) { Text("Back") } }
                }
                "forgot" -> {
                    Text("Enter your account email and we'll send you a reset code.", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(email, { email = it.take(254) }, label = { Text("Email") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth().testTag("account_email"))
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Go("Send code", email.isNotBlank()) { run({ code = ""; password = ""; mode = "reset" }) { Library.forgot(app, email) } }
                    TextButton(onClick = { mode = "in"; error = null }) { Text("Back") }
                }
                else -> {
                    Text("Enter the code and choose a new password.", style = MaterialTheme.typography.bodyMedium)
                    CodeField(code) { code = it }
                    Secret(password, "New password", "account_password", "At least 10 characters") { password = it }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Go("Reset password", code.length == 6 && password.isNotEmpty()) { run({ password = ""; mode = "in"; onMessage("Password changed") }) { Library.reset(app, email, code, password) } }
                    TextButton(onClick = { mode = "in"; error = null }) { Text("Back") }
                }
            }
        }
        return
    }

    var again by remember { mutableIntStateOf(0) }
    var deleting by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Library.Item?>(null) }
    var emailing by remember { mutableStateOf(false) }
    var passwording by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) run({ again++ }) { Library.setAvatar(app, squared(app, uri) ?: throw Library.Refused("That image couldn't be read.", 0)) } }
    val mine by produceState<Result<Library.Mine>?>(null, again, user) { value = withContext(Dispatchers.IO) { runCatching { Library.mine(app) } } }
    val m = mine?.getOrNull()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp)) {
        item("who") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(m?.avatar ?: Library.avatar(app), user, 64); Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(user, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).padding(end = 10.dp))
                        if (m != null && m.role != "user") StatusPill(if (m.role == "owner") "Owner" else "Admin", Accent.Logic)
                    }
                    Row {
                        TextButton(enabled = !busy, onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, contentPadding = PaddingValues(0.dp), modifier = Modifier.testTag("avatar_change")) { Text("Change photo") }
                        if (!(m?.avatar ?: "").isBlank()) TextButton(enabled = !busy, onClick = { run({ again++ }) { Library.removeAvatar(app) } }, modifier = Modifier.padding(start = 12.dp)) { Text("Remove") }
                    }
                }
            }
            m?.let { Text("${it.items.size} of ${it.maxItems} items · ${size(it.bytes)} of ${size(it.maxBytes)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp)) }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            if (m != null && !m.emailVerified) Callout("Verify your email to share and review.", Modifier.padding(top = 12.dp), action = if (m.email.isBlank()) "Add email" else "Verify", onAction = { emailing = true })
            if (m != null) {
                var bio by remember(m.bio) { mutableStateOf(m.bio) }
                SectionHeader("Profile", action = "View", onAction = { onDone(); Library.sharing.value = null; Library.open.value = "@$user" })
                OutlinedTextField(bio, { bio = it.take(300) }, label = { Text("Bio") }, minLines = 2, modifier = Modifier.fillMaxWidth(),
                    trailingIcon = if (bio != m.bio) ({ IconButton(onClick = { run({ again++; onMessage("Saved") }) { Library.setBio(app, bio.trim()) } }) { Icon(Icons.Outlined.Check, "Save") } }) else null)
                RowGroup(Modifier.padding(top = 10.dp)) {
                    ListRow("Email", if (m.email.isBlank()) "Not set" else m.email + if (m.emailVerified) "" else " · Not verified", Icons.Outlined.MailOutline, Accent.Messages, onClick = { emailing = true }); RowDivider()
                    ListRow("Password", "Change password", Icons.Outlined.Lock, Accent.Device, onClick = { passwording = true })
                }
            }
            SectionHeader("Your uploads")
        }
        when {
            mine == null -> item("busy") { Busy() }
            m == null -> item("failed") { Failed(mine?.exceptionOrNull()?.message ?: "That couldn't be loaded.") { again++ } }
            m.items.isEmpty() -> item("none") { Text("You haven't shared anything yet.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp)) }
            else -> item("items") { ItemRows(m.items, showAuthor = false, trailing = { it -> IconButton(onClick = { removing = it }) { Icon(Icons.Outlined.DeleteOutline, "Remove ${it.name}") } }) { onDone(); Library.sharing.value = null; Library.open.value = it.id } }
        }
        item("out") {
            Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(enabled = !busy, onClick = { run({ onMessage("Signed out"); onDone() }) { Library.signOut(app) } }, modifier = Modifier.testTag("account_out")) { Text("Sign out") }
                TextButton(enabled = !busy, onClick = { deleting = true }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Delete account") }
            }
        }
    }
    removing?.let { it -> ConfirmDialog("Remove ${it.name}?", "This removes it from the library, including all versions and reviews.", "Remove", onDismiss = { removing = null }) { removing = null; run({ again++; onMessage("Removed from the library") }) { Library.remove(app, it.id) } } }
    if (emailing) {
        var email by remember { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        var code by remember { mutableStateOf("") }
        var sentTo by remember { mutableStateOf<String?>(null) }
        var wrong by remember { mutableStateOf<String?>(null) }
        fun step(done: () -> Unit, work: () -> Unit) { wrong = null; scope.launch { runCatching { withContext(Dispatchers.IO) { work() } }.onSuccess { done() }.onFailure { wrong = it.message ?: "That didn't work" } } }
        AppDialog(onDismissRequest = { emailing = false }, title = { Text(if (sentTo == null) "Email" else "Verify email") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (sentTo == null) {
                    OutlinedTextField(email, { email = it.take(254) }, label = { Text("Email") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.testTag("account_email"))
                    Secret(password, "Password", "account_password") { password = it }
                } else { Text("Enter the 6-digit code sent to $sentTo."); CodeField(code) { code = it } }
                wrong?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = {
            if (sentTo == null) TextButton(enabled = email.isNotBlank(), onClick = { var shown = ""; step({ sentTo = shown }) { shown = Library.setEmail(app, email, password) } }) { Text("Send code") }
            else TextButton(enabled = code.length == 6, onClick = { step({ emailing = false; again++; onMessage("Email verified") }) { Library.confirmEmail(app, code) } }) { Text("Verify") }
        }, dismissButton = { TextButton(onClick = { emailing = false }) { Text("Cancel") } })
    }
    if (passwording) {
        var current by remember { mutableStateOf("") }
        var next by remember { mutableStateOf("") }
        var wrong by remember { mutableStateOf<String?>(null) }
        AppDialog(onDismissRequest = { passwording = false }, title = { Text("Change password") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Secret(current, "Current password", "password_current") { current = it }
                Secret(next, "New password", "password_new", "At least 10 characters") { next = it }
                wrong?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = { TextButton(enabled = current.isNotEmpty() && next.isNotEmpty(), onClick = { wrong = null
            scope.launch { runCatching { withContext(Dispatchers.IO) { Library.setPassword(app, current, next) } }.onSuccess { passwording = false; onMessage("Password changed") }.onFailure { wrong = it.message ?: "That didn't work" } } }) { Text("Change") } },
            dismissButton = { TextButton(onClick = { passwording = false }) { Text("Cancel") } })
    }
    if (deleting) {
        var typed by remember { mutableStateOf("") }
        AppDialog(onDismissRequest = { deleting = false }, title = { Text("Delete account?") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("This permanently deletes your account, your uploads and your reviews. Type your username to confirm.")
                OutlinedTextField(typed, { typed = it }, label = { Text("Username") }, singleLine = true)
            }
        }, confirmButton = { TextButton(enabled = typed.trim().equals(user, true), onClick = { deleting = false; run({ onMessage("Account deleted"); onDone() }) { Library.deleteAccount(app, typed.trim()) } }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } })
    }
}
