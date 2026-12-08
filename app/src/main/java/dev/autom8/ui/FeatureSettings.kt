@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package dev.autom8.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.runtime.Gestures
import dev.autom8.runtime.PhoneWatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A title, a line of explanation and a switch: the building block of these pages. */
@Composable internal fun ToggleRow(title: String, subtitle: String, on: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, tint: Color = Accent.Ai, onChange: (Boolean) -> Unit) =
    ListRow(title, subtitle, icon, tint, onClick = { onChange(!on) }, trailing = { Switch(on, onChange) })

private fun names(text: String) = text.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
private val dayTime get() = java.text.SimpleDateFormat("EEE d MMM, HH:mm", java.util.Locale.getDefault())

// ---------------------------------------------------------------- Life log

@Composable private fun GesturePreview(points: List<Pair<Float, Float>>, modifier: Modifier, color: Color) {
    Canvas(modifier) {
        if (points.size < 2) return@Canvas
        val s = size.minDimension * 0.8f; val cx = size.width / 2; val cy = size.height / 2
        val path = Path().apply { points.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(cx + x * s, cy + y * s) else lineTo(cx + x * s, cy + y * s) } }
        drawPath(path, color, style = Stroke(width = size.minDimension * 0.06f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(color, size.minDimension * 0.07f, Offset(cx + points.first().first * s, cy + points.first().second * s))
    }
}

@Composable internal fun GestureSettings(modifier: Modifier, app: Autom8App, onMessage: (String) -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    var recording by remember { mutableStateOf(false) }
    val gestures = remember(tick) { Gestures.all(app) }
    Page(modifier) {
        Text("Draw a shape to run an automation. Record a gesture here, then pick “Gesture drawn” as an automation's trigger and choose it.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SectionHeader("Your gestures", action = "Record", onAction = { recording = true })
        if (gestures.isEmpty()) Text("None yet. Tap Record and draw one: a letter, a zig-zag, a circle… Direction matters, size doesn't.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else RowGroup {
            gestures.forEachIndexed { i, g ->
                if (i > 0) RowDivider()
                val isShape = remember(g) { Gestures.shape(g.points) }
                Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    GesturePreview(g.points, Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest), Accent.Logic)
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text(g.name, style = MaterialTheme.typography.bodyLarge)
                        val used = remember(tick) { dev.autom8.runtime.TriggerSlots.all(app).filter { it.trigger == "gesture.drawn" && dev.autom8.runtime.TriggerOptions.text(dev.autom8.runtime.TriggerOptions.get(app, it.optionsId), "gesture").equals(g.name, true) }.map { it.name }.distinct() }
                        Text((if (used.isEmpty()) "Not used by an automation yet" else "Runs ${used.joinToString()}") + (if (!isShape) " · a straight line: handle and pad only" else ""), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { Gestures.delete(app, g.name); Gestures.sync(app); tick++ }) { Icon(Icons.Outlined.Delete, "Delete ${g.name}") }
                }
            }
        }

        SectionHeader("Where to draw")
        var handle by remember { mutableStateOf(Gestures.handleOn(app)) }
        var side by remember { mutableStateOf(Gestures.handleSide(app)) }
        var position by remember { mutableFloatStateOf(Gestures.handlePosition(app).toFloat()) }
        var anywhere by remember { mutableStateOf(Gestures.anywhereOn(app)) }
        var afterWake by remember { mutableStateOf(Gestures.afterWakeOn(app)) }
        RowGroup {
            ToggleRow("Anywhere on the screen", "No handle: draw the shape over whatever is open. Needs Shizuku. Autom8 only watches, so the app underneath still gets the touch too (a circle on your home screen may also swipe a page). Only real shapes count here (a circle, a Z, an L…), not straight swipes, so scrolling never sets one off." + (Gestures.anywhereError?.let { "\nNot running: $it" } ?: ""), anywhere, Icons.Outlined.Draw, Accent.Logic) { anywhere = it; app.db.set("settings", "gestures.anywhere", it); Gestures.syncAnywhere(app) }
            RowDivider()
            ToggleRow("Right after waking", "For when the display is off: double-tap or lift the phone to wake it, and for about 3 seconds the screen stays black and takes a gesture; then the phone sleeps again. A tap, or waiting, shows your lock screen as usual. Needs Autom8 UI automation to put it back to sleep.", afterWake, Icons.Outlined.Bedtime, Accent.Logic) { afterWake = it; app.db.set("settings", "gestures.afterWake", it) }
            RowDivider()
            ToggleRow("Edge handle", "A slim bar on the side of the screen, over every app. Put your finger on it and draw anywhere. Needs Autom8 UI automation.", handle, Icons.Outlined.Gesture, Accent.Logic) { handle = it; app.db.set("settings", "gestures.handle", it); Gestures.sync(app) }
            if (handle) {
                RowDivider()
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        listOf("left" to "Left edge", "right" to "Right edge").forEachIndexed { i, (id, l) -> SegmentedButton(side == id, { side = id; app.db.set("settings", "gestures.handleSide", id); Gestures.sync(app) }, SegmentedButtonDefaults.itemShape(i, 2)) { Text(l) } }
                    }
                    Text("How far down", style = MaterialTheme.typography.labelMedium)
                    Slider(position, { position = it }, valueRange = 5f..95f, onValueChangeFinished = { app.db.set("settings", "gestures.handlePosition", position.toInt()); Gestures.sync(app) })
                }
            }
            RowDivider()
            ListRow("Gesture pad", "A black screen to draw on. Works over the lock screen, and puts the phone back to sleep afterwards.", Icons.Outlined.TouchApp, Accent.Logic, onClick = { Gestures.openPad(app) })
            RowDivider()
            var icon by remember { mutableStateOf(Gestures.padIcon(app)) }
            ToggleRow("Gesture pad app icon", "Adds a “Gesture pad” icon so the side button can open it: Settings → Advanced features → Side button → Double press → Open app → Gesture pad.", icon, Icons.Outlined.Apps, Accent.Logic) { icon = it; Gestures.setPadIcon(app, it) }
        }
        Callout("With the display fully off, this phone's touch panel drops into a low-power mode that only reports wake-up taps, and switching it out of that mode is reserved for Samsung's own system apps. So a drawing on a sleeping screen can't be read by any app. “Right after waking” is the closest thing: double-tap the dark screen, then draw.", icon = Icons.Outlined.Info)
        SectionHeader("Fingerprint sensor swipes")
        val swipes = dev.autom8.system.ScreenAdapter.current?.fingerprintSwipes()
        Text(when (swipes) { true -> "This phone's sensor reports swipes: use the “Fingerprint swipe” trigger."; false -> "This phone's fingerprint sensor doesn't report swipes (in-display sensors don't), so the “Fingerprint swipe” trigger won't fire here."; else -> "Turn on Autom8 UI automation to check whether this phone's sensor supports swipes." },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (recording) GestureRecorder(app, onDismiss = { recording = false }) { recording = false; tick++; Gestures.sync(app); onMessage("Saved. Pick it in an automation's “Gesture drawn” trigger.") }
}

