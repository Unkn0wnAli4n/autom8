package dev.autom8.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.composed
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.*

// ---------------------------------------------------------------- Theme

internal val Autom8Dark = darkColorScheme(
    primary = Color(0xFFB4B8FF), onPrimary = Color(0xFF1C1F6B), primaryContainer = Color(0xFF34388A), onPrimaryContainer = Color(0xFFE0E0FF),
    secondary = Color(0xFF8ED6C8), onSecondary = Color(0xFF00382F), secondaryContainer = Color(0xFF1F4D45), onSecondaryContainer = Color(0xFFAAF2E4),
    tertiary = Color(0xFFF2BF6C), onTertiary = Color(0xFF432C00), tertiaryContainer = Color(0xFF5F4100), onTertiaryContainer = Color(0xFFFFDDAE),
    background = Color(0xFF0F1116), onBackground = Color(0xFFE3E2EA), surface = Color(0xFF0F1116), onSurface = Color(0xFFE3E2EA),
    surfaceVariant = Color(0xFF2A2C36), onSurfaceVariant = Color(0xFFB6B7C6), outline = Color(0xFF5E6070), outlineVariant = Color(0xFF34363F),
    surfaceContainerLowest = Color(0xFF0A0B0F), surfaceContainerLow = Color(0xFF15171D), surfaceContainer = Color(0xFF1A1C23),
    surfaceContainerHigh = Color(0xFF22242C), surfaceContainerHighest = Color(0xFF2B2D36),
    error = Color(0xFFFFB4AB), errorContainer = Color(0xFF7A1F1A), onErrorContainer = Color(0xFFFFDAD6)
)
internal val Autom8Light = lightColorScheme(
    primary = Color(0xFF3A3EB0), onPrimary = Color.White, primaryContainer = Color(0xFFDDDDF5), onPrimaryContainer = Color(0xFF13166B),
    secondary = Color(0xFF0F6B5C), onSecondary = Color.White, secondaryContainer = Color(0xFFC4E9E0), onSecondaryContainer = Color(0xFF00201B),
    tertiary = Color(0xFF7A4B00), onTertiary = Color.White, tertiaryContainer = Color(0xFFF3DDB4), onTertiaryContainer = Color(0xFF271900),
    background = Color(0xFFF4F3EE), onBackground = Color(0xFF15161B), surface = Color(0xFFF4F3EE), onSurface = Color(0xFF15161B),
    surfaceVariant = Color(0xFFE2E0D7), onSurfaceVariant = Color(0xFF53545E), outline = Color(0xFF7A7B84), outlineVariant = Color(0xFFCFCCC2),
    surfaceContainerLowest = Color(0xFFFAF9F5), surfaceContainerLow = Color(0xFFEFEDE6), surfaceContainer = Color(0xFFEAE8E0),
    surfaceContainerHigh = Color(0xFFE4E2D9), surfaceContainerHighest = Color(0xFFDEDBD1),
    error = Color(0xFFA3261D)
)

/** True black for OLED screens: the page is #000000, so those pixels are off; cards sit just above it. */
internal fun ColorScheme.onBlack() = copy(
    background = Color.Black, surface = Color.Black, surfaceDim = Color.Black, surfaceBright = Color(0xFF1C1C20),
    surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF0A0A0C), surfaceContainer = Color(0xFF101013),
    surfaceContainerHigh = Color(0xFF17171B), surfaceContainerHighest = Color(0xFF1F1F24), surfaceVariant = Color(0xFF1C1C21), outlineVariant = Color(0xFF26262C)
)
private fun dark(bg: Color, low: Color, mid: Color, high: Color, highest: Color, line: Color, primary: Color, onPrimary: Color, primaryBox: Color, onPrimaryBox: Color, secondary: Color, secondaryBox: Color, tertiary: Color, tertiaryBox: Color, ink: Color, soft: Color) = Autom8Dark.copy(
    primary = primary, onPrimary = onPrimary, primaryContainer = primaryBox, onPrimaryContainer = onPrimaryBox,
    secondary = secondary, secondaryContainer = secondaryBox, onSecondaryContainer = ink, tertiary = tertiary, tertiaryContainer = tertiaryBox, onTertiaryContainer = ink,
    background = bg, surface = bg, surfaceDim = bg, onBackground = ink, onSurface = ink, onSurfaceVariant = soft, surfaceVariant = high, outline = soft.copy(alpha = .55f).compositeOver(bg), outlineVariant = line,
    surfaceContainerLowest = bg, surfaceContainerLow = low, surfaceContainer = mid, surfaceContainerHigh = high, surfaceContainerHighest = highest
)
internal val Autom8Black = Autom8Dark.onBlack()
internal val Autom8Midnight = dark(Color(0xFF0A1022), Color(0xFF0F1730), Color(0xFF141D3A), Color(0xFF1B2646), Color(0xFF243052), Color(0xFF2A3658),
    Color(0xFF9CC2FF), Color(0xFF062B5E), Color(0xFF1D3F7A), Color(0xFFD8E6FF), Color(0xFF7FD6E8), Color(0xFF12485A), Color(0xFFC9B6FF), Color(0xFF3D2E7A), Color(0xFFE2E7F5), Color(0xFFAEB8D2))
internal val Autom8Forest = dark(Color(0xFF0B140F), Color(0xFF111C16), Color(0xFF16231C), Color(0xFF1D2C24), Color(0xFF26372E), Color(0xFF2C3D33),
    Color(0xFF8EDBA9), Color(0xFF00391C), Color(0xFF14522F), Color(0xFFC9F5D6), Color(0xFFBBCF8C), Color(0xFF3B4A16), Color(0xFFEBC57C), Color(0xFF5A4100), Color(0xFFE1E8E2), Color(0xFFAFBDB3))
internal val Autom8Ember = dark(Color(0xFF17100D), Color(0xFF1F1612), Color(0xFF271C17), Color(0xFF30241E), Color(0xFF3B2D26), Color(0xFF41322A),
    Color(0xFFFFB695), Color(0xFF55200A), Color(0xFF74331A), Color(0xFFFFDBCD), Color(0xFFE9BE9E), Color(0xFF5B4130), Color(0xFFE2C77E), Color(0xFF574500), Color(0xFFF0E3DD), Color(0xFFCBB8AE))
