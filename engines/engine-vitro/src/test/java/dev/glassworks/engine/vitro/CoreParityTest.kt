/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Typeface
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaStateColor
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Markdown, Mushroom template / chips and the newer tile features, rendered natively. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CoreParityTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private class Call(val domain: String, val service: String, val data: JSONObject?) {
        override fun toString() = "$domain.$service ${data?.optString("entity_id")}"
    }

    /** Every `render_template` subscription a card made, by template, with a way to push a rendered value. */
    private class Templates {
        val live = LinkedHashMap<String, (String) -> Unit>()
        var unsubscribed = 0
        fun subscribe(template: String, callback: (String) -> Unit): () -> Unit {
            live[template] = callback
            return { unsubscribed++ }
        }
        fun push(match: String, value: String) {
            val key = live.keys.firstOrNull { match in it } ?: throw AssertionError("no template containing '$match' in ${live.keys}")
            live.getValue(key)(value)
            ShadowLooper.idleMainLooper()
        }
    }

    private fun context(store: EntityStore, calls: MutableList<Call> = ArrayList(), templates: Templates = Templates()) =
        VitroCardContext(
            context = activity,
            haBase = FakeHaServer.BASE,
            store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { domain, service, data, _ -> calls += Call(domain, service, data) },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeWs = { msg, event, _ ->
                if (msg.optString("type") == "render_template") {
                    templates.subscribe(msg.getString("template")) { event(JSONObject().put("result", it)) }
                } else ({})
            },
            subscribeTemplate = templates::subscribe,
        )

    private fun card(json: String) = JSONObject(json).let { CardConfig(it.getString("type"), it) }

    @Test
    fun aTokensSignInIsItsIssuer() {
        fun jwt(payload: String) = "eyJhbGciOiJIUzI1NiJ9." +
            android.util.Base64.encodeToString(payload.toByteArray(), android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP) +
            ".c2ln"
        // A refresh keeps the refresh token (iss); a new sign-in, of any account, gets a new one.
        assertEquals("refresh-1", VitroCardContext.tokenSignIn(jwt("""{"iss":"refresh-1","iat":1,"exp":2}""")))
        assertEquals("refresh-1", VitroCardContext.tokenSignIn(jwt("""{"iss":"refresh-1","iat":3,"exp":4}""")))
        assertEquals("refresh-2", VitroCardContext.tokenSignIn(jwt("""{"iss":"refresh-2"}""")))
        assertNull(VitroCardContext.tokenSignIn("not-a-jwt"))
        assertNull(VitroCardContext.tokenSignIn(jwt("""{"sub":"x"}""")))
    }

    @Test
    fun aToggleHaTurnsDownIsUndoneUnlessANewerStateArrived() {
        val store = EntityStore()
        store.putLocal(dev.glassworks.engine.vitro.data.EntityState("switch.locked_out", "off", emptyMap()))
        val answers = ArrayList<(Boolean) -> Unit>()
        val base = context(store)
        val ctx = VitroCardContext(
            context = activity, haBase = base.haBase, store = store, theme = base.theme, resources = emptyList(),
            accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            callServiceThen = { _, _, _, _, done -> answers += done },
        )
        ctx.toggleEntity("switch.locked_out")
        assertEquals("on", store["switch.locked_out"]!!.state) // shown at once
        answers.removeAt(0)(false) // a read-only user: HA refuses, and sends no event for an unchanged switch
        ShadowLooper.idleMainLooper()
        assertEquals("off", store["switch.locked_out"]!!.state)

        ctx.toggleEntity("switch.locked_out")
        // HA's own state arrives first (another client switched it): that one stays when the refusal comes.
        val fromHa = dev.glassworks.engine.vitro.data.EntityState("switch.locked_out", "on", mapOf("by" to "other"))
        store.putLocal(fromHa)
        answers.removeAt(0)(false)
        ShadowLooper.idleMainLooper()
        assertTrue(store["switch.locked_out"] === fromHa)

        ctx.toggleEntity("switch.locked_out")
        answers.removeAt(0)(true)
        ShadowLooper.idleMainLooper()
        assertEquals("off", store["switch.locked_out"]!!.state)
        // HA reports the switch off: that is what later writes go back to (an accepted write HA never reports isn't).
        store.putLocal(dev.glassworks.engine.vitro.data.EntityState("switch.locked_out", "off", mapOf("by" to "ha")))

        // Two overlapping writes, both refused: back to the state HA confirmed, not the first write's "on".
        ctx.toggleEntity("switch.locked_out") // on
        ctx.toggleEntity("switch.locked_out") // off again, before HA answers the first
        answers.removeAt(0)(false)
        ShadowLooper.idleMainLooper()
        answers.removeAt(0)(false)
        ShadowLooper.idleMainLooper()
        assertEquals("off", store["switch.locked_out"]!!.state)
        // HA reports a newer state while a write is out; the next write, refused, goes back to HA's report.
        ctx.toggleEntity("switch.locked_out") // on, pending
        val reported = dev.glassworks.engine.vitro.data.EntityState("switch.locked_out", "on", mapOf("from" to "ha"))
        store.putLocal(reported)
        ctx.toggleEntity("switch.locked_out") // off, pending
        answers.removeAt(0)(true) // the first was accepted, but HA's report is newer than it
        ShadowLooper.idleMainLooper()
        answers.removeAt(0)(false)
        ShadowLooper.idleMainLooper()
        assertTrue(store["switch.locked_out"] === reported)
        store.putLocal(dev.glassworks.engine.vitro.data.EntityState("switch.locked_out", "off", emptyMap()))

        // The first accepted, the second refused: back to what HA delivered, never to a write HA hasn't confirmed.
        // HA's own state for the accepted one, if the switch took it, follows as an event.
        ctx.toggleEntity("switch.locked_out") // on
        ctx.toggleEntity("switch.locked_out") // off
        answers.removeAt(0)(true)
        ShadowLooper.idleMainLooper()
        answers.removeAt(0)(false)
        ShadowLooper.idleMainLooper()
        assertEquals("off", store["switch.locked_out"]!!.state)
    }

    private fun ViewGroup.all(): List<View> {
        val out = ArrayList<View>()
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            out += c
            if (c is ViewGroup) out += c.all()
        }
        return out
    }

    private fun View.byDescription(text: String): View {
        val out = ArrayList<View>()
        findViewsWithText(out, text, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        return out.firstOrNull { it.contentDescription?.toString() == text }
            ?: throw AssertionError("no view described '$text'")
    }

    // ---- Markdown blocks ----

    // ---- Markdown inline ----

    private inline fun <reified T : Any> Spanned.spansOf(): List<T> =
        getSpans(0, length, T::class.java).sortedBy { getSpanStart(it) }

    private fun Spanned.covered(span: Any): String = subSequence(getSpanStart(span), getSpanEnd(span)).toString()

    // ---- Markdown card ----

    // ---- Mushroom template card ----

    @Test
    fun mushroomTemplateRendersTemplatedColorBadgeAndLayout() {
        val store = EntityStore()
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        val templates = Templates()
        val tile = TileCardView(
            context(store, templates = templates),
            card(
                """{"type": "custom:mushroom-template-card", "entity": "light.desk",
                   "primary": "Desk", "secondary": "{{ states(entity) }} for a while, and a long tail of words",
                   "icon": "mdi:lightbulb", "icon_color": "{{ 'amber' if is_state('light.desk', 'on') else 'disabled' }}",
                   "badge_icon": "mdi:lock", "badge_color": "red",
                   "layout": "vertical", "multiline_secondary": true}""",
            ),
        )
        assertNotNull(tile.mushroom)
        val m = tile.mushroom!!
        assertEquals(LinearLayout.VERTICAL, m.row.orientation)
        assertEquals("Desk", m.primary.text.toString())
        assertEquals(Int.MAX_VALUE, m.secondary.maxLines)
        assertEquals(View.VISIBLE, m.badge.visibility)
        assertEquals(0xFFF44336.toInt(), m.badgeColor)

        // `entity` is handed to HA's render_template as a variable.
        assertTrue(templates.live.keys.any { it.startsWith("{% set entity = 'light.desk' %}") && "states(entity)" in it })
        templates.push("is_state", "amber")
        assertEquals(0xFFFFC107.toInt(), m.iconColor)
        assertEquals(0xFFFFC107.toInt(), m.icon.tintColor)
        templates.push("states(entity)", "on for a while")
        assertEquals("on for a while", m.secondary.text.toString())
        templates.push("is_state", "disabled")
        // HA's `var(--disabled-color)`, the dark theme's (#bdbdbd only in light mode, #1048).
        assertEquals(0xFF464646.toInt(), m.iconColor)
        // The one name Mushroom's list has and HA's doesn't: a tile's `color: disabled-text` is no color there.
        templates.push("is_state", "disabled-text")
        assertEquals(context(store).theme.disabledTextColor, m.iconColor)
        assertNull(HaStateColor.cssColor(context(store), "disabled-text"))
    }

    @Test
    fun mushroomTemplateDefaultsToAHorizontalSingleLineWithoutBadge() {
        val tile = TileCardView(
            context(EntityStore()),
            card("""{"type": "custom:mushroom-template-card", "primary": "Hello", "secondary": "World", "icon_color": "#123456"}"""),
        )
        val m = tile.mushroom!!
        assertEquals(LinearLayout.HORIZONTAL, m.row.orientation)
        assertEquals(1, m.secondary.maxLines)
        assertEquals(View.GONE, m.badge.visibility)
        assertEquals(0xFF123456.toInt(), m.iconColor)
    }

    // ---- Mushroom chips ----

    @Test
    fun templateChipsRenderLiveAndNeverShowRawJinja() {
        val store = EntityStore()
        val templates = Templates()
        val chips = MushroomChipsCardView(
            context(store, templates = templates),
            card(
                """{"type": "custom:mushroom-chips-card", "chips": [
                     {"type": "template", "content": "{{ states('sensor.outside') }} °C", "icon": "{{ 'mdi:fire' }}",
                      "icon_color": "{{ 'red' }}"}
                   ]}""",
            ),
        )
        assertFalse(chips.all().filterIsInstance<TextView>().any { "{{" in it.text || "{%" in it.text })
        templates.push("sensor.outside", "12 °C")
        assertEquals(listOf("12 °C"), chips.all().filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() })
        templates.push("'red'", "red")
        val icon = chips.all().filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().single()
        assertEquals(0xFFF44336.toInt(), icon.tintColor)
    }

    @Test
    fun conditionalChipsFollowStateAndChipVisibilityIsIgnored() {
        val store = EntityStore()
        store.putLocal(EntityState("input_boolean.guest", "off", emptyMap()))
        store.putLocal(EntityState("binary_sensor.door", "off", emptyMap()))
        store.putLocal(EntityState("light.hall", "on", mapOf("friendly_name" to "Hall")))
        val chips = MushroomChipsCardView(
            context(store),
            card(
                """{"type": "custom:mushroom-chips-card", "chips": [
                     {"type": "conditional", "conditions": [{"entity": "input_boolean.guest", "state": "on"}],
                      "chip": {"type": "action", "icon": "mdi:account"}},
                     {"type": "entity", "entity": "light.hall",
                      "visibility": [{"condition": "state", "entity": "binary_sensor.door", "state_not": "off"}]}
                   ]}""",
            ),
        )
        val (guestChip, hallChip) = (0 until chips.childCount).map { chips.getChildAt(it) }
        assertEquals(View.GONE, guestChip.visibility)
        // Mushroom ignores a chip's own `visibility`: only `conditional` chips come and go.
        assertEquals(View.VISIBLE, hallChip.visibility)

        store.putLocal(EntityState("input_boolean.guest", "on", emptyMap()))
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, guestChip.visibility)

        store.putLocal(EntityState("binary_sensor.door", "on", emptyMap()))
        store.putLocal(EntityState("input_boolean.guest", "off", emptyMap()))
        ShadowLooper.idleMainLooper()
        assertEquals(View.GONE, guestChip.visibility)
        assertEquals(View.VISIBLE, hallChip.visibility)
    }

    @Test
    fun aNullChipEntityDoesNotSupplyTheAccessibleName() {
        val chips = MushroomChipsCardView(
            context(EntityStore()),
            card("""{"type": "custom:mushroom-chips-card", "chips": [{"type": "action", "entity": null, "name": "Lights"}]}"""),
        )
        assertEquals("Lights", chips.getChildAt(0).contentDescription)
    }

    @Test
    fun entityChipsWithoutAnEntityDrawNothingButKeepTheirGap() {
        checkEmptyChips("")
        checkEmptyChips(""", "entity": null""")
    }

    private fun checkEmptyChips(entityField: String) {
        // Mushroom's entity, weather, light and alarm chips return `nothing` before they read an entity: an empty flex
        // item, so the row's gap still falls before the next chip (s-chip-entity-entity-unset, -weather-entity-unset).
        for (type in listOf("entity", "weather", "light", "alarm-control-panel")) {
            val chips = MushroomChipsCardView(
                context(EntityStore()),
                card("""{"type": "custom:mushroom-chips-card", "chips": [{"type": "$type"$entityField}, {"type": "action"}]}"""),
            )
            val dp = activity.resources.displayMetrics.density
            chips.measure(View.MeasureSpec.makeMeasureSpec((400 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            chips.layout(0, 0, chips.measuredWidth, chips.measuredHeight)
            val (empty, action) = (0 until chips.childCount).map { chips.getChildAt(it) }
            assertEquals(type, View.INVISIBLE, empty.visibility)
            assertEquals(type, 0, empty.width)
            assertEquals(type, 0, empty.height)
            assertTrue(type, (empty as ViewGroup).all().filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().none { it.icon == "mdi:home" })
            // The action chip starts one gap (--chip-spacing, 8 px) past the empty one.
            assertEquals(type, chips.paddingLeft + 8 * dp, action.left.toFloat(), 1f)
            assertEquals(type, View.VISIBLE, action.visibility)
        }
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aNarrowPictureGlanceShowsItsTitlesFirstLetterAndASensorIconIsOn() {
        // The card asks for its picture: the test waits for that load before it ends (awaitImageLoads).
        val pendingBefore = dev.glassworks.engine.vitro.ui.VitroCardContext.pendingImageLoads.get()
        val store = EntityStore()
        store.putLocal(EntityState("binary_sensor.door", "off", mapOf("device_class" to "door", "friendly_name" to "Door")))
        store.putLocal(EntityState("binary_sensor.motion", "on", mapOf("device_class" to "motion", "friendly_name" to "Hall")))
        store.putLocal(EntityState("sensor.temperature", "21.42", mapOf("device_class" to "temperature", "unit_of_measurement" to "°C", "friendly_name" to "Room")))
        val glance = dev.glassworks.engine.vitro.cards.PictureCardView(context(store), card(
            """{"type": "picture-glance", "title": "Front door", "image": "/local/porch.png",
               "entities": ["binary_sensor.door", "binary_sensor.motion", "sensor.temperature"]}""",
        ))
        ShadowLooper.idleMainLooper()
        val dp = activity.resources.displayMetrics.density
        glance.measure(View.MeasureSpec.makeMeasureSpec((150 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        glance.layout(0, 0, glance.measuredWidth, glance.measuredHeight)
        // HA's `stateActive`: a sensor's value is on (white), an `off` door isn't (#a9a9a9), a motion that is, white.
        val tints = glance.all().filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().map { it.tintColor }
        assertEquals(listOf(0xFFA9A9A9.toInt(), android.graphics.Color.WHITE, android.graphics.Color.WHITE), tints)
        // The title's box (4 px here) is narrower than "F…": GeckoView draws the first letters clipped at the box, never
        // the lone "…" Android's ellipsis leaves (on the device, "F").
        val title = glance.all().filterIsInstance<dev.glassworks.engine.vitro.ui.GeckoCutText>().single { it.text.toString() == "Front door" }
        val shown = (title.transformationMethod?.getTransformation(title.text, title) ?: title.text).toString()
        assertEquals("Front door", shown)
        assertTrue(title.layout.getEllipsisCount(0) == 0)
        assertTrue("${title.width}", title.width < title.paint.measureText("F…"))
        awaitImageLoads(pendingBefore)
    }

    @Test
    fun chipVariablesFromCardModSizeColorAndJustifyTheChips() {
        val chips = MushroomChipsCardView(
            context(EntityStore()),
            card(
                """{"type": "custom:mushroom-chips-card", "alignment": "justify", "chips": [
                     {"type": "template", "icon": "mdi:home", "content": "Good"},
                     {"type": "template", "icon": "mdi:home", "content": "Chat"}],
                   "card_mod": {"style": "ha-card { padding: 4px 0 0 8px; --chip-height: 32px; --chip-border-radius: 99px; --chip-background: rgba(52,211,153,0.16); --primary-text-color: #34d399; }"}}""",
            ),
        )
        val dp = activity.resources.displayMetrics.density
        chips.measure(View.MeasureSpec.makeMeasureSpec((400 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        chips.layout(0, 0, chips.measuredWidth, chips.measuredHeight)
        assertEquals((8 * dp).toInt(), chips.paddingLeft)
        assertEquals((4 * dp).toInt(), chips.paddingTop)
        val first = chips.getChildAt(0) as LinearLayout
        val border = (1 * dp).toInt().coerceAtLeast(1)
        // content-box: the 1 px border sits outside --chip-height.
        assertEquals((32 * dp).toInt() + 2 * border, first.minimumHeight)
        assertEquals(0x2934D399, (first.background as android.graphics.drawable.GradientDrawable).color!!.defaultColor)
        val label = first.all().filterIsInstance<TextView>().single()
        assertEquals(9.6f * dp, label.textSize, 0.5f)
        assertEquals(0xFF34D399.toInt(), label.currentTextColor)
        // justify-content: space-between puts the last chip against the end.
        val second = chips.getChildAt(1)
        assertEquals(chips.width - chips.paddingRight, second.right)
        assertEquals(chips.paddingLeft, first.left)
    }

    @Test
    fun chipVariablesResolveThroughTheCardAndItsParents() {
        val ctx = context(EntityStore())
        ctx.cardVars = mapOf("pill" to "#ff0000")
        val chips = MushroomChipsCardView(
            ctx,
            card(
                """{"type": "custom:mushroom-chips-card", "chips": [{"type": "template", "content": "A"}],
                   "card_mod": {"style": "ha-card { --chip-background: var(--pill); --tint: #00ff00; --primary-text-color: var(--tint); }"}}""",
            ),
        )
        val chip = chips.getChildAt(0) as LinearLayout
        assertEquals(0xFFFF0000.toInt(), (chip.background as android.graphics.drawable.GradientDrawable).color!!.defaultColor)
        assertEquals(0xFF00FF00.toInt(), chip.all().filterIsInstance<TextView>().single().currentTextColor)
    }

    @Test
    fun inlineFeaturesShowTheFirstConfiguredOne() {
        val store = EntityStore()
        store.putLocal(EntityState("light.desk", "on", mapOf("brightness" to 128)))
        val t = TileCardView(context(store), card(
            """{"type": "tile", "entity": "light.desk", "features_position": "inline",
               "features": [{"type": "toggle"}, {"type": "light-brightness"}]}""",
        ))
        // The toggle comes first in the config, so it's the one beside the info; the brightness goes below it.
        assertNotNull(t.all().firstOrNull { it.tag == "tile-feature:toggle" })
        assertNotNull(t.all().firstOrNull { it.contentDescription == "Toggle" })
        assertEquals(1, t.all().count { it is dev.glassworks.engine.vitro.cards.HaHorizontalSliderView })
        assertEquals(2, dev.glassworks.engine.vitro.ui.HaGridSize.of(card(
            """{"type": "tile", "entity": "light.desk", "features_position": "inline",
               "features": [{"type": "toggle"}, {"type": "light-brightness"}]}""",
        )).rows)
        // Three below share two rows, two columns each.
        assertEquals(3, dev.glassworks.engine.vitro.ui.HaGridSize.of(card(
            """{"type": "tile", "entity": "light.desk", "features_position": "inline",
               "features": [{"type": "toggle"}, {"type": "light-brightness"}, {"type": "light-color-temp"}, {"type": "toggle"}]}""",
        )).rows)
    }

    @Test
    fun thermostatShowsModesOnlyAsAFeatureAndStepsOnlyWithATarget() {
        val store = EntityStore()
        store.putLocal(EntityState("climate.ac", "off", mapOf("hvac_modes" to listOf("off", "heat"), "current_temperature" to 17.5)))
        val plain = dev.glassworks.engine.vitro.cards.ThermostatCardView(context(store), card("""{"type": "thermostat", "entity": "climate.ac"}"""))
        // HA's card has no mode bar unless the climate-hvac-modes feature is configured, and no − / + without a target.
        assertTrue(plain.all().none { it.contentDescription == "heat" })
        val raise = plain.all().single { it.contentDescription == "Increase temperature" }
        assertEquals(View.GONE, (raise.parent as View).visibility)
        val withModes = dev.glassworks.engine.vitro.cards.ThermostatCardView(context(store), card(
            """{"type": "thermostat", "entity": "climate.ac", "features": [{"type": "climate-hvac-modes"}]}""",
        ))
        assertTrue(withModes.all().any { it.contentDescription == "heat" })
    }

    @Test
    fun buttonIconIsFortyPercentWideAndAtMostEightyPercentOfTheContentHeight() {
        val store = EntityStore()
        store.putLocal(EntityState("light.cactus", "off", mapOf("friendly_name" to "Cactus")))
        val dp = activity.resources.displayMetrics.density
        fun iconSize(w: Int, h: Int?): Int {
            val b = dev.glassworks.engine.vitro.cards.ButtonCardView(context(store), card("""{"type": "button", "entity": "light.cactus", "show_state": true}"""))
            val hs = h?.let { View.MeasureSpec.makeMeasureSpec((it * dp).toInt(), View.MeasureSpec.EXACTLY) } ?: View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            b.measure(View.MeasureSpec.makeMeasureSpec((w * dp).toInt(), View.MeasureSpec.EXACTLY), hs)
            // The icon's view spans the column and draws its square glyph centered: the glyph is as tall as the view.
            return (b.all().filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().single().measuredHeight / dp).toInt()
        }
        // HA: 246 x 120 gives a 78.7 px icon (80% of the content height); 165 wide with free height gives 65.3 (40%).
        assertEquals(78f, iconSize(246, 120).toFloat(), 2f)
        assertEquals(65f, iconSize(165, null).toFloat(), 2f)
    }

    // ---- Tile features ----

    private fun tile(store: EntityStore, calls: MutableList<Call>, entity: String, feature: String) =
        TileCardView(context(store, calls), card("""{"type": "tile", "entity": "$entity", "features": [$feature]}"""))

    @Test
    fun toggleFeatureTurnsOnAndOff() {
        val store = EntityStore()
        store.putLocal(EntityState("light.desk", "off", emptyMap()))
        val calls = ArrayList<Call>()
        val light = tile(store, calls, "light.desk", """{"type": "toggle"}""")
        val sw = light.byDescription("Toggle")
        val infoOff = android.view.accessibility.AccessibilityNodeInfo.obtain()
        sw.onInitializeAccessibilityNodeInfo(infoOff)
        assertFalse(infoOff.isChecked)
        sw.performClick()
        assertEquals("light.turn_on light.desk", calls.last().toString())
        val infoOn = android.view.accessibility.AccessibilityNodeInfo.obtain()
        sw.onInitializeAccessibilityNodeInfo(infoOn)
        assertTrue(infoOn.isChecked)
        sw.performClick()
        assertEquals("light.turn_off light.desk", calls.last().toString())

        // assumed_state shows explicit Turn off and Turn on buttons.
        calls.clear()
        store.putLocal(EntityState("light.desk", "off", mapOf("assumed_state" to true)))
        ShadowLooper.idleMainLooper()
        light.byDescription("Turn on").performClick()
        assertEquals("light.turn_on light.desk", calls.last().toString())
        light.byDescription("Turn off").performClick()
        assertEquals("light.turn_off light.desk", calls.last().toString())
    }

    @Test
    fun mediaPlaybackFeatureDrivesThePlayer() {
        // PAUSE, PREVIOUS_TRACK, NEXT_TRACK, TURN_ON, TURN_OFF and PLAY. Three controls: none dropped however narrow.
        val features = 1 or 16 or 32 or 128 or 256 or 16384
        val store = EntityStore()
        store.putLocal(EntityState("media_player.den", "playing", mapOf("supported_features" to features)))
        val calls = ArrayList<Call>()
        val three = """{"type": "media-player-playback", "controls": ["media_previous_track", "media_play_pause", "media_next_track"]}"""
        val t = tile(store, calls, "media_player.den", three)
        t.byDescription("Previous track").performClick()
        t.byDescription("Pause").performClick() // playing, and it can pause
        t.byDescription("Next track").performClick()
        assertEquals(listOf("media_previous_track", "media_pause", "media_next_track"), calls.map { it.service })
        assertTrue(calls.all { it.domain == "media_player" && it.data?.optString("entity_id") == "media_player.den" })

        // Off: play and the track buttons are disabled and send nothing.
        store.putLocal(EntityState("media_player.den", "off", mapOf("supported_features" to features)))
        ShadowLooper.idleMainLooper()
        val before = calls.size
        t.byDescription("Play").performClick()
        t.byDescription("Next track").performClick()
        assertEquals(before, calls.size)

        // HA's defaults (power, previous, play/pause, next). The power button turns the player on.
        val defaults = tile(store, calls, "media_player.den", """{"type": "media-player-playback"}""")
        assertEquals(listOf("Turn on", "Previous track", "Play", "Next track"), playbackLabels(defaults).map { it.first })
        defaults.byDescription("Turn on").performClick()
        assertEquals("media_player.turn_on media_player.den", calls.last().toString())

        // The card's own controls, those the player supports, and none it can't use with hide_disabled_controls.
        val own = tile(store, calls, "media_player.den",
            """{"type": "media-player-playback", "controls": ["media_stop", "media_play", "shuffle"], "hide_disabled_controls": true}""")
        val described = ArrayList<View>()
        own.findViewsWithText(described, "Play", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        assertTrue("a player that's off can't play: hidden", described.isEmpty())
        own.findViewsWithText(described, "Stop", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        assertTrue("no STOP support: left out", described.isEmpty())

        // HA draws the feature for any media player: one that supports none of the controls keeps an empty group.
        store.putLocal(EntityState("media_player.bare", "playing", emptyMap()))
        val bare = tile(store, calls, "media_player.bare", """{"type": "media-player-playback"}""").all()
            .single { it.tag?.toString()?.endsWith("media-player-playback") == true } as ViewGroup
        assertEquals(View.VISIBLE, bare.visibility)
        assertEquals(0, bare.childCount)
    }

    /** The playback feature's buttons, in order: each one's name and whether it's enabled. */
    private fun playbackLabels(t: ViewGroup): List<Pair<String, Boolean>> {
        val group = t.all().single { it.tag?.toString()?.endsWith("media-player-playback") == true } as ViewGroup
        return (0 until group.childCount).map { group.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
            .map { it.contentDescription.toString() to it.isEnabled }
    }

    private fun layOut(v: View, width: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    @Test
    fun playbackGoesByItsRowsWidthWheneverItChanges() {
        // hui-media-player-playback-card-feature drops previous and next under 200 px. HA reads the width once, 0 px while
        // a dashboard loads on a panel, and then has a wide tile without them (#4287). Here the row's own width counts.
        val features = 152511
        val all = listOf("Turn off", "Previous track", "Pause", "Next track")
        val few = listOf("Turn off", "Pause")
        val store = EntityStore()
        store.putLocal(EntityState("media_player.den", "playing", mapOf("supported_features" to features)))
        val t = tile(store, ArrayList(), "media_player.den", """{"type": "media-player-playback"}""")
        val dp = t.resources.displayMetrics.density
        // A tile's features sit 12 px in from both its edges: 224 px has a 200 px row.
        fun at(css: Int): List<String> {
            layOut(t, Math.round(css * dp))
            // Nothing waits for another layout: the frame this one is for has these buttons.
            assertTrue("$css px: laid out", t.all().none { it.visibility == View.VISIBLE && it.isLayoutRequested })
            return playbackLabels(t).map { it.first }
        }
        assertEquals("built and laid out wide", all, at(498))
        assertEquals("a narrower column", few, at(223))
        assertEquals("200 px is enough", all, at(224))
        assertEquals(few, at(150))
        store.putLocal(EntityState("media_player.den", "paused", mapOf("supported_features" to features)))
        ShadowLooper.idleMainLooper()
        assertEquals("an update keeps to the width", listOf("Turn off", "Play"), playbackLabels(t).map { it.first })
        assertEquals("wide again", listOf("Turn off", "Previous track", "Play", "Next track"), at(498))

        // Built narrow, or before there's any room at all, and wide only later.
        for (first in listOf(0, 100)) {
            val late = tile(store, ArrayList(), "media_player.den", """{"type": "media-player-playback"}""")
            layOut(late, Math.round(first * dp))
            layOut(late, Math.round(498 * dp))
            assertEquals("$first px first", 4, playbackLabels(late).size)
        }

        // Three buttons stay however narrow.
        val three = tile(store, ArrayList(), "media_player.den",
            """{"type": "media-player-playback", "controls": ["media_previous_track", "media_play_pause", "media_next_track"]}""")
        layOut(three, Math.round(150 * dp))
        assertEquals(3, playbackLabels(three).size)
    }

    @Test
    fun aTapOnAPlaybackButtonThatGoesAwayDoesNothing() {
        val features = 152511
        val store = EntityStore()
        store.putLocal(EntityState("media_player.den", "playing", mapOf("supported_features" to features)))
        val calls = ArrayList<Call>()
        val t = tile(store, calls, "media_player.den", """{"type": "media-player-playback"}""")
        val dp = t.resources.displayMetrics.density
        layOut(t, Math.round(498 * dp))
        // The second of four, previous, where the second of two is pause.
        val previous = t.byDescription("Previous track")
        layOut(t, Math.round(150 * dp))
        assertNull("it's gone", previous.parent)
        previous.performClick()
        assertTrue("and pauses nothing: $calls", calls.isEmpty())
        t.byDescription("Pause").performClick()
        assertEquals(listOf("media_pause"), calls.map { it.service })

        // A finger down on it as the row gets narrower: lifting it does nothing either.
        layOut(t, Math.round(498 * dp))
        calls.clear()
        val group = t.all().single { it.tag?.toString()?.endsWith("media-player-playback") == true } as ViewGroup
        val button = t.byDescription("Previous track")
        val at = android.os.SystemClock.uptimeMillis()
        fun send(action: Int) = android.view.MotionEvent.obtain(at, at, action, button.left + button.width / 2f, button.height / 2f, 0).let { group.dispatchTouchEvent(it); it.recycle() }
        send(android.view.MotionEvent.ACTION_DOWN)
        layOut(t, Math.round(150 * dp))
        send(android.view.MotionEvent.ACTION_UP)
        ShadowLooper.idleMainLooper()
        assertTrue("$calls", calls.isEmpty())
    }

    @Test
    fun playbackAddedWhereTheNotFoundWarningStoodTakesTheCardsWidth() {
        // The device run's t-feature-media-player-playback-removed-to-added: HA has answered and has no such player, so
        // the tile shows hui-warning and its feature column stays GONE, never laid out. The player appears in the laid-
        // out card: HA renders the feature then and measures the card's real width, so all four buttons show.
        val features = 152511
        val store = EntityStore()
        store.markSnapshot(emptySet())
        val card = tile(store, ArrayList(), "media_player.attic", """{"type": "media-player-playback"}""")
        layOut(card, 498 * 2)
        assertTrue("the warning stands in for the tile", card.missingWarning != null)
        store.putLocal(EntityState("media_player.attic", "playing", mapOf("supported_features" to features)))
        ShadowLooper.idleMainLooper()
        assertEquals(null, card.missingWarning)
        assertEquals(listOf("Turn off", "Previous track", "Pause", "Next track"), playbackLabels(card).map { it.first })

        // At 150 px the card is narrow however it got there: previous and next go.
        val small = EntityStore().also { it.markSnapshot(emptySet()) }
        val narrow = tile(small, ArrayList(), "media_player.attic", """{"type": "media-player-playback"}""")
        layOut(narrow, (150 * narrow.resources.displayMetrics.density).toInt())
        small.putLocal(EntityState("media_player.attic", "playing", mapOf("supported_features" to features)))
        ShadowLooper.idleMainLooper()
        layOut(narrow, (150 * narrow.resources.displayMetrics.density).toInt())
        assertEquals(listOf("Turn off", "Pause"), playbackLabels(narrow).map { it.first })
    }

    @Test
    fun playbackMeasuresAgainAfterTheNotFoundWarning() {
        // hui-tile-card renders hui-warning alone while its player is gone: the feature has the card's width when it's back.
        val features = 152511
        val playing = EntityState("media_player.den", "playing", mapOf("supported_features" to features))
        val removed = JSONObject().put("r", org.json.JSONArray(listOf("media_player.den")))
        val all = listOf("Turn off", "Previous track", "Pause", "Next track")
        val store = EntityStore().also { it.markSnapshot(emptySet()) }
        store.putLocal(playing)
        val built = tile(store, ArrayList(), "media_player.den", """{"type": "media-player-playback"}""")
        layOut(built, 498 * 2)
        assertEquals(all, playbackLabels(built).map { it.first })
        store.applyCompressedEvent(removed)
        ShadowLooper.idleMainLooper()
        assertNotNull("the warning stands in for the tile", built.missingWarning)
        layOut(built, 498 * 2)
        store.putLocal(playing)
        ShadowLooper.idleMainLooper()
        assertNull(built.missingWarning)
        assertEquals(all, playbackLabels(built).map { it.first })

        // The other way: added wide, then gone and back in a card now under 224 px.
        val other = EntityStore().also { it.markSnapshot(emptySet()) }
        val card = tile(other, ArrayList(), "media_player.den", """{"type": "media-player-playback"}""")
        layOut(card, 498 * 2)
        other.putLocal(playing)
        ShadowLooper.idleMainLooper()
        assertEquals(all, playbackLabels(card).map { it.first })
        other.applyCompressedEvent(removed)
        ShadowLooper.idleMainLooper()
        assertNotNull(card.missingWarning)
        layOut(card, (200 * card.resources.displayMetrics.density).toInt())
        other.putLocal(playing)
        ShadowLooper.idleMainLooper()
        layOut(card, (200 * card.resources.displayMetrics.density).toInt())
        assertEquals(listOf("Turn off", "Pause"), playbackLabels(card).map { it.first })
    }

    @Test
    fun inlinePlaybackMeasuresItsSlot() {
        // `features_position: inline` (native on Mushroom's template card; a tile with it falls back to HA's frontend):
        // the feature sits beside the content, in calc(50% - 16px) less its 12 px end padding, and its width is
        // that. A player that appears in a 400 px card: a 172 px feature, narrow, where the card's content
        // box (376) would be wide.
        val features = 152511
        fun template(store: EntityStore, position: String) = TileCardView(context(store), card(
            """{"type": "custom:mushroom-template-card", "entity": "media_player.den", "primary": "Den",
                "features_position": "$position", "features": [{"type": "media-player-playback"}]}"""))
        for ((position, expected) in listOf("inline" to listOf("Turn off", "Pause"),
            "bottom" to listOf("Turn off", "Previous track", "Pause", "Next track"))) {
            val store = EntityStore()
            val t = template(store, position)
            layOut(t, (400 * t.resources.displayMetrics.density).toInt())
            store.putLocal(EntityState("media_player.den", "playing", mapOf("supported_features" to features)))
            ShadowLooper.idleMainLooper()
            layOut(t, (400 * t.resources.displayMetrics.density).toInt())
            assertEquals(position, expected, playbackLabels(t).map { it.first })
        }
    }

    @Test
    fun playbackTransitionsEndAsAFreshBuild() {
        // The device run's three playback transitions: updated in place, the feature shows what a card built straight
        // into the new state shows (the buttons, their order and which are enabled).
        val features = 152511
        val playing = EntityState("media_player.den", "playing", mapOf("supported_features" to features, "volume_level" to 0.31))
        val paused = EntityState("media_player.den", "paused", mapOf("supported_features" to features, "volume_level" to 0.31))
        val unavailable = EntityState("media_player.den", "unavailable", mapOf("supported_features" to features))
        for ((from, to) in listOf(playing to unavailable, playing to paused, unavailable to playing)) {
            val store = EntityStore().also { it.putLocal(from) }
            val updated = tile(store, ArrayList(), "media_player.den", """{"type": "media-player-playback"}""")
            layOut(updated, 498 * 2)
            store.putLocal(to)
            ShadowLooper.idleMainLooper()
            val fresh = tile(EntityStore().also { it.putLocal(to) }, ArrayList(), "media_player.den", """{"type": "media-player-playback"}""")
            layOut(fresh, 498 * 2)
            assertEquals("${from.state} -> ${to.state}", playbackLabels(fresh), playbackLabels(updated))
            assertEquals("${from.state} -> ${to.state}", 4, playbackLabels(updated).size)
        }
    }

    @Test
    fun coverPositionFeatureSendsThePositionWhereTheBarIsDropped() {
        // SET_POSITION (4) with open and close. HA's slider is inverted: its bar, from the left, is the part still covered.
        val store = EntityStore()
        store.putLocal(EntityState("cover.blind", "open", mapOf("current_position" to 40, "supported_features" to 15)))
        val calls = ArrayList<Call>()
        val t = tile(store, calls, "cover.blind", """{"type": "cover-position"}""")
        t.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        t.layout(0, 0, t.measuredWidth, t.measuredHeight)
        val slider = t.all().single { it.tag?.toString()?.endsWith("cover-position") == true }
        assertTrue(slider.width > 0)
        fun touch(action: Int, x: Float) {
            val now = android.os.SystemClock.uptimeMillis()
            val e = android.view.MotionEvent.obtain(now, now, action, x, slider.height / 2f, 0)
            slider.dispatchTouchEvent(e)
            e.recycle()
        }
        touch(android.view.MotionEvent.ACTION_DOWN, slider.width * 0.3f)
        touch(android.view.MotionEvent.ACTION_UP, slider.width * 0.3f)
        assertEquals("cover.set_cover_position cover.blind", calls.last().toString())
        assertEquals(70, calls.last().data!!.getInt("position"))

        // A cover that can't set its position has no slider.
        store.putLocal(EntityState("cover.garage", "open", mapOf("supported_features" to 3)))
        val garage = tile(store, calls, "cover.garage", """{"type": "cover-position"}""").all()
            .single { it.tag?.toString()?.endsWith("cover-position") == true }
        assertEquals(View.GONE, garage.visibility)
    }

    @Test
    fun numericInputStepsWithinLimits() {
        val store = EntityStore()
        store.putLocal(EntityState("input_number.volume", "9", mapOf("min" to 0, "max" to 10, "step" to 1, "unit_of_measurement" to "dB")))
        store.putLocal(EntityState("counter.cups", "3", mapOf("step" to 1)))
        val calls = ArrayList<Call>()
        val (minus, plus) = listOf("decrement", "increment").map { dev.glassworks.engine.vitro.data.HaText.ui("ui.components.number-buttons.$it") }
        val t = tile(store, calls, "input_number.volume", """{"type": "numeric-input", "style": "buttons"}""")
        assertTrue(t.all().filterIsInstance<TextView>().any { it.text.toString() == "9\u00A0dB" })
        t.byDescription(plus).performClick()
        assertEquals("input_number.set_value input_number.volume", calls.last().toString())
        // getDouble, not getLong: 10.9 must not pass as 10.
        assertEquals(10.0, calls.last().data!!.getDouble("value"), 0.0)
        val before = calls.size
        t.byDescription(plus).performClick() // already at max: nothing, or the max again
        assertTrue(calls.drop(before).all { it.data!!.getDouble("value") == 10.0 })
        t.byDescription(minus).performClick()
        assertEquals(9.0, calls.last().data!!.getDouble("value"), 0.0)

        // hui-numeric-input-card-feature only supports input_number and number (counters use counter-actions).
        val counter = tile(store, calls, "counter.cups", """{"type": "numeric-input", "style": "buttons"}""")
        val counterFeature = counter.all().single { it.tag?.toString()?.endsWith("numeric-input") == true }
        assertEquals(View.GONE, counterFeature.visibility)
    }

    @Test
    fun brightnessFeatureFollowsHa() {
        // HA's 1..100 brightness_pct slider: brightness 13 is 5 %, (5 - 1) / 99 of the way; 1 is the floor.
        assertEquals(4f / 99f, dev.glassworks.engine.vitro.cards.brightnessFraction(13), 1e-6f)
        assertEquals(0f, dev.glassworks.engine.vitro.cards.brightnessFraction(1), 1e-6f)
        assertEquals(1f, dev.glassworks.engine.vitro.cards.brightnessFraction(255), 1e-6f)
        // A light that can only switch has no brightness feature, as in HA.
        val store = EntityStore()
        store.putLocal(EntityState("light.plain", "off", mapOf("supported_color_modes" to listOf("onoff"))))
        store.putLocal(EntityState("light.dim", "on", mapOf("supported_color_modes" to listOf("brightness"), "brightness" to 13)))
        fun feature(id: String) = tile(store, ArrayList(), id, """{"type": "light-brightness"}""").all()
            .single { it.tag?.toString()?.endsWith("light-brightness") == true }
        assertEquals(View.GONE, feature("light.plain").visibility)
        assertEquals(View.VISIBLE, feature("light.dim").visibility)
    }

    @Test
    fun weatherChipFollowsMushroom() {
        val fog = EntityState("weather.home", "fog", mapOf("temperature" to 8.7, "temperature_unit" to "°C"))
        // Conditions first, then the temperature, each only when asked for, joined by Mushroom's " ⸱ ".
        assertEquals("Fog \u2E31 8.7 °C", dev.glassworks.engine.vitro.cards.weatherChipLabel(JSONObject("""{"show_conditions": true, "show_temperature": true}"""), fog))
        assertEquals("8.7 °C", dev.glassworks.engine.vitro.cards.weatherChipLabel(JSONObject("""{"show_temperature": true}"""), fog))
        assertEquals("", dev.glassworks.engine.vitro.cards.weatherChipLabel(JSONObject("{}"), fog))
        // HA's weather pictures: every condition HA draws, none for "exceptional" (HA keeps the MDI glyph there).
        for (c in dev.glassworks.engine.vitro.ui.HaWeatherSvg.CONDITIONS) {
            val svg = dev.glassworks.engine.vitro.ui.HaWeatherSvg.forCondition(c, mushroom = true)
            assertTrue(c, svg != null && svg.viewBox.width() == 17f)
        }
        assertNull(dev.glassworks.engine.vitro.ui.HaWeatherSvg.forCondition("exceptional"))
    }

    @Test
    fun contentSitsInsideTheCardBorder() {
        // ha-card's `border: 1px solid` wraps its content: the card is its content, its padding and both borders.
        val ctx = context(EntityStore())
        val border = (ctx.theme.cardBorderWidthDp * ctx.dp).toInt()
        assertTrue(border > 0)
        val surface = object : dev.glassworks.engine.vitro.ui.CardSurface(ctx) {}
        surface.addView(View(activity), android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 100))
        surface.setPadding(10, 10, 10, 10)
        fun height(): Int {
            surface.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            return surface.measuredHeight
        }
        assertEquals(100 + 20 + 2 * border, height())
        assertEquals(10 + border, surface.paddingTop)
        // A card with no border and no fill puts its content where the border was.
        surface.applyStyleCss("ha-card { border-width: 0; background: transparent; }")
        assertEquals(120, height())
    }

    @Test
    fun vacuumCommandsCallTheirServices() {
        // START, PAUSE, STOP, RETURN_HOME, LOCATE, CLEAN_SPOT and STATE.
        val features = 8192 or 4 or 8 or 16 or 512 or 1024 or 4096
        val store = EntityStore()
        store.putLocal(EntityState("vacuum.robo", "docked", mapOf("supported_features" to features)))
        val calls = ArrayList<Call>()
        val all = """{"type": "vacuum-commands", "commands": ["start_pause", "stop", "clean_spot", "locate", "return_home"]}"""
        val t = tile(store, calls, "vacuum.robo", all)
        for (label in listOf("Start", "Stop", "Clean spot", "Locate", "Return home")) t.byDescription(label).performClick()
        // Docked: HA's stop button is disabled, so it sends nothing.
        assertEquals(listOf("start", "clean_spot", "locate", "return_to_base"), calls.map { it.service })
        assertTrue(calls.all { it.domain == "vacuum" })

        store.putLocal(EntityState("vacuum.robo", "cleaning", mapOf("supported_features" to features)))
        ShadowLooper.idleMainLooper()
        t.byDescription("Pause").performClick()
        assertEquals("vacuum.pause vacuum.robo", calls.last().toString())
        t.byDescription("Stop").performClick()
        assertEquals("vacuum.stop vacuum.robo", calls.last().toString())

        // HA's default commands: start/pause, stop and return home.
        val defaults = tile(store, calls, "vacuum.robo", """{"type": "vacuum-commands"}""")
        val described = ArrayList<View>()
        defaults.findViewsWithText(described, "Locate", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        assertTrue(described.isEmpty())
        defaults.byDescription("Return home").performClick()
        assertEquals("vacuum.return_to_base vacuum.robo", calls.last().toString())

        // A command the vacuum doesn't support is left out; with none, the feature is.
        store.putLocal(EntityState("vacuum.old", "docked", mapOf("supported_features" to 16)))
        val old = tile(store, calls, "vacuum.old", all)
        old.findViewsWithText(described, "Start", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        assertTrue(described.isEmpty())
        store.putLocal(EntityState("vacuum.none", "docked", emptyMap()))
        val none = tile(store, calls, "vacuum.none", all).all().single { it.tag?.toString()?.endsWith("vacuum-commands") == true }
        assertEquals(View.GONE, none.visibility)
    }
}
