@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package dev.autom8.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.media.MediaPlayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.ai.ModelFiles
import dev.autom8.data.Asset
import dev.autom8.speech.VoiceClone
import kotlinx.coroutines.*

internal fun kindIcon(kind: String): ImageVector = when (kind) { "image" -> Icons.Outlined.Image; "audio" -> Icons.Outlined.MusicNote; "video" -> Icons.Outlined.Movie; "text" -> Icons.Outlined.Description; "document" -> Icons.Outlined.PictureAsPdf; else -> Icons.Outlined.InsertDriveFile }
internal fun kindColor(kind: String): Color = when (kind) { "image" -> Accent.Device; "audio" -> Accent.Speech; "video" -> Accent.Loop; "text" -> Accent.Variable; "document" -> Accent.Trigger; else -> Accent.Note }
internal fun sizeLabel(bytes: Long) = when { bytes < 1024 -> "$bytes B"; bytes < 1_048_576 -> "${bytes / 1024} KB"; else -> "%.1f MB".format(bytes / 1_048_576.0) }

/** What each kind of asset is good for, with a ready-to-use snippet. */
internal fun assetIdeas(a: Asset): List<Pair<String, String>> {
    val r = "assets.${a.name}"
    return when (a.kind) {
        "audio" -> listOf("Play it as an alert" to "audio.play({asset = $r})", "Clone the voice for speech" to "tts.cloneVoice({asset = $r, name = \"${a.name}\"})", "Send it to an app" to "apps.share({asset = $r, app = apps.WhatsApp})")
        "image" -> listOf("Show it in a notification" to "notifications.post({title = \"Look\", message = \"…\", image = $r})", "Set it as wallpaper" to "system.setWallpaper({image = $r, screen = system.Screen.Home})",
            "Ask AI about it" to "ai.chat({profile = ai.profiles.Claude, messages = {{role = \"user\", content = \"Describe this\"}}, images = {$r}})", "Send it to a chat" to "apps.share({asset = $r, app = apps.WhatsApp})")
        "text" -> listOf("Use as an AI persona or prompt" to "assistant.reply({profile = ai.profiles.LocalSmall, scope = memory.Scope.Automation, instruction = assets.read($r)})",
            "Load a JSON list or settings" to "local data = json.decode(assets.read($r))", "Pick a random line" to "local lines = {}\nfor l in assets.read($r):gmatch(\"[^\\n]+\") do lines[#lines + 1] = l end\nlog.info(lines[math.random(#lines)])")
        "video" -> listOf("Send it to an app" to "apps.share({asset = $r})", "Play its sound" to "audio.play({asset = $r})")
        else -> listOf("Upload it to a web service" to "http.request({endpoint = endpoints.MyEndpoint, file = $r})", "Send it to an app" to "apps.share({asset = $r})")
    }
}

