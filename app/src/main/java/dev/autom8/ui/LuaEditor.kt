package dev.autom8.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatAlignLeft
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.autom8.core.Registry
import dev.autom8.workflow.LuaFormat
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.lang.completion.CompletionItem
import io.github.rosemoe.sora.lang.completion.CompletionItemKind
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.SymbolPairMatch
import io.github.rosemoe.sora.widget.component.EditorAutoCompletion
import io.github.rosemoe.sora.widget.component.EditorCompletionAdapter
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme

/** Code surface colours. The TextMate theme is dark, so the editor stays dark in both app themes. */
private object CodeColors {
    const val BG = 0xFF14161C.toInt(); const val PANEL = 0xFF1E2028.toInt(); const val LINE = 0xFF1D2029.toInt()
    const val TEXT = 0xFFE3E2EA.toInt(); const val MUTED = 0xFF9A9CAD.toInt(); const val ACCENT = 0xFFB4B8FF.toInt()
    const val CURRENT = 0xFF2C2F45.toInt(); const val BORDER = 0xFF34363F.toInt()
}

/**
 * Builds a Lua editor with everything the Lua view has: highlighting, registry-aware completion, smart Enter,
 * auto-dedent, bracket/quote pairing and type-over. Used by the full Lua view and by code fields in block popups.
 */
internal fun createLuaEditor(context: Context, registry: Registry, trigger: () -> String, onText: (String) -> Unit, textSize: Float = 13f): CodeEditor =
    CodeEditor(context).apply {
        setTextSize(textSize); typefaceText = Typeface.MONOSPACE; typefaceLineNumber = Typeface.MONOSPACE
        setLineNumberEnabled(true); setWordwrap(false); tabWidth = 2
        props.autoIndent = true; props.symbolPairAutoCompletion = true
        // Phone keyboards type into an underlined "composing" word; without this, suggestions never appear while typing.
        props.autoCompletionOnComposing = true
        listOf("(" to ")", "[" to "]", "{" to "}", "\"" to "\"", "'" to "'", "`" to "`").forEach { (o, c) -> props.overrideSymbolPairs.putPair(o[0], SymbolPairMatch.SymbolPair(o, c)) }
        val db = (context.applicationContext as dev.autom8.Autom8App).db
        setEditorLanguage(RegistryLanguage.create(context, registry, trigger) { dev.autom8.runtime.Modules.sources(db) })
        colorScheme = TextMateColorScheme.create(ThemeRegistry.getInstance()).apply {
            setColor(EditorColorScheme.WHOLE_BACKGROUND, CodeColors.BG); setColor(EditorColorScheme.LINE_NUMBER_BACKGROUND, CodeColors.BG)
            setColor(EditorColorScheme.CURRENT_LINE, CodeColors.LINE); setColor(EditorColorScheme.LINE_DIVIDER, CodeColors.BG)
            setColor(EditorColorScheme.LINE_NUMBER, 0xFF5E6070.toInt()); setColor(EditorColorScheme.LINE_NUMBER_CURRENT, CodeColors.ACCENT)
            setColor(EditorColorScheme.SELECTION_INSERT, CodeColors.ACCENT); setColor(EditorColorScheme.SELECTION_HANDLE, CodeColors.ACCENT)
            setColor(EditorColorScheme.SELECTED_TEXT_BACKGROUND, 0xFF34388A.toInt()); setColor(EditorColorScheme.BLOCK_LINE, 0xFF2A2C36.toInt()); setColor(EditorColorScheme.BLOCK_LINE_CURRENT, 0xFF4C50C4.toInt())
            setColor(EditorColorScheme.HIGHLIGHTED_DELIMITERS_FOREGROUND, CodeColors.ACCENT); setColor(EditorColorScheme.HIGHLIGHTED_DELIMITERS_UNDERLINE, CodeColors.ACCENT)
            setColor(EditorColorScheme.COMPLETION_WND_BACKGROUND, CodeColors.PANEL); setColor(EditorColorScheme.COMPLETION_WND_CORNER, CodeColors.BORDER)
            setColor(EditorColorScheme.COMPLETION_WND_TEXT_PRIMARY, CodeColors.TEXT); setColor(EditorColorScheme.COMPLETION_WND_TEXT_SECONDARY, CodeColors.MUTED)
            setColor(EditorColorScheme.COMPLETION_WND_TEXT_MATCHED, CodeColors.ACCENT); setColor(EditorColorScheme.COMPLETION_WND_ITEM_CURRENT, CodeColors.CURRENT)
        }
        getComponent(EditorAutoCompletion::class.java).apply {
            setLayout(ThemedCompletionLayout())
            setAdapter(ThemedCompletionAdapter())
            setMaxHeight((context.resources.displayMetrics.density * 280).toInt())
            setEnabledAnimation(true)
        }
        subscribeEvent(ContentChangeEvent::class.java) { event, _ ->
            onText(text.toString())
            if (event.isCausedByUndoManager) return@subscribeEvent
            // Deleting an opener also deletes its auto-inserted partner when the pair is empty: (|) "|" `|`
            if (event.action == ContentChangeEvent.ACTION_DELETE && event.changedText.length == 1) {
                val opener = event.changedText[0]; val closer = mapOf('(' to ')', '[' to ']', '{' to '}', '"' to '"', '\'' to '\'', '`' to '`')[opener]
                val l = event.changeStart.line; val c = event.changeStart.column; val after = text.getLineString(l)
                if (closer != null && c < after.length && after[c] == closer) post { runCatching { text.delete(l, c, l, c + 1) } }
                return@subscribeEvent
            }
            // Typing a third quote opens a multi-line text block: """|"""
            if (event.action == ContentChangeEvent.ACTION_INSERT && event.changedText.all { it == '"' }) {
                val l = event.changeEnd.line
                post {
                    runCatching {
                        val cur = cursor; if (cur.leftLine != l) return@runCatching
                        val lineText = text.getLineString(l); val col = cur.leftColumn
                        val left = lineText.take(col); val right = lineText.drop(col)
                        val opening = left.endsWith("\"\"\"") && !left.endsWith("\"\"\"\"") && text.toString().take(text.getCharIndex(l, col)).split("\"\"\"").size % 2 == 0
                        val have = right.takeWhile { it == '"' }.length
                        if (opening && have < 3) text.insert(l, col, "\"".repeat(3 - have))
                    }
                }
            }
            if (event.action != ContentChangeEvent.ACTION_INSERT || event.changedText.length != 1) return@subscribeEvent
            val line = event.changeEnd.line; val col = event.changeEnd.column; val lineText = text.getLineString(line)
            // Typing a closer right before the same auto-inserted closer types over it instead of doubling it.
            val typed = event.changedText[0]
            // Member suggestions open by themselves after `.` or `:` (Sora only auto-triggers on letters).
            if ((typed == '.' || typed == ':') && col >= 2 && lineText.getOrNull(col - 2)?.let { it.isLetterOrDigit() || it == '_' || it == ')' } == true)
                postDelayed({ runCatching { getComponent(EditorAutoCompletion::class.java).requireCompletion() } }, 120)
            if (typed in ")]}\"'`" && col < lineText.length && lineText[col] == typed && (typed !in "\"'`" || lineText.take(col - 1).count { it == typed } % 2 == 1) && !(typed == '"' && lineText.take(col).endsWith("\"\"\""))) {
                post { runCatching { text.delete(line, col, line, col + 1) } }
            }
            // Auto-dedent: finishing `end`, `else`, `until`… moves the line back to its block's level.
            LuaFormat.dedentFor(text.toString(), line)?.let { target ->
                val current = lineText.takeWhile { it == ' ' || it == '\t' }.length
                post { runCatching { text.replace(line, 0, line, current, target) } }
            }
        }
    }

