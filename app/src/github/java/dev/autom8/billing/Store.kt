package dev.autom8.billing

import android.app.Activity
import android.content.Context

/** The GitHub build sells nothing: everything is unlocked. */
object Store {
    const val reached = true
    fun owned(c: Context) = true
    fun price(c: Context): String? = null
    fun refresh(c: Context, done: (Boolean) -> Unit = {}) = done(true)
    fun buy(activity: Activity, done: (String?) -> Unit) = done(null)
}
