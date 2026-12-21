package dev.autom8.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.workflow.Block
import dev.autom8.workflow.BlockKind
import dev.autom8.workflow.BlockMoves
import dev.autom8.workflow.Functions
import dev.autom8.workflow.Sections
import dev.autom8.workflow.Variables
import dev.autom8.workflow.Workflow

/*
 * Blueprints: the same automation as Blocks and Lua, drawn as a graph. The trigger starts it; each step is a node joined to
 * the next by a wire. An "If" splits into Yes and Otherwise, a loop hangs its steps off to the side with a wire back, and
 * sections, functions and event handlers are framed groups. Everything is read from and written back to the Lua, so the
 * three views always agree. Positions come from the structure; nothing extra is stored.
 */

private const val NODE_W = 232f
private const val NODE_H = 78f
private const val V_GAP = 54f
private const val H_GAP = 40f
private const val INDENT = 48f
private const val PAD = 14f

private class BpNode(val block: Block?, val x: Float, val y: Float, val depth: Int)
private class BpWire(val from: Offset, val to: Offset, val label: String?, val back: Boolean = false)
private class BpPlus(val at: Offset, val slot: BlockMoves.Slot, val depth: Int)
private class BpGroup(val block: Block, val rect: Rect)
private class Exit(val at: Offset, val label: String? = null)
private class Placed(val width: Float, val bottom: Float, val exits: List<Exit>)

private class BpLayout {
    val nodes = ArrayList<BpNode>(); val wires = ArrayList<BpWire>(); val pluses = ArrayList<BpPlus>(); val groups = ArrayList<BpGroup>()
    var right = 0f; var bottom = 0f

    private fun wire(from: List<Exit>, to: Offset) = from.forEach { wires += BpWire(it.at, to, it.label) }
    private fun grow(x: Float, y: Float) { right = maxOf(right, x); bottom = maxOf(bottom, y) }

    /** A list of steps from (x, y), fed by [inputs]. A + sits before each step and after the last. */
    fun list(blocks: List<Block>, parent: String?, otherwise: Boolean, x: Float, y: Float, inputs: List<Exit>, depth: Int): Placed {
        var at = y; var exits = inputs; var width = NODE_W
        blocks.forEachIndexed { i, b ->
            pluses += BpPlus(Offset(x + NODE_W / 2, at - V_GAP / 2), BlockMoves.Slot(parent, otherwise, i), depth)
            val p = block(b, x, at, exits, depth)
            width = maxOf(width, p.width); exits = p.exits; at = p.bottom + V_GAP
        }
        val last = Offset(x + NODE_W / 2, at - V_GAP / 2)
        pluses += BpPlus(last, BlockMoves.Slot(parent, otherwise, blocks.size), depth)
        // An empty branch still gets its wire (and label), ending at its +.
        if (blocks.isEmpty()) { wire(exits, Offset(last.x, last.y - 13)); exits = listOf(Exit(Offset(last.x, last.y + 13))); at += V_GAP / 2 }
        grow(x + width, at)
        return Placed(width, at - V_GAP / 2, exits)
    }

    private fun block(b: Block, x: Float, y: Float, inputs: List<Exit>, depth: Int): Placed {
        nodes += BpNode(b, x, y, depth)
        wire(inputs, Offset(x + NODE_W / 2, y))
        grow(x + NODE_W, y + NODE_H)
        val out = Offset(x + NODE_W / 2, y + NODE_H)
        val kids = b.children
        if (kids == null || Workflow.isDisabled(b)) return Placed(NODE_W, y + NODE_H, listOf(Exit(out)))
        val top = y + NODE_H + V_GAP
        return when (b.kind) {
            BlockKind.Condition -> {
                val yes = list(kids, b.id, false, x, top, listOf(Exit(out, "Yes")), depth + 1)
                if (b.elseHeader.isNotEmpty()) {
                    val ox = x + yes.width + H_GAP
                    val no = list(b.otherwise, b.id, true, ox, top, listOf(Exit(Offset(x + NODE_W, y + NODE_H / 2), "Otherwise")), depth + 1)
                    Placed(yes.width + H_GAP + no.width, maxOf(yes.bottom, no.bottom), yes.exits + no.exits)
                } else Placed(yes.width, yes.bottom, yes.exits + Exit(Offset(x + 14, y + NODE_H), "No"))
            }
            BlockKind.Loop, BlockKind.Function, BlockKind.Event -> {
                val label = when (b.kind) { BlockKind.Loop -> "Each time"; BlockKind.Function -> "When called"; else -> "When it happens" }
                val body = list(kids, b.id, false, x + INDENT, top, listOf(Exit(out, label)), depth + 1)
                if (b.kind == BlockKind.Loop) body.exits.forEach { wires += BpWire(it.at, Offset(x + NODE_W, y + NODE_H / 2), "Again", back = true) }
                if (b.kind != BlockKind.Loop) groups += BpGroup(b, Rect(x - PAD, y - PAD, x + INDENT + body.width + PAD, body.bottom + PAD))
                Placed(INDENT + body.width, body.bottom, listOf(Exit(Offset(x + 14, y + NODE_H), if (b.kind == BlockKind.Loop) "Then" else null)))
            }
            else -> {   // a section: its steps run in line, inside a frame
                val body = list(kids, b.id, false, x, top, listOf(Exit(out)), depth + 1)
                groups += BpGroup(b, Rect(x - PAD, y - PAD, x + body.width + PAD, body.bottom + PAD))
                Placed(body.width, body.bottom, body.exits)
            }
        }
    }
}

