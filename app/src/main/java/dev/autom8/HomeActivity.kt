package dev.autom8

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableIntStateOf
import dev.autom8.system.Home
import dev.autom8.ui.Autom8Theme
import dev.autom8.ui.HomeScreen
import dev.autom8.ui.homeAppsChanged

/** The home screen, when the person chose Autom8 as the home app (see [Home]). Drawn over the wallpaper. */
class HomeActivity: ComponentActivity() {
    private val shown = mutableIntStateOf(0)
    private val reset = mutableIntStateOf(0)
    private val packages = object: BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { Home.forget(); homeAppsChanged.intValue++ } }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        registerReceiver(packages, IntentFilter().apply { addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addAction(Intent.ACTION_PACKAGE_CHANGED); addDataScheme("package") })
        val app = autom8
        setContent { Autom8Theme("dark", app.db.get("settings", "dynamicColor") as? Boolean ?: false) { HomeScreen(app, shown.intValue, reset.intValue) } }
    }
    override fun onResume() { super.onResume(); shown.intValue++ }
    // The Home button while already home goes back to the top.
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); if (intent.hasCategory(Intent.CATEGORY_HOME)) reset.intValue++ }
    override fun onDestroy() { runCatching { unregisterReceiver(packages) }; super.onDestroy() }
}
