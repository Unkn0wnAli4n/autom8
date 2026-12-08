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
    var open by remember { mutableStateOf<Asset?>(null) }
    var cloning by remember { mutableStateOf<Asset?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val assets = remember(tick) { app.assets.all() }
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
    val shown = assets.filter { kind == "all" || it.kind == kind }
    LazyVerticalGrid(GridCells.Adaptive(150.dp), modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 32.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Callout("Import sounds, images, text, video and documents; they are linked where they are in phone storage, not copied. Then use them in automations as assets.Name: play sounds, show pictures, clone voices, give AI a persona, share files and more.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(onClick = { import.launch(arrayOf("*/*")) }, enabled = !busy) { if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Icon(Icons.Outlined.FileUpload, null); Spacer(Modifier.width(6.dp)); Text("Import files") }
                    OutlinedButton(onClick = { cloning = Asset("", "", "audio", "", 0, "", 0) }) { Icon(Icons.Outlined.RecordVoiceOver, null); Spacer(Modifier.width(6.dp)); Text("Clone a voice") }
                }
                if (kinds.size > 2) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { kinds.forEach { (k, l) -> FilterChip(kind == k, { kind = k }, label = { Text(l) }) } }
            }
        }
        if (assets.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { EmptyState(Icons.Outlined.PermMedia, "No assets yet", "Import a sound to play when your charger connects, a picture for notifications, or a text file with an AI persona.") }
        items(shown, key = { it.id }) { a -> AssetTile(app, a, Modifier.animateItem(), onOpen = { open = a }, onClone = { cloning = a }, onDeleted = { app.assets.delete(a.id); app.refreshRegistry(); tick++ }, onMessage = onMessage) }
    }
    open?.let { a -> AssetSheet(app, a, onDismiss = { open = null; tick++ }, onClone = { open = null; cloning = a }, onMessage = onMessage) }
    cloning?.let { a -> VoiceCloneSheet(app, a.takeIf { it.id.isNotEmpty() }, onDismiss = { cloning = null; tick++ }, onMessage = onMessage) }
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

@Composable private fun AssetTile(app: Autom8App, a: Asset, modifier: Modifier, onOpen: () -> Unit, onClone: () -> Unit, onDeleted: () -> Unit, onMessage: (String) -> Unit) {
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
