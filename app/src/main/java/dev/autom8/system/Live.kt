package dev.autom8.system

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Live channels: a way to stream data into what an add-on draws without a script running for each update. Whatever is
 * published on a channel reaches the overlay with that id (overlay.show) and every page view (a page's html element)
 * listening on that channel. Used by sound.listen's feed, and by live.send from scripts.
 */
object Live {
    private val views = ConcurrentHashMap<String, CopyOnWriteArraySet<(Any?) -> Unit>>()

    fun publish(channel: String, data: Any?) {
        if (channel in Overlay.ids()) runCatching { Overlay.send(channel, data) }
        views[channel]?.forEach { runCatching { it(data) } }
    }

    /** A page view listening on [channel]; close the result when it goes away. */
    fun subscribe(channel: String, deliver: (Any?) -> Unit): AutoCloseable {
        views.getOrPut(channel) { CopyOnWriteArraySet() }.add(deliver)
        return AutoCloseable { views[channel]?.remove(deliver) }
    }
}