internal val Autom8Sand = Autom8Light.copy(
    primary = Color(0xFF8A5316), primaryContainer = Color(0xFFFFDDB9), onPrimaryContainer = Color(0xFF2C1700),
    secondary = Color(0xFF5E6B2B), secondaryContainer = Color(0xFFE2F0A4), onSecondaryContainer = Color(0xFF1A2000),
    tertiary = Color(0xFF8C4A3C), tertiaryContainer = Color(0xFFFFDAD2), onTertiaryContainer = Color(0xFF390C04),
    background = Color(0xFFFBF5E9), surface = Color(0xFFFBF5E9), onBackground = Color(0xFF211A12), onSurface = Color(0xFF211A12),
    surfaceVariant = Color(0xFFEDE1CF), onSurfaceVariant = Color(0xFF50453A), outline = Color(0xFF837567), outlineVariant = Color(0xFFD5C7B4),
    surfaceContainerLowest = Color(0xFFFFFBF4), surfaceContainerLow = Color(0xFFF6EFE1), surfaceContainer = Color(0xFFF0E8D8), surfaceContainerHigh = Color(0xFFEAE1D0), surfaceContainerHighest = Color(0xFFE4DBC9)
)
internal val Autom8Sky = Autom8Light.copy(
    primary = Color(0xFF1E62A8), primaryContainer = Color(0xFFD3E4FF), onPrimaryContainer = Color(0xFF001C3A),
    secondary = Color(0xFF14696B), secondaryContainer = Color(0xFFB0EEEF), onSecondaryContainer = Color(0xFF002021),
    background = Color(0xFFF6F9FE), surface = Color(0xFFF6F9FE), onBackground = Color(0xFF171C22), onSurface = Color(0xFF171C22),
    surfaceVariant = Color(0xFFDDE3EC), onSurfaceVariant = Color(0xFF41474F), outline = Color(0xFF717780), outlineVariant = Color(0xFFC1C7D0),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFEFF4FA), surfaceContainer = Color(0xFFE9EEF5), surfaceContainerHigh = Color(0xFFE3E9F0), surfaceContainerHighest = Color(0xFFDDE3EA)
)

// Square, flat and ruled: corners are barely eased, panels are outlined instead of filled, labels are set in mono.
internal val Square: androidx.compose.foundation.shape.CornerBasedShape get() = LookState.small
private val Autom8Shapes = Shapes(extraSmall = RoundedCornerShape(2.dp), small = RoundedCornerShape(2.dp), medium = RoundedCornerShape(3.dp), large = RoundedCornerShape(4.dp), extraLarge = RoundedCornerShape(3.dp))
private val Mono = androidx.compose.ui.text.font.FontFamily.Monospace
private val Autom8Type = Typography().let { t ->
    fun sp(v: Float) = androidx.compose.ui.unit.TextUnit(v, androidx.compose.ui.unit.TextUnitType.Sp)
    t.copy(
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = sp(-.5f)),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = sp(-.4f)),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = sp(-.3f)),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = sp(0f)),
        titleSmall = t.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = t.labelLarge.copy(fontFamily = Mono, fontWeight = FontWeight.Medium, fontSize = sp(13f), letterSpacing = sp(.3f)),
        labelMedium = t.labelMedium.copy(fontFamily = Mono, letterSpacing = sp(.5f)),
        labelSmall = t.labelSmall.copy(fontFamily = Mono, letterSpacing = sp(.4f)))
}
/** A hairline around a panel. */
@Composable internal fun rule() = androidx.compose.foundation.BorderStroke((LookState.spec?.shape?.lineWidth ?: 1f).dp,
    if (LookState.outlines) MaterialTheme.colorScheme.role(LookState.spec?.shape?.lineColour) ?: MaterialTheme.colorScheme.outlineVariant else Color.Transparent)

// Buttons, squared. These stand in for Material's own inside this package, so every screen gets the same shape.
@Composable internal fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: androidx.compose.ui.graphics.Shape = Square, colors: ButtonColors = ButtonDefaults.buttonColors(),
    elevation: ButtonElevation? = null, border: androidx.compose.foundation.BorderStroke? = null, contentPadding: PaddingValues = ButtonDefaults.ContentPadding, content: @Composable RowScope.() -> Unit) =
    androidx.compose.material3.Button(onClick, modifier, enabled, shape, colors, elevation, border, contentPadding, content = content)
@Composable internal fun FilledTonalButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: androidx.compose.ui.graphics.Shape = Square, colors: ButtonColors = ButtonDefaults.filledTonalButtonColors(),
    elevation: ButtonElevation? = null, border: androidx.compose.foundation.BorderStroke? = null, contentPadding: PaddingValues = ButtonDefaults.ContentPadding, content: @Composable RowScope.() -> Unit) =
    androidx.compose.material3.FilledTonalButton(onClick, modifier, enabled, shape, colors, elevation, border, contentPadding, content = content)
@Composable internal fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: androidx.compose.ui.graphics.Shape = Square, colors: ButtonColors = ButtonDefaults.outlinedButtonColors(),
    elevation: ButtonElevation? = null, border: androidx.compose.foundation.BorderStroke? = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = if (enabled) 1f else .4f)), contentPadding: PaddingValues = ButtonDefaults.ContentPadding, content: @Composable RowScope.() -> Unit) =
    androidx.compose.material3.OutlinedButton(onClick, modifier, enabled, shape, colors, elevation, border, contentPadding, content = content)
@Composable internal fun TextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: androidx.compose.ui.graphics.Shape = Square, colors: ButtonColors = ButtonDefaults.textButtonColors(),
    elevation: ButtonElevation? = null, border: androidx.compose.foundation.BorderStroke? = null, contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding, content: @Composable RowScope.() -> Unit) =
    androidx.compose.material3.TextButton(onClick, modifier, enabled, shape, colors, elevation, border, contentPadding, content = content)
/** The shape of one button in a segmented row. */
@Composable internal fun segShape(index: Int, count: Int) = SegmentedButtonDefaults.itemShape(index, count, baseShape = Square)

/** A theme the user can pick. [wallpaper]: whether wallpaper colours can be laid over it. */
internal class ThemeChoice(val id: String, val label: String, val scheme: ColorScheme?, val wallpaper: Boolean = false)
internal val Themes = listOf(
    ThemeChoice("system", "System", null, wallpaper = true), ThemeChoice("light", "Light", Autom8Light, wallpaper = true), ThemeChoice("dark", "Dark", Autom8Dark, wallpaper = true),
    ThemeChoice("black", "Black", Autom8Black, wallpaper = true), ThemeChoice("midnight", "Midnight", Autom8Midnight), ThemeChoice("forest", "Forest", Autom8Forest),
    ThemeChoice("ember", "Ember", Autom8Ember), ThemeChoice("sand", "Sand", Autom8Sand), ThemeChoice("sky", "Sky", Autom8Sky))

