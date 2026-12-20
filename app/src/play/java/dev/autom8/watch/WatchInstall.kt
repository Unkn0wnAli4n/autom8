package dev.autom8.watch

import android.content.Context
import java.io.Closeable
import java.io.File

/** The Play build has no phone-side watch installer: the watch app comes from Play on the watch. Same shape as the GitHub one. */
object WatchInstall {
    const val PACKAGE = "dev.autom8"
    class Found(val host: String, val port: Int, val name: String) { override fun toString() = "$host:$port" }
    fun parse(text: String): Found? = null
    class Finder(@Suppress("UNUSED_PARAMETER") context: Context) : Closeable {
        @Volatile var problem: String? = null
        fun pairing(): List<Found> = emptyList()
        fun connect(): List<Found> = emptyList()
        override fun close() {}
    }
    fun pairedBefore(context: Context) = false
    fun run(context: Context, code: String, pairAt: Found?, connectAt: Found?, finder: Finder?, file: File? = null, step: (String, Float) -> Unit): String =
        error(dev.autom8.Edition.MISSING)
}
