/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MushroomPersonCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * `custom:mushroom-person-card` as Mushroom 5.3.0 draws it (`src/cards/person-card/`): the state badge for home, away,
 * a zone and unknown, and the shape's own colors.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomPersonCardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val moreInfo = ArrayList<String>()
    private val store = EntityStore()
    private val theme = ThemeResolver.resolve(ThemeCatalog(), true)

    @Before fun icons() = MdiIcons.init(activity)

    @After fun tearDown() = HaDisplay.reset()

    private fun ctx() = VitroCardContext(
        context = activity,
        haBase = FakeHaServer.BASE,
        store = store,
        theme = theme,
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> },
        navigate = {},
        openMoreInfo = { moreInfo += it },
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
    )

    private fun put(state: String) =
        store.putLocal(EntityState("person.sam", state, mapOf("friendly_name" to "Sam", "id" to "sam")))

    private fun zone(id: String, name: String, icon: String? = null) =
        store.putLocal(EntityState(id, "0", mapOf("friendly_name" to name) + (icon?.let { mapOf("icon" to it) } ?: emptyMap())))

    private fun person(): MushroomPersonCardView = MushroomPersonCardView(
        ctx(),
        LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-person-card", "entity": "person.sam"}""")),
    ).also { ShadowLooper.idleMainLooper() }

    private fun View.all(): List<View> = listOf(this) + ((this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).all() } } ?: emptyList())

    private fun visible(v: View): Boolean = v.visibility == View.VISIBLE && ((v.parent as? View)?.let { visible(it) } ?: true)

    /** Mushroom's badge: the shape's sibling with one icon, shown, as its icon and its disc's color. */
    private fun MushroomPersonCardView.badge(): Pair<String, Int?>? {
        val holder = iconView.parent as ViewGroup
        val b = (0 until holder.childCount).map { holder.getChildAt(it) }.filterIsInstance<FrameLayout>()
            .singleOrNull { it !== iconView && visible(it) } ?: return null
        return (b.getChildAt(0) as MdiIconView).icon to (b.background as? GradientDrawable)?.color?.defaultColor
    }

    private fun MushroomPersonCardView.shapeIcon(): MdiIconView = iconView.all().filterIsInstance<MdiIconView>().first()

    private fun MushroomPersonCardView.shapeFill(): Int? = (iconView.background as? GradientDrawable)?.color?.defaultColor

    @Test fun thePersonCardDrawsNatively() {
        fun tier(json: String) = CardRouter.tier(LovelaceParser.parseCard(JSONObject(json)))
        assertEquals(CardTier.NATIVE_HACS, tier("""{"type": "custom:mushroom-person-card", "entity": "person.sam"}"""))
        assertEquals(CardTier.NATIVE_HACS, tier("""{"type": "custom:mushroom-person-card", "entity": "device_tracker.phone",
            "use_entity_picture": true, "layout": "vertical", "hide_state": true}"""))
        assertEquals(CardTier.WEB_ISLAND, tier("""{"type": "custom:mushroom-person-card", "entity": "person.sam", "not_an_option": 1}"""))
    }

    @Test fun homeIsAGreenHouseBadge() {
        put("home")
        assertEquals("mdi:home" to Color.rgb(76, 175, 80), person().badge())
    }

    @Test fun awayIsARedLeavingBadge() {
        put("not_home")
        assertEquals("mdi:home-export-outline" to Color.rgb(244, 67, 54), person().badge())
    }

    @Test fun aZoneIsItsOwnIconInBlue() {
        zone("zone.work", "Work", "mdi:briefcase")
        put("Work")
        assertEquals("mdi:briefcase" to Color.rgb(33, 150, 243), person().badge())
        // A zone with no icon of its own: the house, still in the zone color.
        zone("zone.gym", "Gym")
        put("Gym")
        assertEquals("mdi:home" to Color.rgb(33, 150, 243), person().badge())
        // A state no zone is named: the house in the home color.
        put("Somewhere")
        assertEquals("mdi:home" to Color.rgb(76, 175, 80), person().badge())
    }

    @Test fun unknownIsAGreyQuestionMark() {
        put("unknown")
        assertEquals("mdi:help" to Color.rgb(158, 158, 158), person().badge())
    }

    @Test fun unavailableIsTheBaseCardsWarningBadge() {
        put("unavailable")
        assertEquals("mdi:help" to Color.rgb(255, 152, 0), person().badge())
    }

    @Test fun theShapeKeepsItsOwnColorsWhileActiveAndTheDisabledOnesOtherwise() {
        put("home")
        val home = person()
        assertEquals(theme.primaryTextColor, home.shapeIcon().tintColor)
        assertEquals(CardSurface.withAlpha(theme.primaryTextColor, 0.05f), home.shapeFill())
        put("not_home")
        assertEquals(Color.rgb(111, 111, 111), person().shapeIcon().tintColor)
    }

    /** The person in [state] with HA's `in_zones`, as the backend sends it for a person in those zones. */
    private fun putIn(state: String, vararg zones: String) =
        store.putLocal(EntityState("person.sam", state, mapOf("friendly_name" to "Sam", "id" to "sam", "in_zones" to zones.toList())))

    /** A window for the card: adding it attaches it, removing it detaches it, as a cached view's card leaves and returns. */
    private fun host(): FrameLayout = FrameLayout(activity).also { activity.setContentView(it) }

    private fun idle() = ShadowLooper.idleMainLooper()

    @Test fun aCardReturningToTheWindowFollowsAZoneItFoundWhileAway() {
        put("home")
        val card = person()
        val host = host()
        host.addView(card)
        idle()
        host.removeView(card)
        // While the card is away, the person walks into a zone it has never followed.
        zone("zone.work", "Work", "mdi:briefcase")
        putIn("Work", "zone.work")
        // Coming back catches the person up, which finds the zone: following it then must not touch the subscriptions
        // CardSurface is walking (a ConcurrentModificationException took the dashboard down).
        host.addView(card)
        idle()
        assertEquals("mdi:briefcase" to Color.rgb(33, 150, 243), card.badge())
        zone("zone.work", "Work", "mdi:office-building")
        idle()
        assertEquals("the zone's change draws the badge again", "mdi:office-building" to Color.rgb(33, 150, 243), card.badge())
    }

    @Test fun aZoneFollowedWhileShownIsFollowedAgainAfterTheCardReturns() {
        put("home")
        val card = person()
        val host = host()
        host.addView(card)
        idle()
        // Found while the card is on screen.
        zone("zone.work", "Work", "mdi:briefcase")
        putIn("Work", "zone.work")
        idle()
        assertEquals("mdi:briefcase" to Color.rgb(33, 150, 243), card.badge())
        host.removeView(card)
        host.addView(card)
        idle()
        zone("zone.work", "Work", "mdi:office-building")
        idle()
        assertEquals("the returned card still follows the zone", "mdi:office-building" to Color.rgb(33, 150, 243), card.badge())
    }

    @Test fun theStateLineAndTheTapAreTheBaseCards() {
        // HA core's words for a person's states, as the backend sends them.
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject()
            .put("component.person.entity_component._.state.not_home", "Away")
            .put("component.person.entity_component._.state.home", "Home")), true, listOf("person"))
        put("not_home")
        val card = person()
        val texts = card.all().filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(texts.toString(), texts.containsAll(listOf("Sam", "Away")))
        card.performClick()
        assertEquals(listOf("person.sam"), moreInfo)
    }
}