/** [frame] is for the app's own screens, where a theme's background picture and overlay are drawn. */
@Composable internal fun Autom8Theme(theme: String, dynamic: Boolean, frame: Boolean = false, content: @Composable () -> Unit) {
    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val context = LocalContext.current
    val choice = Themes.firstOrNull { it.id == theme } ?: Themes.first()
    // A downloaded theme picked in Settings: its colours replace the picked theme's, its style is laid over either.
    @Suppress("UNUSED_VARIABLE") val looks = dev.autom8.data.Looks.changes.intValue
    val look = LookState.load(context)
    val wallpaper = dynamic && choice.wallpaper && Build.VERSION.SDK_INT >= 31 && look?.spec?.full != true
    val scheme = lookScheme(when {
        wallpaper && choice.id == "black" -> dynamicDarkColorScheme(context).onBlack()
        wallpaper -> if (choice.id == "dark" || (choice.id == "system" && systemDark)) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        else -> choice.scheme ?: if (systemDark) Autom8Dark else Autom8Light
    }, look)
    // Status and navigation bar icons follow the theme in use, not the phone's own light or dark mode.
    val view = androidx.compose.ui.platform.LocalView.current
    val lightBars = scheme.background.luminance() > 0.5f
    if (!view.isInEditMode) SideEffect {
        var c = view.context; while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        (c as? android.app.Activity)?.window?.let { w -> androidx.core.view.WindowCompat.getInsetsController(w, view).apply { isAppearanceLightStatusBars = lightBars; isAppearanceLightNavigationBars = lightBars } }
    }
    val art = look?.takeIf { frame && (it.spec.art.set || it.spec.motion.effects.isNotEmpty()) }
    // Pages are see-through over a background picture, which is drawn once behind them all.
    MaterialTheme(colorScheme = if (art?.spec?.art?.background != null) scheme.copy(background = Color.Transparent) else scheme, shapes = lookShapes(Autom8Shapes, look), typography = lookType(Autom8Type, look)) {
        // The same frame with or without art, so switching themes keeps what the screens remember.
        if (frame) LookFrame(art, scheme.background, content) else content()
    }
}

