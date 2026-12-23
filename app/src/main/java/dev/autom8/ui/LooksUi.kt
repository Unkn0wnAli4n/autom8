package dev.autom8.ui

import android.content.Context
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.autom8.autom8
import dev.autom8.data.Looks
import dev.autom8.data.Svg

/** The downloaded theme in use, read again whenever a look is added, removed or picked. */
internal object LookState {
    class Loaded(val pack: Looks.Pack, val spec: Looks.ThemeSpec, val fonts: Map<String, FontFamily>) {
        val small = shape(spec.corners ?: 2f)
        val panel = shape(spec.panels ?: 3f)
        /** Corners of [dp], rounded or cut, on the corners the theme keeps. */
        fun shape(dp: Float): CornerBasedShape {
            fun c(k: String) = androidx.compose.foundation.shape.CornerSize((if (spec.shape.on?.contains(k) != false) dp else 0f).dp)
            return if (spec.shape.cut == true) androidx.compose.foundation.shape.CutCornerShape(c("topStart"), c("topEnd"), c("bottomEnd"), c("bottomStart"))
            else RoundedCornerShape(c("topStart"), c("topEnd"), c("bottomEnd"), c("bottomStart"))
        }
        fun file(name: String) = java.io.File(pack.dir, name)
    }
    private val defaultSmall: CornerBasedShape = RoundedCornerShape(2.dp)
    private val defaultPanel: CornerBasedShape = RoundedCornerShape(3.dp)
    @Volatile private var at = -1
    @Volatile var current: Loaded? = null; private set

    fun load(context: Context): Loaded? {
        val now = Looks.changes.intValue
        if (now == at) return current
        current = runCatching {
            Looks.picked(context.autom8.db, Looks.PICK_THEME)?.let { Looks.get(context, Looks.THEME, it) }?.let { p -> p.theme?.let { t -> Loaded(p, t, fonts(p, t)) } }
        }.getOrNull()
        at = now
        return current
    }

    /** [p] read for showing, without picking it. */
    fun loaded(p: Looks.Pack): Loaded? = p.theme?.let { t -> Loaded(p, t, fonts(p, t)) }

    private fun fonts(p: Looks.Pack, t: Looks.ThemeSpec): Map<String, FontFamily> = t.fonts.mapNotNull { (slot, v) ->
        val family = when (v) {
            "sans" -> FontFamily.SansSerif; "serif" -> FontFamily.Serif; "mono" -> FontFamily.Monospace; "cursive" -> FontFamily.Cursive
            "condensed" -> FontFamily(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL))
            else -> runCatching { FontFamily(android.graphics.Typeface.createFromFile(java.io.File(p.dir, v))) }.getOrNull()
        }
        family?.let { slot to it }
    }.toMap()

    /** Buttons, chips and fields. Reading it follows changes to the theme. */
    val small: CornerBasedShape get() { Looks.changes.intValue; return current?.small ?: defaultSmall }
    /** Panels, cards and dialogs. */
    val panel: CornerBasedShape get() { Looks.changes.intValue; return current?.panel ?: defaultPanel }
    val outlines: Boolean get() { Looks.changes.intValue; return current?.spec?.outlines != false }
    val spec: Looks.ThemeSpec? get() { Looks.changes.intValue; return current?.spec }
    /** A page title as the theme writes it. */
    fun title(s: String): String = spec?.text?.let { t -> t.titlePrefix + (if ("titles" in t.caps) s.uppercase() else s) + t.titleSuffix } ?: s
    /** A tab's name as the theme writes it. */
    fun tab(s: String): String = if (spec?.text?.caps?.contains("tabs") == true) s.uppercase() else s
}

/** The page colour under a theme's background picture, where the colour scheme's own background is see-through. */
internal val LocalBackdrop = androidx.compose.runtime.staticCompositionLocalOf<Color?> { null }