@Composable internal fun AssetsTab(modifier: Modifier, app: Autom8App, onMessage: (String) -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    var kind by rememberSaveable { mutableStateOf("all") }
    var query by rememberSaveable { mutableStateOf("") }
    var sort by remember { mutableStateOf(app.db.get("settings", "assets.sort") as? String ?: "name") }
    var collapsed by remember { mutableStateOf((app.db.get("settings", "assets.collapsed") as? List<*>).orEmpty().map { it.toString() }.toSet()) }
    var open by remember { mutableStateOf<Asset?>(null) }
    var cloning by remember { mutableStateOf<Asset?>(null) }
    var moving by remember { mutableStateOf<Asset?>(null) }
    var renaming by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val assets = remember(tick) { app.assets.all() }
    val folders = remember(assets) { assets.map { it.folder }.filter { it.isNotEmpty() }.distinct().sortedBy { it.lowercase() } }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val results = withContext(Dispatchers.IO) { uris.map { runCatching { app.assets.import(it) } } }
            app.refreshRegistry(); busy = false; tick++
            val failed = results.count { it.isFailure }
            onMessage(if (failed == 0) "Imported ${results.size} asset${if (results.size == 1) "" else "s"}" else results.firstNotNullOf { it.exceptionOrNull() }.message ?: "Import failed")
        }
    }
    val kinds = listOf("all" to "All", "image" to "Images", "audio" to "Sounds", "text" to "Text", "video" to "Video", "document" to "Documents", "file" to "Other").filter { (k, _) -> k == "all" || assets.any { it.kind == k } }
    val shown = assets.filter { (kind == "all" || it.kind == kind) && (query.isBlank() || it.name.contains(query.trim(), true) || it.fileName.contains(query.trim(), true) || it.description.contains(query.trim(), true)) }.let { list ->
        when (sort) { "newest" -> list.sortedByDescending { it.created }; "largest" -> list.sortedByDescending { it.size }; "kind" -> list.sortedWith(compareBy({ it.kind }, { it.name.lowercase() })); else -> list }
    }
    // Folders first (A–Z), then whatever isn't in one.
    val sections = shown.groupBy { it.folder }.toSortedMap(compareBy<String> { it.isEmpty() }.thenBy { it.lowercase() })
    val unfiled = assets.filter { it.folder.isEmpty() }
    LazyVerticalGrid(GridCells.Adaptive(150.dp), modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 32.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(key = "head", span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (assets.size < 4) Callout("Import sounds, images, text, video and documents; they are linked where they are in phone storage, not copied. Then use them in automations as assets.Name: play sounds, show pictures, clone voices, give AI a persona, share files and more.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(onClick = { import.launch(arrayOf("*/*")) }, enabled = !busy) { if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Icon(Icons.Outlined.FileUpload, null); Spacer(Modifier.width(6.dp)); Text("Import files") }
                    OutlinedButton(onClick = { cloning = Asset("", "", "audio", "", 0, "", 0) }) { Icon(Icons.Outlined.RecordVoiceOver, null); Spacer(Modifier.width(6.dp)); Text("Clone a voice") }
                    Spacer(Modifier.weight(1f))
                    if (assets.size > 1) AssetSort(sort) { sort = it; app.db.set("settings", "assets.sort", it) }
                }
                if (assets.size >= 6) OutlinedTextField(query, { query = it }, placeholder = { Text("Search assets") }, leadingIcon = { Icon(Icons.Outlined.Search, null) }, singleLine = true, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth(),
                    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear search") } })
                if (kinds.size > 2) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { kinds.forEach { (k, l) -> FilterChip(kind == k, { kind = k }, label = { Text(l) }) } }
                // Only offered while it would help: a pile of loose files of more than one kind.
                if (folders.isEmpty() && unfiled.size >= 6 && unfiled.map { it.kind }.distinct().size > 1) Callout("Tidy these into folders by type: Images, Sounds, Text and so on. Scripts keep working; assets.Name doesn't change.", icon = Icons.Outlined.CreateNewFolder, action = "Sort into folders") {
                    unfiled.forEach { app.assets.move(it.id, kindFolder(it.kind)) }; tick++; onMessage("Sorted ${unfiled.size} assets into folders")
                }
            }
        }
        if (assets.isEmpty()) item(key = "empty", span = { GridItemSpan(maxLineSpan) }) { EmptyState(Icons.Outlined.PermMedia, "No assets yet", "Import a sound to play when your charger connects, a picture for notifications, or a text file with an AI persona.") }
        else if (shown.isEmpty()) item(key = "nomatch", span = { GridItemSpan(maxLineSpan) }) { EmptyState(Icons.Outlined.SearchOff, "Nothing matches", "Try another name or type.") }
        sections.forEach { (folder, members) ->
            val hidden = folder in collapsed && query.isBlank()
            if (folders.isNotEmpty()) item(key = "folder:$folder", span = { GridItemSpan(maxLineSpan) }) {
                FolderHeader(folder, members, hidden, Modifier.animateItem(),
                    onToggle = { collapsed = if (folder in collapsed) collapsed - folder else collapsed + folder; app.db.set("settings", "assets.collapsed", collapsed.toList()) },
                    onRename = { renaming = folder })
            }
            if (!hidden) items(members, key = { it.id }) { a -> AssetTile(app, a, Modifier.animateItem(), onOpen = { open = a }, onClone = { cloning = a }, onMove = { moving = a }, onDeleted = { app.assets.delete(a.id); app.refreshRegistry(); tick++ }, onMessage = onMessage) }
        }
    }
    open?.let { a -> AssetSheet(app, a, onDismiss = { open = null; tick++ }, onClone = { open = null; cloning = a }, onMessage = onMessage) }
    cloning?.let { a -> VoiceCloneSheet(app, a.takeIf { it.id.isNotEmpty() }, onDismiss = { cloning = null; tick++ }, onMessage = onMessage) }
    moving?.let { a ->
        GroupPicker(folders, a.folder, onDismiss = { moving = null }, noun = "folder", about = "Folders keep the Assets page tidy. Moving an asset doesn't change its name, so scripts that use assets.${a.name} keep working.", example = "e.g. Sounds, Wallpapers, Personas") { f -> app.assets.move(a.id, f); moving = null; tick++ }
    }
    renaming?.let { f ->
        var text by remember(f) { mutableStateOf(f) }
        AppDialog(onDismissRequest = { renaming = null }, icon = { Icon(Icons.Outlined.Folder, null) }, title = { Text("Rename folder") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { OutlinedTextField(text, { text = it.take(40) }, singleLine = true, label = { Text("Folder name") }); Text("Leave it empty to take these assets out of the folder. Nothing is deleted.", style = MaterialTheme.typography.bodySmall) } },
            confirmButton = { TextButton(onClick = { app.assets.renameFolder(f, text); if (f in collapsed) { collapsed = collapsed - f + listOfNotNull(text.trim().takeIf { it.isNotEmpty() }); app.db.set("settings", "assets.collapsed", collapsed.toList()) }; renaming = null; tick++ }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } })
    }
}

private fun kindFolder(kind: String) = when (kind) { "image" -> "Images"; "audio" -> "Sounds"; "video" -> "Videos"; "text" -> "Text"; "document" -> "Documents"; else -> "Other files" }

@Composable private fun AssetSort(sort: String, onSort: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilledTonalIconButton(onClick = { open = true }) { Icon(Icons.Outlined.Sort, "Sort assets") }
        AppMenu(open, { open = false }) {
            listOf(Triple("name", "Name", Icons.Outlined.SortByAlpha), Triple("newest", "Newest first", Icons.Outlined.Schedule), Triple("largest", "Largest first", Icons.Outlined.Storage), Triple("kind", "Type", Icons.Outlined.Category)).forEach { (id, l, i) ->
                AppMenuItem(l, i, onClick = { onSort(id); open = false }, selected = sort == id) }
        }
    }
}

/** A folder's name, how much is in it, and a chevron to fold it away. "" is everything not in a folder. */
@Composable private fun FolderHeader(folder: String, members: List<Asset>, collapsed: Boolean, modifier: Modifier, onToggle: () -> Unit, onRename: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val rotation by androidx.compose.animation.core.animateFloatAsState(if (collapsed) -90f else 0f, label = "chevron")
    Row(modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).combinedClickable(onClick = onToggle, onLongClick = { if (folder.isNotEmpty()) menu = true }).padding(top = 8.dp, bottom = 2.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.ExpandMore, if (collapsed) "Expand ${folder.ifEmpty { "Not in a folder" }}" else "Collapse ${folder.ifEmpty { "Not in a folder" }}", Modifier.size(20.dp).graphicsLayer { rotationZ = rotation }, tint = MaterialTheme.colorScheme.primary)
        Icon(if (folder.isEmpty()) Icons.Outlined.Inbox else Icons.Outlined.Folder, null, Modifier.padding(start = 6.dp).size(18.dp), tint = MaterialTheme.colorScheme.primary)
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(folder.ifEmpty { "Not in a folder" }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp).weight(1f, fill = false))
            Text("  ${members.size} · ${sizeLabel(members.sumOf { it.size })}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        if (folder.isNotEmpty()) Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.size(36.dp)) { Icon(Icons.Outlined.MoreVert, "Options for folder $folder", Modifier.size(20.dp)) }
            ActionMenu(menu, { menu = false }, listOf(MenuAction("Rename or remove folder", Icons.Outlined.DriveFileRenameOutline, onClick = onRename)))
        }
    }
}

@Composable private fun Thumbnail(app: Autom8App, a: Asset, modifier: Modifier, size: Int = 320) {
    val bitmap by produceState<ImageBitmap?>(null, a.id) {
        if (a.kind == "image") value = withContext(Dispatchers.IO) {
            runCatching {
                val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }; app.assets.bitmap(a, o)
                var s = 1; while (maxOf(o.outWidth, o.outHeight) / s > size) s *= 2
                app.assets.bitmap(a, android.graphics.BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(modifier.background(kindColor(a.kind).copy(alpha = .14f)), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it, a.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } ?: Icon(kindIcon(a.kind), null, Modifier.size(40.dp), tint = kindColor(a.kind))
    }
}

@Composable private fun AssetTile(app: Autom8App, a: Asset, modifier: Modifier, onOpen: () -> Unit, onClone: () -> Unit, onMove: () -> Unit, onDeleted: () -> Unit, onMessage: (String) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    Box(modifier) {
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth().pressScale().clip(MaterialTheme.shapes.medium)
            .combinedClickable(onClick = onOpen, onLongClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); menu = true })) {
            Column {
                Thumbnail(app, a, Modifier.fillMaxWidth().aspectRatio(1.4f))
                Column(Modifier.padding(10.dp)) {
                    Text(a.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${a.label} · ${sizeLabel(a.size)}${if (a.linked) " · linked" else ""}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        ActionMenu(menu, { menu = false }, listOfNotNull(
            MenuAction("Open", Icons.Outlined.OpenInFull, onClick = onOpen),
            MenuAction("Copy Lua reference", Icons.Outlined.ContentCopy) { app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("asset", "assets.${a.name}")); onMessage("Copied assets.${a.name}") },
            if (a.kind == "audio") MenuAction("Clone this voice", Icons.Outlined.RecordVoiceOver, onClick = onClone) else null,
            MenuAction(if (a.folder.isEmpty()) "Add to folder…" else "Move to folder…", Icons.Outlined.DriveFileMove, onClick = onMove),
            MenuDivider, MenuAction("Delete", Icons.Outlined.Delete, destructive = true) { deleting = true },
        ))
    }
    if (deleting) ConfirmDialog("Delete ${a.name}?", "Automations that use assets.${a.name} will stop working until you change them.", "Delete", onDismiss = { deleting = false }) { deleting = false; onDeleted() }
}

/** Preview, rename and ideas for one asset. */
@Composable private fun AssetSheet(app: Autom8App, a: Asset, onDismiss: () -> Unit, onClone: () -> Unit, onMessage: (String) -> Unit) {
    var name by remember { mutableStateOf(a.name) }
    var description by remember { mutableStateOf(a.description) }
    EditorDialog(a.name, onDismiss, applyLabel = "Save", icon = kindIcon(a.kind), color = kindColor(a.kind), subtitle = "${a.label} · ${sizeLabel(a.size)}${if (a.linked) " · linked" else ""}",
        secondary = { if (a.kind == "audio") TextButton(onClick = onClone) { Icon(Icons.Outlined.RecordVoiceOver, null); Spacer(Modifier.width(4.dp)); Text("Clone voice") } },
        onApply = {
            if (name != a.name) app.assets.rename(a.id, name)
            if (description != a.description) app.assets.describe(a.id, description)
            app.refreshRegistry(); onDismiss()
        }) {
        when (a.kind) {
            "image" -> Thumbnail(app, a, Modifier.fillMaxWidth().heightIn(max = 280.dp).aspectRatio(1.3f).clip(MaterialTheme.shapes.medium), size = 1200)
            "audio", "video" -> AudioPreview(a.id) { app.assets.source(it, a) }
            "text" -> { val text = remember(a.id) { runCatching { app.assets.text(a).take(3000) }.getOrDefault("") }; CodeBox(text.ifBlank { "(empty)" }) }
            else -> Thumbnail(app, a, Modifier.fillMaxWidth().height(120.dp).clip(MaterialTheme.shapes.medium))
        }
        if (a.linked) { val there = remember(a.id) { app.assets.present(a) }; Callout(if (there) "Linked to the file in phone storage, so it takes no extra space here. If you move or delete that file, this asset stops working." else "The file this was linked to has been moved or deleted. Delete this asset and import the file again.") }
        OutlinedTextField(name, { name = it }, label = { Text("Name") }, supportingText = { Text("Used in Lua as assets.${dev.autom8.data.AssetStore.identifier(name)}") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(description, { description = it.take(300) }, label = { Text("Note (optional)") }, modifier = Modifier.fillMaxWidth())
        FieldGroup("Ideas", "Tap to copy the Lua, or build the same thing with blocks.") {
            assetIdeas(a).forEach { (title, code) ->
                Surface(onClick = { app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(title, code)); onMessage("Copied: $title") }, shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(10.dp)) { Text(title, style = MaterialTheme.typography.labelLarge); Text(code, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                }
            }
        }
    }
}

/** Play/stop button with a progress bar for a sound file. */
@Composable internal fun AudioPreview(key: Any, source: (MediaPlayer) -> Unit) {
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    DisposableEffect(key) { onDispose { player?.release(); player = null } }
    LaunchedEffect(player) { while (player != null) { player?.let { p -> runCatching { progress = p.currentPosition / p.duration.coerceAtLeast(1).toFloat() } }; delay(100) } }
    Surface(shape = MaterialTheme.shapes.medium, color = Accent.Speech.copy(alpha = .12f)) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledIconButton(onClick = {
                if (player != null) { player?.release(); player = null; progress = 0f }
                else player = runCatching { MediaPlayer().apply { source(this); prepare(); setOnCompletionListener { release(); player = null; progress = 0f }; start() } }.getOrNull()
            }) { Icon(if (player != null) Icons.Outlined.Stop else Icons.Outlined.PlayArrow, if (player != null) "Stop" else "Play") }
            LinearProgressIndicator({ progress }, Modifier.weight(1f).padding(horizontal = 12.dp), color = Accent.Speech)
        }
    }
}

/** Turn a sound into a speaking voice: pick or import a clip, name it, check the transcript, clone. */
@Composable internal fun VoiceCloneSheet(app: Autom8App, initial: Asset?, onDismiss: () -> Unit, onMessage: (String) -> Unit) {
    var clip by remember { mutableStateOf(initial) }
    var name by remember { mutableStateOf(initial?.name?.take(40) ?: "MyVoice") }
    var transcript by remember { mutableStateOf("") }
    var working by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val sounds = remember(tick) { app.assets.all().filter { it.kind == "audio" || it.kind == "video" } }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { runCatching { withContext(Dispatchers.IO) { app.assets.import(uri) } }.onSuccess { clip = it; name = it.name.take(40); app.refreshRegistry(); tick++ }.onFailure { onMessage(it.message ?: "Import failed") } }
    }
    LaunchedEffect(Unit) { while (true) { delay(1500); tick++ } }
    val modelReady = remember(tick) { ModelFiles.ready(app, "audio8") }
    val cloneReady = remember(tick) { VoiceClone.encoderReady(app) }
    EditorDialog("Clone a voice", onDismiss, applyLabel = if (working != null) "Working…" else "Clone voice", icon = Icons.Outlined.RecordVoiceOver, color = Accent.Speech, subtitle = "Audio8 voice", onApply = {
        if (working != null) return@EditorDialog
        val c = requireNotNull(clip) { "Choose a clip first" }
        require(modelReady && cloneReady) { "Download the files above first" }
        require(transcript.isNotBlank()) { "Type what is said in the clip (or tap Transcribe)" }
        working = "Cloning… this takes a few seconds"
        scope.launch {
            try { withContext(Dispatchers.IO) { VoiceClone.clone(app, app.assets.file(c), transcript, name) }; app.refreshRegistry(); onMessage("Voice $name is ready: tts.voices.$name"); onDismiss() }
            catch (e: Exception) { onMessage(e.message ?: "Cloning failed") } finally { working = null }
        }
    }) {
        Text("Give Audio8 about 10 seconds of one person speaking clearly with little background noise. Use only your own voice or one you have permission to use.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!modelReady) ModelCard(app, "audio8", "Audio8 voice (required)", "The on-device speech model.")
        if (!cloneReady) ModelCard(app, "audio8clone", "Voice-cloning add-on", "The encoder that turns a clip into a voice. Only needed for cloning.")
        FieldGroup("Clip") {
            if (sounds.isNotEmpty()) Choice("Sound asset", clip?.id ?: "", sounds.map { it.id to it.name }) { id -> clip = sounds.first { it.id == id }; name = clip!!.name.take(40); transcript = "" }
            OutlinedButton(onClick = { import.launch(arrayOf("audio/*", "video/*")) }) { Icon(Icons.Outlined.FileUpload, null); Spacer(Modifier.width(6.dp)); Text("Import a clip") }
            clip?.let { c -> AudioPreview(c.id) { app.assets.source(it, c) } }
        }
        OutlinedTextField(name, { name = it.filter { c -> c.isLetterOrDigit() || c == '_' }.take(40) }, label = { Text("Voice name") }, supportingText = { Text("Used as tts.voices.$name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        FieldGroup("What is said in the clip", "The model needs the exact words to learn the voice.") {
            OutlinedTextField(transcript, { transcript = it }, minLines = 2, modifier = Modifier.fillMaxWidth(), placeholder = { Text("Type the words spoken in the clip") })
            TextButton(enabled = clip != null && working == null, onClick = {
                working = "Transcribing…"
                scope.launch {
                    val t = withContext(Dispatchers.IO) { runCatching { VoiceClone.transcribe(app, app.assets.file(clip!!)) }.getOrNull() }
                    if (t != null) transcript = t else onMessage(if (dev.autom8.speech.Transcriber.ready(app)) "No words were heard in the clip. Please type them." else "Download a transcription model below first")
                    working = null
                }
            }) { Icon(Icons.Outlined.Subtitles, null); Spacer(Modifier.width(4.dp)); Text("Transcribe automatically") }
            if (!dev.autom8.speech.Transcriber.ready(app)) ModelCard(app, "whisper-base", "Whisper Base (60 MB)", "On-device transcription, needed to fill this in automatically.")
        }
        working?.let { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Text(it) } }
    }
}
