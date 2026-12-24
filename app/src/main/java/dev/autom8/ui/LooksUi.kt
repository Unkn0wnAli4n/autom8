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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloat
import kotlinx.coroutines.launch
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.composed
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.platform.compositionContext
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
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
        LookSounds.use(context, current)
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
    /** The parts of [screen] in the order the theme puts them, without the ones it leaves out. */
    fun parts(screen: String): List<String> {
        val all = Looks.SCREENS[screen].orEmpty(); val s = spec?.screens?.get(screen) ?: return all
        return (s.order + all.filter { it !in s.order }).filter { it !in s.hide }
    }
    /** Space at the sides of a page, and between the cards on it. */
    val margin: androidx.compose.ui.unit.Dp get() = (spec?.layout?.margin ?: 16f).dp
    fun gap(usual: Int): androidx.compose.ui.unit.Dp = (spec?.layout?.gap ?: usual.toFloat()).dp
    /** Whether the theme adds the moving [effect], and movement is allowed on this phone. */
    fun effect(effect: String): Boolean = spec?.motion?.effects?.contains(effect) == true && LookMotion.scaleFactor > 0f
    /** The theme whose opening screen is showing. */
    val splash = androidx.compose.runtime.mutableStateOf<Loaded?>(null)
    private var opened = false
    /** Shows the picked theme's opening screen, once for each time the app is started. */
    fun open(context: Context) { if (opened) return; opened = true; splash.value = load(context)?.takeIf { it.spec.splash != null }; if (splash.value != null) LookSounds.play("splash", wait = true) }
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

