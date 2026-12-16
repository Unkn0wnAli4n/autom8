package dev.autom8.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.autom8.data.UserAddons
import dev.autom8.live.AssistantLook
import dev.autom8.live.FaceBlob
import dev.autom8.live.FaceState
import kotlin.math.PI
import kotlin.math.sin

// The live conversation's own look: dark glass with a moving border in the face's colours, the face large in the
// corner, what it says in big type, and a round microphone button. A live page can ask for the app's plain style
// instead ({live = {style = "plain"}}).

private val Glass = Color(0xF20D0E14)
private val Ink = Color(0xFFF2F2F8)
private val Dim = Color(0xFF9A9CB0)
private val CardBg = Color(0xFF181A24)
private val Mine = Color(0xFF2A2C3A)
private val Bad = Color(0xFFFF8A9A)

/** Everything the glass panel shows and can do, handed over by the floating window. */
internal class GlassLive(
    val name: String, val state: FaceState, val inLevel: Float, val outLevel: Float, val emotion: String, val look: AssistantLook,
    val muted: Boolean, val running: Boolean, val heard: String, val said: List<Pair<String, String>>, val message: String?,
    val elements: List<UserAddons.Element>, val hint: String, val keyboard: Dp,
    val act: (UserAddons.Element, Any?, Map<String, Any?>) -> Unit,
    val interrupt: () -> Unit, val minimize: () -> Unit, val close: () -> Unit, val mic: () -> Unit,
    val startTyping: () -> Unit, val stopTyping: () -> Unit, val send: (String) -> Unit,
)

@Composable internal fun GlassTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFB4ACFF), surface = Glass, onSurface = Ink, onSurfaceVariant = Dim, surfaceContainerLow = CardBg, surfaceContainer = CardBg, surfaceContainerHigh = Mine), content = content)

private fun stateText(s: FaceState, muted: Boolean) = if (muted) "Microphone off" else when (s) {
    FaceState.Connecting -> "Waking up…"; FaceState.Listening -> "Listening"; FaceState.Hearing -> "Hearing you…"
    FaceState.Thinking -> "Thinking…"; FaceState.Speaking -> "Speaking"; FaceState.Closed -> "Offline"
}

private fun Modifier.auroraBorder(alpha: Float, colors: List<Color>) = drawBehind {
    val brush = Brush.sweepGradient(colors.map { it.copy(alpha = alpha) }, Offset(size.width / 2, size.height / 2))
    drawRoundRect(brush, cornerRadius = CornerRadius(30.dp.toPx()), style = Stroke(2.dp.toPx()))
}

@Composable internal fun GlassPanel(g: GlassLive) {
    val active = g.state == FaceState.Hearing || g.state == FaceState.Speaking || g.state == FaceState.Thinking
    val glow by animateFloatAsState(if (active) 1f else 0.45f, label = "glow")
    var dragged by remember { mutableFloatStateOf(0f) }
    val screenH = LocalConfiguration.current.screenHeightDp.dp
    Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 8.dp + g.keyboard).navigationBarsPadding()) {
        Column(Modifier.fillMaxWidth().heightIn(max = (screenH - g.keyboard - 64.dp).coerceAtLeast(220.dp)).offset { IntOffset(0, dragged.toInt().coerceAtLeast(0)) }
            .clip(RoundedCornerShape(30.dp)).background(Glass.copy(alpha = g.look.opacity)).then(if (g.look.animatedBorder) Modifier.auroraBorder(glow, g.look.palette) else Modifier)
            // Pulled down far enough: back to a bubble.
            .pointerInput(Unit) { detectVerticalDragGestures(onDragEnd = { if (dragged > 140) g.minimize(); dragged = 0f }) { _, dy -> dragged += dy } }) {
            Header(g)
            Conversation(g, Modifier.weight(1f, fill = false))
            Waves(g)
            InputRow(g)
        }
    }
}

@Composable private fun Header(g: GlassLive) {
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        // Tap its face to stop it talking.
        Box(Modifier.size(64.dp).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { g.interrupt() }, contentAlignment = Alignment.Center) {
            FaceBlob(g.state, g.inLevel, g.outLevel, g.emotion, 64, face = g.look.showFace, look = g.look)
        }
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text(stateText(g.state, g.muted), color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text(g.name, color = Dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = g.minimize) { Icon(Icons.Outlined.CloseFullscreen, "Make small", tint = Dim) }
        IconButton(onClick = g.close) { Icon(Icons.Outlined.Close, "Close", tint = Dim) }
    }
}

