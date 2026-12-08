package dev.autom8.system

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.ContactsContract
import java.util.TimeZone

/** Calendar events and contacts through Android's providers (needs the Calendar / Contacts permissions). */
object CalendarAccess {
    private fun need(context: Context, permission: String, what: String) =
        require(context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) { "Allow Autom8 $what access in Settings → Permissions" }

    /** Event instances overlapping [from]..[to] (epoch ms), optionally whose title contains [match]. */
    fun events(context: Context, from: Long, to: Long, match: String? = null, limit: Int = 100): List<Map<String, Any?>> {
        need(context, Manifest.permission.READ_CALENDAR, "Calendar")
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also { android.content.ContentUris.appendId(it, from); android.content.ContentUris.appendId(it, to) }.build()
        val cols = arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
            CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.DESCRIPTION, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.CALENDAR_DISPLAY_NAME)
        return context.contentResolver.query(uri, cols, null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
            buildList {
                while (c.moveToNext() && size < limit) {
                    val title = c.getString(1).orEmpty()
                    if (match != null && !title.contains(match, true)) continue
                    add(mapOf("id" to c.getLong(0), "title" to title, "start" to c.getLong(2), "end" to c.getLong(3), "location" to c.getString(4), "description" to c.getString(5)?.take(2000),
                        "allDay" to (c.getInt(6) == 1), "calendar" to c.getString(7)))
                }
            }
        }.orEmpty()
    }

    fun calendars(context: Context): List<Map<String, Any?>> {
        need(context, Manifest.permission.READ_CALENDAR, "Calendar")
        return context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CalendarContract.Calendars.ACCOUNT_NAME, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL), null, null, null)?.use { c ->
            buildList { while (c.moveToNext()) add(mapOf("id" to c.getLong(0), "name" to c.getString(1), "account" to c.getString(2), "writable" to (c.getInt(3) >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR))) }
        }.orEmpty()
    }

    /** Adds an event; [calendar] is a calendar name or id (default: the first writable one). Returns its id. */
    fun add(context: Context, title: String, start: Long, end: Long, location: String?, description: String?, calendar: Any?, allDay: Boolean): Long {
        need(context, Manifest.permission.WRITE_CALENDAR, "Calendar")
        val cals = calendars(context).filter { it["writable"] == true }
        val cal = when (calendar) {
            is Number -> cals.firstOrNull { it["id"] == calendar.toLong() }
            is String -> cals.firstOrNull { it["name"].toString().equals(calendar, true) || it["account"].toString().equals(calendar, true) }
            else -> cals.firstOrNull { it["account"].toString().contains("@") } ?: cals.firstOrNull()
        } ?: error("No writable calendar${calendar?.let { " called “$it”" } ?: ""} found")
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, cal["id"] as Long); put(CalendarContract.Events.TITLE, title.take(500))
            put(CalendarContract.Events.DTSTART, start); put(CalendarContract.Events.DTEND, end); put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
            put(CalendarContract.Events.EVENT_TIMEZONE, if (allDay) "UTC" else TimeZone.getDefault().id)
            location?.let { put(CalendarContract.Events.EVENT_LOCATION, it.take(500)) }; description?.let { put(CalendarContract.Events.DESCRIPTION, it.take(5000)) }
        }
        val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) ?: error("The calendar refused the event")
        return uri.lastPathSegment!!.toLong()
    }

    fun delete(context: Context, id: Long): Boolean {
        need(context, Manifest.permission.WRITE_CALENDAR, "Calendar")
        return context.contentResolver.delete(android.content.ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), null, null) > 0
    }

    /** Contacts whose name contains [name]: name, phones, emails. */
    fun contacts(context: Context, name: String, limit: Int = 20): List<Map<String, Any?>> {
        need(context, Manifest.permission.READ_CONTACTS, "Contacts")
        val r = context.contentResolver
        val people = r.query(ContactsContract.Contacts.CONTENT_URI, arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
            "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} LIKE ?", arrayOf("%$name%"), "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} ASC")?.use { c ->
            buildList { while (c.moveToNext() && size < limit) add(c.getLong(0) to c.getString(1).orEmpty()) }
        }.orEmpty()
        return people.map { (id, display) ->
            val phones = r.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER), "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID}=?", arrayOf(id.toString()), null)?.use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }.orEmpty().distinct()
            val emails = r.query(ContactsContract.CommonDataKinds.Email.CONTENT_URI, arrayOf(ContactsContract.CommonDataKinds.Email.ADDRESS), "${ContactsContract.CommonDataKinds.Email.CONTACT_ID}=?", arrayOf(id.toString()), null)?.use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }.orEmpty().distinct()
            mapOf("name" to display, "phones" to phones, "emails" to emails)
        }
    }
}