/** A colour of the scheme by its role name, for the few roles a line can take. */
internal fun ColorScheme.role(name: String?): Color? = when (name) {
    "primary" -> primary; "secondary" -> secondary; "tertiary" -> tertiary; "error" -> error; "outline" -> outline; "outlineVariant" -> outlineVariant
    "onSurface" -> onSurface; "onSurfaceVariant" -> onSurfaceVariant; "onBackground" -> onBackground; "primaryContainer" -> primaryContainer
    "secondaryContainer" -> secondaryContainer; "tertiaryContainer" -> tertiaryContainer; "surfaceVariant" -> surfaceVariant; "inversePrimary" -> inversePrimary
    else -> null
}

/** A theme's picture, still or moving, filling [modifier]'s box by [fit] (cover, fit or tile). It takes no touches. */
@Composable internal fun LookPicture(file: java.io.File, modifier: Modifier, fit: String = "cover", opacity: Float = 1f) {
    val context = LocalContext.current
    val tick = remember(file.path) { androidx.compose.runtime.mutableIntStateOf(0) }
    val shown = androidx.compose.runtime.produceState<Any?>(null, file.path, file.lastModified()) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching {
            val moving = file.extension.lowercase().let { it == "gif" || it == "webp" }
            if (moving && android.os.Build.VERSION.SDK_INT >= 28) android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(file)) { d, info, _ ->
                // Kept to the screen's size at most, so a big picture doesn't cost memory it can't show.
                val most = maxOf(context.resources.displayMetrics.widthPixels, context.resources.displayMetrics.heightPixels)
                val k = maxOf(info.size.width, info.size.height).toFloat() / most
                if (k > 1f) d.setTargetSize((info.size.width / k).toInt().coerceAtLeast(1), (info.size.height / k).toInt().coerceAtLeast(1))
            } else {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }; android.graphics.BitmapFactory.decodeFile(file.path, bounds)
                val most = maxOf(context.resources.displayMetrics.widthPixels, context.resources.displayMetrics.heightPixels)
                var sample = 1; while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= most) sample *= 2
                android.graphics.BitmapFactory.decodeFile(file.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            }
        }.getOrNull() }
    }
    val it = shown.value ?: return
    if (it is android.graphics.drawable.Drawable) androidx.compose.runtime.DisposableEffect(it) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        it.callback = object : android.graphics.drawable.Drawable.Callback {
            override fun invalidateDrawable(who: android.graphics.drawable.Drawable) { tick.intValue++ }
            override fun scheduleDrawable(who: android.graphics.drawable.Drawable, what: Runnable, at: Long) { main.postAtTime(what, who, at) }
            override fun unscheduleDrawable(who: android.graphics.drawable.Drawable, what: Runnable) { main.removeCallbacks(what, who) }
        }
        (it as? android.graphics.drawable.Animatable)?.start()
        onDispose { (it as? android.graphics.drawable.Animatable)?.stop(); it.callback = null; main.removeCallbacksAndMessages(it) }
    }
    androidx.compose.foundation.Canvas(modifier.then(Modifier.clipToBounds())) {
        tick.intValue
        val w: Float; val h: Float
        when (it) { is android.graphics.Bitmap -> { w = it.width.toFloat(); h = it.height.toFloat() }; is android.graphics.drawable.Drawable -> { w = it.intrinsicWidth.toFloat(); h = it.intrinsicHeight.toFloat() }; else -> return@Canvas }
        if (w <= 0f || h <= 0f) return@Canvas
        val canvas = drawContext.canvas.nativeCanvas
        val alpha = (opacity.coerceIn(0f, 1f) * 255).toInt()
        if (fit == "tile" && it is android.graphics.Bitmap) {
            val paint = android.graphics.Paint().apply { shader = android.graphics.BitmapShader(it, android.graphics.Shader.TileMode.REPEAT, android.graphics.Shader.TileMode.REPEAT); this.alpha = alpha }
            canvas.drawRect(0f, 0f, size.width, size.height, paint); return@Canvas
        }
        val k = if (fit == "fit") minOf(size.width / w, size.height / h) else maxOf(size.width / w, size.height / h)
        val dw = w * k; val dh = h * k; val left = (size.width - dw) / 2f; val top = (size.height - dh) / 2f
        if (it is android.graphics.Bitmap) canvas.drawBitmap(it, null, android.graphics.RectF(left, top, left + dw, top + dh), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG).apply { this.alpha = alpha })
        else if (it is android.graphics.drawable.Drawable) { it.setBounds(left.toInt(), top.toInt(), (left + dw).toInt(), (top + dh).toInt()); it.alpha = alpha; it.draw(canvas) }
    }
}

