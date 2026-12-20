package dev.autom8.system

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.*
import dev.autom8.autom8
import dev.autom8.data.Json
import dev.autom8.data.resolve
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * render.*: 2D drawing (Android Canvas), 3D scenes (three.js/WebGL in a WebView) and HTML, as images or shown live.
 * Pages are served from https://autom8.local/ so module scripts and assets load like a normal site:
 *   /render/…  → app assets/render (three.js, scene.html)   /asset/<name or id> → the person's imported assets
 *   /page.html → caller-supplied HTML
 */
object Renderer {
    const val ORIGIN = "https://autom8.local"
    private val main = Handler(Looper.getMainLooper())

    // ------------------------------------------------------------ 2D

    fun color(v: Any?, fallback: Int = Color.WHITE): Int {
        val s = v?.toString()?.trim() ?: return fallback
        if (s.isEmpty()) return fallback
        if (s.startsWith("#") && s.length == 9) { // #RRGGBBAA → ARGB
            val rgb = s.substring(1, 7); val a = s.substring(7, 9)
            return Color.parseColor("#$a$rgb")
        }
        if (s.startsWith("#") && s.length == 4) return Color.parseColor("#" + s.drop(1).map { "$it$it" }.joinToString(""))
        return runCatching { Color.parseColor(s) }.getOrElse { error("Unknown colour “$s”: use names like \"red\" or hex like \"#ff8800\"") }
    }

    private fun num(m: Map<*, *>, k: String, d: Double = 0.0) = (m[k] as? Number)?.toDouble() ?: d
    private fun list(v: Any?): List<Any?> = (v as? Map<*, *>)?.entries?.sortedBy { (it.key as? Number)?.toInt() ?: 0 }?.map { it.value } ?: (v as? List<*>) ?: emptyList()

