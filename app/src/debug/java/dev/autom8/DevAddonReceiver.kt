package dev.autom8

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.autom8.data.UserAddons
import dev.autom8.ui.Setup
import java.io.File

/**
 * Debug builds only. Installs an add-on file from the app's files folder and keeps it switched on if it was on before
 * (or with --ez on true), so testing a change doesn't go through the import dialog and the setup sheet each time.
 *   adb shell am broadcast -a dev.autom8.DEV_ADDON -n dev.autom8/.DevAddonReceiver --es file dev.autom8 [--ez on true]
 * The result is logged under the tag Autom8Dev.
 */
class DevAddonReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as Autom8App
        val name = intent.getStringExtra("file") ?: "dev.autom8"
        val forceOn = intent.getBooleanExtra("on", false)
        val done = goAsync()
        Thread {
            try {
                val wasOn = UserAddons.all(app.db).filter { it.on }.map { it.id }.toSet()
                val r = File(app.filesDir, File(name).name).inputStream().use { UserAddons.install(app, it) }
                val on = r.addon.id in wasOn || forceOn
                Handler(Looper.getMainLooper()).post {
                    try {
                        if (on) Setup.turnOn(app, Setup.Request(r.addon.name, addon = r.addon.id))
                        Log.i(TAG, "ok ${r.addon.id} ${r.addon.version} on=$on updated=${r.updated} problems=${r.problems}")
                    } catch (e: Exception) { Log.e(TAG, "failed turning on: ${e.message}", e) } finally { done.finish() }
                }
            } catch (e: Exception) { Log.e(TAG, "failed: ${e.message}", e); done.finish() }
        }.start()
    }
    private companion object { const val TAG = "Autom8Dev" }
}