/** A theme's background picture under [content] and its overlay over it; just [content] when [l] is null. */
@Composable internal fun LookFrame(l: LookState.Loaded?, backdrop: Color, content: @Composable () -> Unit) {
    val art = l?.spec?.art ?: Looks.Art()
    val slop = androidx.compose.ui.platform.LocalViewConfiguration.current.touchSlop
    // A tap anywhere is heard, without taking it from what was tapped.
    val heard = if (l?.spec?.sounds?.containsKey("tap") != true) Modifier else Modifier.pointerInput(l) { awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
        var last = down.position; var up = false
        while (true) { val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial); val c = e.changes.firstOrNull { it.id == down.id } ?: break
            last = c.position; if (!c.pressed) { up = true; break } }
        if (up && (last - down.position).getDistance() < slop) LookSounds.play("tap")
    } }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(backdrop).then(heard)) {
        if (l != null) LookBackdrop(l)
        androidx.compose.runtime.CompositionLocalProvider(LocalBackdrop provides if (l != null) backdrop else null) { content() }
        if (l != null) art.overlay?.let { o ->
            if (o.image != null) LookPicture(l.file(o.image), Modifier.matchParentSize(), o.fit, o.opacity)
            else { val ink = androidx.compose.material3.MaterialTheme.colorScheme.onBackground
                androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
                    val step = (if (o.pattern == "grid") 24.dp else 3.dp).toPx(); val c = (if (o.pattern == "grid") ink else Color.Black).copy(alpha = o.opacity)
                    var y = 0f; while (y < size.height) { drawLine(c, androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(size.width, y), 1.dp.toPx()); y += step }
                    if (o.pattern == "grid") { var x = 0f; while (x < size.width) { drawLine(c, androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(x, size.height), 1.dp.toPx()); x += step } }
                } }
        }
        val scan = LookState.effect("scan"); val flicker = LookState.effect("flicker")
        if (scan || flicker) {
            val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "effects")
            val sweep = t.animateFloat(-.2f, 1.6f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(5200, easing = androidx.compose.animation.core.LinearEasing)), label = "scan")
            val dim = t.animateFloat(0f, 1f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(7000, easing = androidx.compose.animation.core.LinearEasing)), label = "flicker")
            val glow = androidx.compose.material3.MaterialTheme.colorScheme.primary
            androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
                if (scan) { val y = sweep.value * size.height; val h = 90.dp.toPx()
                    drawRect(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, glow.copy(alpha = .07f), glow.copy(alpha = .16f), Color.Transparent), y - h, y), androidx.compose.ui.geometry.Offset(0f, y - h), androidx.compose.ui.geometry.Size(size.width, h)) }
                // Two short dips in brightness in each round.
                if (flicker) { val v = dim.value; if (v in .40f..(.415f) || v in .44f..(.47f) || v in .83f..(.845f)) drawRect(Color.Black.copy(alpha = .10f)) }
            }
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
                            androidx.compose.material3.BadgedBox(badge = { badge(i).let { n -> if (n > 0) androidx.compose.material3.Badge { androidx.compose.material3.Text("$n") } } }) { Icon(icon, label, Modifier.size(24.dp).then(if (on) Modifier.lookAnim("tab") else Modifier), tint = tint) }
                        }
                        if (labels == "always" || (labels == "selected" && on)) androidx.compose.material3.Text(LookState.tab(label), color = tint, maxLines = 1, softWrap = false,
                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall.copy(fontSize = androidx.compose.ui.unit.TextUnit(10f, androidx.compose.ui.unit.TextUnitType.Sp), letterSpacing = androidx.compose.ui.unit.TextUnit(0f, androidx.compose.ui.unit.TextUnitType.Sp)), fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                    }
                    if (on && (mark == "line" || mark == "block")) androidx.compose.foundation.layout.Box(Modifier.align(if (top) androidx.compose.ui.Alignment.BottomCenter else androidx.compose.ui.Alignment.TopCenter).fillMaxWidth(.6f).height(2.dp).background(scheme.primary.copy(alpha = lookPulse())))
                }
            }
        }
    }
    val bars = androidx.compose.foundation.layout.WindowInsets.navigationBars
    when {
        top -> row()
        floating -> androidx.compose.material3.Surface(Modifier.lookAnim("tabs").windowInsetsPadding(bars).padding(start = 14.dp, end = 14.dp, bottom = 10.dp, top = 4.dp).fillMaxWidth(), shape = LookState.panel,
            color = LocalBackdrop.current?.let { scheme.surfaceContainerHigh.compositeOver(it) } ?: scheme.surfaceContainerHigh, border = androidx.compose.foundation.BorderStroke((LookState.spec?.shape?.lineWidth ?: 1f).dp, line), shadowElevation = 6.dp) { row() }
        else -> androidx.compose.foundation.layout.Column(Modifier.background(LocalBackdrop.current?.copy(alpha = .86f) ?: scheme.background)) {
            androidx.compose.material3.HorizontalDivider(color = line)
            androidx.compose.foundation.layout.Box(Modifier.windowInsetsPadding(bars)) { row() }
        }
    }
}

/** How long the app's animations run, by the phone's own setting and the theme's speed. One second of animation takes [scaleFactor] seconds. */
internal object LookMotion : androidx.compose.ui.MotionDurationScale {
    /** The phone's animation scale: 0 when animations are switched off in its settings. */
    @Volatile var system = 1f
    override val scaleFactor: Float get() {
        val speed = LookState.current?.spec?.motion?.speed ?: return system
        return if (speed <= 0f) 0f else system / speed.coerceAtLeast(.25f)
    }
    fun read(context: Context) { system = runCatching { android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f) }
}

