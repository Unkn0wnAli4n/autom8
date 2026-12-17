package dev.autom8.core

import dev.autom8.data.AddonCategories
import org.junit.Assert.assertEquals
import org.junit.Test

class AddonCategoriesTest {
    @Test fun ownCategoriesComeFirst() =
        assertEquals(listOf("tools", "screen"), AddonCategories.of(listOf("Tools", "nonsense"), emptyList(), listOf("overlay"), emptyList()))

    @Test fun declaredDevicesWinOverAStrayWatchCall() {
        assertEquals(emptyList<String>(), AddonCategories.of(emptyList(), listOf("phone"), listOf("watch", "notifications"), emptyList()))
        assertEquals(listOf("watch"), AddonCategories.of(emptyList(), emptyList(), listOf("watch"), emptyList()))
        assertEquals(emptyList<String>(), AddonCategories.of(emptyList(), emptyList(), listOf("watch"), listOf("notification.received")))
        assertEquals(listOf("watch", "health"), AddonCategories.of(emptyList(), listOf("phone", "watch"), listOf("health.steps"), emptyList()))
    }

    @Test fun workedOutFromCallsAndTriggers() {
        assertEquals(listOf("screen", "earbuds"), AddonCategories.of(emptyList(), emptyList(), listOf("overlay", "buds", "media"), emptyList()))
        assertEquals(listOf("earbuds"), AddonCategories.of(emptyList(), emptyList(), listOf("notifications"), listOf("bluetooth.battery")))
        assertEquals(listOf("assistant", "messages", "media"), AddonCategories.of(emptyList(), emptyList(), listOf("ai", "sms", "tts"), emptyList(), max = 3))
    }

    @Test fun callsAreFound() = assertEquals(setOf("watch", "data"), AddonCategories.calls("local x = watch.vibrate(1)\ndata.set('a', 1) -- not.this"))
}
