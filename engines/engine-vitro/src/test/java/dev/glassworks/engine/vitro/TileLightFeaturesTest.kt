/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.FavoriteColorsView
import dev.glassworks.engine.vitro.cards.FeatureColumn
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.cards.LightColorRow
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.favoriteRgb
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** `hui-light-color-favorites-card-feature.ts` and `hui-light-effect-card-feature.ts` on a tile. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TileLightFeaturesTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val replies = ArrayList<(Boolean) -> Unit>()
    private var registry: ((Boolean, Any?, JSONObject?) -> Unit)? = null
    private var registryEvent: ((JSONObject) -> Unit)? = null
    private var version = "2026.12.0"
    private var entries: ((JSONObject) -> Unit)? = null
    private var refused: ((JSONObject?) -> Unit)? = null
    private val session = testSession(
        store = store,
        haConfig = { JSONObject().put("version", version) },
        callService = { d, s, data, _ -> calls += "$d.$s $data" },
        callServiceThen = { d, s, data, _, done ->
            calls += "$d.$s $data"
            replies += done
        },
        callWs = { msg, done -> if (msg.optString("type") == "config/entity_registry/get") registry = done else done(false, null, null) },
        subscribeWs = { msg, onEvent, error ->
            if (msg.optString("type") == "config/entity_registry/subscribe_entries") {
                entries = onEvent
                refused = error
            }
            if (msg.optString("event_type") == "entity_registry_updated") registryEvent = onEvent
            ({ })
        },
    )

    @After
    fun tearDown() = HaLocale.reset()

    private fun light(state: String = "on", vararg extra: Pair<String, Any?>) {
        store.putLocal(EntityState(ID, state, mapOf("supported_features" to 4, "supported_color_modes" to listOf("color_temp", "rgbww"),
            "min_color_temp_kelvin" to 2000, "max_color_temp_kelvin" to 6535) + extra))
        ShadowLooper.idleMainLooper()
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun mount(feature: String, more: String = "", width: Int = 360): View {
        val card = JSONObject("""{"type":"tile","entity":"$ID","tap_action":{"action":"toggle"},"features":[{"type":"$feature"$more}]}""")
        val tile = TileCardView(testContext(activity, store, session = session), LovelaceParser.parseCard(card))
        val root = FrameLayout(activity)
        root.addView(tile, FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(root)
        layout(root, width)
        return all(tile).first { it.tag == "tile-feature:$feature" }
    }

    private fun layout(root: View, width: Int) {
        ShadowLooper.idleMainLooper()
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST))
        root.layout(0, 0, width, root.measuredHeight)
        ShadowLooper.idleMainLooper()
    }

    private fun answer(options: String?) {
        registry!!.invoke(options != null, options?.let { JSONObject().put("entity_id", ID).put("options", JSONObject(it)) }, null)
        ShadowLooper.idleMainLooper()
    }

    private fun favorites(f: List<String>) = """{"light":{"favorite_colors":[${f.joinToString(",")}]}}"""

    private fun shown(row: LightColorRow): List<View> {
        layout(activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0), 360)
        return (0 until row.childCount).map(row::getChildAt).filter { it.width > 0 }
    }

    private fun color(v: View): Int = (v.background as GradientDrawable).color!!.defaultColor

    @Test fun aStalledLightShowsDefaultsUntilHaSendsAnEntry() {
        version = "2027.1.0b0"
        light()
        val row = mount("light-color-favorites") as LightColorRow
        assertEquals(0, row.childCount)
        ShadowLooper.idleMainLooper(1500, TimeUnit.MILLISECONDS)
        assertEquals(8, row.childCount)
        entries!!(JSONObject().put(ID, JSONObject.NULL))
        ShadowLooper.idleMainLooper()
        assertEquals(0, row.childCount)
    }

    @Test fun aFailureCannotEraseTheLastColorsButAnEmptyAnswerCan() {
        version = "2027.1.0b0"
        light()
        val row = mount("light-color-favorites") as LightColorRow
        val options = favorites(listOf("""{"rgb_color":[1,2,3]}"""))
        entries!!(JSONObject().put(ID, JSONObject().put("options", JSONObject(options))))
        assertEquals(listOf(Color.rgb(1, 2, 3)), shown(row).map(::color))
        refused!!(JSONObject().put("code", "unknown_command"))
        ShadowLooper.idleMainLooper()
        registry!!(false, null, JSONObject().put("code", "timeout"))
        ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS)
        val saved = shown(row).single()
        saved.performClick()
        assertEquals(listOf("""light.turn_on {"rgb_color":[1,2,3],"entity_id":"$ID"}"""), calls)
        registryEvent!!(JSONObject().put("data", JSONObject().put("action", "update").put("entity_id", ID)))
        ShadowLooper.idleMainLooper()
        answer(favorites(emptyList()))
        assertEquals(0, row.childCount)
    }

    @Test
    fun theFavoritesAreTheRegistryEntrysAndATapSendsOneAsSaved() {
        light()
        val row = mount("light-color-favorites") as LightColorRow
        // HA has none until the registry has answered, and keeps the row's place.
        assertEquals(View.VISIBLE, row.visibility)
        assertEquals(0, row.childCount)
        assertTrue(row.height > 0)
        answer(favorites(listOf("""{"rgbw_color":[0,120,40,90]}""", """{"color_temp_kelvin":2700}""")))
        val two = shown(row)
        assertEquals(listOf(Color.rgb(51, 120, 74), Color.rgb(255, 167, 87)), two.map(::color))
        two[0].performClick()
        two[1].performClick()
        assertEquals(listOf(
            """light.turn_on {"rgbw_color":[0,120,40,90],"entity_id":"$ID"}""",
            """light.turn_on {"color_temp_kelvin":2700,"entity_id":"$ID"}""",
        ), calls)
        // Saved ones changed in Home Assistant.
        registryEvent!!(JSONObject().put("data", JSONObject().put("action", "update").put("entity_id", ID)))
        ShadowLooper.idleMainLooper()
        answer(favorites(listOf("""{"rgb_color":[1,2,3]}""")))
        assertEquals(listOf(Color.rgb(1, 2, 3)), shown(row).map(::color))
        // None saved is none, not HA's own.
        registryEvent!!(JSONObject().put("data", JSONObject().put("action", "update").put("entity_id", ID)))
        ShadowLooper.idleMainLooper()
        answer(favorites(emptyList()))
        assertEquals(0, row.childCount)
        assertEquals(View.VISIBLE, row.visibility)
    }

    @Test
    fun withoutSavedOnesTheyAreHasOwnForWhatTheLightCanDo() {
        light()
        val row = mount("light-color-favorites") as LightColorRow
        answer("{}")
        // Four temperatures over the light's range, then HA's four colors.
        assertEquals(8, row.childCount)
        shown(row)[1].performClick()
        assertEquals(listOf("""light.turn_on {"color_temp_kelvin":3512,"entity_id":"$ID"}"""), calls)
        light("on", "supported_color_modes" to listOf("brightness"))
        assertEquals(View.GONE, row.visibility)
        light("on", "supported_color_modes" to listOf("color_temp"))
        assertEquals(View.VISIBLE, row.visibility)
        assertEquals(4, row.childCount)
    }

    @Test
    fun theColorsComeWithALightThatWasMissing() {
        val row = mount("light-color-favorites") as LightColorRow
        answer("{}")
        assertEquals(0, row.childCount)
        light()
        assertEquals(8, row.childCount)
    }

    @Test
    fun aLightWithoutAnEntryKeepsAnEmptyRow() {
        light()
        val row = mount("light-color-favorites") as LightColorRow
        answer(null)
        assertEquals(View.VISIBLE, row.visibility)
        assertEquals(0, row.childCount)
        assertTrue(row.height > 0)
    }

    @Test
    fun asManyFitAsHasMathAllowsAndTheyShareTheRow() {
        light()
        val row = mount("light-color-favorites") as LightColorRow
        answer(favorites((1..20).map { """{"rgb_color":[$it,0,0]}""" }))
        val pills = shown(row)
        assertEquals((row.width + 8) / 40, pills.size)
        assertEquals(0, pills.first().left)
        assertEquals(row.width, pills.last().right)
        pills.zipWithNext { a, b -> assertEquals(8.0, (b.left - a.right).toDouble(), 1.0) }
        assertEquals(row.height, pills[0].height)
        // Right to left, the first is at the right.
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        row.requestLayout()
        val rtl = shown(row)
        assertEquals(row.width, rtl.first().right)
        assertEquals(0, rtl.last().left)
    }

    /** `width: calc(50% - var(--column-gap, 0px) / 2 - 12px)`: a tile in a stack inherits the section's 8 px, one in masonry has none. */
    @Test
    fun aRowBesideTheLightLeavesTheSectionsGapInAStackToo() {
        light()
        fun width(cardLayout: String?, viewType: String): Int {
            val card = JSONObject("""{"type":"tile","entity":"$ID","features_position":"inline","features":[{"type":"light-color-favorites"}]}""")
            val tile = TileCardView(testContext(activity, store, session = session, cardLayout = cardLayout, viewType = viewType), LovelaceParser.parseCard(card))
            val root = FrameLayout(activity).apply { addView(tile, FrameLayout.LayoutParams(498, ViewGroup.LayoutParams.WRAP_CONTENT)) }
            activity.setContentView(root)
            layout(root, 498)
            return all(tile).filterIsInstance<FeatureColumn>().single().inlineSlot!!.width
        }
        val inSection = width("grid", "sections")
        assertEquals("in a stack in a section", inSection, width(null, "sections"))
        assertEquals("in masonry", inSection + 4, width(null, "masonry"))
    }

    /** A light color's border is see-through: a browser paints the color under it, so its edge is as good as white. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aLightColorReachesItsEdgeUnderItsBorder() {
        light()
        val row = mount("light-color-favorites") as LightColorRow
        answer(favorites(listOf("""{"rgb_color":[255,255,255]}""")))
        val circles = FavoriteColorsView(testContext(activity, store, session = session)).apply {
            bind(listOf(JSONObject("""{"rgb_color":[255,255,255]}""")), false)
            measure(View.MeasureSpec.makeMeasureSpec(250, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            layout(0, 0, measuredWidth, measuredHeight)
        }
        for ((what, v) in listOf("on a tile" to shown(row).single(), "in More Info" to circles.getChildAt(0))) {
            val picture = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also {
                it.eraseColor(Color.BLACK)
                v.draw(Canvas(it))
            }
            assertTrue("$what: ${Integer.toHexString(picture.getPixel(0, v.height / 2))}", Color.red(picture.getPixel(0, v.height / 2)) > 235)
        }
    }

    @Test
    fun everyKindOfColorIsHas() {
        fun rgb(f: String) = favoriteRgb(JSONObject(f)).let { listOf(Color.red(it), Color.green(it), Color.blue(it)) }
        assertEquals(listOf(51, 153, 255), rgb("""{"hs_color":[210,80]}"""))
        assertEquals(listOf(255, 254, 250), rgb("""{"color_temp_kelvin":6500}"""))
        assertEquals(listOf(1, 2, 3), rgb("""{"rgb_color":[1,2,3]}"""))
        assertEquals(listOf(51, 120, 74), rgb("""{"rgbw_color":[0,120,40,90]}"""))
        // Two whites are 2700 and 6500 K, whatever the light's own are.
        assertEquals(listOf(180, 94, 149), rgb("""{"rgbww_color":[60,0,120,40,180]}"""))
        assertEquals(listOf(255, 255, 255), rgb("{}"))
        // Too short a list: its plain color, or white without a whole one.
        assertEquals(listOf(60, 0, 120), rgb("""{"rgbww_color":[60,0,120,40]}"""))
        assertEquals(listOf(0, 120, 40), rgb("""{"rgbw_color":[0,120,40]}"""))
        for (short in listOf("rgb_color", "rgbw_color", "rgbww_color", "hs_color")) assertEquals(short, listOf(255, 255, 255), rgb("""{"$short":[7]}"""))
    }

    @Test
    fun anUnavailableLightsFavoritesAreGrayAndATapOnOneDoesNothing() {
        light("unavailable")
        val row = mount("light-color-favorites") as LightColorRow
        answer(favorites(listOf("""{"rgb_color":[255,0,0]}""")))
        val one = shown(row).single()
        assertFalse(one.isEnabled)
        assertEquals(Color.rgb(54, 54, 54), color(one))
        assertEquals(0.5f, one.alpha, 0f)
        touch(one, 0f)
        assertEquals(emptyList<String>(), calls)
        light()
        assertEquals(Color.rgb(255, 0, 0), color(shown(row).single()))
        // A finger that slides over it isn't a tap; one that stays is.
        touch(shown(row).single(), 40f)
        assertEquals(emptyList<String>(), calls)
        touch(shown(row).single(), 0f)
        assertEquals(listOf("""light.turn_on {"rgb_color":[255,0,0],"entity_id":"$ID"}"""), calls)
    }

    /** A touch in the middle of [v], through the whole page, that moves [dx] before it lifts. */
    private fun touch(v: View, dx: Float) {
        val root = activity.window.decorView
        val at = IntArray(2).also(v::getLocationInWindow)
        val x = at[0] + v.width / 2f
        val y = at[1] + v.height / 2f
        for ((i, step) in listOf(MotionEvent.ACTION_DOWN to 0f, MotionEvent.ACTION_MOVE to dx, MotionEvent.ACTION_UP to dx).withIndex()) {
            val e = MotionEvent.obtain(1000L, 1000L + 20 * i, step.first, x + step.second, y, 0)
            root.dispatchTouchEvent(e)
            e.recycle()
        }
        ShadowLooper.idleMainLooper()
    }

    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }

    @Test
    fun theEffectMenuTurnsTheLightOnWithAnotherEffect() {
        light("on", "effect_list" to listOf("none", "rainbow", "Fireworks"), "effect" to "rainbow")
        val menu = mount("light-effect") as HaSelectMenuBox
        assertEquals(listOf("effect", "rainbow"), texts(menu).map { it.lowercase() })
        menu.performClick()
        ShadowLooper.idleMainLooper()
        val rows = activity.shownDropdown().dropdownRows()
        assertEquals(3, rows.size)
        rows[2].performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("""light.turn_on {"entity_id":"$ID","effect":"Fireworks"}"""), calls)
        assertEquals("Fireworks", store[ID]?.attributes?.get("effect"))
        // Refused: the old one is back.
        replies.single()(false)
        ShadowLooper.idleMainLooper()
        assertEquals("rainbow", store[ID]?.attributes?.get("effect"))
    }

    @Test
    fun anOffLightsMenuShowsItsNameAndIconAndStillPicks() {
        light("off", "effect_list" to listOf("none", "rainbow"), "effect" to null)
        val menu = mount("light-effect", ""","effects":["rainbow","missing"]""") as HaSelectMenuBox
        assertEquals(1, texts(menu).size)
        val icon = all(menu).filterIsInstance<MdiIconView>().first()
        assertEquals("mdi:creation", icon.icon)
        assertEquals(View.VISIBLE, icon.visibility)
        menu.performClick()
        ShadowLooper.idleMainLooper()
        activity.shownDropdown().dropdownRows().single().performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("""light.turn_on {"entity_id":"$ID","effect":"rainbow"}"""), calls)
    }

    @Test
    fun theEffectMenuNeedsEffectsAndTheirList() {
        light("on", "effect_list" to listOf("rainbow"))
        val menu = mount("light-effect", ""","effects":[]""")
        assertEquals(View.VISIBLE, menu.visibility)
        light("on", "effect_list" to emptyList<String>())
        assertEquals(View.GONE, menu.visibility)
        light("on", "effect_list" to listOf("rainbow"), "supported_features" to 0)
        assertEquals(View.GONE, menu.visibility)
        light("unavailable", "effect_list" to listOf("rainbow"))
        assertEquals(View.VISIBLE, menu.visibility)
        assertFalse(menu.isEnabled)
        touch(menu, 0f)
        assertEquals(emptyList<String>(), calls)
    }

    private companion object {
        const val ID = "light.strip"
    }
}