/** Draw a shape, name it, save it. */
@Composable internal fun GestureRecorder(app: Autom8App, onDismiss: () -> Unit, onSaved: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    val points = remember { mutableStateListOf<Pair<Float, Float>>() }
    var error by remember { mutableStateOf<String?>(null) }
    AppDialog(onDismissRequest = onDismiss, icon = { Icon(Icons.Outlined.Gesture, null) }, title = { Text("Record a gesture") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Draw it in one stroke. The dot marks where you started.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val color = Accent.Logic
            Canvas(Modifier.fillMaxWidth().height(240.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest).pointerInput(Unit) {
                detectDragGestures(onDragStart = { o -> points.clear(); points += o.x to o.y; error = null }) { change, _ -> points += change.position.x to change.position.y }
            }) {
                if (points.size > 1) {
                    val path = Path().apply { points.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x, y) else lineTo(x, y) } }
                    drawPath(path, color, style = Stroke(width = 14f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawCircle(color, 16f, Offset(points.first().first, points.first().second))
                }
            }
            OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Name") }, placeholder = { Text("e.g. Torch, Play music, L for lights") })
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }, confirmButton = { Button(enabled = name.isNotBlank() && points.size > 3, onClick = {
        // Too close to one you already have would make both unreliable.
        val clash = Gestures.match(app, points.toList())?.takeIf { !it.first.name.equals(name.trim(), true) && it.second > 0.86f }
        if (clash != null) error = "That's very like your gesture “${clash.first.name}”. Draw something more different."
        else if (!Gestures.save(app, name, points.toList())) error = "Too small: draw a bigger shape."
        else onSaved(name.trim())
    }) { Text("Save") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}


