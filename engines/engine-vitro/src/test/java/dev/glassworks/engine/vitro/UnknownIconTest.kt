/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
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

/** An icon name MDI doesn't have, or another set's, draws nothing, as in Home Assistant, and leaves the rest of its card alone (#3584, #3350). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class UnknownIconTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val did = ArrayList<String>()

    @Before fun theCatalogIsIn() {
        MdiIcons.init(activity)
        assertTrue(MdiIcons.catalogSize() > 7000)
    }

    /** A tile whose icon is the dashboard's [icon], or its entity's own ([entityIcon]), or neither. */
    private fun tile(icon: String?, entityIcon: String? = null): TileCardView {
        val attributes = mapOf("friendly_name" to "Hall") + listOfNotNull(entityIcon?.let { "icon" to it })
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE,
            store = EntityStore().apply { putLocal(EntityState("light.hall", "on", attributes)) },
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
            callService = { domain, service, _, _ -> did += "$domain.$service" }, navigate = {}, openMoreInfo = { did += "info $it" },
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val v = TileCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.hall"}""").putOpt("icon", icon)))
        activity.setContentView(v)
        ShadowLooper.idleMainLooper()
        v.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return v
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** What can be tapped, with its name for TalkBack, and where every view of the card is. */
    private fun targets(v: View) = all(v).filter { it.isClickable }.map { it.contentDescription?.toString() }
    private fun boxes(v: View) = all(v).map { listOf(it.left, it.top, it.right, it.bottom, it.visibility) }

    @Test fun aNameMdiDoesNotHaveDrawsNothing() {
        for (name in listOf("mdi:tv", "hass:tv", "mdi:")) assertTrue(name, MdiIcons.pathFor(name).isEmpty)
        assertEquals("", MdiIcons.pathDataFor("mdi:tv"))
        for (name in listOf("mdi:television", "hass:television", "hassio:television", "hademo:television", "mdi:home-assistant")) assertFalse(name, MdiIcons.pathFor(name).isEmpty)
    }

    @Test fun anotherIconSetsIconDrawsNothingRatherThanAHouse() {
        for (name in listOf("hue:bulb-group-ceiling", "phu:home")) {
            assertTrue(name, MdiIcons.pathFor(name).isEmpty)
            assertEquals(name, "", MdiIcons.pathDataFor(name))
        }
        fun drawn(v: View) = all(v).filterIsInstance<MdiIconView>().first().let { it.icon to MdiIcons.pathFor(it.icon).isEmpty }
        assertEquals("set on the entity", "phu:playstation-5" to true, drawn(tile(null, entityIcon = "phu:playstation-5")))
        assertEquals("an entity without one keeps its own", "mdi:lightbulb" to false, drawn(tile(null)))
        assertEquals("the dashboard's wins", "mdi:lamp" to false, drawn(tile("mdi:lamp", entityIcon = "phu:playstation-5")))
    }

    @Test fun whileTheCatalogLoadsAnUnknownNameIsAnEmptySpace() {
        fun field(name: String) = MdiIcons::class.java.getDeclaredField(name).apply { isAccessible = true }
        val catalog = field("catalog").get(MdiIcons)
        try {
            field("catalog").set(MdiIcons, null)
            field("catalogTried").set(MdiIcons, false)
            field("loading").set(MdiIcons, true)
            (field("cache").get(MdiIcons) as MutableMap<*, *>).clear() // what earlier tests drew
            assertTrue(MdiIcons.pathFor("mdi:abacus").isEmpty)
            assertFalse("a built-in one stands in", MdiIcons.pathFor("mdi:lightbulb").isEmpty)
        } finally {
            field("catalog").set(MdiIcons, catalog)
            field("catalogTried").set(MdiIcons, true)
            field("loading").set(MdiIcons, false)
            (field("cache").get(MdiIcons) as MutableMap<*, *>).clear()
        }
        assertFalse("then its own", MdiIcons.pathFor("mdi:abacus").isEmpty)
    }

    @Test fun theCardKeepsTheIconsSpaceTapAndName() {
        val known = tile("mdi:television")
        val (boxes, targets) = boxes(known) to targets(known)
        val unknown = tile("mdi:tv")
        assertEquals(boxes, boxes(unknown))
        assertEquals(targets, targets(unknown))
        val icon = all(unknown).filterIsInstance<MdiIconView>().first()
        assertEquals("mdi:tv", icon.icon)
        var tapped: View = icon
        while (!tapped.isClickable) tapped = tapped.parent as View
        assertTrue(tapped.performClick())
        ShadowLooper.idleMainLooper()
        assertEquals(1, did.size)
    }
}
