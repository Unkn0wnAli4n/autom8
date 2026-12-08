@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.autom8.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.autom8.Autom8App
import dev.autom8.system.HiddenScreen
import dev.autom8.system.ScreenAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Floating "agent working" pill, shown while an automation drives the background screen. */
@Composable internal fun AgentPill(onWatch: () -> Unit) {
    val s = HiddenScreen.session.value ?: return
    val pulse by rememberInfiniteTransition(label = "pill").animateFloat(1f, .35f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "dot")
    Surface(onClick = onWatch, shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface, shadowElevation = 6.dp) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (HiddenScreen.paused.value) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error.copy(alpha = pulse)))
            Spacer(Modifier.width(10.dp))
            Text(if (HiddenScreen.paused.value) "You're in control · ${s.automation}" else "${s.automation} is working · Watch", color = MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/**
 * The live view of the background screen. The screen itself always gets all the room: the agent's question, its latest
 * step and the controls sit on top of it or in one slim row, and open into a sheet only when you ask for more.
 */
@Composable internal fun AgentViewer(app: Autom8App, onClose: () -> Unit) {
    val session = HiddenScreen.session.value
    if (session == null) { LaunchedEffect(Unit) { onClose() }; return }
    val scope = rememberCoroutineScope()
    val frame = HiddenScreen.frame.value
    val inControl = HiddenScreen.paused.value
    var logs by remember { mutableStateOf(emptyList<String>()) }
    var message by remember { mutableStateOf<String?>(null) }
    var typing by remember { mutableStateOf("") }
    var stopping by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    var keyboard by remember { mutableStateOf(false) }
    val question = HiddenScreen.helpQuestion.value
    var askOpen by remember(question) { mutableStateOf(false) }
    var reply by remember(question) { mutableStateOf("") }
    LaunchedEffect(session.run) { while (true) { logs = withContext(Dispatchers.IO) { app.db.logs(session.run).map { it.message }.takeLast(40).reversed() }; delay(800) } }
    LaunchedEffect(message) { if (message != null) { delay(4000); message = null } }
    fun send(op: String, args: Map<String, Any?>) = scope.launch(Dispatchers.IO) { runCatching { HiddenScreen.input(op, args) }.onFailure { message = it.message } }
    val accent = if (inControl) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = androidx.compose.ui.graphics.Color(0xFF0B0C10)) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                // One slim bar: back, what's running, who has control.
                Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Hide (it keeps running)", tint = androidx.compose.ui.graphics.Color.White) }
                    Text(session.automation, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, color = androidx.compose.ui.graphics.Color.White)
                    Surface(shape = CircleShape, color = accent.copy(alpha = .22f)) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(7.dp).clip(CircleShape).background(accent)); Spacer(Modifier.width(6.dp))
                            Text(when { stopping -> "Stopping"; question != null -> "Needs you"; inControl -> "You're in control"; else -> "Agent working" }, style = MaterialTheme.typography.labelMedium, color = androidx.compose.ui.graphics.Color.White)
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                }
                // The live screen: everything that's left. In control, taps, long presses and swipes go to the background screen.
                var box by remember { mutableStateOf(IntSize.Zero) }
                Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                    val ratio = session.width.toFloat() / session.height
                    Box(Modifier.fillMaxHeight().aspectRatio(ratio, matchHeightConstraintsFirst = true).clip(RoundedCornerShape(20.dp))
                        .border(if (inControl) 3.dp else 1.dp, if (inControl) MaterialTheme.colorScheme.tertiary else androidx.compose.ui.graphics.Color(0x33FFFFFF), RoundedCornerShape(20.dp))
                        .background(androidx.compose.ui.graphics.Color(0xFF16181F)).onSizeChanged { box = it }
                        .then(if (!inControl) Modifier else Modifier
                            .pointerInput(session.displayId) {
                                fun map(o: Offset) = (o.x / box.width * session.width).toInt().coerceIn(0, session.width - 1) to (o.y / box.height * session.height).toInt().coerceIn(0, session.height - 1)
                                detectTapGestures(onTap = { o -> val (x, y) = map(o); send("tap", mapOf("x" to x, "y" to y)) },
                                    onLongPress = { o -> val (x, y) = map(o); send("swipe", mapOf("x1" to x, "y1" to y, "x2" to x, "y2" to y, "ms" to 700)) })
                            }
                            .pointerInput("drag" + session.displayId) {
                                fun map(o: Offset) = (o.x / box.width * session.width).toInt().coerceIn(0, session.width - 1) to (o.y / box.height * session.height).toInt().coerceIn(0, session.height - 1)
                                var start = Offset.Zero; var end = Offset.Zero
                                detectDragGestures(onDragStart = { start = it; end = it }, onDrag = { c, d -> c.consume(); end += d }, onDragEnd = {
                                    val (x1, y1) = map(start); val (x2, y2) = map(end); send("swipe", mapOf("x1" to x1, "y1" to y1, "x2" to x2, "y2" to y2, "ms" to 250))
                                })
                            }), contentAlignment = Alignment.Center) {
                        if (frame != null) Image(frame.asImageBitmap(), "Background screen", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                        else CircularProgressIndicator()
                    }
                    // The agent's question: a small chip on top of the screen (tap for the whole thing and to leave it a note).
                    if (question != null) Surface(onClick = { askOpen = true }, shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = .96f), shadowElevation = 6.dp,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp).fillMaxWidth(.86f)) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.ContactSupport, null, tint = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(8.dp))
                            Text(question, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Icon(Icons.Outlined.ExpandMore, "Read it all", tint = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.size(20.dp))
                        }
                    }
                    // What it's doing right now (tap for the whole list).
                    val latest = logs.firstOrNull()
                    if (latest != null && !keyboard) Surface(onClick = { showLog = true }, shape = RoundedCornerShape(12.dp), color = androidx.compose.ui.graphics.Color(0xCC000000), modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp).fillMaxWidth(.86f)) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(message ?: latest, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = if (message != null) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Icon(Icons.Outlined.ExpandLess, "All steps", tint = androidx.compose.ui.graphics.Color(0x99FFFFFF), modifier = Modifier.size(18.dp))
                        }
                    }
                }
                // Typing into the background screen (only when you ask for the keyboard).
                if (inControl && keyboard) OutlinedTextField(typing, { typing = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), singleLine = true, placeholder = { Text("Type into the focused box") }, shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = androidx.compose.ui.graphics.Color.White, unfocusedTextColor = androidx.compose.ui.graphics.Color.White),
                    trailingIcon = {
                        IconButton(enabled = typing.isNotEmpty(), onClick = {
                            val t = typing; typing = ""
                            scope.launch(Dispatchers.IO) {
                                runCatching { ScreenAdapter.requireEnabled().type(t, null, true, false, session.displayId) }
                                    .recoverCatching { HiddenScreen.input("text", mapOf("text" to t)) }.onFailure { message = it.message }
                            }
                        }) { Icon(Icons.AutoMirrored.Outlined.Send, "Type it") }
                    })
                // One row of controls.
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalIconButton(onClick = { stopping = true; HiddenScreen.paused.value = false; dev.autom8.runtime.Scheduler.cancel(app, session.automationId) }, enabled = !stopping,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer), modifier = Modifier.size(52.dp)) { Icon(Icons.Outlined.Stop, "Stop the agent") }
                    if (inControl) {
                        FilledTonalIconButton(onClick = { send("key", mapOf("key" to "BACK")) }, modifier = Modifier.size(52.dp)) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
                        FilledTonalIconButton(onClick = { keyboard = !keyboard }, modifier = Modifier.size(52.dp)) { Icon(if (keyboard) Icons.Outlined.KeyboardHide else Icons.Outlined.Keyboard, "Keyboard") }
                        if (keyboard) FilledTonalIconButton(onClick = { send("key", mapOf("key" to "ENTER")) }, modifier = Modifier.size(52.dp)) { Icon(Icons.Outlined.KeyboardReturn, "Enter") }
                    }
                    Button(onClick = { HiddenScreen.paused.value = !inControl; if (inControl) keyboard = false }, modifier = Modifier.weight(1f).height(52.dp), contentPadding = PaddingValues(horizontal = 12.dp),
                        colors = if (inControl) ButtonDefaults.buttonColors() else ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.tertiary, contentColor = MaterialTheme.colorScheme.onTertiary)) {
                        Icon(if (inControl) Icons.Outlined.SmartToy else Icons.Outlined.PanTool, null); Spacer(Modifier.width(8.dp)); Text(if (inControl) "Hand back" else "Take over", maxLines = 1)
                    }
                }
            }
        }
        // The whole question, with room to answer.
        if (askOpen && question != null) ModalBottomSheet(onDismissRequest = { askOpen = false }) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("The agent needs your help", style = MaterialTheme.typography.titleMedium)
                Text(question, style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(reply, { reply = it; HiddenScreen.helpReply = it.ifBlank { null } }, Modifier.fillMaxWidth(), minLines = 2, shape = RoundedCornerShape(12.dp), label = { Text("A note for the agent (optional)") }, placeholder = { Text("e.g. I've signed in, carry on") })
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { askOpen = false }, modifier = Modifier.weight(1f)) { Text("Do it on the screen") }
                    Button(onClick = { askOpen = false; keyboard = false; HiddenScreen.paused.value = false }, modifier = Modifier.weight(1f)) { Text("Hand back") }
                }
            }
        }
        if (showLog) ModalBottomSheet(onDismissRequest = { showLog = false }) {
            Text("What it's done", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp))
            LazyColumn(Modifier.padding(horizontal = 20.dp, vertical = 8.dp).heightIn(max = 420.dp)) { items(logs) { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 3.dp)) } }
            Spacer(Modifier.height(20.dp))
        }
    }
}
