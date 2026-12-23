package dev.autom8.ui

import android.content.Context
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
        val small = RoundedCornerShape((spec.corners ?: 2f).dp)
        val panel = RoundedCornerShape((spec.panels ?: 3f).dp)
    }
    private val defaultSmall = RoundedCornerShape(2.dp)
    private val defaultPanel = RoundedCornerShape(3.dp)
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
    val small: RoundedCornerShape get() { Looks.changes.intValue; return current?.small ?: defaultSmall }
    /** Panels, cards and dialogs. */
    val panel: RoundedCornerShape get() { Looks.changes.intValue; return current?.panel ?: defaultPanel }
    val outlines: Boolean get() { Looks.changes.intValue; return current?.spec?.outlines != false }
}

/** The corners of panels, cards and boxes, as the theme in use has them. */
internal val Rounded: RoundedCornerShape get() = LookState.panel

internal fun lookShapes(base: Shapes, l: LookState.Loaded?): Shapes {
    val t = l?.spec ?: return base
    if (t.corners == null && t.panels == null) return base
    return Shapes(extraSmall = l.small, small = l.small, medium = if (t.panels != null) l.panel else base.medium,
        large = if (t.panels != null) l.panel else base.large, extraLarge = if (t.panels != null) l.panel else base.extraLarge)
}

internal fun lookType(base: Typography, l: LookState.Loaded?): Typography {
    val t = l?.spec ?: return base
    val heads = l.fonts["headings"]; val body = l.fonts["body"]; val labels = l.fonts["labels"]
    val w = t.headingWeight?.let { FontWeight(it) }
    fun androidx.compose.ui.text.TextStyle.with(f: FontFamily?, weight: FontWeight? = null) = copy(fontFamily = f ?: fontFamily, fontWeight = weight ?: fontWeight)
    return base.copy(
        displayLarge = base.displayLarge.with(heads, w), displayMedium = base.displayMedium.with(heads, w), displaySmall = base.displaySmall.with(heads, w),
        headlineLarge = base.headlineLarge.with(heads, w), headlineMedium = base.headlineMedium.with(heads, w), headlineSmall = base.headlineSmall.with(heads, w),
        titleLarge = base.titleLarge.with(heads, w), titleMedium = base.titleMedium.with(heads ?: body), titleSmall = base.titleSmall.with(heads ?: body),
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
