/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.HaControlSelectMenu
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoUpdateView
import dev.glassworks.engine.vitro.cards.StateInfoLabels
import dev.glassworks.engine.vitro.cards.drawnBaseline
import dev.glassworks.engine.vitro.cards.refreshMoreInfoFontsInPlace
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.cards.MarkdownRenderer
import dev.glassworks.engine.vitro.cards.MORE_INFO_FONT_REBUILD_BATCH_MS
import dev.glassworks.engine.vitro.cards.MdStyle
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.fonts.FontValidators
import dev.glassworks.engine.vitro.fonts.Sfnt
import dev.glassworks.engine.vitro.fonts.WebFonts
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.VitroFontContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.testing.RepoFiles
import java.io.File
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.Executor
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Web fonts from `type: css` resources: read only when a family Vitro doesn't have is drawn, drawn in the fallback
 * until they arrive and then once more, kept on disk, capped, and WOFF unwrapped to sfnt.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WebFontsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val fonts = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/fixtures/fonts")
    private val base = "http://homeassistant.local:8123"
    private val fetched = ArrayList<String>()
    private val served = HashMap<String, ByteArray>()
    /** A URL the fake server answers from another one (where the redirects end). */
    private val redirects = HashMap<String, String>()
    private val queued = ArrayList<Runnable>()
    private val conditionalJobs = ArrayList<Runnable>()
    private val posted = ArrayList<Runnable>()
    private var notified = 0
    private val listener: () -> Unit = { notified++ }
    private lateinit var cache: File

    private val realFetcher = WebFonts.fetcher
    private val realExecutor = WebFonts.executor
    private val realCheckExecutor = WebFonts.checkExecutor
    private val realPost = WebFonts.postToMain

    @Before
    fun setUp() {
        cache = Files.createTempDirectory("vitro-fonts").toFile()
        WebFonts.reset()
        WebFonts.fetcher = WebFonts.Fetcher { url, max, _ ->
            fetched += url
            served[url]?.takeIf { it.size <= max }?.let { WebFonts.Fetched(it, redirects[url] ?: url) }
        }
        WebFonts.executor = Executor { queued += it }
        WebFonts.checkExecutor = Executor { conditionalJobs += it }
        WebFonts.postToMain = { posted += it }
        WebFonts.addListener(listener)
        VitroFonts.family = VitroFonts.HA_DEFAULT
    }

    @After
    fun tearDown() {
        // Nothing of this test's may stay queued: the loader is one object for the whole test JVM.
        drain()
        WebFonts.removeListener(listener)
        WebFonts.reset()
        WebFonts.fetcher = realFetcher
        WebFonts.executor = realExecutor
        WebFonts.checkExecutor = realCheckExecutor
        WebFonts.postToMain = realPost
        WebFonts.pending.set(0)
        cache.deleteRecursively()
    }

    /** Runs the background work and then what it posts back, until nothing is left. */
    private fun drain() {
        do {
            conditionalJobs.toList().also { conditionalJobs.clear() }.forEach { it.run() }
            drainLoader()
        } while (conditionalJobs.isNotEmpty())
    }

    private fun drainLoader() {
        while (queued.isNotEmpty() || posted.isNotEmpty()) {
            queued.toList().also { queued.clear() }.forEach { it.run() }
            posted.toList().also { posted.clear() }.forEach { it.run() }
        }
    }

    private fun css(name: String, text: String) {
        served["$base/local/$name"] = text.toByteArray()
    }

    private fun font(path: String, file: String) {
        served["$base/local/$path"] = File(fonts, file).readBytes()
    }

    private fun configure(vararg sheets: String) =
        WebFonts.configure(base, sheets.map { LovelaceResource("/local/$it", "css") } + LovelaceResource("/local/card.js", "module"), cache)

    private fun width(tf: Typeface) = Paint().apply { typeface = tf; textSize = 40f }.measureText("Entryway ceiling")

    private fun startPacifico() {
        css("fonts.css", "@font-face { font-family: Pacifico; src: url(p.ttf) }")
        font("p.ttf", "pacifico.ttf")
        configure("fonts.css")
        VitroFonts.family = "Pacifico, sans-serif"
    }

    @Test fun aLoadedFaceReplacesTheCachedTileIconStrut() {
        startPacifico()
        val theme = ThemeCatalog.ThemeDefinition(mapOf("ha-font-family-body" to "Pacifico, sans-serif", "ha-font-size-m" to "24px"))
        val ctx = testContext(activity, theme = ThemeResolver.resolve(ThemeCatalog(themes = mapOf("T" to theme)), true, "T"))
        val before = WebFonts.changeGen
        val fallback = ExactOrigin.tileSvgInsetAu(ctx)
        assertEquals(fallback, ExactOrigin.tileSvgInsetAu(ctx))
        drain()
        assertTrue(WebFonts.lookup("Pacifico", 400, false, sizeSp = 24f) is WebFonts.Lookup.Ready)
        assertTrue(WebFonts.changeGen > before)
        val loaded = ExactOrigin.tileSvgInsetAu(ctx)
        assertNotEquals(fallback, loaded)
        assertEquals(ExactOrigin.tileSvgInsetAu(ctx, 24f), loaded)
    }

    @Test fun aRetainedInputNumberMatchesAFreshOpenWithPacifico() {
        startPacifico()
        val id = "input_number.target"
        val store = EntityStore().apply {
            putLocal(EntityState(id, "20", mapOf(
                "friendly_name" to "Target", "mode" to "box", "min" to 5, "max" to 30, "step" to 1,
            ), lastChanged = 1_700_000_000.0))
        }
        fun open() = MoreInfoSheet(testContext(activity, store = store)) {}.also {
            activity.setContentView(it)
            it.show(id)
        }
        fun labels(sheet: View) = ParityViews.all(sheet).filterIsInstance<StateInfoLabels>().single()
        fun metrics(sheet: MoreInfoSheet): List<Pair<Int, Int>> {
            fun exact(n: Int) = View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY)
            sheet.measure(exact(960), exact(640))
            sheet.layout(0, 0, 960, 640)
            val stack = labels(sheet)
            return (0..1).map { index ->
                val line = stack.getChildAt(index) as TextView
                assertTrue(line.text.isNotEmpty())
                line.height to stack.top + line.top + line.drawnBaseline
            }
        }
        val kept = open()
        val before = metrics(kept)
        val original = labels(kept)
        drain()
        kept.rebuildForFonts()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(MORE_INFO_FONT_REBUILD_BATCH_MS + 10))
        val refreshed = metrics(kept)
        assertSame(original, labels(kept))
        val fresh = metrics(open())
        assertNotEquals("different time line heights", before.last().first, fresh.last().first)
        assertEquals("name and time heights and baselines", fresh, refreshed)
    }

    @Test fun aRetainedMenuRemeasuresBothLinesAfterPacificoArrives() {
        startPacifico()
        val ctx = testContext(activity)
        fun menu() = HaControlSelectMenu(ctx, "mdi:fan", "Mode").apply {
            bind(listOf("auto" to "Auto"), "auto", true)
        }
        fun lines(v: View) = ParityViews.all(v).filterIsInstance<TextView>().map { it.layoutParams.height }.toList()
        val kept = menu()
        val before = lines(kept)
        drain()
        val fresh = lines(menu())
        assertNotEquals(before, fresh)
        refreshMoreInfoFontsInPlace(ctx, kept)
        assertEquals(fresh, lines(kept))
    }

    @Test fun updateAndItsMarkdownUseTheSameLineMetricsAsAFreshOpen() {
        startPacifico()
        val ctx = testContext(activity)
        val state = EntityState("update.test", "on", mapOf(
            "installed_version" to "1.0", "latest_version" to "2.0", "title" to "Install",
            "release_summary" to "Faster **start**",
        ))
        fun build() = MoreInfoUpdateView(ctx, state.entityId, true) {}.apply { update(state) }
        fun find(root: View, words: String) = ParityViews.all(root).filterIsInstance<TextView>().first { it.text.toString() == words }
        fun metrics(root: View): List<Int> {
            val notes = find(root, "Faster start")
            notes.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), 0)
            return listOf(find(root, "1.0").minHeight, notes.measuredHeight, notes.baseline)
        }
        val kept = build()
        val notes = find(kept, "Faster start")
        notes.setTextIsSelectable(true)
        android.text.Selection.setSelection(notes.text as android.text.Spannable, 2, 8)
        val before = metrics(kept)
        drain()
        val fresh = metrics(build())
        assertNotEquals(before, fresh)
        refreshMoreInfoFontsInPlace(ctx, kept)
        assertSame(notes, find(kept, "Faster start"))
        assertEquals(2, notes.selectionStart)
        assertEquals(8, notes.selectionEnd)
        assertEquals(fresh, metrics(kept))
    }

    @Test
    fun builtInFamiliesFetchNoFontAndNoStylesheetsMeansNoRequest() {
        css("fonts.css", "@font-face { font-family: Pacifico; src: url(p.ttf) }")
        font("p.ttf", "pacifico.ttf")
        configure("fonts.css")
        drain()
        // Built-in families draw at once; the sheets are read once (one may declare them), the unused font never.
        assertSame(VitroFonts.system(400), VitroFonts.typeface(activity, 400, 14f))
        VitroFonts.typeface(activity, 500, 14f, fontFamily = "Roboto, sans-serif")
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "monospace")
        drain()
        assertEquals(listOf("$base/local/fonts.css"), fetched)
        assertEquals("nothing a drawn family needs changed: no redraw", 0, notified)
        // A dashboard without a `type: css` resource never asks for anything.
        WebFonts.reset()
        fetched.clear()
        WebFonts.configure(base, listOf(LovelaceResource("/local/card.js", "module")), cache)
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "Pacifico, sans-serif")
        drain()
        assertTrue(fetched.isEmpty())
    }

    @Test @Config(sdk = [29], qualifiers = "hdpi")
    fun theCardModTileCentersItsTallStateFontOnlyOnce() {
        val fixture = JSONObject(File(RepoFiles.root, "engines/engine-vitro/src/test/parity/corpus/font-cardmod.json").readText())
        val card = LovelaceParser.parseCard(fixture.getJSONObject("card"))
        val id = requireNotNull(card.entity)
        val entity = fixture.getJSONObject("fixture").getJSONObject("states").getJSONObject(id)
        val store = EntityStore().apply { putLocal(EntityStore.stateOf(id, entity)) }
        val view = VitroView(activity, store, 0).apply { useTestSession(haBase = base) }
        css("cardmod.css", File(fonts, "cardmod.css").readText())
        font("pacifico.ttf", "pacifico.ttf")
        configure("cardmod.css")
        drain()
        val ctx = requireNotNull(view.cardContext(ThemeResolver.resolve(ThemeCatalog(), true), 0))
        // First build requests Pacifico. Rebuild once the font has arrived.
        view.buildCard(card, ctx, false, "grid")
        drain()
        val tile = view.buildCard(card, ctx, false, "grid")
        val state = ParityViews.all(tile).filterIsInstance<GeckoCutText>().single { it.text.toString() == "Off" }
        fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        for (width in listOf(150, 324, 498, 672)) {
            tile.measure(exact(width * 3 / 2), exact(180))
            tile.layout(0, 0, tile.measuredWidth, tile.measuredHeight)
            assertEquals(18f, state.textSize)
            assertEquals(22, state.height)
            assertTrue(state.lineBoxShiftPx < 0)
            // Compare the painted baseline in API 29 device coordinates. Pacifico's 23.454 px
            // ascent rounds out to 24 on the emulator, while Robolectric's layout uses 23.
            val deviceAscent = kotlin.math.ceil(-state.paint.ascent()).toInt()
            assertEquals(24, deviceAscent)
            val baseline = GeckoSnap.topIn(state, tile) + state.baseline + state.lineBoxShiftPx
            assertEquals("Off at w$width", 51, baseline - deviceAscent)
        }
        // When the row has an extra pixel, keep the line boxes adjacent. Snapping even a
        // shift-adjusted baseline can round the state independently of the title.
        tile.measure(exact(1008), exact(181))
        tile.layout(0, 0, 1008, 181)
        val title = (state.parent as ViewGroup).getChildAt(0)
        assertEquals("Pacifico line boxes", title.bottom, state.top)
    }

    @Test
    fun aSheetCanDeclareABuiltInName() {
        // A page's @font-face wins over an installed font of the same name, Roboto included.
        css("fonts.css", "@font-face { font-family: Roboto; src: url(p.ttf) }")
        font("p.ttf", "pacifico.ttf")
        configure("fonts.css")
        drain()
        // Roboto while the sheet is read, the declared face after.
        assertSame(VitroFonts.system(400), VitroFonts.typeface(activity, 400, 14f))
        drain()
        assertNotEquals(VitroFonts.system(400), VitroFonts.typeface(activity, 400, 14f))
        assertTrue(notified >= 1)
    }

    @Test
    fun aSourceThatFailsMovesOnToTheNext() {
        // The first source doesn't download; the second, with no format hint, is WOFF2 underneath; the third loads.
        css("fonts.css", "@font-face { font-family: P; src: url(gone.woff), url(p-noext), url(p.ttf) format('truetype') }")
        served["$base/local/p-noext"] = File(fonts, "bitter-vf.woff2").readBytes()
        font("p.ttf", "pacifico.ttf")
        configure("fonts.css")
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "P, sans-serif")
        drain()
        assertNotEquals(VitroFonts.system(400), VitroFonts.typeface(activity, 400, 14f, fontFamily = "P, sans-serif"))
        assertEquals(listOf("$base/local/gone.woff", "$base/local/p-noext", "$base/local/p.ttf"), fetched.drop(1))
    }

    @Test
    fun anImportedSheetComesBeforeTheRulesThatImportIt() {
        // root.css imports base.css, then overrides its face: the override wins, as in the browser.
        css("root.css", "@import url(base.css); @font-face { font-family: F; src: url(override.ttf) }")
        css("base.css", "@font-face { font-family: F; src: url(base.ttf) }")
        font("override.ttf", "pacifico.ttf")
        font("base.ttf", "comic-neue-400.ttf")
        configure("root.css")
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "F")
        drain()
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "F")
        drain()
        assertTrue("$base/local/override.ttf" in fetched)
        assertTrue("$base/local/base.ttf" !in fetched)
    }

    @Test
    fun aFailedJobLeavesTheLoaderWorking() {
        css("fonts.css", "@font-face { font-family: Pacifico; src: url(p.ttf) }")
        font("p.ttf", "pacifico.ttf")
        val list = "Pacifico, sans-serif"
        // Reading the sheets throws: nothing is left waiting, and the family is skipped for the next.
        WebFonts.fetcher = WebFonts.Fetcher { _, _, _ -> throw IllegalStateException("network") }
        configure("fonts.css")
        VitroFonts.typeface(activity, 400, 14f, fontFamily = list)
        drain()
        assertEquals(0, WebFonts.pending.get())
        assertSame(VitroFonts.system(400), VitroFonts.typeface(activity, 400, 14f, fontFamily = list))
        // Loading the face throws: it's failed, not loading forever, and the redraw still comes.
        WebFonts.reset()
        WebFonts.fetcher = WebFonts.Fetcher { url, max, _ ->
            if (url.endsWith(".ttf")) throw IllegalStateException("network")
            served[url]?.takeIf { it.size <= max }?.let { WebFonts.Fetched(it, redirects[url] ?: url) }
        }
        configure("fonts.css")
        VitroFonts.typeface(activity, 400, 14f, fontFamily = list)
        drain()
        assertEquals(0, WebFonts.pending.get())
        assertSame(VitroFonts.system(400), VitroFonts.typeface(activity, 400, 14f, fontFamily = list))
        // The face is failed, not still loading, and the view heard so (one redraw for the batch).
        assertTrue(WebFonts.lookup("Pacifico", 400, false) === WebFonts.Lookup.Absent)
        assertTrue("the listener ran", notified > 0)
    }

    @Test
    fun aWarmCacheKeepsTheSourceOrder() {
        // Brand lists a.ttf before b.ttf; Other already cached b.ttf. After a restart Brand must still try a.ttf first.
        css("fonts.css", "@font-face { font-family: Brand; src: url(a.ttf), url(b.ttf) } @font-face { font-family: Other; src: url(b.ttf) }")
        font("a.ttf", "comic-neue-400.ttf")
        font("b.ttf", "pacifico.ttf")
        configure("fonts.css")
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "Other")
        drain()
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "Other")
        drain()
        WebFonts.reset()
        fetched.clear()
        configure("fonts.css")
        drain()
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "Brand")
        drain()
        assertTrue("a.ttf is tried first: $fetched", "$base/local/a.ttf" in fetched)
        val brand = VitroFonts.typeface(activity, 400, 14f, fontFamily = "Brand")
        assertNotEquals("Brand draws a.ttf, not the cached b.ttf", VitroFonts.typeface(activity, 400, 14f, fontFamily = "Other"), brand)
    }

    @Test
    fun aFontAndroidCantLoadIsAFailedSource() {
        // A TrueType signature, then nothing: Sfnt passes it, Android can't load it (Android 10 answers DEFAULT).
        css("fonts.css", "@font-face { font-family: P; src: url(cut.ttf), url(p.ttf) }")
        served["$base/local/cut.ttf"] = File(fonts, "pacifico.ttf").readBytes().copyOf(64)
        font("p.ttf", "pacifico.ttf")
        configure("fonts.css")
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "P, sans-serif")
        drain()
        val tf = VitroFonts.typeface(activity, 400, 14f, fontFamily = "P, sans-serif")
        assertTrue("$base/local/p.ttf" in fetched)
        assertNotEquals(Typeface.DEFAULT, tf)
        assertNotEquals(VitroFonts.system(400), tf)
    }

    @Test
    fun aRedirectedSheetResolvesAgainstWhereItEnded() {
        // /local/fonts.css redirects to /assets/fonts/main.css: url(p.ttf) is /assets/fonts/p.ttf, as in the browser.
        css("fonts.css", "@font-face { font-family: Pacifico; src: url(p.ttf) }")
        redirects["$base/local/fonts.css"] = "$base/assets/fonts/main.css"
        served["$base/assets/fonts/p.ttf"] = File(fonts, "pacifico.ttf").readBytes()
        configure("fonts.css")
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "Pacifico, sans-serif")
        drain()
        assertNotEquals(VitroFonts.system(400), VitroFonts.typeface(activity, 400, 14f, fontFamily = "Pacifico, sans-serif"))
        assertTrue("$base/assets/fonts/p.ttf" in fetched)
        // After a restart, the cached sheet still resolves against where it came from.
        WebFonts.reset()
        fetched.clear()
        configure("fonts.css")
        drain()
        assertNotEquals(VitroFonts.system(400), VitroFonts.typeface(activity, 400, 14f, fontFamily = "Pacifico, sans-serif"))
    }

    @Test
    fun aNameWithMonoInItIsNotTheSystemsMonospace() {
        // "Acme Mono" isn't installed and no sheet declares it: the list goes on to Pacifico.
        css("fonts.css", "@font-face { font-family: Pacifico; src: url(p.ttf) }")
        font("p.ttf", "pacifico.ttf")
        configure("fonts.css")
        val list = "\"Acme Mono\", Pacifico, serif"
        VitroFonts.typeface(activity, 400, 14f, fontFamily = list)
        drain()
        assertNotEquals(VitroFonts.typeface(activity, 400, 14f, fontFamily = "monospace"), VitroFonts.typeface(activity, 400, 14f, fontFamily = list))
        assertNotEquals(VitroFonts.typeface(activity, 400, 14f, fontFamily = "serif"), VitroFonts.typeface(activity, 400, 14f, fontFamily = list))
    }

    @Test
    fun aBareGenericIsThePlatformsAQuotedOneIsAFamily() {
        // A sheet declares a family named "serif": bare serif is still the platform's serif, "serif" is the sheet's.
        css("fonts.css", "@font-face { font-family: \"serif\"; src: url(p.ttf) }")
        font("p.ttf", "pacifico.ttf")
        configure("fonts.css")
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "\"serif\", sans-serif")
        drain()
        val platformSerif = VitroFonts.typeface(activity, 400, 14f, fontFamily = "serif")
        val declared = VitroFonts.typeface(activity, 400, 14f, fontFamily = "\"serif\", sans-serif")
        assertNotEquals(platformSerif, declared)
        assertNotEquals(VitroFonts.system(400), declared)
    }

    @Test
    fun aSheetImportedTwiceCountsAtBothPlaces() {
        // a.css imports common.css and overrides F; b.css imports common.css again: common's F wins, as in the cascade.
        css("common.css", "@font-face { font-family: F; src: url(common.ttf) }")
        css("a.css", "@import url(common.css); @font-face { font-family: F; src: url(a.ttf) }")
        css("b.css", "@import url(common.css);")
        font("common.ttf", "pacifico.ttf")
        font("a.ttf", "comic-neue-400.ttf")
        configure("a.css", "b.css")
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "F")
        drain()
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "F")
        drain()
        assertTrue("$base/local/common.ttf" in fetched)
        assertTrue("$base/local/a.ttf" !in fetched)
        // Read once, used twice.
        assertEquals(1, fetched.count { it.endsWith("/common.css") })
    }

    @Test
    fun cursiveAndFantasyAreThePlatformsGenerics() {
        configure()
        assertSame(VitroFonts.typeface(activity, 400, 14f, fontFamily = "cursive"), VitroFonts.typeface(activity, 400, 14f, fontFamily = "\"Nope\", cursive"))
        assertNotEquals(VitroFonts.system(400), VitroFonts.typeface(activity, 400, 14f, fontFamily = "cursive"))
        // Android has no fantasy family: its sans-serif, and the list ends there (no serif after it).
        assertSame(VitroFonts.system(400), VitroFonts.typeface(activity, 400, 14f, fontFamily = "fantasy, serif"))
    }

    @Test
    fun theDiskCacheStaysUnderItsLimit() {
        val dir = File(cache, "vitro-fonts").apply { mkdirs() }
        // Old files fill the cache to its limit: a new font pushes the oldest out, not past the limit.
        repeat(3) { i ->
            File(dir, "old$i.font").apply { writeBytes(ByteArray((WebFonts.MAX_DISK_BYTES / 3).toInt())); setLastModified(1_000L * (i + 1)) }
        }
        css("fonts.css", "@font-face { font-family: Pacifico; src: url(p.ttf) }")
        font("p.ttf", "pacifico.ttf")
        configure("fonts.css")
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "Pacifico")
        drain()
        assertNotEquals(VitroFonts.system(400), VitroFonts.typeface(activity, 400, 14f, fontFamily = "Pacifico"))
        assertTrue(dir.listFiles()!!.sumOf { it.length() } <= WebFonts.MAX_DISK_BYTES)
        assertTrue("the oldest went first", !File(dir, "old0.font").exists())
    }

    @Test
    fun theToolbarPicksUpALateThemeFont() {
        css("header.css", "@font-face { font-family: Pacifico; src: url(title.ttf) }")
        font("title.ttf", "pacifico.ttf")
        val view = VitroView(activity, EntityStore(), 0).apply {
            useTestSession(haBase = base)
            resourcesList = listOf(LovelaceResource("/local/header.css", "css"))
            hideHeader = false
            val theme = ThemeCatalog.ThemeDefinition(mapOf("ha-font-family-body" to "Pacifico, sans-serif"))
            setThemes(ThemeCatalog(themes = mapOf("Test" to theme)))
            setUserTheme("Test", false)
        }
        activity.setContentView(view)
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Lounge","cards":[]}]}""")), null)
        fun title() = ParityViews.all(view).filterIsInstance<TextView>().single { it.text == "Lounge" && it.isShown }
        val fallback = title().typeface
        drain()
        assertTrue("the header requested the face", "$base/local/title.ttf" in fetched)
        assertNotEquals(fallback, title().typeface)
        assertSame(VitroFonts.typeface(activity, 400, 20f, fontFamily = "Pacifico"), title().typeface)
    }

    @Test
    fun aWebFontDrawsTheFallbackFirstThenSwapsIn() {
        css("fonts.css", "@font-face { font-family: \"Pacifico\"; src: url(p.woff2) format('woff2'), url(p.ttf) format('truetype'); font-weight: 400 }")
        font("p.ttf", "pacifico.ttf")
        configure("fonts.css")
        drain()
        val list = "Pacifico, sans-serif"
        val first = VitroFonts.typeface(activity, 400, 14f, fontFamily = list)
        // The fallback (the next family) while the sheet and the font load.
        assertSame(VitroFonts.system(400), first)
        drain()
        assertEquals(listOf("$base/local/fonts.css", "$base/local/p.ttf"), fetched)
        assertTrue("the view hears the font arrived", notified >= 1)
        val swapped = VitroFonts.typeface(activity, 400, 14f, fontFamily = list)
        assertNotEquals(first, swapped)
        assertNotEquals("Pacifico's glyphs, not Roboto's", width(first), width(swapped), 0.5f)
        // Made once per face, weight and style.
        assertSame(swapped, VitroFonts.typeface(activity, 400, 14f, fontFamily = list))
        // 500 from a family with only 400: the 400 face, as is; 700 synthesizes bold.
        assertSame(swapped, VitroFonts.typeface(activity, 500, 14f, fontFamily = list))
        val bold = VitroFonts.typeface(activity, 700, 14f, fontFamily = list)
        assertTrue(bold.isBold)
        assertTrue(VitroFonts.typeface(activity, 400, 14f, italic = true, fontFamily = list).isItalic)
    }

    @Test
    fun aFamilyNoSheetDeclaresIsSkippedForTheNext() {
        css("fonts.css", "@font-face { font-family: Pacifico; src: url(p.ttf) }")
        configure("fonts.css")
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "\"Google Sans\", sans-serif")
        drain()
        // Read once, then known: Google Sans isn't there, sans-serif is drawn, and nothing more is fetched.
        val notifiedBefore = notified
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "\"Google Sans\", sans-serif")
        drain()
        assertEquals(listOf("$base/local/fonts.css"), fetched)
        assertEquals(notifiedBefore, notified)
    }

    @Test
    fun aCardsOwnFamilyComesFromItsContext() {
        css("fonts.css", "@font-face { font-family: Pacifico; src: url(p.ttf) }")
        font("p.ttf", "pacifico.ttf")
        configure("fonts.css")
        val card = VitroFontContext(activity, "Pacifico, cursive")
        VitroFonts.typeface(card, 400, 14f)
        drain()
        val inCard = VitroFonts.typeface(card, 400, 14f)
        assertNotEquals(VitroFonts.system(400), inCard)
        // Outside the card, the theme's font.
        assertSame(VitroFonts.system(400), VitroFonts.typeface(activity, 400, 14f))
        // A card inside that card, on a wrapper of its context, inherits it.
        assertSame(inCard, VitroFonts.typeface(android.view.ContextThemeWrapper(card, 0), 400, 14f))
    }

    @Test
    fun anImportedSheetAndAWoffFont() {
        css("fonts.css", "@import url(\"more/bitter.css\");")
        css("more/bitter.css", "@font-face { font-family: Bitter; src: url(bitter.woff) format('woff'); font-weight: 100 900 }")
        font("more/bitter.woff", "bitter-vf.woff")
        configure("fonts.css")
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "Bitter")
        drain()
        val regular = VitroFonts.typeface(activity, 400, 14f, fontFamily = "Bitter")
        val bold = VitroFonts.typeface(activity, 700, 14f, fontFamily = "Bitter")
        assertNotEquals(VitroFonts.system(400), regular)
        // A variable font: 700 is the font's own bold instance, not a synthesized one, and draws wider.
        assertTrue(width(bold) > width(regular) + 1f)
        assertTrue(File(cache, "vitro-fonts").listFiles()!!.any { it.name.endsWith(".font") })
    }

    @Test
    fun aRestartDrawsFromDiskWithNoRequest() {
        css("fonts.css", "@font-face { font-family: Pacifico; src: url(p.ttf) }")
        font("p.ttf", "pacifico.ttf")
        configure("fonts.css")
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "Pacifico")
        drain()
        // A new run: everything forgotten but the disk.
        WebFonts.reset()
        fetched.clear()
        configure("fonts.css")
        drain()
        val tf = VitroFonts.typeface(activity, 400, 14f, fontFamily = "Pacifico")
        assertNotEquals("ready before the first view asks", VitroFonts.system(400), tf)
        assertTrue("the font itself comes from disk: $fetched", "$base/local/p.ttf" !in fetched)
        drain()
        // The sheet is read again once, in the background, in case it changed.
        assertEquals(listOf("$base/local/fonts.css"), fetched)
    }

    private fun warmBrand(onCheck: () -> WebFonts.Fetched?) {
        css("fonts.css", """
            @font-face { font-family: Brand; src:url(warm.ttf) }
            @font-face { font-family: New; src:url(new.ttf) }
        """.trimIndent())
        font("warm.ttf", "comic-neue-400.ttf")
        font("new.ttf", "pacifico.ttf")
        WebFonts.fetcher = WebFonts.Fetcher { url, _, validators ->
            fetched += url
            if (validators.isNotEmpty()) onCheck()
            else served[url]?.let { WebFonts.Fetched(it, url, mapOf("If-None-Match" to "\"one\"")) }
        }
        configure("fonts.css")
        WebFonts.lookup("Brand", 400, false)
        drain()
        WebFonts.reset()
        configure("fonts.css")
        drain()
        fetched.clear()
    }

    private fun brand() = (WebFonts.lookup("Brand", 400, false) as WebFonts.Lookup.Ready).typeface

    @Test
    fun aWarmSubsetRefreshRebuildsOnlyCompositesUsingThatFile() {
        fun family(name: String, latin: String) = """
            @font-face {font-family: $name;src:url(greek.ttf);unicode-range:U+0370-03FF}
            @font-face {font-family: $name;src:$latin;unicode-range:U+0-FF}
        """.trimIndent()
        css("fonts.css", listOf(
            family("Brand", "url(shared.ttf)"),
            family("Alias", "url(shared.ttf), url(extra.ttf)"),
            family("Other", "url(other.ttf)"),
        ).joinToString("\n"))
        font("shared.ttf", "comic-neue-400.ttf")
        font("other.ttf", "comic-neue-700.ttf")
        served["$base/local/greek.ttf"] = File(RepoFiles.root, "core/src/main/res/font/inter.ttf").readBytes()
        val checks = mutableListOf<String>()
        WebFonts.fetcher = WebFonts.Fetcher { url, _, headers ->
            if (headers.isEmpty()) served[url]?.let { WebFonts.Fetched(it, url, mapOf("If-None-Match" to "one")) }
            else {
                checks += url.substringAfterLast('/')
                if (url.endsWith("/shared.ttf")) WebFonts.Fetched(File(fonts, "pacifico.ttf").readBytes(), url)
                else WebFonts.Fetched(ByteArray(0), url, notModified = true)
            }
        }
        val families = listOf("Brand", "Alias", "Other")
        fun lookup(name: String) = WebFonts.lookup(name, 400, false)
        fun resolved(): List<Typeface> {
            families.forEach { lookup(it) }
            drainLoader()
            return families.map { (lookup(it) as WebFonts.Lookup.Ready).typeface }
        }
        configure("fonts.css")
        resolved()
        WebFonts.reset()
        configure("fonts.css")
        drainLoader()
        val before = resolved()
        drain()
        assertEquals(listOf("greek.ttf", "other.ttf", "shared.ttf"), checks.sorted())
        assertSame("unrelated composite remains ready", before[2], (lookup("Other") as? WebFonts.Lookup.Ready)?.typeface)
        val after = resolved()
        for (i in 0..1) {
            assertNotSame(before[i], after[i])
            assertNotEquals(width(before[i]), width(after[i]))
        }
        assertSame(before[2], after[2])
        assertTrue(conditionalJobs.isEmpty())
    }

    @Test
    fun anAbandonedSubsetCannotPublishItsPendingRefresh() {
        css("fonts.css", """
            @font-face {font-family: Seed;src:url(old.ttf)}
            @font-face {font-family: Mixed;src:url(latin.ttf);unicode-range:U+0-FF}
            @font-face {font-family: Mixed;src:url(missing.ttf);unicode-range:U+0370-03FF}
            @font-face {font-family: Mixed;src:url(old.ttf);unicode-range:U+0400-04FF}
        """.trimIndent())
        font("old.ttf", "comic-neue-400.ttf")
        font("latin.ttf", "comic-neue-700.ttf")
        WebFonts.fetcher = WebFonts.Fetcher { url, _, _ ->
            served[url]?.let { WebFonts.Fetched(it, url, mapOf("If-None-Match" to "one")) }
        }
        configure("fonts.css")
        WebFonts.lookup("Seed", 400, false)
        drain()
        val old = File(cache, "vitro-fonts").listFiles()!!.single { it.extension == "font" }
        val original = old.readBytes()
        WebFonts.reset()
        configure("fonts.css")
        drain()
        font("old.ttf", "pacifico.ttf")
        WebFonts.lookup("Mixed", 400, false)
        drainLoader() // The missing source leaves only the Latin fallback in use.
        drain()
        assertArrayEquals(original, old.readBytes())
    }

    @Test
    fun twoFamiliesSharingOneFileAdoptOneRefresh() {
        css("fonts.css", """
            @font-face { font-family: Brand; src:url(shared.ttf) }
            @font-face { font-family: Alias; src:url(shared.ttf), url(extra.ttf) }
        """.trimIndent())
        font("shared.ttf", "comic-neue-400.ttf")
        val update = File(fonts, "pacifico.ttf").readBytes()
        var checks = 0
        WebFonts.fetcher = WebFonts.Fetcher { url, _, headers ->
            if (headers.isEmpty()) served[url]?.let { WebFonts.Fetched(it, url, mapOf("If-None-Match" to "one")) }
            else WebFonts.Fetched(if (++checks == 1) update else served.getValue(url), url)
        }
        configure("fonts.css")
        WebFonts.lookup("Brand", 400, false)
        drain()
        WebFonts.reset()
        configure("fonts.css")
        drain()
        fun alias() = (WebFonts.lookup("Alias", 400, false) as WebFonts.Lookup.Ready).typeface
        val original = width(brand())
        // Hold publication until the alias asks, then drain all loader writes before the UI adopts them.
        conditionalJobs.single().run()
        conditionalJobs.clear()
        posted.removeAt(0).run()
        assertEquals(original, width(alias()), 0f)
        drain()
        assertEquals("one check per file through settlement", 1, checks)
        assertNotEquals(original, width(brand()))
        assertEquals(width(brand()), width(alias()), 0f)
        val disk = File(cache, "vitro-fonts").listFiles()!!.single { it.extension == "font" }
        assertArrayEquals(update, disk.readBytes())
        assertEquals(width(brand()), width(Typeface.createFromFile(disk)), 0f)
    }

    @Test
    fun aRejectedRefreshLeavesOtherOfflineEntriesIntact() {
        // A TrueType signature and a truncated directory pass conversion but fail Android validation.
        val invalid = ByteArray(512 * 1024).apply { this[1] = 1 }
        warmBrand { WebFonts.Fetched(invalid, "$base/local/warm.ttf") }
        val dir = File(cache, "vitro-fonts")
        val room = WebFonts.MAX_DISK_BYTES - dir.listFiles()!!.sumOf { it.length() }
        val other = File(dir, "other.font")
        java.io.RandomAccessFile(other, "rw").use { it.setLength(room) }
        other.setLastModified(1_000L)
        val original = brand()
        drain()
        assertSame(original, brand())
        assertEquals(room, other.length())
        assertFalse(dir.listFiles()!!.any { it.extension == "part" })
    }

    @Test
    fun aFailedCheckBetweenDroppingAndReloadingTheSameSourceDoesNotStrandIt() {
        var checks = 0
        warmBrand {
            checks++
            null
        }
        css("fonts.css", "@font-face { font-family: Brand; src:url(warm.ttf),url(extra.ttf) }")
        brand()
        // The new source list drops the old key before the failed request comes back.
        drainLoader()
        drain()
        assertEquals(1, checks)
        assertSame(WebFonts.Lookup.Loading, WebFonts.lookup("Brand", 400, false))
        drain()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(30))
        brand()
        drain()
        assertEquals(2, checks)
    }

    @Test
    fun aReloadedSourceGetsItsOwnCheckWhileThePreviousAnswerIsInFlight() {
        var checks = 0
        warmBrand {
            if (++checks == 1) WebFonts.Fetched(File(fonts, "pacifico.ttf").readBytes(), "$base/local/warm.ttf")
            else WebFonts.Fetched(byteArrayOf(), "$base/local/warm.ttf", notModified = true)
        }
        css("fonts.css", "@font-face { font-family: Brand; src:url(warm.ttf),url(extra.ttf) }")
        brand()
        drainLoader()
        assertSame(WebFonts.Lookup.Loading, WebFonts.lookup("Brand", 400, false))
        drainLoader()
        val successor = brand()
        assertEquals("a new owner must not inherit the old request", 2, conditionalJobs.size)
        drain()
        assertSame("the old response must not replace the new owner's face", successor, brand())
    }

    private fun queueRefreshBehindSheetChange(publishBeforeDrop: Boolean = false): File {
        val update = File(fonts, "pacifico.ttf").readBytes()
        warmBrand { WebFonts.Fetched(update, "$base/local/warm.ttf") }
        css("fonts.css", """
            @font-face { font-family: Alias; src:url(warm.ttf),url(extra.ttf) }
            @font-face { font-family: New; src:url(new.ttf) }
        """.trimIndent())
        brand()
        conditionalJobs.removeAt(0).run()
        posted.removeAt(0).run() // Queue the refresh behind the sheet read.
        queued.removeAt(0).run()
        if (publishBeforeDrop) queued.removeAt(0).run()
        posted.removeAt(0).run() // Drop Brand while the refresh or its adoption is queued.
        return File(cache, "vitro-fonts").listFiles()!!.single { it.extension == "font" }
    }

    private fun fillCache(): File {
        val dir = File(cache, "vitro-fonts")
        val room = WebFonts.MAX_DISK_BYTES - dir.listFiles()!!.sumOf { it.length() }
        val offline = File(dir, "offline.font")
        java.io.RandomAccessFile(offline, "rw").use { it.setLength(room) }
        return offline
    }

    @Test
    fun aDisownedRefreshCannotEvictOfflineFilesOrReplaceTheFont() {
        val file = queueRefreshBehindSheetChange()
        val original = file.readBytes()
        val offline = fillCache().apply { setLastModified(1_000L) }
        drain()
        assertTrue("obsolete refresh evicted an offline font", offline.isFile)
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun aDisownedRefreshLeavesTheFileEvictable() {
        val file = queueRefreshBehindSheetChange()
        drain()
        fillCache()
        file.setLastModified(1_000L)
        WebFonts.lookup("New", 400, false)
        drain()
        assertTrue(WebFonts.lookup("New", 400, false) is WebFonts.Lookup.Ready)
        assertFalse("a queued refresh pinned its abandoned font", file.exists())
    }

    @Test
    fun aDisownedRefreshCannotReleaseASuccessorLoadPin() {
        val file = queueRefreshBehindSheetChange(publishBeforeDrop = true)
        assertSame(WebFonts.Lookup.Loading, WebFonts.lookup("Alias", 400, false))
        // The loader reads and pins Alias before the main thread handles the abandoned refresh.
        queued.removeAt(0).run()
        drain()
        fillCache()
        file.setLastModified(1_000L)
        WebFonts.lookup("New", 400, false)
        drain()
        assertTrue(WebFonts.lookup("New", 400, false) is WebFonts.Lookup.Ready)
        assertTrue("the new owner still needs the same path", file.isFile)
    }

    @Test
    fun aQueuedReplacementCannotOverwriteARefillOfTheSamePath() {
        val response = File(fonts, "pacifico.ttf").readBytes()
        warmBrand { WebFonts.Fetched(response, "$base/local/warm.ttf") }
        val original = brand()
        // Let the response queue its publish, then simulate a refill before the loader commits it.
        conditionalJobs.removeAt(0).run()
        posted.removeAt(0).run()
        val file = File(cache, "vitro-fonts").listFiles()!!.single { it.extension == "font" }
        val refill = file.readBytes().apply { this[lastIndex] = (last() + 1).toByte() }
        file.writeBytes(refill)
        drain()
        assertArrayEquals(refill, file.readBytes())
        assertSame(original, brand())
    }

    @Test
    fun aResetDuringDownloadDoesNotEvictTheNextDashboardsFiles() {
        val dir = File(cache, "vitro-fonts").apply { mkdirs() }
        val offline = File(dir, "offline.font")
        configure("fonts.css")
        drain()
        WebFonts.fetcher = WebFonts.Fetcher { url, _, _ ->
            WebFonts.reset()
            java.io.RandomAccessFile(offline, "rw").use { it.setLength(WebFonts.MAX_DISK_BYTES) }
            WebFonts.Fetched("/* old dashboard */".toByteArray(), url)
        }
        WebFonts.lookup("Brand", 400, false)
        drain()
        assertTrue(offline.isFile)
    }

    @Test
    fun validatorsDoNotFollowAFileRewrittenOutsideTheCache() {
        warmBrand { error("a stale validator was sent") }
        val file = File(cache, "vitro-fonts").listFiles()!!.single { it.extension == "font" }
        assertNotNull(FontValidators.read(file))
        // The previous writer could replace just the bytes, even with a file of exactly the same size.
        val bytes = file.readBytes()
        bytes[bytes.lastIndex] = (bytes.last() + 1).toByte()
        file.writeBytes(bytes)
        assertNull(FontValidators.read(file))
    }

    private fun warmBrandWithExtraLineGap() {
        val update = File(fonts, "comic-neue-400.ttf").readBytes()
        val b = ByteBuffer.wrap(update)
        val os2 = (0 until b.getShort(4).toInt()).map { 12 + 16 * it }.single { b.getInt(it) == 0x4f532f32 }
        val gap = b.getInt(os2 + 8) + 72
        val metrics = requireNotNull(Sfnt.metrics(update))
        b.putShort(gap, (metrics.typoLineGap + metrics.unitsPerEm).toShort())
        warmBrand { WebFonts.Fetched(update, "$base/local/warm.ttf") }
    }

    @Test
    fun aClockWithANormalDateLineCentersUsingTheRefreshedGap() {
        warmBrandWithExtraLineGap()
        val ctx = chartTestContext(0L)
        val config = LovelaceParser.parseCard(JSONObject("""{
            "type":"clock", "time_format":"24", "date_format":["year-numeric"],
            "card_mod":{"style":{"hui-clock-card-digital$":"div.date { font-family: Brand; font-size: 40px; line-height: normal; }"}}
        }"""))
        fun colonY(): Float {
            val clock = ClockCardView(ctx, config)
            clock.renderAt(java.util.Date(0))
            fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
            clock.measure(exact(500), exact(300))
            clock.layout(0, 0, 500, 300)
            val colon = ParityViews.all(clock).filterIsInstance<TextView>().single { it.text.toString() == ":" }
            return generateSequence<View>(colon) { it.parent as? View }.sumOf { it.y.toDouble() }.toFloat()
        }
        val before = colonY()
        drain()
        // The centered stack grows one em below the digits, lifting them by half an em.
        assertEquals(20f * ctx.dp, before - colonY(), 1f)
    }

    @Test
    fun replacingOnlyTheLineGapChangesMarkdownLineHeight() {
        warmBrandWithExtraLineGap()
        val style = MdStyle().apply { fontFamily = "Brand"; fontSize = 40f }
        fun height(weight: Int): Int {
            style.fontWeight = weight
            val line = MarkdownRenderer.cssLine(activity, 1f, "Brand", style)
            line.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            return line.measuredHeight
        }
        val old = brand()
        val before = height(400)
        assertTrue(CssLineBoxSpan.hasWebFace(old))
        drain()
        assertNotSame(old, brand())
        assertFalse("the replaced face was retired", CssLineBoxSpan.hasWebFace(old))
        val after = height(400)
        assertTrue("one extra em of line gap: $before to $after", after >= before + 38)
        assertEquals("synthetic bold uses the same metrics", after, height(700))
    }

    @Test
    fun aNewFaceCanFinishWhileAWarmFaceWaitsForTheNetwork() {
        var checks = 0
        warmBrand {
            checks++
            null
        }
        brand()
        WebFonts.lookup("New", 400, false)
        // Only let the loader run. A conditional check could be offline for its whole deadline.
        drainLoader()
        assertTrue(WebFonts.lookup("New", 400, false) is WebFonts.Lookup.Ready)
        assertEquals(0, checks)
        drain()
        assertEquals(1, checks)
    }

    @Test
    fun aCachedFaceRecoversAfterNetworkFailureWithoutResetOrARetryPerDraw() {
        var checks = 0
        warmBrand {
            checks++
            if (checks == 1) null else WebFonts.Fetched(File(fonts, "pacifico.ttf").readBytes(), "$base/local/warm.ttf")
        }
        val before = notified
        val old = brand()
        drain()
        repeat(5) {
            assertSame(old, brand())
            drain()
        }
        assertEquals(1, checks)
        assertEquals(before, notified)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(1))
        assertSame(old, brand())
        drain()
        assertEquals(2, checks)
        assertNotEquals(width(old), width(brand()))
        assertEquals(before + 1, notified)
    }

    @Test
    fun failedChecksBackOffToFiveMinutesAndOnlyRetryWhenUsed() {
        var attempts = 0
        warmBrand {
            attempts++
            null
        }
        val original = brand()
        drain()
        listOf(30L, 60L, 120L, 240L, 300L, 300L).forEachIndexed { i, delay ->
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(delay - 1))
            assertSame(original, brand())
            drain()
            assertEquals(i + 1, attempts)
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
            drain()
            assertEquals("no timer", i + 1, attempts)
            assertSame(original, brand())
            drain()
            assertEquals(i + 2, attempts)
        }
    }

    @Test
    fun resetDuringTheCheckCannotChangeTheNextSessionsFile() {
        var checks = 0
        warmBrand {
            checks++
            WebFonts.reset()
            WebFonts.Fetched(File(fonts, "pacifico.ttf").readBytes(), "$base/local/warm.ttf")
        }
        val old = brand()
        drain()
        assertEquals(1, checks)
        configure("fonts.css")
        drain()
        assertEquals(width(old), width(brand()), 0f)
    }

    @Test
    fun redirectDoesNotForwardConditionalHeaders() {
        val server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        val seen = java.util.concurrent.ConcurrentLinkedQueue<String>()
        server.createContext("/start") { exchange ->
            seen += "start"
            exchange.responseHeaders.add("Location", "/end")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/end") { exchange ->
            seen += "end: " + exchange.requestHeaders.getFirst("If-None-Match")
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        try {
            val url = "http://localhost:${server.address.port}/start"
            realFetcher.fetch(url, 256, mapOf("If-None-Match" to "\"first\""))
            assertEquals(listOf("start"), seen.toList())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun validatorsRoundTripOnlyPrintableBoundedHeaderValues() {
        val file = File(cache, "cached.font").apply { writeBytes(byteArrayOf(1)) }
        val data = FontValidators.metadata(file)
        val values = mapOf("If-None-Match" to "\"abc\"", "If-Modified-Since" to "Wed, 21 Oct 2015 07:28:00 GMT")
        data.writeBytes(checkNotNull(FontValidators.encode(values, file.readBytes())))
        assertEquals(values, FontValidators.read(file)?.headers)
        val digest = data.readText().substringBefore('\n')
        for (invalid in listOf("single", "one\ntwo\nthree", "invalid\tvalue\n", "x".repeat(2048) + "\n")) {
            data.writeText("$digest\n$invalid")
            assertNull(FontValidators.read(file))
        }
        assertNull(FontValidators.encode(mapOf("If-None-Match" to "x".repeat(2048)), file.readBytes()))
    }

    @Test
    fun cachedFontsRevalidateOnceOnUseAndOnlySwapForUsableReplacements() {
        val server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        val requests = java.util.concurrent.ConcurrentLinkedQueue<Pair<String?, String?>>()
        val date = "Wed, 21 Oct 2015 07:28:00 GMT"
        server.createContext("/local/fonts.css") { exchange ->
            val sheet = "@font-face {font-family: Brand; src: url(brand.ttf)}".toByteArray()
            exchange.sendResponseHeaders(200, sheet.size.toLong())
            exchange.responseBody.use { it.write(sheet) }
        }
        server.createContext("/local/brand.ttf") { exchange ->
            val headers = exchange.requestHeaders
            requests.add(headers.getFirst("If-None-Match") to headers.getFirst("If-Modified-Since"))
            val bytes = when (requests.size) {
                1 -> File(fonts, "pacifico.ttf").readBytes()
                2 -> null
                3 -> byteArrayOf(0, 1, 0, 0) // Truncated sfnt. Keep the old face and its validator.
                else -> File(fonts, "comic-neue-400.ttf").readBytes()
            }
            if (bytes == null) {
                exchange.sendResponseHeaders(304, -1)
                exchange.close()
            } else {
                if (requests.size == 1) exchange.responseHeaders.add("ETag", "\"one\"")
                exchange.responseHeaders.add("Last-Modified", date)
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        server.start()
        try {
            WebFonts.fetcher = realFetcher
            fun restart() {
                WebFonts.reset()
                val resource = LovelaceResource("/local/fonts.css", "css")
                WebFonts.configure("http://localhost:${server.address.port}", listOf(resource), cache)
                drain()
            }
            fun face() = (WebFonts.lookup("Brand", 400, false) as WebFonts.Lookup.Ready).typeface
            restart()
            WebFonts.lookup("Brand", 400, false)
            drain()
            val original = width(face())
            repeat(3) { i ->
                restart()
                assertEquals("preload is offline", i + 1, requests.size)
                val previous = notified
                assertEquals(original, width(face()), 0f)
                face()
                drain()
                assertEquals(i + 2, requests.size)
                assertEquals("\"one\"" to date, requests.last())
                assertEquals("only a valid change redraws", if (i == 2) 1 else 0, notified - previous)
                if (i < 2) {
                    org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(10))
                    assertEquals(original, width(face()), 0f)
                    drain()
                    assertEquals("304 and malformed fonts are terminal", i + 2, requests.size)
                }
            }
            val updated = width(face())
            assertNotEquals(original, updated)
            restart()
            assertEquals(updated, width(face()), 0f)
            drain()
            assertEquals(null to date, requests.last())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun overlappingSubsetsUseTheLastMatchingFaceInEitherOrder() {
        val latin = "src:url(latin.ttf);unicode-range:U+0000-00FF"
        val extended = "src:url(extended.ttf);unicode-range:U+00E9,U+0100-017F"
        css("fonts.css", """
            @font-face {font-family: Forward; $latin}
            @font-face {font-family: Forward; $extended}
            @font-face {font-family: Reverse; $extended}
            @font-face {font-family: Reverse; $latin}
        """.trimIndent())
        font("latin.ttf", "comic-neue-400.ttf")
        font("extended.ttf", "pacifico.ttf")
        configure("fonts.css")
        fun resolve(name: String) = VitroFonts.typeface(activity, 400, 40f, fontFamily = name)
        fun measure(tf: Typeface) = Paint().apply { typeface = tf; textSize = 40f }.measureText("éééé")
        val first = measure(Typeface.createFromFile(File(fonts, "comic-neue-400.ttf")))
        val second = measure(Typeface.createFromFile(File(fonts, "pacifico.ttf")))
        assertNotEquals(first, second)
        resolve("Forward")
        resolve("Reverse")
        drain()
        val face = resolve("Forward")
        assertEquals(second, measure(face), 0f)
        assertEquals(first, measure(resolve("Reverse")), 0f)
        assertSame(face, resolve("Forward"))
        assertSame(face, VitroFonts.typeface(activity, 400, 18f, fontFamily = "Forward"))
        assertTrue("rebind does not rebuild", queued.isEmpty())
    }

    @Test
    fun aLargeSplitFamilyFallsBackToItsUsualLatinFaceWithoutLoadingAPartialSet() {
        val extras = (1..WebFonts.MAX_FACES).joinToString("\n") {
            "@font-face {font-family: Large; src:url($it.ttf); unicode-range: U+0${400 + it}}"
        }
        css("fonts.css", "@font-face {font-family: Large; src:url(l.ttf); unicode-range: U+0-FF}\n$extras")
        font("l.ttf", "comic-neue-400.ttf")
        configure("fonts.css")
        WebFonts.lookup("Large", 400, false)
        drain()
        assertTrue(WebFonts.lookup("Large", 400, false) is WebFonts.Lookup.Ready)
        assertEquals(listOf("$base/local/fonts.css", "$base/local/l.ttf"), fetched)
    }

    @Test
    fun uncoveredCharactersKeepTheGenericFallbackOfTheFontList() {
        css("fonts.css", """
            @font-face {font-family: Latin;src:url(latin.ttf);unicode-range:U+0-FF}
            @font-face {font-family: Latin;src:url(extra.ttf);unicode-range:U+00E9}
        """.trimIndent())
        font("latin.ttf", "comic-neue-400.ttf")
        font("extra.ttf", "pacifico.ttf")
        configure("fonts.css")
        fun resolve(generic: String) = VitroFonts.typeface(activity, 400, 40f, fontFamily = "Latin, $generic")
        fun greek(tf: Typeface) = Paint().apply { typeface = tf; textSize = 40f }.measureText("Ωμέγα")
        resolve("ui-serif")
        resolve("monospace")
        drain()
        assertNotEquals(greek(Typeface.SERIF), greek(Typeface.MONOSPACE))
        assertEquals(greek(Typeface.SERIF), greek(resolve("ui-serif")), 0f)
        assertEquals(greek(Typeface.MONOSPACE), greek(resolve("monospace")), 0f)
    }

    @Test
    fun aSheetRefreshRebuildsOnlyTheChangedSubsetFamilyOnTheLoader() {
        fun sheet(file: String) = css("fonts.css", """
            @font-face {font-family: A;src:url($file);unicode-range:U+00E9}
            @font-face {font-family: A;src:url(latin.ttf);unicode-range:U+0-FF}
            @font-face {font-family: B;src:url(extra.ttf);unicode-range:U+0100-017F}
            @font-face {font-family: B;src:url(latin.ttf);unicode-range:U+0-FF}
        """.trimIndent())
        fun lookup(name: String) = WebFonts.lookup(name, 400, false)
        fun ready(name: String): Typeface {
            val result = lookup(name)
            assertTrue("Expected $name to be ready, got $result", result is WebFonts.Lookup.Ready)
            return (result as WebFonts.Lookup.Ready).typeface
        }
        sheet("extra.ttf")
        font("latin.ttf", "comic-neue-400.ttf")
        font("extra.ttf", "pacifico.ttf")
        font("new.ttf", "comic-neue-400.ttf")
        configure("fonts.css")
        lookup("A")
        lookup("B")
        drain()
        WebFonts.reset()
        configure("fonts.css")
        drain()
        // The files are warm. Hold the network response until both old families are in use.
        assertSame(WebFonts.Lookup.Loading, lookup("A"))
        assertSame(WebFonts.Lookup.Loading, lookup("B"))
        val refresh = queued.removeAt(0)
        drain()
        val a = ready("A")
        val b = ready("B")
        sheet("new.ttf")
        refresh.run()
        drain()
        assertSame(b, ready("B"))
        assertSame(WebFonts.Lookup.Loading, lookup("A"))
        drain()
        assertNotSame(a, ready("A"))
        assertSame(b, ready("B"))
        assertTrue(queued.isEmpty())
    }

    @Test
    fun aLateSubsetDroppedByTheRefreshCanBeEvicted() = checkLateSubset(shared = false)

    @Test
    fun aLateSubsetSharedByAnotherSourceListStaysPinned() = checkLateSubset(shared = true)

    private fun checkLateSubset(shared: Boolean) {
        val common = """
            @font-face {font-family: Latin;src:url(latin.ttf)}
            @font-face {font-family: Shared;src:url(missing.ttf), url(old.ttf)}
            @font-face {font-family: Next;src:url(next.ttf)}
            @font-face {font-family: Mixed;src:url(latin.ttf);unicode-range:U+0-FF}
        """.trimIndent()
        css("fonts.css", common + "\n@font-face {font-family: Mixed;src:url(old.ttf);unicode-range:U+0370-03FF}")
        font("latin.ttf", "comic-neue-400.ttf")
        font("old.ttf", "pacifico.ttf")
        font("next.ttf", "comic-neue-400.ttf")
        configure("fonts.css")
        WebFonts.lookup("Latin", 400, false)
        drain()
        WebFonts.reset()
        configure("fonts.css")
        drain()

        // The refreshed sheet drops the subset while its download is still in the loader queue.
        css("fonts.css", common)
        assertSame(WebFonts.Lookup.Loading, WebFonts.lookup("Mixed", 400, false))
        if (shared) WebFonts.lookup("Shared", 400, false)
        drain()
        if (shared) assertTrue(WebFonts.lookup("Shared", 400, false) is WebFonts.Lookup.Ready)
        val dir = File(cache, "vitro-fonts")
        val old = dir.listFiles()!!.single { it.readBytes().contentEquals(served.getValue("$base/local/old.ttf")) }
        assertTrue(old.setLastModified(1000))
        // Make this the first eviction candidate. A second file can make room if the first is in use.
        java.io.RandomAccessFile(File(dir, "unused.font"), "rw").use { it.setLength(WebFonts.MAX_DISK_BYTES) }
        WebFonts.lookup("Next", 400, false)
        drain()
        assertTrue(WebFonts.lookup("Next", 400, false) is WebFonts.Lookup.Ready)
        assertEquals("only a shared file stays pinned", shared, old.exists())
    }

    @Test
    fun aFailedSetReleasesSlotsAndPinsButKeepsTheSharedFace() {
        val extras = (1 until WebFonts.MAX_FACES).joinToString("\n") {
            "@font-face {font-family: Broken; src:url($it.ttf); unicode-range: U+0${400 + it}}"
        }
        css("fonts.css", """
            @font-face {font-family: Broken;src:url(l.ttf);unicode-range:U+0-FF}
            $extras
            @font-face {font-family: Shared;src:url(l.ttf);unicode-range:U+0-FF}
            @font-face {font-family: Shared;src:url(2.ttf);unicode-range:U+00E9}
            @font-face {font-family: Next;src:url(next.ttf)}
        """.trimIndent())
        font("l.ttf", "comic-neue-400.ttf")
        font("2.ttf", "pacifico.ttf")
        val padded = File(fonts, "pacifico.ttf").readBytes().copyOf(WebFonts.MAX_FONT_BYTES)
        for (i in 3..7) served["$base/local/$i.ttf"] = padded
        served["$base/local/next.ttf"] = padded
        configure("fonts.css")
        fun lookup(name: String) = WebFonts.lookup(name, 400, false)
        lookup("Shared")
        drain()
        val shared = (lookup("Shared") as WebFonts.Lookup.Ready).typeface
        lookup("Broken")
        drain()
        assertTrue(lookup("Broken") is WebFonts.Lookup.Ready)
        assertSame("a missing subset must not reserve a slot", WebFonts.Lookup.Loading, lookup("Next"))
        drain()
        assertTrue("unreferenced files must be evictable", lookup("Next") is WebFonts.Lookup.Ready)
        assertSame(shared, (lookup("Shared") as WebFonts.Lookup.Ready).typeface)
        // A second weight needs only the composite builder, with both shared files still in memory.
        WebFonts.lookup("Shared", 500, false)
        queued.toList().also { queued.clear() }.forEach { it.run() }
        posted.toList().also { posted.clear() }.forEach { it.run() }
        assertTrue(WebFonts.lookup("Shared", 500, false) is WebFonts.Lookup.Ready)
        assertTrue(lookup("Broken") is WebFonts.Lookup.Ready)
        assertEquals(1, fetched.count { it.endsWith("/2.ttf") })
    }

    @Test
    fun anOmittedDescriptorUsesTheRequestedWeightButAnExplicit400DoesNot() {
        val inter = File(RepoFiles.root, "core/src/main/res/font/inter.ttf")
        fun family(name: String, descriptor: String) = """
            @font-face {font-family: $name;src:url(g.ttf);$descriptor unicode-range:U+0370-03FF}
            @font-face {font-family: $name;src:url(l.ttf);$descriptor unicode-range:U+0000-00FF}
        """.trimIndent()
        css("fonts.css", family("AutoWeight", "") + "\n" + family("Regular", "font-weight:400;"))
        served["$base/local/g.ttf"] = inter.readBytes()
        font("l.ttf", "pacifico.ttf")
        configure("fonts.css")
        fun face(name: String) = VitroFonts.typeface(activity, 500, 14f, fontFamily = name)
        face("AutoWeight")
        face("Regular")
        drain()
        assertEquals(greekWidth(interAt(inter, 500, 14)), greekWidth(face("AutoWeight")), 0f)
        assertEquals(greekWidth(interAt(inter, 400, 14)), greekWidth(face("Regular")), 0f)
    }

    @Test
    fun opticalSizeFollowsTheCssSizeAndReusesTheCompositeAtThatSize() {
        css("fonts.css", """
            @font-face {font-family: Mixed;src:url(g.ttf);font-weight:100 900;unicode-range:U+0370-03FF}
            @font-face {font-family: Mixed;src:url(l.ttf);font-weight:100 900;unicode-range:U+0000-00FF}
        """.trimIndent())
        val inter = File(RepoFiles.root, "core/src/main/res/font/inter.ttf")
        served["$base/local/g.ttf"] = inter.readBytes()
        font("l.ttf", "pacifico.ttf")
        configure("fonts.css")
        fun face(size: Float) = VitroFonts.typeface(activity, 500, size, fontFamily = "Mixed")
        face(14f)
        drain()
        val small = face(14f)
        face(28f)
        drain()
        val large = face(28f)
        assertEquals(greekWidth(interAt(inter, 500, 14)), greekWidth(small), 0f)
        assertEquals(greekWidth(interAt(inter, 500, 28)), greekWidth(large), 0f)
        assertSame(small, face(14f))
        assertSame(large, face(28f))
        assertTrue(queued.isEmpty())
    }

    private fun interAt(file: File, weight: Int, size: Int): Typeface =
        Typeface.Builder(file).setFontVariationSettings("'wght' $weight, 'opsz' $size").setWeight(weight).build()!!

    // A space would come from Pacifico in the composite and from Inter in the control.
    private fun greekWidth(tf: Typeface) =
        Paint().apply { typeface = tf; textSize = 64f }.measureText("ΩμέγαΩμέγα")

    @Test
    fun aDeclaredWeightRangeVariesTheGreekFileAtTheRequestedWeight() {
        css("fonts.css", """
            @font-face {font-family: Mixed;src:url(g.ttf);font-weight:100 900;unicode-range:U+0370-03FF}
            @font-face {font-family: Mixed;src:url(l.ttf);font-weight:100 900;unicode-range:U+0000-00FF}
        """.trimIndent())
        val inter = File(RepoFiles.root, "core/src/main/res/font/inter.ttf")
        served["$base/local/g.ttf"] = inter.readBytes()
        font("l.ttf", "pacifico.ttf")
        configure("fonts.css")
        fun resolve() = WebFonts.lookup("Mixed", 500, false)
        resolve()
        drain()
        fun widthOf(tf: Typeface) = Paint().apply { typeface = tf; textSize = 64f }.measureText("Ωμέγα Ωμέγα")
        val medium = Typeface.Builder(inter).setFontVariationSettings("'wght' 500").setWeight(500).build()!!
        assertNotEquals(widthOf(Typeface.createFromFile(inter)), widthOf(medium))
        assertEquals(widthOf(medium), widthOf((resolve() as WebFonts.Lookup.Ready).typeface), 0f)
    }

    @Test
    fun anOverBudgetSubsetUsesTheUsualFaceEvenWhenOtherSubsetsAreReady() {
        val padded = File(fonts, "pacifico.ttf").readBytes().copyOf(WebFonts.MAX_FONT_BYTES)
        val extras = (1..7).joinToString("\n") {
            served["$base/local/$it.ttf"] = padded
            "@font-face {font-family: Large; src:url($it.ttf); unicode-range: U+00E9}"
        }
        css("fonts.css", "@font-face {font-family: Large;src:url(l.ttf);unicode-range:U+0-FF}\n$extras")
        font("l.ttf", "comic-neue-400.ttf")
        configure("fonts.css")
        WebFonts.lookup("Large", 400, false)
        drain()
        val face = (WebFonts.lookup("Large", 400, false) as WebFonts.Lookup.Ready).typeface
        assertEquals(width(Typeface.createFromFile(File(fonts, "comic-neue-400.ttf"))), width(face), 0f)
        assertTrue(cache.walk().filter { it.isFile }.sumOf { it.length() } <= WebFonts.MAX_DISK_BYTES)
        assertTrue(fetched.contains("$base/local/1.ttf"))
    }

    @Test
    @Config(sdk = [28])
    fun olderAndroidKeepsTheOrdinaryLatinFace() {
        css("fonts.css", """
            @font-face {font-family: Old;src:url(greek.ttf);unicode-range:U+0370-03FF}
            @font-face {font-family: Old;src:url(latin.ttf);unicode-range:U+0-FF}
        """.trimIndent())
        font("latin.ttf", "comic-neue-400.ttf")
        configure("fonts.css")
        WebFonts.lookup("Old", 400, false)
        drain()
        assertTrue(WebFonts.lookup("Old", 400, false) is WebFonts.Lookup.Ready)
        assertEquals(listOf("$base/local/fonts.css", "$base/local/latin.ttf"), fetched)
    }

    @Test
    fun aMixedLabelUsesBothSubsetFilesAndKeepsTheTypefaceAcrossOtherLoads() {
        css("fonts.css", """
            @font-face {font-family: Mixed;src:url(greek.ttf);unicode-range:U+0370-03FF}
            @font-face {font-family: Mixed;src:url(latin.ttf);unicode-range:U+0000-00FF}
            @font-face {font-family: Other;src:url(other.ttf)}
        """.trimIndent())
        font("latin.ttf", "pacifico.ttf")
        font("other.ttf", "comic-neue-400.ttf")
        val inter = File(RepoFiles.root, "core/src/main/res/font/inter.ttf")
        served["$base/local/greek.ttf"] = inter.readBytes()
        configure("fonts.css")
        fun resolve() = VitroFonts.typeface(activity, 400, 40f, fontFamily = "Mixed, serif")
        fun measure(tf: Typeface, text: String) = Paint().apply { typeface = tf; textSize = 40f }.measureText(text)
        resolve()
        drain()
        val face = resolve()
        assertEquals(measure(interAt(inter, 400, 40), "Ωμέγα"), measure(face, "Ωμέγα"), 0f)
        assertEquals(measure(Typeface.createFromFile(File(fonts, "pacifico.ttf")), "Cafe"), measure(face, "Cafe"), 0f)
        assertTrue(fetched.contains("$base/local/greek.ttf"))
        WebFonts.lookup("Other", 400, false)
        drain()
        assertSame(face, resolve())
        assertTrue(queued.isEmpty())
    }

    @Test
    fun aFontPastTheCapOrNotAFontDrawsTheFallback() {
        css("fonts.css", "@font-face { font-family: Big; src: url(big.ttf) } @font-face { font-family: Html; src: url(page.ttf) }")
        served["$base/local/big.ttf"] = ByteArray(WebFonts.MAX_FONT_BYTES + 1)
        served["$base/local/page.ttf"] = "<html>Not found</html>".toByteArray()
        configure("fonts.css")
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "Big, Html, serif")
        drain()
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "Big, Html, serif")
        drain()
        // Both failed: the next family, and no second request for either.
        assertSame(VitroFonts.typeface(activity, 400, 14f, fontFamily = "serif"), VitroFonts.typeface(activity, 400, 14f, fontFamily = "Big, Html, serif"))
        assertEquals(1, fetched.count { it.endsWith("big.ttf") })
        assertEquals(1, fetched.count { it.endsWith("page.ttf") })
    }

    @Test
    fun noMoreThanTheCapOfFaces() {
        val rules = (1..WebFonts.MAX_FACES + 3).joinToString(" ") { "@font-face { font-family: F$it; src: url(f$it.ttf) }" }
        css("fonts.css", rules)
        (1..WebFonts.MAX_FACES + 3).forEach { font("f$it.ttf", "comic-neue-400.ttf") }
        configure("fonts.css")
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "F1")
        drain()
        (1..WebFonts.MAX_FACES + 3).forEach { VitroFonts.typeface(activity, 400, 14f, fontFamily = "F$it") }
        drain()
        assertEquals(WebFonts.MAX_FACES, fetched.count { it.endsWith(".ttf") })
    }

    @Test
    fun aDifferentServerForgetsTheFonts() {
        css("fonts.css", "@font-face { font-family: Pacifico; src: url(p.ttf) }")
        font("p.ttf", "pacifico.ttf")
        configure("fonts.css")
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "Pacifico")
        drain()
        val first = VitroFonts.typeface(activity, 400, 14f, fontFamily = "Pacifico, sans-serif")
        assertNotSame(VitroFonts.system(400), first)
        WebFonts.configure("http://192.0.2.20:8123", emptyList(), cache)
        assertSame(VitroFonts.system(400), VitroFonts.typeface(activity, 400, 14f, fontFamily = "Pacifico, sans-serif"))
        // A server whose sheet names Pacifico too, from its own file: its face loads, never the first server's.
        val other = "http://192.0.2.21:8123"
        served["$other/local/fonts.css"] = "@font-face { font-family: Pacifico; src: url(p.ttf) }".toByteArray()
        served["$other/local/p.ttf"] = File(fonts, "comic-neue-400.ttf").readBytes()
        WebFonts.configure(other, listOf(LovelaceResource("/local/fonts.css", "css")), cache)
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "Pacifico, sans-serif")
        drain()
        val second = VitroFonts.typeface(activity, 400, 14f, fontFamily = "Pacifico, sans-serif")
        assertTrue("$other/local/p.ttf" in fetched)
        assertNotSame(first, second)
        assertNotSame(VitroFonts.system(400), second)
    }

    @Test
    fun aCardsFontContextKeepsEverythingElse() {
        // withFontFamily copies the context: the very same session, and a scope where every field but the Android
        // context (and the density read from it) is the very same object, so a field added to either later can't be
        // dropped silently for cards with a font.
        val ctx = dev.glassworks.engine.vitro.ui.VitroCardContext(
            context = activity,
            haBase = base,
            store = dev.glassworks.engine.vitro.data.EntityStore(),
            theme = dev.glassworks.engine.vitro.theme.ThemeResolver.resolve(dev.glassworks.engine.vitro.theme.ThemeCatalog(), true),
            resources = emptyList(),
            accessToken = { null },
            callService = { _, _, _, _ -> },
            callServiceThen = { _, _, _, _, done -> done(true) },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
        ).apply { cardVars = mapOf("x" to "1"); cardLayout = "grid"; viewType = "sections" }
        val copy = ctx.withFontFamily("Pacifico")
        assertEquals("Pacifico", (copy.context as VitroFontContext).fontFamily)
        assertSame("the session is shared", ctx.session, copy.session)
        val own = setOf("context", "dp")
        val scopeFields = ctx.scope.javaClass.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
        assertTrue(scopeFields.any { it.name == "cardVars" } && scopeFields.any { it.name == "build" })
        for (f in scopeFields) {
            if (f.name in own) continue
            f.isAccessible = true
            assertSame("CardScope.${f.name} is copied", f.get(ctx.scope), f.get(copy.scope))
        }
    }

    @Test
    fun woffUnwrapsToTheSfntItWraps() {
        val woff = File(fonts, "bitter-vf.woff").readBytes()
        assertEquals(Sfnt.Kind.WOFF, Sfnt.kind(woff))
        val sfnt = Sfnt.toSfnt(woff)
        assertNotNull(sfnt)
        val b = ByteBuffer.wrap(sfnt!!)
        assertEquals(0x00010000, b.getInt(0))
        val n = b.getShort(4).toInt()
        assertTrue(n > 5)
        // Every table is where the directory says, and its bytes sum to the checksum the WOFF carried over.
        for (i in 0 until n) {
            val dir = 12 + 16 * i
            val tag = String(sfnt, dir, 4)
            val offset = b.getInt(dir + 8)
            val length = b.getInt(dir + 12)
            assertEquals(0, offset % 4)
            var sum = 0L
            var p = offset
            while (p < offset + length) {
                var word = 0L
                for (k in 0 until 4) word = (word shl 8) or (if (p + k < offset + length) (sfnt[p + k].toLong() and 0xFF) else 0L)
                // `head`'s checksum is taken with checkSumAdjustment (bytes 8..11) as zero.
                if (tag == "head" && p - offset == 8) word = 0
                sum = (sum + word) and 0xFFFFFFFFL
                p += 4
            }
            assertEquals("checksum of $tag", b.getInt(dir + 4).toLong() and 0xFFFFFFFFL, sum)
        }
        // Android loads it.
        val file = File(cache, "bitter.ttf").apply { writeBytes(sfnt) }
        assertNotEquals(width(Typeface.DEFAULT), width(Typeface.createFromFile(file)), 0.5f)
    }

    /** A WOFF 1.0 with [tables] (tag, data placed at its own offset, the length the sfnt table has). */
    private fun woffOf(tables: List<Triple<String, Int, ByteArray>>, origLengths: List<Int>? = null): ByteArray {
        val end = tables.maxOf { it.second + it.third.size }
        val b = ByteBuffer.allocate(end)
        b.putInt(0, 0x774F4646); b.putInt(4, 0x00010000); b.putInt(8, end); b.putShort(12, tables.size.toShort())
        b.putInt(16, 12 + 16 * tables.size + tables.sumOf { (it.third.size + 3) and 3.inv() } + 64)
        tables.forEachIndexed { i, (tag, offset, data) ->
            val e = 44 + 20 * i
            b.putInt(e, ByteBuffer.wrap(tag.toByteArray()).int); b.putInt(e + 4, offset); b.putInt(e + 8, data.size)
            b.putInt(e + 12, origLengths?.get(i) ?: data.size); b.putInt(e + 16, 0)
            b.position(offset); b.put(data)
        }
        return b.array()
    }

    @Test
    fun aWoffIsRebuiltInItsOwnDataOrderAndAMalformedOneRefused() {
        val dir = 44 + 20 * 2
        // The directory is in tag order; the data puts "bbbb" first: the sfnt keeps that layout.
        val ordered = Sfnt.unwrapWoff(woffOf(listOf(Triple("aaaa", dir + 8, ByteArray(8) { 1 }), Triple("bbbb", dir, ByteArray(8) { 2 }))))
        val ob = ByteBuffer.wrap(ordered)
        assertTrue(ob.getInt(12 + 16 + 8) < ob.getInt(12 + 8))
        // A table inside the directory, and two tables sharing bytes.
        assertNull(Sfnt.toSfnt(woffOf(listOf(Triple("aaaa", 0, ByteArray(8)), Triple("bbbb", dir, ByteArray(8))))))
        assertNull(Sfnt.toSfnt(woffOf(listOf(Triple("aaaa", dir, ByteArray(8)), Triple("bbbb", dir + 4, ByteArray(8))))))
        // A compressed table whose stream goes on past its declared length.
        val deflated = java.io.ByteArrayOutputStream().also { o -> java.util.zip.DeflaterOutputStream(o).use { it.write(ByteArray(200)) } }.toByteArray()
        assertNull(Sfnt.toSfnt(woffOf(listOf(Triple("aaaa", 44 + 20, deflated)), origLengths = listOf(100))))
        assertNotNull(Sfnt.toSfnt(woffOf(listOf(Triple("aaaa", 44 + 20, deflated)), origLengths = listOf(200))))
    }

    @Test
    fun sfntPassesThroughAndTheRestIsRefused() {
        val ttf = File(fonts, "pacifico.ttf").readBytes()
        assertArrayEquals(ttf, Sfnt.toSfnt(ttf))
        assertNull(Sfnt.toSfnt(File(fonts, "bitter-vf.woff2").readBytes()))
        assertNull(Sfnt.toSfnt("<html></html>".toByteArray()))
        // A WOFF cut short, or one that would unwrap past the cap.
        val woff = File(fonts, "bitter-vf.woff").readBytes()
        assertNull(Sfnt.toSfnt(woff.copyOf(woff.size / 2)))
        assertNull(Sfnt.toSfnt(woff, maxBytes = 1024))
    }

    @Test
    fun dataUris() {
        assertEquals("wOFF", String(WebFonts.decodeDataUri("data:font/woff;base64,d09GRg==", 1024)!!))
        assertEquals("a b", String(WebFonts.decodeDataUri("data:text/plain,a%20b", 1024)!!))
        assertNull(WebFonts.decodeDataUri("data:font/woff;base64,d09GRg==", 2))
    }

    /** #2642: single-file variable fonts apply wght (when omitted or ranged) and opsz (from sizeSp); static files reuse across sizes. */
    @Test
    fun singleFileVariableFontAppliesWghtAndOpszAndStaticReusesAcrossSizes() {
        val interFile = File(RepoFiles.root, "core/src/main/res/font/inter.ttf")
        served["$base/local/inter.ttf"] = interFile.readBytes()
        font("p.ttf", "pacifico.ttf")
        css(
            "var.css",
            """
            @font-face { font-family: VarAuto; src: url(inter.ttf); }
            @font-face { font-family: VarExplicit; src: url(inter.ttf); font-weight: 400; }
            @font-face { font-family: VarRange; src: url(inter.ttf); font-weight: 100 900; }
            @font-face { font-family: StaticOnly; src: url(p.ttf); }
            """.trimIndent(),
        )
        configure("var.css")
        drain()

        fun resolve(family: String, weight: Int, size: Float): Typeface {
            VitroFonts.typeface(activity, weight, size, fontFamily = "$family, sans-serif")
            drain()
            return VitroFonts.typeface(activity, weight, size, fontFamily = "$family, sans-serif")
        }
        fun measure(tf: Typeface, size: Float): Float =
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
                .apply { typeface = tf; textSize = size }
                .measureText("Typography 0123456789".repeat(10))
        fun direct(weight: Int, opsz: Float): Typeface =
            Typeface.Builder(interFile).setFontVariationSettings("'wght' $weight, 'opsz' $opsz").setWeight(weight).build()!!

        // At 14 and 28 px (weight 500): omitted weight and range both match wght=500 + opsz=size; explicit 400 stays wght=400 + opsz=size.
        for (size in listOf(14f, 28f)) {
            val auto = resolve("VarAuto", 500, size)
            val explicit = resolve("VarExplicit", 500, size)
            val ranged = resolve("VarRange", 500, size)
            val ref500 = measure(direct(500, size), size)
            val ref400 = measure(direct(400, size), size)
            assertNotEquals("500 and 400 must differ at $size", ref400, ref500, 1f)
            assertEquals("omitted weight at $size", ref500, measure(auto, size), 0.1f)
            assertEquals("range weight at $size", ref500, measure(ranged, size), 0.1f)
            assertEquals("explicit 400 at $size", ref400, measure(explicit, size), 0.1f)
        }
        val at18 = resolve("VarAuto", 500, 18f)
        assertSame(at18, resolve("VarAuto", 500, 17.999998f))
        assertSame(at18, resolve("VarAuto", 500, 18.000002f))
        assertNotSame(at18, resolve("VarAuto", 500, 18.5f))
        // Optical sizing at 28 px differs from keeping opsz=14.
        val range28 = resolve("VarRange", 500, 28f)
        assertNotEquals("opsz=28 must differ from opsz=14", measure(direct(500, 14f), 28f), measure(range28, 28f), 1f)
        // Cached across repeated lookups at the same size.
        assertSame(range28, VitroFonts.typeface(activity, 500, 28f, fontFamily = "VarRange, sans-serif"))
        // Static file has no variable axes: reused across sizes without rebuilding.
        val static14 = resolve("StaticOnly", 400, 14f)
        val static28 = resolve("StaticOnly", 400, 28f)
        assertSame(static14, static28)
    }

    /** #3493: an open More Info sheet (main dialog and Details child view) refreshes its fonts when a late web font arrives. */
    @Test
    fun anOpenMoreInfoSheetAndDetailsViewPickUpALateWebFont() {
        css("sheet.css", "@font-face { font-family: Pacifico; src: url(sheet.ttf) }")
        font("sheet.ttf", "pacifico.ttf")
        val store = EntityStore().apply {
            putLocal(
                dev.glassworks.engine.vitro.data.EntityState(
                    "light.desk",
                    "on",
                    mapOf("friendly_name" to "Desk Lamp"),
                ),
            )
        }
        val view = VitroView(activity, store, 0).apply {
            useTestSession(haBase = base)
            resourcesList = listOf(LovelaceResource("/local/sheet.css", "css"))
            hideHeader = true
            val userTheme = ThemeCatalog.ThemeDefinition(mapOf("ha-font-family-body" to "Pacifico, sans-serif"))
            val viewTheme = ThemeCatalog.ThemeDefinition(mapOf("ha-font-family-body" to "Roboto, sans-serif"))
            setThemes(ThemeCatalog(themes = mapOf("User" to userTheme, "PlainView" to viewTheme)))
            setUserTheme("User", false)
        }
        activity.setContentView(view)
        view.setDashboard(
            LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Home","theme":"PlainView","cards":[]}]}""")),
            null,
        )
        // Main More Info dialog opens before the web font arrives, then refreshes in place.
        view.openMoreInfo("light.desk")
        val sheet = requireNotNull(view.openSheet)
        fun sheetTexts(s: View) = ParityViews.all(s).filterIsInstance<TextView>()
        val titleBefore = sheetTexts(sheet).first { it.text.toString() == "Desk Lamp" }.typeface
        val stateBefore = sheetTexts(sheet).first { it.text.toString() == "On" }.typeface
        drain()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(MORE_INFO_FONT_REBUILD_BATCH_MS))
        assertSame("sheet stays open in place", sheet, view.openSheet)
        val expected20 = VitroFonts.typeface(activity, 500, 20f, fontFamily = "Pacifico")
        val expectedBody = VitroFonts.typeface(activity, 400, 36f, fontFamily = "Pacifico")
        assertNotEquals(titleBefore, expected20)
        assertSame("header title swapped to Pacifico", expected20, sheetTexts(sheet).first { it.text.toString() == "Desk Lamp" }.typeface)
        assertNotEquals(stateBefore, expectedBody)
        assertSame("body state swapped to Pacifico", expectedBody, sheetTexts(sheet).first { it.text.toString() == "On" }.typeface)
        view.closeMoreInfo()

        // Details child view (and YAML mode) opened before a second web font arrives also refreshes in place without leaving Details.
        css("sheet2.css", "@font-face { font-family: ComicNeue; src: url(comic.ttf) }")
        font("comic.ttf", "comic-neue-400.ttf")
        view.resourcesList = listOf(LovelaceResource("/local/sheet2.css", "css"))
        view.setThemes(
            ThemeCatalog(
                themes = mapOf(
                    "User2" to ThemeCatalog.ThemeDefinition(mapOf("ha-font-family-body" to "ComicNeue, sans-serif")),
                    "PlainView" to ThemeCatalog.ThemeDefinition(mapOf("ha-font-family-body" to "Roboto, sans-serif")),
                ),
            ),
        )
        view.setUserTheme("User2", false)
        view.setDashboard(
            LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Home","theme":"PlainView","cards":[]}]}""")),
            null,
        )
        view.openMoreInfoDetails("light.desk")
        val detailsSheet = requireNotNull(view.openSheet)
        val detailsBefore = sheetTexts(detailsSheet).first { it.text.toString() == "light.desk" }.typeface
        drain()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(MORE_INFO_FONT_REBUILD_BATCH_MS))
        assertSame("details sheet stays open in place", detailsSheet, view.openSheet)
        val expectedComic = VitroFonts.typeface(activity, 400, 14f, fontFamily = "ComicNeue")
        assertNotEquals(detailsBefore, expectedComic)
        assertSame("details value swapped to ComicNeue", expectedComic, sheetTexts(detailsSheet).first { it.text.toString() == "light.desk" }.typeface)
        assertSame("details header swapped to ComicNeue", VitroFonts.typeface(activity, 500, 20f, fontFamily = "ComicNeue"), sheetTexts(detailsSheet).first { it.text.toString() == "Details" }.typeface)
    }

    /** #2642: a variable font without a CSS font-weight descriptor clamps to its own fvar wght axis and synthesizes bold above max. */
    @Test
    fun variableFontWhoseWghtAxisStopsBelow600SynthesizesBoldAt700() {
        val raw = File(RepoFiles.root, "core/src/main/res/font/inter.ttf").readBytes()
        val buf = ByteBuffer.wrap(raw)
        val count = buf.getShort(4).toInt() and 0xFFFF
        var patched = false
        for (i in 0 until count) {
            val rec = 12 + i * 16
            if (buf.getInt(rec) != 0x66766172) continue // fvar
            val start = buf.getInt(rec + 8)
            val axisOffset = buf.getShort(start + 4).toInt() and 0xFFFF
            val axisCount = buf.getShort(start + 8).toInt() and 0xFFFF
            val stride = buf.getShort(start + 10).toInt() and 0xFFFF
            for (a in 0 until axisCount) {
                val axis = start + axisOffset + a * stride
                if (buf.getInt(axis) == 0x77676874) { // wght: clamp to 300..500
                    buf.putInt(axis + 4, 300 shl 16)
                    buf.putInt(axis + 12, 500 shl 16)
                    patched = true
                }
            }
        }
        assertTrue("patched inter-variable.ttf fvar wght axis", patched)
        val axes = requireNotNull(Sfnt.metrics(raw)).axes
        assertTrue(axes.weight)
        assertEquals(300, axes.weightMin)
        assertEquals(500, axes.weightMax)

        served["$base/local/capped.ttf"] = raw
        css("capped.css", "@font-face { font-family: CappedVar; src: url(capped.ttf) }")
        configure("capped.css")
        drain()
        VitroFonts.typeface(activity, 400, 14f, fontFamily = "CappedVar, sans-serif")
        drain()
        val tf400 = VitroFonts.typeface(activity, 400, 14f, fontFamily = "CappedVar, sans-serif")
        val tf700 = VitroFonts.typeface(activity, 700, 14f, fontFamily = "CappedVar, sans-serif")
        assertFalse("400 stays upright without fake bold", tf400.isBold)
        assertTrue("700 gets fake bold when file wght axis caps at 500", tf700.isBold)
    }
}