private fun layout(blocks: List<Block>): BpLayout = BpLayout().apply {
    nodes += BpNode(null, 0f, 0f, 0)
    list(blocks, null, false, 0f, NODE_H + V_GAP, listOf(Exit(Offset(NODE_W / 2, NODE_H))), 0)
}

/** Puts [block] into the list a + stands for, indented for that depth. */
private fun insertAt(blocks: List<Block>, slot: BlockMoves.Slot, block: Block, depth: Int): List<Block> {
    if (slot.parent == null) return Workflow.insert(blocks, slot.index, block, depth)
    return blocks.map { b ->
        if (b.id == slot.parent) { if (slot.otherwise) b.copy(otherwise = Workflow.insert(b.otherwise, slot.index, block, depth)) else b.copy(children = Workflow.insert(b.children.orEmpty(), slot.index, block, depth)) }
        else b.copy(children = b.children?.let { insertAt(it, slot, block, depth) }, otherwise = insertAt(b.otherwise, slot, block, depth))
    }
}

/** Moves a step one place up or down in its own list. */
private fun shift(blocks: List<Block>, id: String, delta: Int): List<Block> {
    val i = blocks.indexOfFirst { it.id == id }
    if (i >= 0) {
        val j = i + delta; if (j !in blocks.indices) return blocks
        val next = blocks.toMutableList(); val item = next.removeAt(i); next.add(j, item)
        return next.mapIndexed { k, b -> if (k < next.lastIndex) Workflow.terminated(b) else b }
    }
    return blocks.map { b -> b.copy(children = b.children?.let { shift(it, id, delta) }, otherwise = shift(b.otherwise, id, delta)) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun BlueprintScreen(app: Autom8App, source: String, trigger: String, onTrigger: () -> Unit, onTest: (String, String) -> Unit, onSource: (String) -> Unit) {
    val blocks = remember(source) { Workflow.parse(source) }
    val ctx = remember(source, trigger) { FlowContext(app, trigger, Variables.declared(source), Functions.defined(source)) }
    val plan = remember(blocks) { layout(blocks) }
    val density = LocalDensity.current
    var scale by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var fitted by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Block?>(null) }
    var adding by remember { mutableStateOf<BpPlus?>(null) }
    var menuFor by remember { mutableStateOf<Block?>(null) }
    fun change(next: List<Block>) = onSource(Workflow.source(next))
    fun fit() {
        if (size.width == 0) return
        val px = with(density) { 1.dp.toPx() }
        val w = (plan.right + 2 * PAD + 24) * px
        scale = (size.width / w).coerceIn(.35f, 1f)
        pan = Offset((size.width - plan.right * px * scale) / 2f, 24 * px)
    }
    LaunchedEffect(size, plan) {
        if (size.width == 0) return@LaunchedEffect
        // First time, and whenever the flow grows past the sides of the screen.
        val px = with(density) { 1.dp.toPx() }
        if (!fitted || pan.x + (plan.right + PAD) * px * scale > size.width || pan.x < 0) { fit(); fitted = true }
    }

    val grid = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .35f)
    val wireColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .7f)
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(0.dp)).background(MaterialTheme.colorScheme.surfaceContainerLowest)
        .onSizeChanged { size = it }
        .pointerInput(Unit) { detectTransformGestures { centroid, move, zoom, _ ->
            val next = (scale * zoom).coerceIn(.3f, 2.5f)
            pan = (pan - centroid) * (next / scale) + centroid + move; scale = next
        } }) {
        // Dotted background that moves with the graph.
        Canvas(Modifier.fillMaxSize()) {
            val step = 24.dp.toPx() * scale
            if (step > 6f) {
                var x = pan.x % step; while (x < size.width) { var y = pan.y % step; while (y < this.size.height) { drawCircle(grid, 1.2f, Offset(x, y)); y += step }; x += step }
            }
        }
        Box(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true)
            .graphicsLayer { translationX = pan.x; translationY = pan.y; scaleX = scale; scaleY = scale; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f) }
            .requiredSize((plan.right + 200).dp, (plan.bottom + 200).dp)) {
            // Groups behind everything.
            plan.groups.forEach { g ->
                val c = blockColor(g.block)
                Surface(Modifier.offset(g.rect.left.dp, g.rect.top.dp).size(g.rect.width.dp, g.rect.height.dp), shape = RoundedCornerShape(16.dp), color = c.copy(alpha = .06f), border = BorderStroke(1.dp, c.copy(alpha = .35f))) {}
            }
            // Wires.
            Canvas(Modifier.size((plan.right + 200).dp, (plan.bottom + 200).dp)) {
                val d = 1.dp.toPx()
                plan.wires.forEach { w ->
                    val a = w.from * d; val b = w.to * d
                    val path = Path().apply {
                        moveTo(a.x, a.y)
                        if (w.back) { val out = maxOf(a.x, b.x) + 36 * d; cubicTo(a.x, a.y + 30 * d, out, a.y + 30 * d, out, (a.y + b.y) / 2); cubicTo(out, b.y, out, b.y, b.x, b.y) }
                        else { val bend = maxOf(a.y, b.y - 40 * d); cubicTo(a.x, bend, b.x, bend, b.x, b.y) }
                    }
                    drawPath(path, wireColor, style = Stroke(2.2f * d, pathEffect = if (w.back) PathEffect.dashPathEffect(floatArrayOf(8 * d, 6 * d)) else null))
                    if (!w.back) drawCircle(wireColor, 3.2f * d, b)
                }
            }
            // Wire labels (Yes, Otherwise, Each time…), next to where each wire starts.
            plan.wires.filter { it.label != null }.forEach { w ->
                val at = if (w.back) Offset(maxOf(w.from.x, w.to.x) + 40, (w.from.y + w.to.y) / 2 - 8) else Offset(w.from.x + 6, w.from.y + 4)
                Text(w.label!!, Modifier.offset(at.x.dp, at.y.dp).background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // Nodes.
            plan.nodes.forEach { n -> key(n.block?.id ?: "start") {
                Box(Modifier.offset(n.x.dp, n.y.dp).size(NODE_W.dp, NODE_H.dp)) {
                    if (n.block == null) StartNode(trigger, onTrigger) else BpNodeCard(app, n.block, onEdit = { editing = n.block }, onMenu = { menuFor = n.block })
                }
            } }
            // Adding a step on a wire.
            plan.pluses.forEach { p ->
                Surface(onClick = { adding = p }, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.offset((p.at.x - 13).dp, (p.at.y - 13).dp).size(26.dp)) {
                    Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Add, "Add a step here", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary) }
                }
            }
        }
        Column(Modifier.align(Alignment.BottomEnd).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallFloatingActionButton(onClick = { scale = (scale * 1.25f).coerceAtMost(2.5f) }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) { Icon(Icons.Outlined.ZoomIn, "Zoom in") }
            SmallFloatingActionButton(onClick = { scale = (scale / 1.25f).coerceAtLeast(.3f) }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) { Icon(Icons.Outlined.ZoomOut, "Zoom out") }
            SmallFloatingActionButton(onClick = { fit() }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) { Icon(Icons.Outlined.FitScreen, "Fit to screen") }
        }
    }

    editing?.let { b -> BlockEditor(app, b, ctx, onDismiss = { editing = null }) { editing = null; change(Workflow.replace(blocks, b.id, listOf(it))) } }
    adding?.let { p -> AddStepFlow(app, ctx, onDismiss = { adding = null }) { new -> adding = null; change(insertAt(blocks, p.slot, new, p.depth)) } }
    menuFor?.let { b ->
        val disabled = Workflow.isDisabled(b)
        val actions = buildList {
            if (!disabled) add(MenuAction("Edit", Icons.Outlined.Edit) { menuFor = null; editing = b })
            add(MenuAction("Run this step", Icons.Outlined.PlayArrow) { menuFor = null; Workflow.slice(blocks, b.id, Workflow.SliceMode.Only)?.let { onTest(it, "this step") } })
            add(MenuAction("Run from here", Icons.Outlined.FastForward) { menuFor = null; Workflow.slice(blocks, b.id, Workflow.SliceMode.From)?.let { onTest(it, "from this step") } })
            add(MenuDivider)
            add(MenuAction("Duplicate", Icons.Outlined.FileCopy) { menuFor = null; change(Workflow.replace(blocks, b.id, listOf(Workflow.terminated(b), BlockMoves.duplicate(b)))) })
            add(MenuAction("Move up", Icons.Outlined.ArrowUpward) { menuFor = null; change(shift(blocks, b.id, -1)) })
            add(MenuAction("Move down", Icons.Outlined.ArrowDownward) { menuFor = null; change(shift(blocks, b.id, 1)) })
            if (b.kind != BlockKind.Section) add(MenuAction("Put in a section", Icons.Outlined.ViewAgenda) { menuFor = null; val indent = b.source().takeWhile { it == ' ' || it == '\t' }; change(Workflow.replace(blocks, b.id, listOf(Sections.wrap("New section", listOf(Workflow.terminated(b)), indent)))) })
            add(if (disabled) MenuAction("Enable step", Icons.Outlined.ToggleOn) { menuFor = null; change(Workflow.replace(blocks, b.id, Workflow.enable(b))) }
                else MenuAction("Disable step", Icons.Outlined.ToggleOff) { menuFor = null; change(Workflow.replace(blocks, b.id, listOf(Workflow.disable(b)))) })
            add(MenuDivider)
            add(MenuAction("Delete", Icons.Outlined.Delete, destructive = true) { menuFor = null; change(Workflow.replace(blocks, b.id, emptyList())) })
        }
        ActionMenu(true, { menuFor = null }, actions, title = blockTitle(if (disabled) Workflow.enable(b).singleOrNull() ?: b else b) { triggerLabel(it) })
    }
}

