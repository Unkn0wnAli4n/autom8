package dev.autom8.system

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.provider.Settings
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The general way in and out of Android for automations and add-ons: intents (activities, services, broadcasts, results),
 * other apps' shared data (content providers), any setting, installed apps and Android permissions. Instead of one function
 * per app or feature, anything another app or the system offers through these is reachable without an Autom8 update.
 *
 * Guards: nothing can be aimed at Autom8 itself (its own parts are reached through its own functions, with their own access),
 * no URI permissions can be handed out, and data that has its own access in Autom8 (contacts, calendar, texts, calls,
 * settings) still needs that access.
 */
object AndroidBridge {
    // ------------------------------------------------------------ Values: Lua tables <-> Bundles

    /** A Lua list arrives as a List or as a table keyed 1..n. */
    fun seq(v: Any?): List<Any?>? = when (v) {
        is List<*> -> v
        is Map<*, *> -> if (v.isNotEmpty() && v.keys.all { it is Number }) {
            val keys = v.keys.map { (it as Number).toInt() }.sorted()
            if (keys == (1..keys.size).toList()) keys.map { k -> v.entries.first { (it.key as Number).toInt() == k }.value } else null
        } else null
        else -> null
    }

    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    fun bytes(hex: String): ByteArray {
        val h = hex.filter { !it.isWhitespace() && it != ':' && it != '-' }
        require(h.length % 2 == 0 && h.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) { "Bytes are written as hex, two digits a byte, like \"0a1bff\"" }
        return ByteArray(h.length / 2) { i -> h.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    private val TYPED = setOf("int", "long", "short", "byte", "float", "double", "char", "string", "boolean", "uri", "bytes", "strings", "ints", "longs",
        "floats", "doubles", "booleans", "stringList", "intList", "bundle", "component", "intent", "chars")

    /**
     * Lua table to Bundle. Plain values: text, true/false, whole numbers (int, or long when too big), other numbers (double),
     * lists of text (String[]) or whole numbers (int[]), and tables (a nested Bundle). For an exact Android type, give a
     * one-key table: {long = 5}, {float = 1.5}, {uri = "content://…"}, {bytes = "0a1b"}, {stringList = {…}}, {component = "pkg/.Cls"}, {intent = {…}}…
     */
    fun bundle(context: Context, m: Map<*, *>): Bundle = Bundle().also { b -> m.forEach { (k, v) -> put(context, b, k.toString(), v) } }

    @Suppress("UNCHECKED_CAST")
    private fun put(context: Context, b: Bundle, k: String, v: Any?) {
        when (v) {
            null -> b.putString(k, null)
            is String -> b.putString(k, v)
            is Boolean -> b.putBoolean(k, v)
            is Number -> {
                val d = v.toDouble()
                if (v is Long || v is Int || d == Math.floor(d) && !d.isInfinite()) { val l = v.toLong(); if (l in Int.MIN_VALUE..Int.MAX_VALUE) b.putInt(k, l.toInt()) else b.putLong(k, l) }
                else b.putDouble(k, d)
            }
            is Map<*, *> -> {
                val list = seq(v)
                if (list != null) putList(b, k, list)
                else if (v.size == 1 && v.keys.first().toString() in TYPED) typed(context, b, k, v.keys.first().toString(), v.values.first())
                else b.putBundle(k, bundle(context, v))
            }
            is List<*> -> putList(b, k, v)
            else -> b.putString(k, v.toString())
        }
    }
    private fun putList(b: Bundle, k: String, list: List<Any?>) {
        when {
            list.all { it is Number && it.toDouble() == Math.floor(it.toDouble()) } -> b.putIntArray(k, list.map { (it as Number).toInt() }.toIntArray())
            list.all { it is Number } -> b.putDoubleArray(k, list.map { (it as Number).toDouble() }.toDoubleArray())
            list.all { it is Boolean } -> b.putBooleanArray(k, list.map { it as Boolean }.toBooleanArray())
            else -> b.putStringArray(k, list.map { it?.toString() }.toTypedArray())
        }
    }
    private fun nums(v: Any?) = (seq(v) ?: error("Expected a list")).map { (it as? Number) ?: it.toString().toDouble() }
    private fun typed(context: Context, b: Bundle, k: String, type: String, v: Any?) {
        fun n() = (v as? Number) ?: v.toString().toDouble()
        when (type) {
            "int" -> b.putInt(k, n().toInt()); "long" -> b.putLong(k, n().toLong()); "short" -> b.putShort(k, n().toShort()); "byte" -> b.putByte(k, n().toByte())
            "float" -> b.putFloat(k, n().toFloat()); "double" -> b.putDouble(k, n().toDouble()); "char" -> b.putChar(k, v.toString().firstOrNull() ?: ' ')
            "string" -> b.putString(k, v?.toString()); "boolean" -> b.putBoolean(k, v == true || v.toString() == "true")
            "uri" -> b.putParcelable(k, uri(context, v.toString()))
            "bytes" -> b.putByteArray(k, bytes(v.toString()))
            "strings" -> b.putStringArray(k, (seq(v) ?: emptyList()).map { it?.toString() }.toTypedArray())
            "chars" -> b.putCharArray(k, v.toString().toCharArray())
            "ints" -> b.putIntArray(k, nums(v).map { it.toInt() }.toIntArray()); "longs" -> b.putLongArray(k, nums(v).map { it.toLong() }.toLongArray())
            "floats" -> b.putFloatArray(k, nums(v).map { it.toFloat() }.toFloatArray()); "doubles" -> b.putDoubleArray(k, nums(v).map { it.toDouble() }.toDoubleArray())
            "booleans" -> b.putBooleanArray(k, (seq(v) ?: emptyList()).map { it == true }.toBooleanArray())
            "stringList" -> b.putStringArrayList(k, ArrayList((seq(v) ?: emptyList()).map { it?.toString() }))
            "intList" -> b.putIntegerArrayList(k, ArrayList(nums(v).map { it.toInt() }))
            "bundle" -> b.putBundle(k, bundle(context, v as? Map<*, *> ?: emptyMap<Any, Any>()))
            "component" -> b.putParcelable(k, component(v.toString()))
            "intent" -> b.putParcelable(k, intent(context, v as? Map<*, *> ?: error("{intent = {...}} needs a table"), emptySet()))
        }
    }

    /** Anything Android hands back (extras, results, rows) as plain Lua values. */
    @Suppress("DEPRECATION")
    fun out(v: Any?, depth: Int = 0): Any? = if (depth > 8) v?.toString() else when (v) {
        null -> null
        is String, is Boolean, is Int, is Long, is Double -> v
        is Float -> v.toDouble(); is Short -> v.toInt(); is Byte -> v.toInt(); is Char -> v.toString()
        is CharSequence -> v.toString()
        is Bundle -> runCatching { v.keySet().associateWith { k -> runCatching { out(v.get(k), depth + 1) }.getOrElse { "(unreadable)" } } }.getOrElse { mapOf("error" to "This app's data can't be read here") }
        is Uri -> v.toString()
        is Intent -> describe(v, depth + 1)
        is ComponentName -> v.flattenToShortString()
        is ByteArray -> hex(v)
        is IntArray -> v.toList(); is LongArray -> v.toList(); is FloatArray -> v.map { it.toDouble() }; is DoubleArray -> v.toList()
        is BooleanArray -> v.toList(); is CharArray -> String(v); is ShortArray -> v.map { it.toInt() }
        is Array<*> -> v.map { out(it, depth + 1) }
        is Collection<*> -> v.map { out(it, depth + 1) }
        is Map<*, *> -> v.entries.associate { it.key.toString() to out(it.value, depth + 1) }
        is android.hardware.usb.UsbDevice -> UsbBridge.describe(v, null)
        is android.bluetooth.BluetoothDevice -> mapOf("address" to v.address, "name" to runCatching { @SuppressLint("MissingPermission") v.name }.getOrNull())
        is android.app.PendingIntent -> mapOf("pendingIntent" to v.creatorPackage)
        else -> v.toString()
    }

    fun describe(i: Intent, depth: Int = 0): Map<String, Any?> = mapOf("action" to i.action, "data" to i.dataString, "type" to i.type, "package" to i.`package`,
        "component" to i.component?.flattenToShortString(), "categories" to i.categories?.toList(), "flags" to i.flags, "extras" to out(i.extras, depth + 1))

    // ------------------------------------------------------------ Guards

    private val SENSITIVE = mapOf("com.android.contacts" to "contacts", "contacts" to "contacts", "icc" to "contacts", "com.android.calendar" to "calendar",
        "sms" to "messagesRead", "mms" to "messagesRead", "mms-sms" to "messagesRead", "call_log" to "phoneCalls", "settings" to "settings")
    private val SENSITIVE_ACTIONS = mapOf("android.intent.action.CALL" to "phoneCalls", "android.intent.action.CALL_PRIVILEGED" to "phoneCalls", "android.intent.action.CALL_EMERGENCY" to "phoneCalls")
    /** Broadcasts that carry what has its own access in Autom8. Listening to them needs that access too. */
    val SENSITIVE_BROADCASTS = mapOf("android.provider.Telephony.SMS_RECEIVED" to "messagesRead", "android.provider.Telephony.SMS_DELIVER" to "messagesRead",
        "android.provider.Telephony.WAP_PUSH_RECEIVED" to "messagesRead", "android.provider.Telephony.WAP_PUSH_DELIVER" to "messagesRead",
        "android.provider.Telephony.SMS_CB_RECEIVED" to "messagesRead", "android.intent.action.PHONE_STATE" to "phoneCalls", "android.intent.action.NEW_OUTGOING_CALL" to "phoneCalls")

    private fun ours(context: Context, pkg: String?) = pkg != null && (pkg == context.packageName || pkg.startsWith(context.packageName + "."))
    private fun need(grant: String, grants: Set<String>, what: String) = require(grant in grants) { "Permission required: $grant ($what). Open this automation's access settings." }

    fun uri(context: Context, s: String): Uri {
        val u = Uri.parse(s)
        require(!ours(context, u.authority) || u.scheme != "content") { "Autom8's own files and data are reached through its own functions" }
        return u
    }
    fun checkUri(context: Context, u: Uri, grants: Set<String>, write: Boolean) {
        require(u.scheme == "content" || u.scheme == "file" || u.scheme == "android.resource") { "Use a content:// address" }
        val auth = u.authority.orEmpty()
        require(!ours(context, auth)) { "Autom8's own data is reached through its own functions" }
        SENSITIVE[auth]?.let { need(it, grants, "that data has its own access") }
        require(!(auth == "settings" && write)) { "Change settings with system.set or shizuku.setSetting" }
    }
    fun checkBroadcast(action: String, grants: Set<String>) { SENSITIVE_BROADCASTS[action]?.let { need(it, grants, "that broadcast carries it") } }

    fun component(s: String): ComponentName = ComponentName.unflattenFromString(s.trim()) ?: error("A component is written \"package/class\", like \"com.app/.MainActivity\"")

    private val FLAGS = mapOf("new_task" to Intent.FLAG_ACTIVITY_NEW_TASK, "clear_top" to Intent.FLAG_ACTIVITY_CLEAR_TOP, "single_top" to Intent.FLAG_ACTIVITY_SINGLE_TOP,
        "clear_task" to Intent.FLAG_ACTIVITY_CLEAR_TASK, "no_history" to Intent.FLAG_ACTIVITY_NO_HISTORY, "exclude_from_recents" to Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
        "multiple_task" to Intent.FLAG_ACTIVITY_MULTIPLE_TASK, "no_animation" to Intent.FLAG_ACTIVITY_NO_ANIMATION, "reorder_to_front" to Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
        "new_document" to Intent.FLAG_ACTIVITY_NEW_DOCUMENT, "launch_adjacent" to Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT, "include_stopped_packages" to Intent.FLAG_INCLUDE_STOPPED_PACKAGES,
        "receiver_foreground" to Intent.FLAG_RECEIVER_FOREGROUND, "exclude_stopped_packages" to Intent.FLAG_EXCLUDE_STOPPED_PACKAGES)
    private const val GRANTS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

    /** {action, data, type, package, component, categories, extras, flags} to an Intent, with the guards above. */
    fun intent(context: Context, m: Map<*, *>, grants: Set<String>): Intent {
        val i = Intent()
        m["action"]?.toString()?.let { i.action = it }
        val data = (m["data"] ?: m["uri"])?.toString()?.let { uri(context, it) }
        val type = m["type"]?.toString()
        when { data != null && type != null -> i.setDataAndType(data, type); data != null -> i.data = data; type != null -> i.type = type }
        m["package"]?.toString()?.let { i.setPackage(it) }
        (m["component"] ?: m["class"])?.toString()?.let { c -> i.component = if ('/' in c) component(c) else ComponentName(m["package"]?.toString() ?: error("A class needs its package"), c) }
        (seq(m["categories"]) ?: listOfNotNull(m["category"])).forEach { i.addCategory(it.toString()) }
        (m["extras"] as? Map<*, *>)?.let { i.putExtras(bundle(context, it)) }
        var flags = 0
        when (val f = m["flags"]) { is Number -> flags = f.toInt(); null -> {}; else -> (seq(f) ?: listOf(f)).forEach { n ->
            flags = flags or (if (n is Number) n.toInt() else FLAGS[n.toString().lowercase().removePrefix("flag_activity_").removePrefix("flag_")] ?: error("Unknown flag \"$n\". Known: ${FLAGS.keys.joinToString()}")) } }
        i.flags = flags and GRANTS.inv()
        require(!ours(context, i.`package`) && !ours(context, i.component?.packageName)) { "Autom8's own parts are reached through its own functions" }
        require(i.action?.startsWith(context.packageName + ".") != true) { "Autom8's own actions are reached through its own functions" }
        i.action?.let { a -> SENSITIVE_ACTIONS[a]?.let { need(it, grants, "it places calls") } }
        return i
    }

    // ------------------------------------------------------------ Starting things

    /**
     * Where an activity intent lands. One that would come back into Autom8 itself (an autom8:// link, an add-on file) is
     * refused: inside Autom8 it would count as Autom8's own doing, which is more than the add-on was given.
     */
    private fun landing(context: Context, i: Intent): android.content.pm.ResolveInfo {
        require(i.data?.scheme?.lowercase() != "autom8") { "Autom8's own links are reached through its own functions" }
        val target = context.packageManager.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY) ?: error("No app on this phone opens that")
        require(!ours(context, target.activityInfo?.packageName)) { "That would open Autom8 itself; its own parts are reached through its own functions" }
        return target
    }

    fun open(context: Context, m: Map<*, *>, grants: Set<String>): Map<String, Any?> {
        val i = intent(context, m, grants).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val target = landing(context, i)
        context.startActivity(i)
        return mapOf("opened" to true, "package" to target.activityInfo?.packageName)
    }

    fun service(context: Context, m: Map<*, *>, grants: Set<String>): Map<String, Any?> {
        val i = intent(context, m, grants)
        require(i.`package` != null || i.component != null) { "Android only starts another app's service when you give its package or component" }
        val c = if (m["foreground"] == true && Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        return mapOf("started" to (c != null), "component" to c?.flattenToShortString())
    }

    /** Sends a broadcast. With ordered = true, waits for the receivers' answer: {code, data, extras}. */
    fun broadcast(context: Context, m: Map<*, *>, grants: Set<String>, cancelled: () -> Boolean): Map<String, Any?> {
        val i = intent(context, m, grants)
        val permission = m["permission"]?.toString()
        if (m["ordered"] != true) { context.sendBroadcast(i, permission); return mapOf("sent" to true) }
        val done = CountDownLatch(1); var answer: Map<String, Any?> = emptyMap()
        val thread = HandlerThread("broadcast-answer").apply { start() }
        try {
            context.sendOrderedBroadcast(i, permission, object : BroadcastReceiver() {
                override fun onReceive(c: Context, x: Intent) { answer = mapOf("code" to resultCode, "data" to resultData, "extras" to out(getResultExtras(false))); done.countDown() }
            }, Handler(thread.looper), (m["code"] as? Number)?.toInt() ?: 0, m["resultData"]?.toString(), null)
            val until = System.currentTimeMillis() + ((m["timeout"] as? Number)?.toLong() ?: 10_000L).coerceIn(500, 60_000)
            while (!done.await(100, TimeUnit.MILLISECONDS)) { check(!cancelled()) { "Execution cancelled" }; if (System.currentTimeMillis() > until) return mapOf("sent" to true, "answered" to false) }
            return answer + ("sent" to true) + ("answered" to true)
        } finally { thread.quitSafely() }
    }

    /** Opens an activity that gives an answer (pickers, scanners, other apps' "choose" screens): {code, ok, data}. */
    fun request(context: Context, m: Map<*, *>, grants: Set<String>, cancelled: () -> Boolean): Map<String, Any?> {
        val i = intent(context, m, grants)
        landing(context, i)
        val seconds = ((m["timeout"] as? Number)?.toLong() ?: 300L).coerceIn(5, 1800)
        return BridgeActivity.run(context, "result", i, seconds * 1000, cancelled)
    }

    /** Which apps would take an intent: {package, name, label}[]. kind: activity (default), service or receiver. */
    fun resolve(context: Context, m: Map<*, *>, grants: Set<String>): List<Map<String, Any?>> {
        val i = intent(context, m, grants); val pm = context.packageManager
        val list = when (m["kind"]?.toString() ?: "activity") {
            "service" -> pm.queryIntentServices(i, 0); "receiver" -> pm.queryBroadcastReceivers(i, 0)
            else -> pm.queryIntentActivities(i, PackageManager.MATCH_DEFAULT_ONLY)
        }
        return list.map { r -> val ci = r.activityInfo ?: r.serviceInfo
            mapOf("package" to ci?.packageName, "name" to ci?.name, "component" to ci?.let { "${it.packageName}/${it.name}" }, "label" to runCatching { r.loadLabel(pm).toString() }.getOrNull(), "exported" to ci?.exported) }
            .filter { !ours(context, it["package"] as? String) }
    }

    // ------------------------------------------------------------ Apps and permissions

    @Suppress("DEPRECATION")
    fun packages(context: Context, m: Map<*, *>): Any? {
        val pm = context.packageManager
        val one = m["package"]?.toString()
        if (one != null) {
            val p = runCatching { pm.getPackageInfo(one, PackageManager.GET_PERMISSIONS) }.getOrNull() ?: return null
            val a = p.applicationInfo
            return mapOf("package" to p.packageName, "label" to a?.loadLabel(pm)?.toString(), "version" to p.versionName, "versionCode" to if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong(),
                "installed" to p.firstInstallTime, "updated" to p.lastUpdateTime, "enabled" to a?.enabled, "system" to ((a?.flags ?: 0) and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0),
                "launchable" to (pm.getLaunchIntentForPackage(one) != null), "targetSdk" to a?.targetSdkVersion, "permissions" to p.requestedPermissions?.toList(),
                "installer" to runCatching { if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(one).installingPackageName else pm.getInstallerPackageName(one) }.getOrNull())
        }
        val all = m["all"] == true
        return pm.getInstalledApplications(0).filter { all || pm.getLaunchIntentForPackage(it.packageName) != null }
            .map { mapOf("package" to it.packageName, "label" to it.loadLabel(pm).toString(), "system" to (it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0), "enabled" to it.enabled) }
            .sortedBy { (it["label"] as String).lowercase() }
    }

    private fun full(p: String) = if ('.' in p) p else "android.permission.$p"
    @Suppress("DEPRECATION")
    private fun declared(context: Context): Set<String> = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions?.toSet().orEmpty()

    /** Ones Android doesn't ask about in a dialog: they're switched on in a settings page. */
    private fun special(context: Context, p: String): Pair<Boolean, Intent>? {
        val pkg = Uri.parse("package:" + context.packageName)
        return when (p) {
            "android.permission.SYSTEM_ALERT_WINDOW" -> Settings.canDrawOverlays(context) to Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg)
            "android.permission.WRITE_SETTINGS" -> Settings.System.canWrite(context) to Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkg)
            "android.permission.PACKAGE_USAGE_STATS" -> (context.getSystemService(android.app.AppOpsManager::class.java).unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName) == android.app.AppOpsManager.MODE_ALLOWED) to Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            "android.permission.ACCESS_NOTIFICATION_POLICY" -> context.getSystemService(android.app.NotificationManager::class.java).isNotificationPolicyAccessGranted to Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            "android.permission.REQUEST_INSTALL_PACKAGES" -> context.packageManager.canRequestPackageInstalls() to Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkg)
            "android.permission.SCHEDULE_EXACT_ALARM" -> if (Build.VERSION.SDK_INT >= 31) context.getSystemService(android.app.AlarmManager::class.java).canScheduleExactAlarms() to Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg) else null
            "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" -> context.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) to Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            else -> null
        }
    }
    private fun granted(context: Context, p: String) = special(context, p)?.first ?: (context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED)

    /** {name = granted} for the given permissions, or for every one Autom8 can hold. */
    fun permissions(context: Context, m: Map<*, *>): Map<String, Boolean> {
        val names = (seq(m["names"]) ?: listOfNotNull(m["name"])).map { full(it.toString()) }.ifEmpty { declared(context).toList() }
        return names.associateWith { granted(context, it) }
    }

    /** Asks for permissions Autom8 declares (a dialog, or the settings page for the special ones). Returns {name = granted}. */
    fun requestPermissions(context: Context, m: Map<*, *>, cancelled: () -> Boolean): Map<String, Boolean> {
        val names = (seq(m["names"]) ?: listOfNotNull(m["name"])).map { full(it.toString()) }
        require(names.isNotEmpty()) { "Give the permissions to ask for, like {names = {\"CAMERA\"}}" }
        val known = declared(context)
        names.forEach { require(it in known) { "Autom8 can't hold $it, so it can't be asked for" } }
        val missing = names.filter { !granted(context, it) }
        if (missing.isEmpty()) return names.associateWith { true }
        missing.mapNotNull { special(context, it) }.firstOrNull()?.let { (_, page) -> context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        val asks = missing.filter { special(context, it) == null }
        if (asks.isNotEmpty()) BridgeActivity.run(context, "permissions", Intent().putExtra("names", asks.toTypedArray()), 120_000, cancelled)
        return names.associateWith { granted(context, it) }
    }

    // ------------------------------------------------------------ Shared data (content providers) and settings

    private fun values(m: Map<*, *>): ContentValues = ContentValues().also { cv ->
        m.forEach { (k, v) -> val key = k.toString()
            when (v) { null -> cv.putNull(key); is String -> cv.put(key, v); is Boolean -> cv.put(key, v); is Long -> cv.put(key, v); is Int -> cv.put(key, v)
                is Number -> v.toDouble().let { d -> if (d == Math.floor(d)) cv.put(key, d.toLong()) else cv.put(key, d) }
                is Map<*, *> -> (v["bytes"] ?: error("Only {bytes = \"hex\"} tables can be stored")).let { cv.put(key, bytes(it.toString())) }
                else -> cv.put(key, v.toString()) } }
    }
    private fun args(m: Map<*, *>) = (seq(m["args"]) ?: emptyList()).map { it?.toString() }.toTypedArray().takeIf { it.isNotEmpty() }

    fun query(context: Context, m: Map<*, *>, grants: Set<String>): List<Map<String, Any?>> {
        val u = Uri.parse(m["uri"]?.toString() ?: error("Give the uri to read, like content://media/external/images/media")); checkUri(context, u, grants, false)
        val columns = (seq(m["columns"]) ?: emptyList()).map { it.toString() }.toTypedArray().takeIf { it.isNotEmpty() }
        val limit = ((m["limit"] as? Number)?.toInt() ?: 500).coerceIn(1, 5000)
        val rows = ArrayList<Map<String, Any?>>()
        context.contentResolver.query(u, columns, m["where"]?.toString(), args(m), m["order"]?.toString())?.use { c ->
            while (rows.size < limit && c.moveToNext()) rows += (0 until c.columnCount).associate { k ->
                c.getColumnName(k) to when (c.getType(k)) {
                    android.database.Cursor.FIELD_TYPE_NULL -> null; android.database.Cursor.FIELD_TYPE_INTEGER -> c.getLong(k); android.database.Cursor.FIELD_TYPE_FLOAT -> c.getDouble(k)
                    android.database.Cursor.FIELD_TYPE_BLOB -> c.getBlob(k)?.let { if (it.size > 65536) "(${it.size} bytes)" else hex(it) }
                    else -> c.getString(k)
                }
            }
        } ?: error("Nothing answers at $u")
        return rows
    }
    fun insert(context: Context, m: Map<*, *>, grants: Set<String>): String? {
        val u = Uri.parse(m["uri"].toString()); checkUri(context, u, grants, true)
        return context.contentResolver.insert(u, values(m["values"] as? Map<*, *> ?: error("Give values = {column = value}")))?.toString()
    }
    fun update(context: Context, m: Map<*, *>, grants: Set<String>): Int {
        val u = Uri.parse(m["uri"].toString()); checkUri(context, u, grants, true)
        return context.contentResolver.update(u, values(m["values"] as? Map<*, *> ?: error("Give values = {column = value}")), m["where"]?.toString(), args(m))
    }
    fun delete(context: Context, m: Map<*, *>, grants: Set<String>): Int {
        val u = Uri.parse(m["uri"].toString()); checkUri(context, u, grants, true)
        return context.contentResolver.delete(u, m["where"]?.toString(), args(m))
    }
    fun call(context: Context, m: Map<*, *>, grants: Set<String>): Any? {
        val u = Uri.parse(m["uri"].toString()); checkUri(context, u, grants, true)
        return out(context.contentResolver.call(u, m["method"]?.toString() ?: error("Give the method"), m["arg"]?.toString(), (m["extras"] as? Map<*, *>)?.let { bundle(context, it) }))
    }
    /** A file another app shares (content://…), as text, hex or base64. At most 4 MB. */
    fun read(context: Context, m: Map<*, *>, grants: Set<String>): Map<String, Any?> {
        val u = Uri.parse(m["uri"].toString()); checkUri(context, u, grants, false)
        val max = ((m["max"] as? Number)?.toInt() ?: 1_048_576).coerceIn(1, 4_194_304)
        val data = context.contentResolver.openInputStream(u)?.use { s -> val buf = java.io.ByteArrayOutputStream(); val b = ByteArray(8192)
            while (buf.size() < max) { val n = s.read(b, 0, minOf(b.size, max - buf.size())); if (n < 0) break; buf.write(b, 0, n) }; buf.toByteArray() } ?: error("Couldn't open $u")
        val type = context.contentResolver.getType(u)
        return mapOf("type" to type, "size" to data.size, "text" to (if (m["as"] == "hex" || m["as"] == "base64") null else String(data, Charsets.UTF_8)),
            "hex" to (if (m["as"] == "hex") hex(data) else null), "base64" to (if (m["as"] == "base64") android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP) else null))
    }

    fun tableOf(t: String?) = when (t?.lowercase()) { "secure" -> "secure"; "global" -> "global"; else -> "system" }
    fun setting(context: Context, table: String?, name: String): String? = when (tableOf(table)) {
        "secure" -> Settings.Secure.getString(context.contentResolver, name); "global" -> Settings.Global.getString(context.contentResolver, name)
        else -> Settings.System.getString(context.contentResolver, name)
    }
    fun settingUri(table: String?, name: String): Uri = when (tableOf(table)) {
        "secure" -> Settings.Secure.getUriFor(name); "global" -> Settings.Global.getUriFor(name); else -> Settings.System.getUriFor(name)
    }
}
