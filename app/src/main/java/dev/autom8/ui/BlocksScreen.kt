@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
package dev.autom8.ui

import androidx.compose.foundation.*
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.outlined.KeyboardReturn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.core.Capability
import dev.autom8.workflow.*
import kotlinx.coroutines.delay

/** Copied step, kept for the whole app session so steps can be pasted into another automation. */
internal object BlockClipboard { var block by mutableStateOf<Block?>(null) }

/** Everything a block card can ask the canvas to do. */
internal class BlockActions(
    val onTest: (String, Workflow.SliceMode) -> Unit,
    val onVariables: () -> Unit,
)
internal val LocalBlockActions = staticCompositionLocalOf<BlockActions> { error("No block actions") }

@Composable internal fun BlocksScreen(app: Autom8App, automationId: String, source: String, trigger: String, onTrigger: () -> Unit, onTriggerOptions: () -> Unit = {}, onTest: (String, String) -> Unit, onSource: (String) -> Unit) {
    val blocks = remember(source) { Workflow.parse(source) }
    val drag = remember { BlockDrag() }; drag.blocks = blocks; drag.commit = { onSource(Workflow.source(it)) }
    val scroll = rememberScrollState(); var canvas by remember { mutableStateOf(Rect.Zero) }
    val collapsed = remember(automationId) { mutableStateMapOf<String, Boolean>().apply { (app.db.get("settings", "collapsed.$automationId") as? List<*>)?.forEach { put(it.toString(), true) } } }
    LaunchedEffect(automationId) { snapshotFlow { collapsed.filterValues { it }.keys.sorted() }.collect { app.db.set("settings", "collapsed.$automationId", it.ifEmpty { null }) } }
    var compact by remember { mutableStateOf(app.db.get("settings", "blocksCompact") == true) }
    var outline by remember { mutableStateOf(false) }
    val positions = remember { mutableStateMapOf<Int, Float>() }
    val scope = rememberCoroutineScope()
    fun containerPaths(list: List<Block>, path: String): List<String> = list.flatMapIndexed { i, b -> if (b.children == null) emptyList() else listOf("$path/$i") + containerPaths(b.children, "$path/$i/c") + containerPaths(b.otherwise, "$path/$i/o") }
    val ctx = remember(source, trigger) { FlowContext(app, trigger, Variables.declared(source), Functions.defined(source), source) }
    var variables by remember { mutableStateOf(false) }
    LaunchedEffect(drag.id) {
        while (drag.id != null) {
            val y = drag.point.y
            val speed = when { y < canvas.top + 90f -> -18f; y > canvas.bottom - 100f -> 18f; else -> 0f }
            if (speed != 0f) { scroll.scrollBy(speed); drag.update() }
            delay(16)
        }
    }
    val actions = remember(blocks) {
        BlockActions(onTest = { id, mode -> Workflow.slice(blocks, id, mode)?.let { onTest(it, when (mode) { Workflow.SliceMode.Only -> "this step"; Workflow.SliceMode.From -> "from this step"; Workflow.SliceMode.UpTo -> "up to this step" }) } },
            onVariables = { variables = true })
    }
    CompositionLocalProvider(LocalBlockDrag provides drag, LocalBlockActions provides actions) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { canvas = it.boundsInRoot() }) {
            // Centred column so the canvas stays readable in landscape and on tablets.
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp, 8.dp, 16.dp, 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        AssistChip(onClick = { variables = true }, label = { Text("Variables · ${ctx.variables.size}") }, leadingIcon = { Icon(Icons.Outlined.DataObject, null, Modifier.size(18.dp), tint = Accent.Variable) })
                        if (blocks.size > 3) AssistChip(onClick = { outline = true }, label = { Text("Outline") }, leadingIcon = { Icon(Icons.Outlined.Toc, null, Modifier.size(18.dp)) })
                        FilterChip(compact, { compact = !compact; app.db.set("settings", "blocksCompact", compact) }, label = { Text("Compact") }, leadingIcon = { Icon(Icons.Outlined.DensitySmall, null, Modifier.size(18.dp)) })
                        val paths = containerPaths(blocks, "")
                        if (paths.isNotEmpty()) {
                            val allCollapsed = paths.all { collapsed[it] == true }
                            AssistChip(onClick = { if (allCollapsed) collapsed.clear() else paths.forEach { collapsed[it] = true } }, label = { Text(if (allCollapsed) "Expand all" else "Collapse all") },
                                leadingIcon = { Icon(if (allCollapsed) Icons.Outlined.UnfoldMore else Icons.Outlined.UnfoldLess, null, Modifier.size(18.dp)) })
                        }
                        BlockClipboard.block?.let { clip ->
                            AssistChip(onClick = { onSource(Workflow.source(Workflow.insert(blocks, blocks.size, BlockMoves.duplicate(clip), 0))) }, label = { Text("Paste at end") }, leadingIcon = { Icon(Icons.Outlined.ContentPaste, null, Modifier.size(18.dp)) })
                        }
                    }
                    TriggerHat(trigger, dev.autom8.runtime.TriggerOptions.summaryFor(app, trigger, automationId), onTrigger, if (trigger in TriggersWithOptions) onTriggerOptions else null)
                    ExtraTriggers(app, automationId)
                    Box(Modifier.padding(start = 22.dp).width(3.dp).height(10.dp).background(Accent.Trigger.copy(alpha = .5f)))
                    CompositionLocalProvider(LocalCompactBlocks provides compact, LocalTopPositions provides { i, y -> positions[i] = y + scroll.value - canvas.top }) {
                        BlockList(app, ctx, blocks, 0, "", collapsed) { onSource(Workflow.source(it)) }
                    }
                    if (blocks.isEmpty()) Text("Add the first step: what should happen when this runs?", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                    else Text("Tap a step to edit it. Hold it for more options, or hold ⠿ to drag.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
                    Spacer(Modifier.height(72.dp))
                }
            }
            if (drag.id != null) Surface(Modifier.align(Alignment.BottomCenter).padding(16.dp), shape = RoundedCornerShape(3.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                Text(if (drag.target != null) "Release to drop here" else "Drag onto a highlighted gap", Modifier.padding(14.dp), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
    if (variables) VariablesSheet(app, automationId, source, blocks, onDismiss = { variables = false }) { onSource(it) }
    if (outline) OutlineSheet(blocks, onDismiss = { outline = false }) { i ->
        outline = false
        val path = "/$i"; collapsed.remove(path)
        scope.launch { positions[i]?.let { scroll.animateScrollTo((it - 120f).toInt().coerceAtLeast(0)) } }
    }
}

internal val LocalCompactBlocks = compositionLocalOf { false }
/** Reports each top-level block's position (index, y in window) so the outline can jump to it. */
private val LocalTopPositions = compositionLocalOf<(Int, Float) -> Unit> { { _, _ -> } }

/** Every top-level step, section and function, to jump straight to one. */
@Composable private fun OutlineSheet(blocks: List<Block>, onDismiss: () -> Unit, onJump: (Int) -> Unit) {
    ModalBottomSheet(sheetState = sheetState(), onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerLow, dragHandle = { BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.primary.copy(alpha = .5f)) }) {
        Text("Outline", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp))
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 32.dp)) {
            itemsIndexed(blocks) { i, b ->
                val c = blockColor(b)
                Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable { onJump(i) }.padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(28.dp))
                    Icon(blockIcon(b), null, tint = c, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(blockTitle(b) { it }, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (b.children != null) Text("${kindLabel(b)} · ${countSteps(b)} steps", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** The automation's trigger, drawn as the hat block every flow starts with. */
@Composable private fun TriggerHat(trigger: String, summary: String?, onClick: () -> Unit, onOptions: (() -> Unit)?) {
    val info = triggerInfo(trigger)
    Surface(onClick = onClick, shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 10.dp, bottomEnd = 10.dp), color = Accent.Trigger.copy(alpha = .16f), border = BorderStroke(1.dp, Accent.Trigger.copy(alpha = .55f)), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBadge(info.icon, Accent.Trigger, 36)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text("WHEN", style = MaterialTheme.typography.labelSmall, color = Accent.Trigger, fontWeight = FontWeight.Bold)
                Text(info.label, style = MaterialTheme.typography.titleMedium)
                summary?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                info.requirement?.let { Text("Needs $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            if (onOptions != null) IconButton(onClick = onOptions) { Icon(Icons.Outlined.Tune, "Trigger settings", tint = MaterialTheme.colorScheme.primary) }
            Text("Change", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable internal fun TriggerSheet(current: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    ModalBottomSheet(sheetState = sheetState(), onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        LazyColumn(Modifier.padding(horizontal = 16.dp).widthIn(max = 760.dp).align(Alignment.CenterHorizontally), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
                    IconBadge(Icons.Outlined.Bolt, Accent.Trigger, 44)
                    Column(Modifier.padding(start = 14.dp)) {
                        Text("TRIGGER", style = MaterialTheme.typography.labelSmall, color = Accent.Trigger, fontWeight = FontWeight.SemiBold)
                        Text("When should this run?", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    }
                }
                Text("Run and the test button always work too: they start the flow by hand.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
            }
            Triggers.groupBy { it.group }.forEach { (group, list) ->
            item(key = "h-$group") { SectionHeader(group) }
            items(list, key = { it.canonical }) { t ->
                val selected = t.canonical == current
                Surface(onClick = { onPick(t.canonical) }, shape = MaterialTheme.shapes.medium, color = if (selected) Accent.Trigger.copy(alpha = .16f) else MaterialTheme.colorScheme.surfaceContainer, border = if (selected) BorderStroke(1.dp, Accent.Trigger) else null) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconBadge(t.icon, Accent.Trigger, 36)
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(t.label, style = MaterialTheme.typography.titleSmall)
                            Text(t.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            t.requirement?.let { StatusPill("Needs $it", Accent.Trigger, Modifier.padding(top = 4.dp)) }
                        }
                        if (selected) Icon(Icons.Outlined.CheckCircle, null, tint = Accent.Trigger)
                    }
                }
            }
            }
        }
    }
}

@Composable private fun BlockList(app: Autom8App, ctx: FlowContext, blocks: List<Block>, depth: Int, path: String, collapsed: MutableMap<String, Boolean>, parent: String? = null, otherwise: Boolean = false, onChange: (List<Block>) -> Unit) {
    var insertAt by remember { mutableStateOf<Int?>(null) }
    blocks.forEachIndexed { index, block ->
        key(block.id) {
            SnapSlot(parent, otherwise, index)
            val report = LocalTopPositions.current
            Box(if (depth == 0) Modifier.onGloballyPositioned { report(index, it.boundsInRoot().top) } else Modifier) {
            BlockCard(app, ctx, block, depth, "$path/$index", collapsed,
                canMoveUp = index > 0, canMoveDown = index < blocks.lastIndex,
                onReplace = { onChange(blocks.toMutableList().apply { set(index, it) }) },
                onReplaceMany = { replacement -> onChange(blocks.toMutableList().apply { removeAt(index); addAll(index, replacement.map { Workflow.reindent(it, depth) }) }) },
                onDelete = { onChange(blocks.filterIndexed { i, _ -> i != index }) },
                onInsertBlock = { b, below -> onChange(Workflow.insert(blocks, index + if (below) 1 else 0, b, depth)) },
                onMove = { delta -> val next = blocks.toMutableList(); val item = next.removeAt(index); next.add(index + delta, item); onChange(next.mapIndexed { i, b -> if (i < next.lastIndex) Workflow.terminated(b) else b }) },
                onInsert = { below -> insertAt = index + if (below) 1 else 0 })
            }
        }
    }
    SnapSlot(parent, otherwise, blocks.size)
    AddStepButton(if (depth == 0) (if (blocks.isEmpty()) "Add a step" else "Add step") else "Add step here", depth > 0) { insertAt = blocks.size }
    insertAt?.let { at -> AddStepFlow(app, ctx, onDismiss = { insertAt = null }) { new -> insertAt = null; onChange(Workflow.insert(blocks, at, new, depth)) } }
}

@Composable private fun AddStepButton(label: String, compact: Boolean, onClick: () -> Unit) {
    if (compact) TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 8.dp)) { Icon(Icons.Outlined.Add, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text(label, style = MaterialTheme.typography.labelMedium) }
    else OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(top = 4.dp), shape = MaterialTheme.shapes.medium) { Icon(Icons.Outlined.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(label) }
}

@Composable private fun BlockCard(
    app: Autom8App, ctx: FlowContext, block: Block, depth: Int, path: String, collapsed: MutableMap<String, Boolean>,
    canMoveUp: Boolean, canMoveDown: Boolean,
    onReplace: (Block) -> Unit, onReplaceMany: (List<Block>) -> Unit, onDelete: () -> Unit, onInsertBlock: (Block, Boolean) -> Unit, onMove: (Int) -> Unit, onInsert: (Boolean) -> Unit
) {
    var edit by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val actions = LocalBlockActions.current
    val disabled = Workflow.isDisabled(block)
    val shown = if (disabled) Workflow.enable(block).singleOrNull() ?: block else block
    val color = if (disabled) Accent.Note else blockColor(shown)
    val container = block.children != null && depth < 12
    val isCollapsed = collapsed[path] == true
    val eventSymbol = if (block.kind == BlockKind.Event) app.registry.symbols().find { it.path == "events.types." + block.title() } else null
    val menuActions = buildList {
        if (!disabled) add(MenuAction("Edit", Icons.Outlined.Edit) { edit = true })
        add(MenuAction("Run this step", Icons.Outlined.PlayArrow) { actions.onTest(block.id, Workflow.SliceMode.Only) })
        add(MenuAction("Run from here", Icons.Outlined.FastForward) { actions.onTest(block.id, Workflow.SliceMode.From) })
        add(MenuAction("Run up to here", Icons.Outlined.SkipNext) { actions.onTest(block.id, Workflow.SliceMode.UpTo) })
        add(MenuDivider)
        add(MenuAction("Add step above", Icons.Outlined.VerticalAlignTop) { onInsert(false) })
        add(MenuAction("Add step below", Icons.Outlined.VerticalAlignBottom) { onInsert(true) })
        add(MenuAction("Copy", Icons.Outlined.ContentCopy) { BlockClipboard.block = block })
        BlockClipboard.block?.let { clip -> add(MenuAction("Paste below", Icons.Outlined.ContentPaste) { onInsertBlock(BlockMoves.duplicate(clip), true) }) }
        add(MenuAction("Duplicate", Icons.Outlined.FileCopy) { onInsertBlock(BlockMoves.duplicate(block), true) })
        if (block.kind == BlockKind.Section) {
            add(MenuAction("Rename section", Icons.Outlined.DriveFileRenameOutline) { edit = true })
            add(MenuAction("Ungroup", Icons.Outlined.UnfoldMore) { onReplaceMany(block.children.orEmpty()) })
        } else add(MenuAction("Put in a section", Icons.Outlined.ViewAgenda) { val indent = block.source().takeWhile { it == ' ' || it == '\t' }; onReplace(Sections.wrap("New section", listOf(Workflow.terminated(block)), indent)) })
        add(MenuAction("Move up", Icons.Outlined.ArrowUpward, enabled = canMoveUp) { onMove(-1) })
        add(MenuAction("Move down", Icons.Outlined.ArrowDownward, enabled = canMoveDown) { onMove(1) })
        add(if (disabled) MenuAction("Enable step", Icons.Outlined.ToggleOn) { onReplaceMany(Workflow.enable(block)) } else MenuAction("Disable step", Icons.Outlined.ToggleOff) { onReplace(Workflow.disable(block)) })
        if (block.kind == BlockKind.Event && block.children != null) add(MenuAction("Unwrap steps", Icons.Outlined.UnfoldMore) { onReplaceMany(block.children) })
        add(MenuAction("Variables…", Icons.Outlined.DataObject) { actions.onVariables() })
        add(MenuDivider)
        add(MenuAction("Delete", Icons.Outlined.Delete, destructive = true, onClick = onDelete))
    }
    Box {
        Surface(shape = SnapBlockShape, color = color.copy(alpha = if (disabled) .05f else .10f), border = BorderStroke(1.dp, color.copy(alpha = if (disabled) .25f else .45f)),
            modifier = Modifier.fillMaxWidth().pressScale(.985f).animateContentSize(androidx.compose.animation.core.spring(stiffness = 500f)).clip(SnapBlockShape).combinedClickable(onClick = { if (disabled) menu = true else edit = true }, onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true }, onLongClickLabel = "Step options")) {
            val compact = LocalCompactBlocks.current
            Column(Modifier.padding(start = 2.dp, end = 4.dp, top = if (compact) 2.dp else 6.dp, bottom = if (compact) 8.dp else 14.dp).alpha(if (disabled) .55f else 1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DragHandle(block)
                    Icon(blockIcon(shown), null, tint = color, modifier = Modifier.size(20.dp))
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        if (!compact || disabled) Text(if (disabled) "DISABLED · " + kindLabel(shown).uppercase() else kindLabel(block).uppercase(), style = MaterialTheme.typography.labelSmall, color = color, fontWeight = FontWeight.SemiBold)
                        Text(blockTitle(shown) { triggerLabel(app.registry.symbols().find { s -> s.path == "events.types.$it" }?.canonical ?: it) },
                            style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleSmall, maxLines = if (compact) 1 else 3, overflow = TextOverflow.Ellipsis,
                            fontFamily = if (shown.kind == BlockKind.Lua) FontFamily.Monospace else null)
                    }
                    if (container) IconButton(onClick = { collapsed[path] = !isCollapsed }, modifier = Modifier.size(36.dp)) { Icon(if (isCollapsed) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess, if (isCollapsed) "Expand" else "Collapse", Modifier.size(20.dp)) }
                    IconButton(onClick = { menu = true }, modifier = Modifier.size(36.dp)) { Icon(Icons.Outlined.MoreVert, "Block options", Modifier.size(20.dp)) }
                }
                val summary = when (shown.kind) {
                    BlockKind.Action -> actionSummary(shown).takeIf { it.isNotBlank() && shown.title() != "time.sleep" }
                    BlockKind.Variable -> if (callIn(shown.code) != null) actionSummary(shown).takeIf { it.isNotBlank() } else null
                    BlockKind.Lua -> shown.code.trim().lines().take(4).joinToString("\n")
                    else -> null
                }
                summary?.takeIf { !compact }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis,
                        fontFamily = if (shown.kind == BlockKind.Lua) FontFamily.Monospace else null, modifier = Modifier.padding(start = 70.dp, end = 12.dp))
                }
                if (eventSymbol != null && eventSymbol.canonical != ctx.trigger) Callout("Only runs when the trigger is “${triggerLabel(eventSymbol.canonical)}”, but this flow's trigger is “${triggerLabel(ctx.trigger)}”.",
                    Modifier.padding(start = 12.dp, end = 8.dp, top = 6.dp), icon = Icons.Outlined.Warning, color = Accent.Trigger, action = "Unwrap") { onReplaceMany(block.children.orEmpty()) }
                androidx.compose.animation.AnimatedVisibility(container && !isCollapsed, enter = AppearEnter, exit = AppearExit) {
                    Column(Modifier.padding(start = 24.dp, top = 8.dp, end = 4.dp).drawBehind { drawRect(color.copy(alpha = .45f), Offset(-12.dp.toPx(), 0f), androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height)) }) {
                        BlockList(app, ctx, block.children!!, depth + 1, "$path/c", collapsed, block.id) { onReplace(block.copy(children = it)) }
                        if (block.elseHeader.isNotEmpty()) {
                            Text("OTHERWISE", style = MaterialTheme.typography.labelSmall, color = color, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
                            BlockList(app, ctx, block.otherwise, depth + 1, "$path/o", collapsed, block.id, true) { onReplace(block.copy(otherwise = it)) }
                        }
                    }
                }
                if (container && isCollapsed) Text("${countSteps(block)} step${if (countSteps(block) == 1) "" else "s"} hidden", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 70.dp))
            }
        }
        Box(Modifier.align(Alignment.TopEnd)) { ActionMenu(menu, { menu = false }, menuActions) }
    }
    if (edit) BlockEditor(app, block, ctx, onDismiss = { edit = false }) { edit = false; onReplace(it) }
}
private fun countSteps(b: Block): Int = (b.children.orEmpty() + b.otherwise).sumOf { 1 + countSteps(it) }