/** A theme's background picture under [content] and its overlay over it. */
@Composable internal fun LookFrame(l: LookState.Loaded, backdrop: Color, content: @Composable () -> Unit) {
    val art = l.spec.art
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(backdrop)) {
        art.background?.image?.let { LookPicture(l.file(it), Modifier.matchParentSize(), art.background.fit, art.background.opacity) }
        androidx.compose.runtime.CompositionLocalProvider(LocalBackdrop provides backdrop) { content() }
        art.overlay?.let { o ->
            if (o.image != null) LookPicture(l.file(o.image), Modifier.matchParentSize(), o.fit, o.opacity)
            else { val ink = androidx.compose.material3.MaterialTheme.colorScheme.onBackground
                androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
                    val step = (if (o.pattern == "grid") 24.dp else 3.dp).toPx(); val c = (if (o.pattern == "grid") ink else Color.Black).copy(alpha = o.opacity)
                    var y = 0f; while (y < size.height) { drawLine(c, androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(size.width, y), 1.dp.toPx()); y += step }
                    if (o.pattern == "grid") { var x = 0f; while (x < size.width) { drawLine(c, androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(x, size.height), 1.dp.toPx()); x += step } }
                } }
        }
    }
}

/** The corners of panels, cards and boxes, as the theme in use has them. */
internal val Rounded: CornerBasedShape get() = LookState.panel

internal fun lookShapes(base: Shapes, l: LookState.Loaded?): Shapes {
    val t = l?.spec ?: return base
    if (t.corners == null && t.panels == null && !t.shape.set) return base
    return Shapes(extraSmall = l.small, small = l.small, medium = l.panel, large = l.panel, extraLarge = l.panel)
}

internal fun lookType(base: Typography, l: LookState.Loaded?): Typography {
    val t = l?.spec ?: return base
    val heads = l.fonts["headings"]; val body = l.fonts["body"]; val labels = l.fonts["labels"]
    val w = t.headingWeight?.let { FontWeight(it) }
    fun androidx.compose.ui.text.TextStyle.with(f: FontFamily?, weight: FontWeight? = null) = copy(fontFamily = f ?: fontFamily, fontWeight = weight ?: fontWeight)
    return base.copy(
        displayLarge = base.displayLarge.with(heads, w), displayMedium = base.displayMedium.with(heads, w), displaySmall = base.displaySmall.with(heads, w),
        headlineLarge = base.headlineLarge.with(heads, w), headlineMedium = base.headlineMedium.with(heads, w), headlineSmall = base.headlineSmall.with(heads, w),
        titleLarge = base.titleLarge.with(heads, w).let { s -> t.text.titleSpacing?.let { s.copy(letterSpacing = androidx.compose.ui.unit.TextUnit(it, androidx.compose.ui.unit.TextUnitType.Sp)) } ?: s }, titleMedium = base.titleMedium.with(heads ?: body), titleSmall = base.titleSmall.with(heads ?: body),
        bodyLarge = base.bodyLarge.with(body), bodyMedium = base.bodyMedium.with(body), bodySmall = base.bodySmall.with(body),
        labelLarge = base.labelLarge.with(labels), labelMedium = base.labelMedium.with(labels), labelSmall = base.labelSmall.with(labels))
}

/**
 * The colours of a full theme laid over [base], the scheme of the theme picked in Settings. With both a dark and a light set,
 * the one matching [base] is used. Surfaces the theme leaves out are worked out from its background and text colours.
 */
