package dev.autom8.system

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.webkit.JavascriptInterface
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.autom8.autom8
import dev.autom8.data.Json
import dev.autom8.ui.Autom8Theme
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** render.show: an image, a live 3D scene, HTML or Markdown, full screen over whatever is open. */
class RenderActivity : ComponentActivity() {
    data class Content(val title: String?, val imagePng: ByteArray? = null, val scene: Map<*, *>? = null, val html: String? = null, val markdown: String? = null) {
        val closed = CountDownLatch(1)
    }
    companion object {
        private val pending = ConcurrentHashMap<String, Content>()
        /** Shows [c]; with [waitSeconds] > 0, blocks until it's closed (or the time passes). */
        fun show(context: Context, c: Content, waitSeconds: Int, check: () -> Unit) {
            val id = UUID.randomUUID().toString(); pending[id] = c
            context.startActivity(Intent(context, RenderActivity::class.java).putExtra("id", id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
            if (waitSeconds > 0) {
                val end = System.currentTimeMillis() + waitSeconds * 1000L
                while (!c.closed.await(150, TimeUnit.MILLISECONDS)) { check(); if (System.currentTimeMillis() > end) break }
            }
        }
    }
    private var content: Content? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        content = pending.remove(intent.getStringExtra("id").orEmpty())
        val c = content ?: run { finish(); return }
        val theme = autom8.db.get("settings", "theme") as? String ?: "system"
        setContent {
            Autom8Theme(theme, autom8.db.get("settings", "dynamicColor") as? Boolean ?: false) {
                val dark = MaterialTheme.colorScheme.background.let { (it.red + it.green + it.blue) / 3 < 0.5f }
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize()) {
                        when {
                            c.imagePng != null -> ZoomableImage(c.imagePng)
                            c.scene != null -> Web(dark, page = null, scene = c.scene)
                            else -> Web(dark, page = c.html ?: Renderer.page(Renderer.markdown(c.markdown.orEmpty()), dark), scene = null)
                        }
                        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(c.title.orEmpty(), Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            FilledTonalIconButton(onClick = { finish() }) { Icon(Icons.Outlined.Close, "Close") }
                        }
                    }
                }
            }
        }
    }

    @Composable private fun ZoomableImage(png: ByteArray) {
        val bmp = remember { BitmapFactory.decodeByteArray(png, 0, png.size).asImageBitmap() }
        var scale by remember { mutableFloatStateOf(1f) }; var dx by remember { mutableFloatStateOf(0f) }; var dy by remember { mutableFloatStateOf(0f) }
        Image(bmp, null, Modifier.fillMaxSize().systemBarsPadding().padding(top = 56.dp).pointerInput(Unit) {
            detectTransformGestures { _, pan, zoom, _ -> scale = (scale * zoom).coerceIn(1f, 8f); dx += pan.x; dy += pan.y }
        }.graphicsLayer(scaleX = scale, scaleY = scale, translationX = dx, translationY = dy))
    }

    @Composable private fun Web(dark: Boolean, page: String?, scene: Map<*, *>?) {
        val json = remember { scene?.let { Json.encode(it + mapOf("background" to (it["background"] ?: if (dark) "#121418" else "#f3f4f7"))) } }
        AndroidView({ ctx ->
            Renderer.webView(ctx, page, object {
                @JavascriptInterface fun scene() = json ?: "{}"
                @JavascriptInterface fun done(dataUrl: String) {}
                @JavascriptInterface fun fail(message: String) { android.util.Log.w("Autom8Render", message) }
                @JavascriptInterface fun ready() {}
            }).apply { loadUrl(if (scene != null) "${Renderer.ORIGIN}/render/scene.html?mode=live" else "${Renderer.ORIGIN}/page.html") }
        }, Modifier.fillMaxSize().systemBarsPadding().padding(top = 56.dp), onRelease = { it.destroy() })
    }

    override fun onDestroy() { if (isFinishing) content?.closed?.countDown(); super.onDestroy() }
}