/** How one screen or tab gives way to the next: the theme's [kind] (slide, fade, rise, zoom, none), or [usual] without one. [back] is going back. */
internal fun lookTransition(kind: String?, back: Boolean, usual: androidx.compose.animation.ContentTransform, own: Looks.Change? = null): androidx.compose.animation.ContentTransform {
    if (own != null) return androidx.compose.animation.ContentTransform(lookEnterOf(own.enter, back), lookExitOf(own.exit, back))
    val t = androidx.compose.animation.core.tween<Float>(220); val out = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(140))
    val move = androidx.compose.animation.core.tween<androidx.compose.ui.unit.IntOffset>(260)
    return when (kind) {
        "none" -> androidx.compose.animation.ContentTransform(androidx.compose.animation.EnterTransition.None, androidx.compose.animation.ExitTransition.None)
        "fade" -> androidx.compose.animation.ContentTransform(androidx.compose.animation.fadeIn(t), out)
        "slide" -> androidx.compose.animation.ContentTransform(androidx.compose.animation.fadeIn(t) + androidx.compose.animation.slideInHorizontally(move) { if (back) -it / 3 else it / 3 },
            out + androidx.compose.animation.slideOutHorizontally(move) { if (back) it / 3 else -it / 3 })
        "rise" -> androidx.compose.animation.ContentTransform(androidx.compose.animation.fadeIn(t) + androidx.compose.animation.slideInVertically(move) { if (back) -it / 8 else it / 8 }, out)
        "zoom" -> androidx.compose.animation.ContentTransform(androidx.compose.animation.fadeIn(t) + androidx.compose.animation.scaleIn(t, if (back) 1.08f else .9f),
            out + androidx.compose.animation.scaleOut(androidx.compose.animation.core.tween(140), if (back) .92f else 1.06f))
        else -> usual
    }
}

internal fun lookEase(name: String): androidx.compose.animation.core.Easing = when (name) {
    "linear" -> androidx.compose.animation.core.LinearEasing; "in" -> androidx.compose.animation.core.FastOutLinearInEasing
    "out" -> androidx.compose.animation.core.LinearOutSlowInEasing; else -> androidx.compose.animation.core.FastOutSlowInEasing }
// A theme's own transition, from its pose to the screen as it is and back. Going back, the sideways move is mirrored.
private fun lookEnterOf(m: Looks.Move?, back: Boolean): androidx.compose.animation.EnterTransition {
    m ?: return androidx.compose.animation.EnterTransition.None
    val p = m.pose; val e = lookEase(m.ease); val side = if (back) -1f else 1f
    var t = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(m.ms, m.delay, e), p.alpha ?: 1f)
    if (p.x != null || p.y != null) t += androidx.compose.animation.slideIn(androidx.compose.animation.core.tween(m.ms, m.delay, e)) { androidx.compose.ui.unit.IntOffset((it.width * (p.x ?: 0f) * side).toInt(), (it.height * (p.y ?: 0f)).toInt()) }
    if (p.scale != null) t += androidx.compose.animation.scaleIn(androidx.compose.animation.core.tween(m.ms, m.delay, e), p.scale)
    return t
}
private fun lookExitOf(m: Looks.Move?, back: Boolean): androidx.compose.animation.ExitTransition {
    m ?: return androidx.compose.animation.ExitTransition.None
    val p = m.pose; val e = lookEase(m.ease); val side = if (back) -1f else 1f
    var t = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(m.ms, m.delay, e), p.alpha ?: 1f)
    if (p.x != null || p.y != null) t += androidx.compose.animation.slideOut(androidx.compose.animation.core.tween(m.ms, m.delay, e)) { androidx.compose.ui.unit.IntOffset((it.width * (p.x ?: 0f) * side).toInt(), (it.height * (p.y ?: 0f)).toInt()) }
    if (p.scale != null) t += androidx.compose.animation.scaleOut(androidx.compose.animation.core.tween(m.ms, m.delay, e), p.scale)
    return t
}

