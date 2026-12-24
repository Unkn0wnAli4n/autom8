package dev.autom8

import dev.autom8.data.Looks
import dev.autom8.data.Svg
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LooksTest {
    @Test fun styleOnlyThemeHasNoColours() {
        val t = Looks.theme(JSONObject("""{"style": {"corners": 12, "panels": 20, "outlines": false, "headingWeight": 700, "fonts": {"headings": "serif", "labels": "fonts/Grot.ttf"}}}"""))
        assertFalse(t.full); assertTrue(t.styled)
        assertEquals(12f, t.corners); assertEquals(20f, t.panels); assertEquals(false, t.outlines); assertEquals(700, t.headingWeight)
        assertEquals(mapOf("headings" to "serif", "labels" to "fonts/Grot.ttf"), t.fonts)
    }

    @Test fun oneColourSetIsJudgedByItsBackground() {
        val light = Looks.theme(JSONObject("""{"colors": {"background": "#FAFAF0", "primary": "#336699"}}"""))
        assertNull(light.dark); assertEquals(0xFFFAFAF0, light.light!!["background"])
        val dark = Looks.theme(JSONObject("""{"colors": {"background": "#101010"}}"""))
        assertNotNull(dark.dark); assertNull(dark.light)
        val said = Looks.theme(JSONObject("""{"mode": "light", "colors": {"primary": "#80336699"}}"""))
        assertEquals(0x80336699, said.light!!["primary"])
    }

    @Test fun darkAndLightSets() {
        val t = Looks.theme(JSONObject("""{"colors": {"dark": {"primary": "#AABBCC"}, "light": {"primary": "#112233"}}}"""))
        assertEquals(0xFFAABBCC, t.dark!!["primary"]); assertEquals(0xFF112233, t.light!!["primary"])
    }

    @Test fun badValuesAreRefused() {
        for (bad in listOf("""{"colors": {"primary": "blue"}}""", """{"style": {"corners": 99}}""", """{"style": {"fonts": {"body": "../x.ttf"}}}""",
            """{"style": {"headingWeight": 50}}""", """{"mode": "dim", "colors": {"primary": "#123456"}}"""))
            assertThrows(bad, IllegalStateException::class.java) { try { Looks.theme(JSONObject(bad)) } catch (e: IllegalArgumentException) { throw IllegalStateException(e) } }
    }

    @Test fun svgShapesAndPaint() {
        val d = Svg.parse("""<?xml version="1.0"?><!-- an icon --><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round">
            <circle cx="12" cy="12" r="3"/><path d="M4 4h16"/><rect x="2" y="2" width="20" height="20" rx="4" fill="black" stroke="none"/>
            <defs><path d="M0 0h1"/></defs><line x1="1" y1="1" x2="5" y2="5"/></svg>""")
        assertEquals(24f, d.width); assertEquals(24f, d.height)
        val shapes = d.nodes.filterIsInstance<Svg.Shape>()
        assertEquals(4, shapes.size)
        assertTrue(shapes[0].stroke && !shapes[0].fill && shapes[0].width == 2f && shapes[0].cap == "round")
        assertTrue(shapes[2].fill && !shapes[2].stroke)
        assertTrue(shapes[2].d.contains("a4,4"))
        assertTrue(shapes[3].d.startsWith("M1,1L5,5"))
    }

    @Test fun svgGroupsAndTransforms() {
        val d = Svg.parse("""<svg viewBox="2 2 20 20"><g transform="translate(1 2) rotate(45 12 12)"><path d="M0 0L1 1z" fill-rule="evenodd" opacity=".5"/></g>
            <path transform="matrix(1 0 0 1 0 0)" d="M0 0h2"/><style>path{}</style></svg>""")
        assertEquals(20f, d.width)
        val offset = d.nodes.single() as Svg.Group
        assertEquals(-2f, offset.tx); assertEquals(-2f, offset.ty)
        val move = offset.children.single() as Svg.Group
        assertEquals(1f, move.tx); assertEquals(2f, move.ty)
        val turn = move.children.single() as Svg.Group
        assertEquals(45f, turn.rotate); assertEquals(12f, turn.px)
        val shape = turn.children.single() as Svg.Shape
        assertTrue(shape.evenOdd && shape.fill); assertEquals(.5f, shape.alpha)
    }

    @Test fun notAnSvg() {
        assertThrows(IllegalStateException::class.java) { Svg.parse("<html><body/></html>") }
    }

    @Test fun layoutShapeAndArt() {
        val t = Looks.theme(org.json.JSONObject("""{"style":{"shape":"cut","cornersOn":["topStart"],"lineWidth":2,"lineColor":"primary","caps":["titles"],"titlePrefix":"// "},
            "layout":{"nav":"floating","navLabels":"none","tabs":["data","library","activity","addons","automations"]},
            "art":{"background":{"image":"images/a.gif","opacity":0.4},"overlay":{"pattern":"grid"}}}"""))
        assertTrue(t.styled); assertFalse(t.full)
        assertEquals(true, t.shape.cut); assertEquals(setOf("topStart"), t.shape.on); assertEquals("primary", t.shape.lineColour)
        assertEquals("floating", t.layout.nav); assertEquals("data", t.layout.tabs!!.first())
        assertEquals(listOf("images/a.gif"), t.images); assertEquals("grid", t.art.overlay!!.pattern); assertEquals(0.4f, t.art.background!!.opacity)
    }
    @Test fun layoutRefusals() {
        fun bad(json: String) = assertTrue(runCatching { Looks.theme(org.json.JSONObject(json)) }.isFailure)
        bad("""{"layout":{"nav":"under"}}""")
        bad("""{"layout":{"tabs":["data","library"]}}""")
        bad("""{"art":{"background":{"image":"../x.png"}}}""")
        bad("""{"art":{"background":{"image":"images/x.exe"}}}""")
        bad("""{"style":{"lineColor":"pink"}}""")
        bad("""{"style":{"titlePrefix":"much too long"}}""")
        bad("""{"art":{"overlay":{}}}""")
    }
    @Test fun screensMotionAndSplash() {
        val t = Looks.theme(org.json.JSONObject("""{"layout":{"bar":"bottom","actions":["profile","inbox","settings","docs"],"margin":8,"rowIcon":"end","sections":"center"},
            "screens":{"automations":{"order":["search"],"view":"tiles"},"settings":{"order":["appearance","engine"],"hide":["help"]}},
            "motion":{"speed":2,"pages":"zoom","tabs":"none","lists":"rise","press":"grow","effects":["scan","glitch"]},
            "splash":{"image":"images/boot.gif","text":"Starting","ms":1500,"exit":"zoom","bar":true,"color":"#000000"}}"""))
        assertTrue(t.styled)
        assertEquals("bottom", t.layout.bar); assertEquals("profile", t.layout.actions!!.first()); assertEquals(8f, t.layout.margin)
        assertEquals(listOf("search"), t.screens["automations"]!!.order); assertEquals("tiles", t.screens["automations"]!!.view)
        assertEquals(setOf("help"), t.screens["settings"]!!.hide)
        assertEquals(2f, t.motion.speed); assertEquals("zoom", t.motion.pages); assertEquals(setOf("scan", "glitch"), t.motion.effects)
        assertEquals(1500, t.splash!!.ms); assertEquals("zoom", t.splash!!.exit); assertTrue(t.splash!!.bar)
        assertEquals(listOf("images/boot.gif"), t.images)
    }
    @Test fun screensMotionAndSplashRefusals() {
        fun bad(json: String) = assertTrue(runCatching { Looks.theme(org.json.JSONObject(json)) }.isFailure)
        bad("""{"screens":{"editor":{"order":["code"]}}}""")
        bad("""{"screens":{"automations":{"order":["list","list"]}}}""")
        bad("""{"screens":{"automations":{"hide":["list"]}}}""")
        bad("""{"screens":{"settings":{"hide":["engine"]}}}""")
        bad("""{"layout":{"actions":["docs","settings"]}}""")
        bad("""{"motion":{"speed":9}}""")
        bad("""{"motion":{"pages":"spin"}}""")
        bad("""{"motion":{"effects":["explode"]}}""")
        bad("""{"splash":{}}""")
        bad("""{"splash":{"text":"x","ms":60000}}""")
        bad("""{"splash":{"image":"boot.gif"}}""")
    }
    @Test fun ownTransitionsAndAnimations() {
        val t = Looks.theme(org.json.JSONObject("""{"motion":{"pages":{"enter":{"ms":240,"ease":"out","alpha":0,"x":0.2,"scale":0.9},"exit":{"alpha":0}},"tabs":"fade",
            "lists":{"ms":200,"alpha":0,"x":-24,"rotate":3},
            "animations":{"action":{"ms":1500,"loop":"reverse","keys":[{"at":0,"scale":1},{"at":1,"scale":1.1}]},"title":{"keys":[{"at":0,"alpha":0,"x":-18},{"at":0.5,"x":4},{"at":1}]}}}}"""))
        assertTrue(t.styled)
        assertEquals(null, t.motion.pages); assertEquals(240, t.motion.pagesOwn!!.enter!!.ms); assertEquals(0.2f, t.motion.pagesOwn!!.enter!!.pose.x)
        assertEquals("fade", t.motion.tabs); assertEquals(null, t.motion.tabsOwn); assertEquals(-24f, t.motion.listsOwn!!.pose.x)
        assertEquals("reverse", t.motion.animations["action"]!!.loop); assertEquals(3, t.motion.animations["title"]!!.keys.size)
        fun bad(json: String) = assertTrue(runCatching { Looks.theme(org.json.JSONObject(json)) }.isFailure)
        bad("""{"motion":{"animations":{"editor":{"keys":[{"at":0},{"at":1}]}}}}""")
        bad("""{"motion":{"animations":{"title":{"keys":[{"at":0}]}}}}""")
        bad("""{"motion":{"animations":{"title":{"keys":[{"at":1},{"at":0}]}}}}""")
        bad("""{"motion":{"animations":{"title":{"keys":[{"at":0,"scale":50},{"at":1}]}}}}""")
        bad("""{"motion":{"pages":{"enter":{"x":5}}}}""")
        bad("""{"motion":{"lists":{"ease":"wobble"}}}""")
    }
    @Test fun sounds() {
        val t = Looks.theme(org.json.JSONObject("""{"sounds":{"volume":0.5,"tap":"sounds/tap.wav","splash":"sounds/boot.ogg"}}"""))
        assertTrue(t.styled); assertEquals(0.5f, t.volume); assertEquals("sounds/tap.wav", t.sounds["tap"]); assertEquals(2, t.sounds.size)
        fun bad(json: String) = assertTrue(runCatching { Looks.theme(org.json.JSONObject(json)) }.isFailure)
        bad("""{"sounds":{"swipe":"sounds/a.wav"}}""")
        bad("""{"sounds":{"tap":"sounds/a.mp3"}}""")
        bad("""{"sounds":{"tap":"../a.wav"}}""")
        bad("""{"sounds":{"volume":4,"tap":"sounds/a.wav"}}""")
    }
    @Test fun liveBackground() {
        val t = Looks.theme(org.json.JSONObject("""{"art":{"live":{"kind":"streams","color":"secondary","density":0.3,"speed":2}}}"""))
        assertTrue(t.styled); assertEquals("streams", t.art.live!!.kind); assertEquals("secondary", t.art.live!!.colour); assertEquals(2f, t.art.live!!.speed)
        assertTrue(runCatching { Looks.theme(org.json.JSONObject("""{"art":{"live":{"kind":"lava"}}}""")) }.isFailure)
        assertTrue(runCatching { Looks.theme(org.json.JSONObject("""{"art":{"live":{"kind":"rain","color":"pink"}}}""")) }.isFailure)
    }
}
