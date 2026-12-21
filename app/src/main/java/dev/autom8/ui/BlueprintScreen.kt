package dev.autom8.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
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
 * three views always agree. Positions come from the structure; a block can also be dragged anywhere, and that nudge (with
 * everything inside the block) is kept per automation in settings ("blueprint.<id>"), keyed by the block's own text.
 */

private const val NODE_W = 232f
private const val NODE_H = 78f
private const val V_GAP = 54f
private const val H_GAP = 40f
private const val INDENT = 48f
private const val PAD = 14f

/** The keys of the blocks a point sits inside, outermost first: moving any of them moves the point. */
private typealias Chain = List<String>
private class BpNode(val block: Block?, val x: Float, val y: Float, val depth: Int, val chain: Chain)
private class BpWire(val from: Offset, val to: Offset, val label: String?, val back: Boolean = false, val fromChain: Chain = emptyList(), val toChain: Chain = emptyList())
/** A + between two steps: it follows both ends of its wire ([above] and [below]; below is empty after the last step). */
private class BpPlus(val at: Offset, val slot: BlockMoves.Slot, val depth: Int, val above: Chain, val below: Chain?)
private class BpGroup(val block: Block, val rect: Rect, val key: String, val chain: Chain)
private class Exit(val at: Offset, val label: String? = null, val chain: Chain = emptyList())
private class Placed(val width: Float, val bottom: Float, val exits: List<Exit>)

/** A key for each block that survives reading the Lua again: its kind and own text, plus how many came before with the same. */
private fun keysOf(blocks: List<Block>): Map<String, String> {
    val out = HashMap<String, String>(); val seen = HashMap<String, Int>()
    fun walk(list: List<Block>): Unit = list.forEach { b ->
        val base = b.kind.name + ":" + Integer.toHexString((if (b.children == null) b.code.trim() else b.header.trim()).hashCode())
        val n = seen.merge(base, 1, Int::plus)!!
        out[b.id] = "$base#$n"
        b.children?.let { kids -> walk(kids) }; walk(b.otherwise)
    }
    walk(blocks); return out
}

private class BpLayout(val keys: Map<String, String>) {
    val nodes = ArrayList<BpNode>(); val wires = ArrayList<BpWire>(); val pluses = ArrayList<BpPlus>(); val groups = ArrayList<BpGroup>()
    var right = 0f; var bottom = 0f

    private fun wire(from: List<Exit>, to: Offset, toChain: Chain) = from.forEach { wires += BpWire(it.at, to, it.label, fromChain = it.chain, toChain = toChain) }
    private fun grow(x: Float, y: Float) { right = maxOf(right, x); bottom = maxOf(bottom, y) }

    /** A list of steps from (x, y), fed by [inputs]. A + sits before each step and after the last. */
    fun list(blocks: List<Block>, parent: String?, otherwise: Boolean, x: Float, y: Float, inputs: List<Exit>, depth: Int, chain: Chain): Placed {
        var at = y; var exits = inputs; var width = NODE_W
        blocks.forEachIndexed { i, b ->
            pluses += BpPlus(Offset(x + NODE_W / 2, at - V_GAP / 2), BlockMoves.Slot(parent, otherwise, i), depth, exits.firstOrNull()?.chain ?: chain, chain + keys.getValue(b.id))
            val p = block(b, x, at, exits, depth, chain)
            width = maxOf(width, p.width); exits = p.exits; at = p.bottom + V_GAP
        }
        val last = Offset(x + NODE_W / 2, at - V_GAP / 2)
        pluses += BpPlus(last, BlockMoves.Slot(parent, otherwise, blocks.size), depth, exits.firstOrNull()?.chain ?: chain, null)
        // An empty branch still gets its wire (and label), ending at its +.
        if (blocks.isEmpty()) { wire(exits, Offset(last.x, last.y - 13), chain); exits = listOf(Exit(Offset(last.x, last.y + 13), chain = chain)); at += V_GAP / 2 }
        grow(x + width, at)
        return Placed(width, at - V_GAP / 2, exits)
    }

