@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.autom8.system

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.autom8.autom8
import dev.autom8.data.view
import dev.autom8.ui.Autom8Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Answer sheet opened from an input.ask notification when Autom8 isn't on screen. */
class InputActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val id = intent.getStringExtra("id").orEmpty()
        val theme = autom8.db.get("settings", "theme") as? String ?: "system"
        setContent {
            Autom8Theme(theme, autom8.db.get("settings", "dynamicColor") as? Boolean ?: false) {
                val request = remember { InputRequests.get(id) }
                if (request == null) {
                    LaunchedEffect(Unit) { delay(1500); finish() }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) { Text("This question was already answered or has expired.", Modifier.padding(28.dp)) }
                    }
                } else InputSheet(request, intent.getStringExtra("error")) { finish() }
            }
        }
    }
}

/** Shows questions asked while Autom8 is open, as a sheet over the current screen. */
@Composable fun InAppInputHost() {
    val request = InputRequests.inApp.firstOrNull() ?: return
    key(request.id) { InputSheet(request, null) {} }
}

/** The question and the right controls for its kind. Closing without answering skips. */
@Composable fun InputSheet(request: InputRequests.Request, initialError: String?, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(initialError) }
    var busy by remember { mutableStateOf(false) }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordStart by remember { mutableLongStateOf(0L) }
    val tag = request.id.take(8)
    val recording = remember { File(context.cacheDir, "input/recording-$tag.m4a") }
    fun send(value: Any?) { InputRequests.answer(context, request.id, value); scope.launch { sheet.hide(); onClose() } }
    fun sendFile(uri: Uri?, name: String) {
        if (uri == null) return
        busy = true
        scope.launch {
            try {
                val asset = withContext(Dispatchers.IO) { context.autom8.assets.import(uri, name) }
                context.autom8.refreshRegistry(); send(asset.view())
            } catch (e: Exception) { error = e.message ?: "Couldn't import that file"; busy = false }
        }
    }
    val photoFile = remember { File(context.cacheDir, "input/photo-$tag.jpg").apply { parentFile?.mkdirs() } }
    val photoUri = remember { FileProvider.getUriForFile(context, "${context.packageName}.files", photoFile) }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) sendFile(Uri.fromFile(photoFile), "Photo") }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { sendFile(it, "Image") }
    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { sendFile(it, "Audio") }
    val pickVideo = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { sendFile(it, "Video") }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { sendFile(it, "File") }
    fun startRecording() {
        recording.parentFile?.mkdirs()
        recorder = runCatching {
            @Suppress("DEPRECATION") (if (android.os.Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()).apply {
                setAudioSource(MediaRecorder.AudioSource.MIC); setOutputFormat(MediaRecorder.OutputFormat.MPEG_4); setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44100); setAudioEncodingBitRate(128000); setOutputFile(recording.path); prepare(); start()
            }
        }.onFailure { error = it.message ?: "Couldn't start recording" }.getOrNull()
        recordStart = System.currentTimeMillis()
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) startRecording() else error = "Microphone permission is needed to record" }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) takePhoto.launch(photoUri) else error = "Camera permission is needed to take photos" }
    DisposableEffect(Unit) { onDispose { recorder?.runCatching { stop(); release() } } }
    fun granted(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    ModalBottomSheet(onDismissRequest = { if (!InputRequests.isAnswered(request.id)) InputRequests.answer(context, request.id, null); onClose() }, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            // Who's asking
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                    Icon(kindIcon(request.kind), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Column(Modifier.weight(1f)) {
                    Text(request.automation, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    Text("is asking you", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(request.prompt, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)

            val kind = request.kind
            if (kind in setOf("text", "number", "any")) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { if (kind != "any") { delay(250); runCatching { focus.requestFocus() } } }
                fun submit() { if (kind == "number") { val n = text.trim().toDoubleOrNull(); if (n == null) error = "That isn't a number" else send(if (n == Math.floor(n) && !n.isInfinite()) n.toLong() else n) } else if (text.isNotBlank()) send(text) }
                OutlinedTextField(text, { text = it; error = null }, Modifier.fillMaxWidth().focusRequester(focus), shape = RoundedCornerShape(16.dp),
                    placeholder = { Text(request.placeholder ?: if (kind == "number") "A number" else "Type your answer") },
                    minLines = if (kind == "number") 1 else 2, maxLines = 8, singleLine = kind == "number",
                    keyboardOptions = KeyboardOptions(keyboardType = if (kind == "number") KeyboardType.Decimal else KeyboardType.Text, imeAction = if (kind == "number") ImeAction.Done else ImeAction.Default),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    trailingIcon = { FilledIconButton(onClick = { submit() }, enabled = text.isNotBlank() && !busy) { Icon(Icons.AutoMirrored.Outlined.Send, "Send") } })
            }
            if (kind == "yesno") Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { send(true) }, modifier = Modifier.weight(1f).height(56.dp), shape = RoundedCornerShape(16.dp)) { Icon(Icons.Outlined.Check, null); Spacer(Modifier.width(8.dp)); Text("Yes") }
                FilledTonalButton(onClick = { send(false) }, modifier = Modifier.weight(1f).height(56.dp), shape = RoundedCornerShape(16.dp)) { Icon(Icons.Outlined.Close, null); Spacer(Modifier.width(8.dp)); Text("No") }
            }
            if (kind == "choice") Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                request.choices.forEach { c ->
                    Surface(onClick = { send(c) }, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(horizontal = 18.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(c, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            // Media: a grid of large tiles, or the recorder while recording.
            if (recorder != null) {
                var elapsed by remember { mutableLongStateOf(0L) }
                LaunchedEffect(recordStart) { while (true) { elapsed = (System.currentTimeMillis() - recordStart) / 1000; delay(250) } }
                val pulse by rememberInfiniteTransition(label = "rec").animateFloat(1f, .3f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "pulse")
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(12.dp).alpha(pulse).clip(CircleShape).background(MaterialTheme.colorScheme.error))
                        Text("Recording  %d:%02d".format(elapsed / 60, elapsed % 60), Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                        Button(onClick = { recorder?.runCatching { stop(); release() }; recorder = null; sendFile(Uri.fromFile(recording), "Recording") }, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                            Icon(Icons.Outlined.Stop, null); Spacer(Modifier.width(6.dp)); Text("Stop & send")
                        }
                    }
                }
            } else {
                val tiles = buildList {
                    if (kind in setOf("image", "photo", "any")) {
                        add(Tile("Take photo", Icons.Outlined.PhotoCamera) { if (granted(Manifest.permission.CAMERA)) takePhoto.launch(photoUri) else cameraPermission.launch(Manifest.permission.CAMERA) })
                        add(Tile("Choose image", Icons.Outlined.Image) { pickImage.launch(arrayOf("image/*")) })
                    }
                    if (kind in setOf("audio", "any")) {
                        add(Tile("Record audio", Icons.Outlined.Mic) { if (granted(Manifest.permission.RECORD_AUDIO)) startRecording() else micPermission.launch(Manifest.permission.RECORD_AUDIO) })
                        add(Tile("Audio file", Icons.Outlined.AudioFile) { pickAudio.launch(arrayOf("audio/*")) })
                    }
                    if (kind in setOf("video", "any")) add(Tile("Video", Icons.Outlined.Movie) { pickVideo.launch(arrayOf("video/*")) })
                    if (kind in setOf("file", "any")) add(Tile("Any file", Icons.Outlined.AttachFile) { pickFile.launch(arrayOf("*/*")) })
                }
                if (kind == "any" && tiles.isNotEmpty()) Text("Or send something", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                tiles.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { t -> MediaTile(t, enabled = !busy, Modifier.weight(1f)) }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            AnimatedVisibility(busy) { LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape)) }
            AnimatedVisibility(error != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                    Text(error.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
            }
            TextButton(onClick = { send(null) }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Skip this question") }
        }
    }
}

private data class Tile(val label: String, val icon: ImageVector, val onClick: () -> Unit)

@Composable private fun MediaTile(t: Tile, enabled: Boolean, modifier: Modifier) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = modifier.height(96.dp).alpha(if (enabled) 1f else .5f).clip(RoundedCornerShape(20.dp)).clickable(enabled = enabled, onClick = t.onClick)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Icon(t.icon, null, Modifier.size(26.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
            Text(t.label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

private fun kindIcon(kind: String) = when (kind) {
    "number" -> Icons.Outlined.Pin; "yesno" -> Icons.Outlined.ThumbsUpDown; "choice" -> Icons.Outlined.Checklist
    "image" -> Icons.Outlined.Image; "photo" -> Icons.Outlined.PhotoCamera; "audio" -> Icons.Outlined.Mic; "video" -> Icons.Outlined.Movie; "file" -> Icons.Outlined.AttachFile
    else -> Icons.Outlined.QuestionAnswer
}
