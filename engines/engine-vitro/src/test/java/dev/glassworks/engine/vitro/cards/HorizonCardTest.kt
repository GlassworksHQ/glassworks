/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.testContext
import dev.glassworks.engine.vitro.testSession
import dev.glassworks.engine.vitro.testTheme
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.useTestSession
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.TimeZone
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HorizonCardTest {
    private val savedLocale = HaLocale.current
    private val savedServerZone = HaLocale.serverTimeZone

    @After fun restore() {
        VitroClock.reset()
        HaLocale.reset()
        savedServerZone?.let { HaLocale.applyConfig(JSONObject().put("time_zone", it)) }
        HaLocale.set(savedLocale, notify = false)
    }

    private fun config(lat: Double, lon: Double, elev: Double, zone: String) = JSONObject()
        .put("latitude", lat).put("longitude", lon).put("elevation", elev).put("time_zone", zone)

    private fun ctx(activity: Activity, dark: Boolean, haConfig: JSONObject): VitroCardContext {
        val store = EntityStore()
        return testContext(
            context = activity,
            store = store,
            theme = testTheme(dark),
            session = testSession(store = store, haConfig = { haConfig }),
        )
    }

    private fun textsOf(root: View): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v is TextView) out += v.text.toString()
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    private fun layoutAt(view: View, widthPx: Int) {
        view.measure(MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun drawIntoBitmap(view: View): Bitmap {
        val bmp = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        return bmp
    }

    @Test fun rendersDayAndDarkNightAtNarrowAndWideWidths() {
        RuntimeEnvironment.setQualifiers("+240dpi")
        HaLocale.set(FrontendLocale(language = "en", timeFormat = "24", timeZone = "server"), notify = false)
        HaLocale.applyConfig(JSONObject().put("time_zone", "UTC"))
        val loc = config(52.0, -79.0, 111.0, "America/New_York")
        // 2026-06-21T16:30:00Z = 12:30 EDT (daytime in America/New_York) vs 2026-06-21T04:30:00Z = 00:30 EDT (night)
        val dayMs = 1_782_059_400_000L
        val nightMs = 1_782_016_200_000L
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            for ((dark, nowMs) in listOf(false to dayMs, true to nightMs)) {
                VitroClock.freeze(nowMs)
                val card = HorizonCardView(ctx(activity, dark, loc), requireNotNull(HorizonSky.from(loc)), null)
                activity.setContentView(card)
                for (widthCss in listOf(150, 672)) {
                    val widthPx = (widthCss * 1.5f).toInt()
                    layoutAt(card, widthPx)
                    assertTrue("exactHeightPx valid", !card.exactHeightPx.isNaN() && card.exactHeightPx > 0f)
                    val texts = textsOf(card)
                    assertEquals(listOf("Sunrise", "Sunset", "Dawn", "Solar noon", "Dusk"), listOf(texts[0], texts[2], texts[4], texts[6], texts[8]))
                    // Sunrise in June at 52N -79W is 04:53 EDT, NOT 08:53 UTC (verifies server zone formatting).
                    assertTrue("formatted in server zone: ${texts[1]}", texts[1].startsWith("04:") || texts[1].startsWith("4:"))
                    val bmp = drawIntoBitmap(card.graphView)
                    val pixels = IntArray(bmp.width * bmp.height)
                    bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                    assertTrue("graph draws pixels at $widthCss dark=$dark", pixels.any { it != 0 })
                    bmp.recycle()
                }
            }
        }
    }

    @Test fun swedishLanguageSouthernFlipAndPolarDays() {
        RuntimeEnvironment.setQualifiers("+240dpi")
        HaLocale.set(FrontendLocale(language = "en", timeFormat = "24", timeZone = "server"), notify = false)
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            // 1. Swedish language override
            VitroClock.freeze(1_782_043_200_000L) // 2026-06-21T12:00:00Z
            val seLoc = config(59.33, 18.07, 28.0, "Europe/Stockholm")
            val seCard = HorizonCardView(ctx(activity, dark = false, seLoc), requireNotNull(HorizonSky.from(seLoc)), "sv")
            activity.setContentView(seCard)
            layoutAt(seCard, 225) // 150 CSS px: long Swedish header words overflow ha-card like GeckoView
            assertFalse("overflowing Swedish row spills past card bounds", seCard.clipChildren)
            layoutAt(seCard, 486)
            assertTrue("wide Swedish row restores card clipping", seCard.clipChildren)
            val seTexts = textsOf(seCard)
            assertEquals("Soluppgång", seTexts[0])
            assertEquals("Solnedgång", seTexts[2])

            // 2. Southern hemisphere flips horizontal order (Sunset left, Sunrise right; Dusk left, Dawn right)
            val auLoc = config(-35.0, 147.0, 320.0, "Australia/Sydney")
            val auSky = requireNotNull(HorizonSky.from(auLoc))
            assertTrue(auSky.flip)
            val auCard = HorizonCardView(ctx(activity, dark = false, auLoc), auSky, "en")
            layoutAt(auCard, 486)
            val headerRow = auCard.getChildAt(0) as ViewGroup
            val sunriseView = headerRow.getChildAt(0)
            val sunsetView = headerRow.getChildAt(2)
            assertTrue("Sunset left of Sunrise in southern flip", sunsetView.left < sunriseView.left)

            // 3. Polar day (81N in June) and polar night (81N in Dec): missing events show "-" and graph still draws
            val polarLoc = config(81.0, 16.0, 15.0, "Europe/Oslo")
            for (polarMs in listOf(1_782_043_200_000L, 1_797_854_400_000L)) {
                VitroClock.freeze(polarMs)
                val polarCard = HorizonCardView(ctx(activity, dark = true, polarLoc), requireNotNull(HorizonSky.from(polarLoc)), "en")
                layoutAt(polarCard, 486)
                val polarTexts = textsOf(polarCard)
                assertEquals("-", polarTexts[1]) // Sunrise
                assertEquals("-", polarTexts[3]) // Sunset
                val bmp = drawIntoBitmap(polarCard.graphView)
                assertTrue(bmp.width > 0 && bmp.height > 0)
                bmp.recycle()
            }
        }
    }

    @Test fun timerRunsOnlyWhileOnScreenAndDoesNoWorkInCachedViews() {
        RuntimeEnvironment.setQualifiers("+240dpi")
        val loc = config(52.0, -79.0, 111.0, "America/New_York")
        val startMs = 1_782_059_400_000L
        VitroClock.freeze(startMs)
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val card = HorizonCardView(ctx(activity, dark = true, loc), requireNotNull(HorizonSky.from(loc)), null)
            // Before attach: no timer and no cached sky bitmap.
            assertFalse(card.timerPending)
            assertEquals(0, card.graphView.cachedBytes)

            activity.setContentView(card)
            layoutAt(card, 1008)
            assertTrue("timer armed while on screen", card.timerPending)
            val bmp = drawIntoBitmap(card.graphView)
            bmp.recycle()
            assertEquals(1, card.graphView.skyBuilds)
            assertTrue(card.graphView.cachedBytes > 0)

            // Same instant on a 20 s tick: nothing moved by a pixel -> update() returns false (no redraw).
            assertFalse("unchanged instant does not invalidate", card.update())

            // Advancing clock by 30 minutes moves sun/moon >= 1 px -> update() returns true, sky cache NOT rebuilt.
            VitroClock.freeze(startMs + 1_800_000L)
            assertTrue("moved sun invalidates", card.update())
            val bmp2 = drawIntoBitmap(card.graphView)
            bmp2.recycle()
            assertEquals("sky cache reused across ticks", 1, card.graphView.skyBuilds)

            // Cached view (setViewHidden): timer stops immediately and cached sky bitmap is freed.
            card.setViewHidden(true)
            assertFalse("timer cancelled in cached view", card.timerPending)
            assertEquals("sky cache released in cached view", 0, card.graphView.cachedBytes)
            ShadowLooper.idleMainLooper(60, TimeUnit.SECONDS)
            assertFalse("timer stays idle while hidden", card.timerPending)
            assertEquals(0, card.graphView.cachedBytes)

            // Resume: catches up and re-arms timer.
            card.setViewHidden(false)
            assertTrue("timer re-armed on resume", card.timerPending)

            // Scrolled off-screen (ViewportCull -> setCulled): timer stops and cache is freed.
            card.setCulled(true)
            assertFalse("timer cancelled when culled", card.timerPending)
            assertEquals(0, card.graphView.cachedBytes)
            card.setCulled(false)
            assertTrue(card.timerPending)

            // Detach: timer stops and cache is freed.
            (card.parent as ViewGroup).removeView(card)
            assertFalse(card.timerPending)
            assertEquals(0, card.graphView.cachedBytes)
        }
    }

    @Test fun skyPictureBuiltOncePerSizeAndMeasuresLargestWidthRedraw() {
        RuntimeEnvironment.setQualifiers("+240dpi")
        val loc = config(52.0, -79.0, 111.0, "America/New_York")
        val startMs = 1_782_059_400_000L
        VitroClock.freeze(startMs)
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val card = HorizonCardView(ctx(activity, dark = true, loc), requireNotNull(HorizonSky.from(loc)), null)
            activity.setContentView(card)
            // Largest parity width: 672 CSS px at 1.5x = 1008 device px.
            layoutAt(card, 1008)
            val graph = card.graphView
            val target = Bitmap.createBitmap(graph.width, graph.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(target)
            graph.draw(canvas)
            assertEquals(1, graph.skyBuilds)
            val expectedBytes = graph.width * graph.height * 4
            assertEquals(expectedBytes, graph.cachedBytes)

            // Warmup then measure 200 redraws at largest width (reusing cached sky picture).
            repeat(20) { graph.draw(canvas) }
            val t0 = System.nanoTime()
            repeat(200) { graph.draw(canvas) }
            val avgUs = (System.nanoTime() - t0) / 200_000.0
            assertEquals("no sky rebuild across redraws", 1, graph.skyBuilds)
            System.out.println("HORIZON_BENCH width=${graph.width} height=${graph.height} bytes=${graph.cachedBytes} avg_redraw_us=${String.format("%.1f", avgUs)}")

            // Resize rebuilds sky picture once.
            layoutAt(card, 486)
            val narrow = Bitmap.createBitmap(graph.width, graph.height, Bitmap.Config.ARGB_8888)
            graph.draw(Canvas(narrow))
            assertEquals(2, graph.skyBuilds)
            assertEquals(graph.width * graph.height * 4, graph.cachedBytes)
            assertNotEquals(expectedBytes, graph.cachedBytes)
            narrow.recycle()
            target.recycle()
        }
    }

    @Test fun fallsBackToIslandWhenLocationMissing() {
        RuntimeEnvironment.setQualifiers("+240dpi")
        VitroClock.freeze(1_782_059_400_000L)
        fun collect(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { collect(g.getChildAt(it)) } } ?: emptyList())
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val dash = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[{"type":"custom:horizon-card"}]}]}"""))

            val missing = VitroView(activity, EntityStore(), 0).apply {
                holdFirstBuildForStatesMs = 0
                useTestSession(haConfig = { JSONObject() })
            }
            missing.setDashboard(dash, null)
            activity.setContentView(missing)
            ShadowLooper.idleMainLooper()
            val missingViews = collect(missing)
            assertFalse("missing HA config must not build native HorizonCardView", missingViews.any { it is HorizonCardView })
            assertTrue("missing HA config falls back to WebIslandCardView", missingViews.any { it is WebIslandCardView })

            val goodLoc = config(52.0, -79.0, 111.0, "America/New_York")
            val present = VitroView(activity, EntityStore(), 0).apply {
                holdFirstBuildForStatesMs = 0
                useTestSession(haConfig = { goodLoc })
            }
            present.setDashboard(dash, null)
            activity.setContentView(present)
            ShadowLooper.idleMainLooper()
            val presentViews = collect(present)
            assertTrue("valid HA config builds native HorizonCardView", presentViews.any { it is HorizonCardView })
            assertFalse("valid HA config uses no WebIslandCardView", presentViews.any { it is WebIslandCardView })
        }
    }

    @Test fun formats12HourPeriodSmallerAndStripsBulgarianSuffix() {
        RuntimeEnvironment.setQualifiers("+240dpi")
        val loc = config(52.0, -79.0, 111.0, "America/New_York")
        VitroClock.freeze(1_782_059_400_000L)
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            HaLocale.set(FrontendLocale(language = "en", timeFormat = "12", timeZone = "server"), notify = false)
            val card12 = HorizonCardView(ctx(activity, dark = false, loc), requireNotNull(HorizonSky.from(loc)), null)
            layoutAt(card12, 486)
            val headerRow = card12.getChildAt(0) as ViewGroup
            val sunriseValue = headerRow.getChildAt(1) as TextView
            val spanned = sunriseValue.text as? Spanned
            assertTrue("12-hour time has RelativeSizeSpan for AM/PM: ${sunriseValue.text}",
                spanned != null && spanned.getSpans(0, spanned.length, RelativeSizeSpan::class.java).any { it.sizeChange == 0.7f })

            HaLocale.set(FrontendLocale(language = "bg", timeFormat = "24", timeZone = "server"), notify = false)
            val cardBg = HorizonCardView(ctx(activity, dark = false, loc), requireNotNull(HorizonSky.from(loc)), "bg")
            layoutAt(cardBg, 486)
            val bgTexts = textsOf(cardBg)
            assertEquals("Изгрев", bgTexts[0])
            assertFalse("Bulgarian suffix stripped: ${bgTexts[1]}", bgTexts[1].contains("ч."))
        }
    }

    @Test fun routesOnlyDefaultAndValidLanguageToNative() {
        fun tier(json: String) = CardRouter.tier(LovelaceParser.parseCard(JSONObject(json)))
        assertEquals(CardTier.NATIVE_HACS, tier("""{"type":"custom:horizon-card"}"""))
        assertEquals(CardTier.NATIVE_HACS, tier("""{"type":"custom:horizon-card","language":"sv"}"""))
        assertEquals(CardTier.WEB_ISLAND, tier("""{"type":"custom:horizon-card","language":"zz"}"""))
        assertEquals(CardTier.WEB_ISLAND, tier("""{"type":"custom:horizon-card","fields":false}"""))
        assertEquals(CardTier.WEB_ISLAND, tier("""{"type":"custom:horizon-card","time_zone":"UTC"}"""))
        assertEquals(CardTier.WEB_ISLAND, tier("""{"type":"custom:horizon-card","graph":false}"""))
        assertEquals(CardTier.WEB_ISLAND, tier("""{"type":"custom:horizon-card","refresh_period":1}"""))
        assertEquals(CardTier.WEB_ISLAND, tier("""{"type":"custom:horizon-card","tap_action":{"action":"more-info"}}"""))
    }
}
