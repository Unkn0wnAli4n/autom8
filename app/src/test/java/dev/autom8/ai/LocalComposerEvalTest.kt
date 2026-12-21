package dev.autom8.ai

import dev.autom8.core.Diagnostics
import dev.autom8.core.Registry
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Runs [LocalComposer] against real GGUF models through a desktop build of the same llama.cpp (a8gen, see
 * A8_MODELS). Skipped unless A8_MODELS points at a folder with a8gen and the models; writes a report to A8_REPORT.
 */
class LocalComposerEvalTest {
    private val dir = System.getenv("A8_MODELS")?.let(::File)

    private class Engine(dir: File, model: String, threads: Int) : LocalComposer.Model {
        val p: Process = ProcessBuilder(File(dir, "a8gen").path, File(dir, model).path, threads.toString()).directory(dir).redirectError(ProcessBuilder.Redirect.to(File("/dev/null"))).start()
        var last = ""
        override fun ask(messages: List<Map<String, String>>, grammar: String?, maxTokens: Int): String {
            val g = grammar?.toByteArray() ?: ByteArray(0)
            val out = p.outputStream
            out.write("REQ $maxTokens ${messages.size} ${g.size}\n".toByteArray())
            for (m in messages) { val b = m.getValue("content").toByteArray(); out.write("${m.getValue("role")} ${b.size}\n".toByteArray()); out.write(b) }
            out.write(g); out.flush()
            val head = StringBuilder(); while (true) { val c = p.inputStream.read(); if (c < 0 || c == '\n'.code) break; head.append(c.toChar()) }
            val h = head.split(' '); val buf = ByteArray(h[1].toInt()); java.io.DataInputStream(p.inputStream).readFully(buf); val body = buf.toString(Charsets.UTF_8)
            last = "prompt ${h[2]} tok ${h[3]} ms · gen ${h[4]} tok ${h[5]} ms"
            return body
        }
    }

    private val requests = listOf(
        "Turn on the flashlight",
        "When I plug in the charger say charging started",
        "Every weekday at 7am set the ringer to vibrate",
        "When the battery is below 20 percent send me a notification",
        "When I get a WhatsApp message read it out loud",
        "Every 30 minutes remind me to drink water",
        "When my car's bluetooth connects open Spotify and play music",
        "When a notification says delivered, vibrate the phone",
        "Turn the volume up to 80% when headphones are connected",
        "At 11pm turn on do not disturb",
        "When the phone is face down mute the ringer",
        "Set a 10 minute timer",
        "When I copy a link open it",
        "When a call is missed, text them I'll call back",
        "Toggle the torch",
    )

    @Test fun eval() {
        assumeTrue(dir != null && File(dir, "a8gen").exists())
        val registry = Registry.builtins()
        registry.register(dev.autom8.core.Symbol("apps.Spotify", "com.spotify.music", "Spotify"))
        registry.register(dev.autom8.core.Symbol("apps.WhatsApp", "com.whatsapp", "WhatsApp"))
        val models = (System.getenv("A8_EVAL_MODELS") ?: "LFM2.5-1.2B-Instruct-Q4_0.gguf").split(',')
        val report = StringBuilder()
        for (m in models) {
            val e = Engine(dir!!, m, (System.getenv("A8_THREADS") ?: "4").toInt())
            report.append("===== $m\n")
            var ok = 0
            for (r in requests) {
                val t0 = System.nanoTime()
                val res = runCatching { LocalComposer.compose(registry, r, e, grammar = System.getenv("A8_NO_GRAMMAR") == null, places = listOf("Home", "Work"), attempts = 1) }
                val secs = (System.nanoTime() - t0) / 1e9
                res.onSuccess { p ->
                    val issues = Diagnostics(registry).check(p.source).map { "L${it.line}: ${it.message}" }
                    if (issues.isEmpty()) ok++
                    report.append("## $r  (" + "%.1f".format(secs) + "s; ${e.last})\n  trigger=${p.trigger} options=${p.options} name=${p.name}\n")
                    p.source.lines().filter { it.isNotBlank() }.forEach { report.append("  | ").append(it).append('\n') }
                    if (issues.isNotEmpty()) report.append("  ISSUES ").append(issues).append('\n')
                }.onFailure { report.append("## $r  FAILED: ${it.message}\n") }
                report.append("  shortlist: ${LocalComposer.shortlist(registry, r).let { s -> s.triggers.joinToString() + " / " + s.actions.joinToString { it.path } }}\n")
            }
            report.append("clean: $ok/${requests.size}\n")
            e.p.destroy()
        }
        File(System.getenv("A8_REPORT") ?: "/tmp/a8-eval.txt").writeText(report.toString())
    }