/** Comments or uncomments the selected lines (or the cursor's line). */
internal fun toggleComment(editor: CodeEditor) {
    val c = editor.cursor; val text = editor.text
    val lines = (c.leftLine..c.rightLine).toList()
    val code = lines.map { text.getLineString(it) }
    val commented = code.filter { it.isNotBlank() }.let { l -> l.isNotEmpty() && l.all { it.trimStart().startsWith("--") } }
    text.beginBatchEdit()
    lines.forEachIndexed { i, line ->
        val s = code[i]; if (s.isBlank()) return@forEachIndexed
        val pad = s.takeWhile { it == ' ' || it == '\t' }.length
        if (commented) { val n = if (s.startsWith("-- ", pad)) 3 else 2; text.delete(line, pad, line, pad + n) }
        else text.insert(line, pad, "-- ")
    }
    text.endBatchEdit()
}

/** Keys that are awkward on a phone keyboard, plus insert, format and comment tools. */
@Composable internal fun LuaKeyBar(editor: CodeEditor, onInsertMenu: ((Int) -> Unit)? = null, onFormat: () -> Unit) {
    var insert by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onInsertMenu != null) Box {
            IconButton(onClick = { insert = true }) { Icon(Icons.Outlined.AddCircleOutline, "Insert") }
            ActionMenu(insert, { insert = false }, listOf(
                MenuAction("Action…", Icons.Outlined.PlayArrow) { onInsertMenu(2) }, MenuAction("Apps", Icons.Outlined.Apps) { onInsertMenu(0) },
                MenuAction("Data", Icons.Outlined.Storage) { onInsertMenu(1) }, MenuAction("Values", Icons.Outlined.Label) { onInsertMenu(3) }))
        }
        IconButton(onClick = { editor.getComponent(EditorAutoCompletion::class.java).requireCompletion() }) { Icon(Icons.Outlined.AutoAwesome, "Show completions") }
        IconButton(onClick = onFormat) { Icon(Icons.AutoMirrored.Outlined.FormatAlignLeft, "Format code") }
        KeyButton("--", "Comment / uncomment lines") { toggleComment(editor) }
        KeyButton("⇥", "Indent") { editor.indentOrCommitTab() }
        KeyButton("⇤", "Unindent") { editor.unindentSelection() }
        listOf("end", "(", ")", "{", "}", "[", "]", "\"", ".", ":", ",", "=", "==", "~=", "..", "#", "local ").forEach { s -> KeyButton(s.trim()) { editor.insertText(s, s.length) } }
    }
}
@Composable private fun KeyButton(label: String, description: String? = null, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.padding(horizontal = 3.dp, vertical = 6.dp)) {
        Text(label, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            .then(if (description != null) Modifier.semanticsLabel(description) else Modifier))
    }
}
private fun Modifier.semanticsLabel(label: String) = this.semantics { contentDescription = label }