@Composable private fun Conversation(g: GlassLive, modifier: Modifier) {
    val list = rememberLazyListState()
    val count = g.elements.size + g.said.size
    LaunchedEffect(count, g.said.lastOrNull()?.second?.length?.div(40)) { if (count > 0) list.scrollToItem(count - 1, Int.MAX_VALUE / 2) }
    Column(modifier.padding(horizontal = 16.dp)) {
        if (g.said.isEmpty() && g.elements.isEmpty() && g.keyboard == 0.dp)
            Text("How can I help?", color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 6.dp, bottom = 10.dp))
        LazyColumn(state = list, modifier = Modifier.heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
            items(g.elements.size) { i -> GlassTheme { AddonElement(g.elements[i], g.act) } }
            items(g.said.size) { i -> val (from, text) = g.said[i]
                if (from == "me") Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    Text(text, color = Ink, fontSize = 15.sp, modifier = Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)).background(Mine).padding(horizontal = 14.dp, vertical = 9.dp))
                } else Text(text, color = Ink, fontSize = 20.sp, lineHeight = 27.sp, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp))
            }
        }
        g.message?.let { Row(Modifier.padding(vertical = 6.dp).clip(RoundedCornerShape(14.dp)).background(Color(0x33FF5A6E)).padding(12.dp)) {
            Icon(Icons.Outlined.ErrorOutline, null, tint = Bad); Spacer(Modifier.width(8.dp)); Text(it, color = Ink, fontSize = 14.sp) } }
    }
}

/** Sound bars: your voice while it listens, its voice while it talks. */
@Composable private fun Waves(g: GlassLive) {
    val colors = g.look.palette
    val phase by rememberInfiniteTransition(label = "waves").animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "phase")
    val level = if (g.state == FaceState.Speaking) g.outLevel else g.inLevel
    val amp by animateFloatAsState(if (g.state == FaceState.Hearing || g.state == FaceState.Speaking || g.state == FaceState.Listening) 0.12f + level else 0.06f, spring(stiffness = 300f), label = "amp")
    Canvas(Modifier.fillMaxWidth().height(36.dp)) {
        val n = 48; val w = size.width / n
        for (i in 0 until n) {
            val x = i * w + w / 2
            val env = sin(PI * i / (n - 1)).toFloat()
            val h = ((size.height * 0.85f) * env * amp * (0.55f + 0.45f * sin(phase * 2 + i * 0.45f))).coerceAtLeast(3f)
            drawRoundRect(colors[(i * (colors.size - 1)) / n].copy(alpha = 0.85f), Offset(x - w * 0.28f, (size.height - h) / 2), Size(w * 0.56f, h), CornerRadius(w))
        }
    }
}

@Composable private fun InputRow(g: GlassLive) {
    var text by remember { mutableStateOf("") }
    var typing by remember { mutableStateOf(false) }
    fun done() { val t = text.trim(); text = ""; typing = false; g.stopTyping(); if (t.isNotEmpty()) g.send(t) }
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).height(50.dp).clip(RoundedCornerShape(25.dp)).background(CardBg).clickable { if (!typing) { typing = true; g.startTyping() } }.padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (typing) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { kotlinx.coroutines.delay(150); runCatching { focus.requestFocus() } }
                BasicTextField(text, { text = it.take(4000) }, Modifier.weight(1f).focusRequester(focus), textStyle = LocalTextStyle.current.copy(color = Ink, fontSize = 16.sp), cursorBrush = SolidColor(Color(0xFFB4ACFF)), maxLines = 3,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { done() }),
                    decorationBox = { inner -> if (text.isEmpty()) Text(g.hint, color = Dim, fontSize = 16.sp); inner() })
                IconButton(onClick = { done() }, enabled = text.isNotBlank()) { Icon(Icons.AutoMirrored.Outlined.Send, "Send", tint = Ink) }
            } else Text(g.heard.ifBlank { g.hint }, color = Dim, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.width(10.dp))
        val speaking = g.state == FaceState.Speaking
        Box(Modifier.size(50.dp).clip(CircleShape)
            .background(when { speaking -> Brush.linearGradient(listOf(Color(0xFFFF6FA6), Color(0xFF7C6CFF))); g.muted || !g.running -> SolidColor(Mine); else -> Brush.linearGradient(listOf(Color(0xFF7C6CFF), Color(0xFF3FD5C8))) })
            .clickable { if (speaking) g.interrupt() else g.mic() }, contentAlignment = Alignment.Center) {
            Icon(when { speaking -> Icons.Outlined.Stop; !g.running -> Icons.Outlined.PlayArrow; g.muted -> Icons.Outlined.MicOff; else -> Icons.Outlined.Mic },
                when { speaking -> "Stop"; !g.running -> "Start talking"; g.muted -> "Unmute"; else -> "Mute" }, tint = Color.White)
        }
    }
}