    /** Automations as they are (trigger, settings, script) and a change each. */
    private val changes = listOf(
        Triple("time.daily" to mapOf<String, Any?>("time" to "07:00", "days" to listOf(1, 2, 3, 4, 5)), "audio.setRinger(audio.Ringer.Vibrate)\n", "also turn on the torch"),
        Triple("time.daily" to mapOf<String, Any?>("time" to "07:00"), "audio.setRinger(audio.Ringer.Vibrate)\ntts.speak({text = \"Good morning\"})\n", "say good night instead of good morning"),
        Triple("power.connected" to emptyMap<String, Any?>(), "tts.speak({text = \"Charging\"})\ndevice.flashlight({enabled = true})\n", "don't turn on the torch"),
        Triple("call.ended" to emptyMap<String, Any?>(), "if event.missed == true then\n  notifications.post({title = \"Missed call\", message = `From {event.name}`})\nend\n", "also text them I'll call back"),
        Triple("headphones.connected" to emptyMap<String, Any?>(), "audio.setVolume({stream = audio.Stream.Music, percent = 80})\n", "make it 50% and play music"),
        Triple("manual" to emptyMap<String, Any?>(), "device.flashlight({enabled = true})\nwait(5)\ndevice.flashlight({enabled = false})\n", "wait 10 seconds instead"),
        Triple("time.daily" to mapOf<String, Any?>("time" to "23:00"), "device.doNotDisturb({mode = \"priority\"})\n", "change it to 10:30pm and only on weekdays"),
        Triple("manual" to emptyMap<String, Any?>(), "tts.speak({text = \"Hello\"})\n", "run it when I plug in the charger"),
        Triple("power.connected" to emptyMap<String, Any?>(), "tts.speak({text = \"Charging\"})\naudio.setVolume({stream = audio.Stream.Music, percent = 30})\n", "say fully charged instead"),
        Triple("time.daily" to mapOf<String, Any?>("time" to "07:00"), "audio.setRinger(audio.Ringer.Normal)\nmedia.play({})\n", "stop playing music"),
    )

    @Test fun change() {
        assumeTrue(dir != null && File(dir, "a8gen").exists() && System.getenv("A8_CHANGE") != null)
        val registry = Registry.builtins()
        registry.register(dev.autom8.core.Symbol("apps.Spotify", "com.spotify.music", "Spotify"))
        val models = (System.getenv("A8_EVAL_MODELS") ?: "LFM2.5-1.2B-Instruct-Q4_0.gguf").split(',')
        val report = StringBuilder()
        for (m in models) {
            val e = Engine(dir!!, m, (System.getenv("A8_THREADS") ?: "4").toInt())
            report.append("===== $m\n")
            for ((now, source, request) in changes) {
                val t0 = System.nanoTime(); var asked = false
                val model = LocalComposer.Model { msgs, g, max -> asked = true; e.ask(msgs, g, max) }
                val res = runCatching { LocalEdit.change(registry, source, now.first, now.second, "Test", request, model, grammar = System.getenv("A8_NO_GRAMMAR") == null) }
                val secs = (System.nanoTime() - t0) / 1e9
                report.append("## $request  (" + "%.1f".format(secs) + "s${if (asked) "; ${e.last}" else "; no model"})\n")
                source.lines().filter { it.isNotBlank() }.forEach { report.append("  was | ").append(it).append('\n') }
                res.onSuccess { c ->
                    if (c == null) { report.append("  NOT CHANGEABLE\n"); return@onSuccess }
                    report.append("  trigger=${c.trigger} options=${c.options}\n  changed: ${c.changed}\n")
                    c.source.lines().filter { it.isNotBlank() }.forEach { report.append("  now | ").append(it).append('\n') }
                    Diagnostics(registry).check(c.source).takeIf { it.isNotEmpty() }?.let { report.append("  ISSUES ").append(it).append('\n') }
                }.onFailure { report.append("  FAILED: ${it.message}\n") }
            }
            e.p.destroy()
        }
        File(System.getenv("A8_REPORT") ?: "/tmp/a8-change.txt").writeText(report.toString())
    }