/** Routes a block to the most specific editor that can represent it losslessly. */
@Composable internal fun BlockEditor(app: Autom8App, block: Block, ctx: FlowContext, onDismiss: () -> Unit, onSave: (Block) -> Unit) {
    fun capability(path: String?): Capability? = path?.let { p -> app.registry.capabilities().find { it.path == p } }
    when {
        block.kind == BlockKind.Event && block.children != null -> EventDialog(app, block, onDismiss, onSave)
        block.kind == BlockKind.Condition && block.children != null -> ConditionDialog(block, ctx, onDismiss, onSave)
        block.kind == BlockKind.Loop && block.children != null -> LoopDialog(block, ctx, onDismiss, onSave)
        block.kind == BlockKind.Comment -> NoteDialog(block, onDismiss, onSave)
        block.kind == BlockKind.Section && block.children != null -> SectionDialog(block, onDismiss, onSave)
        block.kind == BlockKind.Function && block.children != null -> FunctionDialog(block, onDismiss, onSave)
        (block.kind == BlockKind.Action || block.kind == BlockKind.Variable) && callIn(block.code) == null && userCall(block.code) != null -> CallFunctionDialog(block, ctx, onDismiss, onSave)
        block.kind == BlockKind.Lua && Regex("^\\s*return(\\s|$)").containsMatchIn(block.code) && !block.code.trim().contains('\n') -> ReturnDialog(block, ctx, onDismiss, onSave)
        block.kind == BlockKind.Action && parseLog(block.code) != null -> LogDialog(block, ctx, onDismiss, onSave)
        (block.kind == BlockKind.Action || block.kind == BlockKind.Variable) && capability(callIn(block.code)) != null ->
            ActionForm(app, capability(callIn(block.code))!!, block.code, ctx, onDismiss) { onSave(block.copy(code = it + "\n")) }
        block.kind == BlockKind.Variable && (Variables.parseAssignment(block.code) != null) -> VariableDialog(block, ctx, onDismiss, onSave)
        else -> LuaDialog(app, block, onDismiss, ctx.trigger, onSave)
    }
}