/** A row of themes to pick from, each drawn in its own colours. */
@Composable internal fun ThemePicker(current: String, onPick: (String) -> Unit) {
    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    Row(Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Themes.forEach { t ->
            val s = t.scheme ?: if (systemDark) Autom8Dark else Autom8Light
            val chosen = t.id == current
            Column(Modifier.width(76.dp).clip(Rounded).clickable(role = androidx.compose.ui.semantics.Role.RadioButton, onClickLabel = "Use the ${t.label} theme") { onPick(t.id) }.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(68.dp, 84.dp).clip(Rounded).background(s.background)
                    .border(if (chosen) 2.dp else 1.dp, if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, Rounded).padding(8.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.size(22.dp, 6.dp).clip(CircleShape).background(s.onSurface))
                        Box(Modifier.fillMaxWidth().height(20.dp).clip(RoundedCornerShape(5.dp)).background(s.surfaceContainerHigh))
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { listOf(s.primary, s.secondary, s.tertiary).forEach { Box(Modifier.size(11.dp).clip(CircleShape).background(it)) } }
                    }
                    if (chosen) Icon(Icons.Outlined.CheckCircle, null, Modifier.align(Alignment.BottomEnd).size(18.dp), tint = s.primary)
                }
                Text(t.label, style = MaterialTheme.typography.labelMedium, fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal, color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/** Category accent colours, shared by blocks, triggers and the palette so a colour always means the same thing. */
internal object Accent {
    val Trigger = Color(0xFFE9A23B)
    val Logic = Color(0xFF8E7CF0)
    val Loop = Color(0xFFD873B5)
    val Variable = Color(0xFFE58A4E)
    val Messages = Color(0xFF3FB6A8)
    val Ai = Color(0xFFA77BE3)
    val Device = Color(0xFF4E9BE8)
    val Data = Color(0xFFD9A441)
    val Web = Color(0xFF5DA6C9)
    val Speech = Color(0xFF5DBB82)
    val Note = Color(0xFF8C8F9E)
    val Lua = Color(0xFF7E8798)
    val Function = Color(0xFF4FB0C6)
}

// ---------------------------------------------------------------- Formatting helpers

internal fun date(t: Long): String = SimpleDateFormat("dd MMM, HH:mm:ss", Locale.getDefault()).format(Date(t))
internal fun relativeTime(t: Long, now: Long = System.currentTimeMillis()): String {
    if (t <= 0) return "never"
    val s = (now - t) / 1000
    return when {
        s < 5 -> "just now"
        s < 60 -> "${s}s ago"
        s < 3600 -> "${s / 60}m ago"
        s < 86400 -> "${s / 3600}h ago"
        s < 7 * 86400 -> "${s / 86400}d ago"
        else -> SimpleDateFormat("dd MMM", Locale.getDefault()).format(Date(t))
    }
}
internal fun duration(start: Long, end: Long): String {
    if (end <= 0 || end < start) return ""
    val ms = end - start
    return if (ms < 1000) "${ms} ms" else if (ms < 60000) "%.1f s".format(ms / 1000.0) else "${ms / 60000}m ${(ms % 60000) / 1000}s"
}

// ---------------------------------------------------------------- Triggers

internal data class TriggerInfo(val canonical: String, val label: String, val description: String, val icon: ImageVector, val requirement: String? = null, val group: String = "Phone")

internal val Triggers = listOf(
    TriggerInfo("manual", "Manually", "Runs only when you tap Run, or from another automation.", Icons.Outlined.TouchApp, group = "Basics"),
    TriggerInfo("interval", "Every…", "Repeats on an interval you choose: every few minutes, hours or days.", Icons.Outlined.Update, group = "Time"),
    TriggerInfo("time.daily", "At a time of day", "At a set time, every day or on chosen days.", Icons.Outlined.Alarm, group = "Time"),
    TriggerInfo("sun.rise", "Sunrise", "At sunrise where you are (optionally before or after).", Icons.Outlined.WbTwilight, "Location", group = "Time"),
    TriggerInfo("sun.set", "Sunset", "At sunset where you are (optionally before or after).", Icons.Outlined.NightsStay, "Location", group = "Time"),
    TriggerInfo("calendar.before", "Before a calendar event", "A set number of minutes before an event (optionally only events with certain words, like “shift”).", Icons.Outlined.EventNote, "Calendar", group = "Time"),
    TriggerInfo("calendar.start", "Calendar event starts", "When an event starts (optionally only matching events).", Icons.Outlined.Event, "Calendar", group = "Time"),
    TriggerInfo("scheduled", "Every 15 minutes (classic)", "Repeats roughly every 15 minutes, even with the engine off. Android may delay it when idle.", Icons.Outlined.Schedule, group = "Time"),
    TriggerInfo("location.enter", "Arrive at a place", "When you arrive somewhere (home, work…).", Icons.Outlined.Place, "Location (all the time)", group = "Places & connections"),
    TriggerInfo("location.exit", "Leave a place", "When you leave somewhere.", Icons.Outlined.WrongLocation, "Location (all the time)", group = "Places & connections"),
    TriggerInfo("wifi.connected", "Wi-Fi connected", "When the phone joins a Wi-Fi network (optionally a particular one).", Icons.Outlined.Wifi, "Location (for the network name)", group = "Places & connections"),
    TriggerInfo("wifi.disconnected", "Wi-Fi disconnected", "When the phone leaves a Wi-Fi network.", Icons.Outlined.WifiOff, "Location (for the network name)", group = "Places & connections"),
    TriggerInfo("vpn.connected", "VPN connected", "When any VPN comes up (yours or one an automation started).", Icons.Outlined.VpnLock, group = "Places & connections"),
    TriggerInfo("vpn.disconnected", "VPN disconnected", "When the VPN goes down.", Icons.Outlined.VpnKeyOff, group = "Places & connections"),
    TriggerInfo("bluetooth.connected", "Bluetooth device connected", "When a Bluetooth device connects (car, earbuds, watch…).", Icons.Outlined.BluetoothConnected, "Nearby devices", group = "Places & connections"),
    TriggerInfo("bluetooth.disconnected", "Bluetooth device disconnected", "When a Bluetooth device disconnects.", Icons.Outlined.BluetoothDisabled, "Nearby devices", group = "Places & connections"),
    TriggerInfo("headphones.connected", "Headphones plugged in", "Wired, USB or Bluetooth headphones.", Icons.Outlined.Headphones, group = "Places & connections"),
    TriggerInfo("headphones.disconnected", "Headphones removed", "When headphones disconnect.", Icons.Outlined.HeadsetOff, group = "Places & connections"),
    TriggerInfo("connectivity.changed", "Network changes", "When Wi-Fi, mobile data or offline state changes.", Icons.Outlined.NetworkCheck, group = "Places & connections"),
    TriggerInfo("car.parked", "Car parked", "When the car's Bluetooth disconnects: where you are is saved (event.lat, event.lon, event.address).", Icons.Outlined.LocalParking, "Nearby devices + Location", group = "Places & connections"),
    TriggerInfo("nfc.tag", "NFC tag scanned", "When you tap the phone on an NFC tag written with autom8://tag/<name>.", Icons.Outlined.Nfc, group = "Places & connections"),
    TriggerInfo("power.connected", "Charger connected", "When a charger or USB power source is plugged in.", Icons.Outlined.Power),
    TriggerInfo("power.disconnected", "Charger disconnected", "When the device is unplugged.", Icons.Outlined.PowerOff),
    TriggerInfo("battery.changed", "Battery level changes", "Whenever the battery percentage changes.", Icons.Outlined.BatteryStd),
    TriggerInfo("screen.on", "Screen turns on", "When the display turns on.", Icons.Outlined.LightMode),
    TriggerInfo("screen.off", "Screen turns off", "When the display turns off.", Icons.Outlined.DarkMode),
    TriggerInfo("flashlight.on", "Flashlight turns on", "When the torch is switched on (by you, an app or an automation).", Icons.Outlined.FlashlightOn),
    TriggerInfo("flashlight.off", "Flashlight turns off", "When the torch is switched off.", Icons.Outlined.FlashlightOff),
    TriggerInfo("camera.inUse", "Camera in use", "When any app starts using a camera (including face unlock).", Icons.Outlined.Videocam),
    TriggerInfo("assist.invoked", "Assistant gesture", "When you call up the phone's assistant (long-press the side or home button) with Autom8 chosen as the digital assistant app.", Icons.Outlined.Assistant),
    TriggerInfo("camera.released", "Camera released", "When no app is using a camera any more.", Icons.Outlined.VideocamOff),
    TriggerInfo("device.shake", "Shake the phone", "Shake it firmly a few times.", Icons.Outlined.Vibration),
    TriggerInfo("sound.heard", "A sound is heard", "When something listening with sound.listen notices what it listens for: movement near the phone (sonar), a clap or knock, a beep, a machine starting or stopping.", Icons.Outlined.Hearing),
    TriggerInfo("device.faceDown", "Phone turned face down", "When you put the phone face down.", Icons.Outlined.FlipToBack),
    TriggerInfo("device.faceUp", "Phone turned face up", "When you turn it back over.", Icons.Outlined.FlipToFront),
    TriggerInfo("gesture.drawn", "Gesture drawn", "When you draw one of your saved gestures on the edge handle or the gesture pad.", Icons.Outlined.Gesture, "Record gestures, and choose where to draw them, in the Gestures add-on"),
    TriggerInfo("fingerprint.swipe", "Fingerprint sensor swipe", "A swipe on the fingerprint sensor (only phones whose sensor reports swipes; not in-display ones).", Icons.Outlined.Fingerprint, "Autom8 UI automation"),
    TriggerInfo("steps.goal", "Step goal reached", "Once a day, when your steps pass a number.", Icons.Outlined.DirectionsWalk, "Physical activity"),
    TriggerInfo("call.ringing", "Phone ringing", "When a call comes in.", Icons.Outlined.RingVolume, "Phone"),
    TriggerInfo("call.answered", "Call answered", "When you answer a call.", Icons.Outlined.Call, "Phone"),
    TriggerInfo("call.ended", "Call ended", "When a call ends. event.missed says if it was missed, and event.number and event.name who it was.", Icons.Outlined.CallEnd, "Phone"),
    TriggerInfo("device.boot", "Device restarts", "After the phone finishes booting.", Icons.Outlined.RestartAlt),
    TriggerInfo("notification.received", "Notification arrives", "When an app posts a notification (optionally only one app's, or ones with certain words).", Icons.Outlined.NotificationsActive, "Notification access", group = "Apps & screen"),
    TriggerInfo("notification.removed", "Notification goes away", "When a notification is swiped away or its app takes it down: a timer that finished, a download that completed, a call that ended.", Icons.Outlined.NotificationsOff, "Notification access", group = "Apps & screen"),
    TriggerInfo("bluetooth.battery", "Bluetooth battery changes", "When earbuds, headphones or another Bluetooth device report their battery. Set a level to hear only when it drops below it. event.percent, event.device, event.kind.", Icons.Outlined.BatteryAlert, "Nearby devices", group = "Places & connections"),
    TriggerInfo("media.changed", "Music or video changes", "When something starts or stops playing, the track changes, or it skips back or jumps. event.change says which: track, playing, paused, stopped, jumped, or art (the cover arrived).", Icons.Outlined.MusicNote, "Notification access", group = "Apps & screen"),
    TriggerInfo("notification.words", "Notification with certain words", "When a notification contains any of your words, e.g. “delivered” or a name. Reply to it with notifications.reply and event.key.", Icons.Outlined.MarkChatUnread, "Notification access", group = "Apps & screen"),
    TriggerInfo("messages.received", "Message received", "When a new message arrives in an approved conversation.", Icons.Outlined.Forum, "Notification access + approved conversations", group = "Apps & screen"),
    TriggerInfo("app.foreground", "App opened", "When a chosen app comes to the foreground.", Icons.Outlined.OpenInNew, "Usage access", group = "Apps & screen"),
    TriggerInfo("app.closed", "App closed", "When you leave an app (optionally a particular one).", Icons.Outlined.ExitToApp, "Usage access", group = "Apps & screen"),
    TriggerInfo("app.used", "App used for a while", "When a chosen app has been open for a number of minutes in one go.", Icons.Outlined.HourglassTop, "Usage access", group = "Apps & screen"),
    TriggerInfo("screentime.limit", "Screen time over a limit", "Once a day, when the phone (or one app) has been used for longer than you set.", Icons.Outlined.Timelapse, "Usage access", group = "Apps & screen"),
    TriggerInfo("clipboard.changed", "Something is copied", "When the clipboard changes (optionally only text containing something).", Icons.Outlined.ContentPaste, "Shizuku", group = "Apps & screen"),
    TriggerInfo("qr.scanned", "QR code scanned", "When you scan a code with Autom8's scanner (the Scan QR tile, or autom8://scan).", Icons.Outlined.QrCodeScanner, group = "Apps & screen"),
    TriggerInfo("screen.text", "Text appears on screen", "When some text shows up in any app (or one app), e.g. “Delivered”.", Icons.Outlined.TextFields, "Autom8 UI automation", group = "Apps & screen"),
    TriggerInfo("voice.command", "Voice command", "When a shortcut (or an assistant) sends Autom8 a command. The words are in event.text.", Icons.Outlined.KeyboardVoice, "an autom8://voice shortcut", group = "Apps & screen"),
    TriggerInfo("webhook", "Webhook (from the internet)", "When a message is sent to your private ntfy.sh topic, from any website, script, IFTTT or Home Assistant.", Icons.Outlined.Webhook, "Internet", group = "Apps & screen"),
    TriggerInfo("data.changed", "Shared data changes", "When a shared value in Data is updated.", Icons.Outlined.Storage, group = "Apps & screen"),
    TriggerInfo("email.received", "New email", "When an email arrives in your inbox (looked for every few minutes). event.from, event.subject, event.text.", Icons.Outlined.Email, "Email set up in Settings → Email", group = "Apps & screen"),
    TriggerInfo("share.received", "Shared to Autom8", "When you share text, a link or a picture to Autom8 from any app's Share menu. event.text, event.url (the link in it), event.uri (a picture).", Icons.Outlined.Share, group = "Apps & screen"),
    TriggerInfo("android.broadcast", "Android or app broadcast", "When the system or another app sends a broadcast you name, like android.intent.action.AIRPLANE_MODE or an app's own. event.action, event.data, event.extras.", Icons.Outlined.CellTower, group = "Apps & screen"),
    TriggerInfo("setting.changed", "A setting changes", "When any Android setting changes, like screen_brightness or a secure or global one. event.value and event.before.", Icons.Outlined.Tune, group = "Apps & screen"),
    TriggerInfo("content.changed", "Shared data changes", "When data another app or the system shares changes, like new photos (content://media/external/images/media). event.uri.", Icons.Outlined.Storage, group = "Apps & screen"),
    TriggerInfo("custom", "Custom trigger", "Your own named trigger: another automation fires it with triggers.fire (other apps can too, if you allow it).", Icons.Outlined.Bolt, group = "Basics"),
    TriggerInfo("automation.finished", "Another automation finishes", "When an automation you pick finishes: when it worked, when it failed, or either. event.name, event.succeeded, event.result and event.error say how it went.", Icons.Outlined.Link, group = "Basics"),
    TriggerInfo("watch.button", "Watch button", "When you tap a button you named, in Autom8 on your watch or on its tile.", Icons.Outlined.Watch, "Autom8 on your watch", group = "Watch"),
    TriggerInfo("watch.onWrist", "Watch put on", "When you put your watch on.", Icons.Outlined.Watch, "Autom8 on your watch", group = "Watch"),
    TriggerInfo("watch.offWrist", "Watch taken off", "When you take your watch off.", Icons.Outlined.WatchOff, "Autom8 on your watch", group = "Watch"),
    TriggerInfo("watch.heartRate", "Heart rate above or below", "When your heart rate, as the watch measures it through the day, goes above or below a number.", Icons.Outlined.MonitorHeart, "Autom8 on your watch + its heart-rate permission", group = "Watch"),
    TriggerInfo("watch.shake", "Watch shaken", "A firm shake of your wrist, twice.", Icons.Outlined.Vibration, "Autom8 on your watch", group = "Watch"),
    TriggerInfo("watch.steps", "Watch step goal reached", "Once a day, when the steps your watch counted pass a number.", Icons.Outlined.DirectionsWalk, "Autom8 on your watch + its activity permission", group = "Watch"),
    TriggerInfo("watch.battery", "Watch battery low", "When the watch's battery drops below a level.", Icons.Outlined.BatteryAlert, "Autom8 on your watch", group = "Watch"),
    TriggerInfo("watch.charging", "Watch put on charge", "When the watch starts charging.", Icons.Outlined.BatteryChargingFull, "Autom8 on your watch", group = "Watch"),
    TriggerInfo("watch.unplugged", "Watch taken off charge", "When the watch stops charging.", Icons.Outlined.BatteryStd, "Autom8 on your watch", group = "Watch"),
    TriggerInfo("watch.connected", "Watch connected", "When the watch comes back in reach of the phone.", Icons.Outlined.BluetoothConnected, "Autom8 on your watch", group = "Watch"),
    TriggerInfo("watch.disconnected", "Watch out of reach", "When the phone loses the watch (it's off, or you've walked away from one of them).", Icons.Outlined.BluetoothDisabled, "Autom8 on your watch", group = "Watch"),
)
/** Triggers that have settings (TriggerSettingsDialog). */
internal val TriggersWithOptions = setOf("automation.finished", "interval", "time.daily", "sun.rise", "sun.set", "calendar.before", "calendar.start", "location.enter", "location.exit", "wifi.connected", "wifi.disconnected",
    "bluetooth.connected", "bluetooth.disconnected", "nfc.tag", "app.closed", "screen.text", "webhook", "custom", "android.broadcast", "setting.changed", "content.changed",
    "notification.received", "notification.words", "notification.removed", "media.changed", "bluetooth.battery", "app.foreground", "app.used", "screentime.limit", "steps.goal", "car.parked", "gesture.drawn", "qr.scanned", "clipboard.changed", "fingerprint.swipe", "watch.button", "watch.heartRate", "watch.steps", "watch.battery")
internal fun triggerInfo(canonical: String) = Triggers.firstOrNull { it.canonical == canonical }
    ?: if (canonical == dev.autom8.runtime.Modules.TRIGGER) TriggerInfo(canonical, "Module", "Shared functions: other automations load it with require. It never runs by itself.", Icons.Outlined.Extension) else TriggerInfo(canonical, canonical, "", Icons.Outlined.Bolt)
internal fun triggerLabel(s: String) = triggerInfo(s).label

// ---------------------------------------------------------------- Components

@Composable internal fun SectionHeader(title: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    val side = LookState.spec?.layout?.sections
    Row(modifier.fillMaxWidth().padding(top = 24.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, letterSpacing = androidx.compose.ui.unit.TextUnit(1.1f, androidx.compose.ui.unit.TextUnitType.Sp), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
            textAlign = when (side) { "center" -> androidx.compose.ui.text.style.TextAlign.Center; "end" -> androidx.compose.ui.text.style.TextAlign.End; else -> androidx.compose.ui.text.style.TextAlign.Start })
        action?.let { TextButton(onClick = onAction, contentPadding = PaddingValues(horizontal = 8.dp)) { Text(it) } }
    }
}

/** Legacy alias kept for older call sites. */
@Composable internal fun Section(title: String, action: String? = null, onClick: () -> Unit = {}) = SectionHeader(title, action = action, onAction = onClick)

@Composable internal fun IconBadge(icon: ImageVector, tint: Color, size: Int = 40) {
    Box(Modifier.lookAnim("icons").size(size.dp).clip(Square).background(tint.copy(alpha = .14f)), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint, modifier = Modifier.size((size * .55).dp))
    }
}

/** A single list row inside a grouped card: icon, title, subtitle and an optional trailing slot. */
@Composable internal fun ListRow(
    title: String, subtitle: String? = null, icon: ImageVector? = null, tint: Color = MaterialTheme.colorScheme.primary,
    onClick: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null, onLongClick: (() -> Unit)? = null, below: (@Composable () -> Unit)? = null
) {
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    val press = when {
        onClick != null && onLongClick != null -> Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
        onClick != null -> Modifier.clickable(onClick = onClick)
        else -> Modifier
    }
    Row(
        Modifier.fillMaxWidth().then(press).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // The theme can put a row's icon at the far side, or leave icons out.
        val iconAt = LookState.spec?.layout?.rowIcon ?: "start"
        if (iconAt == "start") icon?.let { IconBadge(it, tint, 36); Spacer(Modifier.width(14.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            below?.let { Spacer(Modifier.height(6.dp)); it() }
        }
        if (trailing != null) { Spacer(Modifier.width(8.dp)); trailing() }
        else if (onClick != null && !(iconAt == "end" && icon != null)) Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        if (iconAt == "end") icon?.let { Spacer(Modifier.width(12.dp)); IconBadge(it, tint, 36) }
    }
}

/** Groups rows into one rounded surface, iOS/Material settings style. */
@Composable internal fun RowGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth().lookEnter(), shape = Square, color = MaterialTheme.colorScheme.surfaceContainerLow, border = rule()) {
        Column(content = content)
    }
}
@Composable internal fun RowDivider() = HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

/** A small outlined tag, such as a category or where something works. */
@Composable internal fun Tag(text: String, icon: ImageVector? = null, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Row(Modifier.border(1.dp, color.copy(alpha = .45f), Square).padding(horizontal = 7.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        icon?.let { Icon(it, null, Modifier.size(13.dp), tint = color); Spacer(Modifier.width(4.dp)) }
        Text(text, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1, softWrap = false)
    }
}

@Composable internal fun StatusPill(text: String, target: Color, modifier: Modifier = Modifier) {
    val color by androidx.compose.animation.animateColorAsState(target, label = "pill")
    Row(modifier.border(1.dp, color.copy(alpha = .55f), Square).padding(horizontal = 7.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).background(color))
        Spacer(Modifier.width(6.dp))
        Text(text.uppercase(), style = MaterialTheme.typography.labelSmall, color = color)
    }
}

@Composable internal fun runColor(state: String): Color = when (state) {
    "succeeded" -> Color(0xFF3FAF6C)
    "failed" -> MaterialTheme.colorScheme.error
    "running", "queued" -> MaterialTheme.colorScheme.primary
    "cancelled", "interrupted" -> Color(0xFFD99A2B)
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}
internal fun runLabel(state: String) = state.replaceFirstChar { it.uppercase() }

@Composable internal fun EmptyState(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}, second: String? = null, onSecond: () -> Unit = {}) {
    Column(modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        IconBadge(icon, MaterialTheme.colorScheme.primary, 64)
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp), textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
        action?.let { FilledTonalButton(onClick = onAction, modifier = Modifier.padding(top = 16.dp)) { Text(it) } }
        second?.let { TextButton(onClick = onSecond, modifier = Modifier.padding(top = 4.dp)) { Text(it) } }
    }
}

