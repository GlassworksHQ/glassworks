/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import dev.glassworks.engine.vitro.ui.styleVars
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The four ha-card computed styles in GeckoView, frontend 20261125.5 with card-mod 4.2.1 (#4776). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThemeSheetScopeTest {
    private data class Seen(val background: Int, val radius: Float, val read: String?)
    private val control = Seen(Color.GREEN, 5f, "red")
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply { putLocal(EntityState("sensor.example", "3", mapOf("friendly_name" to "Value"))) }
    private val view = VitroView(activity, store, Color.BLACK)
    private var answer: ((String) -> Unit)? = null
    private val session = view.useTestSession(subscribeTemplate = { _, send -> answer = send; { answer = null } })
    private val ctx = testContext(activity, store, session = session)

    init {
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{
            "ScopePage":{"primary-text-color":"#ffdd99","modes":{"light":{},"dark":{}}},
            "ScopeMiddle":{"primary-text-color":"#ddaa88"},
            "TestSheet":{"card-mod-theme":"TestSheet",
                "card-mod-card":"ha-card { background: var(--ink, lime); border-radius: var(--curve, 5px); --read: var(--ink, red); }"}
        }}""")))
        view.setUserTheme("ScopePage", true)
    }

    private fun CardSurface.seen(): Seen {
        val vars = cardScope.colors?.current() ?: cardScope.theme.styleVars(cardScope.cardVars)
        return Seen(
            activeCardMod.backgroundColor ?: cardTheme.cardBackgroundColor,
            activeCardMod.borderRadiusDp ?: cardTheme.cardBorderRadiusDp,
            vars["read"],
        )
    }

    private fun probe(own: String = "--loaded: yes;", parent: String? = null, check: (CardSurface) -> Unit) {
        val card = JSONObject("""{"type":"entities","theme":"TestSheet","entities":["sensor.example"],
            "card_mod":{"style":"ha-card { $own }"}}""")
        val config = if (parent == null) card else JSONObject("""{"type":"vertical-stack","cards":[$card],
            "card_mod":{"style":":host { $parent }"}}""")
        val root = view.buildCard(LovelaceParser.parseCard(config), ctx.withTheme(view.themes().view("ScopeMiddle")), false)
        try {
            check(ParityViews.all(root).filterIsInstance<CardSurface>().single { it.cardType == "entities" })
        } finally {
            releaseBuildListeners(root)
        }
    }

    @Test fun sheetUsesFallbacksWithoutAnyInputs() = probe { assertEquals(control, it.seen()) }

    @Test fun sheetReadsItsOwnCard() = probe(own = "--ink: #992277; --curve: 22px;") {
        assertEquals(Seen(0xff992277.toInt(), 22f, "#992277"), it.seen())
    }

    @Test fun sheetReadsTheStaticStack() = probe(parent = "--ink: #773399; --curve: 15px;") {
        assertEquals(Seen(0xff773399.toInt(), 15f, "#773399"), it.seen())
    }

    @Test fun sheetFollowsTheStackAnswerAndItsWithdrawal() = probe(
        parent = "{% if is_state('sensor.example', '3') %} --ink: #663344; --curve: 18px; {% endif %}",
    ) { card ->
        val seen = mutableListOf(card.seen())
        for (css in listOf(":host { --ink: #663344; --curve: 18px; }", ":host { }")) {
            checkNotNull(answer).invoke(css)
            shadowOf(Looper.getMainLooper()).idle()
            seen.add(card.seen())
        }
        assertEquals(listOf(control, Seen(0xff663344.toInt(), 18f, "#663344"), control), seen)
    }
}