    private fun block(b: Block, x: Float, y: Float, inputs: List<Exit>, depth: Int, outer: Chain): Placed {
        val key = keys.getValue(b.id); val me = outer + key
        nodes += BpNode(b, x, y, depth, me)
        wire(inputs, Offset(x + NODE_W / 2, y), me)
        grow(x + NODE_W, y + NODE_H)
        val out = Offset(x + NODE_W / 2, y + NODE_H)
        val kids = b.children
        if (kids == null || Workflow.isDisabled(b)) return Placed(NODE_W, y + NODE_H, listOf(Exit(out, chain = me)))
        val top = y + NODE_H + V_GAP
        return when (b.kind) {
            BlockKind.Condition -> {
                val yes = list(kids, b.id, false, x, top, listOf(Exit(out, "Yes", me)), depth + 1, me)
                if (b.elseHeader.isNotEmpty()) {
                    val ox = x + yes.width + H_GAP
                    val no = list(b.otherwise, b.id, true, ox, top, listOf(Exit(Offset(x + NODE_W, y + NODE_H / 2), "Otherwise", me)), depth + 1, me)
                    Placed(yes.width + H_GAP + no.width, maxOf(yes.bottom, no.bottom), yes.exits + no.exits)
                } else Placed(yes.width, yes.bottom, yes.exits + Exit(Offset(x + 14, y + NODE_H), "No", me))
            }
            BlockKind.Loop, BlockKind.Function, BlockKind.Event -> {
                val label = when (b.kind) { BlockKind.Loop -> "Each time"; BlockKind.Function -> "When called"; else -> "When it happens" }
                val body = list(kids, b.id, false, x + INDENT, top, listOf(Exit(out, label, me)), depth + 1, me)
                if (b.kind == BlockKind.Loop) body.exits.forEach { wires += BpWire(it.at, Offset(x + NODE_W, y + NODE_H / 2), "Again", back = true, fromChain = it.chain, toChain = me) }
                if (b.kind != BlockKind.Loop) groups += BpGroup(b, Rect(x - PAD, y - PAD, x + INDENT + body.width + PAD, body.bottom + PAD), key, me)
                Placed(INDENT + body.width, body.bottom, listOf(Exit(Offset(x + 14, y + NODE_H), if (b.kind == BlockKind.Loop) "Then" else null, me)))
            }
            else -> {   // a section: its steps run in line, inside a frame
                val body = list(kids, b.id, false, x, top, listOf(Exit(out, chain = me)), depth + 1, me)
                groups += BpGroup(b, Rect(x - PAD, y - PAD, x + body.width + PAD, body.bottom + PAD), key, me)
                Placed(body.width, body.bottom, body.exits)
            }
        }
    }
}

private const val START = "start"

private fun layout(blocks: List<Block>): BpLayout = BpLayout(keysOf(blocks)).apply {
    nodes += BpNode(null, 0f, 0f, 0, listOf(START))
    list(blocks, null, false, 0f, NODE_H + V_GAP, listOf(Exit(Offset(NODE_W / 2, NODE_H), chain = listOf(START))), 0, emptyList())
}

/** Where each moved block was put, in dp from where the layout puts it. */
private fun loadMoves(app: Autom8App, id: String): Map<String, Offset> = (app.db.get("settings", "blueprint.$id") as? Map<*, *>).orEmpty().mapNotNull { (k, v) ->
    val xy = (v as? List<*>)?.mapNotNull { (it as? Number)?.toFloat() } ?: return@mapNotNull null
    if (xy.size == 2) k.toString() to Offset(xy[0], xy[1]) else null
}.toMap()