/** A code field for block popups that behaves exactly like the Lua view. */
@Composable internal fun LuaCodeField(app: dev.autom8.Autom8App, value: String, onChange: (String) -> Unit, trigger: String = "manual", height: Dp = 200.dp) {
    val context = LocalContext.current
    val latest by rememberUpdatedState(onChange)
    val editor = remember { createLuaEditor(context, app.registry, { trigger }, { latest(it) }).apply { setText(value) } }
    DisposableEffect(Unit) { onDispose { editor.release() } }
    Column {
        Surface(shape = MaterialTheme.shapes.small, color = Color(0xFF14161C)) { AndroidView({ editor }, Modifier.fillMaxWidth().height(height)) }
        LuaKeyBar(editor, null) { val t = LuaFormat.reindent(editor.text.toString()); editor.setText(t); latest(t) }
    }
}

/** Two-line completion rows with a coloured kind badge, matched prefix and description. */
internal class ThemedCompletionAdapter : EditorCompletionAdapter() {
    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, context.resources.displayMetrics).toInt()
    override fun getItemHeight() = dp(52f)
    override fun getView(position: Int, convertView: View?, parent: ViewGroup?, isCurrentCursorPosition: Boolean): View {
        val item = getItem(position)
        val row = (convertView as? LinearLayout) ?: LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10f), 0, dp(12f), 0)
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, getItemHeight())
            addView(TextView(context).apply { gravity = Gravity.CENTER; setTypeface(Typeface.MONOSPACE, Typeface.BOLD); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f) }, LinearLayout.LayoutParams(dp(26f), dp(26f)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(10f), 0, 0, 0)
                addView(TextView(context).apply { typeface = Typeface.MONOSPACE; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                addView(TextView(context).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(context).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f); setPadding(dp(8f), 0, 0, 0) })
        }
        val badge = row.getChildAt(0) as TextView
        val texts = row.getChildAt(1) as LinearLayout
        val kindView = row.getChildAt(2) as TextView
        val (letter, color, word) = kindStyle(item.kind)
        badge.text = letter; badge.setTextColor(color)
        badge.background = GradientDrawable().apply { cornerRadius = dp(7f).toFloat(); setColor((color and 0x00FFFFFF) or 0x33000000) }
        val label = item.label.toString()
        (texts.getChildAt(0) as TextView).apply {
            val s = SpannableString(label); val n = item.prefixLength.coerceIn(0, label.length)
            // Highlight the part already typed (the last segment of a dotted path).
            val segStart = label.lastIndexOf('.', (label.length - 1).coerceAtLeast(0)).let { if (it >= 0 && n <= label.length - it - 1) it + 1 else 0 }
            if (n > 0 && segStart + n <= label.length) { s.setSpan(ForegroundColorSpan(CodeColors.ACCENT), segStart, segStart + n, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); s.setSpan(StyleSpan(Typeface.BOLD), segStart, segStart + n, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            text = s; setTextColor(CodeColors.TEXT)
        }
        (texts.getChildAt(1) as TextView).apply { text = item.desc ?: ""; setTextColor(CodeColors.MUTED); visibility = if (item.desc.isNullOrBlank()) View.GONE else View.VISIBLE }
        kindView.text = item.detail ?: word; kindView.setTextColor(CodeColors.MUTED)
        row.background = GradientDrawable().apply { cornerRadius = dp(10f).toFloat(); setColor(if (isCurrentCursorPosition) CodeColors.CURRENT else 0) }
        return row
    }
    private fun kindStyle(k: CompletionItemKind?): Triple<String, Int, String> = when (k) {
        CompletionItemKind.Function, CompletionItemKind.Method -> Triple("ƒ", 0xFF8FB8F5.toInt(), "function")
        CompletionItemKind.Variable -> Triple("x", 0xFFF0A988.toInt(), "variable")
        CompletionItemKind.Field, CompletionItemKind.Property -> Triple("•", 0xFF8ED6C8.toInt(), "field")
        CompletionItemKind.Module -> Triple("{}", 0xFFC8ABF2.toInt(), "namespace")
        CompletionItemKind.EnumMember, CompletionItemKind.Value, CompletionItemKind.Constant -> Triple("◆", 0xFFF2BF6C.toInt(), "value")
        CompletionItemKind.Snippet -> Triple("⌁", 0xFFB4B8FF.toInt(), "snippet")
        CompletionItemKind.Keyword -> Triple("K", 0xFFC8ABF2.toInt(), "keyword")
        else -> Triple("·", CodeColors.MUTED, "")
    }
}

