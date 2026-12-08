package dev.autom8.data

import android.content.Context
import android.content.Intent
import dev.autom8.autom8
import dev.autom8.core.Registry
import dev.autom8.core.Symbol

class AppCatalog(private val context: Context) {
    fun populate(registry: Registry) {
        val pm=context.packageManager
        val apps=pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0).map { it.activityInfo.packageName to it.loadLabel(pm).toString() }.distinctBy { it.first }.sortedBy {it.first}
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
