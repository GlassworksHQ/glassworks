/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.dashboardContext
import java.io.File
import java.time.Duration
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A panel whose own style spaces every text's lines out, the Aqara S1, shows the dashboard's as tall as any other panel does (#4431). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29], qualifiers = "w960dp-h480dp-land-hdpi", shadows = [SpacedText::class])
class PanelLineSpacingTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply { putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "The lamp on the desk by the window", "about" to WORDS))) }

    private fun at(zoom: Float) = dashboardContext(activity, EngineSettings(emptyList(), zoom, remoteDebugging = false))
    private fun texts(v: View): List<TextView> = listOfNotNull(v as? TextView) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { texts(g.getChildAt(it)) } }.orEmpty())
    private fun settle() = repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)) }
    private fun spaced(all: List<TextView>) = all.filter { it.lineSpacingMultiplier == PANEL }.map { "${it.javaClass.simpleName}: ${it.text.take(30)}" }

    @Test fun theDashboardsTextsDontTakeIt() {
        assertEquals("the app's own pages keep it", PANEL, TextView(activity).lineSpacingMultiplier, 0f)
        for (zoom in listOf(0f, 2f)) assertEquals("at Zoom $zoom", 1f, TextView(at(zoom)).lineSpacingMultiplier, 0f)
        at(0f)
    }

    @Test fun norDoAnyOfItsCards() {
        val vv = VitroView(at(0f), store, Color.BLACK).apply { holdFirstBuildForStatesMs = 0; useTestSession() }
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(1440, 720)) })
        val cards = listOf(
            """{"type": "markdown", "title": "Notes", "content": "$WORDS\n\n- $WORDS\n\n> $WORDS"}""",
            """{"type": "tile", "entity": "light.desk"}""", """{"type": "button", "entity": "light.desk", "show_state": true}""",
            """{"type": "entities", "title": "$WORDS", "entities": ["light.desk", {"type": "section", "label": "$WORDS"}]}""",
            """{"type": "glance", "entities": ["light.desk"]}""", """{"type": "heading", "heading": "$WORDS"}""",
            """{"type": "entity", "entity": "light.desk"}""", """{"type": "light", "entity": "light.desk"}""", """{"type": "markdown", "content": "<ha-alert>$WORDS</ha-alert>"}""",
        )
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [${cards.joinToString()}]}]}""")), null)
        settle()
        val all = texts(vv)
        assertTrue("${all.size}", all.count { it.lineCount > 1 } >= 4)
        assertEquals(emptyList<String>(), spaced(all))
    }

    @Test fun norADialog() {
        val sheet = MoreInfoSheet(testContext(at(0f), store)) {}
        activity.setContentView(sheet)
        sheet.show("light.desk", details = true)
        settle()
        assertTrue(texts(sheet).any { it.text.startsWith("A sentence") })
        assertEquals(emptyList<String>(), spaced(texts(sheet)))
    }

    /** Every view is made with the dashboard's context, never with the bare activity or the app, whose texts have the panel's spacing. */
    @Test fun noTextIsMadeWithAnotherContext() {
        val other = Regex("""(?<![.\w])(?=[A-Z])\w*(Text|TextView|Button|Label)\((this@\w+\.)?(activity|[\w.]*applicationContext|\w*[dD]ialog\.context|window\.context)\b""")
        for (bad in listOf("TextView(activity)", "add(GeckoCutText(context.applicationContext))", "EditText(dialog.context)")) assertTrue(bad, other.containsMatchIn(bad))
        for (fine in listOf("TextView(ctx.context)", "Toast.makeText(activity, words, 1)")) assertTrue(fine, !other.containsMatchIn(fine))
        val found = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.flatMap { f -> f.readLines().filter(other::containsMatchIn).map { "${f.name}: ${it.trim()}" } }
        assertEquals(emptyList<String>(), found.toList())
    }

    private companion object {
        const val PANEL = 1.1f
        const val WORDS = "A sentence that goes on for quite some time, so that it needs more than one line on any card there is, and even in a dialog."
    }
}