/** Plays the animation the theme wrote for [target] (see Looks.ANIMATED) on whatever this is put on. Does nothing without one. */
internal fun Modifier.lookAnim(target: String): Modifier = composed {
    val a = LookState.spec?.motion?.animations?.get(target) ?: return@composed this
    if (a.loop != "none" && LookMotion.scaleFactor <= 0f) return@composed this
    val t: androidx.compose.runtime.State<Float> = if (a.loop == "none") {
        val once = remember(a) { androidx.compose.animation.core.Animatable(0f) }
        androidx.compose.runtime.LaunchedEffect(a) { once.animateTo(1f, androidx.compose.animation.core.tween(a.ms, a.delay, androidx.compose.animation.core.LinearEasing)) }
        once.asState()
    } else androidx.compose.animation.core.rememberInfiniteTransition(label = target).animateFloat(0f, 1f, androidx.compose.animation.core.infiniteRepeatable(
        androidx.compose.animation.core.tween(a.ms, a.delay, androidx.compose.animation.core.LinearEasing), if (a.loop == "reverse") androidx.compose.animation.core.RepeatMode.Reverse else androidx.compose.animation.core.RepeatMode.Restart), label = target)
    val ease = lookEase(a.ease)
    this.then(Modifier.graphicsLayer {
        // Between the two keys either side of now, each value goes from one to the other; a value a key leaves out is the resting one.
        val now = t.value; val keys = a.keys
        val i = keys.indexOfLast { it.first <= now }.coerceIn(0, keys.size - 2); val (t0, p0) = keys[i]; val (t1, p1) = keys[i + 1]
        val f = ease.transform(((now - t0) / (t1 - t0)).coerceIn(0f, 1f))
        fun mix(from: Float?, to: Float?, rest: Float) = (from ?: rest) + ((to ?: rest) - (from ?: rest)) * f
        alpha = mix(p0.alpha, p1.alpha, 1f); translationX = mix(p0.x, p1.x, 0f).dp.toPx(); translationY = mix(p0.y, p1.y, 0f).dp.toPx()
        val s = mix(p0.scale, p1.scale, 1f); scaleX = s; scaleY = s; rotationZ = mix(p0.rotate, p1.rotate, 0f)
    })
}

/** Brings a row or card in the way the theme has lists arrive. Does nothing without one. */
internal fun Modifier.lookEnter(): Modifier = composed {
    LookState.spec?.motion?.listsOwn?.let { m ->
        val at = remember { androidx.compose.animation.core.Animatable(0f) }
        androidx.compose.runtime.LaunchedEffect(Unit) { at.animateTo(1f, androidx.compose.animation.core.tween(m.ms, m.delay, lookEase(m.ease))) }
        return@composed this.then(Modifier.graphicsLayer { val v = at.value; val p = m.pose
            alpha = (p.alpha ?: 1f) + (1f - (p.alpha ?: 1f)) * v; translationX = (p.x ?: 0f).dp.toPx() * (1f - v); translationY = (p.y ?: 0f).dp.toPx() * (1f - v)
            val s = (p.scale ?: 1f) + (1f - (p.scale ?: 1f)) * v; scaleX = s; scaleY = s; rotationZ = (p.rotate ?: 0f) * (1f - v) }).lookAnim("cards")
    }
    val kind = LookState.spec?.motion?.lists?.takeIf { it != "none" } ?: return@composed this.lookAnim("cards")
    val at = remember { androidx.compose.animation.core.Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(Unit) { at.animateTo(1f, androidx.compose.animation.core.tween(280, easing = androidx.compose.animation.core.FastOutSlowInEasing)) }
    this.lookAnim("cards").then(Modifier.graphicsLayer {
        val v = at.value; alpha = v
        when (kind) { "rise" -> translationY = (1f - v) * 18.dp.toPx(); "slide" -> translationX = (1f - v) * 28.dp.toPx(); "zoom" -> { scaleX = .92f + .08f * v; scaleY = .92f + .08f * v } }
    })
}

/** A value going up and down between [low] and 1 while the theme's pulse effect is on, else 1. */
@Composable internal fun lookPulse(low: Float = .35f): Float {
    if (!LookState.effect("pulse")) return 1f
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "pulse")
    return t.animateFloat(low, 1f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(1100), androidx.compose.animation.core.RepeatMode.Reverse), label = "pulse").value
}