/** Hint shown above content; tinted, with an optional action. */
@Composable internal fun Callout(text: String, modifier: Modifier = Modifier, icon: ImageVector = Icons.Outlined.Info, color: Color = MaterialTheme.colorScheme.primary, action: String? = null, onAction: () -> Unit = {}) {
    Surface(modifier.fillMaxWidth(), shape = Square, color = color.copy(alpha = .07f), border = androidx.compose.foundation.BorderStroke(1.dp, color.copy(alpha = .45f))) {
        // Slimmer on a short screen (a phone turned sideways), where height is scarce.
        val short = shortScreen()
        Row(Modifier.padding(horizontal = 12.dp, vertical = if (short) 2.dp else 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = color, modifier = Modifier.size(18.dp))
            Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(horizontal = 10.dp, vertical = if (short) 6.dp else 0.dp))
            action?.let { TextButton(onClick = onAction, contentPadding = if (short) PaddingValues(horizontal = 10.dp, vertical = 0.dp) else ButtonDefaults.TextButtonContentPadding, modifier = if (short) Modifier.heightIn(min = 36.dp) else Modifier) { Text(it) } }
        }
    }
}

/** Card used for "pick one of these" choices in creation sheets. */
@Composable internal fun ActionCard(title: String, body: String, icon: ImageVector, tint: Color = MaterialTheme.colorScheme.primary, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).pressScale(), shape = Square, color = MaterialTheme.colorScheme.surfaceContainerLow, border = rule()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBadge(icon, tint)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
            }
            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Compact tab strip used for sub-sections inside a destination. */
