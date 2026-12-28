/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TileLabelColumn
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CarrierParams
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * #2230 / #2771 / #2965: GeckoView lays a tile card's border out floored to whole device px and `ha-tile-container`'s
 * margin as `-border` CSS px, so the tile's content starts at a fraction of a px (14.5 px into the card at 1.5x).
 * [TileLabelColumn.startOffsetPx] is the single owner of the horizontal text start offset (combining the card's
 * origin fraction, the border remainder, and [ExactOrigin.alignTile]'s snap delta without double-counting in
 * [GeckoCutText.textOriginPx]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TileTextOriginTest {
    private fun ctx(activity: Activity, borderPx: Int = 1): VitroCardContext {
        val store = EntityStore().apply {
            for (n in listOf("a", "b")) putLocal(EntityState("light.$n", "on", mapOf("friendly_name" to "Lamp ${n.uppercase()}")))
        }
        val catalog = if (borderPx == 1) ThemeCatalog() else ThemeCatalog(
            defaultTheme = "Border",
            defaultDarkTheme = "Border",
            themes = mapOf("Border" to ThemeCatalog.ThemeDefinition(base = mapOf("ha-card-border-width" to "${borderPx}px"))),
        )
        return VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(catalog, true),
            resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {},
            openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun tile(ctx: VitroCardContext, entity: String) =
        TileCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "$entity"}""")))

    /** The tile's name and state lines. */
    private fun lines(t: TileCardView) = listOf("titleView", "stateView").map {
        TileCardView::class.java.getDeclaredField(it).apply { isAccessible = true }.get(t) as GeckoCutText
    }

    private fun lay(root: View, width: Int) {
        ShadowLooper.idleMainLooper()
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, width, 300)
    }

    private fun paintedStarts(root: View, targets: List<View>): List<Float> {
        val starts = mutableListOf<Float>()
        for (line in targets) {
            line.foreground = object : ColorDrawable() {
                override fun draw(canvas: Canvas) {
                    val pt = floatArrayOf(0f, 0f)
                    canvas.matrix.mapPoints(pt)
                    starts.add(pt[0])
                }
            }
        }
        val bmp = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        bmp.recycle()
        return starts
    }

    @Test
    fun aTilesNameAndStateAreDrawnFromItsContentsExactOrigin() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val dp = activity.resources.displayMetrics.density
            val ctx = ctx(activity)
            val a = tile(ctx, "light.a")
            val b = tile(ctx, "light.b")
            val r = HorizontalStackRow(activity, Math.round(8 * dp)).apply {
                dividerDrawable = android.graphics.drawable.GradientDrawable().apply { setSize(Math.round(8 * dp), 0) }
                showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
                for (c in listOf(a, b)) addView(c, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            // 225 px (150 CSS) less a 12 px gap: the first card at 0, the second at exactly 118.5.
            lay(r, 225)
            val colA = lines(a).first().parent as TileLabelColumn
            val colB = lines(b).first().parent as TileLabelColumn
            // Single owner: TileLabelColumn carries the offset, GeckoCutText.textOriginPx stays 0 (no double-count).
            assertEquals(-0.5f, colA.startOffsetPx, 1e-4f)
            assertEquals(0f, colB.startOffsetPx, 1e-4f)
            for (t in lines(a) + lines(b)) {
                assertEquals("no double-count in textOriginPx", 0f, t.textOriginPx, 1e-4f)
                assertEquals(0f, t.translationX)
            }
            assertTrue("keep outline fast path on a", colA.matrix.isIdentity)
            assertTrue("keep outline fast path on b", colB.matrix.isIdentity)
            // First tile: 0 + (-0.5) + 84 = 83.5; second tile (at 118.5, laid out at 119): 118.5 + (-0.5) + 84 = 202.0.
            assertEquals(listOf(83.5f, 83.5f, 202.0f, 202.0f), paintedStarts(r, lines(a) + lines(b)))
            // Laid out again: nothing accumulates.
            lay(r, 225)
            assertEquals(-0.5f, colA.startOffsetPx, 1e-4f)
            assertEquals(0f, colB.startOffsetPx, 1e-4f)
        }
    }

    @Test
    fun tileTextStartMatchesExactBorderRemainderAcrossDensitiesBordersDirectionsAndOrigins() {
        val dpis = listOf(160, 213, 240, 280, 320, 360, 420, 480, 520, 560)
        for (dpi in dpis) {
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val activity = controller.get()
                val dp = activity.resources.displayMetrics.density
                val app = activity.applicationInfo
                val savedFlags = app.flags
                app.flags = savedFlags or ApplicationInfo.FLAG_SUPPORTS_RTL
                try {
                    for (border in listOf(0, 1, 4)) {
                        val c = ctx(activity, borderPx = border)
                        val over = CardSurface.borderPx(border.toFloat(), dp) - border * dp
                        val width = (324 * dp).toInt()
                        for (rtl in listOf(false, true)) {
                            for (origin in listOf(0f, -0.5f)) {
                                val t = tile(c, "light.a").apply {
                                    layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                                }
                                val host = LinearLayout(activity).apply {
                                    layoutDirection = t.layoutDirection
                                    addView(t, CarrierParams(width, 300).apply { originFraction = origin })
                                }
                                lay(host, width)
                                val textLines = lines(t)
                                val col = textLines.first().parent as TileLabelColumn
                                val container = t.tileContainer!!
                                for (line in textLines) {
                                    assertEquals("dpi=$dpi b=$border rtl=$rtl f=$origin textOriginPx", 0f, line.textOriginPx, 1e-4f)
                                }
                                assertTrue("dpi=$dpi b=$border rtl=$rtl f=$origin identity matrix", col.matrix.isIdentity)
                                // Total horizontal draw start of tileContainer matches the exact CSS edge (origin + over in LTR, width + origin - over in RTL).
                                val actualEdge = (if (rtl) container.right else container.left) + col.startOffsetPx
                                val expectedEdge = if (rtl) width + origin - over else origin + over
                                assertEquals("dpi=$dpi b=$border rtl=$rtl f=$origin edge", expectedEdge, actualEdge, 1e-3f)
                                // Canvas matrix of the first label matches its laid position plus startOffsetPx.
                                val painted = paintedStarts(t, listOf(textLines.first())).single()
                                val laidInTile = container.left + (col.parent as View).left + col.left + textLines.first().left
                                assertEquals("dpi=$dpi b=$border rtl=$rtl f=$origin canvas", laidInTile + col.startOffsetPx, painted, 1e-3f)
                            }
                        }
                    }
                } finally {
                    app.flags = savedFlags
                }
            }
        }
    }
}