/** A page title. With the theme's glitch effect it jumps apart into its colours for a moment now and then. */
@Composable internal fun LookTitle(text: String, modifier: Modifier = Modifier) {
    val style = androidx.compose.material3.MaterialTheme.typography.titleLarge; val scheme = androidx.compose.material3.MaterialTheme.colorScheme
    var shift by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    if (LookState.effect("glitch")) androidx.compose.runtime.LaunchedEffect(text) {
        val r = kotlin.random.Random(text.hashCode())
        while (true) {
            kotlinx.coroutines.delay(2200L + r.nextInt(3800))
            repeat(2 + r.nextInt(3)) { shift = (r.nextFloat() - .5f) * 10f; kotlinx.coroutines.delay(45L + r.nextInt(50)) }
            shift = 0f
        }
    }
    androidx.compose.foundation.layout.Box(modifier.lookAnim("title")) {
        if (shift != 0f) {
            androidx.compose.material3.Text(text, style = style, color = scheme.secondary.copy(alpha = .8f), maxLines = 1, softWrap = false, modifier = Modifier.graphicsLayer { translationX = shift.dp.toPx(); translationY = 1.dp.toPx() })
            androidx.compose.material3.Text(text, style = style, color = scheme.primary.copy(alpha = .8f), maxLines = 1, softWrap = false, modifier = Modifier.graphicsLayer { translationX = -shift.dp.toPx() })
        }
        androidx.compose.material3.Text(text, style = style, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.graphicsLayer { translationX = shift.dp.toPx() / 4f })
    }
}

/** A theme's opening screen over everything: its picture and line of text, gone after its time or at a tap. */
@Composable internal fun LookSplash(l: LookState.Loaded, onDone: () -> Unit) {
    val s = l.spec.splash ?: return onDone()
    val scheme = androidx.compose.material3.MaterialTheme.colorScheme
    val back = s.colour?.let { Color(it) } ?: LocalBackdrop.current ?: scheme.background
    val shown = remember { androidx.compose.animation.core.Animatable(if (s.enter == "none") 1f else 0f) }
    val leaving = remember { androidx.compose.animation.core.Animatable(0f) }
    val progress = remember { androidx.compose.animation.core.Animatable(0f) }
    var skip by remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        launch { shown.animateTo(1f, androidx.compose.animation.core.tween(380)) }
        // The time is counted on the clock, so it holds for as long as the theme says even with animations off.
        val start = android.os.SystemClock.uptimeMillis()
        while (!skip && android.os.SystemClock.uptimeMillis() - start < s.ms) { progress.snapTo(((android.os.SystemClock.uptimeMillis() - start) / s.ms.toFloat()).coerceIn(0f, 1f)); kotlinx.coroutines.delay(16) }
        progress.snapTo(1f)
        if (s.exit != "none") leaving.animateTo(1f, androidx.compose.animation.core.tween(320))
        onDone()
    }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().graphicsLayer {
        val out = leaving.value; alpha = 1f - out
        when (s.exit) { "zoom" -> { scaleX = 1f + out * .25f; scaleY = 1f + out * .25f }; "slide" -> translationY = -out * size.height }
    }.background(back).clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null, onClickLabel = "Skip") { skip = true }) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().graphicsLayer {
            val v = shown.value; alpha = v
            when (s.enter) { "zoom" -> { scaleX = .85f + .15f * v; scaleY = .85f + .15f * v }; "rise" -> translationY = (1f - v) * 40.dp.toPx() }
        }) {
            s.image?.let { LookPicture(l.file(it), Modifier.fillMaxSize(), s.fit) }
            androidx.compose.foundation.layout.Column(Modifier.align(androidx.compose.ui.Alignment.BottomCenter).fillMaxWidth().windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.navigationBars).padding(start = 32.dp, end = 32.dp, bottom = 56.dp),
                horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                if (s.text.isNotEmpty()) androidx.compose.material3.Text(s.text, style = androidx.compose.material3.MaterialTheme.typography.labelLarge, color = scheme.onBackground, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                if (s.bar) androidx.compose.foundation.layout.Box(Modifier.padding(top = 14.dp).fillMaxWidth(.6f).height(3.dp).background(scheme.onBackground.copy(alpha = .16f))) {
                    androidx.compose.foundation.layout.Box(Modifier.fillMaxHeight().fillMaxWidth(progress.value).background(scheme.primary))
                }
            }
        }
    }
}