@Composable internal fun SubTabs(tabs: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    PrimaryScrollableTabRow(selectedTabIndex = selected, edgePadding = 16.dp, containerColor = Color.Transparent, divider = { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f)) }) {
        tabs.forEachIndexed { i, label -> Tab(selected = selected == i, onClick = { onSelect(i) }, text = { Text(label) }) }
    }
}

/** A labelled dropdown chooser. */
@Composable internal fun Choice(label: String, value: String, options: List<Pair<String, String>>, onChoose: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        OutlinedCard(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(options.find { it.first == value }?.second ?: value.ifBlank { "Choose…" }, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                }
                Icon(Icons.Outlined.ExpandMore, null)
            }
        }
        AppMenu(expanded, { expanded = false }) { options.forEach { (id, title) -> AppMenuItem(title, null, onClick = { onChoose(id); expanded = false }, selected = id == value) } }
    }
}

/** Two-line text pair used in confirmation dialogs. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ConfirmDialog(title: String, body: String, confirm: String, destructive: Boolean = true, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val accent = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    AppDialog(onDismissRequest = onDismiss, accent = accent, icon = { Icon(if (destructive) Icons.Outlined.DeleteOutline else Icons.Outlined.HelpOutline, null) }, title = { Text(title) }, text = { Text(body) },
        confirmButton = { Button(onClick = onConfirm, colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = if (destructive) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary)) { Text(confirm) } },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("Cancel") } })
}

// ---------------------------------------------------------------- Dialogs and sheets

/**
 * App-wide dialog. Same parameters as Material's AlertDialog, so every popup shares one look:
 * rounded tonal surface, optional tinted icon, scrollable body and right-aligned actions.
 */