// ---------------------------------------------------------------- Palette

private data class Starter(val title: String, val body: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val color: Color, val make: () -> Block)

private val starters = listOf(
    Starter("If", "Only run steps when something is true", Icons.Outlined.CallSplit, Accent.Logic) { Block(kind = BlockKind.Condition, header = "if  then\n", children = emptyList(), footer = "end\n") },
    Starter("If / otherwise", "Choose between two sets of steps", Icons.Outlined.AltRoute, Accent.Logic) { Block(kind = BlockKind.Condition, header = "if  then\n", children = emptyList(), elseHeader = "else\n", footer = "end\n") },
    Starter("Repeat", "Run steps a number of times", Icons.Outlined.Repeat, Accent.Loop) { Block(kind = BlockKind.Loop, header = "for i = 1, 3 do\n", children = emptyList(), footer = "end\n") },
    Starter("For each", "Run steps for every item in a list", Icons.Outlined.FormatListBulleted, Accent.Loop) { Block(kind = BlockKind.Loop, header = "for _, item in ipairs(items) do\n", children = emptyList(), footer = "end\n") },
    Starter("While", "Keep repeating while something is true", Icons.Outlined.Loop, Accent.Loop) { Block(kind = BlockKind.Loop, header = "while  do\n", children = emptyList(), footer = "end\n") },
    Starter("Section", "A named group of steps you can fold away", Icons.Outlined.ViewAgenda, Accent.Note) { Sections.wrap("New section", emptyList()) },
    Starter("Function", "Name a set of steps to reuse, with inputs", Icons.Outlined.Functions, Accent.Function) { Block(kind = BlockKind.Function, header = "local function myFunction(value)\n", children = emptyList(), footer = "end\n") },
    Starter("Call function", "Run one of this flow's functions", Icons.Outlined.Functions, Accent.Function) { Block(kind = BlockKind.Variable, code = "myFunction()\n") },
    Starter("Return", "Finish a function and give back a value", Icons.AutoMirrored.Outlined.KeyboardReturn, Accent.Function) { Block(kind = BlockKind.Lua, code = "return value\n") },
    Starter("Set variable", "Store a value to use later", Icons.Outlined.DataObject, Accent.Variable) { Block(kind = BlockKind.Variable, code = "local value = 0\n") },
    Starter("Change variable", "Add to a number variable", Icons.Outlined.PlusOne, Accent.Variable) { Block(kind = BlockKind.Variable, code = "value = (value or 0) + 1\n") },
    Starter("Calculate", "Maths, text joining or bitwise operations into a variable", Icons.Outlined.Calculate, Accent.Variable) { Block(kind = BlockKind.Variable, code = "local result = value + 1\n") },
    Starter("Text with values", "Build text like `Hi {name}` without ..", Icons.Outlined.TextFields, Accent.Variable) { Block(kind = BlockKind.Variable, code = "local message = `Battery is {device.battery().percent}%`\n") },
    Starter("Random number", "Pick a random number, item or chance", Icons.Outlined.Casino, Accent.Variable) { Block(kind = BlockKind.Variable, code = "local roll = random.int(1, 6)\n") },
    Starter("Ask for input", "Ask for text, a number, a choice, a photo, audio or a file", Icons.Outlined.QuestionAnswer, Accent.Variable) { Block(kind = BlockKind.Variable, code = "local answer = input.ask({prompt = \"What should I do?\", kind = input.Kind.Text})\n") },
    Starter("Wait", "Pause before the next step", Icons.Outlined.HourglassTop, Accent.Note) { Block(kind = BlockKind.Action, code = "time.sleep(1)\n") },
    Starter("Write to log", "Record one or more values in Activity", Icons.AutoMirrored.Outlined.Notes, Accent.Note) { Block(kind = BlockKind.Action, code = "log.info(\"\")\n") },
    Starter("Stop the flow", "End this run here", Icons.Outlined.StopCircle, Accent.Logic) { Block(kind = BlockKind.Lua, code = "do return end\n") },
    Starter("Note", "Explain what the flow does", Icons.Outlined.StickyNote2, Accent.Note) { Block(kind = BlockKind.Comment, code = "-- \n") },
    Starter("Lua code", "Write any Lua by hand", Icons.Outlined.Code, Accent.Lua) { Block(kind = BlockKind.Lua, code = "-- Lua code\n") },
)

