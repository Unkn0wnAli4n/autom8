package dev.autom8.data

/**
 * Reads the part of SVG that icons use, as one-colour shapes: path, circle, ellipse, rect, line, polyline and polygon,
 * in groups, with fill, stroke, stroke width, line caps and joins, fill rule, opacity and translate/scale/rotate.
 * Gradients, masks, clips, text and pictures are left out. Colours are ignored: the icon is drawn in the colour around it.
 */
object Svg {
    sealed interface Node
    class Shape(val d: String, val fill: Boolean, val evenOdd: Boolean, val stroke: Boolean, val width: Float, val cap: String, val join: String, val alpha: Float) : Node
    class Group(val tx: Float = 0f, val ty: Float = 0f, val sx: Float = 1f, val sy: Float = 1f, val rotate: Float = 0f, val px: Float = 0f, val py: Float = 0f, val children: MutableList<Node> = mutableListOf()) : Node
    class Doc(val width: Float, val height: Float, val nodes: List<Node>)

    private val TAG = Regex("<!--.*?-->|<!\\[CDATA\\[.*?]]>|<[?!][^>]*>|<(/?)([A-Za-z][A-Za-z0-9:_-]*)((?:[^>\"']|\"[^\"]*\"|'[^']*')*?)(/?)>", RegexOption.DOT_MATCHES_ALL)
    private val ATTR = Regex("([A-Za-z_:][A-Za-z0-9_:.-]*)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')")
    private val NUMBER = Regex("[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?")
    private val TRANSFORM = Regex("(translate|scale|rotate|matrix|skewX|skewY)\\s*\\(([^)]*)\\)")
    /** Elements whose insides are never drawn directly. */
    private val HIDDEN = setOf("defs", "clipPath", "mask", "symbol", "linearGradient", "radialGradient", "pattern", "marker", "filter", "style", "title", "desc", "metadata", "text", "image", "script", "foreignObject")
    private val INHERITED = listOf("fill", "stroke", "stroke-width", "stroke-linecap", "stroke-linejoin", "fill-rule", "opacity")

    private fun numbers(s: String?): List<Float> = s?.let { NUMBER.findAll(it).map { m -> m.value.toFloat() }.toList() }.orEmpty()
    private fun num(a: Map<String, String>, k: String, def: Float = 0f) = numbers(a[k]).firstOrNull() ?: def
    private fun f(v: Float): String = if (v == v.toLong().toFloat()) v.toLong().toString() else v.toString()

    private fun attributes(raw: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        ATTR.findAll(raw).forEach { m -> out[m.groupValues[1]] = m.groups[2]?.value ?: m.groups[3]?.value.orEmpty() }
        out["style"]?.split(';')?.forEach { p -> val k = p.substringBefore(':').trim(); val v = p.substringAfter(':', "").trim(); if (k.isNotEmpty() && v.isNotEmpty()) out[k] = v }
        return out
    }

    /** Groups that do what [transform] says, outermost first; null when it uses a matrix or skew, which aren't drawn. */
    private fun transforms(transform: String?): List<Group>? {
        if (transform.isNullOrBlank()) return emptyList()
        val out = mutableListOf<Group>()
        for (m in TRANSFORM.findAll(transform)) {
            val n = numbers(m.groupValues[2])
            out += when (m.groupValues[1]) {
                "translate" -> Group(tx = n.getOrElse(0) { 0f }, ty = n.getOrElse(1) { 0f })
                "scale" -> Group(sx = n.getOrElse(0) { 1f }, sy = n.getOrElse(1) { n.getOrElse(0) { 1f } })
                "rotate" -> Group(rotate = n.getOrElse(0) { 0f }, px = n.getOrElse(1) { 0f }, py = n.getOrElse(2) { 0f })
                else -> return null
            }
        }
        return out
    }