@Composable internal fun AppDialog(
    onDismissRequest: () -> Unit, confirmButton: @Composable () -> Unit, modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null, icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null, text: (@Composable () -> Unit)? = null, accent: Color = MaterialTheme.colorScheme.primary
) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismissRequest, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        val shape = Rounded
        Surface(modifier.fillMaxWidth(.92f).widthIn(max = 560.dp).imePadding().shadow(24.dp, shape, ambientColor = accent.copy(alpha = .25f), spotColor = accent.copy(alpha = .25f)),
            shape = shape, color = MaterialTheme.colorScheme.surfaceContainerHigh, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f))) {
            // A soft wash of the accent colour behind the header, like the app's cards and banners.
            Box(Modifier.background(Brush.verticalGradient(listOf(accent.copy(alpha = .10f), Color.Transparent), endY = 420f))) {
                Column(Modifier.padding(top = 24.dp, bottom = 14.dp)) {
                    icon?.let { Box(Modifier.fillMaxWidth().padding(bottom = 14.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(52.dp).clip(Rounded).background(Brush.linearGradient(listOf(accent.copy(alpha = .26f), accent.copy(alpha = .12f)))), contentAlignment = Alignment.Center) {
                            CompositionLocalProvider(LocalContentColor provides accent) { it() } } } }
                    title?.let { Box(Modifier.padding(horizontal = 24.dp).padding(bottom = 10.dp).align(if (icon != null) Alignment.CenterHorizontally else Alignment.Start)) { ProvideTextStyle(MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold, textAlign = if (icon != null) androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Start)) { it() } } }
                    text?.let { Box(Modifier.weight(1f, fill = false).padding(horizontal = 24.dp)) { ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)) { it() } } }
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                        ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)) { dismissButton?.invoke(); Spacer(Modifier.width(8.dp)); confirmButton() }
                    }
                }
            }
        }
    }
}

/**
 * Bottom sheet used for editing: coloured header with icon, scrollable body, sticky actions.
 * Works with the keyboard and in landscape, where a centred dialog would be cramped.
 */
/** A sheet's state: on a short screen (a phone turned sideways) it opens all the way, since half of it would hardly show anything. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun sheetState() = rememberModalBottomSheetState(skipPartiallyExpanded = shortScreen())

/** A short window: a phone turned sideways. */
@Composable internal fun shortScreen() = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 500

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun EditSheet(
    title: String, onDismiss: () -> Unit, icon: ImageVector? = null, color: Color = MaterialTheme.colorScheme.primary, subtitle: String? = null,
    primary: String = "Apply", onPrimary: (() -> Unit)? = null, secondary: (@Composable RowScope.() -> Unit)? = null, error: String? = null, dismissLabel: String = "Cancel",
    content: @Composable ColumnScope.() -> Unit
) {
    val short = shortScreen()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow, dragHandle = if (short) null else ({ BottomSheetDefaults.DragHandle(color = color.copy(alpha = .6f)) })) {
        Column(Modifier.fillMaxWidth().widthIn(max = 720.dp).align(Alignment.CenterHorizontally).imePadding()) {
            Row(Modifier.padding(horizontal = 20.dp).padding(top = if (short) 12.dp else 0.dp, bottom = if (short) 8.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
                icon?.let { IconBadge(it, color, if (short) 32 else 44); Spacer(Modifier.width(14.dp)) }
                Column(Modifier.weight(1f)) {
                    subtitle?.let { Text(it.uppercase(), style = MaterialTheme.typography.labelSmall, color = color, fontWeight = FontWeight.SemiBold) }
                    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                }
            }
            HorizontalDivider(color = color.copy(alpha = .25f))
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
            error?.let { Callout(it, Modifier.padding(horizontal = 20.dp), icon = Icons.Outlined.ErrorOutline, color = MaterialTheme.colorScheme.error) }
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).navigationBarsPadding(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                secondary?.invoke(this)
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = onDismiss) { Text(dismissLabel) }
                if (onPrimary != null) Button(onClick = onPrimary, colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = if (color.luminanceValue() > .5f) Color.Black else Color.White)) { Text(primary) }
            }
        }
    }
}
private fun Color.luminanceValue() = .299f * red + .587f * green + .114f * blue

/** A labelled group inside an edit sheet. */
@Composable internal fun FieldGroup(label: String, hint: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        content()
    }
}

/** Long-press menu entry. */
internal data class MenuAction(val label: String, val icon: ImageVector, val destructive: Boolean = false, val enabled: Boolean = true, val onClick: () -> Unit)

/** The app's dropdown container: rounded, tonal, with a hairline border and soft shadow (every menu uses it). */
@Composable internal fun AppMenu(expanded: Boolean, onDismiss: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(expanded, onDismiss, modifier.widthIn(min = 220.dp).padding(horizontal = 6.dp), shape = Rounded, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 4.dp, shadowElevation = 12.dp, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f)), content = content)
}