internal fun lookScheme(base: ColorScheme, l: LookState.Loaded?): ColorScheme {
    val t = l?.spec ?: return base
    if (!t.full) return base
    val baseDark = base.background.luminance() < 0.5f
    val set = (if (baseDark) t.dark ?: t.light else t.light ?: t.dark) ?: return base
    val setDark = (set["background"] ?: set["surface"])?.let { Looks.brightness(it) < 0.5 } ?: (set === t.dark)
    val from = if (setDark == baseDark) base else if (setDark) Autom8Dark else Autom8Light
    fun c(k: String) = set[k]?.let { Color(it) }
    val bg = c("background") ?: c("surface") ?: from.background
    val ink = c("onBackground") ?: c("onSurface") ?: from.onBackground
    // Surfaces a step at a time from the background towards the text colour, as the built-in themes have them.
    fun step(a: Float) = if (c("background") == null && c("surface") == null) null else ink.copy(alpha = a).compositeOver(bg)
    val dark = bg.luminance() < 0.5f
    fun on(k: String, fallback: Color) = c("on" + k.replaceFirstChar { it.uppercase() }) ?: c(k)?.let { if (it.luminance() > 0.45f) Color(0xFF111111) else Color.White } ?: fallback
    // A role's container and the text on it, from the role itself when the theme gives only that.
    fun box(k: String, fallback: Color) = c(k + "Container") ?: c(k)?.copy(alpha = if (dark) .30f else .20f)?.compositeOver(bg) ?: fallback
    fun onBox(k: String, fallback: Color) = c("on" + k.replaceFirstChar { it.uppercase() } + "Container") ?: (if (c(k + "Container") == null) c(k)?.copy(alpha = .45f)?.compositeOver(ink) else null) ?: fallback
    return from.copy(
        primary = c("primary") ?: from.primary, onPrimary = on("primary", from.onPrimary),
        primaryContainer = box("primary", from.primaryContainer), onPrimaryContainer = onBox("primary", from.onPrimaryContainer),
        inversePrimary = c("inversePrimary") ?: from.inversePrimary,
        secondary = c("secondary") ?: from.secondary, onSecondary = on("secondary", from.onSecondary),
        secondaryContainer = box("secondary", from.secondaryContainer), onSecondaryContainer = onBox("secondary", from.onSecondaryContainer),
        tertiary = c("tertiary") ?: from.tertiary, onTertiary = on("tertiary", from.onTertiary),
        tertiaryContainer = box("tertiary", from.tertiaryContainer), onTertiaryContainer = onBox("tertiary", from.onTertiaryContainer),
        background = bg, onBackground = ink, surface = c("surface") ?: bg, onSurface = c("onSurface") ?: ink,
        surfaceVariant = c("surfaceVariant") ?: step(.12f) ?: from.surfaceVariant, onSurfaceVariant = c("onSurfaceVariant") ?: (if (c("onBackground") != null) ink.copy(alpha = .72f).compositeOver(bg) else from.onSurfaceVariant),
        surfaceTint = c("surfaceTint") ?: c("primary") ?: from.surfaceTint,
        inverseSurface = c("inverseSurface") ?: from.inverseSurface, inverseOnSurface = c("inverseOnSurface") ?: from.inverseOnSurface,
        error = c("error") ?: from.error, onError = on("error", from.onError), errorContainer = box("error", from.errorContainer), onErrorContainer = onBox("error", from.onErrorContainer),
        outline = c("outline") ?: step(.40f) ?: from.outline, outlineVariant = c("outlineVariant") ?: step(.16f) ?: from.outlineVariant, scrim = c("scrim") ?: from.scrim,
        surfaceBright = c("surfaceBright") ?: step(.14f) ?: from.surfaceBright, surfaceDim = c("surfaceDim") ?: bg,
        surfaceContainerLowest = c("surfaceContainerLowest") ?: (if (step(0f) != null) bg else from.surfaceContainerLowest),
        surfaceContainerLow = c("surfaceContainerLow") ?: step(.03f) ?: from.surfaceContainerLow, surfaceContainer = c("surfaceContainer") ?: step(.055f) ?: from.surfaceContainer,
        surfaceContainerHigh = c("surfaceContainerHigh") ?: step(.085f) ?: from.surfaceContainerHigh, surfaceContainerHighest = c("surfaceContainerHighest") ?: step(.12f) ?: from.surfaceContainerHighest)
}