    /** A fill: a colour, or {from, to, angle} / {colors = {...}, angle} for a linear gradient across [bounds]. */
    private fun paintFor(v: Any?, bounds: RectF, alpha: Double): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        val m = v as? Map<*, *>
        if (m != null && (m["from"] != null || m["colors"] != null)) {
            val colors = (if (m["colors"] != null) list(m["colors"]) else listOf(m["from"], m["to"])).map { color(it) }.toIntArray()
            val a = Math.toRadians(num(m, "angle", 90.0)); val cx = bounds.centerX(); val cy = bounds.centerY()
            val r = maxOf(bounds.width(), bounds.height()) / 2f
            shader = LinearGradient(cx - (Math.cos(a) * r).toFloat(), cy - (Math.sin(a) * r).toFloat(), cx + (Math.cos(a) * r).toFloat(), cy + (Math.sin(a) * r).toFloat(), colors, null, Shader.TileMode.CLAMP)
        } else color = color(v)
        this.alpha = (alpha * 255).toInt().coerceIn(0, 255)
    }

    /** Draws a list of shapes onto a [width]x[height] canvas and returns a PNG. */
    fun draw(context: Context, spec: Map<*, *>): ByteArray {
        val w = num(spec, "width", 1080.0).toInt().coerceIn(1, 4096); val h = num(spec, "height", 1080.0).toInt().coerceIn(1, 4096)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        spec["background"]?.let { bg -> c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paintFor(bg, RectF(0f, 0f, w.toFloat(), h.toFloat()), 1.0)) }
        list(spec["shapes"]).forEach { raw -> drawShape(context, c, raw as? Map<*, *> ?: return@forEach) }
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun drawShape(context: Context, c: Canvas, s: Map<*, *>) {
        val type = s["type"]?.toString() ?: error("Each shape needs a type (rect, circle, ellipse, line, path, arc, text, image)")
        val opacity = num(s, "opacity", 1.0)
        val strokeW = num(s, "width", 4.0).toFloat()
        fun stroke(b: RectF) = s["stroke"]?.let { paintFor(it, b, opacity).apply { style = Paint.Style.STROKE; strokeWidth = strokeW; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND } }
        fun fill(b: RectF) = s["fill"]?.let { paintFor(it, b, opacity) }
        c.save()
        val rot = num(s, "rotate").toFloat()
        if (rot != 0f) c.rotate(rot, num(s, "x").toFloat(), num(s, "y").toFloat())
        when (type) {
            "rect" -> {
                val b = RectF(num(s, "x").toFloat(), num(s, "y").toFloat(), (num(s, "x") + num(s, "w", 100.0)).toFloat(), (num(s, "y") + num(s, "h", 100.0)).toFloat())
                val r = num(s, "radius").toFloat()
                fill(b)?.let { c.drawRoundRect(b, r, r, it) }; stroke(b)?.let { c.drawRoundRect(b, r, r, it) }
                if (s["fill"] == null && s["stroke"] == null) c.drawRoundRect(b, r, r, paintFor("#ffffff", b, opacity))
            }
            "circle", "ellipse" -> {
                val rx = num(s, if (type == "circle") "r" else "rx", 50.0).toFloat(); val ry = if (type == "circle") rx else num(s, "ry", 30.0).toFloat()
                val b = RectF(num(s, "x").toFloat() - rx, num(s, "y").toFloat() - ry, num(s, "x").toFloat() + rx, num(s, "y").toFloat() + ry)
                fill(b)?.let { c.drawOval(b, it) }; stroke(b)?.let { c.drawOval(b, it) }
                if (s["fill"] == null && s["stroke"] == null) c.drawOval(b, paintFor("#ffffff", b, opacity))
            }
            "arc" -> {
                val r = num(s, "r", 50.0).toFloat(); val b = RectF(num(s, "x").toFloat() - r, num(s, "y").toFloat() - r, num(s, "x").toFloat() + r, num(s, "y").toFloat() + r)
                val start = num(s, "start", -90.0).toFloat(); val sweep = num(s, "sweep", 90.0).toFloat()
                fill(b)?.let { c.drawArc(b, start, sweep, true, it) }
                (stroke(b) ?: if (s["fill"] == null) paintFor("#ffffff", b, opacity).apply { style = Paint.Style.STROKE; strokeWidth = strokeW; strokeCap = Paint.Cap.ROUND } else null)?.let { c.drawArc(b, start, sweep, false, it) }
            }
            "line" -> {
                val b = RectF(minOf(num(s, "x1"), num(s, "x2")).toFloat(), minOf(num(s, "y1"), num(s, "y2")).toFloat(), maxOf(num(s, "x1"), num(s, "x2")).toFloat() + 1, maxOf(num(s, "y1"), num(s, "y2")).toFloat() + 1)
                val p = stroke(b) ?: paintFor(s["color"] ?: "#ffffff", b, opacity).apply { style = Paint.Style.STROKE; strokeWidth = strokeW; strokeCap = Paint.Cap.ROUND }
                c.drawLine(num(s, "x1").toFloat(), num(s, "y1").toFloat(), num(s, "x2").toFloat(), num(s, "y2").toFloat(), p)
            }
            "path", "polygon" -> {
                val pts = list(s["points"]).map { pt -> val m = pt as? Map<*, *>; val l = list(pt); ((m?.get("x") ?: l.getOrNull(0)) as Number).toFloat() to ((m?.get("y") ?: l.getOrNull(1)) as Number).toFloat() }
                if (pts.size >= 2) {
                    val path = Path(); path.moveTo(pts[0].first, pts[0].second)
                    if (s["smooth"] == true && pts.size > 2) { for (i in 1 until pts.size) { val (px, py) = pts[i - 1]; val (x, y) = pts[i]; path.quadTo(px, py, (px + x) / 2, (py + y) / 2) }; path.lineTo(pts.last().first, pts.last().second) }
                    else pts.drop(1).forEach { path.lineTo(it.first, it.second) }
                    if (type == "polygon" || s["closed"] == true) path.close()
                    val b = RectF().also { path.computeBounds(it, true) }
                    fill(b)?.let { c.drawPath(path, it) }
                    (stroke(b) ?: if (s["fill"] == null) paintFor(s["color"] ?: "#ffffff", b, opacity).apply { style = Paint.Style.STROKE; strokeWidth = strokeW; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND } else null)?.let { c.drawPath(path, it) }
                }
            }
            "text" -> {
                val size = num(s, "size", 48.0).toFloat()
                val tp = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = size; color = color(s["color"] ?: s["fill"], Color.WHITE); alpha = (opacity * 255).toInt()
                    typeface = Typeface.create(when (s["font"]) { "serif" -> Typeface.SERIF; "mono", "monospace" -> Typeface.MONOSPACE; else -> Typeface.SANS_SERIF }, if (s["bold"] == true) Typeface.BOLD else Typeface.NORMAL)
                }
                val text = s["text"]?.toString().orEmpty()
                val maxW = (s["maxWidth"] as? Number)?.toInt() ?: (c.width - num(s, "x").toInt()).coerceAtLeast(10)
                val align = when (s["align"]) { "center" -> android.text.Layout.Alignment.ALIGN_CENTER; "right" -> android.text.Layout.Alignment.ALIGN_OPPOSITE; else -> android.text.Layout.Alignment.ALIGN_NORMAL }
                val layout = android.text.StaticLayout.Builder.obtain(text, 0, text.length, tp, maxW).setAlignment(align).build()
                val x = num(s, "x").toFloat() - when (s["align"]) { "center" -> maxW / 2f; "right" -> maxW.toFloat(); else -> 0f }
                c.translate(x, num(s, "y").toFloat()); layout.draw(c)
            }
            "image" -> {
                val a = context.autom8.assets.resolve(context.autom8.registry, s["asset"])
                require(a.kind == "image") { "${a.name} is not an image" }
                val bmp = context.autom8.assets.bitmap(a) ?: error("Can't read ${a.name}")
                val x = num(s, "x").toFloat(); val y = num(s, "y").toFloat()
                val w = num(s, "w", bmp.width.toDouble()).toFloat(); val h = num(s, "h", bmp.height * (w / bmp.width).toDouble()).toFloat()
                c.drawBitmap(bmp, null, RectF(x, y, x + w, y + h), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = (opacity * 255).toInt() })
            }
            else -> error("Unknown 2D shape “$type”")
        }
        c.restore()
    }

    // ------------------------------------------------------------ Web content (3D scenes and HTML)

    /** Serves /render/… from app assets, /asset/… from the person's assets and /page.html from [page]. */
    open class Pages(private val context: Context, private val page: String?) : WebViewClient() {
        /**
         * The page never leaves autom8.local: the bridge Autom8 adds is for its own page, and a website it navigated to would get
         * it too. A link the person taps opens in their browser instead; anything else is just not followed.
         */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            if (url.host == "autom8.local" && url.scheme == "https") return false
            if (request.isForMainFrame && request.hasGesture() && url.scheme in setOf("https", "http"))
                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, url).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return true
        }
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url
            if (url.host != "autom8.local") return null
            val path = url.path.orEmpty()
            return runCatching {
                when {
                    path == "/page.html" -> WebResourceResponse("text/html", "utf-8", (page ?: "").byteInputStream()).apply { responseHeaders = FRAMES }
                    path.startsWith("/render/") -> {
                        val name = path.removePrefix("/").also { require(!it.contains("..")) }
                        WebResourceResponse(mime(name), "utf-8", context.assets.open(name)).apply { if (name.endsWith(".html")) responseHeaders = FRAMES }
                    }
                    path.startsWith("/asset/") -> {
                        val ref = java.net.URLDecoder.decode(path.removePrefix("/asset/"), "utf-8")
                        val store = context.autom8.assets
                        val a = store.byName(ref.removePrefix("assets.")) ?: store.get(ref)
                        WebResourceResponse(a.mime, null, store.open(a)).apply { responseHeaders = mapOf("Access-Control-Allow-Origin" to ORIGIN) }
                    }
                    // Never to the network: autom8.local is a .local name, which someone on the same Wi-Fi could answer.
                    else -> error("not served")
                }
            }.getOrElse { WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), "".byteInputStream()) }
        }
        // Frames only from Autom8's own pages: Android gives the bridge to every frame, including another site's.
        private val FRAMES = mapOf("Content-Security-Policy" to "frame-src 'self'; child-src 'self'; object-src 'none'; base-uri 'self'")
        private fun mime(n: String) = when (n.substringAfterLast('.')) { "js" -> "text/javascript"; "html" -> "text/html"; "json" -> "application/json"; "css" -> "text/css"; else -> "application/octet-stream" }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun webView(context: Context, page: String?, bridge: Any?): WebView = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false; settings.allowContentAccess = false
        settings.mediaPlaybackRequiresUserGesture = false
        settings.domStorageEnabled = true
        setBackgroundColor(Color.TRANSPARENT)
        webViewClient = Pages(context, page)
        bridge?.let { addJavascriptInterface(it, "Autom8") }
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean { android.util.Log.i("Autom8Render", "${m.messageLevel()}: ${m.message()} (${m.sourceId()}:${m.lineNumber()})"); return true }
        }
    }

    /** Renders a 3D scene table to a PNG (offscreen). */
    fun scene(context: Context, spec: Map<*, *>, timeoutMs: Long = 30_000): ByteArray {
        val w = num(spec, "width", 1080.0).toInt().coerceIn(16, 4096); val h = num(spec, "height", 1080.0).toInt().coerceIn(16, 4096)
        val json = Json.encode(spec + mapOf("width" to w, "height" to h))
        val done = CountDownLatch(1); var png: ByteArray? = null; var failure: String? = null
        var web: WebView? = null
        val bridge = object {
            @JavascriptInterface fun scene() = json
            @JavascriptInterface fun done(dataUrl: String) { png = Base64.decode(dataUrl.substringAfter(","), Base64.DEFAULT); done.countDown() }
            @JavascriptInterface fun fail(message: String) { failure = message; done.countDown() }
            @JavascriptInterface fun ready() {}
        }
        main.post {
            web = webView(context, null, bridge).apply {
                measure(android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY))
                layout(0, 0, w, h)
                loadUrl("$ORIGIN/render/scene.html?mode=capture")
            }
        }
        try {
            check(done.await(timeoutMs, TimeUnit.MILLISECONDS)) { "3D rendering timed out" }
            failure?.let { error("3D scene error: ${it.lineSequence().first().take(300)}") }
            return png ?: error("3D rendering produced no image")
        } finally { main.post { web?.destroy() } }
    }

    /**
     * Renders HTML to a PNG on a private virtual display that only Autom8 sees, so the page is drawn by the GPU exactly as on
     * screen (CSS, canvas, WebGL…). [height] 0 = the page's full height.
     */
    fun html(context: Context, html: String, width: Int, height: Int, scale: Double = 1.0, timeoutMs: Long = 20_000): ByteArray {
        val k = scale.coerceIn(0.5, 4.0)
        val w = (width * k).toInt().coerceIn(16, 4096)
        dpi = (160 * k).toInt()
        val h = if (height > 0) (height * k).toInt().coerceIn(16, 8192) else measureHeight(context, html, w, timeoutMs)
        return capture(context, html, w, h, timeoutMs)
    }
    /** Density of the render display: 160 dpi means 1 CSS pixel = 1 image pixel (scale 2 = sharper, twice the size). */
    @Volatile private var dpi = 160

    private fun measureHeight(context: Context, html: String, w: Int, timeoutMs: Long): Int {
        var result = 1000
        withPage(context, html, w, 16, timeoutMs) { web, done ->
            web.evaluateJavascript("Math.ceil(Math.max(document.documentElement.scrollHeight, document.body ? document.body.scrollHeight : 0) * window.devicePixelRatio / window.devicePixelRatio)") { v ->
                result = (v.toDoubleOrNull() ?: 1000.0).let { css -> (css * web.resources.displayMetrics.density).toInt() }.coerceIn(16, 8192); done()
            }
        }
        return result
    }

    private fun capture(context: Context, html: String, w: Int, h: Int, timeoutMs: Long): ByteArray {
        var png: ByteArray? = null
        withPage(context, html, w, h, timeoutMs) { _, done -> main.postDelayed({ png = latestFrame?.let { b -> ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }; done() }, 350) }
        return png ?: error("HTML rendering produced no image")
    }

    @Volatile private var latestFrame: Bitmap? = null

    /** Shows [html] on a private virtual display ([w]x[h]) and calls [onLoaded] once it has loaded and drawn. */
    private fun withPage(context: Context, html: String, w: Int, h: Int, timeoutMs: Long, onLoaded: (WebView, () -> Unit) -> Unit) {
        val finished = CountDownLatch(1)
        val thread = android.os.HandlerThread("render-frames").apply { start() }
        val reader = android.media.ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        latestFrame = null
        reader.setOnImageAvailableListener({ r ->
            r.acquireLatestImage()?.use { img ->
                val p = img.planes[0]; val row = p.rowStride / p.pixelStride
                val full = Bitmap.createBitmap(row, h, Bitmap.Config.ARGB_8888); full.copyPixelsFromBuffer(p.buffer)
                latestFrame = if (row == w) full else Bitmap.createBitmap(full, 0, 0, w, h)
            }
        }, Handler(thread.looper))
        val dm = context.getSystemService(android.hardware.display.DisplayManager::class.java)
        val vd = dm.createVirtualDisplay("Autom8 render", w, h, dpi, reader.surface, android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY)
        var presentation: android.app.Presentation? = null
        main.post {
            try {
                presentation = android.app.Presentation(context, vd.display).apply {
                    val web = webView(this.context, html, null)
                    web.webViewClient = object : Pages(context, html) {
                        override fun onPageFinished(view: WebView, url: String) { main.postDelayed({ onLoaded(view) { finished.countDown() } }, 300) }
                    }
                    setContentView(web, android.view.ViewGroup.LayoutParams(w, h))
                    window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
                    show()
                    web.loadUrl("$ORIGIN/page.html")
                }
            } catch (e: Throwable) { android.util.Log.w("Autom8Render", "presentation failed: $e"); finished.countDown() }
        }
        try { check(finished.await(timeoutMs, TimeUnit.MILLISECONDS)) { "HTML rendering timed out" } }
        finally {
            main.post { runCatching { presentation?.dismiss() }; vd.release(); reader.close(); thread.quitSafely() }
        }
    }

    // ------------------------------------------------------------ Markdown (for render.show)

    /** Small Markdown → HTML: headings, bold, italics, code, links, lists, quotes, rules and tables. */
    fun markdown(md: String): String {
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        fun inline(s: String) = esc(s).replace(Regex("`([^`]+)`"), "<code>$1</code>").replace(Regex("\\*\\*([^*]+)\\*\\*"), "<b>$1</b>")
            .replace(Regex("(?<![*\\w])\\*([^*]+)\\*(?!\\*)"), "<i>$1</i>").replace(Regex("\\[([^\\]]+)]\\((https?://[^)]+)\\)"), "<a href=\"$2\">$1</a>")
        val out = StringBuilder(); val lines = md.lines(); var i = 0
        while (i < lines.size) {
            val l = lines[i]
            when {
                l.trimStart().startsWith("```") -> { val code = StringBuilder(); i++; while (i < lines.size && !lines[i].trimStart().startsWith("```")) { code.appendLine(lines[i]); i++ }; out.append("<pre><code>").append(esc(code.toString())).append("</code></pre>") }
                Regex("^#{1,6} ").containsMatchIn(l) -> { val n = l.takeWhile { it == '#' }.length; out.append("<h$n>").append(inline(l.drop(n).trim())).append("</h$n>") }
                l.trim().matches(Regex("(-{3,}|\\*{3,})")) -> out.append("<hr>")
                l.trimStart().startsWith(">") -> out.append("<blockquote>").append(inline(l.trimStart().removePrefix(">").trim())).append("</blockquote>")
                l.trim().startsWith("|") && i + 1 < lines.size && lines[i + 1].contains("---") -> {
                    fun cells(r: String) = r.trim().trim('|').split('|').map { inline(it.trim()) }
                    out.append("<table><tr>").append(cells(l).joinToString("") { "<th>$it</th>" }).append("</tr>"); i += 2
                    while (i < lines.size && lines[i].trim().startsWith("|")) { out.append("<tr>").append(cells(lines[i]).joinToString("") { "<td>$it</td>" }).append("</tr>"); i++ }
                    out.append("</table>"); continue
                }
                Regex("^\\s*([-*+]|\\d+[.)]) ").containsMatchIn(l) -> {
                    val ordered = Regex("^\\s*\\d").containsMatchIn(l); out.append(if (ordered) "<ol>" else "<ul>")
                    while (i < lines.size && Regex("^\\s*([-*+]|\\d+[.)]) ").containsMatchIn(lines[i])) { out.append("<li>").append(inline(lines[i].replace(Regex("^\\s*([-*+]|\\d+[.)]) "), ""))).append("</li>"); i++ }
                    out.append(if (ordered) "</ol>" else "</ul>"); continue
                }
                l.isBlank() -> {}
                else -> out.append("<p>").append(inline(l)).append("</p>")
            }
            i++
        }
        return out.toString()
    }

    /** Wraps body HTML in a themed page. */
    fun page(body: String, dark: Boolean) = """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><style>
        body{margin:0;padding:20px 22px 40px;font:16px/1.55 system-ui,sans-serif;background:${if (dark) "#121418" else "#fbfbfd"};color:${if (dark) "#e6e7ea" else "#1b1c20"}}
        h1,h2,h3{line-height:1.25}code{font-family:monospace;background:${if (dark) "#23262c" else "#eef0f4"};padding:1px 5px;border-radius:5px}
        pre{background:${if (dark) "#1c1f24" else "#f1f3f7"};padding:12px;border-radius:12px;overflow:auto}pre code{background:none;padding:0}
        table{border-collapse:collapse;width:100%}td,th{border:1px solid ${if (dark) "#333" else "#ddd"};padding:6px 8px;text-align:left}
        blockquote{margin:0;padding:4px 14px;border-left:3px solid #8e7cf0;opacity:.85}img{max-width:100%;border-radius:12px}a{color:#8e7cf0}
        </style></head><body>$body</body></html>"""
}
