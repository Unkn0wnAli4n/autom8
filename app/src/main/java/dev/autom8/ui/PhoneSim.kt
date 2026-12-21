package dev.autom8.ui

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.autom8.data.Json
import dev.autom8.runtime.TryMode

/** The tries as the website's previews describe runs, for the simulated phone: one scene per try, frames numbered across all. */
internal fun simPreview(outcomes: List<TryMode.Outcome>): Map<String, Any?> {
    val frames = ArrayList<Map<String, Any?>>()
    val scenes = outcomes.mapNotNull { o ->
        val sc = o.scene ?: return@mapNotNull null
        val base = frames.size
        frames += sc.frames
        val label = if (o.trigger == "manual" && o.name.endsWith("· start")) "When it is switched on" else "As if " + RunStory.because(o.trigger, o.event)
        val json = sc.json(label)
        @Suppress("UNCHECKED_CAST")
        json + ("screen" to (json["screen"] as List<Map<String, Any?>>).map { it + ("frame" to ((it["frame"] as Int) + base)) })
    }
    val watch = outcomes.any { o -> o.scene?.steps?.any { it["device"] != null } == true }
    return mapOf("scenes" to scenes, "frames" to frames, "watch" to watch)
}

/** Whether a try shows anything on a screen, so the simulated phone has something to play. */
internal fun simShows(outcomes: List<TryMode.Outcome>) = outcomes.any { o -> o.scene?.steps?.any { it["kind"] != "do" && it["kind"] != "redraw" && it["kind"] != "undraw" } == true || o.scene?.frames?.isNotEmpty() == true }

private const val SIM_HOST = "https://sim.autom8.invalid"
private val SIM_FILES = setOf("sim.js", "sim.css", "sim-frame.js")

private fun css(c: Color) = "#%06x".format(c.toArgb() and 0xFFFFFF)

/**
 * The simulated phone (and watch) from assets/sim, the same one the website shows: what a try would put on the screen,
 * played step by step. Pages an item draws run shut in their own frames, with no network and nothing of the app.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable internal fun PhoneSim(preview: Map<String, Any?>, name: String, modifier: Modifier = Modifier, beside: Boolean = false) {
    val context = LocalContext.current
    var height by remember { mutableIntStateOf(640) }
    val scheme = MaterialTheme.colorScheme
    // beside: the phone sits small on the left with the step and controls next to it, so both fit a short (sideways) screen.
    val layout = if (beside) ".sim-row{flex-wrap:nowrap;align-items:center}.sim-devices{zoom:.36}.sim-side{min-width:0;flex:1}.sim-ctl{flex-wrap:wrap}"
        else ".sim-side{order:-1;min-width:100%}"
    val page = remember(preview, name, beside) {
        val data = Json.encode(preview).replace("<", "\\u003c")
        val opts = Json.encode(mapOf("name" to name, "compact" to true, "speed" to 1.4)).replace("<", "\\u003c")
        """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src $SIM_HOST 'unsafe-inline'; style-src $SIM_HOST 'unsafe-inline'; img-src $SIM_HOST data: blob:; font-src data:; frame-src about: blob: data:">
        <link rel="stylesheet" href="$SIM_HOST/sim.css"><style>
        :root{--ink:${css(scheme.onSurface)};--dim:${css(scheme.onSurfaceVariant)};--line:${css(scheme.outlineVariant)};--bg:${css(scheme.surfaceContainerLow)};--mono:ui-monospace,monospace}
        html,body{margin:0;background:transparent;color:var(--ink);font:14px/1.4 system-ui,sans-serif}
        .sim-row{justify-content:center;gap:10px 16px}.sim-devices{zoom:.8}.sim-devices{justify-content:center}.sim-side{max-width:none}$layout.sim-chips{justify-content:center}.sim-ctl{justify-content:center}.sim-when{text-align:center}
        </style></head><body><div id="sim"></div>
        <script src="$SIM_HOST/sim.js"></script>
        <script>Autom8Sim.mount(document.getElementById('sim'), $data, $opts);
        new ResizeObserver(function(){ SimHost.height(document.body.scrollHeight) }).observe(document.body);</script></body></html>"""
    }
    AndroidView(factory = { c ->
        WebView(c).apply {
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false; settings.allowContentAccess = false
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest) = true
                // Only the simulator's own files load; every other request gets nothing.
                override fun shouldInterceptRequest(view: WebView, request: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse {
                    val url = request.url
                    val file = url.lastPathSegment
                    if ("https://" + url.host == SIM_HOST && file == "index.html") return android.webkit.WebResourceResponse("text/html", "utf-8", page.byteInputStream())
                    if ("https://" + url.host == SIM_HOST && file in SIM_FILES) return android.webkit.WebResourceResponse(if (file!!.endsWith(".css")) "text/css" else "text/javascript", "utf-8", c.assets.open("sim/$file"))
                    return android.webkit.WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
                }
            }
            addJavascriptInterface(object { @JavascriptInterface fun height(px: Int) { post { height = px.coerceIn(200, 2000) } } }, "SimHost")
            loadUrl("$SIM_HOST/index.html")
        }
    }, update = { }, modifier = modifier.fillMaxWidth().height(height.dp))
}