@Composable private fun StartNode(trigger: String, onClick: () -> Unit) {
    val info = triggerInfo(trigger)
    Surface(onClick = onClick, shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp, bottomStart = 14.dp, bottomEnd = 14.dp), color = Accent.Trigger.copy(alpha = .16f),
        border = BorderStroke(1.5.dp, Accent.Trigger.copy(alpha = .7f)), modifier = Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(info?.icon ?: Icons.Outlined.Bolt, null, tint = Accent.Trigger, modifier = Modifier.size(24.dp))
            Column(Modifier.padding(start = 12.dp)) {
                Text("START", style = MaterialTheme.typography.labelSmall, color = Accent.Trigger, fontWeight = FontWeight.SemiBold)
                Text(info?.label ?: triggerLabel(trigger), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun BpNodeCard(app: Autom8App, block: Block, onEdit: () -> Unit, onMenu: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val disabled = Workflow.isDisabled(block)
    val shown = if (disabled) Workflow.enable(block).singleOrNull() ?: block else block
    val color = if (disabled) Accent.Note else blockColor(shown)
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, color.copy(alpha = .6f)),
        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp)).combinedClickable(onClick = { if (disabled) onMenu() else onEdit() },
            onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onMenu() }, onLongClickLabel = "Step options")) {
        Column(Modifier.alpha(if (disabled) .55f else 1f)) {
            Row(Modifier.fillMaxWidth().background(color.copy(alpha = .22f)).padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(blockIcon(shown), null, tint = color, modifier = Modifier.size(15.dp))
                Text((if (disabled) "OFF · " else "") + kindLabel(shown).uppercase(), Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelSmall, color = color, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
            Text(blockTitle(shown) { triggerLabel(app.registry.symbols().find { s -> s.path == "events.types.$it" }?.canonical ?: it) },
                Modifier.padding(horizontal = 10.dp, vertical = 6.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