    /** The outline of one element as path data, or null for an element that draws nothing. */
    private fun outline(tag: String, a: Map<String, String>): String? = when (tag) {
        "path" -> a["d"]?.takeIf { it.isNotBlank() }
        "circle" -> num(a, "r").takeIf { it > 0 }?.let { r -> val cx = num(a, "cx"); val cy = num(a, "cy")
            "M${f(cx - r)},${f(cy)}a${f(r)},${f(r)} 0 1,0 ${f(2 * r)},0a${f(r)},${f(r)} 0 1,0 ${f(-2 * r)},0Z" }
        "ellipse" -> { val rx = num(a, "rx"); val ry = num(a, "ry"); val cx = num(a, "cx"); val cy = num(a, "cy")
            if (rx <= 0 || ry <= 0) null else "M${f(cx - rx)},${f(cy)}a${f(rx)},${f(ry)} 0 1,0 ${f(2 * rx)},0a${f(rx)},${f(ry)} 0 1,0 ${f(-2 * rx)},0Z" }
        "rect" -> { val x = num(a, "x"); val y = num(a, "y"); val w = num(a, "width"); val h = num(a, "height")
            var rx = numbers(a["rx"]).firstOrNull(); var ry = numbers(a["ry"]).firstOrNull()
            if (rx == null) rx = ry; if (ry == null) ry = rx
            val r1 = (rx ?: 0f).coerceIn(0f, w / 2); val r2 = (ry ?: 0f).coerceIn(0f, h / 2)
            if (w <= 0 || h <= 0) null
            else if (r1 <= 0 || r2 <= 0) "M${f(x)},${f(y)}h${f(w)}v${f(h)}h${f(-w)}Z"
            else "M${f(x + r1)},${f(y)}h${f(w - 2 * r1)}a${f(r1)},${f(r2)} 0 0,1 ${f(r1)},${f(r2)}v${f(h - 2 * r2)}a${f(r1)},${f(r2)} 0 0,1 ${f(-r1)},${f(r2)}" +
                "h${f(-(w - 2 * r1))}a${f(r1)},${f(r2)} 0 0,1 ${f(-r1)},${f(-r2)}v${f(-(h - 2 * r2))}a${f(r1)},${f(r2)} 0 0,1 ${f(r1)},${f(-r2)}Z" }
        "line" -> "M${f(num(a, "x1"))},${f(num(a, "y1"))}L${f(num(a, "x2"))},${f(num(a, "y2"))}"
        "polyline", "polygon" -> numbers(a["points"]).chunked(2).filter { it.size == 2 }.takeIf { it.size >= 2 }?.let { pts ->
            pts.mapIndexed { i, p -> (if (i == 0) "M" else "L") + "${f(p[0])},${f(p[1])}" }.joinToString("") + if (tag == "polygon") "Z" else "" }
        else -> null
    }

    fun parse(text: String): Doc {
        require(text.length <= 200_000) { "The SVG is too long" }
        var doc: Doc? = null
        val top = Group()
        // Open elements: the group their children go in, the inherited paint, and whether their insides are hidden.
        class Open(val tag: String, val into: Group, val paint: Map<String, String>, val hidden: Boolean)
        val stack = ArrayDeque<Open>()
        var shapes = 0
        for (m in TAG.findAll(text)) {
            val tag = m.groups[2]?.value ?: continue
            val local = tag.substringAfter(':')
            if (m.groupValues[1] == "/") { if (stack.lastOrNull()?.tag == local) stack.removeLast(); continue }
            val selfClosing = m.groupValues[4] == "/"
            val a = attributes(m.groupValues[3])
            val parent = stack.lastOrNull()
            var hidden = (parent?.hidden ?: false) || local in HIDDEN || a["display"] == "none" || a["visibility"] == "hidden"
            val paint = (parent?.paint ?: emptyMap()).toMutableMap().apply { INHERITED.forEach { k -> a[k]?.let { v -> if (k == "opacity") put(k, f((numbers(v).firstOrNull() ?: 1f) * (numbers(this[k]).firstOrNull() ?: 1f))) else put(k, v) } } }
            var into = parent?.into ?: top
            if (local == "svg" && doc == null && parent == null) {
                val box = numbers(a["viewBox"])
                val w = if (box.size == 4) box[2] else numbers(a["width"]).firstOrNull() ?: 24f
                val h = if (box.size == 4) box[3] else numbers(a["height"]).firstOrNull() ?: 24f
                require(w > 0 && h > 0 && w <= 10_000 && h <= 10_000) { "The SVG has no usable size" }
                doc = Doc(w, h, top.children)
                if (box.size == 4 && (box[0] != 0f || box[1] != 0f)) Group(tx = -box[0], ty = -box[1]).also { top.children += it; into = it }
            } else if (!hidden) {
                val moves = transforms(a["transform"])
                if (moves == null) hidden = true
                else for (g in moves) { into.children += g; into = g }
            }
            if (!hidden && local != "svg" && local != "g") outline(local, a)?.let { d ->
                require(++shapes <= 2000) { "The SVG has too many shapes" }
                val fillValue = paint["fill"] ?: "black"; val strokeValue = paint["stroke"] ?: "none"
                val fill = fillValue != "none" && fillValue != "transparent" && local != "line"
                val stroke = strokeValue != "none" && strokeValue != "transparent"
                if (fill || stroke) into.children += Shape(d, fill, paint["fill-rule"] == "evenodd", stroke, numbers(paint["stroke-width"]).firstOrNull() ?: 1f,
                    paint["stroke-linecap"] ?: "butt", paint["stroke-linejoin"] ?: "miter", (numbers(paint["opacity"]).firstOrNull() ?: 1f).coerceIn(0f, 1f))
            }
            if (!selfClosing) stack.addLast(Open(local, into, paint, hidden))
        }
        return doc ?: error("That isn't an SVG picture")
    }
}
