package dev.autom8.ai

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Gemini Nano (AICore) only answers apps that are on screen. When something in the
 * background needs it, [whileForeground] shows an invisible, untouchable activity for the moment it takes, so Android
 * treats Autom8 as in use; touches and the app underneath carry on as normal.
 */
object NanoBridge {
    @Volatile internal var current: Activity? = null
    @Volatile private var ready = CountDownLatch(1)
    @Volatile var visible = 0

    fun <T> whileForeground(context: Context, block: () -> T): T {
        if (visible > 0) return block()
        ready = CountDownLatch(1)
        runCatching { context.startActivity(Intent(context, NanoBridgeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)) }
        ready.await(1500, TimeUnit.MILLISECONDS)
        try { return block() } finally { current?.let { a -> a.runOnUiThread { a.finish(); a.overridePendingTransition(0, 0) } }; current = null }
    }
    internal fun resumed(a: Activity) { current = a; ready.countDown() }
}

class NanoBridgeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        window.setLayout(1, 1)
    }
    override fun onResume() { super.onResume(); NanoBridge.resumed(this) }
}
