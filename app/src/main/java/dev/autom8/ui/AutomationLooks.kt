package dev.autom8.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.data.Automation

/** A per-automation icon and colour, chosen by the person (stored in settings as look.<id>). */
internal object AutomationLooks {
    val Icons = linkedMapOf(
        "bolt" to androidx.compose.material.icons.Icons.Outlined.Bolt, "bell" to androidx.compose.material.icons.Icons.Outlined.Notifications, "chat" to androidx.compose.material.icons.Icons.Outlined.Forum,
        "robot" to androidx.compose.material.icons.Icons.Outlined.SmartToy, "sparkle" to androidx.compose.material.icons.Icons.Outlined.AutoAwesome, "work" to androidx.compose.material.icons.Icons.Outlined.Work,
        "calendar" to androidx.compose.material.icons.Icons.Outlined.CalendarMonth, "clock" to androidx.compose.material.icons.Icons.Outlined.Schedule, "alarm" to androidx.compose.material.icons.Icons.Outlined.Alarm,
        "home" to androidx.compose.material.icons.Icons.Outlined.Home, "bed" to androidx.compose.material.icons.Icons.Outlined.Bedtime, "sun" to androidx.compose.material.icons.Icons.Outlined.WbSunny,
        "battery" to androidx.compose.material.icons.Icons.Outlined.BatteryChargingFull, "wifi" to androidx.compose.material.icons.Icons.Outlined.Wifi, "phone" to androidx.compose.material.icons.Icons.Outlined.PhoneAndroid,
        "music" to androidx.compose.material.icons.Icons.Outlined.MusicNote, "voice" to androidx.compose.material.icons.Icons.Outlined.RecordVoiceOver, "camera" to androidx.compose.material.icons.Icons.Outlined.PhotoCamera,
        "car" to androidx.compose.material.icons.Icons.Outlined.DirectionsCar, "run" to androidx.compose.material.icons.Icons.Outlined.DirectionsRun, "heart" to androidx.compose.material.icons.Icons.Outlined.FavoriteBorder,
        "money" to androidx.compose.material.icons.Icons.Outlined.Payments, "cart" to androidx.compose.material.icons.Icons.Outlined.ShoppingCart, "mail" to androidx.compose.material.icons.Icons.Outlined.Mail,
        "web" to androidx.compose.material.icons.Icons.Outlined.Public, "code" to androidx.compose.material.icons.Icons.Outlined.Code, "game" to androidx.compose.material.icons.Icons.Outlined.SportsEsports,
        "book" to androidx.compose.material.icons.Icons.Outlined.MenuBook, "pin" to androidx.compose.material.icons.Icons.Outlined.Place, "lock" to androidx.compose.material.icons.Icons.Outlined.Lock,
        "star" to androidx.compose.material.icons.Icons.Outlined.StarOutline, "flag" to androidx.compose.material.icons.Icons.Outlined.Flag,
    )
    val Colors = listOf(0xFFE9A23B, 0xFFE58A4E, 0xFFE5636B, 0xFFD873B5, 0xFFA77BE3, 0xFF8E7CF0, 0xFF4E9BE8, 0xFF4FB0C6, 0xFF3FB6A8, 0xFF5DBB82, 0xFFB5C24A, 0xFF8C8F9E).map { Color(it) }
    data class Look(val icon: String?, val color: Color?)
    fun of(app: Autom8App, id: String): Look {
        val m = app.db.get("settings", "look.$id") as? Map<*, *> ?: return Look(null, null)
        return Look(m["icon"] as? String, (m["color"] as? Number)?.let { Color((it.toLong() and 0xFFFFFFFFL).toInt()) })
    }
    fun save(app: Autom8App, id: String, look: Look) = app.db.set("settings", "look.$id", if (look.icon == null && look.color == null) null else mapOf("icon" to look.icon, "color" to look.color?.let { colorInt(it).toLong() and 0xFFFFFFFFL }))
    private fun colorInt(c: Color) = android.graphics.Color.argb((c.alpha * 255).toInt(), (c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt())
}

/** Pick an icon and a colour for an automation; Reset goes back to the trigger's icon. */
@Composable internal fun LookDialog(app: Autom8App, a: Automation, onDismiss: () -> Unit, onSaved: () -> Unit) {
    val current = remember { AutomationLooks.of(app, a.id) }
    var icon by remember { mutableStateOf(current.icon) }
    var color by remember { mutableStateOf(current.color) }
    val shownIcon = icon?.let { AutomationLooks.Icons[it] } ?: triggerInfo(a.trigger).icon
    val shownColor = color ?: Accent.Trigger
    AppDialog(onDismissRequest = onDismiss, title = {
        Row(verticalAlignment = Alignment.CenterVertically) { IconBadge(shownIcon, shownColor); Spacer(Modifier.width(12.dp)); Text(a.name, maxLines = 1) }
    }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Colour", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                AutomationLooks.Colors.take(6).forEach { c -> ColorDot(c, c == color) { color = c } }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                AutomationLooks.Colors.drop(6).forEach { c -> ColorDot(c, c == color) { color = c } }
            }
            Text("Icon", style = MaterialTheme.typography.labelLarge)
            LazyVerticalGrid(GridCells.Adaptive(48.dp), Modifier.heightIn(max = 260.dp), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(AutomationLooks.Icons.entries.toList(), key = { it.key }) { (name, vector) ->
                    val selected = name == icon
                    Box(Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(if (selected) shownColor.copy(alpha = .22f) else MaterialTheme.colorScheme.surfaceContainerHigh)
                        .border(if (selected) 2.dp else 0.dp, if (selected) shownColor else Color.Transparent, RoundedCornerShape(14.dp)).clickable { icon = name }, contentAlignment = Alignment.Center) {
                        Icon(vector, name, tint = if (selected) shownColor else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = { AutomationLooks.save(app, a.id, AutomationLooks.Look(icon, color)); onSaved() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { AutomationLooks.save(app, a.id, AutomationLooks.Look(null, null)); onSaved() }) { Text("Reset") } })
}

@Composable private fun ColorDot(c: Color, selected: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(34.dp).clip(CircleShape).background(c).border(if (selected) 3.dp else 0.dp, MaterialTheme.colorScheme.onSurface, CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        if (selected) Icon(androidx.compose.material.icons.Icons.Outlined.Check, null, tint = Color.White, modifier = Modifier.size(18.dp))
    }
}
