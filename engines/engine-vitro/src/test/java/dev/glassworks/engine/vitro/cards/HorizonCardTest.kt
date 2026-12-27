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
import dev.glassworks.engine.vitro.compat.CardCompat
import dev.glassworks.engine.vitro.compat.CardRoute
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.testContext
import dev.glassworks.engine.vitro.testSession
import dev.glassworks.engine.vitro.testTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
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
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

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
        fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))
        fun tier(json: String) = CardRouter.tier(card(json))
        assertEquals(CardTier.NATIVE_HACS, tier("""{"type":"custom:horizon-card"}"""))
        assertEquals(CardTier.NATIVE_HACS, tier("""{"type":"custom:horizon-card","language":"sv"}"""))
        assertEquals(CardTier.NATIVE_HACS, tier("""{"type":"custom:horizon-card","language":null}"""))
        assertEquals(CardTier.WEB_ISLAND, tier("""{"type":"custom:horizon-card","language":"zz"}"""))
        assertEquals(CardTier.WEB_ISLAND, tier("""{"type":"custom:horizon-card","fields":false}"""))
        assertEquals(CardTier.WEB_ISLAND, tier("""{"type":"custom:horizon-card","time_zone":"UTC"}"""))
        assertEquals(CardTier.WEB_ISLAND, tier("""{"type":"custom:horizon-card","graph":false}"""))
        assertEquals(CardTier.WEB_ISLAND, tier("""{"type":"custom:horizon-card","refresh_period":1}"""))
        assertEquals(CardTier.WEB_ISLAND, tier("""{"type":"custom:horizon-card","tap_action":{"action":"more-info"}}"""))
        // Null values that change defaults or throw upstream must fall back to the web island.
        for (key in listOf("moon", "now", "title", "latitude", "longitude", "time_zone")) {
            assertEquals("$key: null falls back", CardTier.WEB_ISLAND, tier("""{"type":"custom:horizon-card","$key":null}"""))
        }

        // Real HACS script name (hacs.json -> lovelace-horizon-card.js) vs missing or mismatched script.
        val realScripts = IslandScripts.of(listOf(LovelaceResource("/hacsfiles/lovelace-horizon-card/lovelace-horizon-card.js?hacstag=1", "module")))
        val wrongScripts = IslandScripts.of(listOf(LovelaceResource("/hacsfiles/horizon-card/horizon-card.js", "module")))
        val noScripts = IslandScripts.of(emptyList())
        for (unsupported in listOf(
            """{"type":"custom:horizon-card","graph":false}""",
            """{"type":"custom:horizon-card","title":"Test"}""",
            """{"type":"custom:horizon-card","fields":false}""",
            """{"type":"custom:horizon-card","unknown_option":1}""",
        )) {
            val verdict = CardCompat.check(card(unsupported))
            assertEquals(CardRoute.ISLAND, verdict.route)
            assertTrue("real HACS script routes to island: $unsupported", verdict.inIsland(realScripts))
            assertFalse("wrong filename does not match HACS script: $unsupported", verdict.inIsland(wrongScripts))
            assertFalse("missing script keeps native fallback: $unsupported", verdict.inIsland(noScripts))
        }
    }

    @Test fun fallsBackToIslandOnHcCardModAndThemeVars() {
        RuntimeEnvironment.setQualifiers("+240dpi")
        VitroClock.freeze(1_782_059_400_000L)
        val modCard = LovelaceParser.parseCard(JSONObject("""{"type":"custom:horizon-card","card_mod":{"style":"ha-card { --hc-card-padding: 0; --hc-day-color: red; }"}}"""))
        val verdict = CardCompat.check(modCard)
        assertEquals("--hc-* in card_mod falls back to island", CardRoute.ISLAND, verdict.route)
        val withBoth = IslandScripts.of(listOf(
            LovelaceResource("/hacsfiles/lovelace-horizon-card/lovelace-horizon-card.js", "module"),
            LovelaceResource("/hacsfiles/lovelace-card-mod/card-mod.js", "module"),
        ))
        assertTrue(verdict.inIsland(withBoth))

        fun collect(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { collect(g.getChildAt(it)) } } ?: emptyList())
        val goodLoc = config(52.0, -79.0, 111.0, "America/New_York")
        val dash = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[{"type":"custom:horizon-card"}]}]}"""))
        val catalog = ThemeCatalog(
            defaultTheme = "HorizonThemed",
            defaultDarkTheme = "HorizonThemed",
            themes = mapOf("HorizonThemed" to ThemeCatalog.ThemeDefinition(base = mapOf("hc-day-color" to "red"))),
        )
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val view = VitroView(activity, EntityStore(), 0).apply {
                holdFirstBuildForStatesMs = 0
                useTestSession(haConfig = { goodLoc })
                setThemes(catalog)
            }
            view.setDashboard(dash, null)
            activity.setContentView(view)
            ShadowLooper.idleMainLooper()
            val all = collect(view)
            assertFalse("theme --hc-* override must not build native HorizonCardView", all.any { it is HorizonCardView })
            assertTrue("theme --hc-* override falls back to WebIslandCardView", all.any { it is WebIslandCardView })

            // Inherited --hc-* from a wrapping stack's card_mod arrives via ctx.cardVars.
            val stackDash = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[{"type":"vertical-stack","card_mod":{"style":":host { --hc-day-color: red; }"},"cards":[{"type":"custom:horizon-card"}]}]}]}"""))
            val stackView = VitroView(activity, EntityStore(), 0).apply {
                holdFirstBuildForStatesMs = 0
                useTestSession(haConfig = { goodLoc })
            }
            stackView.setDashboard(stackDash, null)
            activity.setContentView(stackView)
            ShadowLooper.idleMainLooper()
            val stackAll = collect(stackView)
            assertFalse("stack card_mod --hc-* override must not build native HorizonCardView", stackAll.any { it is HorizonCardView })
            assertTrue("stack card_mod --hc-* override falls back to WebIslandCardView", stackAll.any { it is WebIslandCardView })
        }
    }

    @Test fun matchesUpstreamClockCycleForKoreanGreekTraditionalChineseAndJapanese() {
        RuntimeEnvironment.setQualifiers("+240dpi")
        val loc = config(52.0, -79.0, 111.0, "America/New_York")
        VitroClock.freeze(1_782_059_400_000L) // 2026-06-21 12:30 EDT; noon ~13:18 EDT, sunset ~21:44 EDT
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            // Upstream I18N.ts:73-88 uses 12h for `language` only when formatted text contains ASCII AM/PM.
            HaLocale.set(FrontendLocale(language = "en", timeFormat = "language", timeZone = "server"), notify = false)
            for (lang in listOf("ko", "el", "zh-Hant")) {
                val card = HorizonCardView(ctx(activity, dark = false, loc), requireNotNull(HorizonSky.from(loc)), lang)
                layoutAt(card, 486)
                val sunset = textsOf(card)[3]
                val noon = textsOf(card)[7]
                assertTrue("$lang uses 24h sunset (got $sunset)", sunset.startsWith("21:"))
                assertTrue("$lang uses 24h noon (got $noon)", noon.startsWith("13:"))
            }
            // English `language` keeps AM/PM.
            val enCard = HorizonCardView(ctx(activity, dark = false, loc), requireNotNull(HorizonSky.from(loc)), "en")
            layoutAt(enCard, 486)
            assertTrue("en uses 12h sunset (got ${textsOf(enCard)[3]})", textsOf(enCard)[3].contains("PM"))

            // Explicit Japanese 12h uses h11 (0:xx at noon/midnight, not 12:xx).
            // At lon=0 UTC, June 21 solar noon is ~12:01 UTC -> 午後0:01 in ja h11.
            val utcLoc = config(52.0, 0.0, 0.0, "UTC")
            HaLocale.set(FrontendLocale(language = "ja", timeFormat = "12", timeZone = "server"), notify = false)
            val jaCard = HorizonCardView(ctx(activity, dark = false, utcLoc), requireNotNull(HorizonSky.from(utcLoc)), "ja")
            layoutAt(jaCard, 486)
            val jaNoon = textsOf(jaCard)[7]
            assertTrue("ja explicit 12h noon uses h11 午後0:xx (got $jaNoon)", jaNoon.startsWith("午後0:"))
        }
    }

    @Test fun updatesTimesWhenDeviceTimeZoneChangesInLocalMode() {
        RuntimeEnvironment.setQualifiers("+240dpi")
        val loc = config(52.0, -79.0, 111.0, "America/New_York")
        VitroClock.freeze(1_782_059_400_000L) // 2026-06-21; sunrise is 08:53 UTC = 10:53 CEST (Europe/Stockholm)
        try {
            HaLocale.deviceZoneChanged("UTC")
            HaLocale.set(FrontendLocale(language = "en", timeFormat = "24", timeZone = "local"), notify = false)
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val activity = controller.get()
                val card = HorizonCardView(ctx(activity, dark = false, loc), requireNotNull(HorizonSky.from(loc)), "en")
                layoutAt(card, 486)
                assertTrue("initial local UTC sunrise (got ${textsOf(card)[1]})", textsOf(card)[1].startsWith("08:"))
                HaLocale.deviceZoneChanged("Europe/Stockholm")
                card.update()
                assertTrue("updated local Stockholm sunrise (got ${textsOf(card)[1]})", textsOf(card)[1].startsWith("10:"))
            }
        } finally {
            HaLocale.deviceZoneChanged(null)
        }
    }

    @Test fun polarMonthBoundaryUpdatesCurveOnExistingCard() {
        RuntimeEnvironment.setQualifiers("+240dpi")
        val polar = config(89.0, 0.0, 0.0, "UTC")
        val feb28 = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(2026, Calendar.FEBRUARY, 28, 23, 55, 0)
        }.timeInMillis
        val mar1 = feb28 + 600_000L
        VitroClock.freeze(feb28)
        try {
            HaLocale.deviceZoneChanged("UTC")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val activity = controller.get()
                val card = HorizonCardView(ctx(activity, dark = true, polar), requireNotNull(HorizonSky.from(polar)), "en")
                activity.setContentView(card)
                layoutAt(card, 486)
                val before = drawIntoBitmap(card.graphView)
                VitroClock.freeze(mar1)
                assertTrue("crossing into March 1 in device UTC invalidates polar graph", card.update())
                val after = drawIntoBitmap(card.graphView)
                assertFalse("polar-day curve differs from winter darkness curve", before.sameAs(after))
                // Same instant 2026-03-01 00:05Z is still Feb 28 in device America/New_York -> reverts to winter darkness.
                HaLocale.deviceZoneChanged("America/New_York")
                assertTrue("switching device zone back into Feb 28 invalidates polar graph", card.update())
                val nyWinter = drawIntoBitmap(card.graphView)
                assertFalse("device-zone winter curve differs from UTC polar-day curve at same instant", after.sameAs(nyWinter))
                val freshNy = HorizonCardView(ctx(activity, dark = true, polar), requireNotNull(HorizonSky.from(polar)), "en")
                layoutAt(freshNy, 486)
                val expectedNy = drawIntoBitmap(freshNy.graphView)
                assertTrue("updated device-zone winter curve matches fresh winter card at same instant", expectedNy.sameAs(nyWinter))
                before.recycle()
                after.recycle()
                nyWinter.recycle()
                expectedNy.recycle()
            }
        } finally {
            HaLocale.deviceZoneChanged(null)
        }
    }

    @Test fun headerAndFooterBaselinesMatchGeckoAcrossFiveDensities() {
        val loc = config(52.0, -79.0, 111.0, "America/New_York")
        VitroClock.freeze(1_782_059_400_000L)
        HaLocale.set(FrontendLocale(language = "en", timeFormat = "12", timeZone = "server"), notify = false)
        for ((dpi, dp) in listOf(160 to 1f, 213 to 213f / 160f, 240 to 1.5f, 320 to 2f, 420 to 2.625f)) {
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val activity = controller.get()
                val c = ctx(activity, dark = true, loc)
                val card = HorizonCardView(c, requireNotNull(HorizonSky.from(loc)), "en")
                layoutAt(card, (324 * dp).roundToInt())
                val em = c.scaledSp(c.pageSize(PageSize.M)) * c.dp
                for ((rowIdx, rowEm) in listOf(0 to em * 1.2f, 2 to em)) {
                    val row = card.getChildAt(rowIdx) as ViewGroup
                    val name = row.getChildAt(0) as TextView
                    val time = row.getChildAt(1) as TextView
                    val nameH = (c.cssVarLine("ha-line-height-normal", rowEm / c.dp) ?: (rowEm / c.dp * 1.6f)) * c.dp
                    val timeH = rowEm * 1.2f * 1.1f
                    val nfm = name.paint.fontMetrics
                    val tfm = time.paint.fontMetrics
                    val expectedGap = (CssLineBoxSpan.geckoAbove(-tfm.ascent, tfm.descent, time.textSize, timeH, time.typeface) + nameH) -
                        CssLineBoxSpan.geckoAbove(-nfm.ascent, nfm.descent, name.textSize, nameH, name.typeface)
                    val actualGap = (time.top + time.baseline) - (name.top + name.baseline)
                    assertTrue("dpi=$dpi row=$rowIdx name->time gap actual=$actualGap expected=$expectedGap",
                        kotlin.math.abs(actualGap - expectedGap) <= 1f)
                    // Verify time baseline sits above the clamped Android Gravity.CENTER baseline when 1.1em < fontHeight.
                    val clampedTimeBaseline = nameH.roundToInt() + time.baseline
                    val actualTimeBaselineInRow = time.top + time.baseline
                    assertTrue("dpi=$dpi row=$rowIdx applies negative half-leading (actual=$actualTimeBaselineInRow vs clamped=$clampedTimeBaseline)",
                        actualTimeBaselineInRow < clampedTimeBaseline)
                }
            }
        }
    }

    @Test fun updatesSkyAndTimesWhenHaLocationChangesAndKeepsLastGoodOnEmptyConfig() {
        RuntimeEnvironment.setQualifiers("+240dpi")
        VitroClock.freeze(1_782_059_400_000L)
        HaLocale.set(FrontendLocale(language = "en", timeFormat = "24", timeZone = "server"), notify = false)
        fun collect(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { collect(g.getChildAt(it)) } } ?: emptyList())
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            var loc = config(52.0, -79.0, 111.0, "America/New_York")
            val watchers = mutableListOf<(JSONObject) -> Unit>()
            val store = EntityStore()
            val view = VitroView(activity, store, 0).apply {
                holdFirstBuildForStatesMs = 0
                useTestSession(testSession(
                    store = store,
                    haConfig = { loc },
                    watchConfig = { cb -> watchers += cb; { watchers -= cb } },
                ))
            }
            val dash = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[{"type":"custom:horizon-card"}]}]}"""))
            view.setDashboard(dash, null)
            activity.setContentView(view)
            ShadowLooper.idleMainLooper()
            val card = collect(view).filterIsInstance<HorizonCardView>().single()
            layoutAt(card, 486)
            val beforeTimes = textsOf(card)
            val beforeBitmap = drawIntoBitmap(card.graphView)
            assertEquals(1, watchers.size)

            // Momentarily empty config (e.g. during reconnect) keeps the native card and last good sky/times.
            loc = JSONObject()
            watchers.toList().forEach { it(loc) }
            ShadowLooper.idleMainLooper()
            val duringEmpty = collect(view)
            assertTrue("native HorizonCardView stays mounted on empty config", duringEmpty.any { it is HorizonCardView })
            assertFalse("empty config during reconnect does not swap to island", duringEmpty.any { it is WebIslandCardView })
            assertEquals("last good times kept on empty config", beforeTimes, textsOf(card))
            assertTrue("timer stays active on empty config", card.timerPending)
            assertEquals("config watcher stays registered", 1, watchers.size)

            // New HA location (southern hemisphere, different longitude/timezone) via watchConfig redraws sky & times.
            loc = config(-33.87, 151.21, 58.0, "Australia/Sydney")
            watchers.toList().forEach { it(loc) }
            ShadowLooper.idleMainLooper()
            layoutAt(card, 486)
            val sydneyTimes = textsOf(card)
            val sydneyBitmap = drawIntoBitmap(card.graphView)
            assertNotEquals("sunrise/sunset times update on location change", beforeTimes, sydneyTimes)
            assertFalse("sky graph redraws on location change", beforeBitmap.sameAs(sydneyBitmap))

            // Changing location without watchConfig still refreshes on the next 20 s tick.
            loc = config(59.33, 18.07, 28.0, "Europe/Stockholm")
            ShadowLooper.idleMainLooper(20, TimeUnit.SECONDS)
            layoutAt(card, 486)
            val stockholmTimes = textsOf(card)
            assertNotEquals("times update on tick after location change", sydneyTimes, stockholmTimes)

            beforeBitmap.recycle()
            sydneyBitmap.recycle()
        }
    }
}
