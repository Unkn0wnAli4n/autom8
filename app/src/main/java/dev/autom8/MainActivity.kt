package dev.autom8

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.autom8.ui.Autom8UI

class MainActivity: ComponentActivity() {
    override fun onStart() {super.onStart();if(dev.autom8.runtime.RuntimeService.enabled(this))dev.autom8.runtime.RuntimeService.start(this)}
    override fun onCreate(savedInstanceState: Bundle?) {super.onCreate(savedInstanceState);enableEdgeToEdge();setContent {Autom8UI(autom8)};if(intent?.getBooleanExtra("agent",false)==true)dev.autom8.system.HiddenScreen.watchRequest.intValue++}
    override fun onNewIntent(intent: android.content.Intent) {super.onNewIntent(intent);if(intent.getBooleanExtra("agent",false))dev.autom8.system.HiddenScreen.watchRequest.intValue++}
    override fun onResume() {super.onResume();dev.autom8.system.InputRequests.foreground++;dev.autom8.system.AccessibilityKeeper.ensure(this)}
    override fun onPause() {dev.autom8.system.InputRequests.foreground=(dev.autom8.system.InputRequests.foreground-1).coerceAtLeast(0);super.onPause()}
}