/** Palette sheet, then the chosen block's editor; the block is only added when the editor is applied. */
@Composable internal fun AddStepFlow(app: Autom8App, ctx: FlowContext, onDismiss: () -> Unit, onAdd: (Block) -> Unit) {
    var pending by remember { mutableStateOf<Block?>(null) }
    if (pending == null) StepPalette(app, ctx, onDismiss) { b -> if (b.kind == BlockKind.Lua && b.code.startsWith("do return")) onAdd(b) else pending = b }
    pending?.let { b -> BlockEditor(app, b, ctx, onDismiss = { pending = null; onDismiss() }) { onAdd(it) } }
}

@Composable private fun StepPalette(app: Autom8App, ctx: FlowContext, onDismiss: () -> Unit, onPick: (Block) -> Unit) {
    var search by remember { mutableStateOf("") }
    var open by remember { mutableStateOf<String?>(null) }
    val caps = remember { app.registry.capabilities().filter { it.path !in HiddenActions } }
    // A next step from an on-device model, shown at the top once it's ready (only for plain action calls).
    val suggested by produceState<String?>(null) {
        if (!dev.autom8.ai.CodeSuggest.enabled(app)) return@produceState
        value = withContext(Dispatchers.IO) { runCatching { dev.autom8.ai.CodeSuggest.suggest(app, ctx.source, ctx.trigger, "") { !isActive } }.getOrNull() }
            ?.takeIf { l -> Regex("^\\s*[a-z]\\w*\\.[A-Za-z.]+\\(").containsMatchIn(l) }
    }
    // On a short screen (sideways, keyboard up) the title folds into the search box, so the list keeps some room.
    val short = shortScreen()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), dragHandle = if (short) null else ({ BottomSheetDefaults.DragHandle() })) {
        Column(Modifier.padding(horizontal = 16.dp).padding(top = if (short) 8.dp else 0.dp)) {
            if (!short) Text("Add a step", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(search, { search = it }, placeholder = { Text(if (short) "Add a step: search blocks" else "Search blocks") }, leadingIcon = { Icon(Icons.Outlined.Search, null) }, singleLine = true, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().padding(vertical = if (short) 4.dp else 10.dp))
        }
        LazyColumn(Modifier.fillMaxWidth().imePadding(), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val q = search.trim()
            if (q.isEmpty()) suggested?.let { line -> item(key = "suggested") {
                SectionHeader("Suggested next step")
                val path = line.trim().substringBefore('(')
                PaletteRow(friendlyAction(path), line.trim(), Icons.Outlined.AutoAwesome, Accent.Ai) { onPick(Block(kind = BlockKind.Action, code = line.trim() + "\n")) }
            } }
            val basics = starters.filter { q.isEmpty() || it.title.contains(q, true) || it.body.contains(q, true) }
            if (basics.isNotEmpty()) item { SectionHeader("Basics") }
            items(basics, key = { "s-" + it.title }) { s -> PaletteRow(s.title, s.body, s.icon, s.color) { onPick(s.make()) } }
            ActionCategories.forEach { cat ->
                val inCat = caps.filter { it.path.substringBefore('.') in cat.namespaces && (q.isEmpty() || friendlyAction(it.path).contains(q, true) || it.path.contains(q, true) || it.description.contains(q, true)) }
                if (inCat.isEmpty()) return@forEach
                val expanded = q.isNotEmpty() || open == cat.id
                item(key = "c-" + cat.id) {
                    Surface(onClick = { open = if (open == cat.id) null else cat.id }, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.padding(top = 4.dp)) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconBadge(cat.icon, cat.color, 32)
                            Text(cat.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                            Text("${inCat.size}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
                        }
                    }
                }
                if (expanded) items(inCat, key = { "a-" + it.path }) { c ->
                    PaletteRow(friendlyAction(c.path), c.description, actionIcon(c.path), cat.color, Modifier.padding(start = 12.dp), c.permission?.let { AccessNames[it] ?: it }) { onPick(Block(kind = BlockKind.Action, code = "${c.path}()\n")) }
                }
            }
        }
    }
}

