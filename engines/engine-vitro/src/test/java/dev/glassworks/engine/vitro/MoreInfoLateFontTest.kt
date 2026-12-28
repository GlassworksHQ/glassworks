/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Typeface
import android.os.Looper
import android.text.Spanned
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaControlSelectMenu
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.LogbookDetails
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.cards.LogbookRows
import dev.glassworks.engine.vitro.cards.MORE_INFO_FONT_REBUILD_BATCH_MS
import dev.glassworks.engine.vitro.cards.MarkdownRenderer
import dev.glassworks.engine.vitro.cards.MdTypefaceSpan
import dev.glassworks.engine.vitro.cards.MoreInfoFontRefresher
import dev.glassworks.engine.vitro.cards.MoreInfoScrollRestore
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.VacuumCleanAreasView
import dev.glassworks.engine.vitro.cards.cssText
import dev.glassworks.engine.vitro.cards.refreshMoreInfoFontsInPlace
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import java.io.File
import java.time.Duration
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoLateFontTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val family = VitroFonts.family
    private val store = EntityStore()
    private val requests = mutableListOf<Pair<String, (Boolean, Any?, JSONObject?) -> Unit>>()

    @After fun restoreFamily() {
        VitroFonts.family = family
    }

    private fun all(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()

    private fun sheet(id: String, state: String, fields: Map<String, Any>): MoreInfoSheet {
        store.putLocal(EntityState(id, state, fields))
        val session = testSession(store = store, callWs = { msg, done -> requests += msg.getString("type") to done })
        val view = MoreInfoSheet(testContext(activity, store = store, session = session)) {}
        activity.setContentView(view)
        view.show(id)
        return view
    }

    private fun arrive(view: MoreInfoSheet) {
        view.rebuildForFonts()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(MORE_INFO_FONT_REBUILD_BATCH_MS + 10))
    }

    @Test fun aShortIntermediateLayoutDoesNotCancelThePendingYamlScroll() {
        val scroll = ScrollView(activity)
        val body = View(activity)
        scroll.addView(body, 200, 500)
        fun layout(height: Int) {
            body.minimumHeight = height
            val exact = View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY)
            scroll.measure(exact, exact)
            scroll.layout(0, 0, 200, 200)
        }
        layout(500)
        scroll.scrollTo(0, 120)
        assertEquals(120, scroll.scrollY)
        val observed = mutableListOf<Int>()
        body.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> observed += scroll.scrollY }
        MoreInfoScrollRestore(scroll, body, 120).start()
        layout(240)
        assertEquals(120, observed.first())
        assertEquals(40, scroll.scrollY)
        layout(500)
        assertEquals(120, scroll.scrollY)
    }

    @Test fun scrollingBackToTheTopEndsRestorationEvenWhileTheBodyIsShort() {
        for (key in listOf(KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_TAB)) checkScrollCancelled(key)
    }

    private fun checkScrollCancelled(key: Int) {
        val scroll = ScrollView(activity)
        val body = LinearLayout(activity)
        scroll.addView(body, 200, ViewGroup.LayoutParams.WRAP_CONTENT)
        fun layout(height: Int) {
            body.minimumHeight = height
            val exact = View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY)
            scroll.measure(exact, exact)
            scroll.layout(0, 0, 200, 200)
        }
        layout(500)
        scroll.scrollTo(0, 120)
        val fonts = MoreInfoFontRefresher(testContext(activity), body, { true }, { it() }, {}, { false }, { null }, {})
        fonts.request()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(MORE_INFO_FONT_REBUILD_BATCH_MS + 10))
        layout(240)
        fonts.beforeKey(KeyEvent(KeyEvent.ACTION_DOWN, key))
        scroll.scrollTo(0, 0)
        layout(500)
        assertEquals(0, scroll.scrollY)
        fonts.release()
    }

    @Test @Config(sdk = [23, 27])
    fun keepsTheRequestedWeightEvenWhenThePlatformReportsOnlyRegular() {
        val ctx = testContext(activity)
        VitroFonts.family = "sans-serif"
        for (weight in listOf(Inter.MEDIUM, Inter.LIGHT)) {
            val label = cssText(ctx, 14f, 0, weight)
            val before = label.typeface
            refreshMoreInfoFontsInPlace(ctx, label)
            assertSame("weight $weight", before, label.typeface)
        }
    }

    @Test fun aDeliberatelyMonospaceLabelKeepsItsFace() {
        val ctx = testContext(activity)
        val label = cssText(ctx, 14f, 0).apply { cssTypeface = Typeface.MONOSPACE }
        refreshMoreInfoFontsInPlace(ctx, label)
        assertSame(Typeface.MONOSPACE, label.typeface)
    }

    @Test fun refreshesStyledRunsButLeavesCodeInItsOwnFamily() {
        val ctx = testContext(activity)
        VitroFonts.family = "sans-serif"
        val notes = LinearLayout(activity)
        MarkdownRenderer(ctx).render("One **bold** and *italic* and `code`", notes)
        fun faces(): Map<String, Typeface> = buildMap {
            for (view in all(notes).filterIsInstance<TextView>()) {
                val s = view.text as? Spanned ?: continue
                for (span in s.getSpans(0, s.length, MdTypefaceSpan::class.java)) {
                    put(s.toString().substring(s.getSpanStart(span), s.getSpanEnd(span)), span.face)
                }
            }
        }
        val before = faces()
        VitroFonts.family = "serif"
        refreshMoreInfoFontsInPlace(ctx, notes)
        val after = faces()
        assertNotSame(before.getValue("bold"), after.getValue("bold"))
        assertSame(VitroFonts.typeface(activity, Inter.BOLD, 14f), after.getValue("bold"))
        assertSame(VitroFonts.typeface(activity, Inter.REGULAR, 14f, italic = true), after.getValue("italic"))
        assertSame(before.getValue("code"), after.getValue("code"))
    }

    @Test fun activityReplacesTheNamesFaceAndPreservesItsRangeAndWeight() {
        VitroFonts.family = "sans-serif"
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Ceiling light")))
        val ctx = testContext(activity, store)
        val rows = LogbookRows(ctx, { HaLogbook.Users.NONE }, LogbookRows.Layout.TIMELINE, details = LogbookDetails(ctx))
        val entry = LogbookEntry("light.a", null, null, "on", 1_794_499_680.0)
        val row = rows.row(entry, false, false, HaLogbook.NameDetail.AREA)
        fun face(): Typeface {
            val words = all(row).filterIsInstance<TextView>().first { it.text.startsWith("Ceiling light") }.text as Spanned
            val name = words.getSpans(0, 1, MdTypefaceSpan::class.java).single()
            assertEquals("Ceiling light", words.subSequence(words.getSpanStart(name), words.getSpanEnd(name)).toString())
            return name.face
        }
        val before = face()
        VitroFonts.family = "serif"
        refreshMoreInfoFontsInPlace(ctx, row)
        assertNotSame(before, face())
        assertSame(VitroFonts.typeface(activity, Inter.MEDIUM, 14f), face())
    }

    @Test fun aSelectWithoutAValueTakesTheOpticalSizeOfItsLargerLabel() {
        val inter = Inter.load
        try {
            Inter.load = { File(RepoFiles.root, "core/src/main/res/font/inter.ttf").readBytes() }
            VitroFonts.family = "Inter"
            val theme = ThemeCatalog.ThemeDefinition(base = mapOf("vitro-font-scale" to "1.5"))
            val ctx = testContext(activity, theme = testTheme(catalog = ThemeCatalog(themes = mapOf("m" to theme)), name = "m"))
            val menu = HaControlSelectMenu(ctx, "mdi:fan", "Speed")
            val label = all(menu).filterIsInstance<TextView>().single { it.text.toString() == "Speed" }
            for (choice in listOf(null, "fast", null)) {
                menu.bind(listOf("fast" to "Fast"), choice, true)
                val used = if (choice == null) 20f else 18f
                assertEquals(used, label.textSize / ctx.dp, 0.001f)
                assertSame(Inter.typeface(activity, Inter.REGULAR, used), label.typeface)
            }
        } finally {
            Inter.load = inter
        }
    }

    @Test fun initialAndRefreshedTextUseTheSameOpticalSize() {
        val inter = Inter.load
        try {
            Inter.load = { File(RepoFiles.root, "core/src/main/res/font/inter.ttf").readBytes() }
            VitroFonts.family = "Inter"
            val theme = ThemeCatalog.ThemeDefinition(base = mapOf("ha-font-size-m" to "18px"))
            val ctx = testContext(activity, theme = testTheme(catalog = ThemeCatalog(themes = mapOf("m" to theme)), name = "m"))
            val label = cssText(ctx, 14f, 0, Inter.MEDIUM)
            val used = Inter.typeface(activity, Inter.MEDIUM, 18f)
            assertEquals(18f, label.textSize / ctx.dp, 0.001f)
            assertSame(used, label.typeface)
            refreshMoreInfoFontsInPlace(ctx, label)
            assertSame(used, label.typeface)
        } finally {
            Inter.load = inter
        }
    }

    private fun registry() = requests.filter { it.first == "config/entity_registry/get" }

    private fun areas(): MoreInfoSheet {
        val s = sheet("vacuum.bot", "docked", mapOf("supported_features" to (16384 or 8192 or 4096)))
        all(s).last { it.isClickable && all(it).filterIsInstance<TextView>().any { tv -> tv.text.toString() == "By area" } }.performClick()
        return s
    }

    @Test fun cleanAreasKeepsItsOutstandingRequest() {
        val view = areas()
        val original = all(view).filterIsInstance<VacuumCleanAreasView>().single()
        arrive(view)
        assertEquals(1, registry().size)
        assertSame(original, all(view).filterIsInstance<VacuumCleanAreasView>().single())
    }

    @Test fun cleanAreasKeepsItsErrorUntilTheUserRetries() {
        val view = areas()
        registry().single().second(false, null, null)
        shadowOf(Looper.getMainLooper()).idle()
        arrive(view)
        assertEquals(1, registry().size)
        assertTrue(all(view).filterIsInstance<TextView>().any { it.text.toString() == "Failed to load areas" })
    }

    @Test fun aLightReadsItsFavoritesOnlyOnce() {
        val view = sheet("light.test", "on", mapOf("supported_color_modes" to listOf("brightness"), "brightness" to 170))
        assertEquals(1, registry().size)
        arrive(view)
        assertEquals(1, registry().size)
    }

    @Test fun legacyCoverKeepsItsFavoritesRequest() {
        val id = "cover.test"
        store.putLocal(EntityState(id, "open", mapOf("supported_features" to 15, "current_position" to 50)))
        val session = testSession(store = store, haConfig = { JSONObject().put("version", "2026.11.3") },
            callWs = { msg, done -> requests += msg.getString("type") to done })
        val view = MoreInfoSheet(testContext(activity, store = store, session = session)) {}
        activity.setContentView(view)
        view.show(id)
        assertEquals(1, registry().size)
        arrive(view)
        assertEquals(1, registry().size)
    }

    @Test fun aCoverReadsItsFavoritesOnlyOnce() {
        val view = sheet("cover.test", "open", mapOf("supported_features" to 15, "current_position" to 50))
        assertEquals(1, registry().size)
        arrive(view)
        assertEquals(1, registry().size)
    }

    @Test fun updateKeepsLoadedNotes() {
        val view = sheet("update.test", "on", mapOf(
            "supported_features" to 17, "installed_version" to "1.0", "latest_version" to "1.1", "in_progress" to false,
        ))
        requests.single { it.first == "update/release_notes" }.second(true, "Faster start", null)
        shadowOf(Looper.getMainLooper()).idle()
        arrive(view)
        assertEquals(1, requests.count { it.first == "update/release_notes" })
        assertTrue(all(view).filterIsInstance<TextView>().any { it.text.toString() == "Faster start" })
    }
}