    @Test fun explain() {
        assumeTrue(dir != null && File(dir, "a8gen").exists() && System.getenv("A8_CHANGE") != null)
        val registry = Registry.builtins()
        val e = Engine(dir!!, (System.getenv("A8_EVAL_MODELS") ?: "LFM2.5-1.2B-Instruct-Q4_0.gguf").split(',').first(), 4)
        val f = LocalEdit.fix(registry, "local r = http.request({url = \"https://example.test/api\"})\nnotifications.post({title = \"Price\", message = r.body.price})\n", "[string \"x\"]:2: attempt to index a string value (field 'body')", e, grammar = true)
        e.p.destroy()
        File(System.getenv("A8_REPORT") ?: "/tmp/a8-explain.txt").writeText("why: ${f.why}\ntodo: ${f.changed}\n(${e.last})\n")
        org.junit.Assert.assertTrue(f.why.isNotBlank() && !f.why.startsWith("It stopped with"))
    }

    @Test fun suggest() {
        assumeTrue(dir != null && File(dir, "a8gen").exists() && System.getenv("A8_SUGGEST") != null)
        val registry = Registry.builtins()
        val cases = listOf(
            Triple("power.connected", "Charging voice", "tts.speak({text = \"Charging\"})\n"),
            Triple("time.daily", "Morning routine", "audio.setRinger(audio.Ringer.Normal)\naudio.setVolume({stream = audio.Stream.Music, percent = 40})\n"),
            Triple("battery.changed", "Low battery", "if event.percent < 15 then\n"),
            Triple("notification.received", "Read notifications", "if event.app == apps.WhatsApp then\n  tts.speak({text = `{event.title}`})\n"),
            Triple("manual", "Torch blink", "device.flashlight({enabled = true})\nwait(2)\n"),
            Triple("device.faceDown", "Quiet when face down", "-- silence the phone\n"),
            Triple("manual", "", "-- turn the torch on for 5 seconds\n"),
            Triple("manual", "", "-- turn the torch on for 5 seconds\ndevice.flashlight({enabled = true})\n"),
            Triple("manual", "", "-- turn the torch on for 5 seconds\ndevice.flashlight({enabled = true})\nwait(5)\n"),
        )
        val report = StringBuilder()
        for (m in System.getenv("A8_SUGGEST")!!.split(',')) {
            val e = Engine(dir!!, m, (System.getenv("A8_THREADS") ?: "4").toInt())
            report.append("===== $m\n")
            for ((trigger, name, before) in cases) {
                val out = runCatching { CodeSuggest.next(registry, before, trigger, name, e, System.getenv("A8_NO_GRAMMAR") == null) }
                report.append("## $name [${e.last}]\n").append(before.lines().filter { it.isNotBlank() }.joinToString("\n") { "  | $it" }).append("\n  >> ").append(out.getOrNull() ?: "(none ${out.exceptionOrNull()?.message ?: ""})").append('\n')
            }
            e.p.destroy()
        }
        File(System.getenv("A8_REPORT") ?: "/tmp/a8-suggest.txt").writeText(report.toString())
    }
}