/** One row of an [AppMenu]: a small tinted icon badge (like the cards), label and optional hint. */
@Composable internal fun AppMenuItem(label: String, icon: ImageVector?, onClick: () -> Unit, tint: Color = MaterialTheme.colorScheme.primary, destructive: Boolean = false, enabled: Boolean = true, hint: String? = null, selected: Boolean = false) {
    val color = if (destructive) MaterialTheme.colorScheme.error else tint
    DropdownMenuItem(
        text = { Column { Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, color = if (destructive) MaterialTheme.colorScheme.error else Color.Unspecified)
            hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } } },
        onClick = onClick, enabled = enabled,
        leadingIcon = icon?.let { { Box(Modifier.size(32.dp).clip(Rounded).background(color.copy(alpha = if (enabled) .14f else .06f)), contentAlignment = Alignment.Center) { Icon(it, null, tint = color.copy(alpha = if (enabled) 1f else .4f), modifier = Modifier.size(18.dp)) } } },
        trailingIcon = if (selected) ({ Icon(Icons.Outlined.Check, null, tint = MaterialTheme.colorScheme.primary) }) else null,
        modifier = Modifier.padding(horizontal = 4.dp).clip(Rounded),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp))
}

/** A dropdown of MenuActions, used by long-press and ⋮ buttons alike. */
@Composable internal fun ActionMenu(expanded: Boolean, onDismiss: () -> Unit, actions: List<MenuAction>, title: String? = null) {
    AppMenu(expanded, onDismiss) {
        title?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 4.dp)) }
        actions.forEach { a ->
            if (a.label == "-") HorizontalDivider(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
            else AppMenuItem(a.label, a.icon, onClick = { onDismiss(); a.onClick() }, destructive = a.destructive, enabled = a.enabled)
        }
    }
}
internal val MenuDivider = MenuAction("-", Icons.Outlined.Remove) {}

// ---------------------------------------------------------------- Motion

/** Springy shrink while pressed. Observes touches without consuming them, so clicks and long-presses still work. */
internal fun Modifier.pressScale(pressed: Float = .97f): Modifier = composed {
    val how = LookState.spec?.motion?.press
    if (how == "none") return@composed this
    var down by remember { mutableStateOf(false) }
    val scale by androidx.compose.animation.core.animateFloatAsState(if (!down) 1f else if (how == "grow") 2f - pressed else pressed, androidx.compose.animation.core.spring(dampingRatio = .55f, stiffness = 600f), label = "press")
    this.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
            down = true
            waitForUpOrCancellation(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
            down = false
        }
    }.graphicsLayer { scaleX = scale; scaleY = scale }
}

/** Standard enter/exit used for banners and callouts that come and go. */
internal val AppearEnter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220)) + androidx.compose.animation.expandVertically(androidx.compose.animation.core.spring(stiffness = 500f))
internal val AppearExit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160)) + androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(200))


/** Shown where it matters when a cloud AI provider is refusing requests (spending cap, billing, quota): otherwise things just seem to get worse for no reason. */
@Composable internal fun AiProblemBanner(app: dev.autom8.Autom8App, modifier: Modifier = Modifier) {
    val problem = remember { mutableStateOf(dev.autom8.ai.AiClient.problem(app)) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(5000); problem.value = dev.autom8.ai.AiClient.problem(app) } }
    val p = problem.value ?: return
    Callout(p.second, modifier, icon = Icons.Outlined.Warning, color = MaterialTheme.colorScheme.error, action = if (p.third != null) "Fix it" else null) {
        p.third?.let { runCatching { app.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(it)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }
}

/** A password or key field's hidden state: dots until the eye is tapped. */
@androidx.compose.runtime.Stable internal class Hidden { var on by androidx.compose.runtime.mutableStateOf(true) }
@Composable internal fun rememberHidden() = androidx.compose.runtime.remember { Hidden() }
internal val Hidden.mask: androidx.compose.ui.text.input.VisualTransformation get() = if (on) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None
@Composable internal fun Eye(h: Hidden) = androidx.compose.material3.IconButton(onClick = { h.on = !h.on }) {
    androidx.compose.material3.Icon(if (h.on) androidx.compose.material.icons.Icons.Outlined.Visibility else androidx.compose.material.icons.Icons.Outlined.VisibilityOff, if (h.on) "Show" else "Hide") }

/**
 * Scrolls sideways, and fades the edge that has more beyond it, so a row of chips reads as one you can swipe.
 */
@Composable internal fun Modifier.sideScroll(fade: androidx.compose.ui.unit.Dp = 28.dp): Modifier {
    val state = androidx.compose.foundation.rememberScrollState()
    return this.graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val w = fade.toPx()
            if (state.canScrollForward) drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - w, endX = size.width),
                topLeft = androidx.compose.ui.geometry.Offset(size.width - w, 0f), size = androidx.compose.ui.geometry.Size(w, size.height), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
            if (state.canScrollBackward) drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = 0f, endX = w),
                size = androidx.compose.ui.geometry.Size(w, size.height), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
        }
        .horizontalScroll(state)
}

/** The bottom-right action button used on screens inside a tab, matching the Scaffold's floating button on the others. */
@Composable internal fun CornerButton(text: String, icon: ImageVector, modifier: Modifier = Modifier, busy: Boolean = false, onClick: () -> Unit) {
    ExtendedFloatingActionButton(onClick = { if (!busy) onClick() }, icon = {
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Icon(icon, null)
    }, text = { Text(text) }, modifier = modifier.padding(16.dp).pressScale(), shape = Square)
}

/**
 * One filter as a single chip: it shows the current choice and opens a short list of the others. Highlighted when it
 * isn't on its first (default) choice, so a row of these says at a glance what's being narrowed down.
 */
@Composable internal fun DropFilter(options: List<Pair<String, String>>, current: String, onPick: (String) -> Unit, modifier: Modifier = Modifier, title: String? = null) {
    var open by remember { mutableStateOf(false) }
    val label = options.firstOrNull { it.first == current }?.second ?: options.firstOrNull()?.second.orEmpty()
    Box(modifier) {
        FilterChip(current != options.firstOrNull()?.first, { open = true }, label = { Text(label, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
            trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, null, Modifier.size(18.dp)) }, modifier = Modifier.widthIn(max = 220.dp).semantics { if (title != null) contentDescription = "$title: $label" })
        AppMenu(open, { open = false }) {
            options.forEach { (k, l) -> AppMenuItem(l, null, onClick = { open = false; onPick(k) }, selected = k == current) }
        }
    }
}
