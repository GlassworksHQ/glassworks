/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.PictureHeaderFooterView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * An entities card's `picture` header and footer (#861): `hui-picture-header-footer` (frontend 20261125.1), an `img`
 * the card's width at its own shape, nothing before it loads, with the card's 16 px around it as a graph's, and its
 * `tap_action` (More Info by default), `hold_action` and `double_tap_action` with no entity of their own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EntitiesPictureHeaderFooterTest {
    private val pendingImagesBefore = VitroCardContext.pendingImageLoads.get()

    @After fun imageLoadsSettle() = awaitImageLoads(pendingImagesBefore)

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<Pair<String, String>>()
    private val navigations = ArrayList<String>()
    private val moreInfo = ArrayList<String>()
    private val toasts = ArrayList<dev.glassworks.engine.vitro.ui.HaToast>()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { d, s, _, _ -> calls += d to s },
        navigate = { navigations += it }, openMoreInfo = { moreInfo += it }, showToast = { toasts += it },
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any>) = store.putLocal(EntityState(id, state, mapOf(*attrs)))
    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun layout(v: View, w: Int) {
        val spec = View.MeasureSpec.makeMeasureSpec((w * activity.resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY)
        v.measure(spec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }
    private fun topIn(root: View, v: View): Int { var y = 0; var x: View? = v; while (x != null && x !== root) { y += x.top; x = x.parent as? View }; return y }
    private fun loaded(c: View) {
        activity.setContentView(c)
        shadowOf(Looper.getMainLooper()).idle()
        awaitImageLoads(pendingImagesBefore)
        layout(c, 400)
    }

    @Test fun aPictureHeaderIsTheImageAtItsShapeAboveTheTitleAndRunsItsTap() {
        put("light.lamp", "on", "friendly_name" to "Reading Lamp")
        val c = EntitiesCardView(ctx(), card("""{"type": "entities", "title": "Living room", "entities": ["light.lamp"],
            "header": {"type": "picture", "image": "$PNG", "alt_text": "The living room",
              "tap_action": {"action": "navigate", "navigation_path": "/lovelace/living"}}}"""))
        val pic = all(c).filterIsInstance<PictureHeaderFooterView>().single()
        layout(c, 400)
        assertEquals("nothing before the image loads, as an img", 0, pic.height)
        loaded(c)
        val inner = c.width - c.paddingLeft - c.paddingRight
        val density = activity.resources.displayMetrics.density
        assertEquals("at the card's top, inside its border", c.paddingTop, topIn(c, pic))
        assertEquals("the card's width", inner, pic.width)
        assertEquals("at the image's 5:1 shape", inner / 5f, pic.height.toFloat(), 1f)
        val title = all(c).first { v -> drawnWords(v).any { it.contains("Living room") } }
        // The same card without the header: its title sits as far under the card's top as it does here under the
        // picture's 16 px margin.
        val bare = EntitiesCardView(ctx(), card("""{"type": "entities", "title": "Living room", "entities": ["light.lamp"]}"""))
        layout(bare, 400)
        val bareTitle = all(bare).first { v -> drawnWords(v).any { it.contains("Living room") } }
        assertEquals("16 px under it, then the title's header", topIn(bare, bareTitle) - bare.paddingTop + (16 * density).toInt(),
            topIn(c, title) - (topIn(c, pic) + pic.height))
        assertEquals("The living room", pic.contentDescription)
        pic.performClick()
        assertEquals(listOf("/lovelace/living"), navigations)
    }

    @Test fun aPictureFooterSitsOverTheRowsBottomPaddingAndRunsItsHold() {
        put("light.lamp", "on", "friendly_name" to "Reading Lamp")
        put("sensor.temp", "21.4", "friendly_name" to "Living Temperature", "unit_of_measurement" to "°C")
        val c = EntitiesCardView(ctx(), card("""{"type": "entities", "entities": ["light.lamp", "sensor.temp"],
            "footer": {"type": "picture", "image": "$PNG",
              "tap_action": {"action": "more-info", "entity": "light.lamp"},
              "hold_action": {"action": "call-service", "service": "light.turn_off", "target": {"entity_id": "light.lamp"}}}}"""))
        loaded(c)
        val pic = all(c).filterIsInstance<PictureHeaderFooterView>().single()
        val lastRow = all(c).first { "Living Temperature" in drawnWords(it) }
        val density = activity.resources.displayMetrics.density
        assertEquals("where the rows' bottom padding starts", (topIn(c, lastRow) + lastRow.height).toFloat(), topIn(c, pic).toFloat(), density)
        assertEquals("the card ends with it", c.height - c.paddingBottom, topIn(c, pic) + pic.height)
        pic.performClick()
        assertEquals(listOf("light.lamp"), moreInfo)
        assertTrue(pic.performLongClick())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("light" to "turn_off"), calls)
    }

    @Test fun aPictureFooterShorterThanTheRowsBottomPaddingStillEndsTheCard() {
        // HA's `.footer { margin-top: -16px }` in ha-card's flex column: the card ends at the footer's bottom even when the
        // image is shorter than those 16 px (a wide banner on a narrow card), with `#states`' empty padding under it.
        put("light.lamp", "on", "friendly_name" to "Reading Lamp")
        val c = EntitiesCardView(ctx(), card("""{"type": "entities", "entities": ["light.lamp"], "footer": {"type": "picture", "image": "$WIDE"}}"""))
        loaded(c)
        val pic = all(c).filterIsInstance<PictureHeaderFooterView>().single()
        val row = all(c).first { "Reading Lamp" in drawnWords(it) }
        val density = activity.resources.displayMetrics.density
        assertTrue("a short picture: ${pic.height} px", pic.height in 1 until (16 * density).toInt())
        assertEquals("the picture starts where the rows' bottom padding does", (topIn(c, row) + row.height).toFloat(), topIn(c, pic).toFloat(), density)
        assertEquals("the card ends with it", c.height - c.paddingBottom, topIn(c, pic) + pic.height)
    }

    @Test fun aPictureWithoutActionsOpensNoMoreInfoForWantOfAnEntity() {
        // handleAction's More Info with no entity: HA's toast, nothing opened, nothing called.
        put("light.lamp", "on", "friendly_name" to "Reading Lamp")
        val c = EntitiesCardView(ctx(), card("""{"type": "entities", "entities": ["light.lamp"], "footer": {"type": "picture", "image": "$PNG"}}"""))
        loaded(c)
        val pic = all(c).filterIsInstance<PictureHeaderFooterView>().single()
        pic.performClick()
        assertTrue(moreInfo.isEmpty() && calls.isEmpty() && navigations.isEmpty())
        assertEquals("HA's More Info with nothing to open says so", 1, toasts.size)
        assertTrue("no hold without a hold_action", !pic.isLongClickable)
    }

    @Test fun anEmptyTapOrHoldOnAPictureRunsNothing() {
        // HA's handleAction with `{}`: no `action`, so no case runs (no More Info toast either); and `hasAction({})` binds
        // a hold, so a long press is held and runs nothing rather than tapping on release.
        put("light.lamp", "on", "friendly_name" to "Reading Lamp")
        val c = EntitiesCardView(ctx(), card("""{"type": "entities", "entities": ["light.lamp"],
            "footer": {"type": "picture", "image": "$PNG", "tap_action": {}, "hold_action": {}}}"""))
        loaded(c)
        val pic = all(c).filterIsInstance<PictureHeaderFooterView>().single()
        pic.performClick()
        assertTrue("an empty tap runs nothing: $toasts $moreInfo $calls", toasts.isEmpty() && moreInfo.isEmpty() && calls.isEmpty())
        assertTrue("an empty hold is a hold", pic.performLongClick())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("an empty hold runs nothing: $toasts $moreInfo $calls", toasts.isEmpty() && moreInfo.isEmpty() && calls.isEmpty())
    }

    @Test fun aShortPictureFooterEndsAStretchedCardToo() {
        // A card given a height (a sections grid's rows): `#states { flex: 1 }` takes what's left, so the footer still
        // ends at the card's bottom, even when it's shorter than its -16 px margin.
        put("light.lamp", "on", "friendly_name" to "Reading Lamp")
        val c = EntitiesCardView(ctx(), card("""{"type": "entities", "entities": ["light.lamp"], "footer": {"type": "picture", "image": "$WIDE"}}"""))
        loaded(c)
        val density = activity.resources.displayMetrics.density
        val w = View.MeasureSpec.makeMeasureSpec((400 * density).toInt(), View.MeasureSpec.EXACTLY)
        val h = (c.measuredHeight + 100 * density).toInt()
        c.measure(w, View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        val pic = all(c).filterIsInstance<PictureHeaderFooterView>().single()
        assertTrue("a short picture: ${pic.height} px", pic.height in 1 until (16 * density).toInt())
        assertEquals("the stretched card ends with it", c.height - c.paddingBottom, topIn(c, pic) + pic.height)
    }

    @Test fun aPictureIsAnImageToTalkBackAndOnlyActsWhenItHasAnAction() {
        // HA's img: `tabindex` only when `hasAnyAction`, its role an image either way; `alt_text: ""` is decorative.
        put("light.lamp", "on", "friendly_name" to "Reading Lamp")
        val c = EntitiesCardView(ctx(), card("""{"type": "entities", "entities": ["light.lamp"],
            "header": {"type": "picture", "image": "$PNG", "alt_text": "Room", "tap_action": {"action": "none"}},
            "footer": {"type": "picture", "image": "$PNG", "alt_text": ""}}"""))
        loaded(c)
        val (header, footer) = all(c).filterIsInstance<PictureHeaderFooterView>().let { it[0] to it[1] }
        assertTrue("no action: not clickable", !header.isClickable && !header.isFocusable)
        assertEquals("Room", header.contentDescription)
        assertEquals("an image", "android.widget.ImageView", header.createAccessibilityNodeInfo().className)
        assertTrue("a tap: clickable", footer.isClickable)
        assertEquals("still an image, not a button", "android.widget.ImageView", footer.createAccessibilityNodeInfo().className)
        assertEquals("an empty alt names nothing", null, footer.contentDescription)
    }

    @Test fun aPictureThatActsWithoutAnAltTextIsNamedByItsFile() {
        // HA's img with no `alt` has no name of its own: a screen reader reads its file's name. A picture that takes a
        // press (no `tap_action`: More Info) needs a name to be usable, so it's named by its image's file.
        val pic = PictureHeaderFooterView(ctx(), JSONObject("""{"type": "picture", "image": "/local/vitro-harness-fixtures/images/album.png?v=2"}"""))
        // Its picture's load (to nowhere here) settles in this test.
        activity.setContentView(pic)
        shadowOf(Looper.getMainLooper()).idle()
        awaitImageLoads(pendingImagesBefore)
        assertTrue(pic.isClickable)
        assertEquals("album.png", pic.contentDescription)
    }

    @Test fun aPicturesActionEntitiesAreSubscribed() {
        val json = """{"type": "entities", "entities": ["light.lamp"],
            "header": {"type": "picture", "image": "/local/a.png", "tap_action": {"action": "more-info", "entity": "sensor.temp"},
              "hold_action": {"action": "more-info", "entity": "binary_sensor.door"}}}"""
        val refs = CardRouter.referencedEntities(LovelaceParser.parseView(0, JSONObject().put("cards", JSONArray().put(JSONObject(json)))))
        assertTrue(refs.toString(), refs.containsAll(listOf("light.lamp", "sensor.temp", "binary_sensor.door")))
    }

    private companion object {
        /** A 100 x 2 px PNG: a banner fifty times as wide as it's tall, under 16 px tall on a 400 px card. */
        const val WIDE = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAGQAAAACCAIAAAAhLe5EAAAAFUlEQVR4nGPQiFowiohEDAPugiGEABeA4pGPtkP/AAAAAElFTkSuQmCC"

        /** A 20 x 4 px PNG: an image five times as wide as it's tall. */
        const val PNG = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAABQAAAAECAIAAAABPYjBAAAAEUlEQVR4nGPQiFpANmIYmpoBDjlaobtdwikAAAAASUVORK5CYII="
    }
}
