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
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.wrapVisibility
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
}
