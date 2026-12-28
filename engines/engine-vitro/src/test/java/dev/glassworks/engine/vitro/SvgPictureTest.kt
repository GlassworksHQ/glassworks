/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Color
import dev.glassworks.engine.vitro.ui.SvgCheck
import dev.glassworks.engine.vitro.ui.SvgPicture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * An SVG picture by URL drawn with AndroidSVG as HA's `img` shows it (#1804), and the scan that sends one it doesn't
 * draw as a browser does to HA's frontend. The scan's cases are the #1804 spike's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SvgPictureTest {
    private fun draw(svg: String, maxDim: Int = 200) = SvgPicture.render(svg.toByteArray(), svg.toByteArray().size, maxDim)!!
    private fun rgb(c: Int) = "#%06X".format(c and 0xFFFFFF)

    @Test fun aSmallIconIsScaledToThePicturesSizeNotLeftAtItsOwn() {
        // The spike's first run: AndroidSVG kept the root's 64 x 64 and drew the sun in the picture's corner.
        val bmp = draw("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64" width="64" height="64"><circle cx="32" cy="32" r="30" fill="#ffd54f"/></svg>""")
        assertEquals(200, bmp.width)
        assertEquals(200, bmp.height)
        assertEquals("its middle", "#FFD54F", rgb(bmp.getPixel(100, 100)))
        assertEquals("near its edge, inside the circle", "#FFD54F", rgb(bmp.getPixel(100, 12)))
    }

    /** AndroidSVG counts a text's width in whole units of the drawing: a label in a plan in mm sat up to half of one too far left (#2207). */
    @Test @Config(sdk = [27, 29, 34]) fun anAnchoredTextIsWhereABrowserHasIt() {
        fun ink(anchor: String, root: String = ""): Pair<Int, Int> {
            val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="600" viewBox="0 0 120 60"$root><text x="60" y="40" style="$anchor;font-size:5px">HIIIH</text></svg>""".toByteArray()
            val b = SvgPicture.render(svg, svg.size, 1200, rootWidth = true, rootHeight = true)!!
            val xs = (0 until b.width).filter { at -> (0 until b.height).any { y -> android.graphics.Color.alpha(b.getPixel(at, y)) > 127 } }
            return xs.first() to xs.last() + 1
        }
        val (from, to) = ink("fill:#000")
        val side = from - 600 // The letters are as far from both ends of the text.
        val middle = ink("text-anchor:middle")
        assertEquals("centered", 600f, (middle.first + middle.second) / 2f, 1f)
        assertEquals("up to it", 600f - side, ink("text-anchor:end").second.toFloat(), 1.5f)
        assertEquals("as wide as it was", (to - from).toFloat(), (middle.second - middle.first).toFloat(), 1f)
        assertEquals("from the root's style", ink("text-anchor:end"), ink("fill:#000", root = """ style="text-anchor:end""""))
    }

    /** In a card's box: its px, stretched to them as a browser does, so an edge on a px stays sharp (#2207). */
    @Test fun itIsDrawnAtTheSizeItIsShownAt() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="100" height="50"><rect width="100" height="50" fill="#ffffff"/><rect y="25" width="50" height="25" fill="#000000"/></svg>""".toByteArray()
        val b = SvgPicture.render(svg, svg.size, 720, rootWidth = true, rootHeight = true, box = dev.glassworks.engine.vitro.ui.PictureBox(300, 150, true, 1440))!!
        assertEquals(300 to 150, b.width to b.height)
        assertEquals(listOf(-1, 0xFF000000.toInt()), listOf(b.getPixel(10, 74), b.getPixel(10, 75)))
        assertEquals(listOf(0xFF000000.toInt(), -1), listOf(b.getPixel(149, 100), b.getPixel(150, 100)))
        val taller = SvgPicture.render(svg, svg.size, 720, rootWidth = true, rootHeight = true, box = dev.glassworks.engine.vitro.ui.PictureBox(299, 150, true, 1440))!!
        assertEquals(299 to 150, taller.width to taller.height)
        assertEquals("to the last px", 0xFF000000.toInt(), taller.getPixel(10, 149))
        assertEquals("by its own shape", 2f, dev.glassworks.engine.vitro.ui.VitroImageCache.ratioOf(taller), 0f)
    }

    @Test fun aPictureTakesItsOwnShapeAsTheImgDoes() {
        // Its width and height; else its viewBox's; else the replaced element's 2:1.
        assertEquals(100, draw("""<svg xmlns="http://www.w3.org/2000/svg" width="400" height="200"><rect width="400" height="200" fill="red"/></svg>""").height)
        val vb = draw("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 400 100"><rect width="400" height="100" fill="red"/></svg>""")
        assertEquals(200, vb.width)
        assertEquals(50, vb.height)
        assertEquals("filled to its edge", "#FF0000", rgb(vb.getPixel(198, 48)))
        assertEquals("a tall one: the long edge is its height", 200, draw("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 50 100"><rect width="50" height="100"/></svg>""").height)
    }

    @Test fun gradientsClipPathsUseAndMasksAreDrawn() {
        val bmp = draw("""<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 100 100" width="100" height="100">
          <defs><clipPath id="c"><rect x="0" y="0" width="50" height="100"/></clipPath><rect id="r" width="100" height="100" fill="#1a73e8"/></defs>
          <use xlink:href="#r" clip-path="url(#c)"/></svg>""")
        assertEquals("inside the clip: the used rect", "#1A73E8", rgb(bmp.getPixel(40, 100)))
        assertEquals("outside it: nothing", 0, Color.alpha(bmp.getPixel(160, 100)))
    }

    /** Up to Android 11 a path of one `addRect` box is drawn in whole units of the picture (#4248). AndroidSVG draws its boxes by lines. */
    @Test
    @Config(sdk = [29, 34])
    fun aBoxWithFractionsIsDrawnAndClipsWhereItSays() {
        val box = """x="0.5" y="0.5" width="1" height="1""""
        val drawn = draw("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 2 2"><rect $box fill="#ff0000"/></svg>""")
        val clipped = draw("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 2 2"><defs><clipPath id="c"><rect $box/></clipPath></defs><circle cx="1" cy="1" r="3" fill="#ff0000" clip-path="url(#c)"/></svg>""")
        for ((name, bmp) in listOf("drawn" to drawn, "clipped" to clipped)) {
            for (at in listOf(54, 100, 145)) assertEquals("$name: inside, $at", "#FF0000", rgb(bmp.getPixel(at, at)))
            for (at in listOf(44, 156)) assertEquals("$name: outside, $at", 0, Color.alpha(bmp.getPixel(at, at)))
        }
    }

    @Test fun aStyleSheetOfClassesIsApplied() {
        // ha-floorplan's way: rooms coloured by classes (`.room.on`), presentation attributes overridden by the sheet.
        val bmp = draw("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 50" width="100" height="50">
          <style>.room { fill: #e8eaed; } .room.on { fill: #ffe9a8; }</style>
          <rect class="room on" width="50" height="50" fill="#000"/><rect class="room" x="50" width="50" height="50"/></svg>""")
        assertEquals("#FFE9A8", rgb(bmp.getPixel(50, 50)))
        assertEquals("#E8EAED", rgb(bmp.getPixel(150, 50)))
    }

    @Test fun whatAndroidSvgDoesntDrawAsABrowserDoesIsNamed() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10">"""
        assertEquals("a filter", SvgPicture.unsupported("""$svg<defs><filter id="s"><feGaussianBlur stdDeviation="2"/></filter></defs><rect filter="url(#s)"/></svg>"""))
        assertEquals("a filter", SvgPicture.unsupported("""$svg<style>rect { filter: drop-shadow(1px 1px 2px black); }</style></svg>"""))
        assertEquals("a foreignObject", SvgPicture.unsupported("""$svg<foreignObject width="10" height="10"/></svg>"""))
        assertEquals("animation", SvgPicture.unsupported("""$svg<g><animateTransform attributeName="transform" type="rotate"/></g></svg>"""))
        assertEquals("animation", SvgPicture.unsupported("""$svg<style>@keyframes spin { to { transform: rotate(1turn); } }</style></svg>"""))
        assertEquals("a script", SvgPicture.unsupported("""$svg<script>alert(1)</script></svg>"""))
        assertEquals("a script", SvgPicture.unsupported("""$svg<rect onclick="go()"/></svg>"""))
        assertEquals("an external reference", SvgPicture.unsupported("""$svg<use href="https://example.com/a.svg#x"/></svg>"""))
        assertEquals("an external reference", SvgPicture.unsupported("""$svg<rect fill="url(other.svg#g)"/></svg>"""))
        assertEquals("an external reference", SvgPicture.unsupported("""$svg<rect fill="UrL(other.svg#g)"/></svg>"""))
        assertEquals("letter or word spacing", SvgPicture.unsupported("""$svg<text letter-spacing="2">Hi</text></svg>"""))
        assertEquals("a style rule on an element type with a class or state (`g.bars rect`)", SvgPicture.unsupported("""$svg<style>g.bars rect { fill: grey; }</style></svg>"""))
        assertEquals("a style rule on an element type with a class or state (`g.bars rect`)", SvgPicture.unsupported("""$svg<style>rect:first-child { fill: red; }</style></svg>"""))
        assertEquals("geometry set in CSS", SvgPicture.unsupported("""$svg<style>.tall { height: 36px; }</style></svg>"""))
    }

    private fun prepared(bytes: ByteArray, total: Long = bytes.size.toLong(), declared: Boolean = false): Pair<Boolean, List<String>> {
        val said = ArrayList<String>()
        val job = SvgPicture.prepare("http://192.0.2.10:8123/local/a.svg", bytes, bytes.size, total, 200, declared) { _, why -> said += why }
        dev.glassworks.engine.vitro.ui.SvgFallback.clear()
        return (job != null) to said
    }

    @Test fun aDeclaredSvgPastEveryCapIsRecordedNotLeftEmpty() {
        // Past the body's 64 MiB the loader stops before it reads a byte: a picture served as an SVG says its size, so its
        // view goes to HA's frontend as before #1804 (CodeRabbit on #1811).
        assertEquals(false to listOf("more than 2 MB of markup"), prepared(ByteArray(0), total = 70L shl 20, declared = true))
        assertEquals("nor read as a bitmap: no SVG, nothing said", false to emptyList<String>(), prepared(ByteArray(0), total = 70L shl 20))
    }

    @Test fun anEncodingOtherThanUtf8GoesToHa() {
        // Vitro reads the markup as UTF-8: an SVG declared in another encoding would draw its é wrong (CodeRabbit on #1811).
        val body = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 10 10\"><text>Caf\u00e9</text></svg>"
        assertEquals(false to listOf("a text encoding other than UTF-8 (ISO-8859-1)"),
            prepared(("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>" + body).toByteArray(Charsets.ISO_8859_1)))
        assertEquals("UTF-8 declared", true to emptyList<String>(), prepared(("<?xml version='1.0' encoding='utf-8'?>" + body).toByteArray()))
        assertEquals("none declared", true to emptyList<String>(), prepared(body.toByteArray()))
        // Plain ASCII declared ISO-8859-1 (SVG Repo's icons, Illustrator 19's exports) reads the same in UTF-8 (#1811 review).
        val ascii = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 10 10\"><text>Cafe</text></svg>"
        assertEquals("ASCII declared ISO-8859-1", true to emptyList<String>(), prepared(("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>" + ascii).toByteArray(Charsets.ISO_8859_1)))
        // AndroidSVG gives kxml the bytes, which decodes them in the encoding the declaration names, wherever it ends:
        // any but UTF-8 (or plain ASCII declared ISO-8859-1) goes to HA's frontend (#1811 review: `+ADw-` is `<` in UTF-7).
        assertEquals("UTF-7", false, prepared(("<?xml version=\"1.0\" encoding=\"UTF-7\"?>" + ascii).toByteArray()).first)
        assertEquals("a declaration padded past 256 bytes", false to listOf("a text encoding other than UTF-8 (windows-1252)"),
            prepared(("<?xml version=\"1.0\"" + " ".repeat(300) + "encoding=\"windows-1252\"?>" + body).toByteArray(Charsets.ISO_8859_1)))
        assertEquals("plain ASCII in another encoding", false to listOf("a text encoding other than UTF-8 (ISO-8859-2)"),
            prepared(("<?xml version=\"1.0\" encoding=\"ISO-8859-2\"?>" + ascii).toByteArray()))
        assertEquals("a UTF-8 byte order mark", true to emptyList<String>(), prepared(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>" + body).toByteArray()))
    }

    @Test fun theRootIsTheFirstElementNotAnSvgInAComment() {
        // An `<svg …>` in a comment, CDATA or the DOCTYPE before the root isn't the root: its size isn't the picture's.
        val bmp = draw("""<?xml version="1.0"?><!-- <svg width="10" height="10"> --><!DOCTYPE svg><svg xmlns="http://www.w3.org/2000/svg" width="400" height="100"><rect width="400" height="100" fill="red"/></svg>""")
        assertEquals(200, bmp.width)
        assertEquals("the root's 4:1, not the comment's 1:1", 50, bmp.height)
        assertFalse("an svg in a comment isn't an SVG", SvgPicture.looksLikeSvg("<!-- <svg> --><html><body/></html>".toByteArray()))
        // A `>` in a quoted attribute value doesn't end the root's tag: its width and height after it are still its own.
        val quoted = draw("""<svg xmlns="http://www.w3.org/2000/svg" data-note="a>b" width="400" height="100"><rect width="400" height="100" fill="red"/></svg>""")
        assertEquals("the root's 4:1, past the quoted `>`", 50, quoted.height)
    }

    @Test fun theScanIsLinearWhateverIsLeftOpen() {
        // A root tag, a <style>, a comment or a style attribute never closed: regexes that ran to the end of the text
        // from every start (400 KB of `<svg ` took 41 s, 200 KB of `<style>` 19 s, #1811 review). Timed by hand.
        val started = System.nanoTime()
        SvgPicture.unsupported("<svg " + "<svg ".repeat(40_000))
        SvgPicture.unsupported("<svg><style>" + "<style>".repeat(30_000))
        SvgPicture.unsupported("""<svg xmlns="http://www.w3.org/2000/svg"><style>""" + "/* ".repeat(40_000) + "</style></svg>")
        SvgPicture.unsupported("<svg>" + " style=\"".repeat(30_000))
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("four open-ended scans took $ms ms", ms < 5_000)
    }

    @Test fun declarationsOverAndOverAreScannedInLinearTime() {
        // A `<!` declaration over and over (3.2 MB): the `[` of a DOCTYPE's subset was looked for to the end of the text
        // every time (#1811 review). String.indexOf is fast, so the quadratic scan took seconds where this takes
        // milliseconds; timed by hand, as above.
        val started = System.nanoTime()
        SvgPicture.unsupported("<!a>".repeat(800_000) + "<svg/>")
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("took $ms ms", ms < 3_000)
    }

    @Test fun usesThatReachTooManyElementsGoToHa() {
        // Ten <use>s of a group of ten <use>s, nine deep, draw ten billion elements: the only SVG thread, for good.
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 10 10"><defs>"""
        val levels = (1..9).joinToString("") { l -> """<g id="l$l">""" + """<use xlink:href="#l${l - 1}"/>""".repeat(10) + "</g>" }
        val reason = "more than ${SvgPicture.MAX_USE_REACH} elements drawn by <use>"
        assertEquals(reason, SvgPicture.unsupported("""$svg<g id="l0"><rect width="1" height="1"/></g>$levels</defs><use href="#l9"/></svg>"""))
        assertEquals("a loop is past any cap", reason,
            SvgPicture.unsupported("""$svg<g id="a"><use href="#b"/></g><g id="b"><use href="#a"/></g></defs><use href="#a"/></svg>"""))
        // Reach is the elements drawn, not the <use>s: a symbol of five thousand rects drawn a thousand times is five
        // million rects (#1811 review: one of fifty thousand, nineteen thousand times, fits in 2 MiB).
        assertEquals(reason, SvgPicture.unsupported("""$svg<symbol id="s">""" + "<rect width=\"1\" height=\"1\"/>".repeat(5_000) +
            "</symbol></defs>" + """<use href="#s"/>""".repeat(1_000) + "</svg>"))
        assertNull("a floor plan's furniture: a thousand <use>s of symbols", SvgPicture.unsupported(
            """$svg<symbol id="chair" viewBox="0 0 2 2"><rect width="2" height="2"/></symbol></defs>""" + """<use href="#chair" x="1"/>""".repeat(1000) + "</svg>"))
    }

    @Test fun theParserSeesTheIdsAndHrefsAndroidSvgSees() {
        // #1811's whole-scan review: spellings AndroidSVG accepts that a pattern over the text missed, each a <use> bomb
        // the cap let through. Read with the XML parser AndroidSVG parses with, every one is counted.
        val head = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" xmlns:l="http://www.w3.org/1999/xlink" viewBox="0 0 10 10"><defs><g id="l0"><rect width="1" height="1"/></g>"""
        fun bomb(idAttr: (Int) -> String, href: (Int) -> String = { """href="#l$it"""" }) = head +
            (1..9).joinToString("") { l -> "<g ${idAttr(l)}>" + "<use ${href(l - 1)}/>".repeat(10) + "</g>" } + "</defs><use ${href(9)}/></svg>"
        val reason = "more than ${SvgPicture.MAX_USE_REACH} elements drawn by <use>"
        // xml:id: AndroidSVG takes whichever of id and xml:id comes first, so the check doesn't guess (#1811 review).
        assertEquals("xml:id", "an attribute in another namespace", SvgPicture.unsupported(bomb({ """xml:id="l$it"""" })))
        assertEquals("an id AndroidSVG trims", reason, SvgPicture.unsupported(bomb({ """id=" l$it """" })))
        assertEquals("an id in character references", reason, SvgPicture.unsupported(bomb({ """id="&#108;$it"""" })))
        assertEquals("an href in a namespace bound to xlink", reason, SvgPicture.unsupported(bomb({ """id="l$it"""" }, { """l:href="#l$it"""" })))
        assertEquals("an id-like text in another attribute first", reason, SvgPicture.unsupported(bomb({ """data-x=" id='z$it'" id="l$it"""" })))
        // Two elements with one id: which one a <use> draws is AndroidSVG's to say, so the check doesn't guess.
        assertEquals("two with one id", "an id used twice", SvgPicture.unsupported(bomb({ """id="l$it"""" }).replace("</defs>", """<rect id="l9"/></defs>""")))
    }

    @Test fun anIdUsedTwiceAndNestingTooDeepGoToHa() {
        // Which of two elements with one id a <use> draws is AndroidSVG's (one in a <title> isn't in its tree at all):
        // the check doesn't guess, the file goes to HA's frontend (#1811 review: strict, not faithful).
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><defs>"""
        val big = """<g id="x">""" + "<rect/>".repeat(SvgPicture.MAX_USE_REACH.toInt()) + "</g>"
        val small = """<rect id="x"/>"""
        assertEquals("the big one first", "an id used twice", SvgPicture.unsupported("$svg$big$small</defs><use href=\"#x\"/></svg>"))
        assertEquals("the small one first", "an id used twice", SvgPicture.unsupported("$svg$small$big</defs><use href=\"#x\"/></svg>"))
        assertEquals("one in a <title>", "an id used twice", SvgPicture.unsupported("""$svg<title id="x"/>$big</defs><use href="#x"/></svg>"""))
        assertEquals("id and xml:id together", "an attribute in another namespace",
            SvgPicture.unsupported("""<svg xmlns="http://www.w3.org/2000/svg"><rect id="a" xml:id="b"/></svg>"""))
        // Elements nest at most MAX_DEPTH deep: AndroidSVG draws each level recursively.
        fun nested(n: Int) = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10">""" + "<g>".repeat(n) + "<rect/>" + "</g>".repeat(n) + "</svg>"
        assertNull(SvgPicture.unsupported(nested(SvgCheck.MAX_DEPTH - 2)))
        assertEquals("elements nested more than ${SvgCheck.MAX_DEPTH} deep", SvgPicture.unsupported(nested(SvgCheck.MAX_DEPTH + 1)))
    }

    @Test fun whatMultipliesAndroidSvgsWorkGoesToHa() {
        // Patterns tile, markers repeat at every vertex, images decode at full size on every draw: none is on the list.
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10">"""
        assertEquals("a <pattern>", SvgPicture.unsupported("""$svg<defs><pattern id="p" width="0.0001" height="0.0001"><rect width="1" height="1"/></pattern></defs><rect width="10" height="10" fill="url(#p)"/></svg>"""))
        assertEquals("a <marker>", SvgPicture.unsupported("""$svg<defs><marker id="m"><path d="M0 0L1 1"/></marker></defs><path d="M0 0L5 5" marker-mid="url(#m)"/></svg>"""))
        assertEquals("a <image>", SvgPicture.unsupported("""$svg<image href="data:image/png;base64,AAAA" width="1" height="1"/></svg>"""))
        // A clip path redone for every use: a few uses pass, many don't.
        val clip = """<defs><clipPath id="c"><rect width="5" height="5"/></clipPath></defs>"""
        assertNull(SvgPicture.unsupported("$svg$clip" + """<rect clip-path="url(#c)" width="9" height="9"/>""".repeat(3) + "</svg>"))
        assertEquals("clip paths or masks used too often", SvgPicture.unsupported("$svg$clip" + """<rect clip-path="url(#c)" width="9" height="9"/>""".repeat(SvgCheck.MAX_CLIP_USES + 1) + "</svg>"))
        // CSS: its size, and its rules times the elements its cascade matches them against.
        assertEquals("more than 256 KB of CSS", SvgPicture.unsupported("$svg<style>" + ".a { fill: red; } ".repeat(16_000) + "</style></svg>"))
        assertEquals("more CSS rules times elements than Vitro draws", SvgPicture.unsupported(
            "$svg<style>" + (0 until 2_000).joinToString("") { ".c$it{fill:red}" } + "</style>" + "<rect/>".repeat(2_000) + "</svg>"))
    }

    @Test fun stylesInTheSvgNamespaceAndInCdataAreRead() {
        // <svg:style> and an s:style attribute in the SVG namespace are styles to AndroidSVG; a `</style` in CDATA isn't
        // the sheet's end.
        val ns = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:svg="http://www.w3.org/2000/svg" xmlns:s="http://www.w3.org/2000/svg" viewBox="0 0 10 10">"""
        assertEquals("a style rule on an element type with a class or state (`g.bars rect`)", SvgPicture.unsupported("""$ns<svg:style>g.bars rect { fill: red; }</svg:style></svg>"""))
        assertEquals("an attribute in another namespace", SvgPicture.unsupported("""$ns<rect s:style="height: 3px" width="1"/></svg>"""))
        assertEquals("a style rule on an element type with a class or state (`g.bars rect`)",
            SvgPicture.unsupported("""$ns<style><![CDATA[ .a { fill: red; } /* </style> */ g.bars rect { fill: grey; } ]]></style></svg>"""))
    }

    @Test fun whatTheCheckCantBeSureOfGoesToHa() {
        // Wherever the check and AndroidSVG could read a file differently, it goes to HA's frontend (#1811 review).
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" xmlns:x="urn:x" viewBox="0 0 10 10">"""
        // AndroidSVG reads all of a <style>'s text, to its end; the check, the text between elements.
        assertEquals("a <style> with elements in it", SvgPicture.unsupported("""$svg<style>.a { fill: red; }<x:b/>g.bars rect { fill: grey; }</style></svg>"""))
        // AndroidSVG reads attributes by their local name: in any namespace, a style is a style.
        for (a in listOf("""x:clip-path="url(#c)"""", """x:mask="url(#m)"""", """x:style="fill:red"""", """x:class="a"""", """x:fill="red"""",
                """xlink:title="t"""", """xml:id="a"""", """xml:base="b/""""))
            assertEquals(a, "an attribute in another namespace", SvgPicture.unsupported("""$svg<rect $a width="1" height="1"/></svg>"""))
        assertEquals("a circle's centre", "an attribute in another namespace", SvgPicture.unsupported("""$svg<circle x:cx="5" r="1"/></svg>"""))
        // Another namespace's attribute goes whatever its name; an editor's, only when AndroidSVG doesn't read that name.
        assertEquals("a name AndroidSVG doesn't read, in another namespace", "an attribute in another namespace", SvgPicture.unsupported("""$svg<rect x:label="a"/></svg>"""))
        val ink = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:inkscape="http://www.inkscape.org/namespaces/inkscape" xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#" viewBox="0 0 10 10">"""
        assertEquals("an editor's style", "an attribute in another namespace", SvgPicture.unsupported("""$ink<rect inkscape:style="fill:red"/></svg>"""))
        assertEquals("a circle's centre in an editor's namespace", "an attribute in another namespace", SvgPicture.unsupported("""$ink<circle inkscape:cx="5" r="1"/></svg>"""))
        assertEquals("RDF outside <metadata>", "an attribute in another namespace", SvgPicture.unsupported("""$ink<rect rdf:about=""/></svg>"""))
        assertNull("RDF inside <metadata>", SvgPicture.unsupported("""$ink<metadata><title rdf:about="">Plan</title></metadata><rect inkscape:label="Floor"/></svg>"""))
        // An editor's own attributes stay: Inkscape's labels and layers, sodipodi's arc on a path, xml:space.
        assertNull(SvgPicture.unsupported("""<svg xmlns="http://www.w3.org/2000/svg" xmlns:inkscape="http://www.inkscape.org/namespaces/inkscape" xmlns:sodipodi="http://sodipodi.sourceforge.net/DTD/sodipodi-0.dtd" inkscape:version="1.3" sodipodi:docname="plan.svg" viewBox="0 0 10 10"><g inkscape:label="Doors" inkscape:groupmode="layer"><path sodipodi:type="arc" sodipodi:cx="5" sodipodi:cy="5" sodipodi:rx="2" sodipodi:ry="2" sodipodi:nodetypes="cc" d="M0 0L1 1"/></g><text xml:space="preserve" xml:lang="en">Hall</text></svg>"""))
        // AndroidSVG drops a reference in text: "Living &amp; Dining" draws as "Living  Dining", and `&gt;` changes a selector.
        assertEquals("a character or entity reference in text", SvgPicture.unsupported("""$svg<text>Living &amp; Dining</text></svg>"""))
        assertEquals("a character or entity reference in text", SvgPicture.unsupported("""$svg<text>Caf&#233;</text></svg>"""))
        assertNull("in an attribute, the two agree", SvgPicture.unsupported("""$svg<rect id="a&amp;b" width="1" height="1"/></svg>"""))
        // A DOCTYPE's own declarations (an attribute's default) are the parser's to apply: none is read.
        assertEquals("a DOCTYPE with declarations", SvgPicture.unsupported("""<!DOCTYPE svg [<!ATTLIST rect style CDATA "height: 3px">]><svg xmlns="http://www.w3.org/2000/svg"><rect/></svg>"""))
        assertEquals("an element with two hrefs", SvgPicture.unsupported("""$svg<use href="#a" xlink:href="#b"/></svg>"""))
        assertEquals("an element with two hrefs", SvgPicture.unsupported("""$svg<use xlink:href="#a" href="#b"/></svg>"""))
        // AndroidSVG 1.4 never closes an <a>: what follows it inherits its transform, fill and clip (#1811 review).
        assertEquals("a <a>", SvgPicture.unsupported("""$svg<a href="#x"><rect width="1" height="1"/></a><rect id="x" width="2" height="2"/></svg>"""))
        // Text along a path: each glyph measured and placed along it.
        assertEquals("a <textPath>", SvgPicture.unsupported("""$svg<defs><path id="p" d="M0 0L9 9"/></defs><text><textPath href="#p">Hi</textPath></text></svg>"""))
    }

    @Test fun onlySimpleSelectorsAreRead() {
        // AndroidSVG matches selectors by backtracking: a type, a class (or classes), an id, or one inside another
        // (#1811 review).
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10">"""
        assertNull(SvgPicture.unsupported("$svg<style>rect { fill: red; } .a { fill: red; } .room.on { fill: red; } #t { fill: red; } .bars rect, g rect { fill: red; }</style></svg>"))
        for (s in listOf(".a .b .c", ".a > .b", ".a + .b", ".a ~ .b", "*", ".a:hover", "[fill]", "#a.b"))
            assertEquals(s, "a CSS selector other than a type, class or id, or one inside another", SvgPicture.unsupported("$svg<style>$s { fill: red; }</style></svg>"))
        assertEquals("a CSS at-rule other than @font-face", SvgPicture.unsupported("$svg<style>@media screen { .a { fill: red; } }</style></svg>"))
        assertNull("a font, which AndroidSVG skips", SvgPicture.unsupported("$svg<style>@font-face { font-family: x; src: url(data:font/woff2;base64,AA); }</style></svg>"))
    }

    @Test fun gradientsThatInheritInALoopOrTooDeepGoToHa() {
        // AndroidSVG follows a gradient's href with no end: A to B to C to B overflows its stack (#1811 review).
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10">"""
        fun g(id: String, href: String?) = "<linearGradient id=\"$id\"" + (href?.let { " href=\"#$it\"" } ?: "") + "/>"
        val reason = "gradients that inherit in a loop or more than 8 deep"
        assertEquals(reason, SvgPicture.unsupported("$svg<defs>${g("a", "b")}${g("b", "c")}${g("c", "b")}</defs><rect fill=\"url(#a)\"/></svg>"))
        assertEquals(reason, SvgPicture.unsupported("$svg<defs>" + (0 until 10).joinToString("") { g("g$it", if (it < 9) "g${it + 1}" else null) } + "</defs></svg>"))
        assertNull(SvgPicture.unsupported("$svg<defs>${g("a", "b")}${g("b", "c")}${g("c", null)}</defs><rect fill=\"url(#a)\"/></svg>"))
    }

    @Test fun aUseOfALongPathWeighsItsData() {
        // Drawing a path is its data's length: a hundred <use>s of a 30,000-character path draw as much as thirty
        // thousand rects (#1811 review).
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10">"""
        val path = "<path id=\"p\" d=\"M0 0" + " L1 1".repeat(6_000) + "\"/>"
        assertEquals("more than ${SvgPicture.MAX_USE_REACH} elements drawn by <use>", SvgPicture.unsupported("$svg<defs>$path</defs>" + "<use href=\"#p\"/>".repeat(100) + "</svg>"))
        assertNull(SvgPicture.unsupported("$svg<defs>$path</defs>" + "<use href=\"#p\"/>".repeat(10) + "</svg>"))
    }

    @Test fun everyCorpusSvgStaysNative() {
        // The corpus's SVGs carry what real exports carry (Inkscape's namespaces and editor attributes, ha-floorplan's
        // classes and uses, gradients, clips and masks): the strict check sends none of them to HA's frontend.
        val files = java.io.File("src/test/parity/fixtures/images/svg").listFiles { f -> f.name.endsWith(".svg") }.orEmpty()
        assertTrue("the corpus's SVGs: ${files.size}", files.size >= 8)
        for (f in files) assertNull(f.name, SvgPicture.unsupported(f.readText()))
    }

    @Test fun aQuotedLocalReferenceIsLocal() {
        // The optional quote backtracked: url("#g") and url('#g') read as external (CodeRabbit on #1811).
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 10 10">"""
        assertNull(SvgPicture.unsupported("""$svg<rect fill='url("#g")'/><rect fill="url('#g')"/><rect fill="url( '#g' )"/></svg>"""))
        assertNull(SvgPicture.unsupported("""$svg<use xlink:href=" #a"/><rect fill='url("data:image/png;base64,AA")'/></svg>"""))
        assertEquals("an external reference", SvgPicture.unsupported("""$svg<rect fill='url("other.svg#g")'/></svg>"""))
        assertEquals("an external reference", SvgPicture.unsupported("""$svg<use href=" https://example.com/a.svg#x"/></svg>"""))
    }

    @Test fun geometryInAStyleAttributeIsNamedToo() {
        // No <style> element: an inline style="height:36px" is CSS geometry all the same (CodeRabbit on #1811).
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10">"""
        assertEquals("geometry set in CSS", SvgPicture.unsupported("""$svg<rect style="fill: red; height:36px" width="2"/></svg>"""))
        assertEquals("geometry set in CSS", SvgPicture.unsupported("""$svg<circle style='r: 4'/></svg>"""))
        assertNull("colours and strokes", SvgPicture.unsupported("""$svg<rect style="fill:red;stroke-width:2;font-size:3px" width="2" height="2"/></svg>"""))
        assertNull("the root's own style sizes the img, which the img ignores", SvgPicture.unsupported(
            """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10" style="width:100%;height:auto;background:#fff"><rect width="2" height="2"/></svg>"""))
    }

    @Test fun whatItDrawsIsntNamed() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 10 10">"""
        assertNull("classes, compound classes, ids", SvgPicture.unsupported("""$svg<style>.room.on { fill: red; } #terrace { fill: url(#hatch); } .wall { stroke-width: 6; }</style></svg>"""))
        assertNull("a sheet in CDATA with a comment", SvgPicture.unsupported("""$svg<style><![CDATA[ /* rooms */ .room { fill: red; stroke-width: 2px; } ]]></style></svg>"""))
        assertNull("local references", SvgPicture.unsupported("""$svg<use xlink:href="#a"/><rect fill="url(#g)"/></svg>"""))
        assertNull("a namespace URL is no reference", SvgPicture.unsupported("""<svg xmlns="http://www.w3.org/2000/svg" xmlns:inkscape="http://www.inkscape.org/namespaces/inkscape"><rect/></svg>"""))
        assertNull("filter: none", SvgPicture.unsupported("""$svg<style>.a { filter: none; }</style></svg>"""))
        assertNull("a type alone", SvgPicture.unsupported("""$svg<style>rect { fill: grey; } .bars rect { fill: red; }</style></svg>"""))
        assertNull("an Illustrator export", SvgPicture.unsupported("""<?xml version="1.0" encoding="utf-8"?><!-- Generator: Adobe Illustrator 27.0.0 --><svg version="1.1" id="Layer_1" xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" x="0px" y="0px" viewBox="0 0 100 100" style="enable-background:new 0 0 100 100;" xml:space="preserve"><style type="text/css">.st0{fill:#FFFFFF;} .st1{fill:none;stroke:#000000;stroke-miterlimit:10;}</style><rect class="st0" width="100" height="100"/><path class="st1" d="M10 10L90 90"/></svg>"""))
    }

    @Test fun aLongRuleBodyIsScannedInLinearTime() {
        // A draw.io-style export's font in a data: URL inside an @font-face rule: 150 KB of one rule body. The selectors
        // were found with a regex that went quadratic inside it (80 KB took 12 s on this host's JVM: 150 KB, about 40 s;
        // minutes on the A133). Timed here, not with @Test(timeout), which Robolectric's runner doesn't enforce.
        val started = System.nanoTime()
        val font = "A".repeat(150_000)
        val sheet = "@font-face { font-family: x; src: url(data:font/woff2;base64,$font) format('woff2'); } .room { fill: red; }"
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><style>$sheet</style></svg>"""
        assertNull(SvgPicture.unsupported(svg))
        assertEquals("the rules after it are still read", "a style rule on an element type with a class or state (`g.bars rect`)",
            SvgPicture.unsupported(svg.replace(".room { fill: red; }", ".room { fill: red; } g.bars rect { fill: grey; }")))
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("both scans took $ms ms: linear is milliseconds, the quadratic regex tens of seconds", ms < 8_000)
    }

    @Test fun anEntityDeclarationGoesToHaWhateverItHolds() {
        // AndroidSVG expands internal entities with the platform's parser, whose Expat (Android 6, 10) has no limit:
        // a file under 1 KB of nested entities runs the app out of memory, and entity text can hide markup from the scan.
        assertEquals("an entity declaration", SvgPicture.unsupported(
            """<?xml version="1.0"?><!DOCTYPE svg [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "&a;&a;&a;">]><svg xmlns="http://www.w3.org/2000/svg">&b;</svg>"""))
        assertNull("a DOCTYPE with no entity (an SVG 1.1 export) is drawn",
            SvgPicture.unsupported("""<!DOCTYPE svg PUBLIC "-//W3C//DTD SVG 1.1//EN" "http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd"><svg xmlns="http://www.w3.org/2000/svg"/>"""))
    }

    @Test fun anSvgWithNoSizeTakesTheImgsDefaultObjectSize() {
        // No width, height or viewBox: the img's 300 x 150 (CSS's default object size), scaled to the picture. Its
        // content in user units lands where the img puts it: a rect at (150,75)-(300,150) fills the bottom-right quarter.
        val quarter = """<rect x="150" y="75" width="150" height="75" fill="#ff0000"/>"""
        val none = draw("""<svg xmlns="http://www.w3.org/2000/svg">$quarter</svg>""", maxDim = 600)
        assertEquals(600, none.width)
        assertEquals(300, none.height)
        assertEquals("the bottom-right corner", "#FF0000", rgb(none.getPixel(590, 290)))
        assertEquals("the quarter's top-left", "#FF0000", rgb(none.getPixel(305, 155)))
        assertEquals("nothing above it", 0, Color.alpha(none.getPixel(305, 140)))
        // A width alone: the img's default height, 150.
        val wide = draw("""<svg xmlns="http://www.w3.org/2000/svg" width="200"><rect x="100" y="75" width="100" height="75" fill="#ff0000"/></svg>""", maxDim = 400)
        assertEquals(300, wide.height)
        assertEquals("#FF0000", rgb(wide.getPixel(395, 295)))
        assertEquals(0, Color.alpha(wide.getPixel(195, 140)))
    }

    @Test fun anSvgIsKnownByItsMarkupNotItsName() {
        assertTrue("a namespaced root", SvgPicture.looksLikeSvg("""<svg:svg xmlns:svg="http://www.w3.org/2000/svg"/>""".toByteArray()))
        assertTrue("declared by its type", SvgPicture.declaredSvg("/local/pic", "image/svg+xml; charset=utf-8"))
        assertTrue("declared by its name", SvgPicture.declaredSvg("/local/Plan.SVG?v=2", null))
        assertFalse(SvgPicture.declaredSvg("/local/plan.png?from=a.svg", "image/png"))
        assertTrue(SvgPicture.looksLikeSvg("""<?xml version="1.0"?><!-- Inkscape --><!DOCTYPE svg><svg xmlns="http://www.w3.org/2000/svg"/>""".toByteArray()))
        assertTrue(SvgPicture.looksLikeSvg("<SVG>".toByteArray()))
        assertFalse(SvgPicture.looksLikeSvg("<svgish/>".toByteArray()))
        assertFalse("a png", SvgPicture.looksLikeSvg(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())))
        assertNull("not one AndroidSVG reads", "<svg><g></svg>".toByteArray().let { SvgPicture.render(it, it.size, 100) })
        assertNotNull("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 1 1\"/>".toByteArray().let { SvgPicture.render(it, it.size, 100) })
    }
}