@Composable private fun PaletteRow(title: String, body: String, icon: androidx.compose.ui.graphics.vector.ImageVector, color: Color, modifier: Modifier = Modifier, access: String? = null, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = MaterialTheme.shapes.small, color = Color.Transparent, modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(4.dp, 32.dp).background(color, RoundedCornerShape(2.dp)))
            Icon(icon, null, tint = color, modifier = Modifier.padding(horizontal = 12.dp).size(22.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                access?.let { Text("Needs: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
            }
        }
    }
}

/** "Or when …" triggers under the main one (TriggerSlots), with their settings, and "Add another trigger". */
@Composable internal fun ExtraTriggers(app: dev.autom8.Autom8App, automationId: String) {
    var tick by remember { mutableIntStateOf(0) }
    val extras = remember(tick, automationId) { dev.autom8.runtime.TriggerSlots.extras(app, automationId) }
    var picking by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf<dev.autom8.runtime.TriggerSlots.Extra?>(null) }
    extras.forEach { e ->
        val info = triggerInfo(e.type)
        val summary = dev.autom8.runtime.TriggerOptions.summaryFor(app, e.type, "$automationId#${e.key}")
        Surface(shape = RoundedCornerShape(3.dp), color = Accent.Trigger.copy(alpha = .10f), border = BorderStroke(1.dp, Accent.Trigger.copy(alpha = .35f)), modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBadge(info.icon, Accent.Trigger, 30)
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text("OR WHEN", style = MaterialTheme.typography.labelSmall, color = Accent.Trigger, fontWeight = FontWeight.Bold)
                    Text(info.label, style = MaterialTheme.typography.titleSmall)
                    summary?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                if (e.type in TriggersWithOptions) IconButton(onClick = { options = e }) { Icon(Icons.Outlined.Tune, "Trigger settings", tint = MaterialTheme.colorScheme.primary) }
                IconButton(onClick = { dev.autom8.runtime.TriggerSlots.remove(app, automationId, e.key); dev.autom8.runtime.Clock.schedule(app); tick++ }) { Icon(Icons.Outlined.Close, "Remove trigger") }
            }
        }
    }
    // What runs after this one finishes.
    val followers = remember(tick, automationId) { dev.autom8.runtime.Chains.followers(app, automationId).map { it.name } }
    if (followers.isNotEmpty()) Text("Then runs: " + followers.joinToString(", "), style = MaterialTheme.typography.labelMedium, color = Accent.Trigger, modifier = Modifier.padding(top = 6.dp, start = 4.dp))
    TextButton(onClick = { picking = true }) { Icon(Icons.Outlined.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Add another trigger") }
    if (picking) TriggerSheet("", onDismiss = { picking = false }) { type ->
        picking = false
        val e = dev.autom8.runtime.TriggerSlots.add(app, automationId, type)
        tick++
        if (type in TriggersWithOptions) options = e else dev.autom8.runtime.Clock.schedule(app)
    }
    options?.let { e -> TriggerSettingsDialog(app, "$automationId#${e.key}", e.type) { options = null; tick++; dev.autom8.runtime.Clock.schedule(app); app.db.automation(automationId)?.let { dev.autom8.runtime.Scheduler.configure(app, it) } } }
}
