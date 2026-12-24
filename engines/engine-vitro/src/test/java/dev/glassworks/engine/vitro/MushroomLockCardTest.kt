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
import dev.glassworks.engine.vitro.cards.MushroomLockCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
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
import org.robolectric.shadows.ShadowLooper

/**
 * `custom:mushroom-lock-card` as Mushroom 5.3.0 draws it (`src/cards/lock-card/`): LOCK_BUTTONS for each state, the
 * services they call, and the lock colors on the icon.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomLockCardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val calls = ArrayList<String>()
    private val store = EntityStore()
    private val theme = ThemeResolver.resolve(ThemeCatalog(), true)

    @Before fun icons() = MdiIcons.init(activity)

    private fun ctx() = VitroCardContext(
        context = activity,
        haBase = FakeHaServer.BASE,
        store = store,
        theme = theme,
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { domain, service, data, _ -> calls += "$domain.$service ${data?.optString("entity_id")}" },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
    )

    private fun put(state: String, features: Int = 0) =
        store.putLocal(EntityState("lock.front_door", state, mapOf("friendly_name" to "Front Door", "supported_features" to features)))

    private fun lock(): MushroomLockCardView =
        MushroomLockCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-lock-card", "entity": "lock.front_door"}""")))
            .also { ShadowLooper.idleMainLooper() }

    private fun View.all(): List<View> = listOf(this) + ((this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).all() } } ?: emptyList())

    /** [v] and every parent up to the card are VISIBLE (the card isn't attached, so `isShown` can't say). */
    private fun visible(v: View): Boolean = v.visibility == View.VISIBLE && ((v.parent as? View)?.let { visible(it) } ?: true)

    /** The buttons the card shows (a FrameLayout with an icon, shown), each by its icon. */
    private fun MushroomLockCardView.shownButtons(): List<FrameLayout> = all().filterIsInstance<FrameLayout>()
        .filter { b -> visible(b) && b.childCount == 1 && b.getChildAt(0) is MdiIconView && b.contentDescription != null }

    private fun MushroomLockCardView.shownButtonIcons(): List<String> = shownButtons().map { (it.getChildAt(0) as MdiIconView).icon }

    private fun MushroomLockCardView.button(icon: String): FrameLayout = shownButtons().single { (it.getChildAt(0) as MdiIconView).icon == icon }

    private fun MushroomLockCardView.shapeIcon(): MdiIconView = iconView.all().filterIsInstance<MdiIconView>().first()

    private fun shapeFill(v: MushroomLockCardView): Int? = (v.iconView.background as? GradientDrawable)?.color?.defaultColor

    @Test fun theLockCardDrawsNativelyWithEveryAppearanceOption() {
        fun tier(json: String) = CardRouter.tier(LovelaceParser.parseCard(JSONObject(json)))
        assertEquals(CardTier.NATIVE_HACS, tier("""{"type": "custom:mushroom-lock-card", "entity": "lock.front_door"}"""))
        assertEquals(CardTier.NATIVE_HACS, tier("""{"type": "custom:mushroom-lock-card", "entity": "lock.front_door", "layout": "horizontal",
            "primary_info": "state", "secondary_info": "last-changed", "icon_type": "entity-picture", "fill_container": true,
            "tap_action": {"action": "toggle"}}"""))
        // An option the card doesn't know still falls back on its own.
        assertEquals(CardTier.WEB_ISLAND, tier("""{"type": "custom:mushroom-lock-card", "entity": "lock.front_door", "not_an_option": 1}"""))
    }

    @Test fun lockedShowsUnlockAloneAndUnlocks() {
        put("locked", features = 1)
        val card = lock()
        // lock-buttons-control.ts: unlock is visible while locked; lock, the pending clock and open aren't.
        assertEquals(listOf("mdi:lock-open"), card.shownButtonIcons())
        card.button("mdi:lock-open").performClick()
        assertEquals(listOf("lock.unlock lock.front_door"), calls)
    }

    @Test fun unlockedShowsLockAndOpenWhenTheLockSupportsOpen() {
        put("unlocked", features = 1)
        val card = lock()
        assertEquals(listOf("mdi:lock", "mdi:door-open"), card.shownButtonIcons())
        card.button("mdi:lock").performClick()
        card.button("mdi:door-open").performClick()
        assertEquals(listOf("lock.lock lock.front_door", "lock.open lock.front_door"), calls)
    }

    @Test fun unlockedWithoutOpenSupportShowsLockAlone() {
        put("unlocked", features = 0)
        assertEquals(listOf("mdi:lock"), lock().shownButtonIcons())
    }

    @Test fun aPendingLockShowsTheDisabledClockAndCallsNothing() {
        for (state in listOf("locking", "unlocking")) {
            put(state, features = 1)
            val card = lock()
            assertEquals(state, listOf("mdi:lock-clock"), card.shownButtonIcons())
            val clock = card.button("mdi:lock-clock")
            assertFalse("$state: the pending button is disabled", clock.isEnabled)
            clock.performClick()
            assertTrue("$state: $calls", calls.isEmpty())
        }
    }

    @Test fun jammedOpenAndUnknownShowNoButtonsButKeepTheActionsRow() {
        for (state in listOf("jammed", "open", "opening", "unknown")) {
            put(state, features = 1)
            val card = lock()
            assertEquals(state, emptyList<String>(), card.shownButtonIcons())
        }
    }

    @Test fun theIconTakesTheLockColors() {
        fun color(state: String): Int {
            put(state)
            return lock().shapeIcon().tintColor
        }
        // utils/theme.ts: locked green, unlocked red, pending orange, any other state --rgb-state-lock (blue).
        assertEquals(Color.rgb(76, 175, 80), color("locked"))
        assertEquals(Color.rgb(244, 67, 54), color("unlocked"))
        assertEquals(Color.rgb(255, 152, 0), color("locking"))
        assertEquals(Color.rgb(255, 152, 0), color("unlocking"))
        assertEquals(Color.rgb(33, 150, 243), color("jammed"))
        assertEquals(Color.rgb(33, 150, 243), color("open"))
        assertEquals(Color.rgb(33, 150, 243), color("unknown"))
        put("jammed")
        val jammed = lock()
        assertEquals("the shape at 20 %", Color.argb(51, 33, 150, 243), shapeFill(jammed))
    }

    /** [v]'s left edge in [root]'s coordinates. */
    private fun leftIn(v: View, root: View): Int {
        var x = 0
        var c: View = v
        while (c !== root) { x += c.left; c = c.parent as View }
        return x
    }

    @Test fun horizontalButtonsShrinkToShareTheActionsHalfAsMushroomsButtonGroupDoes() {
        // Device parity run, w150/mushroom-lock-horizontal-unlocked-open: at a 150 px card the actions half is 70 px,
        // and Mushroom's two buttons (36 px basis, flex-shrink 1) and their 10 px gap fit it at 30 px each, the open
        // button ending 10 px from the card's edge. Vitro kept 36 px squares that ran into the name.
        put("unlocked", features = 1)
        val ctx = ctx()
        val card = MushroomLockCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type": "custom:mushroom-lock-card", "entity": "lock.front_door", "layout": "horizontal"}""")))
        ShadowLooper.idleMainLooper()
        val w = ctx.px(150f)
        card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, w, card.measuredHeight)
        val lock = card.button("mdi:lock")
        val open = card.button("mdi:door-open")
        assertEquals("lock button width", ctx.px(30f).toFloat(), lock.width.toFloat(), 1f)
        assertEquals("open button width", ctx.px(30f).toFloat(), open.width.toFloat(), 1f)
        assertEquals("the gap", ctx.px(10f).toFloat(), (leftIn(open, card) - leftIn(lock, card) - lock.width).toFloat(), 1f)
        assertEquals("the open button ends 10 px in", (w - ctx.px(10f)).toFloat(), (leftIn(open, card) + open.width).toFloat(), 1f)
        assertTrue("the lock button starts after the state item's half", leftIn(lock, card) >= ctx.px(70f) - 1)
        // Wide enough for both, they keep their 36 px basis.
        val wide = ctx.px(324f)
        card.measure(View.MeasureSpec.makeMeasureSpec(wide, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, wide, card.measuredHeight)
        assertEquals(ctx.px(36f), lock.width)
        assertEquals(ctx.px(36f), open.width)
    }

    @Test fun anUnavailableLockIsDisabledWithNoButtons() {
        put("unavailable", features = 1)
        val card = lock()
        assertEquals(emptyList<String>(), card.shownButtonIcons())
        // `.disabled=${!isAvailable}`: Mushroom's disabled color (111, 111, 111 dark), not a lock color.
        assertEquals(Color.rgb(111, 111, 111), card.shapeIcon().tintColor)
    }
}
