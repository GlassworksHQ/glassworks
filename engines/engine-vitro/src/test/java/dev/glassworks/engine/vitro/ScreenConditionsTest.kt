/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HostViewport
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.holds
import dev.glassworks.engine.vitro.ui.wrapVisibility
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp-land-mdpi")
class ScreenConditionsTest {
    @get:Rule val mainThread = MainThreadChecks()

    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val dashboard by lazy { VitroView(activity, store, 0xff101010.toInt()) }
    private val column by lazy { LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL } }

    private fun light(state: String) {
        store.putLocal(EntityState("light.kitchen", state, mapOf("friendly_name" to "Kitchen")))
        ShadowLooper.idleMainLooper()
    }

    private fun attach(mixed: Boolean = false, query: String = "(min-width: 1024px)"): Pair<View, View> {
        light("on")
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val screen = """{"condition":"screen","media_query":"$query"}"""
        val conditions = if (mixed) """[{"condition":"and","conditions":[$screen,
            {"condition":"state","entity":"light.kitchen","state":"on"}]}]""" else "[$screen]"
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"conditional","conditions":$conditions,
            "card":{"type":"tile","entity":"light.kitchen"}}"""))
        val card = dashboard.wrapVisibility(config, dashboard.buildCard(config, ctx, false), ctx)
        val chips = MushroomChipsCardView(ctx, LovelaceParser.parseCard(JSONObject("""
            {"type":"custom:mushroom-chips-card","chips":[
              {"type":"conditional","conditions":$conditions,"chip":{"type":"action","icon":"mdi:lightbulb"}},
              {"type":"action","icon":"mdi:home"}]}
        """)))
        column.addView(card)
        column.addView(chips)
        // HA queries the window even when the column itself is narrow.
        dashboard.addView(column, 324, LinearLayout.LayoutParams.WRAP_CONTENT)
        activity.setContentView(dashboard)
        assertTrue(card.isAttachedToWindow && chips.isAttachedToWindow)
        return card to chips.getChildAt(0)
    }

    private fun resize(wide: Boolean) {
        RuntimeEnvironment.setQualifiers(if (wide) "w1280dp-h800dp-land-mdpi" else "w800dp-h1280dp-port-mdpi")
        dashboard.dispatchConfigurationChanged(activity.resources.configuration)
    }

    private fun Pair<View, View>.expect(visibility: Int) {
        assertEquals("card and chip", listOf(visibility, visibility), listOf(first.visibility, second.visibility))
    }

    @Test fun rotationAloneHidesAndRestoresTheCardAndChip() {
        val views = attach()
        views.expect(View.VISIBLE)
        resize(false)
        views.expect(View.GONE)
        resize(true)
        views.expect(View.VISIBLE)
    }

    @Test fun entityUpdatesUseTheNewWidthAndRotationRespectsState() {
        val views = attach(mixed = true)
        views.expect(View.VISIBLE)
        resize(false)
        views.expect(View.GONE)
        light("off")
        light("on")
        views.expect(View.GONE)
        resize(true)
        views.expect(View.VISIBLE)
        resize(false)
        light("off")
        resize(true)
        views.expect(View.GONE)
        light("on")
        views.expect(View.VISIBLE)
    }

    @Test fun detachedViewsCatchUpOnReattach() {
        val views = attach()
        dashboard.removeView(column)
        resize(false)
        views.expect(View.VISIBLE)
        dashboard.addView(column)
        views.expect(View.GONE)
        resize(true)
        views.expect(View.VISIBLE)
    }

    /** The next check is timed in the zone the condition is read in: 08:00:05 in the profile's isn't the panel's (#3750). */
    @Test fun aTimeWithSecondsIsCheckedOnTimeInTheProfilesZone() {
        val panel = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
            HaLocale.reset()
            HaLocale.deviceZoneChanged(null)
            HaLocale.applyConfig(JSONObject().put("time_zone", "America/Los_Angeles"))
            HaLocale.set(FrontendLocale(timeZone = "server"), notify = false)
            fun at(iso: String) = VitroClock.freeze(java.time.Instant.parse(iso).toEpochMilli())
            at("2027-01-05T16:00:00Z")
            light("on")
            val ctx = VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = store,
                theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
                accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            )
            val config = LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.kitchen",
                "visibility": [{"condition": "time", "after": "08:00:05", "before": "08:00:10"}]}"""))
            val card = dashboard.wrapVisibility(config, dashboard.buildCard(config, ctx, false), ctx)
            column.addView(card)
            dashboard.addView(column)
            activity.setContentView(dashboard)
            ShadowLooper.idleMainLooper()
            assertEquals(View.GONE, card.visibility)
            at("2027-01-05T16:00:06Z")
            ShadowLooper.idleMainLooper(6, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(View.VISIBLE, card.visibility)
        } finally {
            VitroClock.reset()
            java.util.TimeZone.setDefault(panel)
            HaLocale.reset()
            HaLocale.deviceZoneChanged(null)
        }
    }

    /** `matchMedia` hears every kind of change: the height and the orientation too (#3751). */
    @Test fun theOrientationAndTheHeightAreCheckedAgainToo() {
        for (query in listOf("(orientation: landscape)", "(max-height: 900px)", "(max-width: 100px), (min-width: 1024px) and (max-width: 1300px)")) {
            RuntimeEnvironment.setQualifiers("w1280dp-h800dp-land-mdpi")
            column.removeAllViews()
            dashboard.removeAllViews()
            val views = attach(query = query)
            views.expect(View.VISIBLE)
            resize(false)
            views.expect(View.GONE)
            resize(true)
            views.expect(View.VISIBLE)
        }
    }

    /** A `not` group combining `time` and `screen` follows 2026.12 (!(a && b)) and 2027.1 (!(a || b)). */
    @Test fun notGroupWithTimeAndScreenRespectsReleaseSemantics() {
        store.putLocal(EntityState("light.desk", "off", emptyMap()))
        val viewport = HostViewport(activity.resources).apply { resized(401, 600) } // 401 CSS px at mdpi (1x)

        fun millisAt(hour: Int): Long = java.util.Calendar.getInstance(HaLocale.timeZone()).apply {
            set(2026, java.util.Calendar.JUNE, 15, hour, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis

        fun contextAt(version: String, instant: Long): VitroCardContext {
            val cfg = JSONObject().put("version", version)
            return VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = store,
                theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
                accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
                haConfig = { cfg }, now = { instant },
            ).also { it.session.viewport = viewport }
        }

        val noon = millisAt(12)
        val evening = millisAt(20)
        val daytime = VisibilityCondition.Time(after = 9 * 3600, before = 17 * 3600, weekdays = null)
        val notTimeAndState = listOf(VisibilityCondition.Not(listOf(daytime, VisibilityCondition.State("light.desk", "on", null))))
        val notTimeAndScreen = listOf(VisibilityCondition.Not(listOf(daytime, VisibilityCondition.Screen("(max-width: 400px)"))))

        assertTrue(notTimeAndState.single().dependsOnTime())
        assertTrue(notTimeAndScreen.single().dependsOnTime())
        assertEquals(5L * 3600 * 1000 + 250L, VisibilityCondition.msUntilNextTimeBound(notTimeAndState, noon))
        assertEquals(5L * 3600 * 1000 + 250L, VisibilityCondition.msUntilNextTimeBound(notTimeAndScreen, noon))

        // At 12:00 (time=true) with light.desk=off (false) and 401 CSS px (max-width: 400px = false):
        // 2026.12 negates AND -> !(true && false) = true; 2027.1 negates OR -> !(true || false) = false.
        val ctx202612Noon = contextAt("2026.12.0", noon)
        val ctx202701Noon = contextAt("2027.1.0", noon)
        assertTrue("2026.12 not([time=true, state=false]) holds", ctx202612Noon.holds(notTimeAndState))
        assertFalse("2027.1 not([time=true, state=false]) hides", ctx202701Noon.holds(notTimeAndState))
        assertTrue("2026.12 not([time=true, screen=false]) holds at 401 CSS px", ctx202612Noon.holds(notTimeAndScreen))
        assertFalse("2027.1 not([time=true, screen=false]) hides at 401 CSS px", ctx202701Noon.holds(notTimeAndScreen))

        // At 20:00 (time=false) with light.desk=off (false) and 401 CSS px (false): both releases hold.
        val ctx202612Eve = contextAt("2026.12.0", evening)
        val ctx202701Eve = contextAt("2027.1.0", evening)
        assertTrue("2026.12 not([time=false, state=false]) holds", ctx202612Eve.holds(notTimeAndState))
        assertTrue("2027.1 not([time=false, state=false]) holds", ctx202701Eve.holds(notTimeAndState))
        assertTrue("2026.12 not([time=false, screen=false]) holds at 401 CSS px", ctx202612Eve.holds(notTimeAndScreen))
        assertTrue("2027.1 not([time=false, screen=false]) holds at 401 CSS px", ctx202701Eve.holds(notTimeAndScreen))

        // Narrow to 400 CSS px (max-width: 400px = true) at 20:00 (time=false): 2026.12 holds, 2027.1 hides.
        viewport.resized(400, 600)
        assertTrue("2026.12 not([time=false, screen=true]) holds at 400 CSS px", ctx202612Eve.holds(notTimeAndScreen))
        assertFalse("2027.1 not([time=false, screen=true]) hides at 400 CSS px", ctx202701Eve.holds(notTimeAndScreen))
    }
}
