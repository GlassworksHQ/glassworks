/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.NO_OPTIONAL_LIGATURES
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.optionalLigaturesMatter
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * Android's fast paths on Clarity's heavy view (engines/engine-vitro/README.md, "Android's fast paths"), checked by
 * structure rather than by time, so they hold on any CI runner: a parity fix that measures a card again, or shapes
 * every label past minikin's cache, fails here before a panel run finds it (S1 heavy, 2026-12-03: blocking 282 →
 * 914 ms from both). The same cards in a sections view, HA's default view type, are held to the same bars at their
 * own numbers.
 *
 * The dashboard and states are Clarity's own (tools/perf/dashboards.py; tools/perf/test/test_vitro_fixture.py keeps
 * them in step). To write them again:
 * ```
 * (cd tools/perf && python3 -I -c "import sys,json; sys.path.insert(0,'.'); import dashboards as d; R='../../engines/engine-vitro/src/test/resources/clarity'; \
 *   json.dump(d.lovelace(d.DASHBOARD), open(R+'/clarity-lovelace.json','w'), sort_keys=True, separators=(',',':')); \
 *   json.dump({k: {'s': v['state'], 'a': v['attributes'], 'lc': v['last_changed']} for k, v in d.states().items()}, open(R+'/clarity-states.json','w'), sort_keys=True, separators=(',',':'))")
 * ```
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class HeavyViewGuardrailsTest {
    /** VitroView's collaborators are changed on the main thread only ([MainThreadChecks]). */
    @get:Rule val mainThread = MainThreadChecks()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    // The clock card reads VitroClock, the system's time, and draws again as its minute turns: frozen at the
    // fixture's instant, so a chunk never finds it measured again for a minute that turned mid-build.
    @org.junit.Before fun freezeClock() = VitroClock.freeze(NOW)

    @org.junit.After fun thawClock() = VitroClock.reset()

    private fun resource(name: String) = javaClass.classLoader!!.getResource("clarity/$name")!!.readText()

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))

    /** Clarity's heavy view; [chunked]: built as on a panel, one chunk a frame, else in one pass (Robolectric's clock). */
    private fun heavy(chunked: Boolean, queued: ArrayDeque<Runnable> = ArrayDeque()): VitroView = open("heavy", chunked, queued)

    /**
     * Clarity's heavy cards in HA's default view type, `sections` ([HaGridLayout]): the same 120 cards in the same
     * order, ten to a grid section, up to 4 columns (2 fit the panel's 960 dp). Clarity has no sections page of its
     * own, so the view is made here from heavy's, and so follows it when Clarity's dashboard changes.
     */
    private fun heavySections(chunked: Boolean = false, queued: ArrayDeque<Runnable> = ArrayDeque()): VitroView =
        open(SECTIONS_PATH, chunked, queued)

    private fun lovelace(): JSONObject {
        val raw = JSONObject(resource("clarity-lovelace.json"))
        val views = raw.getJSONArray("views")
        val cards = (0 until views.length()).map { views.getJSONObject(it) }.single { it.optString("path") == "heavy" }.getJSONArray("cards")
        val sections = org.json.JSONArray()
        for (from in 0 until cards.length() step CARDS_PER_SECTION) {
            val inSection = org.json.JSONArray()
            for (i in from until minOf(from + CARDS_PER_SECTION, cards.length())) inSection.put(cards.get(i))
            sections.put(JSONObject().put("type", "grid").put("cards", inSection))
        }
        views.put(JSONObject().put("title", "Clarity heavy (sections)").put("path", SECTIONS_PATH).put("type", "sections")
            .put("max_columns", 4).put("sections", sections))
        return raw
    }

    private fun open(path: String, chunked: Boolean, queued: ArrayDeque<Runnable> = ArrayDeque()): VitroView {
        val store = EntityStore()
        store.applyCompressedEvent(JSONObject().put("a", JSONObject(resource("clarity-states.json"))), snapshotScope = emptySet())
        val vv = VitroView(activity, store, 0xFF111111.toInt())
        vv.contextFactory = { theme ->
            VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = store, theme = theme, resources = emptyList(),
                accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { NOW },
            )
        }
        if (chunked) {
            var t = 0L
            vv.scheduler.sliceClock = { t += 5; t }
            vv.scheduler.postSlice = { task, _ -> queued += task; { queued.remove(task); Unit } }
        }
        activity.setContentView(vv)
        // A window's first traversal can measure its views twice before it lays them out (ViewRootImpl.performTraversals:
        // measureHierarchy, then again when it applies the window's insets in the same pass, as here), so a card in it then
        // counts twice. A panel opens a view long after that (VitroView.setDashboard waits on Home Assistant's config), as
        // Clarity opens heavy: the window traverses once, empty, before the dashboard.
        idle()
        vv.setDashboard(LovelaceParser.parseDashboard(lovelace()), path)
        idle()
        layOut(vv)
        return vv
    }

    private fun layOut(vv: VitroView) {
        vv.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, W, H)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    // Each chunk below the first screen measures and lays out the cards it placed and no others: a card placed earlier
    // keeps its size and place (O(N), not a pass over the whole view a chunk).
    @Test
    fun aChunkMeasuresOnlyTheCardsItPlaced() {
        val queued = ArrayDeque<Runnable>()
        assertTrue("built in chunks", chunksMeasuringOnlyTheirCards(heavy(chunked = true, queued = queued), queued) > 10)
    }

    /** Runs [vv]'s build chunk by chunk, checking each measures and lays out only its own cards; how many chunks it took. */
    private fun chunksMeasuringOnlyTheirCards(vv: VitroView, queued: ArrayDeque<Runnable>): Int {
        var chunks = 0
        while (vv.buildInProgress) {
            assertTrue("a build in progress has its next chunk waiting", queued.isNotEmpty())
            assertTrue("the build ends within 300 chunks", chunks++ < 300)
            val before = all(vv).filterIsInstance<CardSurface>().associateWith { it.measures to it.layouts }
            queued.removeFirst().run()
            idle()
            layOut(vv)
            val again = before.keys.filter { (it.measures to it.layouts) != before.getValue(it) }
            assertTrue("chunk $chunks measured or laid out again: ${again.map { it.cardType }}", again.isEmpty())
        }
        return chunks
    }

    // The heavy view's cards are measured no more often than they are now, a ratchet: each card once, but for one
    // picture-entity. Lower [MEASURES] when that one stops measuring twice; never raise it to let a parity fix through.
    @Test
    fun theCardsAreMeasuredNoMoreThanBefore() {
        val vv = heavy(chunked = false)
        val surfaces = all(vv).filterIsInstance<CardSurface>()
        val total = surfaces.sumOf { it.measures }
        val byType = surfaces.groupBy { it.cardType }.mapValues { (_, cs) -> cs.groupingBy { it.measures }.eachCount().toSortedMap() }
        assertEquals("the heavy view built in full", CARDS, surfaces.size)
        assertTrue("${surfaces.size} cards measured $total times, past $MEASURES; per type (times measured: cards): $byType", total <= MEASURES)
        val views = all(vv).size
        assertTrue("the heavy view holds $views views, past $VIEWS", views <= VIEWS)
    }

    // A label carries font features only where they change how it looks: optional ligatures off only on a text with a
    // pair its face joins. Any other features defeat minikin's shaping cache (Android 10), and every label is shaped
    // again on each measure and draw.
    @Test
    fun noLabelTurnsLigaturesOffWithNothingToJoin() {
        val vv = heavy(chunked = false)
        val wasted = all(vv).filterIsInstance<TextView>()
            .filter { it.fontFeatureSettings?.startsWith(NO_OPTIONAL_LIGATURES) == true && !optionalLigaturesMatter(it.text, it.typeface) }
            .map { "${it.javaClass.simpleName} '${it.text}'" }
        assertTrue("ligatures turned off with nothing to join: $wasted", wasted.isEmpty())
        // Without the rule's own test: every face heavy draws joins only fi and fl, so a spaced label without either
        // keeps no features. A face the rule doesn't know (a derived typeface, a web font) would turn them off on all.
        val spaced = all(vv).filterIsInstance<TextView>().filter { it.letterSpacing != 0f && !it.text.isNullOrEmpty() }
        val off = spaced.filter { it.fontFeatureSettings != null && !it.text.contains("fi") && !it.text.contains("fl") }
            .map { "${it.javaClass.simpleName} '${it.text}' (${it.fontFeatureSettings})" }
        assertTrue("heavy has letter-spaced labels (${spaced.size})", spaced.size >= 20)
        assertTrue("features on a spaced label without fi or fl: $off", off.isEmpty())
    }

    // The sections view is held to the same bars as masonry, at its own numbers. What is known to differ, not fixed
    // here: a sections view builds every card in one pass, and draws every card (ViewportCull culls a masonry view's
    // columns only).
    @Test
    fun theSectionsViewBuildsAndMeasuresNoMoreThanBefore() {
        val vv = heavySections()
        val surfaces = all(vv).filterIsInstance<CardSurface>()
        val total = surfaces.sumOf { it.measures }
        val views = all(vv).size
        val byType = surfaces.groupBy { it.cardType }.mapValues { (_, cs) -> cs.groupingBy { it.measures }.eachCount().toSortedMap() }
        assertEquals("the sections view built in full", SECTIONS_CARDS, surfaces.size)
        assertTrue("${surfaces.size} cards measured $total times, past $SECTIONS_MEASURES; per type (times measured: cards): $byType", total <= SECTIONS_MEASURES)
        assertTrue("the sections view holds $views views, past $SECTIONS_VIEWS", views <= SECTIONS_VIEWS)
    }

    // Built as on a panel, with the build's clock running and its chunks queued as masonry's are: a sections view
    // queues none today, so it builds in one pass. Any chunk it does queue is held to the chunk check above; once
    // sections builds in chunks, raise SECTIONS_CHUNKS to the count and the check runs on every one of them.
    @Test
    fun theSectionsViewBuildsInOnePassToday() {
        val queued = ArrayDeque<Runnable>()
        val chunks = chunksMeasuringOnlyTheirCards(heavySections(chunked = true, queued = queued), queued)
        assertEquals("chunks the sections view's build took after its first pass", SECTIONS_CHUNKS, chunks)
    }

    @Test
    fun noSectionsLabelTurnsLigaturesOffWithNothingToJoin() {
        val vv = heavySections()
        val wasted = all(vv).filterIsInstance<TextView>()
            .filter { it.fontFeatureSettings?.startsWith(NO_OPTIONAL_LIGATURES) == true && !optionalLigaturesMatter(it.text, it.typeface) }
            .map { "${it.javaClass.simpleName} '${it.text}'" }
        assertTrue("ligatures turned off with nothing to join: $wasted", wasted.isEmpty())
    }

    private companion object {
        const val W = 1440
        const val H = 720
        const val NOW = 1_794_500_000_000L

        /**
         * Every card's measures on a one-pass build of heavy in a window past its first traversal, 2026-12-04: 123 for
         * 122 cards. Every card once except one picture-entity, twice. (154 before the window traversed first: its first
         * traversal measured the 30 cards it held twice.)
         */
        const val MEASURES = 123

        /** The heavy view's cards, every one built ([MEASURES]'s count). */
        const val CARDS = 122

        /**
         * Every view in heavy's tree, scroller to the last label, 2026-12-04: 1,434, with a margin of about 2% for a
         * card that gains a view on purpose. A card that builds a view per row or per point again fails here.
         */
        const val VIEWS = 1460

        const val SECTIONS_PATH = "heavy-sections"
        const val CARDS_PER_SECTION = 10

        /** Chunks after the first pass: none, a sections view builds every card at once. */
        const val SECTIONS_CHUNKS = 0

        /** The sections view's cards, every one built: heavy's 122 ([SECTIONS_MEASURES]'s count). */
        const val SECTIONS_CARDS = 122

        /**
         * Every card's measures on the sections view, 2026-12-04: each card once, 122. No margin: a card measured a
         * second time is the regression this catches.
         */
        const val SECTIONS_MEASURES = 122

        /** Every view in the sections view's tree, 2026-12-04: 1,411, with a margin of about 2%, as [VIEWS]. */
        const val SECTIONS_VIEWS = 1440
    }
}
