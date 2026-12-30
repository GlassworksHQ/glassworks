/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** A Markdown card whose template changes only text updates its text views in place, drawing what a rebuild draws. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MarkdownInPlaceTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private val originalLocale = HaLocale.current

    @After fun restoreLocale() {
        HaLocale.set(originalLocale, notify = false)
    }

    private val SHEET = "ha-markdown-element h6 { font-size: 12px; letter-spacing: 0.14em; text-transform: uppercase; margin: 0 } " +
        "ha-markdown-element h1 { font-size: 56px; font-weight: 300; line-height: 1; margin: 6px 0 4px }"

    private class Templates {
        var user = "Wall Panel"
        val active = mutableMapOf<String, (String) -> Unit>()
        var changed: (() -> Unit)? = null
    }

    private fun markdown(source: String, subscriptions: Templates, css: String = SHEET): MarkdownCardView {
        val ctx = VitroCardContext(
            context = activity,
            haBase = FakeHaServer.BASE,
            store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            haUser = { JSONObject().put("name", subscriptions.user) },
            watchToken = { changed ->
                subscriptions.changed = changed
                ({ subscriptions.changed = null })
            },
            subscribeTemplate = { template, cb ->
                subscriptions.active[template] = cb
                ({ subscriptions.active.remove(template) })
            },
        )
        val cfg = JSONObject().put("type", "markdown").put("content", source)
            .put("card_mod", JSONObject().put("style", JSONObject().put("ha-markdown$", css)))
        return MarkdownCardView(ctx, dev.glassworks.engine.vitro.model.LovelaceParser.parseCard(cfg))
    }

    private fun card(source: String = "{{ now() }}", sent: (String) -> Unit = {}): Pair<MarkdownCardView, (String) -> Unit> {
        val subscriptions = Templates()
        val view = markdown(source, subscriptions)
        subscriptions.active.keys.forEach(sent)
        return view to { s -> subscriptions.active.values.single()(s); ShadowLooper.idleMainLooper() }
    }

    private fun ViewGroup.texts(): List<TextView> = (0 until childCount).flatMap { i ->
        when (val c = getChildAt(i)) {
            is TextView -> listOf(c)
            is ViewGroup -> c.texts()
            else -> emptyList()
        }
    }

    private fun draw(v: View): IntArray {
        v.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        return IntArray(bmp.width * bmp.height).also { bmp.getPixels(it, 0, bmp.width, 0, 0, bmp.width, bmp.height) }
    }

    @Test
    fun alertsUpdateTextAndReplaceATitleOrTypeFromTheTemplate() {
        val (view, push) = card()
        push("""<ha-alert title="Door">Open</ha-alert>""")
        val body = view.texts().last()
        assertEquals(listOf("Door", "Open"), view.texts().map { it.text.toString() })
        push("""<ha-alert title="Door">Closed</ha-alert>""")
        assertSame(body, view.texts().last())
        assertEquals("Closed", body.text.toString())
        push("""<ha-alert title="Window" alert-type="warning">Open</ha-alert>""")
        assertEquals(listOf("Window", "Open"), view.texts().map { it.text.toString() })
        assertNotSame(body, view.texts().last())
    }

    @Test
    fun aJinjaCommentAloneSubscribesAndOnlyTheRenderedTextIsShown() {
        val source = "Light {# note #}on"
        val sent = mutableListOf<String>()
        val (view, push) = card(source) { sent += it }
        assertEquals(listOf(source), sent)
        assertTrue(view.texts().none { "note" in it.text })
        push("Light on")
        assertEquals("Light on", view.texts().single().text.toString())
    }

    @Test
    fun commentsKeepTheUserAndConfigVariablesOfTheMarkdownCard() {
        val source = "{# user and config #}Home"
        val sent = mutableListOf<String>()
        card(source) { sent += it }
        val template = sent.single()
        assertTrue(template.startsWith("{% set user = \"Wall Panel\" %}{% set config = "))
        assertTrue(template.contains("markdown"))
        assertTrue(template.endsWith(" | from_json %}$source"))
    }

    @Test
    fun aPreviousUserCannotOverwriteTheCurrentMarkdown() {
        val subscriptions = Templates()
        val view = markdown("{# user #}Home", subscriptions)
        val first = subscriptions.active.values.single()
        subscriptions.user = "Kitchen"
        subscriptions.changed!!.invoke()
        ShadowLooper.idleMainLooper()
        assertTrue(subscriptions.active.keys.single().startsWith("{% set user = \"Kitchen\" %}"))
        subscriptions.active.values.single()("Current")
        first("Previous")
        ShadowLooper.idleMainLooper()
        assertEquals("Current", view.texts().single().text.toString())
    }

    @Test
    fun detachEndsTheCommentSubscriptionAndDiscardsPostedContent() {
        val subscriptions = Templates()
        val view = markdown("{# note #}Home", subscriptions)
        activity.setContentView(view)
        val render = subscriptions.active.values.single()
        render("Current")
        ShadowLooper.idleMainLooper()
        val label = view.texts().single()
        render("# Stale")
        activity.setContentView(View(activity))
        ShadowLooper.idleMainLooper()
        assertTrue(subscriptions.active.isEmpty())
        assertEquals(null, subscriptions.changed)
        assertSame(label, view.texts().single())
        assertEquals("Current", label.text.toString())
        activity.setContentView(view)
        subscriptions.active.values.single()("Renewed")
        ShadowLooper.idleMainLooper()
        assertEquals("Renewed", view.texts().single().text.toString())
    }

    @Test
    fun onlyMarkdownContentAddsJinjaCommentsToTemplateDetection() {
        val subscriptions = Templates()
        val css = "p { color: {{ theme }} }"
        markdown("{# note #}Home", subscriptions, css)
        assertEquals(setOf(css, "{# note #}Home"), subscriptions.active.keys)
        val plain = Templates()
        markdown("Home", plain, "/* {# note #} */")
        assertTrue(plain.active.isEmpty())
        assertTrue(!dev.glassworks.engine.vitro.cards.isTemplate("{# note #}"))
    }

    @Test
    fun aChangedMinuteUpdatesTextInPlaceAndDrawsLikeARebuild() {
        val (updated, pushA) = card()
        pushA("###### Good night, Edu\n# 4:57 AM\nTuesday, November 24")
        draw(updated) // laid out first, so the update below changes text views that already have a layout
        val before = updated.texts()
        pushA("###### Good night, Edu\n# 4:58 AM\nTuesday, November 24")
        val after = updated.texts()
        assertEquals(before.size, after.size)
        before.indices.forEach { assertSame(before[it], after[it]) }
        assertTrue(after.any { "4:58" in it.text.toString() })

        val (fresh, pushB) = card()
        pushB("###### Good night, Edu\n# 4:58 AM\nTuesday, November 24")
        assertTrue("the in-place card draws exactly what a fresh one does", draw(updated).contentEquals(draw(fresh)))
    }

    @Test
    fun updatedInlineCodeDrawsItsBackgroundAtTheNewTextPosition() {
        val (updated, push) = card()
        push("Light is `on`.")
        draw(updated)
        val original = updated.texts().single()
        push("Kitchen ceiling light is `off`.")
        assertSame(original, updated.texts().single())
        val (fresh, first) = card()
        first("Kitchen ceiling light is `off`.")
        assertTrue(draw(fresh).contentEquals(draw(updated)))
    }

    @Test
    fun updatedTextDoesNotKeepAnOldDirectionMarkOrSpokenLabel() {
        HaLocale.set(FrontendLocale(language = "en"), notify = false)
        val (updated, push) = card()
        push("מטבח")
        val original = updated.texts().single()
        assertEquals("מטבח", original.contentDescription)
        push("סלון")
        assertSame(original, updated.texts().single())
        assertEquals("סלון", original.contentDescription)
        push("Kitchen")
        assertSame(original, updated.texts().single())
        assertEquals("Kitchen", original.text.toString())
        org.junit.Assert.assertNull(original.contentDescription)
    }

    @Test
    fun aChangedStructureIsBuiltAgain() {
        val (view, push) = card()
        push("# 4:57 AM")
        val before = view.texts().single()
        push("# 4:58 AM\n\nnew paragraph")
        assertNotSame(before, view.texts().first())
    }
}
