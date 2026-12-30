/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.RowButtonLabel
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.MdiIconView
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

/** The controls at the ends of entities rows and the special rows inside the same ha-card (#4539). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class EntitiesControlsInkTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply {
        putLocal(EntityState("sensor.test", "42", mapOf("friendly_name" to "Reading")))
        putLocal(EntityState("switch.test", "on", mapOf("assumed_state" to true)))
        putLocal(EntityState("media_player.test", "off", mapOf("supported_features" to 128)))
        putLocal(EntityState("cover.test", "closed", mapOf("supported_features" to 11)))
        putLocal(EntityState("input_number.test", "25", mapOf("min" to 0, "max" to 100, "step" to 1, "mode" to "slider")))
        putLocal(EntityState("button.test", "unknown", emptyMap()))
        putLocal(EntityState("input_button.test", "unavailable", emptyMap()))
        putLocal(EntityState("script.test", "on", emptyMap()))
    }
    private val view = VitroView(activity, store, Color.BLACK)
    private var answer: ((String) -> Unit)? = null
    private var version = "2026.12.0"
    private val session = view.useTestSession(
        haConfig = { JSONObject().put("version", version) },
        subscribeTemplate = { _, send -> answer = send; { answer = null } },
    )
    private val ctx = testContext(activity, store, session = session)

    private inline fun <reified T> View.all() = ParityViews.all(this).filterIsInstance<T>().toList()
    private fun View.label(text: String) = all<TextView>().single { it.text.toString().trim() == text }
    private fun View.tint(icon: String) = all<MdiIconView>().single { it.icon == "mdi:$icon" }.tintColor
    private fun View.fill() = (background as GradientDrawable).color!!.defaultColor

    private fun probe(rows: String, css: String, expected: List<Int>, colors: View.() -> List<Int>) {
        val stack = JSONObject("""{"type":"vertical-stack","card_mod":{"style":":host { {{ shade }} }"},
            "cards":[{"type":"entities","entities":[$rows],"card_mod":{"style":"ha-card { color: var(--custom, var(--primary-text-color)); }"}}]}""")
        val root = view.buildCard(LovelaceParser.parseCard(stack), ctx, false)
        try {
            root.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            root.layout(0, 0, 600, root.measuredHeight)
            fun send(style: String) {
                checkNotNull(answer).invoke(":host { $style }")
                shadowOf(Looper.getMainLooper()).idle()
            }
            val before = root.colors()
            send(css)
            assertEquals(expected, root.colors())
            send("")
            assertEquals(before, root.colors())
        } finally {
            releaseBuildListeners(root)
        }
    }

    @Test fun coverButtonsInheritUnlessDisabled() = probe(
        """"cover.test"""", "--custom: red; --primary-text-color: blue; --ha-color-on-disabled-quiet: lime;",
        listOf(Color.RED, 0x7f00ff00),
    ) { listOf(tint("arrow-up"), tint("arrow-down")) }

    @Test fun mediaAndSliderStateInheritTheCard() = probe(
        """"media_player.test","input_number.test"""", "--custom: lime; --primary-text-color: blue;",
        listOf(Color.GREEN, Color.GREEN),
    ) { listOf(tint("power-standby"), label("25").currentTextColor) }

    @Test fun assumedStateUsesBothButtonVariables() = probe(
        """"switch.test"""", "--ha-icon-button-active-color: red; --ha-icon-button-inactive-color: blue;",
        listOf(Color.RED, Color.BLUE),
    ) { listOf(tint("flash"), tint("flash-off")) }

    @Test fun plainButtonsKeepDisabledAndCancelTintsSeparate() = probe(
        """"button.test","input_button.test","script.test"""",
        "--ha-color-on-primary-normal: lime; --ha-color-on-disabled-quiet: blue; --ha-color-on-danger-normal: red;",
        listOf(Color.GREEN, Color.BLUE, Color.RED),
    ) { all<RowButtonLabel>().filter { it.visibility == View.VISIBLE }.map { it.currentTextColor } }

    @Test fun actionLinkAndTextRows() = probe(
        """{"type":"button","name":"Act","icon":"mdi:star","action_name":"Go"},
           {"type":"weblink","name":"Help","icon":"mdi:link","url":"/help"},
           {"type":"text","name":"Hint","icon":"mdi:book","text":"Read"}""",
        "--state-icon-color: cyan; --primary-color: blue; --ha-color-on-primary-normal: lime; --ha-color-fill-primary-normal-resting: red;",
        listOf(Color.CYAN, Color.CYAN, Color.CYAN, Color.BLUE, Color.GREEN, Color.RED),
    ) { listOf(tint("star"), tint("link"), tint("book"), label("Help").currentTextColor, label("Go").currentTextColor, label("Go").fill()) }

    @Test fun bothDividerRowsFollowTheDedicatedVariable() = probe(
        """{"type":"divider"},{"type":"section","label":"Data"}""",
        "--divider-color: blue; --entities-divider-color: lime;", listOf(Color.GREEN, Color.GREEN),
    ) { all<View>().filter { it.javaClass == View::class.java }.mapNotNull { (it.background as? ColorDrawable)?.color } }

    private fun chip(labelColor: Int) = probe(
        """{"type":"buttons","entities":[{"entity":"sensor.test","name":"Chip","icon":"mdi:star"}]}""",
        """--ha-assist-chip-label-text-color: lime; --md-assist-chip-label-text-color: red;
            --ha-assist-chip-filled-container-color: cyan; --secondary-text-color: blue;""",
        listOf(labelColor, Color.CYAN, Color.BLUE),
    ) {
        val text = label("Chip")
        listOf(text.currentTextColor, (text.parent as View).fill(), tint("star"))
    }

    @Test fun buttonChips() = chip(Color.GREEN)

    @Test fun octoberChipLabel() {
        version = "2026.10.0"
        chip(Color.RED)
    }
}
