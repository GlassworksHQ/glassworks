/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaPanels
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.panels.MediaCell
import dev.glassworks.engine.vitro.panels.MediaId
import dev.glassworks.engine.vitro.panels.MediaPanelView
import dev.glassworks.engine.vitro.panels.MediaPlayerBar
import dev.glassworks.engine.vitro.panels.MediaRoute
import dev.glassworks.engine.vitro.panels.MediaRow
import dev.glassworks.engine.vitro.panels.PickedPlayer
import dev.glassworks.engine.vitro.panels.nativePanel
import dev.glassworks.engine.vitro.panels.showMediaPanel
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
import java.io.File
import java.time.Duration
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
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
 * Changing the Home Assistant profile language while the Media page ([MediaPanelView]) is open rebuilds the page in
 * the new language and direction (LTR <-> RTL) while keeping the folder, scroll position, typed filter, and in-flight
 * play guard without re-browsing or re-playing (#5483).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h600dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MediaLocaleRebuildTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val originalLocale = HaLocale.current
    private val store = EntityStore()
    private val asked = mutableListOf<Pair<JSONObject, (Boolean, Any?, JSONObject?) -> Unit>>()
    private val services = mutableListOf<String>()
    private val answers = mutableListOf<(Boolean) -> Unit>()
    private val web = mutableListOf<String>()
    private var version = "2027.1.0"

    @Before
    fun setUp() {
        HaDisplay.reset()
        installLanguage("en")
        store.putLocal(EntityState(
            PLAYER,
            "playing",
            mapOf(
                "friendly_name" to "Kitchen speaker",
                "supported_features" to EVERYTHING,
                "media_title" to "Morning Jazz",
                "media_artist" to "The Fixtures",
                "media_content_type" to "music",
                "media_duration" to 245,
                "media_position" to 61,
            ),
        ))
        store.markSnapshot(setOf(PLAYER))
    }

    @After
    fun tearDown() {
        HaDisplay.reset()
        HaText.reset()
        HaLocale.set(originalLocale, notify = false)
    }

    private fun loadWords(lang: String): Map<String, String> {
        val path = "/dev/glassworks/engine/vitro/locale/strings-$lang.json"
        val json = JSONObject(requireNotNull(javaClass.getResourceAsStream(path)) { "missing $path" }.readBytes().toString(Charsets.UTF_8))
        val map = HashMap<String, String>(json.length() * 2)
        for (k in json.keys()) map[k] = json.optString(k)
        return map
    }

    private fun installLanguage(lang: String) {
        HaText.install(lang, loadWords(lang))
        HaLocale.set(FrontendLocale(language = lang, firstWeekday = "monday", timeFormat = "24"), notify = false)
    }

    /** Real two-step HA profile language sequence: HaLocale notifies first, then HaFrontend installs HaText. */
    private fun switchLanguageViaRealPath(vv: VitroView, lang: String, expectRebuild: Boolean = true) {
        val beforePanel = vv.nativePanel
        val rebuildsBefore = vv.localeRebuilds
        HaLocale.set(FrontendLocale(language = lang, firstWeekday = "monday", timeFormat = "24"), notify = false)
        vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.version)
        if (beforePanel != null) {
            assertSame("MediaPanelView waits for new language words instead of rebuilding twice", beforePanel, vv.nativePanel)
        }
        HaText.install(lang, loadWords(lang))
        vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.version)
        if (beforePanel != null) {
            if (expectRebuild) {
                assertNotSame("MediaPanelView rebuilt once new words arrived", beforePanel, vv.nativePanel)
                assertEquals("single locale rebuild for language switch", rebuildsBefore + 1, vv.localeRebuilds)
            } else {
                assertSame("leaving MediaPanelView is not rebuilt", beforePanel, vv.nativePanel)
            }
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun layout(v: View, widthDp: Int = 960, heightDp: Int = 600) {
        val d = activity.resources.displayMetrics.density
        val w = (widthDp * d).roundToInt()
        val h = (heightDp * d).roundToInt()
        v.layoutParams = FrameLayout.LayoutParams(w, h)
        idle()
        repeat(2) {
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            idle()
        }
    }

    private fun pass(vv: VitroView, ms: Long, widthDp: Int = 960, heightDp: Int = 600) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        layout(vv, widthDp, heightDp)
    }

    private fun openHost(dockedSidebar: Boolean = false): VitroView {
        val vv = VitroView(activity, store, 0xFF111111.toInt())
        vv.useTestSession(testSession(
            store = store,
            haConfig = { JSONObject().put("version", version) },
            callService = { domain, service, data, _ -> services += "$domain.$service $data" },
            callServiceThen = { domain, service, data, _, done ->
                services += "$domain.$service $data"
                answers += done
            },
            callWs = { msg, done ->
                if (msg.optString("type") == "media_player/browse_media") asked += msg to done
                else done(true, JSONObject().put("token", "t"), null)
            },
        ))
        if (dockedSidebar) {
            val parsed = requireNotNull(HaPanels.parse(JSONObject().put("success", true).put("result", JSONObject()
                .put("lovelace", JSONObject().put("component_name", "lovelace").put("url_path", "lovelace").put("title", "Overview").put("icon", "mdi:view-dashboard"))
                .put("media-browser", JSONObject().put("component_name", "media-browser").put("url_path", "media-browser").put("title", "Media").put("icon", "mdi:play-box-multiple")),
            ))).sidebar
            vv.applyKiosk(JSONObject().put("hideHeader", false).put("hideSidebar", false))
            vv.sidebar.panels = { parsed }
        }
        activity.setContentView(vv)
        return vv
    }

    private fun item(title: String, cls: String = "album", play: Boolean = false, expand: Boolean = true, id: String = title) =
        JSONObject()
            .put("title", title)
            .put("media_class", cls)
            .put("media_content_type", "kind")
            .put("media_content_id", id)
            .put("can_play", play)
            .put("can_expand", expand)
            .put("thumbnail", JSONObject.NULL)

    private fun folder(children: List<JSONObject>, cls: String = "directory", kids: String = "album", play: Boolean = false, title: String = "Library") =
        item(title, cls, play).put("children_media_class", kids).put("children", JSONArray(children)).put("not_shown", 0)

    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    private fun left(v: View, of: View): Int = if (v === of) 0 else v.left + left(v.parent as View, of)

    private fun click(root: View, name: String) {
        all(root).first { it.isShown && it.contentDescription?.toString() == name }.performClick()
        idle()
    }

    private fun maybeDump(vv: VitroView, name: String) {
        val dir = System.getProperty("vitro.mockupDir") ?: return
        val out = File(dir).apply { mkdirs() }
        val bmp = Bitmap.createBitmap(vv.width.coerceAtLeast(1), vv.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        vv.draw(Canvas(bmp))
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun mediaPageRebuildsEnglishToHebrewKeepingFolderScrollAndFilter() {
        val vv = openHost(dockedSidebar = true)
        val route = MediaRoute(PLAYER, listOf(MediaId("kind", "albums")))
        assertTrue(vv.showMediaPanel(route) { web += it })
        layout(vv)
        assertEquals(1, asked.size)

        val albums = folder(List(60) { item("Album $it") }, title = "Albums")
        asked.last().second(true, albums, null)
        layout(vv)

        val listBefore = all(vv.nativePanel!!).filterIsInstance<ListView>().single()
        listBefore.setSelectionFromTop(5, -30)
        layout(vv)
        val scrollBefore = listBefore.firstVisiblePosition to listBefore.getChildAt(0).top
        assertTrue("scrolled before language switch", scrollBefore.first > 0)
        maybeDump(vv, "media-en-before")

        // Switch English -> Hebrew through the real listener path.
        switchLanguageViaRealPath(vv, "he")
        layout(vv)
        maybeDump(vv, "media-he-after")

        val hePanel = vv.nativePanel as MediaPanelView
        assertEquals("browse_media not asked again on rebuild", 1, asked.size)
        assertTrue("heading keeps folder title", all(hePanel).filterIsInstance<TextView>().any { it.isShown && it.text.toString() == "Albums" })
        assertTrue("back button updated to Hebrew", all(hePanel).any { it.isShown && it.contentDescription?.toString() == "חזרה" })
        assertTrue("pause control updated to Hebrew", all(hePanel).any { it.isShown && it.contentDescription?.toString() == "השהיה" })
        assertTrue("volume control updated to Hebrew", all(hePanel).any { it.isShown && it.contentDescription?.toString() == "עוצמת קול" })
        val listHe = all(hePanel).filterIsInstance<ListView>().single()
        assertEquals("scroll position preserved across rebuild", scrollBefore, listHe.firstVisiblePosition to listHe.getChildAt(0).top)
        val pickedHe = all(hePanel).filterIsInstance<PickedPlayer>().single()
        assertTrue("player picker mirrored to left in Hebrew", pickedHe.right < hePanel.width / 2)
        assertTrue("docked Hebrew sidebar sits on right, panel stops before it", hePanel.right <= vv.width - vv.sidebar.inset + 1)

        // Type a filter, keep cursor & focus, switch Hebrew -> English.
        val filterHe = all(hePanel).filterIsInstance<EditText>().single()
        filterHe.requestFocus()
        filterHe.setText("Album 2")
        filterHe.setSelection(5)
        layout(vv)
        val filteredCountHe = all(hePanel).filterIsInstance<MediaCell>().count { it.isShown }
        assertTrue("filter narrowed items", filteredCountHe in 1..15)

        switchLanguageViaRealPath(vv, "en")
        layout(vv)

        val enPanel = vv.nativePanel as MediaPanelView
        assertEquals("browse_media still not asked again", 1, asked.size)
        val filterEn = all(enPanel).filterIsInstance<EditText>().single()
        assertEquals("typed filter preserved", "Album 2", filterEn.text.toString())
        assertEquals("cursor preserved", 5, filterEn.selectionStart)
        assertTrue("focus preserved on pinned filter field", filterEn.isFocused)
        assertTrue("placeholder updated back to English", filterEn.hint.toString().contains("Filter"))
        assertEquals("filtered item count preserved", filteredCountHe, all(enPanel).filterIsInstance<MediaCell>().count { it.isShown })
        assertTrue("back button updated back to English", all(enPanel).any { it.isShown && it.contentDescription?.toString() == "Back" })
    }

    @Test
    fun mediaPagePlayInFlightNotReplayedNotReaskedAndSettlesAfterRebuild() {
        val vv = openHost()
        val route = MediaRoute(PLAYER, listOf(MediaId("kind", "album1")))
        assertTrue(vv.showMediaPanel(route) { web += it })
        layout(vv)
        val songs = folder(
            listOf(
                item("Song", "track", play = true, expand = false),
                item("Mix", "playlist", play = true),
            ),
            cls = "album",
            kids = "track",
            play = true,
            title = "Album",
        )
        asked.last().second(true, songs, null)
        layout(vv)
        assertEquals(1, asked.size)

        // Start a play: play_media is in flight and playerBar is expecting.
        click(vv.nativePanel!!, "Song")
        layout(vv)
        assertEquals(1, services.size)
        val barBefore = all(vv.nativePanel!!).filterIsInstance<MediaPlayerBar>().single()
        assertTrue("bar expects after play", barBefore.expects)

        // Language changes while play_media is still in flight.
        switchLanguageViaRealPath(vv, "he")
        layout(vv)

        val hePanel = vv.nativePanel as MediaPanelView
        assertEquals("nothing played again on rebuild", 1, services.size)
        assertEquals("nothing browsed again while play is on its way", 1, asked.size)
        val barHe = all(hePanel).filterIsInstance<MediaPlayerBar>().single()
        assertTrue("rebuilt bar keeps expecting while play is in flight", barHe.expects)
        assertEquals("rebuilt bar stays empty before SPIN_MS", emptyList<View>(), all(barHe).filter { it !== barHe && it.isShown }.toList())

        // Tapping Song again while the first play is still on its way must not play again.
        click(hePanel, "Song")
        assertEquals("second tap while expecting does not send play_media again", 1, services.size)

        // After 550 ms, the rebuilt bar shows its spinner.
        pass(vv, 550)
        assertTrue("rebuilt bar shows spinner after SPIN_MS", all(barHe).any { it is HaSpinner && it.isShown })

        // Original play_media call is refused: rebuilt bar settles immediately in Hebrew.
        answers.last()(false)
        pass(vv, 0)
        assertFalse("refusal settles rebuilt bar", barHe.expects)
        assertTrue("rebuilt bar shows Hebrew pause after refusal", all(barHe).any { it.isShown && it.contentDescription?.toString() == "השהיה" })

        // Second play: language changes while in flight, then player state arrives and double-tap guard stays active.
        click(hePanel, "Song")
        assertEquals(2, services.size)
        switchLanguageViaRealPath(vv, "en")
        layout(vv)

        val enPanel = vv.nativePanel as MediaPanelView
        assertEquals("still 2 plays after second rebuild", 2, services.size)
        assertEquals("still 1 browse after second rebuild", 1, asked.size)
        val barEn = all(enPanel).filterIsInstance<MediaPlayerBar>().single()
        assertTrue("bar still expecting before state arrives", barEn.expects)

        store.putLocal(EntityState(
            PLAYER,
            "playing",
            mapOf(
                "friendly_name" to "Kitchen speaker",
                "supported_features" to EVERYTHING,
                "media_title" to "Song",
            ),
        ))
        pass(vv, 0)
        assertFalse("state change settles rebuilt bar", barEn.expects)
        assertTrue("rebuilt bar shows English Pause", all(barEn).any { it.isShown && it.contentDescription?.toString() == "Pause" })

        // Immediate tap within SAME_TAP_MS (500 ms) after rebuild is still blocked.
        click(enPanel, "Song")
        assertEquals("SAME_TAP_MS guard survives rebuild", 2, services.size)
        pass(vv, 600)
        click(enPanel, "Song")
        assertEquals("new tap after SAME_TAP_MS plays", 3, services.size)
    }

    @Test
    fun mediaPageLeavingIsNotRebuilt() {
        val vv = openHost()
        val route = MediaRoute(PLAYER, listOf(MediaId("kind", "album1")))
        assertTrue(vv.showMediaPanel(route) { web += it })
        layout(vv)
        asked.last().second(true, folder(listOf(item("Song", "track", play = true, expand = false)), "album", "track"), null)
        layout(vv)

        val panel = vv.nativePanel as MediaPanelView
        panel.accessChanged(false)
        idle()
        assertEquals(listOf(route.path), web)

        switchLanguageViaRealPath(vv, "he", expectRebuild = false)
        layout(vv)
        assertSame("leaving panel is not replaced", panel, vv.nativePanel)
        assertEquals("no extra browse after leaving", 1, asked.size)
        assertEquals("no extra handoff after leaving", 1, web.size)
    }

    @Test
    fun mediaPageRapidDoubleRebuildKeepsFolderScrollAndFilter() {
        val vv = openHost()
        val route = MediaRoute(PLAYER, listOf(MediaId("kind", "albums")))
        assertTrue(vv.showMediaPanel(route) { web += it })
        layout(vv)
        asked.last().second(true, folder(List(60) { item("Album $it") }, title = "Albums"), null)
        layout(vv)

        val before = vv.nativePanel as MediaPanelView
        val input = all(before).filterIsInstance<EditText>().single()
        input.setText("Album 1")
        layout(vv)
        val listBefore = all(before).filterIsInstance<ListView>().single()
        listBefore.setSelectionFromTop(2, -10)
        layout(vv)
        val scrollBefore = listBefore.firstVisiblePosition to listBefore.getChildAt(0).top

        // Two rapid language switches without laying out in between.
        switchLanguageViaRealPath(vv, "de")
        switchLanguageViaRealPath(vv, "he")
        layout(vv)

        val after = vv.nativePanel as MediaPanelView
        assertEquals("browse_media still called only once", 1, asked.size)
        assertEquals("typed filter survives double rebuild", "Album 1", all(after).filterIsInstance<EditText>().single().text.toString())
        val listAfter = all(after).filterIsInstance<ListView>().single()
        assertEquals("scroll position survives double rebuild", scrollBefore, listAfter.firstVisiblePosition to listAfter.getChildAt(0).top)
        assertTrue("back button in Hebrew", all(after).any { it.isShown && it.contentDescription?.toString() == "חזרה" })
    }

    @Test
    fun mediaPageRebuiltToHebrewMatchesRtlLayoutAtAllFiveDensities() {
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        try {
            for (scale in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                asked.clear()
                metrics.density = scale
                installLanguage("en")
                val vv = openHost(dockedSidebar = true)
                val route = MediaRoute(PLAYER, listOf(MediaId("kind", "x")))
                assertTrue(vv.showMediaPanel(route) { web += it })
                layout(vv, 960, 480)
                val rows = folder(List(10) { item("Song $it", "track", play = true, expand = false) }, "album", "track", play = true, title = "Album")
                asked.last().second(true, rows, null)
                layout(vv, 960, 480)

                switchLanguageViaRealPath(vv, "he")
                layout(vv, 960, 480)

                val hePanel = vv.nativePanel as MediaPanelView
                val inset = vv.sidebar.inset
                assertTrue("scale=$scale docked inset > 0", inset > 0)
                assertEquals("scale=$scale panel left starts at 0 in RTL", 0, hePanel.left)
                assertEquals("scale=$scale panel ends at right-docked sidebar", vv.width - inset, hePanel.right)
                val row = all(hePanel).filterIsInstance<MediaRow>().first()
                val icon = all(row).filterIsInstance<MdiIconView>().single()
                assertTrue("scale=$scale row play icon is on the right in Hebrew", left(icon, hePanel) > hePanel.width / 2)
                val picked = all(hePanel).filterIsInstance<PickedPlayer>().single()
                assertTrue("scale=$scale player picker is on the left in Hebrew", picked.right < hePanel.width / 2)
            }
        } finally {
            metrics.density = original
        }
    }

    private companion object {
        const val PLAYER = "media_player.kitchen"
        const val EVERYTHING = 1 or 2 or 4 or 8 or 16 or 32 or 128 or 256 or 512 or 4096 or 16384 or 32768 or 131072 or 262144
    }
}
