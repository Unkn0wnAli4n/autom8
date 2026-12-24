package dev.autom8.data

import android.content.Context
import android.content.Intent
import dev.autom8.autom8
import dev.autom8.core.Registry
import dev.autom8.core.Symbol

class AppCatalog(private val context: Context) {
    companion object {
        @Volatile private var cached: List<Pair<String,String>>?=null
        @Volatile private var cachedAt=0L
        private var watching=false
        /** The apps with a launcher icon and their names. Asking Android takes a few hundred ms, so the answer is kept until an app is added, removed or changed (or half an hour passes). */
        fun installed(context: Context): List<Pair<String,String>> {
            val c=context.applicationContext
            synchronized(this) {
                if(!watching) runCatching {
                    val forget=object: android.content.BroadcastReceiver() {override fun onReceive(x: Context?,i: Intent?) {cached=null}}
                    val changes=android.content.IntentFilter().apply {addAction(Intent.ACTION_PACKAGE_ADDED);addAction(Intent.ACTION_PACKAGE_REMOVED);addAction(Intent.ACTION_PACKAGE_CHANGED);addAction(Intent.ACTION_PACKAGE_REPLACED);addDataScheme("package")}
                    val locale=android.content.IntentFilter(Intent.ACTION_LOCALE_CHANGED)
                    if(android.os.Build.VERSION.SDK_INT>=33) {c.registerReceiver(forget,changes,Context.RECEIVER_NOT_EXPORTED);c.registerReceiver(forget,locale,Context.RECEIVER_NOT_EXPORTED)}
                    else {c.registerReceiver(forget,changes);c.registerReceiver(forget,locale)}
                    watching=true
                }
            }
            val now=android.os.SystemClock.elapsedRealtime()
            cached?.takeIf {watching && now-cachedAt<30*60_000L}?.let {return it}
            val pm=c.packageManager
            return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0).map { it.activityInfo.packageName to it.loadLabel(pm).toString() }.distinctBy { it.first }.sortedBy {it.first}
                .also {cached=it;cachedAt=now}
        }
    }
    fun populate(registry: Registry) {
        val pm=context.packageManager
        val apps=installed(context)
        val known=mapOf("com.discord" to "Discord", "com.whatsapp" to "WhatsApp", "com.google.android.youtube" to "YouTube", "org.telegram.messenger" to "Telegram", "com.android.chrome" to "Chrome")
        val used=mutableSetOf<String>()
        (known.keys + apps.map {it.first}).distinct().forEach { pkg ->
            val installed=apps.any {it.first==pkg}
            val label=apps.find {it.first==pkg}?.second ?: known[pkg] ?: pkg
            var alias=known[pkg] ?: label.replace(Regex("[^A-Za-z0-9_]"),"").let { if(it.isEmpty() || it.first().isDigit()) "App_$it" else it }
            if(alias in used) alias += "_"+pkg.replace('.','_')
            used += alias
            registry.register(Symbol("apps.$alias",pkg,label,installed,true))
        }
        val custom=(context.autom8.db.get("settings","appAliases") as? Map<*,*>).orEmpty()
        custom.forEach { (name,pkg) ->
            if(name is String && pkg is String) registry.register(Symbol("apps.$name",pkg,"Custom application alias",apps.any {it.first==pkg},true))
        }
    }
}
