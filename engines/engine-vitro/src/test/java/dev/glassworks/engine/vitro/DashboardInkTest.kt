/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlarmCodeField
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
import org.robolectric.annotation.GraphicsMode

/** hui-*-card.ts: inherited ha-card color vs explicit primary and secondary text variables (#4539). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashboardInkTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply {
        putLocal(EntityState("media_player.room", "playing", mapOf(
            "supported_features" to 8321599, "media_title" to "Solo", "media_artist" to "Band", "media_content_type" to "music",
            "friendly_name" to "Speakers", "group_members" to listOf("media_player.room", "media_player.den"),
        )))
        putLocal(EntityState("alarm_control_panel.hall", "disarmed", mapOf("code_format" to "number", "supported_features" to 3)))
        putLocal(EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp")))
        putLocal(EntityState("switch.fan", "off", emptyMap()))
        putLocal(EntityState("calendar.room", "off", emptyMap()))
    }
    private val view = VitroView(activity, store, Color.BLACK)
    private var answer: ((String) -> Unit)? = null
    private val session = view.useTestSession(
        subscribeTemplate = { _, send -> answer = send; { answer = null } },
    )
    private val ctx = testContext(activity, store, session = session)

    private fun stack(json: String, check: (View, (String) -> Unit) -> Unit) {
        val stack = JSONObject("""{"type":"vertical-stack","card_mod":{"style":":host { {{ shade }} }"},"cards":[$json]}""")
        val root = view.buildCard(LovelaceParser.parseCard(stack), ctx, false)
        try {
            check(root) { css ->
                checkNotNull(answer).invoke(":host { $css }")
                shadowOf(Looper.getMainLooper()).idle()
            }
        } finally {
            releaseBuildListeners(root)
        }
    }

    private inline fun <reified T> View.all() = ParityViews.all(this).filterIsInstance<T>().toList()
    private fun View.text(words: String) = all<TextView>().single { it.text.toString() == words }
    private fun View.icon(name: String) = all<MdiIconView>().single { it.icon == "mdi:$name" }

    @Test fun mediaForegroundAndSpeakerCountHaveDifferentTokens() = stack(
        """{"type":"media-control","entity":"media_player.room"}""",
    ) { root, send ->
        val name = root.text("Speakers")
        val count = root.text("2")
        val speaker = root.icon("speaker-multiple")
        fun ink() = listOf(name.currentTextColor, root.text("Solo").currentTextColor, speaker.tintColor, count.currentTextColor)
        val before = ink()
        send("--primary-text-color: lime; --text-primary-color: red; --text-accent-color: cyan;")
        assertEquals(listOf(Color.RED, Color.RED, Color.RED, Color.CYAN), ink())
        send("")
        assertEquals(before, ink())
    }

    @Test fun alarmKeepsInputAndSeparatesTheChipKeypadAndArmAction() = stack(
        """{"type":"alarm-panel","entity":"alarm_control_panel.hall"}""",
    ) { root, send ->
        val field = root.all<AlarmCodeField>().single()
        val digit = root.all<TextView>().single { it !== field.input && it.text.toString() == "1" }
        val chip = root.text("Disarmed")
        val clear = root.icon("close")
        val arm = root.all<TextView>().first { "home" in it.text.toString().lowercase() }
        fun ink() = listOf(digit.currentTextColor, field.input.currentTextColor, chip.currentTextColor, clear.tintColor, arm.currentTextColor)
        val before = ink()
        send("--primary-text-color: red; --text-primary-color: blue; --disabled-text-color: cyan; --ha-color-on-primary-normal: lime;")
        assertEquals(listOf(Color.RED, Color.RED, Color.BLUE, Color.CYAN, Color.GREEN), ink())
        send("")
        assertEquals(before, ink())
        field.input.append("1")
        field.showDigits()
        send("--red-color: magenta; --disabled-text-color: cyan;")
        assertEquals(Color.MAGENTA, clear.tintColor)
        send("")
        assertEquals(ctx.theme.color("red-color"), clear.tintColor)
        assertEquals(1, field.input.length())
    }

    @Test fun pictureEntityKeepsItsOwnCaptionColor() = stack(
        """{"type":"picture-entity","entity":"light.lamp","image":"/local/lamp.png",
            "card_mod":{"style":"ha-card { --ha-picture-card-text-color: cyan; }"}}""",
    ) { root, send ->
        send("--ha-picture-card-text-color: red;")
        assertEquals(Color.CYAN, root.text("Lamp").currentTextColor)
        send("")
        assertEquals(Color.CYAN, root.text("Lamp").currentTextColor)
    }

    @Test fun glanceRepaintsTheTitleValuesAndBothIconStates() = stack(
        """{"type":"picture-glance","title":"Room","show_state":true,"image":"/local/room.png","entities":[
            {"entity":"light.lamp","icon":"mdi:desk-lamp"},{"entity":"switch.fan","icon":"mdi:fan"}]}""",
    ) { root, send ->
        fun ink() = listOf(root.text("Room").currentTextColor, root.icon("desk-lamp").tintColor, root.icon("fan").tintColor)
        val before = ink()
        send("--ha-picture-card-text-color: red; --ha-picture-icon-button-color: blue; --ha-picture-icon-button-on-color: lime;")
        assertEquals(listOf(Color.RED, Color.GREEN, Color.BLUE), ink())
        assertEquals(listOf(Color.RED, Color.RED, Color.RED), root.all<TextView>().filter { it.text.isNotEmpty() }.map { it.currentTextColor })
        send("")
        assertEquals(before, ink())
    }

    @Test fun calendarNavigationKeepsTheSelectedViewWhite() = stack(
        """{"type":"calendar","entities":["calendar.room"],"initial_view":"dayGridMonth"}""",
    ) { root, send ->
        fun ink() = listOf(root.icon("chevron-left").tintColor, root.icon("view-module").tintColor, root.icon("view-day").tintColor)
        val before = ink()
        send("--primary-text-color: red; --ha-color-on-primary-normal: blue;")
        assertEquals(listOf(Color.RED, Color.WHITE, Color.BLUE), ink())
        send("")
        assertEquals(before, ink())
    }
}
