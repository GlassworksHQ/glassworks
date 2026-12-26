/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.DataImages
import dev.glassworks.engine.vitro.compat.NativeOptions
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The strict rule's `dataImage` spec (#1603): a `data:` picture stays native when Vitro draws it exactly, a raster
 * that decodes within the size cap or an SVG made only of what MdSvg draws, HA's generated person initials among them.
 * Anything else still falls back. `native-options-cases.json` holds the routes the site's checker must agree with.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DataImagesTest {
    private val spec: JSONObject = NativeOptions.schema.getJSONObject("defs").getJSONObject("imageUrl").getJSONObject("dataImage")

    /** HA's initials picture, as generate-lovelace-config.ts builds it (OriginalStatesStrategy's port). */
    private fun initials(text: String = "SL", background: String = "%23a7d8f6", foreground: String = "%23212121") =
        "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 50 50' width='50' height='50' " +
            "style='background-color:$background'%3E%3Cg%3E%3Ctext font-family='roboto' x='50%25' y='50%25' " +
            "text-anchor='middle' stroke='$foreground' font-size='1.3em' dy='.3em'%3E$text%3C/text%3E%3C/g%3E%3C/svg%3E"

    private fun svg(body: String, root: String = "xmlns='http://www.w3.org/2000/svg' viewBox='0 0 10 10'") =
        "data:image/svg+xml," + "<svg $root>$body</svg>".replace("<", "%3C").replace(">", "%3E").replace("#", "%23")

    private fun problem(uri: String) = DataImages.problem(uri, spec)

    private fun picture(uri: String) = NativeOptions.cardReasons("picture", JSONObject().put("type", "picture").put("image", uri))

    @Test
    fun theScannerCannotSkipPastAMalformedTagToTheNextGoodOne() {
        val svgSpec = spec.getJSONObject("svg")
        val root = "<svg xmlns='http://www.w3.org/2000/svg'>"
        val next = "<rect width='1' height='1'/></svg>"
        for (bad in listOf("<", "<g", "<g x=>", "<!-- -->", "<![CDATA[<g/>]]>", "<g id='")) {
            assertEquals(bad, "malformed SVG", DataImages.svgProblem(root + bad + next, svgSpec))
        }
        assertEquals("malformed SVG", DataImages.svgProblem(root + next.dropLast(1), svgSpec))
        assertEquals("SVG value of `id`", DataImages.svgProblem(root + "<g id='a>b'/>" + next, svgSpec))
        val text = "<text font-family='Roboto'>A &amp; B &#62; C</text>"
        assertNull(DataImages.svgProblem("<?xml version='1.0'?>\n" + root + text + next, svgSpec))
        assertEquals("malformed SVG", DataImages.svgProblem("<g/><?xml version='1.0'?>" + root + next, svgSpec))
        assertEquals("malformed SVG", DataImages.svgProblem(root + text.replace("&amp;", "&") + next, svgSpec))
    }

    @Test
    fun longAttributeListsStillReportTheFirstProblem() {
        val attributes = " x='1'".repeat(10_000)
        val tag = "<rect unknown='1'$attributes/>"
        assertEquals("SVG attribute `unknown`", problem(svg("<g/>$tag")))
        assertEquals("malformed SVG", problem(svg("<g x=>$tag")))
        assertEquals("malformed SVG", problem("data:image/svg+xml,<?xml$attributes?><svg x=>"))
    }

    @Test
    fun haInitialsAreDrawnNatively() {
        assertNull(problem(initials()))
        assertNull("one initial", problem(initials("S")))
        assertNull("a theme's rgb() colors", problem(initials(background = "rgb(3%2C%20169%2C%20244)", foreground = "rgba(0%2C0%2C0%2C0.87)")))
        assertNull("no background color in the theme", problem(initials(background = "")))
        assertNull("an initial that needs escaping", problem(initials("%26amp%3B")))
        assertEquals(emptyList<String>(), NativeOptions.cardReasons("picture-entity", JSONObject().put("type", "picture-entity").put("entity", "person.sam").put("image", initials())))
    }

    @Test
    fun rastersThatDecodeAreDrawnAndOthersFallBack() {
        val png = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFBQIAX8jx0gAAAABJRU5ErkJggg=="
        assertEquals(emptyList<String>(), picture(png))
        assertNull("jpeg, case-insensitive", problem("DATA:image/JPEG;base64,/9j/4AAQ"))
        assertNull("webp", problem("data:image/webp;base64,UklGRg=="))
        assertNull("gif", problem("data:image/gif;base64,R0lGODlhAQABAAAAACw="))
        assertEquals("not base64", problem("data:image/png,%89PNG"))
        assertEquals("base64 that doesn't decode", problem("data:image/png;base64,iVBOR*w0K"))
        assertEquals("base64 that doesn't decode", problem("data:image/png;base64,iVBORw0KG"))
        assertEquals("not an image Vitro draws", problem("data:image/bmp;base64,Qk0="))
        assertEquals("not an image Vitro draws", problem("data:text/html,%3Cb%3Ehi"))
        assertEquals("not an image Vitro draws", problem("data:image/png"))
    }

    @Test
    fun anOversizedDataImageFallsBack() {
        val head = "data:image/png;base64,"
        val max = spec.getInt("maxChars")
        assertEquals("the engine reads what the rule claims", max, dev.glassworks.engine.vitro.ui.DataImageLoader.MAX_DATA_IMAGE_CHARS)
        val atCap = head + "A".repeat((max - head.length) / 4 * 4)
        assertNull("at the cap", problem(atCap))
        val over = head + "A".repeat((max - head.length) / 4 * 4 + 4)
        assertEquals("too large", problem(over))
        val reasons = picture(over)
        assertEquals(1, reasons.size)
        assertTrue(reasons.single(), reasons.single().startsWith("`picture` `image` (too large) isn't drawn natively"))
        assertNull("and the engine doesn't read it", dev.glassworks.engine.vitro.ui.DataImageLoader.decode(over, false))
    }

    @Test
    fun anSvgWithAnythingMdSvgDoesNotDrawFallsBack() {
        assertNull(problem(svg("<circle cx='5' cy='5' r='4' fill='red' stroke='#000' stroke-width='0.5'/>")))
        assertNull("groups, paths and text in Roboto", problem(svg("<g transform='translate(1 1)' opacity='.5'><path d='M0 0L5 5Z'/><text font-family='Roboto, sans-serif' font-size='4' x='1' y='5'>A &amp; B</text></g>")))
        assertNull("an XML prolog", problem("data:image/svg+xml,%3C?xml version='1.0' encoding='UTF-8'?%3E%3Csvg xmlns='http://www.w3.org/2000/svg'/%3E"))
        mapOf(
            "<filter id='b'/>" to "SVG element `filter`",
            "<style>circle{fill:red}</style>" to "SVG element `style`",
            "<image href='x.png'/>" to "SVG element `image`",
            "<defs><rect width='1' height='1'/></defs>" to "SVG element `defs`",
            "<svg xmlns='http://www.w3.org/2000/svg'/>" to "SVG element `svg`",
            "<text font-family='roboto'>a<tspan>b</tspan></text>" to "SVG element inside text or a shape: `tspan`",
            "<rect width='1' height='1' fill='url(#g)'/>" to "SVG value of `fill`",
            "<rect width='1' height='1' fill-rule='evenodd'/>" to "SVG attribute `fill-rule`",
            "<rect width='50%' height='1'/>" to "SVG value of `width`",
            "<rect width='1' height='1' style='width:2px'/>" to "SVG style property `width`",
            "<rect width='1' height='1' style='fill:red !important'/>" to "SVG value of `fill`",
            "<text x='1' y='1'>a</text>" to "SVG text without a font-family",
            "<text font-family='serif'>a</text>" to "SVG value of `font-family`",
            "<text font-family='roboto' dominant-baseline='middle'>a</text>" to "SVG attribute `dominant-baseline`",
            "<text font-family='roboto'>&nbsp;</text>" to "malformed SVG",
            "<rect width='1' width='2'/>" to "malformed SVG",
            "<g><rect width='1' height='1'/>" to "malformed SVG",
            "<!-- a comment -->" to "malformed SVG",
            "stray text" to "malformed SVG",
            "<g stroke='black' stroke-dasharray='2 2'><text font-family='roboto' y='5'>HI</text></g>" to "SVG text with a dashed stroke",
        ).forEach { (body, expected) -> assertEquals(body, expected, problem(svg(body))) }
        assertNull("a dash pattern a group turns off again", problem(svg("<g stroke-dasharray='2 2'><g stroke-dasharray='none'><text font-family='roboto' y='5'>H</text></g></g>")))
        assertEquals("a zero width: the browser draws nothing", "SVG value of `width`", problem(svg("", root = "xmlns='http://www.w3.org/2000/svg' viewBox='0 0 50 50' width='0' height='50'")))
        assertEquals("a zero height", "SVG value of `height`", problem(svg("", root = "xmlns='http://www.w3.org/2000/svg' viewBox='0 0 50 50' width='50' height='0.0px'")))
        assertNull("a small one", problem(svg("", root = "xmlns='http://www.w3.org/2000/svg' viewBox='0 0 50 50' width='0.5' height='10'")))
        assertEquals("no namespace: the browser draws nothing", "SVG attribute missing: `xmlns`", problem(svg("", root = "viewBox='0 0 1 1'")))
        assertEquals("a second root", "malformed SVG", problem(svg("") + "%3Csvg/%3E"))
        // The URL parser's rules: a raw `#` starts the fragment, which cuts the SVG short; tabs and newlines go.
        assertNull("a fragment after the SVG", problem(svg("<circle cx='5' cy='5' r='4'/>") + "#view"))
        assertEquals("a raw # in a color", "malformed SVG", problem("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg'%3E%3Ccircle r='4' fill='#f00'/%3E%3C/svg%3E"))
        assertNull("a newline inside a value", problem("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/20\n00/svg'/%3E"))
        assertEquals("a newline between names joins them", "malformed SVG", problem("data:image/svg+xml,%3Csvg\nxmlns='http://www.w3.org/2000/svg'/%3E"))
        // A reason never quotes the image's own text.
        assertEquals("an SVG element", problem(svg("<secret-thing-that-is-much-too-long-to-name/>")))
    }

    @Test
    fun anAwayPersonsPictureKeepsItsColors() {
        // hui-image's STATES_OFF in both pinned frontends is ["closed", "locked", "off"]: the original-states parity
        // case's away person, initials and all, isn't greyed in HA, so it isn't in Vitro.
        assertEquals(setOf("closed", "locked", "off"), dev.glassworks.engine.vitro.cards.PictureCardView.STATES_OFF)
    }

    @Test
    fun forgivingBase64AsTheBrowserReadsIt() {
        assertArrayEquals("hi".toByteArray(), DataImages.decodeBase64("aGk="))
        assertArrayEquals("unpadded", "hi".toByteArray(), DataImages.decodeBase64("aGk"))
        assertNull("a length of 1 mod 4", DataImages.decodeBase64("aGkxa"))
        assertNull("padding inside", DataImages.decodeBase64("aG=k"))
        assertNull("whitespace (the browser drops it; Vitro falls back)", DataImages.decodeBase64("aG k"))
        assertNotNull(DataImages.decodeBase64(""))
        assertEquals("a %2B is a byte, a + stays", "a+b+c", DataImages.percentDecode("a+b%2Bc"))
        assertEquals("not hex", "%+1%zz", DataImages.percentDecode("%+1%zz"))
    }
}