/** Icons from the picked icon pack, standing in for Autom8's own by name. */
internal object LookIcons {
    sealed interface Swap
    class Vector(val v: ImageVector) : Swap
    class Picture(val b: ImageBitmap, val tint: Boolean) : Swap
    private val made = java.util.concurrent.ConcurrentHashMap<String, Swap>()
    private val failed = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    /** [name] is the icon's own name, like "Outlined.Settings" or "AutoMirrored.Outlined.ArrowBack". */
    fun find(context: Context, name: String): Swap? {
        val parts = name.split('.')
        val icon = parts.last().ifBlank { return null }
        val style = parts.getOrNull(parts.size - 2)?.lowercase().orEmpty()
        val file = runCatching { Looks.uiIcon(context, icon, style) }.getOrNull() ?: return null
        val key = file.path + "@" + file.lastModified()
        made[key]?.let { return it }
        if (key in failed) return null
        return runCatching { make(file, Looks.uiTint(context)) }.getOrNull()?.also { made[key] = it } ?: run { failed += key; null }
    }

    /** One icon file of any pack, for previews. */
    fun fromFile(file: java.io.File, tint: Boolean): Swap? = runCatching { make(file, tint) }.getOrNull()

    private fun make(file: java.io.File, tint: Boolean): Swap? =
        if (file.name.endsWith(".svg")) Vector(vector(Svg.parse(file.readText()), file.name))
        else android.graphics.BitmapFactory.decodeFile(file.path)?.let { b ->
            val side = 96; val s = if (b.width > side || b.height > side) android.graphics.Bitmap.createScaledBitmap(b, side, side * b.height / maxOf(b.width, 1), true) else b
            Picture(s.asImageBitmap(), tint) }

    fun vector(doc: Svg.Doc, name: String): ImageVector {
        val b = ImageVector.Builder(name, 24.dp, (24f * doc.height / doc.width).dp, doc.width, doc.height)
        fun add(n: Svg.Node) {
            when (n) {
                is Svg.Group -> { b.addGroup(rotate = n.rotate, pivotX = n.px, pivotY = n.py, scaleX = n.sx, scaleY = n.sy, translationX = n.tx, translationY = n.ty); n.children.forEach(::add); b.clearGroup() }
                is Svg.Shape -> b.addPath(addPathNodes(n.d), if (n.evenOdd) PathFillType.EvenOdd else PathFillType.NonZero,
                    fill = if (n.fill) SolidColor(Color.Black) else null, fillAlpha = n.alpha, stroke = if (n.stroke) SolidColor(Color.Black) else null, strokeAlpha = n.alpha,
                    strokeLineWidth = n.width, strokeLineCap = when (n.cap) { "round" -> StrokeCap.Round; "square" -> StrokeCap.Square; else -> StrokeCap.Butt },
                    strokeLineJoin = when (n.join) { "round" -> StrokeJoin.Round; "bevel" -> StrokeJoin.Bevel; else -> StrokeJoin.Miter })
            }
        }
        doc.nodes.forEach(::add)
        return b.build()
    }
}

/** Stands in for Material's Icon inside this package, so the picked icon pack reaches every screen. Icons the pack lacks stay as they are. */
@Composable internal fun Icon(imageVector: ImageVector, contentDescription: String?, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    val context = LocalContext.current
    val at = Looks.changes.intValue
    val swap = remember(imageVector, at) { LookIcons.find(context, imageVector.name) }
    when (swap) {
        is LookIcons.Vector -> androidx.compose.material3.Icon(swap.v, contentDescription, modifier, tint)
        is LookIcons.Picture -> androidx.compose.material3.Icon(swap.b, contentDescription, modifier.then(Modifier.size(24.dp)), if (swap.tint) tint else Color.Unspecified)
        null -> androidx.compose.material3.Icon(imageVector, contentDescription, modifier, tint)
    }
}


