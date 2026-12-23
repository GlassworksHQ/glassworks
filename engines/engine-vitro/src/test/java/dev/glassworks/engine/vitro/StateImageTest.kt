/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.StackInCardView
import dev.glassworks.engine.vitro.cards.ownCardImage
import dev.glassworks.engine.vitro.cards.stateImage
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.HaConfigErrors
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.io.ByteArrayOutputStream

/**
 * Options that sent a whole view to the web view until #3930 to #3933: `state_image` on the picture cards, stack-in-card's
 * `title`, a glance entity's `type`, and entities rows without a row of their own in HA (frontend 20261125.5).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StateImageTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()

    private fun png(color: Int): String {
        val out = ByteArrayOutputStream()
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, out)
        return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun put(id: String, state: String, attrs: Map<String, Any?> = emptyMap()) {
        store.putLocal(EntityState(id, state, attrs))
        idleMainLooper()
    }

    private fun parse(json: String) = LovelaceParser.parseCard(JSONObject(json))
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotEmpty() }

    private fun picture(json: String) = PictureCardView(testContext(activity, store), parse(json)).also { activity.setContentView(it) }

    private fun view(card: PictureCardView) = (0 until card.childCount).map { card.getChildAt(it) }.filterIsInstance<ImageView>().first()
    private fun color(card: PictureCardView): Int? = (view(card).drawable as? BitmapDrawable)?.bitmap?.getPixel(4, 4)

    private fun await(what: String, card: PictureCardView, wanted: Int?) {
        val end = System.nanoTime() + 3_000_000_000L
        while (System.nanoTime() < end && color(card) != wanted) {
            idleMainLooper()
            Thread.sleep(5)
        }
        assertEquals(what, wanted, color(card))
    }

    private val red = png(Color.RED)
    private val blue = png(Color.BLUE)

    // ---- state_image (#3932)

    @Test fun theStatesPictureShowsAndTheCardsImageForAnyOther() {
        for (type in listOf("picture-entity", "picture-glance")) {
            put("cover.gate", "open")
            val card = picture("""{"type": "$type", "entity": "cover.gate", "image": "$blue", "state_image": {"open": "$red"}, "entities": []}""")
            await("$type, listed", card, Color.RED)
            put("cover.gate", "opening")
            await("$type, not listed", card, Color.BLUE)
            put("cover.gate", "open")
            await("$type, back", card, Color.RED)
        }
    }

    @Test fun withNoImageAnUnlistedStateShowsNone() {
        put("cover.gate", "open")
        val card = picture("""{"type": "picture-entity", "entity": "cover.gate", "state_image": {"open": "$red"}}""")
        await("listed", card, Color.RED)
        put("cover.gate", "opening")
        await("nothing to show", card, null)
    }

    @Test fun onlyAPictureThatIsntTheStatesOwnIsGrayWhileOff() {
        // One filter is the view's color filter (CssFilteredImage).
        fun gray(json: String): Boolean = view(picture("""{"type": "picture-entity", "entity": "light.porch", $json}""")).also { idleMainLooper() }.colorFilter != null
        put("light.porch", "off")
        assertFalse("its own picture keeps its color", gray(""""image": "$blue", "state_image": {"off": "$red"}"""))
        assertTrue("the card's image", gray(""""image": "$red", "state_image": {"on": "$blue"}"""))
        assertTrue("a state_filter still applies", gray(""""state_image": {"off": "$red"}, "state_filter": {"off": "sepia(80%)"}"""))
        put("light.porch", "on")
        assertFalse(gray(""""image": "$red", "state_image": {"off": "$blue"}"""))
    }

    @Test fun aCameraShowsBeforeTheStatesPicture() {
        put("light.porch", "on")
        put("camera.back", "idle")
        val card = picture("""{"type": "picture-glance", "entity": "light.porch", "camera_image": "camera.back", "state_image": {"on": "$red"}, "entities": []}""")
        idleMainLooper()
        assertEquals("camera.back", card.cameraForTests)
        assertNull(color(card))
        // hui-image: with a `state_image`, a camera never gets the default gray; without one it does.
        put("light.porch", "off")
        assertNull(view(card).colorFilter)
        val plain = picture("""{"type": "picture-glance", "entity": "light.porch", "camera_image": "camera.back", "entities": []}""")
        idleMainLooper()
        assertNotNull(view(plain).colorFilter)
    }

    /** hui-picture-glance-card's setConfig throws for these: HA's error card shows, and no picture is chosen. */
    @Test fun aGlanceWithStateImageAndNoEntityIsHasErrorCard() {
        for (entity in listOf("", """"entity": "", """, """"entity": null, """)) for (listed in listOf("on", "unavailable")) {
            val card = parse("""{"type": "picture-glance", $entity"image": "$blue", "state_image": {"$listed": "$red"}, "entities": []}""")
            assertEquals("$entity $listed", "Invalid configuration", HaConfigErrors.of(card))
        }
        assertNull(HaConfigErrors.of(parse("""{"type": "picture-glance", "entity": "light.a", "state_image": {"on": "$red"}, "entities": []}""")))
        assertEquals("Entity must be specified", HaConfigErrors.of(parse("""{"type": "picture-entity", "state_image": {"on": "$red"}}""")))
    }

    @Test fun theChoiceIsHuiImages() {
        val images = JSONObject("""{"on": "/on.png", "unavailable": "/gone.png", "idle": {"media_content_id": "/idle.png"}, "off": ""}""")
        fun pick(state: String?) = stateImage(images, state?.let { EntityState("light.a", it, emptyMap()) }, "/image.png").let { it.url to it.listed }
        assertEquals("/on.png" to true, pick("on"))
        assertEquals("/idle.png" to true, pick("idle"))
        assertEquals("an empty one isn't one", "/image.png" to false, pick("off"))
        assertEquals("no entity is unavailable", "/gone.png" to true, pick(null))
        val person = EntityState("person.sam", "home", mapOf("entity_picture" to "/sam.png"))
        assertEquals("/sam.png", ownCardImage("picture-entity", person, null))
        assertEquals("/image.png", ownCardImage("picture-entity", person, "/image.png"))
        assertNull("a glance has its image alone", ownCardImage("picture-glance", person, null))
        assertNull(ownCardImage("picture-entity", EntityState("light.a", "on", mapOf("entity_picture" to "/a.png")), null))
    }

    // ---- stack-in-card's title (#3931)

    @Test fun aStackInCardsTitleIsHaCardsHeader() {
        fun stack(title: String) = StackInCardView(testContext(activity, store), parse("""{"type": "custom:stack-in-card"$title, "cards": []}"""), { View(activity) })
        val header = all(stack(""", "title": "Upstairs"""")).filterIsInstance<TextView>().single { it.text.toString() == "Upstairs" }
        assertEquals(24f * activity.resources.displayMetrics.density, header.textSize, 0.5f)
        for (none in listOf("", """, "title": """"")) assertEquals(none, emptyList<String>(), texts(stack(none)))
    }

    // ---- a glance entity's type (#3933) and simple rows (#3930)

    @Test fun aGlanceEntitysTypeMakesNoRowOfIt() {
        val card = parse("""{"type": "glance", "entities": [{"entity": "light.a", "type": "button"}, {"entity": "light.b", "type": "section"}, {"type": "section"}]}""")
        assertEquals(listOf("light.a", "light.b"), card.entities().filter { it.isEntity }.map { it.entity })
        // In an entities card the type still picks the row.
        assertEquals("button", parse("""{"type": "entities", "entities": [{"entity": "light.a", "type": "button"}]}""").entities().single().rowType)
    }

    @Test fun rowsWithoutTheirOwnShowNameAndState() {
        put("lawn_mower.garden", "mowing", mapOf("friendly_name" to "Garden"))
        put("notify.phone", "unknown", mapOf("friendly_name" to "Phone"))
        val card = EntitiesCardView(testContext(activity, store), parse("""{"type": "entities", "entities": ["lawn_mower.garden", "notify.phone"]}"""))
        activity.setContentView(card)
        idleMainLooper()
        card.measure(View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val shown = all(card).filterIsInstance<EntityRowView>().map { row -> row.drawnTexts().map { it.layout.text.toString() } }
        assertEquals(listOf(listOf("Garden", "Mowing"), listOf("Phone", "Unknown")), shown)
    }
}
