/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Computed styles from the same synthetic declarations in GeckoView, frontend 20261125.5. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardVariableScopeTest {
    private enum class Source { VIEW, THEME, STACK, TEMPLATE, CARD }
    private data class Seen(val text: Int, val background: Int?, val radius: Float?, val read: String?)

    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val view = VitroView(activity, store, Color.BLACK)
    private var answer: ((String) -> Unit)? = null
    private val session = view.useTestSession(subscribeTemplate = { _, send -> answer = send; { answer = null } })
    private val ctx = testContext(activity, store, session = session)

    private fun declarations(kind: String): Map<String, String> =
        mapOf("primary-text-color" to "#113355", "brand" to "#cc3388", "edge" to "20px").mapValues { (name, normal) ->
            when (kind) {
                "color" -> normal
                "cycle" -> "var(--$name)"
                "missing" -> "var(--unknown)"
                else -> kind
            }
        }

    private fun read(source: Source, kind: String): Seen {
        val vars = declarations(kind)
        val rules = vars.entries.joinToString(" ") { (name, value) -> "--$name: $value;" }
        val catalog = JSONObject("""{"Page":{"primary-text-color":"#ffdd99","brand":"#226633","edge":"15px","modes":{"light":{},"dark":{}}},
            "Middle":{"primary-text-color":"#ddaa88"}}""").put("Check", JSONObject(vars))
        view.setThemes(ThemeCatalog.parse(JSONObject().put("themes", catalog)))
        view.setUserTheme("Page", true)
        val theme = view.themes().view(if (source == Source.VIEW) "Check" else "Middle")
        val own = if (source == Source.CARD) rules else ""
        val css = "ha-card { $own background: var(--brand, lime); border-radius: var(--edge, 7px); --read: var(--brand, red); }"
        val child = JSONObject("""{"type":"entities","title":"Read","entities":[]}""").put("card_mod", JSONObject().put("style", css))
        if (source == Source.THEME) child.put("theme", "Check")
        val stack = JSONObject("""{"type":"vertical-stack","cards":[$child]}""")
        when (source) {
            Source.STACK -> stack.put("card_mod", JSONObject().put("style", ":host { $rules }"))
            Source.TEMPLATE, Source.THEME -> stack.put("card_mod", JSONObject().put("style", ":host { {{ shade }} }"))
            else -> Unit
        }
        val root = view.buildCard(LovelaceParser.parseCard(stack), ctx.withTheme(theme), false)
        try {
            answer?.invoke(if (source == Source.TEMPLATE) ":host { $rules }" else ":host { --other: blue; }")
            shadowOf(Looper.getMainLooper()).idle()
            val views = ParityViews.all(root).toList()
            val title = views.filterIsInstance<TextView>().single { it.text.toString() == "Read" }
            val mod = views.filterIsInstance<CardSurface>().single { it.cardType == "entities" }.activeCardMod
            return Seen(title.currentTextColor, mod.backgroundColor, mod.borderRadiusDp, mod.customProperties["read"])
        } finally {
            releaseBuildListeners(root)
        }
    }

    @Test fun theInnerCardInheritsTheTextOfItsNearestSurface() {
        // The wrapper ignores its own theme but has an ha-card. The view sets its color variable.
        for (kind in listOf("initial", "cycle", "missing", "banana")) {
            val catalog = JSONObject("""{"Page":{"primary-text-color":"#ffdd99","modes":{"light":{},"dark":{}}},
                "Middle":{"primary-text-color":"#ddaa88"},"Outer":{"primary-text-color":"#ac44ce"}}""")
                .put("Check", JSONObject(declarations(kind)))
            view.setThemes(ThemeCatalog.parse(JSONObject().put("themes", catalog)))
            view.setUserTheme("Page", true)
            val config = JSONObject("""{"type":"custom:stack-in-card","theme":"Outer",
                "cards":[{"type":"entities","theme":"Check","entities":[],"title":"Nested"}]}""")
            val root = view.buildCard(LovelaceParser.parseCard(config), ctx.withTheme(view.themes().view("Middle")), false)
            val title = ParityViews.all(root).filterIsInstance<TextView>().single { it.text.toString() == "Nested" }
            assertEquals(kind, 0xffddaa88.toInt(), title.currentTextColor)
            releaseBuildListeners(root)
        }
    }

    @Test fun textBackgroundRadiusAndFallbackReadTheSameVariables() {
        val host = 0xffffdd99.toInt()
        val absent = Seen(host, Color.GREEN, 7f, "red")
        val differences = mutableListOf<String>()
        for (source in Source.entries) {
            val inherited = if (source == Source.VIEW) host else 0xffddaa88.toInt()
            val table = mapOf(
                "color" to Seen(0xff113355.toInt(), 0xffcc3388.toInt(), 20f, "#cc3388"),
                "initial" to absent,
                "cycle" to absent,
                "missing" to absent,
                "banana" to Seen(host, Color.TRANSPARENT, 0f, "banana"),
                "unset" to Seen(inherited, 0xff226633.toInt(), 15f, "#226633"),
            )
            for ((kind, want) in table) {
                val got = read(source, kind)
                if (got != want) differences.add("$source $kind expected $want, got $got")
            }
        }
        assertEquals("", differences.joinToString("\n"))
    }
}
