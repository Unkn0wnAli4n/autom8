@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.autom8.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.core.*
import kotlinx.coroutines.*

@Composable internal fun DocsScreen(app: Autom8App, initialTopic: String?, onBack: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(if (initialTopic == "api") 1 else 0) }
    var topic by rememberSaveable { mutableStateOf(initialTopic?.takeIf { id -> DocTopics.any { it.id == id } }) }
    var search by rememberSaveable { mutableStateOf("") }
    BackHandler(topic != null) { topic = null }
    Scaffold(containerColor = MaterialTheme.colorScheme.background, topBar = {
        Column {
            TopAppBar(colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = { Text(topic?.let { id -> DocTopics.first { it.id == id }.title } ?: "Docs") },
                navigationIcon = { IconButton(onClick = { if (topic != null) topic = null else onBack() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } })
            if (topic == null) {
                OutlinedTextField(search, { search = it }, placeholder = { Text(if (tab == 0) "Search guides" else "Search functions and values") }, leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    trailingIcon = { if (search.isNotEmpty()) IconButton(onClick = { search = "" }) { Icon(Icons.Outlined.Close, "Clear search") } },
                    singleLine = true, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                SubTabs(listOf("Guides", "API reference"), tab) { tab = it }
            }
        }
    }) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                topic != null -> TopicPage(DocTopics.first { it.id == topic }) { topic = it }
                tab == 0 -> GuideList(search) { topic = it }
                else -> ApiReference(app, search)
            }
        }
    }
}

private fun Doc.text(): String = when (this) { is Doc.H -> text; is Doc.P -> text; is Doc.Code -> text; is Doc.Bullets -> items.joinToString(" "); is Doc.Tip -> text; is Doc.Warn -> text; is Doc.Table -> rows.joinToString(" ") { it.first + " " + it.second } }

