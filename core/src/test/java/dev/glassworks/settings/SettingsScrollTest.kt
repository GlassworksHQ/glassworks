/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.ui.Uplight
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsScrollTest {
    private val bakeOn = Uplight.bakeOn
    @Before fun lightInPlace() { Uplight.bakeOn = { it.run() } }
    @After fun lightAsItWas() { Uplight.bakeOn = bakeOn }

    private fun views(root: View): Sequence<View> = generateSequence(listOf(root)) { level ->
        level.flatMap { v ->
            (v as? ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) } }.orEmpty()
        }.ifEmpty { null }
    }.flatten()

    @Test
    fun fadeScrollViewScalesGradientLengthAtFullAlphaNearScrollEnds() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val scroller = FadeScrollView(activity, Color.RED).apply {
            setFadingEdgeLength(40)
            addView(View(activity).apply {
                minimumWidth = 100
                minimumHeight = 400
                setBackgroundColor(Color.WHITE)
            }, FrameLayout.LayoutParams(100, 400))
        }
        val host = FrameLayout(activity).apply {
            addView(scroller, FrameLayout.LayoutParams(100, 100))
        }
        host.measure(
            View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY),
        )
        host.layout(0, 0, 100, 100)
        assertTrue("scroll child must exceed viewport height", scroller.getChildAt(0).height == 400)

        // Scroll 20 px from top (topStrength = 0.5): top edge stays full red and clears by y=20.
        scroller.scrollTo(0, 20)
        val topBmp = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        host.draw(Canvas(topBmp))
        val topEdge = topBmp.getPixel(50, 0)
        val topMid = topBmp.getPixel(50, 10)
        val topPastHalf = topBmp.getPixel(50, 22)
        assertTrue(
            "top edge keeps full fade strength (not halved alpha): red=${Color.red(topEdge)}, green=${Color.green(topEdge)}",
            Color.red(topEdge) > 245 && Color.green(topEdge) < 30,
        )
        assertTrue(
            "top fade blends smoothly at midpoint (10px): green=${Color.green(topMid)}",
            Color.green(topMid) in 90..170,
        )
        assertTrue(
            "top fade ends at scaled length (20px): green=${Color.green(topPastHalf)}",
            Color.green(topPastHalf) > 245,
        )

        // Scroll 20 px from bottom (maxScroll=300, scrollY=280 -> botStrength = 0.5): bottom edge stays full red and clears by y=78.
        scroller.scrollTo(0, 280)
        val botBmp = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        host.draw(Canvas(botBmp))
        val botEdge = botBmp.getPixel(50, 99)
        val botMid = botBmp.getPixel(50, 89)
        val botAboveHalf = botBmp.getPixel(50, 77)
        assertTrue(
            "bottom edge keeps full fade strength anchored at bottom: red=${Color.red(botEdge)}, green=${Color.green(botEdge)}",
            Color.red(botEdge) > 245 && Color.green(botEdge) < 30,
        )
        assertTrue(
            "bottom fade blends smoothly at midpoint (10px from bottom): green=${Color.green(botMid)}",
            Color.green(botMid) in 90..170,
        )
        assertTrue(
            "bottom fade ends at scaled length (20px from bottom): green=${Color.green(botAboveHalf)}",
            Color.green(botAboveHalf) > 245,
        )
    }

    @Test
    fun aPageHearsThatItWasOpenedAndNotThatItWasDrawnAgain() {
        val opened = ArrayList<String>()
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        fun model() = KioskSettingsOverlay.Model(listOf("one", "two").map { id ->
            SettingsSection(id, "Page $id", listOf(SettingsItem.Note { "On $id" }), opened = { opened += id })
        }, "0.4.3", emptySet())
        val overlay = KioskSettingsOverlay(activity).apply { reload = ::model }
        activity.setContentView(overlay, ViewGroup.LayoutParams(-1, -1))
        overlay.show(model())
        ShadowLooper.idleMainLooper()
        assertEquals("the menu opens on it", listOf("one"), opened)
        overlay.refresh()
        assertEquals(listOf("one"), opened)
        // The innermost: what's around the sidebar takes taps too.
        views(overlay).last { v -> v.isClickable && views(v).any { (it as? android.widget.TextView)?.text?.toString() == "Page two" } }.performClick()
        ShadowLooper.idleMainLooper()
        overlay.refresh()
        assertEquals(listOf("one", "two"), opened)
    }

    @Test
    fun shardSectionLoadsLateArrivingArtworkOnRefreshAndDetachesOnTabLeave() {
        var artReady = false
        lateinit var finish: (String?) -> Unit
        val artBytes = ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.BLUE)
                compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }.toByteArray()

        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        fun model() = KioskSettingsOverlay.Model(listOf(
            SettingsSection("shards", "Shards", ShardCatalogRows(
                intro = SettingsItem.Note { "Catalog intro" },
                cards = listOf(
                    ShardCatalogRows.Card(
                        id = "lateart",
                        name = "Late Art",
                        description = SettingsItem.Note { "Card description" },
                        uses = SettingsItem.Info({ "Uses" }, { "Network" }),
                        state = SettingsItem.Action("Update shard", { "" }, "Update") { finish = it },
                        artworkProvider = { if (artReady) ByteArrayInputStream(artBytes) else null },
                    ),
                ),
                remaining = emptyList(),
            )),
            SettingsSection("other", "Other", listOf(SettingsItem.Note { "Other tab" })),
        ), "0.4.3", emptySet())

        val overlay = KioskSettingsOverlay(activity).apply { reload = ::model }
        activity.setContentView(overlay, ViewGroup.LayoutParams(-1, -1))
        overlay.show(model())
        ShadowLooper.idleMainLooper()
        overlay.measure(
            View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
        )
        overlay.layout(0, 0, 1440, 720)

        // Before download finishes: no shard artwork ImageView is shown.
        assertTrue(
            "no shard artwork ImageView before download",
            views(overlay).filterIsInstance<ImageView>().none { it.isShown },
        )

        // Once artwork downloads while Shards is open, refresh() renders it in place.
        artReady = true
        overlay.refresh()
        ShadowLooper.idleMainLooper()
        assertTrue(
            "late-arriving shard artwork shown on refresh",
            views(overlay).filterIsInstance<ImageView>().any { it.isShown && it.drawable != null },
        )

        // Switching to another tab detaches the shard grid and its artwork immediately.
        val sidebar = views(overlay).filterIsInstance<SettingsSidebar>().single()
        views(sidebar).first { it.isClickable && it.contentDescription == "Other" }.performClick()
        ShadowLooper.idleMainLooper()
        assertTrue(
            "shard artwork ImageView released after leaving Shards tab",
            views(overlay).filterIsInstance<ImageView>().none { it.drawable != null },
        )

        views(sidebar).first { it.contentDescription == dev.glassworks.manage.SettingsNav.allShardsTitle }.performClick()
        views(overlay).first { it.contentDescription == "Update shard" }.performClick()
        overlay.hide()
        ShadowLooper.idleMainLooper(1L, java.util.concurrent.TimeUnit.SECONDS)
        fun hasArtwork() = views(overlay).filterIsInstance<ImageView>().any { it.drawable != null }
        assertFalse("closing releases the artwork", hasArtwork())
        finish(null)
        ShadowLooper.idleMainLooper()
        assertFalse("a late update must not rebuild the hidden grid", hasArtwork())
        overlay.show(model())
        ShadowLooper.idleMainLooper()
        assertTrue("reopening builds a fresh grid", hasArtwork())
    }

    @Test
    fun shardsToOverviewDetachesArtworkImmediately() {
        val artBytes = ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.BLUE)
                compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }.toByteArray()

        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val shardSection = SettingsSection("shards", "Shards", ShardCatalogRows(
            intro = SettingsItem.Note { "Catalog intro" },
            cards = listOf(
                ShardCatalogRows.Card(
                    id = "artcard",
                    name = "Art Card",
                    description = SettingsItem.Note { "Desc" },
                    uses = SettingsItem.Info({ "Uses" }, { "Network" }),
                    state = SettingsItem.Info({ "Installed" }, { "1.0" }),
                    artworkProvider = { ByteArrayInputStream(artBytes) },
                ),
            ),
            remaining = emptyList(),
        ))
        val model = KioskSettingsOverlay.Model(listOf(shardSection), "0.4.3", emptySet())
        val status = dev.glassworks.manage.PanelStatus(
            name = "Panel",
            frame = "XL",
            version = "0.4.3",
            uptimeMs = 1_000L,
            haBase = null,
            tiles = emptyList(),
            panes = emptyList(),
            sections = model.sections,
            about = emptyList(),
        )
        val actions = object : dev.glassworks.manage.PanelActions {
            override fun reloadDashboard(): String? = null
            override fun restartApp(): String? = null
            override val canReboot: Boolean = false
            override fun reboot(): String? = null
            override fun checkForUpdates(): String? = null
        }
        val overlay = KioskSettingsOverlay(activity).apply {
            reload = { model }
            overview = KioskSettingsOverlay.Overview(
                status = { status },
                actions = actions,
                statusFor = { status },
            )
        }
        activity.setContentView(overlay, ViewGroup.LayoutParams(-1, -1))
        overlay.show(model)
        ShadowLooper.idleMainLooper()
        overlay.measure(
            View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
        )
        overlay.layout(0, 0, 1440, 720)

        val sidebar = views(overlay).filterIsInstance<SettingsSidebar>().single()
        val shardsLabel = dev.glassworks.manage.SettingsNav.allShardsTitle
        views(sidebar).first { it.isClickable && it.contentDescription == shardsLabel }.performClick()
        ShadowLooper.idleMainLooper()
        assertTrue(
            "shard artwork ImageView attached on Shards tab",
            views(overlay).filterIsInstance<ImageView>().any { it.drawable != null },
        )

        val overviewLabel = settingsText("settings.nav.overview")
        views(sidebar).first { it.isClickable && it.contentDescription == overviewLabel }.performClick()
        ShadowLooper.idleMainLooper()
        assertTrue(
            "Shards -> Overview detaches shard grid and artwork immediately",
            views(overlay).filterIsInstance<ImageView>().none { it.drawable != null },
        )
    }

    /** Shards paused after a crash: why was under the install cards, off the S1's screen. */
    @Test
    fun whatStoppedTheShardsIsOverTheCards() {
        val stopped = SettingsItem.Status({ "Glassworks paused the shards." }, { false }, { true })
        val trust = SettingsItem.Note { "Trust" }
        val rows = ShardCatalogRows(SettingsItem.Note { "Catalog intro" }, emptyList(), listOf(trust, stopped))
        org.junit.Assert.assertSame(stopped, rows.first())
        org.junit.Assert.assertEquals(listOf<SettingsItem>(trust), rows.remaining)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val overlay = KioskSettingsOverlay(activity)
        activity.setContentView(overlay, ViewGroup.LayoutParams(-1, -1))
        overlay.show(KioskSettingsOverlay.Model(listOf(SettingsSection("shards", "Shards", rows)), "0.4.3", emptySet()))
        ShadowLooper.idleMainLooper()
        fun words(v: android.view.View): List<String> = if (v is ViewGroup) (0 until v.childCount).flatMap { words(v.getChildAt(it)) } else listOfNotNull((v as? android.widget.TextView)?.text?.toString())
        val wanted = listOf("Glassworks paused the shards.", "Catalog intro", "Trust")
        org.junit.Assert.assertEquals(wanted, words(overlay).filter { it in wanted })
    }
}