/**
 * A completion that replaces the typed prefix with `insert`, indents continuation lines like the current line,
 * and places the cursor at `cursor` (an offset into `insert`).
 */
internal class LuaCompletionItem(label: String, desc: String, kind: CompletionItemKind, prefix: Int, private val insert: String = label, private val cursor: Int = insert.length, detail: String? = null) : CompletionItem(label, desc) {
    init { this.kind = kind; this.prefixLength = prefix; this.detail = detail }
    override fun performCompletion(editor: CodeEditor, text: Content, line: Int, column: Int) {
        val indent = text.getLineString(line).takeWhile { it == ' ' || it == '\t' }
        val body = insert.replace("\n", "\n$indent")
        val start = (column - prefixLength).coerceAtLeast(0)
        text.replace(line, start, line, column, body)
        val offset = insert.substring(0, cursor.coerceIn(0, insert.length)).replace("\n", "\n$indent").length
        val pos = text.indexer.getCharPosition(text.getCharIndex(line, start) + offset)
        editor.setSelection(pos.line, pos.column)
    }
}

/** Dark rounded completion panel that ignores the TextMate theme's light popup colours. */
internal class ThemedCompletionLayout : io.github.rosemoe.sora.widget.component.CompletionLayout {
    private lateinit var completion: EditorAutoCompletion
    private lateinit var list: android.widget.ListView
    private lateinit var progress: android.widget.ProgressBar
    override fun setEditorCompletion(c: EditorAutoCompletion) { completion = c }
    override fun inflate(context: Context): View {
        val d = context.resources.displayMetrics.density
        val root = android.widget.FrameLayout(context).apply {
            background = GradientDrawable().apply { cornerRadius = 14 * d; setColor(CodeColors.PANEL); setStroke((1 * d).toInt(), CodeColors.BORDER) }
            clipToOutline = true; elevation = 8 * d
        }
        list = android.widget.ListView(context).apply {
            divider = null; dividerHeight = 0; selector = android.graphics.drawable.ColorDrawable(0); isVerticalScrollBarEnabled = false
            setPadding((4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt()); clipToPadding = false
            setOnItemClickListener { _, _, position, _ -> completion.select(position) }
        }
        root.addView(list, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        progress = android.widget.ProgressBar(context).apply { visibility = View.GONE; isIndeterminate = true }
        root.addView(progress, android.widget.FrameLayout.LayoutParams((24 * d).toInt(), (24 * d).toInt(), Gravity.TOP or Gravity.END).apply { setMargins(0, (6 * d).toInt(), (6 * d).toInt(), 0) })
        return root
    }
    override fun onApplyColorScheme(colorScheme: EditorColorScheme) {}
    override fun getCompletionList(): android.widget.AdapterView<*> = list
    override fun setLoading(loading: Boolean) { progress.visibility = if (loading) View.VISIBLE else View.GONE }
    override fun ensureListPositionVisible(position: Int, increment: Int) { list.post { if (position < list.firstVisiblePosition || position > list.lastVisiblePosition) list.setSelection(position) } }
}
