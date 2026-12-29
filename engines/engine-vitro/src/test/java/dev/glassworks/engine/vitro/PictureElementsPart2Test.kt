/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.util.Base64
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.cards.PictureImageElement
import dev.glassworks.engine.vitro.cards.PictureServiceButton
import dev.glassworks.engine.vitro.cards.PictureStateBadge
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.fonts.WebFonts
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.testing.RepoFiles
import dev.glassworks.web.HaPageData
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executor
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/** Tests for picture-elements Part 2 Group 1: card `title`, `image-rendering`, and `font-family` (#3994). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PictureElementsPart2Test {
    @get:Rule val pictures = PictureLoads(awaitPictures = true)

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val dp get() = activity.resources.displayMetrics.density
    private val base = "http://homeassistant.local:8123"
    private val pacificoFile = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/fixtures/fonts/pacifico.ttf")
    private val served = HashMap<String, ByteArray>()
    private val queued = ArrayList<Runnable>()
    private val posted = ArrayList<Runnable>()
    private lateinit var cache: File

    private val realFetcher = WebFonts.fetcher
    private val realExecutor = WebFonts.executor
    private val realCheckExecutor = WebFonts.checkExecutor
    private val realPost = WebFonts.postToMain

    @Before
    fun setUp() {
        cache = Files.createTempDirectory("vitro-pe-fonts").toFile()
        served.clear()
        queued.clear()
        posted.clear()
        WebFonts.reset()
        WebFonts.fetcher = WebFonts.Fetcher { url, max, _ ->
            served[url]?.takeIf { it.size <= max }?.let { WebFonts.Fetched(it, url) }
        }
        WebFonts.executor = Executor { queued += it }
        WebFonts.checkExecutor = Executor { }
        WebFonts.postToMain = { posted += it }
        VitroFonts.family = VitroFonts.HA_DEFAULT
        store.putLocal(EntityState("sensor.t", "21", mapOf("unit_of_measurement" to "°C", "friendly_name" to "Temp")))
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp")))
    }

    @After
    fun tearDown() {
        drainFonts()
        WebFonts.reset()
        WebFonts.fetcher = realFetcher
        WebFonts.executor = realExecutor
        WebFonts.checkExecutor = realCheckExecutor
        WebFonts.postToMain = realPost
        VitroFonts.family = VitroFonts.HA_DEFAULT
        File(HaPageData.cacheDir(activity), "vitro-fonts").deleteRecursively()
        cache.deleteRecursively()
    }

    private fun drainFonts() {
        var guard = 0
        while (queued.isNotEmpty() || posted.isNotEmpty()) {
            check(++guard < 200) { "font loader did not settle" }
            queued.toList().also { queued.clear() }.forEach { it.run() }
            posted.toList().also { posted.clear() }.forEach { it.run() }
        }
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun waitUntil(label: String, timeoutMs: Long = 10_000L, cond: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            idleMainLooper()
            if (cond()) return
            Thread.sleep(5)
        }
        idleMainLooper()
        assertTrue("$label timed out after ${timeoutMs}ms", cond())
    }

    private fun pngDataUri(w: Int, h: Int): String {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) for (x in 0 until w) bmp.setPixel(x, y, if ((x + y) % 2 == 0) Color.RED else Color.BLUE)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun buildCard(json: String, widthPx: Int = 480, themeVars: Map<String, String> = emptyMap()): PictureElementsCardView {
        val theme = testTheme().let { it.copy(vars = it.vars + themeVars) }
        val card = PictureElementsCardView(testContext(activity, store, theme = theme), LovelaceParser.parseCard(JSONObject(json)))
        activity.setContentView(card)
        card.measure(MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        idleMainLooper()
        card.measure(MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        return card
    }

    @Test
    fun titleRendersHaCardHeaderReportsExactHeightAndKeepsMasonrySize4() {
        val json = """{
            "type": "picture-elements",
            "title": "Floorplan",
            "image": "${pngDataUri(20, 10)}",
            "aspect_ratio": "2:1",
            "elements": [{"type": "state-label", "entity": "sensor.t", "style": {"left": "50%", "top": "50%"}}]
        }"""
        val parsed = LovelaceParser.parseCard(JSONObject(json))
        assertNull("picture-elements with title is native", WebFallback.cardReason(parsed))
        assertEquals("masonry cardSize stays 4 with title (hui-picture-elements-card.ts)", 4.0, dev.glassworks.engine.vitro.model.HaCardSize.of(parsed), 0.0)

        val card = buildCard(json, widthPx = 480)
        val titleTv = all(card).filterIsInstance<TextView>().firstOrNull { it.text.toString() == "Floorplan" }
        assertNotNull("title header renders 'Floorplan'", titleTv)
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" }
        assertTrue("header sits above floorplan (title.bottom=${titleTv!!.bottom}, floor.top=${floor.top})", floor.top > 0)

        // Exact height at hdpi (1.5x): haCardHeader is 44*1.5 + 28.8*1.5 = 109.2 px (fractional, not whole 109).
        val exact = ExactHeight.of(card, card.measuredHeight)
        assertFalse("titled picture-elements reports exact height (haCardHeader's fractional line)", exact.isNaN())
        val expectedHeader = (20f + 24f + 24f * 1.2f) * dp
        val expectedTotal = expectedHeader + floor.measuredHeight + card.paddingTop + card.paddingBottom
        assertEquals("exact height matches haCardHeader exact + floorplan + card borders", expectedTotal.toDouble(), exact, 0.05)

        // Also check when an enclosing grid gives an exact fractional width.
        val exactW = 480.4f
        val lp = dev.glassworks.engine.vitro.ui.CarrierParams(card.layoutParams)
        lp.exactWidthPx = exactW
        lp.widthKnown = true
        card.layoutParams = lp
        card.measure(MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val expectedFractional = expectedHeader + (exactW - card.paddingLeft - card.paddingRight) * 0.5f + card.paddingTop + card.paddingBottom
        assertEquals("exact height uses exact card width too", expectedFractional.toDouble(), ExactHeight.of(card, card.measuredHeight), 0.05)

        // Drawing a tall image with a wider aspect_ratio must not let CENTER_CROP spill over the header.
        val tallCard = buildCard(
            """{
                "type": "picture-elements",
                "title": "Floorplan",
                "image": "${pngDataUri(20, 20)}",
                "aspect_ratio": "16:9",
                "elements": []
            }""",
            widthPx = 480,
        )
        val tallFloor = all(tallCard).first { it.javaClass.simpleName == "FloorplanLayout" }
        val tallBg = all(tallFloor).filterIsInstance<ImageView>().first()
        waitUntil("tallCard background image loads") { tallBg.drawable is BitmapDrawable }
        val bmp = Bitmap.createBitmap(tallCard.measuredWidth, tallCard.measuredHeight, Bitmap.Config.ARGB_8888)
        tallCard.draw(android.graphics.Canvas(bmp))
        val floorSample = bmp.getPixel(tallCard.measuredWidth / 2, tallFloor.top + tallFloor.height / 2)
        assertTrue("floorplan draws the checkerboard image", Color.red(floorSample) > 80 || Color.blue(floorSample) > 80)
        val headerSample = bmp.getPixel(tallCard.measuredWidth / 2, tallFloor.top / 2)
        assertNotEquals("CENTER_CROP floorplan image must not paint over the card header", Color.RED, headerSample)
        assertNotEquals("CENTER_CROP floorplan image must not paint over the card header", Color.BLUE, headerSample)
    }

    @Test
    fun titleInFixedRowsSectionsAndPanelViewKeepsHeaderAndNaturalFloorplan() {
        val img = pngDataUri(20, 10)
        // Sections view: short fixed rows (rows=2 -> 120 CSS px) clips the bottom of the floorplan while keeping the
        // full header; tall fixed rows (rows=7 -> 440 CSS px) stretches ha-card while header and floorplan keep natural height.
        val sectionsView = VitroView(activity, store, 0).apply {
            useTestSession(haBase = base)
            resourcesList = emptyList()
            hideHeader = true
        }
        activity.setContentView(sectionsView)
        sectionsView.setDashboard(
            LovelaceParser.parseDashboard(
                JSONObject(
                    """{
                        "views": [{
                            "type": "sections",
                            "max_columns": 1,
                            "sections": [{
                                "type": "grid",
                                "cards": [
                                    {"type": "picture-elements", "title": "Short slot", "image": "$img", "aspect_ratio": "16:9", "grid_options": {"columns": 12, "rows": 2}, "elements": []},
                                    {"type": "picture-elements", "title": "Tall slot", "image": "$img", "aspect_ratio": "2:1", "grid_options": {"columns": 12, "rows": 7}, "elements": []}
                                ]
                            }]
                        }]
                    }""",
                ),
            ),
            null,
        )
        val viewW = (532f * dp).toInt()
        val viewH = (900f * dp).toInt()
        sectionsView.measure(MeasureSpec.makeMeasureSpec(viewW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(viewH, MeasureSpec.EXACTLY))
        sectionsView.layout(0, 0, viewW, viewH)
        idleMainLooper()
        sectionsView.measure(MeasureSpec.makeMeasureSpec(viewW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(viewH, MeasureSpec.EXACTLY))
        sectionsView.layout(0, 0, viewW, viewH)

        val cards = all(sectionsView).filterIsInstance<PictureElementsCardView>()
        assertEquals(2, cards.size)
        val shortCard = cards[0]
        val tallCard = cards[1]
        val shortHeader = all(shortCard).filterIsInstance<TextView>().single { it.text.toString() == "Short slot" }
        val shortFloor = all(shortCard).first { it.javaClass.simpleName == "FloorplanLayout" }
        val tallHeader = all(tallCard).filterIsInstance<TextView>().single { it.text.toString() == "Tall slot" }
        val tallFloor = all(tallCard).first { it.javaClass.simpleName == "FloorplanLayout" }

        assertEquals("short fixed-rows card takes the 2-row slot height", (120f * dp).toInt(), shortCard.height)
        assertEquals("header keeps its full natural height in a short slot", tallHeader.height, shortHeader.height)
        val expectedShortFloor = Math.round(shortFloor.width * 9f / 16f)
        assertEquals("floorplan keeps its natural 16:9 height (clipped by ha-card)", expectedShortFloor, shortFloor.height)
        assertTrue("floorplan extends past short card bottom and is clipped by ha-card", shortFloor.bottom > shortCard.height)

        assertEquals("tall fixed-rows card stretches to the 7-row slot height", (440f * dp).toInt(), tallCard.height)
        val expectedTallFloor = Math.round(tallFloor.width * 0.5f)
        assertEquals("floorplan keeps its natural 2:1 height inside tall slot", expectedTallFloor, tallFloor.height)
        assertTrue("tall card surface extends below natural floorplan", tallCard.height > tallHeader.height + tallFloor.height + 50)

        // Panel view: tall viewport stretches ha-card to full viewport height while header + 4:1 floorplan stay natural;
        // short viewport lets ha-card grow to full natural height (header + 16:9 floorplan) inside the panel scroller.
        fun buildPanel(aspect: String, vpW: Int, vpH: Int): PictureElementsCardView {
            val pv = VitroView(activity, store, 0).apply {
                useTestSession(haBase = base)
                resourcesList = emptyList()
                hideHeader = true
            }
            activity.setContentView(pv)
            pv.setDashboard(
                LovelaceParser.parseDashboard(
                    JSONObject("""{"views":[{"type":"panel","cards":[{"type":"picture-elements","title":"Panel","image":"$img","aspect_ratio":"$aspect","elements":[]}]}]}"""),
                ),
                null,
            )
            pv.measure(MeasureSpec.makeMeasureSpec(vpW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(vpH, MeasureSpec.EXACTLY))
            pv.layout(0, 0, vpW, vpH)
            idleMainLooper()
            pv.measure(MeasureSpec.makeMeasureSpec(vpW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(vpH, MeasureSpec.EXACTLY))
            pv.layout(0, 0, vpW, vpH)
            return all(pv).filterIsInstance<PictureElementsCardView>().single()
        }

        val panelW = (960f * dp).toInt()
        val panelH = (480f * dp).toInt()
        val tallPanel = buildPanel("4:1", panelW, panelH)
        val tallPanelFloor = all(tallPanel).first { it.javaClass.simpleName == "FloorplanLayout" }
        assertEquals("tall panel view stretches ha-card to viewport height", panelH, tallPanel.height)
        assertEquals("tall panel view keeps natural 4:1 floorplan height", Math.round(tallPanelFloor.width * 0.25f), tallPanelFloor.height)

        val shortPanel = buildPanel("16:9", panelW, panelH)
        val shortPanelHeader = all(shortPanel).filterIsInstance<TextView>().single { it.text.toString() == "Panel" }
        val shortPanelFloor = all(shortPanel).first { it.javaClass.simpleName == "FloorplanLayout" }
        assertEquals("short panel view keeps natural 16:9 floorplan height", Math.round(shortPanelFloor.width * 9f / 16f), shortPanelFloor.height)
        assertTrue("short panel view grows past viewport so the panel scrolls", shortPanel.height >= shortPanelHeader.height + shortPanelFloor.height)
    }

    @Test
    fun imageRenderingPixelatedAndCrispEdgesDisableBitmapFiltering() {
        val sprite = pngDataUri(4, 4)
        for (mode in listOf("auto", "smooth", "crisp-edges", "pixelated")) {
            val c = LovelaceParser.parseCard(JSONObject("""{"type":"picture-elements","image":"$sprite","elements":[{"type":"image","image":"$sprite","style":{"left":"20%","top":"20%","width":"40px","image-rendering":"$mode"}}]}"""))
            assertNull("image-rendering: $mode is native", WebFallback.cardReason(c))
        }
        for (bad in listOf("bogus", "var(--r)", "-webkit-optimize-contrast")) {
            val c = LovelaceParser.parseCard(JSONObject("""{"type":"picture-elements","image":"$sprite","elements":[{"type":"image","image":"$sprite","style":{"left":"20%","top":"20%","width":"40px","image-rendering":"$bad"}}]}"""))
            assertNotNull("unsupported image-rendering: $bad stays on HA's page", WebFallback.cardReason(c))
        }

        val card = buildCard(
            """{
                "type": "picture-elements",
                "image": "$sprite",
                "aspect_ratio": "2:1",
                "elements": [
                    {"type": "image", "image": "$sprite", "style": {"left": "15%", "top": "50%", "width": "40px", "image-rendering": "pixelated"}},
                    {"type": "image", "image": "$sprite", "filter": "brightness(1.1) contrast(1.1)", "style": {"left": "40%", "top": "50%", "width": "40px", "image-rendering": "crisp-edges"}},
                    {"type": "image", "image": "$sprite", "style": {"left": "65%", "top": "50%", "width": "40px", "image-rendering": "auto"}},
                    {"type": "image", "image": "$sprite", "style": {"left": "85%", "top": "50%", "width": "40px"}}
                ]
            }""",
        )
        val imgs = all(card).filterIsInstance<PictureImageElement>()
        assertEquals(4, imgs.size)
        val views = imgs.map { all(it).filterIsInstance<ImageView>().first() }
        // DataImageLoader decodes data: PNGs asynchronously on ImagePool and posts back to main.
        waitUntil("all 4 image-rendering elements load") { views.all { it.drawable is BitmapDrawable } }
        fun isFiltered(iv: ImageView): Boolean = (iv.drawable as BitmapDrawable).paint.isFilterBitmap
        assertFalse("pixelated disables bilinear bitmap filtering", isFiltered(views[0]))
        assertFalse("crisp-edges keeps bitmap filtering off even with multi-step CSS filter", isFiltered(views[1]))
        assertTrue("auto keeps bilinear bitmap filtering on", isFiltered(views[2]))
        assertTrue("default keeps bilinear bitmap filtering on", isFiltered(views[3]))
    }

    @Test
    fun stateBadgeWithMonospaceUsesDroidSansMonoNormalLineAndSnapsFromTitleOrigin() {
        // DroidSansMono shares Roboto's hhea (1900/-500) but has a shorter OS/2 typo line (2191/2048 vs 2701/2048):
        // at 12.6 CSS px * 1.5 = 18.9 px, its normal line is 23 px (above 18) instead of Roboto's 25 px (above 19),
        // making a 1-line named badge 127 px tall instead of 129 px so the ring and value sit where GeckoView puts them.
        store.putLocal(EntityState("sensor.ink", "74", mapOf("friendly_name" to "Ink", "unit_of_measurement" to "%")))
        val img = pngDataUri(20, 10)
        val card = buildCard(
            """{
                "type": "picture-elements",
                "title": "Floorplan",
                "image": "$img",
                "aspect_ratio": "16:9",
                "elements": [
                    {"type": "state-badge", "entity": "sensor.ink", "name": "Ink", "style": {"left": "30%", "top": "52%"}},
                    {"type": "state-badge", "entity": "sensor.ink", "name": "Ink", "style": {"left": "74%", "top": "52%", "font-family": "monospace"}}
                ]
            }""",
            widthPx = 747,
        )
        val badges = all(card).filterIsInstance<PictureStateBadge>()
        assertEquals(2, badges.size)
        val (roboto, mono) = badges
        // Normal Roboto badge keeps its 129 px height (25 px normal line for 12.6 px at 1.5x).
        assertEquals("default Roboto badge height unchanged at 1.5x", 129, roboto.measuredHeight)
        // Monospace badge uses DroidSansMono's 23 px normal line -> 127 px total height (2 px shorter than Roboto).
        assertEquals("monospace badge uses DroidSansMono 23 px normal line at 1.5x", 127, mono.measuredHeight)
        // Centered at top: 52% under haCardHeader (109.2 px -> originFractionY = +0.2): monospace sits 1 px lower than Roboto.
        assertEquals("monospace badge top sits 1 px lower than Roboto's", roboto.top + 1, mono.top)
        // Both badges' drawn title ("Ink") sit at the same card y because mono's +1 px top offset cancels its -1 px above.
        val robotoTitleTop = roboto.top + roboto.drawnTexts().single().top
        val monoTitleTop = mono.top + mono.drawnTexts().single().top
        assertEquals("monospace title keeps exact baseline alignment with Roboto", robotoTitleTop, monoTitleTop)
    }

    @Test
    fun fontFamilyCoversCustomFallbackBadgesButtonsAndLateWebFontArrival() {
        for (elJson in listOf(
            """{"type":"state-label","entity":"sensor.t","style":{"left":"50%","top":"50%","font-family":"segment7"}}""",
            """{"type":"state-label","entity":"sensor.t","style":{"left":"50%","top":"50%","font-family":"Assistant, sans-serif"}}""",
            """{"type":"state-label","entity":"sensor.t","style":{"left":"50%","top":"50%","font-family":"cursive"}}""",
            """{"type":"state-label","entity":"sensor.t","style":{"left":"50%","top":"50%","font-family":"inherit"}}""",
            """{"type":"state-badge","entity":"sensor.t","style":{"left":"50%","top":"50%","font-family":"'My Font', monospace"}}""",
            """{"type":"service-button","title":"Go","action":"light.toggle","style":{"left":"50%","top":"50%","font-family":"monospace"}}""",
        )) {
            val c = LovelaceParser.parseCard(JSONObject("""{"type":"picture-elements","image":"/x.png","elements":[$elJson]}"""))
            assertNull("$elJson is native", WebFallback.cardReason(c))
        }
        for (bad in listOf("var(--f)", "Arial !important", "initial", "unset", "", ", sans-serif", "Arial, ")) {
            val c = LovelaceParser.parseCard(JSONObject("""{"type":"picture-elements","image":"/x.png","elements":[{"type":"state-label","entity":"sensor.t","style":{"left":"50%","top":"50%","font-family":"$bad"}}]}"""))
            assertNotNull("invalid/unsupported font-family '$bad' stays on HA's page", WebFallback.cardReason(c))
        }

        // Unknown font replaces an inherited theme font (falls back to system sans on English, serif on ka); inherit keeps theme font.
        VitroFonts.family = "serif"
        val fallbackCard = buildCard(
            """{
                "type": "picture-elements",
                "camera_image": "camera.floor_plan",
                "elements": [
                    {"type": "state-label", "entity": "sensor.t", "prefix": "U ", "style": {"left": "20%", "top": "20%", "font-family": "NoSuchFont"}},
                    {"type": "state-label", "entity": "sensor.t", "prefix": "I ", "style": {"left": "20%", "top": "50%", "font-family": "inherit"}},
                    {"type": "state-badge", "entity": "sensor.t", "style": {"left": "60%", "top": "30%", "font-family": "monospace"}},
                    {"type": "service-button", "title": "Press", "action": "light.toggle", "style": {"left": "60%", "top": "70%", "font-family": "monospace"}}
                ]
            }""",
            themeVars = mapOf("ha-font-family-body" to "serif"),
        )
        val lbls = all(fallbackCard).filterIsInstance<TextView>()
        val unknownLbl = lbls.first { it.text.toString().startsWith("U ") }
        val inheritLbl = lbls.first { it.text.toString().startsWith("I ") }
        assertEquals("unknown font falls back to page default sans, not theme serif", VitroFonts.system(400), unknownLbl.typeface)
        assertEquals("inherit keeps theme serif", Typeface.create(Typeface.SERIF, Typeface.NORMAL), inheritLbl.typeface)
        val badge = all(fallbackCard).filterIsInstance<PictureStateBadge>().single()
        assertEquals("state-badge picks up style.font-family monospace", Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL), badge.textPaints.first().typeface)
        val btn = all(fallbackCard).filterIsInstance<PictureServiceButton>().single()
        val btnLabel = all(btn).filterIsInstance<TextView>().first { it.text.toString() == "Press" }
        assertEquals("service-button picks up style.font-family monospace", Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL), btnLabel.typeface)

        // Georgian (SERIF_PAGES): unknown name falls back to serif as Gecko does.
        val beforeLocale = HaLocale.current
        HaLocale.set(FrontendLocale(language = "ka"), notify = false)
        try {
            val kaCard = buildCard("""{"type":"picture-elements","camera_image":"camera.floor_plan","elements":[{"type":"state-label","entity":"sensor.t","style":{"left":"50%","top":"50%","font-family":"NoSuchFont"}}]}""")
            assertEquals(Typeface.create(Typeface.SERIF, Typeface.NORMAL), all(kaCard).filterIsInstance<TextView>().single().typeface)
        } finally {
            HaLocale.set(beforeLocale, notify = false)
        }

        // Late-loaded @font-face reaches an already-attached card via VitroView's font listener, even when the first
        // stylesheet arrives AFTER the view is attached (resourcesList set after initial build).
        VitroFonts.family = VitroFonts.HA_DEFAULT
        served["$base/local/late.css"] = """@font-face { font-family: "LateFont"; src: url("/local/pacifico.ttf") format("truetype"); font-weight: 400; font-style: normal; }""".toByteArray()
        served["$base/local/pacifico.ttf"] = pacificoFile.readBytes()

        val view = VitroView(activity, store, 0).apply {
            useTestSession(haBase = base)
            resourcesList = emptyList()
            hideHeader = true
        }
        activity.setContentView(view)
        view.setDashboard(
            LovelaceParser.parseDashboard(
                JSONObject(
                    """{
                        "views": [{
                            "cards": [{
                                "type": "picture-elements",
                                "camera_image": "camera.floor_plan",
                                "elements": [
                                    {"type": "state-label", "entity": "sensor.t", "prefix": "L ", "style": {"left": "25%", "top": "30%", "font-family": "LateFont, sans-serif"}},
                                    {"type": "state-badge", "entity": "sensor.t", "style": {"left": "60%", "top": "30%", "font-family": "LateFont, sans-serif"}},
                                    {"type": "service-button", "title": "LateBtn", "action": "light.toggle", "style": {"left": "50%", "top": "70%", "font-family": "LateFont, sans-serif"}}
                                ]
                            }]
                        }]
                    }""",
                ),
            ),
            null,
        )
        fun labelView() = all(view).filterIsInstance<TextView>().first { it.text.toString().startsWith("L ") }
        fun badgeView() = all(view).filterIsInstance<PictureStateBadge>().single()
        fun buttonLabel() = all(view).filterIsInstance<TextView>().first { it.text.toString() == "LateBtn" }
        assertEquals("before stylesheet arrives, state-label draws fallback Roboto", VitroFonts.system(400), labelView().typeface)
        assertEquals("before stylesheet arrives, state-badge draws fallback Roboto", VitroFonts.system(400), badgeView().textPaints.first().typeface)

        // Stylesheet arrives AFTER attach: VitroView configures WebFonts, rebuilds once, and rebuilds again when the font lands.
        view.resourcesList = listOf(LovelaceResource("/local/late.css", "css"))
        assertEquals("while LateFont downloads, state-label still draws fallback Roboto", VitroFonts.system(400), labelView().typeface)
        drainFonts()
        val loaded400 = VitroFonts.typeface(activity, 400, 14f, fontFamily = "LateFont, sans-serif")
        val loaded500 = VitroFonts.typeface(activity, 500, 14f, fontFamily = "LateFont, sans-serif")
        assertNotEquals("LateFont actually loaded", VitroFonts.system(400), loaded400)
        assertEquals("state-label updated to late @font-face after sheet arrived post-attach", loaded400, labelView().typeface)
        assertEquals("state-badge updated to late @font-face after sheet arrived post-attach", loaded400, badgeView().textPaints.first().typeface)
        assertEquals("service-button updated to late @font-face after sheet arrived post-attach", loaded500, buttonLabel().typeface)
    }

    @Test
    fun fontStyleAppliesToLabelsAndBadgesWhileServiceButtonStaysUpright() {
        for (v in listOf("normal", "italic", "oblique", "inherit")) {
            val c = LovelaceParser.parseCard(JSONObject("""{"type":"picture-elements","image":"/x.png","elements":[{"type":"state-label","entity":"sensor.t","style":{"left":"50%","top":"50%","font-style":"$v"}}]}"""))
            assertNull("font-style: $v is native", WebFallback.cardReason(c))
        }
        for (bad in listOf("oblique 14deg", "var(--fs)", "slanted")) {
            val c = LovelaceParser.parseCard(JSONObject("""{"type":"picture-elements","image":"/x.png","elements":[{"type":"state-label","entity":"sensor.t","style":{"left":"50%","top":"50%","font-style":"$bad"}}]}"""))
            assertNotNull("unsupported font-style '$bad' stays on HA's page", WebFallback.cardReason(c))
        }

        val card = buildCard(
            """{
                "type": "picture-elements",
                "camera_image": "camera.floor_plan",
                "elements": [
                    {"type": "state-label", "entity": "sensor.t", "prefix": "It ", "style": {"left": "25%", "top": "20%", "font-style": "italic"}},
                    {"type": "state-label", "entity": "sensor.t", "prefix": "Ob ", "style": {"left": "25%", "top": "50%", "font-style": "oblique", "font-family": "serif"}},
                    {"type": "state-label", "entity": "sensor.t", "prefix": "No ", "style": {"left": "25%", "top": "80%", "font-style": "normal"}},
                    {"type": "state-badge", "entity": "sensor.t", "style": {"left": "70%", "top": "30%", "font-style": "italic"}},
                    {"type": "service-button", "title": "Btn", "action": "light.toggle", "style": {"left": "70%", "top": "75%", "font-style": "italic"}}
                ]
            }""",
        )
        val lbls = all(card).filterIsInstance<TextView>()
        val itLbl = lbls.first { it.text.toString().startsWith("It ") }
        val obLbl = lbls.first { it.text.toString().startsWith("Ob ") }
        val noLbl = lbls.first { it.text.toString().startsWith("No ") }
        assertTrue("italic state-label uses italic typeface", itLbl.typeface.isItalic)
        assertTrue("oblique serif state-label uses italic serif typeface", obLbl.typeface.isItalic)
        assertFalse("normal state-label stays upright", noLbl.typeface.isItalic)

        // Draw badge so onDraw re-applies valuePaint/labelPaint sizes too; every badge paint must stay italic.
        val badge = all(card).filterIsInstance<PictureStateBadge>().single()
        val bmp = Bitmap.createBitmap(card.measuredWidth, card.measuredHeight, Bitmap.Config.ARGB_8888)
        card.draw(android.graphics.Canvas(bmp))
        assertTrue("state-badge value/label/title paints stay italic after draw", badge.textPaints.all { it.typeface.isItalic })

        // Web Awesome's ha-button resets font-style inside its shadow DOM: service-button stays upright as on HA's page.
        val btnLbl = lbls.first { it.text.toString() == "Btn" }
        assertFalse("service-button stays upright even when style.font-style is italic", btnLbl.typeface.isItalic)
    }

    @Test
    fun plainColorBackgroundCascadeAndGeckoViewVerifiedSmoothingKeys() {
        for (bg in listOf("#37474f", "rgba(33, 150, 243, 0.35)", "transparent", "currentcolor")) {
            val c = LovelaceParser.parseCard(JSONObject("""{"type":"picture-elements","image":"/x.png","elements":[{"type":"state-label","entity":"sensor.t","style":{"left":"50%","top":"50%","background":"$bg"}}]}"""))
            assertNull("background: $bg is native", WebFallback.cardReason(c))
        }
        for (bad in listOf("url(/local/bg.png)", "linear-gradient(red, blue)", "red no-repeat", "var(--bg)")) {
            val c = LovelaceParser.parseCard(JSONObject("""{"type":"picture-elements","image":"/x.png","elements":[{"type":"state-label","entity":"sensor.t","style":{"left":"50%","top":"50%","background":"$bad"}}]}"""))
            assertNotNull("non-plain background '$bad' stays on HA's page", WebFallback.cardReason(c))
        }

        // Smoothing & text-rendering keys verified on Android 10 GeckoView; optimizeSpeed stays on HA's page.
        val okSmooth = LovelaceParser.parseCard(
            JSONObject("""{"type":"picture-elements","image":"/x.png","elements":[{"type":"state-label","entity":"sensor.t","style":{"left":"50%","top":"50%","font-smoothing":"antialiased","-webkit-font-smoothing":"antialiased","-moz-osx-font-smoothing":"grayscale","text-rendering":"optimizeLegibility"}}]}"""),
        )
        assertNull("GeckoView-verified smoothing and text-rendering keys stay native", WebFallback.cardReason(okSmooth))
        val speedCard = LovelaceParser.parseCard(
            JSONObject("""{"type":"picture-elements","image":"/x.png","elements":[{"type":"state-label","entity":"sensor.t","style":{"left":"50%","top":"50%","text-rendering":"optimizeSpeed"}}]}"""),
        )
        assertNotNull("text-rendering: optimizeSpeed stays on HA's page", WebFallback.cardReason(speedCard))

        // Declaration order between background and background-color, transparent override, invalid value preservation
        // (both plain ColorDrawable and bordered ElementBox/HaCardDrawable), currentcolor, and non-label elements.
        val card = buildCard(
            """{
                "type": "picture-elements",
                "camera_image": "camera.floor_plan",
                "elements": [
                    {"type": "state-label", "entity": "sensor.t", "style": {"left": "15%", "top": "20%", "background": "#c62828", "background-color": "#2e7d32"}},
                    {"type": "state-label", "entity": "sensor.t", "style": {"left": "40%", "top": "20%", "background-color": "#2e7d32", "background": "#1565c0"}},
                    {"type": "state-label", "entity": "sensor.t", "style": {"left": "65%", "top": "20%", "color": "#ffd54f", "background": "currentcolor"}},
                    {"type": "icon", "icon": "mdi:lamp", "style": {"left": "85%", "top": "20%", "background": "#455a64"}},
                    {"type": "state-label", "entity": "sensor.t", "style": {"left": "15%", "top": "60%", "background-color": "#c62828", "background": "transparent"}},
                    {"type": "state-label", "entity": "sensor.t", "style": {"left": "40%", "top": "60%", "background-color": "#2e7d32", "background": "not-a-color"}},
                    {"type": "state-label", "entity": "sensor.t", "style": {"left": "65%", "top": "60%", "border": "1px solid #fff", "background-color": "#c62828", "background": "transparent"}},
                    {"type": "state-label", "entity": "sensor.t", "style": {"left": "85%", "top": "60%", "border": "1px solid #fff", "background-color": "#2e7d32", "background": "not-a-color"}}
                ]
            }""",
        )
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        fun bgColorOf(childIndex: Int): Int = when (val bg = floor.getChildAt(childIndex).background) {
            is android.graphics.drawable.ColorDrawable -> bg.color
            is HaCardDrawable -> bg.color!!.defaultColor
            else -> error("unexpected background $bg at child $childIndex")
        }
        assertEquals("background-color after background wins", Color.parseColor("#2e7d32"), bgColorOf(1))
        assertEquals("background after background-color wins", Color.parseColor("#1565c0"), bgColorOf(2))
        assertEquals("background: currentcolor uses element text color", Color.parseColor("#ffd54f"), bgColorOf(3))
        assertEquals("icon element takes plain-color background", Color.parseColor("#455a64"), bgColorOf(4))
        assertEquals("background: transparent after background-color ends up transparent", Color.TRANSPARENT, bgColorOf(5))
        assertEquals("invalid background does not wipe earlier background-color", Color.parseColor("#2e7d32"), bgColorOf(6))
        assertEquals("bordered ElementBox: background: transparent after color ends up transparent", Color.TRANSPARENT, bgColorOf(7))
        assertEquals("bordered ElementBox: invalid background does not wipe earlier color", Color.parseColor("#2e7d32"), bgColorOf(8))
    }

    @Test
    fun builtInFacesRequireMatching1900By500MetricsElseFallBack() {
        val size = 18.9f
        // Android 10's DroidSansMono (1900/500) -> 23 px normal line (typoLine 2191/2048 * 18.9 = 20.22 < 18+5 = 23).
        val monoFit = dev.glassworks.engine.vitro.cards.CssLineBoxSpan.normalLine(
            size * 1900f / 2048f, size * 500f / 2048f, size, Typeface.MONOSPACE,
        )
        assertEquals("DroidSansMono 1900/500 uses built-in entry (23 px)", 23f, monoFit[0], 0.01f)
        // Android 10's NotoSerif (1900/500) -> 26 px normal line (typoLine 2789/2048 * 18.9 = 25.74 -> 26).
        val serifFit = dev.glassworks.engine.vitro.cards.CssLineBoxSpan.normalLine(
            size * 1900f / 2048f, size * 500f / 2048f, size, Typeface.SERIF,
        )
        assertEquals("NotoSerif 1900/500 uses built-in entry (26 px)", 26f, serifFit[0], 0.01f)

        // Another panel's monospace font (e.g. CutiveMono 1697/558) under Typeface.MONOSPACE must NOT use DroidSansMono's
        // OS/2 typo line: it falls back to its own hhea ceil(a) + ceil(d) (16 + 6 = 22 px).
        val otherMono = dev.glassworks.engine.vitro.cards.CssLineBoxSpan.normalLine(
            size * 1697f / 2048f, size * 558f / 2048f, size, Typeface.MONOSPACE,
        )
        assertEquals("non-1900/500 monospace falls back to own hhea (22 px)", 22f, otherMono[0], 0.01f)

        // Even a font whose ascent matches 1900/2048 (e.g. 1901/483) with a different descent must not borrow
        // DroidSansMono OR fall through to Roboto's 1.31885 em typo line (25 px): it falls back to ceil(17.54)+ceil(4.46)=23 px.
        val sameAscentDiffDescent = dev.glassworks.engine.vitro.cards.CssLineBoxSpan.normalLine(
            size * 1901f / 2048f, size * 483f / 2048f, size, Typeface.MONOSPACE,
        )
        assertEquals("mismatched descent under Typeface.MONOSPACE falls back to own hhea (23 px), not Roboto (25 px)", 23f, sameAscentDiffDescent[0], 0.01f)
        val serifDiffDescent = dev.glassworks.engine.vitro.cards.CssLineBoxSpan.normalLine(
            size * 1900f / 2048f, size * 400f / 2048f, size, Typeface.SERIF,
        )
        assertEquals("mismatched descent under Typeface.SERIF falls back to own hhea (22 px), not NotoSerif (26 px)", 22f, serifDiffDescent[0], 0.01f)
    }

    @Test
    fun stateBadgeValueAndLabelUseWebFontPrimaryMetricsNotElegantFallback() {
        // Grok on #4543: valuePaint and labelPaint use cssTypeface (isElegantTextHeight = true), so paint.fontMetrics
        // returns Android's fixed 1900/500 elegant metrics instead of a web font's own primaryMetrics.
        served["$base/local/badge.css"] = """@font-face { font-family: "PacificoBadge"; src: url("/local/pacifico.ttf") format("truetype"); font-weight: 400; font-style: normal; }""".toByteArray()
        served["$base/local/pacifico.ttf"] = pacificoFile.readBytes()

        store.putLocal(EntityState("sensor.p1", "74", mapOf("unit_of_measurement" to "%", "friendly_name" to "Normal")))
        store.putLocal(EntityState("sensor.p2", "unavailable", mapOf("friendly_name" to "BigLabel")))

        val view = VitroView(activity, store, 0).apply {
            useTestSession(haBase = base)
            resourcesList = listOf(LovelaceResource("/local/badge.css", "css"))
            hideHeader = true
        }
        activity.setContentView(view)
        view.setDashboard(
            LovelaceParser.parseDashboard(
                JSONObject(
                    """{
                        "views": [{
                            "cards": [{
                                "type": "picture-elements",
                                "camera_image": "camera.floor_plan",
                                "elements": [
                                    {"type": "state-badge", "entity": "sensor.p1", "style": {"left": "30%", "top": "50%", "font-family": "PacificoBadge, sans-serif"}},
                                    {"type": "state-badge", "entity": "sensor.p2", "style": {"left": "70%", "top": "50%", "font-family": "PacificoBadge, sans-serif"}}
                                ]
                            }]
                        }]
                    }""",
                ),
            ),
            null,
        )
        drainFonts()
        view.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(600, MeasureSpec.AT_MOST))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)

        val badges = all(view).filterIsInstance<PictureStateBadge>()
        assertEquals(2, badges.size)
        val pacifico = VitroFonts.typeface(activity, 400, 18.9f, fontFamily = "PacificoBadge, sans-serif")
        assertNotEquals("PacificoBadge loaded", VitroFonts.system(400), pacifico)

        // Probe Pacifico's primary metrics vs Android's fixed elegant metrics at value (18.9 px), label (10.5 px), and big label (9.45 px).
        fun probe(sizeCss: Float): Pair<android.graphics.Paint.FontMetrics, android.graphics.Paint.FontMetrics> {
            val p = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                textSize = sizeCss * dp
                typeface = pacifico
                isElegantTextHeight = false
            }
            val primary = p.fontMetrics
            p.isElegantTextHeight = true
            val elegant = p.fontMetrics
            return primary to elegant
        }

        val (valPrimary, valElegant) = probe(18.9f)
        val (lblPrimary, lblElegant) = probe(10.5f)
        val (bigPrimary, bigElegant) = probe(10.5f * 0.9f)
        val inner = 52.5f * dp
        val ring = 2.1f * dp
        val expectedValY = ring + (inner - (-valPrimary.ascent + valPrimary.descent)) / 2f + -valPrimary.ascent
        val elegantValY = ring + (inner - (-valElegant.ascent + valElegant.descent)) / 2f + -valElegant.ascent
        assertTrue(
            "Pacifico primary value baseline ($expectedValY) differs from Android elegant ($elegantValY)",
            kotlin.math.abs(expectedValY - elegantValY) > 1f,
        )

        fun drawAndCaptureBaselines(badge: PictureStateBadge): Map<String, Float> {
            val out = LinkedHashMap<String, Float>()
            val bmp = Bitmap.createBitmap(badge.measuredWidth.coerceAtLeast(1), badge.measuredHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            val canvas = object : android.graphics.Canvas(bmp) {
                override fun drawText(text: String, x: Float, y: Float, paint: android.graphics.Paint) {
                    out[text.trimStart('\u200E', '\u200F')] = y
                    super.drawText(text, x, y, paint)
                }
            }
            badge.draw(canvas)
            return out
        }

        val normalDrawn = drawAndCaptureBaselines(badges[0])
        assertEquals("badge value baseline uses Pacifico primaryMetrics", expectedValY, requireNotNull(normalDrawn["74"]), 0.05f)

        val line = 10.5f * dp
        val lblBottom = (ring + inner) + dev.glassworks.engine.vitro.cards.CssLineBoxSpan.geckoAbove(-lblPrimary.ascent, lblPrimary.descent, line, line, pacifico)
        val lblH = (10.5f + 56.7f * 0.09f + 56.7f * 0.08f) * dp
        val expectedLblY = (lblBottom - lblH) + 56.7f * 0.09f * dp + (line - (-lblPrimary.ascent + lblPrimary.descent)) / 2f + -lblPrimary.ascent
        val elegantLblBottom = (ring + inner) + dev.glassworks.engine.vitro.cards.CssLineBoxSpan.geckoAbove(-lblElegant.ascent, lblElegant.descent, line, line, pacifico)
        val elegantLblY = (elegantLblBottom - lblH) + 56.7f * 0.09f * dp + (line - (-lblElegant.ascent + lblElegant.descent)) / 2f + -lblElegant.ascent
        assertTrue(
            "Pacifico primary label baseline ($expectedLblY) differs from Android elegant ($elegantLblY)",
            kotlin.math.abs(expectedLblY - elegantLblY) > 1f,
        )
        assertEquals("badge label baseline uses Pacifico primaryMetrics", expectedLblY, requireNotNull(normalDrawn["%"]), 0.05f)

        val bigDrawn = drawAndCaptureBaselines(badges[1])
        val bigH = (10.5f + 56.7f * 0.10f + 56.7f * 0.07f) * dp
        val expectedBigY = (lblBottom - bigH) + 56.7f * 0.10f * dp + (line - (-bigPrimary.ascent + bigPrimary.descent)) / 2f + -bigPrimary.ascent
        val elegantBigY = (elegantLblBottom - bigH) + 56.7f * 0.10f * dp + (line - (-bigElegant.ascent + bigElegant.descent)) / 2f + -bigElegant.ascent
        assertTrue(
            "Pacifico primary .big label baseline ($expectedBigY) differs from Android elegant ($elegantBigY)",
            kotlin.math.abs(expectedBigY - elegantBigY) > 1f,
        )
        val bigText = bigDrawn.keys.first { it != "—" }
        assertEquals("badge .big label baseline uses Pacifico primaryMetrics", expectedBigY, requireNotNull(bigDrawn[bigText]), 0.05f)
    }
}