/** Lets a theme set the speed of every animation in an activity's screens. Call before its content is set. */
object Motion {
    /** Reads the phone's own animation setting again. */
    fun read(context: Context) = LookMotion.read(context)
    fun attach(activity: androidx.activity.ComponentActivity) {
        LookMotion.read(activity)
        val root = activity.findViewById<android.view.View>(android.R.id.content)
        runCatching { root.compositionContext = root.createLifecycleAwareWindowRecomposer(LookMotion, activity.lifecycle) }
    }
}

/** A page that covers the app: solid, with the theme's background picture, so what is under it doesn't show through. */
@Composable internal fun LookPage(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val scheme = androidx.compose.material3.MaterialTheme.colorScheme
    androidx.compose.material3.Surface(modifier, color = LocalBackdrop.current ?: scheme.background, contentColor = scheme.onBackground) {
        androidx.compose.foundation.layout.Box {
            LookState.current?.let { l -> androidx.compose.foundation.layout.Box(Modifier.matchParentSize()) { LookBackdrop(l) } }
            content()
        }
    }
}

/** The sounds of the theme in use: short clips played at a tap, a change of tab or screen, a message and the opening screen. */
internal object LookSounds {
    private var pool: android.media.SoundPool? = null
    private var ids = emptyMap<String, Int>(); private val ready = java.util.Collections.synchronizedSet(HashSet<Int>())
    private var volume = 1f; private var off = false; private var of: String? = null
    @Volatile private var waiting: String? = null
    private var tapStream = 0

    /** Loads [l]'s sounds, dropping those of the theme before it. */
    @Synchronized fun use(context: Context, l: LookState.Loaded?) {
        off = context.autom8.db.get("settings", Looks.SOUNDS_OFF) == true
        val key = l?.takeIf { it.spec.sounds.isNotEmpty() }?.let { it.pack.dir.path + "@" + java.io.File(it.pack.dir, "theme.json").lastModified() }
        if (key == of) return
        of = key; pool?.release(); pool = null; ids = emptyMap(); ready.clear()
        if (l == null || key == null) return
        val p = android.media.SoundPool.Builder().setMaxStreams(3).setAudioAttributes(android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
        p.setOnLoadCompleteListener { sp, id, status -> if (status == 0) { ready += id; val w = waiting; if (w != null && ids[w] == id) { waiting = null; play(w) } } }
        volume = l.spec.volume
        ids = l.spec.sounds.mapNotNull { (event, file) -> runCatching { event to p.load(l.file(file).path, 1) }.getOrNull() }.toMap()
        pool = p
    }

    /** Plays the sound for [event], if the theme has one and sounds are on. With [wait], one still loading plays once it is ready. */
    @Synchronized fun play(event: String, wait: Boolean = false) {
        if (off) return
        val p = pool ?: return; val id = ids[event] ?: return
        if (id !in ready) { if (wait) waiting = event; return }
        // The sound of what a tap did takes the place of the tap's own.
        if (event != "tap" && tapStream != 0) p.stop(tapStream)
        val stream = p.play(id, volume, volume, if (event == "tap") 0 else 1, 0, 1f)
        if (event == "tap") tapStream = stream
    }
}

/** What a theme puts behind a page: its picture, drifting if it says so, and its moving background. Fills the box it is in. */
@Composable internal fun LookBackdrop(l: LookState.Loaded) {
    val art = l.spec.art
    art.background?.image?.let { name ->
        // Drifting: the picture a little larger than the screen, sliding slowly from side to side.
        val drift = if (LookState.effect("drift")) androidx.compose.animation.core.rememberInfiniteTransition(label = "drift").animateFloat(-1f, 1f,
            androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(26000, easing = androidx.compose.animation.core.LinearEasing), androidx.compose.animation.core.RepeatMode.Reverse), label = "drift") else null
        LookPicture(l.file(name), Modifier.fillMaxSize().lookAnim("background").then(if (drift == null) Modifier else Modifier.graphicsLayer { scaleX = 1.12f; scaleY = 1.12f; translationX = drift.value * size.width * .05f; translationY = -drift.value * size.height * .02f }), art.background.fit, art.background.opacity)
    }
    art.live?.let { LookLive(it, Modifier.fillMaxSize()) }
}