/**
 * The live bubble: its face, with what is being said beside it while it hears, thinks or talks (on the side away
 * from the edge it is docked to). Drag it anywhere; tap to open; drag to the bottom or long-press to close.
 */
@Composable internal fun GlassBubble(g: GlassLive, dockRight: Boolean, onMove: (Float, Float) -> Unit, onDrop: () -> Unit, onOpen: () -> Unit) {
    val size = g.look.bubble
    val talking = g.state == FaceState.Speaking || g.state == FaceState.Thinking || g.state == FaceState.Hearing
    // A problem (no key, no microphone) shows beside it too, or a bubble that can't talk would just sit there.
    val text = g.message ?: (if (g.state == FaceState.Hearing && g.heard.isNotBlank()) g.heard else g.said.lastOrNull()?.second)?.takeIf { talking && it.isNotBlank() }
    val words: @Composable () -> Unit = {
        if (text != null) Text(text.takeLast(120), color = Ink, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp).width(220.dp).clip(RoundedCornerShape(16.dp)).background(Glass.copy(alpha = g.look.opacity)).padding(horizontal = 12.dp, vertical = 8.dp))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (dockRight) words()
        Box(Modifier.size((size + 8).dp)
            .bubbleTouch(onTap = onOpen, onLongPress = g.close, onMove = onMove, onDrop = onDrop), contentAlignment = Alignment.Center) {
            FaceBlob(g.state, g.inLevel, g.outLevel, g.emotion, size + 8, face = g.look.showFace, look = g.look)
        }
        if (!dockRight) words()
    }
}

/** The cross the bubble is dropped on to close it; it grows and turns red while the bubble is over it. */
@Composable internal fun DropTarget(over: Boolean) {
    val grow by animateFloatAsState(if (over) 1.25f else 1f, spring(dampingRatio = 0.5f, stiffness = 500f), label = "grow")
    val shown = 1f
    Box(Modifier.fillMaxWidth().height((AddonFloat.TARGET_FROM_BOTTOM * 2).dp).background(Brush.verticalGradient(listOf(Color.Transparent, Color(0x66000000)))), contentAlignment = Alignment.BottomCenter) {
        Box(Modifier.padding(bottom = (AddonFloat.TARGET_FROM_BOTTOM - 32).dp).size(64.dp).graphicsLayer { scaleX = grow * shown; scaleY = grow * shown; alpha = shown }
            .clip(CircleShape).background(if (over) Color(0xFFE5484D) else Color(0xCC1A1B22)).border(1.5.dp, Color.White.copy(alpha = 0.7f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Close, "Drop here to close", tint = Color.White, modifier = Modifier.size(30.dp))
        }
    }
}

/**
 * Touch for a floating bubble, measured on the screen rather than inside its own window: the window moves with the
 * finger, so positions inside it would cancel the movement out and the bubble would fall behind. Tap, long-press,
 * or drag ([onMove] gets each step in screen pixels, [onDrop] the release).
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun Modifier.bubbleTouch(onTap: () -> Unit, onLongPress: () -> Unit, onMove: (Float, Float) -> Unit, onDrop: () -> Unit): Modifier = composed {
    val slop = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.toPx() }
    val t = remember { BubbleTouch() }
    pointerInteropFilter { e ->
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                t.x = e.rawX; t.y = e.rawY; t.startX = e.rawX; t.startY = e.rawY; t.dragging = false; t.held = false
                t.handler.removeCallbacksAndMessages(null); t.handler.postDelayed({ if (!t.dragging) { t.held = true; onLongPress() } }, 500)
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (!t.dragging && kotlin.math.hypot(e.rawX - t.startX, e.rawY - t.startY) > slop && !t.held) { t.dragging = true; t.handler.removeCallbacksAndMessages(null) }
                if (t.dragging) onMove(e.rawX - t.x, e.rawY - t.y)
                t.x = e.rawX; t.y = e.rawY
            }
            android.view.MotionEvent.ACTION_UP -> { t.handler.removeCallbacksAndMessages(null); if (t.dragging) onDrop() else if (!t.held) onTap() }
            android.view.MotionEvent.ACTION_CANCEL -> { t.handler.removeCallbacksAndMessages(null); if (t.dragging) onDrop() }
        }
        true
    }
}

private class BubbleTouch {
    var x = 0f; var y = 0f; var startX = 0f; var startY = 0f; var dragging = false; var held = false
    val handler = android.os.Handler(android.os.Looper.getMainLooper())
}
