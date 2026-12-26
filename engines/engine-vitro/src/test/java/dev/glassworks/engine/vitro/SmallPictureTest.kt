/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.EntityRowSupport
import dev.glassworks.engine.vitro.cards.MushroomPersonCardView
import dev.glassworks.engine.vitro.cards.PictureFallback
import dev.glassworks.engine.vitro.cards.RoundedCoverDrawable
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.SmallPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import org.robolectric.util.ReflectionHelpers
import java.io.ByteArrayOutputStream

/** A picture read small doesn't stay stretched: drawn larger, it's read again (#4039). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SmallPictureTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().visible().get() }
    private val ctx by lazy { testContext(activity, EntityStore()) }
    private val got = ArrayList<Int>()

    @After fun forget() = PictureFallback.forgetForTests()

    private val picture = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.rgb(200, 120, 60)) }
        .let { b -> ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray() }
        .let { "data:image/jpeg;base64," + Base64.encodeToString(it, Base64.NO_WRAP) }

    private fun settle() {
        val end = System.nanoTime() + 10_000_000_000L
        do { idleMainLooper(); Thread.sleep(10) } while (VitroCardContext.pendingImageLoads.get() > 0 && System.nanoTime() < end)
        idleMainLooper()
    }

    private fun size(v: View, px: Int) {
        v.layoutParams = FrameLayout.LayoutParams(px, px)
        settle()
    }

    @Test fun oneThatGrowsIsReadAgainAndOneThatShrinksIsNot() {
        val view = View(activity)
        activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(60, 60)) })
        idleMainLooper()
        SmallPicture(ctx, view) { view.width to view.height }.load(picture) { got += it!!.width }
        settle()
        assertEquals(listOf(64), got)
        size(view, 200)
        assertEquals("larger: read again, at no less than it's drawn", listOf(64, 256), got)
        size(view, 50)
        size(view, 180)
        assertEquals("smaller, and back within what it has", listOf(64, 256), got)
        size(view, 500)
        assertEquals(listOf(64, 256, 512), got)
    }

    /** Hidden until it has a picture, it has no size yet: read for the usual one, then for its own. */
    @Test fun oneWithoutASizeStartsAtTheUsualOne() {
        val view = View(activity)
        var side = 0
        activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(60, 60)) })
        idleMainLooper()
        val small = SmallPicture(ctx, view, usual = 48f) { side to side }
        small.load(picture) { got += it!!.width }
        settle()
        assertTrue("$got", got.single() in ctx.px(48f)..2 * ctx.px(48f))
        side = 400
        small.look()
        settle()
        assertEquals(512, got.last())
    }

    @Test fun oneLetGoOfShowsNothingMore() {
        val view = View(activity)
        activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(60, 60)) })
        idleMainLooper()
        val small = SmallPicture(ctx, view) { view.width to view.height }
        small.load(picture) { got += it?.width ?: 0 }
        small.clear()
        settle()
        assertEquals(emptyList<Int>(), got)
    }

    private val portrait = mapOf("friendly_name" to "Robin", "entity_picture" to picture)
    private val large by lazy {
        val themes = JSONObject("""{"themes": {"Large": {"mush-icon-size": "80px"}}, "default_theme": "Large"}""")
        testContext(activity, store, theme = ThemeResolver.resolve(ThemeCatalog.parse(themes), true, "Large"))
    }
    private val store = EntityStore()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The picture a card shows, and how large. */
    private fun shown(card: View): Pair<Int, Int> = all(card).filterIsInstance<ImageView>().single { it.visibility == View.VISIBLE && (it.drawable is BitmapDrawable || it.drawable is RoundedCoverDrawable) }.let { v ->
        v.width to ((v.drawable as? BitmapDrawable)?.bitmap ?: ReflectionHelpers.getField<Bitmap>(v.drawable, "bitmap")).width
    }

    /** Its picture hides until it's there, so its size isn't known when it's asked for. Shown, it's larger than the usual one: read again, by itself. */
    @Test fun aCardWithALargePictureReadsItAgainOnceItShows() {
        store.putLocal(EntityState("person.robin", "home", portrait))
        idleMainLooper()
        for (json in listOf(
            """{"type": "custom:mushroom-person-card", "entity": "person.robin", "icon_type": "entity-picture"}""",
            """{"type": "custom:mushroom-template-card", "primary": "Robin", "picture": "$picture"}""",
        )) {
            val config = LovelaceParser.parseCard(JSONObject(json))
            val card = if ("person-card" in json) MushroomPersonCardView(large, config) else TileCardView(large, config)
            activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(400, FrameLayout.LayoutParams.WRAP_CONTENT)) })
            settle()
            settle()
            assertEquals(config.type, 80 to 128, shown(card))
        }
    }

    /** What a card's picture is asked for now; null for none. */
    private fun asked(holder: Any, field: String): String? = ReflectionHelpers.getField<SmallPicture?>(holder, field)?.let { ReflectionHelpers.getField<String?>(it, "url") }

    private fun state(url: String?) {
        store.putLocal(EntityState("person.robin", "home", mapOf("friendly_name" to "Robin") + (url?.let { mapOf("entity_picture" to it) } ?: emptyMap())))
        settle()
    }

    /** Nothing goes on loading a picture that's been replaced, by one that failed a moment ago or by none. */
    @Test fun aCardWhosePictureWentLetsGoOfIt() {
        val broken = "data:image/png;base64,AAAA"
        val ctx = testContext(activity, store)
        for (json in listOf(
            """{"type": "tile", "entity": "person.robin", "show_entity_picture": true}""",
            """{"type": "custom:bubble-card", "card_type": "button", "button_type": "state", "entity": "person.robin"}""",
        )) {
            state(picture)
            val config = LovelaceParser.parseCard(JSONObject(json))
            val card = if (config.type == "tile") TileCardView(ctx, config) else BubbleCardView(ctx, config)
            activity.setContentView(card)
            settle()
            assertEquals(picture, asked(card, "smallPicture"))
            state(broken)
            assertEquals("it failed, and may come later", broken, asked(card, "smallPicture"))
            state(picture)
            state(broken)
            assertEquals("not asked for again so soon, and nor is the one before: $json", null, asked(card, "smallPicture"))
            state(picture)
            state(null)
            assertEquals("none: $json", null, asked(card, "smallPicture"))
        }
    }

    @Test fun aRowWhosePictureWentLetsGoOfIt() {
        val owner = View(activity)
        activity.setContentView(owner)
        val row = EntityRowSupport.RowBadgePicture(owner)
        val broken = "data:image/png;base64,BBBB"
        PictureFallback.failed(broken)
        for (next in listOf(broken, null)) {
            row.bind(ctx, picture, 0f)
            settle()
            assertEquals(picture, asked(row, "small"))
            row.bind(ctx, next, 0f)
            assertEquals(null, asked(row, "small"))
        }
        // Away and back before it came: asked for again, not waited for.
        row.bind(ctx, picture, 0f)
        row.bind(ctx, null, 0f)
        row.bind(ctx, picture, 0f)
        settle()
        assertTrue(row.hidesIcon)
    }
}
