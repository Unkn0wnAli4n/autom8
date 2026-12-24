package dev.autom8

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.autom8.ui.Autom8UI

class MainActivity: ComponentActivity() {
    /** An automation or add-on file opened with Autom8 from another app (see the VIEW filter in the manifest). */
    private fun file(intent: android.content.Intent?) {intent?.getStringExtra("settings")?.let {settingsPage.value=it};if(intent?.getStringExtra("tab")=="data")tab.value=dev.autom8.ui.DATA_TAB;if(intent?.action==android.content.Intent.ACTION_VIEW)intent.data?.let {if(it.scheme=="content" || it.scheme=="file")opened.value=it else if(it.scheme=="autom8" && it.host=="library")dev.autom8.system.Library.link(this,it)}}
    companion object {val opened=androidx.compose.runtime.mutableStateOf<android.net.Uri?>(null)
        /** A tab to show, asked for from outside (the values widget asks for Data). */
        val tab=androidx.compose.runtime.mutableStateOf<Int?>(null)
        /** A settings page to open, asked for from outside (the battery warning asks for "battery"). */
        val settingsPage=androidx.compose.runtime.mutableStateOf<String?>(null)}
    /** Debug builds only: an error on the main thread or a background thread, to check how errors are handled. */
    private fun testCrash(intent: android.content.Intent?) {
        if(!BuildConfig.DEBUG)return
        when(intent?.getStringExtra("test_error")) {
            "main" -> error("Test error on the main thread")
            "background" -> Thread {dev.autom8.runtime.Crashes.working(intent.getStringExtra("blame")) {error("Test error on a background thread")}}.start()
        }
    }
    override fun onStart() {super.onStart();if(dev.autom8.runtime.RuntimeService.enabled(this))dev.autom8.runtime.RuntimeService.start(this)}
    override fun onCreate(savedInstanceState: Bundle?) {super.onCreate(savedInstanceState);enableEdgeToEdge();dev.autom8.ui.Motion.attach(this);setContent {Autom8UI(autom8)};if(savedInstanceState==null)file(intent);if(intent?.getBooleanExtra("agent",false)==true)dev.autom8.system.HiddenScreen.watchRequest.intValue++}
    override fun onNewIntent(intent: android.content.Intent) {super.onNewIntent(intent);file(intent);testCrash(intent);if(intent.getBooleanExtra("agent",false))dev.autom8.system.HiddenScreen.watchRequest.intValue++}
    override fun onResume() {super.onResume();dev.autom8.ui.Motion.read(this);dev.autom8.system.InputRequests.foreground++;dev.autom8.system.AccessibilityKeeper.ensure(this);dev.autom8.system.AgentControls.refresh(this)}
    override fun onPause() {dev.autom8.system.InputRequests.foreground=(dev.autom8.system.InputRequests.foreground-1).coerceAtLeast(0);dev.autom8.system.AgentControls.refresh(this);super.onPause()}
}