/** A moving background drawn by the app: falling rain or streams of light, drifting particles, or lines passing down the page. */
@Composable internal fun LookLive(live: Looks.Live, modifier: Modifier) {
    val scheme = androidx.compose.material3.MaterialTheme.colorScheme
    val ink = (scheme.role(live.colour) ?: scheme.primary)
    var time by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    // Still when the phone or the theme has movement off.
    if (LookMotion.scaleFactor > 0f && live.speed > 0f) androidx.compose.runtime.LaunchedEffect(live) {
        val start = androidx.compose.runtime.withFrameNanos { it }
        while (true) androidx.compose.runtime.withFrameNanos { time = (it - start) / 1e9f * live.speed }
    }
    androidx.compose.foundation.Canvas(modifier.then(Modifier.clipToBounds())) {
        val t = time; val w = size.width; val h = size.height; val d = density
        val n = (live.density * when (live.kind) { "rain" -> 90; "particles" -> 70; "lines" -> 10; else -> 34 }).toInt().coerceAtLeast(1)
        // The same made-up numbers for each one every frame, so each keeps its place, speed and size.
        fun r(i: Int, k: Int): Float { var x = (i * 374761393 + k * 668265263) xor 0x5bd1e995; x = (x xor (x ushr 13)) * 1274126177; return ((x xor (x ushr 16)) and 0xFFFF) / 65535f }
        for (i in 0 until n) when (live.kind) {
            "rain" -> { val len = (14 + r(i, 1) * 26) * d; val v = (520 + r(i, 2) * 420) * d; val x = r(i, 0) * (w + 80 * d) - 40 * d
                val y = (r(i, 3) * h + t * v) % (h + len) - len
                drawLine(ink.copy(alpha = live.opacity * (.25f + r(i, 4) * .5f)), androidx.compose.ui.geometry.Offset(x, y), androidx.compose.ui.geometry.Offset(x + len * .18f, y + len), 1f * d) }
            "particles" -> { val x = r(i, 0) * w + kotlin.math.sin(t * .35f + i) * 18 * d; val v = (6 + r(i, 2) * 18) * d
                val y = h - ((r(i, 3) * h + t * v) % (h + 8 * d))
                drawCircle(ink.copy(alpha = live.opacity * (.35f + .65f * kotlin.math.abs(kotlin.math.sin(t * (.4f + r(i, 5)) + i)))), (1f + r(i, 1) * 1.6f) * d, androidx.compose.ui.geometry.Offset(x, y)) }
            "lines" -> { val v = (14 + r(i, 2) * 34) * d; val y = (r(i, 3) * h + t * v) % h
                drawLine(ink.copy(alpha = live.opacity * .22f), androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(w, y), 1f * d)
                val seg = (40 + r(i, 1) * 120) * d; val x = (r(i, 0) * w + t * (60 + r(i, 4) * 160) * d) % (w + seg) - seg
                drawLine(ink.copy(alpha = live.opacity), androidx.compose.ui.geometry.Offset(x, y), androidx.compose.ui.geometry.Offset(x + seg, y), 1.5f * d) }
            else -> { val len = (60 + r(i, 1) * 170) * d; val v = (70 + r(i, 2) * 190) * d; val x = r(i, 0) * w
                val y = (r(i, 3) * h + t * v) % (h + len) - len; val a = live.opacity * (.35f + r(i, 4) * .65f)
                drawLine(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, ink.copy(alpha = a)), y, y + len), androidx.compose.ui.geometry.Offset(x, y), androidx.compose.ui.geometry.Offset(x, y + len), 1.2f * d)
                drawCircle(ink.copy(alpha = (a * 1.6f).coerceAtMost(1f)), 1.6f * d, androidx.compose.ui.geometry.Offset(x, y + len)) }
        }
    }
}