@Composable private fun GuideList(search: String, onOpen: (String) -> Unit) {
    val q = search.trim()
    val shown = DocTopics.filter { t -> q.isEmpty() || t.title.contains(q, true) || t.summary.contains(q, true) || t.content.any { it.text().contains(q, true) } }
    LazyColumn(contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (shown.isEmpty()) item { EmptyState(Icons.Outlined.SearchOff, "No guides match", "Try the API reference tab for function names.") }
        shown.groupBy { it.group }.forEach { (group, topics) ->
            item(key = "g-$group") { SectionHeader(group) }
            items(topics, key = { it.id }) { t ->
                Surface(onClick = { onOpen(t.id) }, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconBadge(t.icon, t.color)
                        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                            Text(t.title, style = MaterialTheme.typography.titleSmall)
                            Text(t.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (q.isNotEmpty()) t.content.firstOrNull { it.text().contains(q, true) }?.let { d ->
                                val text = d.text(); val i = text.indexOf(q, ignoreCase = true)
                                Text("…" + text.substring((i - 30).coerceAtLeast(0), (i + q.length + 50).coerceAtMost(text.length)).replace("`", "").replace("**", "") + "…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 2)
                            }
                        }
                        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable private fun TopicPage(t: DocTopic, onOpen: (String) -> Unit) {
    LazyColumn(contentPadding = PaddingValues(20.dp, 8.dp, 20.dp, 40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) { IconBadge(t.icon, t.color, 48); Text(t.summary, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 14.dp)) }
        }
        items(t.content.size) { i -> DocBlock(t.content[i]) }
        if (t.related.isNotEmpty()) item {
            SectionHeader("Related")
            RowGroup { t.related.mapNotNull { id -> DocTopics.find { it.id == id } }.forEachIndexed { i, r -> if (i > 0) RowDivider(); ListRow(r.title, r.summary, r.icon, r.color, onClick = { onOpen(r.id) }) } }
        }
    }
}

@Composable private fun DocBlock(d: Doc) {
    when (d) {
        is Doc.H -> Text(rich(d.text), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
        is Doc.P -> Text(rich(d.text), style = MaterialTheme.typography.bodyMedium)
        is Doc.Code -> CodeBox(d.text)
        is Doc.Bullets -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            d.items.forEach { item -> Row { Text("•", modifier = Modifier.width(18.dp), color = MaterialTheme.colorScheme.primary); Text(rich(item), style = MaterialTheme.typography.bodyMedium) } }
        }
        is Doc.Tip -> Callout(d.text.replace("**", "").replace("`", ""), icon = Icons.Outlined.Lightbulb)
        is Doc.Warn -> Callout(d.text.replace("**", "").replace("`", ""), icon = Icons.Outlined.Warning, color = Accent.Trigger)
        is Doc.Table -> RowGroup {
            d.rows.forEachIndexed { i, (k, v) ->
                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Text(rich(k), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(rich(v), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable internal fun CodeBox(text: String) {
    Surface(shape = MaterialTheme.shapes.small, color = Color(0xFF14161C), modifier = Modifier.fillMaxWidth()) {
        val colored = remember(text) { LuaHighlight.highlight(text) }
        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        Box {
            SelectionContainer { Text(colored, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = Color(0xFFE3E2EA), modifier = Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 40.dp)) }
            IconButton(onClick = { clipboard.setText(AnnotatedString(text)) }, modifier = Modifier.align(Alignment.TopEnd).size(36.dp)) {
                Icon(Icons.Outlined.ContentCopy, "Copy code", tint = Color(0xFF7F8396), modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** Renders `code` and **bold** spans. */
@Composable private fun rich(text: String): AnnotatedString {
    val codeBg = MaterialTheme.colorScheme.surfaceContainerHighest; val codeFg = MaterialTheme.colorScheme.primary
    return remember(text, codeBg) {
        buildAnnotatedString {
            var i = 0
            while (i < text.length) {
                when {
                    text.startsWith("**", i) -> { val end = text.indexOf("**", i + 2); if (end < 0) { append(text.substring(i)); i = text.length } else { withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(text.substring(i + 2, end)) }; i = end + 2 } }
                    text[i] == '`' -> { val end = text.indexOf('`', i + 1); if (end < 0) { append(text.substring(i)); i = text.length } else { withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg, color = codeFg)) { append(text.substring(i + 1, end)) }; i = end + 1 } }
                    else -> { append(text[i]); i++ }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- API reference (generated from the registry)

@Composable private fun ApiReference(app: Autom8App, search: String) {
    var kind by rememberSaveable { mutableIntStateOf(0) }
    var version by remember { mutableIntStateOf(0) }
    val r = remember(version) { app.refreshRegistry() }
    val scope = rememberCoroutineScope()
    var exportStatus by remember { mutableStateOf<String?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) scope.launch { exportStatus = try { withContext(Dispatchers.IO) { app.contentResolver.openOutputStream(uri)!!.bufferedWriter().use { it.write(r.reference()) } }; "Exported the API reference" } catch (e: Exception) { e.message } }
    }
    val q = search.trim()
    LazyColumn(contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("Functions", "Values", "Apps").forEachIndexed { i, s -> FilterChip(kind == i, { kind = i }, label = { Text(s) }) } }
                IconButton(onClick = { export.launch("Autom8-SDK.md") }) { Icon(Icons.Outlined.FileDownload, "Export reference") }
                if (kind != 0) IconButton(onClick = { version++ }) { Icon(Icons.Outlined.Refresh, "Refresh device discovery") }
            }
            exportStatus?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (kind == 0) {
            val caps = r.capabilities().filter { q.isEmpty() || it.path.contains(q, true) || it.description.contains(q, true) || friendlyAction(it.path).contains(q, true) }
            caps.groupBy { it.path.substringBefore('.') }.forEach { (ns, list) ->
                item(key = "ns-$ns") { SectionHeader(ns) }
                items(list, key = { it.path }) { c -> CapabilityCard(r, c) }
            }
        } else {
            val symbols = r.symbols().filter { (kind == 2) == it.path.startsWith("apps.") && (q.isEmpty() || it.path.contains(q, true) || it.canonical.contains(q, true) || it.description.contains(q, true)) }
            symbols.groupBy { it.path.substringBeforeLast('.') }.forEach { (ns, list) ->
                item(key = "sns-$ns") { SectionHeader(ns) }
                item(key = "sv-$ns") {
                    RowGroup {
                        list.forEachIndexed { i, s ->
                            if (i > 0) RowDivider()
                            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (s.path.startsWith("apps.")) { AppIcon(app, s.canonical, 28); Spacer(Modifier.width(10.dp)) }
                                Column(Modifier.weight(1f)) {
                                    Text(s.path, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                                    Text(s.description, style = MaterialTheme.typography.bodySmall)
                                    Text(s.canonical + " · " + if (!s.available) "Unavailable" else if (s.dynamic) "Discovered on this device" else "Stable", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun CapabilityCard(r: Registry, c: Capability) {
    var expanded by rememberSaveable(c.path) { mutableStateOf(false) }
    Surface(onClick = { expanded = !expanded }, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(actionIcon(c.path), null, tint = actionColor(c.path), modifier = Modifier.size(20.dp))
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(c.path, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    Text(friendlyAction(c.path), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
            }
            Text(c.description, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            if (expanded) {
                CodeBox(r.signature(c))
                if (c.parameters.isNotEmpty()) Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (c.positional) "Arguments, in order" else "Options table fields", style = MaterialTheme.typography.labelLarge)
                    c.parameters.forEach { p ->
                        Row {
                            Text(p.name, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(110.dp))
                            Column { Text("${p.type}${if (p.required) "" else " · optional"}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary); Text(p.description, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
                Text("Returns: ${c.returns}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                c.permission?.let { StatusPill("Needs “${AccessNames[it] ?: it}” access", Accent.Trigger, Modifier.padding(top = 8.dp)) }
                if (c.example.isNotEmpty()) { Text("Example", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)); CodeBox(c.example) }
            }
        }
    }
}