private fun saveMoves(app: Autom8App, id: String, moves: Map<String, Offset>) {
    val kept = moves.filterValues { it != Offset.Zero }
    if (kept.isEmpty()) app.db.removeValue("settings", "blueprint.$id") else app.db.set("settings", "blueprint.$id", kept.mapValues { listOf(it.value.x.toDouble(), it.value.y.toDouble()) })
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
@Composable internal fun BlueprintScreen(app: Autom8App, id: String, source: String, trigger: String, onTrigger: () -> Unit, onTest: (String, String) -> Unit, onSource: (String) -> Unit) {
    val blocks = remember(source) { Workflow.parse(source) }
    val ctx = remember(source, trigger) { FlowContext(app, trigger, Variables.declared(source), Functions.defined(source), source) }
    val plan = remember(blocks) { layout(blocks) }
    val density = LocalDensity.current
    var scale by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var fitted by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Block?>(null) }
    var adding by remember { mutableStateOf<BpPlus?>(null) }
    var menuFor by remember { mutableStateOf<Block?>(null) }
    val moves = remember(id) { mutableStateMapOf<String, Offset>().apply { putAll(loadMoves(app, id)) } }
    fun moved(chain: Chain): Offset { var o = Offset.Zero; chain.forEach { k -> moves[k]?.let { o += it } }; return o }
    // The area everything takes up once moved blocks are where they were put.
    val bounds = run {
        var r = Rect(0f, 0f, plan.right, plan.bottom)
        plan.nodes.forEach { n -> val o = moved(n.chain); r = Rect(minOf(r.left, n.x + o.x), minOf(r.top, n.y + o.y), maxOf(r.right, n.x + o.x + NODE_W), maxOf(r.bottom, n.y + o.y + NODE_H)) }
        r
    }
    fun change(next: List<Block>) = onSource(Workflow.source(next))
    fun fit() {
        if (size.width == 0 || size.height == 0) return
        val px = with(density) { 1.dp.toPx() }
        // Fits the width, and in landscape (a short, wide screen) the height too.
        val sw = size.width / ((bounds.width + 2 * PAD + 24) * px)
        val sh = size.height / ((bounds.height + 2 * PAD + 48) * px)
        scale = (if (size.width > size.height) minOf(sw, maxOf(sh, .5f)) else sw).coerceIn(.35f, 1f)
        pan = Offset((size.width - (bounds.left + bounds.right) * px * scale) / 2f, 24 * px - bounds.top * px * scale)
    }
    LaunchedEffect(size, plan) {
        if (size.width == 0) return@LaunchedEffect
        // First time, on turning the phone, and whenever the flow grows past the sides of the screen.
        val px = with(density) { 1.dp.toPx() }
        if (!fitted || pan.x + (bounds.right + PAD) * px * scale > size.width || pan.x + bounds.left * px * scale < 0) { fit(); fitted = true }
    }
    var lastSize by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(size) { if (lastSize != IntSize.Zero && (lastSize.width > lastSize.height) != (size.width > size.height)) fit(); lastSize = size }
    /** Drags a block (and what is inside it) anywhere; kept when the finger lifts. */
    fun Modifier.movable(key: String, x: Float, y: Float, outer: Chain) = pointerInput(key) {
        detectDragGestures(onDragEnd = { saveMoves(app, id, moves) }, onDragCancel = { saveMoves(app, id, moves) }) { change, amount ->
            change.consume()
            val step = amount / (density.density * scale)
            val base = moved(outer)
            var next = (moves[key] ?: Offset.Zero) + step
            // Not past the top or left edge of the board, where it could no longer be touched.
            next = Offset(maxOf(next.x, -(x + base.x)), maxOf(next.y, -(y + base.y)))
            moves[key] = next
        }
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
            .requiredSize((bounds.right + 200).dp, (bounds.bottom + 200).dp)) {
            // Groups behind everything: around their steps, wherever those were moved.
            plan.groups.forEach { g ->
                val c = blockColor(g.block)
                val inside = plan.nodes.filter { g.key in it.chain }
                val r = if (inside.isEmpty()) g.rect.translate(moved(g.chain)) else inside.map { n -> val o = moved(n.chain); Rect(n.x + o.x, n.y + o.y, n.x + o.x + NODE_W, n.y + o.y + NODE_H) }
                    .reduce { a, b -> Rect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom)) }.inflate(PAD)
                Surface(Modifier.offset(r.left.dp, r.top.dp).size(r.width.dp, r.height.dp), shape = RoundedCornerShape(16.dp), color = c.copy(alpha = .06f), border = BorderStroke(1.dp, c.copy(alpha = .35f))) {}
            }
            // Wires.
            Canvas(Modifier.size((bounds.right + 200).dp, (bounds.bottom + 200).dp)) {
                val d = 1.dp.toPx()
                plan.wires.forEach { w ->
                    var a = (w.from + moved(w.fromChain)) * d; var b = (w.to + moved(w.toChain)) * d
                    // A step moved beside or above the one before it: the wire joins their sides instead of passing under a card.
                    val sideways = !w.back && b.y < a.y + 12 * d
                    if (sideways) {
                        val dir = if (b.x >= a.x) 1f else -1f
                        a = Offset(a.x + dir * NODE_W / 2 * d, a.y - NODE_H / 2 * d); b = Offset(b.x - dir * NODE_W / 2 * d, b.y + NODE_H / 2 * d)
                    }
                    val path = Path().apply {
                        moveTo(a.x, a.y)
                        if (sideways) { val mid = (a.x + b.x) / 2; cubicTo(mid, a.y, mid, b.y, b.x, b.y) }
                        else if (w.back) { val out = maxOf(a.x, b.x) + 36 * d; cubicTo(a.x, a.y + 30 * d, out, a.y + 30 * d, out, (a.y + b.y) / 2); cubicTo(out, b.y, out, b.y, b.x, b.y) }
                        else { val bend = maxOf(a.y, b.y - 40 * d); cubicTo(a.x, bend, b.x, bend, b.x, b.y) }
                    }
                    drawPath(path, wireColor, style = Stroke(2.2f * d, pathEffect = if (w.back) PathEffect.dashPathEffect(floatArrayOf(8 * d, 6 * d)) else null))
                    if (!w.back) drawCircle(wireColor, 3.2f * d, b)
                }
            }
            // Wire labels (Yes, Otherwise, Each time…), next to where each wire starts.
            plan.wires.filter { it.label != null }.forEach { w ->
                val f = w.from + moved(w.fromChain); val t = w.to + moved(w.toChain)
                val at = if (w.back) Offset(maxOf(f.x, t.x) + 40, (f.y + t.y) / 2 - 8) else Offset(f.x + 6, f.y + 4)
                Text(w.label!!, Modifier.offset(at.x.dp, at.y.dp).background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // Nodes.
            plan.nodes.forEach { n -> key(n.block?.id ?: "start") {
                val o = moved(n.chain)
                Box(Modifier.offset((n.x + o.x).dp, (n.y + o.y).dp).size(NODE_W.dp, NODE_H.dp).movable(n.chain.last(), n.x, n.y, n.chain.dropLast(1))) {
                    if (n.block == null) StartNode(trigger, onTrigger) else BpNodeCard(app, n.block, onEdit = { editing = n.block }, onMenu = { menuFor = n.block })
                }
            } }
            // Adding a step on a wire.
            plan.pluses.forEach { p ->
                val at = p.at + (moved(p.above) + moved(p.below ?: p.above)) / 2f
                Surface(onClick = { adding = p }, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.offset((at.x - 13).dp, (at.y - 13).dp).size(26.dp)) {
                    Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Add, "Add a step here", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary) }
                }
            }
        }
        // Zoom, fit and tidy: a column on a tall screen, a row on a short (sideways) one.
        val buttons: @Composable () -> Unit = {
            SmallFloatingActionButton(onClick = { scale = (scale * 1.25f).coerceAtMost(2.5f) }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) { Icon(Icons.Outlined.ZoomIn, "Zoom in") }
            SmallFloatingActionButton(onClick = { scale = (scale / 1.25f).coerceAtLeast(.3f) }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) { Icon(Icons.Outlined.ZoomOut, "Zoom out") }
            SmallFloatingActionButton(onClick = { fit() }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) { Icon(Icons.Outlined.FitScreen, "Fit to screen") }
            if (moves.isNotEmpty()) SmallFloatingActionButton(onClick = { moves.clear(); saveMoves(app, id, moves); fit() }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) { Icon(Icons.Outlined.AutoFixHigh, "Tidy up: put every block back in line") }
        }
        if (shortScreen()) Row(Modifier.align(Alignment.BottomEnd).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons() }
        else Column(Modifier.align(Alignment.BottomEnd).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { buttons() }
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
