package dev.autom8.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.data.Automation
import dev.autom8.runtime.Energy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Settings → Battery: what Autom8, its automations and add-ons use, and when to warn. */
@Composable internal fun BatteryPage(modifier: Modifier, app: Autom8App, onOpen: (Automation) -> Unit) {
    var week by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    Polling(60_000) { tick++ }
    class Loaded(val uses: List<Energy.Use>, val capacity: Double, val whole: Pair<Long, Long>?, val heavy: Set<String>)
    var saver by remember { mutableStateOf(dev.autom8.runtime.BatterySaver.on(app)) }
    var saverAt by remember { mutableIntStateOf(dev.autom8.runtime.BatterySaver.level(app)) }
    var saverAddons by remember { mutableStateOf(dev.autom8.runtime.BatterySaver.addons(app)) }
    val loaded by produceState<Loaded?>(null, week, tick) {
        value = withContext(Dispatchers.IO) { Loaded(Energy.breakdown(app, System.currentTimeMillis() - (if (week) 7 else 1) * 86_400_000L), Energy.capacity(app), Energy.whole(app), runCatching { dev.autom8.runtime.BatterySaver.heavy(app) }.getOrDefault(emptySet())) }
    }
    fun pct(mah: Double, cap: Double) = mah / cap * 100.0
    fun shown(p: Double) = when { p < 0.1 -> "under 0.1%"; p < 10 -> "%.1f%%".format(p); else -> "%.0f%%".format(p) }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 0.dp, 16.dp, 32.dp)) {
        val l = loaded
        l?.whole?.let { (cpu, onBattery) -> if (onBattery > 0) {
            val p = pct(Energy.wholeMah(cpu), l.capacity)
            Text("Since the phone was last unplugged (${(onBattery / 3_600_000.0).let { if (it < 1) "${(it * 60).toInt()} min" else "%.0f h".format(it) }}), Autom8 used ${shown(p).let { if (it.startsWith("under")) it else "about $it" }} of the battery.",
                style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 4.dp))
        } }
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!week, { week = false }, label = { Text("Last day") })
            FilterChip(week, { week = true }, label = { Text("Last week") })
        }
        if (l == null) { Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }; return@Column }
        val uses = l.uses.filter { it.mah > 0.0005 }
        val saverOn = saver; val saverAddonsOn = saverAddons; val heavyNow = l.heavy
        SectionHeader("Automations and add-ons")
        if (uses.isEmpty()) Text("Nothing has run in this time.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else {
            val top = uses.first().mah
            RowGroup { uses.take(30).forEachIndexed { i, u ->
                if (i > 0) RowDivider()
                val p = pct(u.mah, l.capacity)
                val automation = if (u.addon) null else app.db.automation(u.id)
                Column(Modifier.fillMaxWidth().let { m -> if (automation != null) m.clickable { onOpen(automation) } else m }.padding(16.dp, 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (u.addon) Icons.Outlined.Extension else Icons.Outlined.AccountTree, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(12.dp))
                        Text(u.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1)
                        Text(shown(p), style = MaterialTheme.typography.labelLarge, color = if (p >= Energy.warnAt(app).coerceAtLeast(1)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                    }
                    Box(Modifier.padding(start = 32.dp, top = 6.dp).fillMaxWidth().height(4.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
                        Box(Modifier.fillMaxWidth((u.mah / top).toFloat().coerceIn(0.02f, 1f)).fillMaxHeight().background(if (p >= Energy.warnAt(app).coerceAtLeast(1)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary))
                    }
                    Text((if (u.runs > 0) "${u.runs} run${if (u.runs == 1) "" else "s"} · " else "") + "mostly ${u.mostly}" + if (u.addon) " · add-on" else "",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 32.dp, top = 4.dp))
                    if (u.id in heavyNow && (if (u.addon) saverAddonsOn else saverOn)) {
                        var kept by remember(u.id) { mutableStateOf(u.id in dev.autom8.runtime.BatterySaver.kept(app)) }
                        FilterChip(kept, { kept = !kept; dev.autom8.runtime.BatterySaver.keep(app, u.id, kept) }, label = { Text(if (kept) "Keeps running" else "Keep running") },
                            leadingIcon = if (kept) ({ Icon(Icons.Outlined.Check, null, Modifier.size(16.dp)) }) else null, modifier = Modifier.padding(start = 32.dp, top = 2.dp))
                    }
                }
            } }
        }
        SectionHeader("Battery saver")
        RowGroup {
            ListRow("Pause heavy automations", if (saver) "Below $saverAt% and not charging, they wait. They stay on, and ones on a schedule run as soon as you plug in." else "Off",
                Icons.Outlined.BatterySaver, Accent.Device, trailing = { Switch(saver, { saver = it; app.db.set("settings", "battery.saver", it) }) })
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
            ListRow("Pause heavy add-ons", if (saverAddons) "Below $saverAt% and not charging, they wait and carry on when you plug in. They stay on." else "Off",
                Icons.Outlined.Extension, Accent.Lua, trailing = { Switch(saverAddons, { saverAddons = it; app.db.set("settings", "battery.saverAddons", it) }) })
            if (saver || saverAddons) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
                Column(Modifier.padding(16.dp, 8.dp)) {
                    Choice("Starts at", saverAt.toString(), listOf("10" to "10% battery", "15" to "15% battery", "20" to "20% battery", "30" to "30% battery", "50" to "50% battery")) { saverAt = it.toInt(); app.db.set("settings", "battery.saverAt", saverAt) }
                }
                val waiting = remember(tick) { dev.autom8.runtime.BatterySaver.waiting(app) }
                if (waiting > 0) { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
                    ListRow("$waiting waiting for the charger", "Paused for now, not turned off: they run once when you plug in", Icons.Outlined.HourglassTop, Accent.Trigger) }
            }
        }
        if (saver || saverAddons) Text("Paused means waiting, not turned off: nothing is switched off, and anything you mark “Keep running” in the list above always runs.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, top = 6.dp))

        SectionHeader("Warnings")
        RowGroup { Column(Modifier.padding(16.dp)) {
            var warn by remember { mutableIntStateOf(Energy.warnAt(app)) }
            Choice("Tell me when one uses more than", warn.toString(), listOf("2" to "2% of the battery a day", "5" to "5% of the battery a day", "10" to "10% of the battery a day", "0" to "Never")) {
                warn = it.toInt(); Energy.setWarnAt(app, warn)
            }
        } }
        Text("Figures are estimates from what Autom8 measures as things run: processor time, keeping the phone awake, finding your location, drawing on the screen and data. Android's own battery page shows Autom8 as a whole.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
    }
}