/**
 * The main tabs as a theme arranges them: along the bottom, under the title ([top]) or as a bar floating over the page.
 * [items] are the tab's index, name and icon in the order shown; [badge] is a count to show on a tab.
 */
@Composable internal fun LookTabs(items: List<Triple<Int, String, ImageVector>>, page: Int, top: Boolean, lay: Looks.Layout?, badge: (Int) -> Int, onPick: (Int) -> Unit) {
    val scheme = androidx.compose.material3.MaterialTheme.colorScheme
    val floating = lay?.nav == "floating" && !top
    val labels = lay?.navLabels ?: "always"; val mark = lay?.navMark ?: "none"
    val line = scheme.role(LookState.spec?.shape?.lineColour) ?: scheme.outlineVariant
    val row: @Composable () -> Unit = {
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().height(if (labels == "none") 52.dp else 64.dp)) {
            items.forEach { (i, label, icon) ->
                val on = page == i; val tint = if (on) scheme.primary else scheme.onSurfaceVariant
                androidx.compose.foundation.layout.Box(Modifier.weight(1f).fillMaxHeight().then(if (on && mark == "block") Modifier.background(scheme.primary.copy(alpha = .14f)) else Modifier)
                    .clickable(role = androidx.compose.ui.semantics.Role.Tab, onClickLabel = label) { onPick(i) }, contentAlignment = androidx.compose.ui.Alignment.Center) {
                    androidx.compose.foundation.layout.Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                        androidx.compose.foundation.layout.Box(Modifier.then(if (on && mark == "pill") Modifier.background(scheme.primary.copy(alpha = .16f), LookState.small) else Modifier).padding(horizontal = 14.dp, vertical = 4.dp)) {
                            androidx.compose.material3.BadgedBox(badge = { badge(i).let { n -> if (n > 0) androidx.compose.material3.Badge { androidx.compose.material3.Text("$n") } } }) { Icon(icon, label, Modifier.size(24.dp), tint = tint) }
                        }
                        if (labels == "always" || (labels == "selected" && on)) androidx.compose.material3.Text(LookState.tab(label), color = tint, maxLines = 1, softWrap = false,
                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall.copy(fontSize = androidx.compose.ui.unit.TextUnit(10f, androidx.compose.ui.unit.TextUnitType.Sp), letterSpacing = androidx.compose.ui.unit.TextUnit(0f, androidx.compose.ui.unit.TextUnitType.Sp)), fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                    }
                    if (on && (mark == "line" || mark == "block")) androidx.compose.foundation.layout.Box(Modifier.align(if (top) androidx.compose.ui.Alignment.BottomCenter else androidx.compose.ui.Alignment.TopCenter).fillMaxWidth(.6f).height(2.dp).background(scheme.primary))
                }
            }
        }
    }
    val bars = androidx.compose.foundation.layout.WindowInsets.navigationBars
    when {
        top -> row()
        floating -> androidx.compose.material3.Surface(Modifier.windowInsetsPadding(bars).padding(start = 14.dp, end = 14.dp, bottom = 10.dp, top = 4.dp).fillMaxWidth(), shape = LookState.panel,
            color = LocalBackdrop.current?.let { scheme.surfaceContainerHigh.compositeOver(it) } ?: scheme.surfaceContainerHigh, border = androidx.compose.foundation.BorderStroke((LookState.spec?.shape?.lineWidth ?: 1f).dp, line), shadowElevation = 6.dp) { row() }
        else -> androidx.compose.foundation.layout.Column(Modifier.background(LocalBackdrop.current?.copy(alpha = .86f) ?: scheme.background)) {
            androidx.compose.material3.HorizontalDivider(color = line)
            androidx.compose.foundation.layout.Box(Modifier.windowInsetsPadding(bars)) { row() }
        }
    }
}
