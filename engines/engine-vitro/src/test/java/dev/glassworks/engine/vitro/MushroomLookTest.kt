/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.CardBuild
import dev.glassworks.engine.vitro.cards.CardHost
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.CleaningMotion
import dev.glassworks.engine.vitro.cards.IconMotion
import dev.glassworks.engine.vitro.cards.MushroomAlarmControlPanelCardView
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.cards.MushroomCoverCardView
import dev.glassworks.engine.vitro.cards.MushroomShellCardView
import dev.glassworks.engine.vitro.cards.MushroomVacuumCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.cards.mushroomIconColor
import dev.glassworks.engine.vitro.cards.mushroomLightTint
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Mushroom 5.3.0's shared options on every card that took them last (#5510): `computeAppearance`'s layout, infos and icon
 * type, `icon_color`, the name picker's names, the vacuum's `icon_animation`, and the chips' pictures.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MushroomLookTest {
    private val store = EntityStore()
    private var base = FakeHaServer.BASE

    /** Each card with controls on, by its name in the type, and what its state line reads. */
    private val cards = linkedMapOf(
        "entity" to ("sensor.plant" to ""),
        "light" to ("light.lamp" to ""","show_brightness_control":true"""),
        "fan" to ("fan.attic" to ""","show_percentage_control":true"""),
        "cover" to ("cover.blind" to ""","show_buttons_control":true"""),
        "climate" to ("climate.den" to ""","show_temperature_control":true"""),
        "alarm-control-panel" to ("alarm_control_panel.shed" to ""","states":["armed_home","armed_away"]"""),
        "vacuum" to ("vacuum.dusty" to ""","commands":["start_pause","return_home"]"""),
        "number" to ("number.boost" to ""),
    )

    @Before fun setUp() {
        HaLocale.reset()
        HaDisplay.reset()
        fun put(id: String, state: String, name: String, vararg a: Pair<String, Any?>) =
            store.putLocal(EntityState(id, state, mapOf("friendly_name" to name) + a, lastChanged = NOW / 1000.0 - 300, lastUpdated = NOW / 1000.0 - 300))
        put("sensor.plant", "42", "Plant", "unit_of_measurement" to "%")
        put("light.lamp", "on", "Lamp", "brightness" to 128, "supported_color_modes" to listOf("brightness"))
        put("fan.attic", "on", "Attic", "percentage" to 50, "supported_features" to 1)
        put("cover.blind", "open", "Blind", "current_position" to 60, "supported_features" to 15)
        put("climate.den", "heat", "Den", "temperature" to 21, "current_temperature" to 19.5, "supported_features" to 1)
        put("alarm_control_panel.shed", "disarmed", "Shed")
        put("vacuum.dusty", "cleaning", "Dusty", "supported_features" to 8212)
        put("number.boost", "40", "Boost", "min" to 0, "max" to 100, "step" to 1)
    }

    @After fun tearDown() {
        HaLocale.reset()
        HaDisplay.reset()
    }

    private fun ctx(host: Activity) = VitroCardContext(
        context = host, haBase = base, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { NOW },
    )

    private fun card(json: String): CardConfig = LovelaceParser.parseCard(JSONObject(json))
    private fun card(name: String, options: String, controls: Boolean = true): CardConfig {
        val (id, control) = cards.getValue(name)
        return card("""{"type":"custom:mushroom-$name-card","entity":"$id"${if (controls) control else ""}$options}""")
    }

    private fun build(host: Activity, c: CardConfig, widthDp: Int = 246): View {
        val ctx = ctx(host)
        val v = checkNotNull(CardSpecs[c.type]?.build)(CardBuild(ctx, c, host, false, null, { error("no child") }, slot))
        show(host, v, widthDp)
        return v
    }

    /** What a card's spec asks VitroView for: the entity's state. */
    private val slot = object : CardHost {
        override fun stateForBuild(card: CardConfig): EntityState? = card.entity?.let { store[it] }
        override fun adoptIsland(key: String): WebIslandCardView.Island? = null
        override fun island(b: CardBuild): View = error("native")
        override fun verticalStack(b: CardBuild): View = error("native")
        override fun horizontalStack(b: CardBuild): View = error("native")
        override fun grid(b: CardBuild): View = error("native")
        override fun conditional(b: CardBuild): View = error("native")
    }

    private fun show(host: Activity, v: View, widthDp: Int = 246) {
        host.setContentView(FrameLayout(host).apply { addView(v) })
        shadowOf(Looper.getMainLooper()).idle()
        showWindow(v)
        shadowOf(Looper.getMainLooper()).idle()
        v.measure(View.MeasureSpec.makeMeasureSpec((widthDp * host.resources.displayMetrics.density).roundToInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    private fun all(v: View): List<View> = buildList {
        add(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) addAll(all(v.getChildAt(i)))
    }

    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }

    private fun top(v: View, within: View): Int = generateSequence(v) { it.parent as? View }.takeWhile { it !== within }.sumOf { it.top }
    private fun left(v: View, within: View): Int = generateSequence(v) { it.parent as? View }.takeWhile { it !== within }.sumOf { it.left }

    private fun host(): Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun atFiveDensities(check: (Activity) -> Unit) {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w800dp-h600dp-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { check(it.get()) }
        }
    }

    @Test fun everyLookIsNativeOnEveryCard() {
        val looks = listOf(
            ""","layout":"vertical"""", ""","vertical":true""", ""","hide_name":true""", ""","hide_icon":true""", ""","use_entity_picture":true""",
            ""","name":[]""", ""","name":{"type":"device"}""", ""","name":[{"type":"area"},{"type":"text","text":"x"}]""",
        ) + listOf("icon", "entity-picture", "none").map { ""","icon_type":"$it"""" } +
            listOf("name", "state", "last-changed", "last-updated", "none").flatMap { listOf(""","primary_info":"$it"""", ""","secondary_info":"$it"""") }
        for (name in cards.keys) for (look in looks) card(name, look).let { assertFalse("$name$look: ${it.compat.reasons}", it.inIsland(IslandScripts.ANY)) }
        for (name in listOf("entity", "light", "number")) for (color in listOf("teal", "#8e24aa", "1, 2, 3", ""))
            card(name, ""","icon_color":"$color"""").let { assertFalse("$name $color: ${it.compat.reasons}", it.inIsland(IslandScripts.ANY)) }
        for (chip in listOf(
            """{"type":"entity","entity":"light.a","use_entity_picture":true,"name":[{"type":"entity"}]}""",
            """{"type":"light","entity":"light.a","name":{"type":"area"}}""",
            """{"type":"alarm-control-panel","entity":"alarm_control_panel.a","name":[]}""",
            """{"type":"template","picture":"{{ x }}","entity_id":["light.a"],"icon_color":""}""",
        )) card("""{"type":"custom:mushroom-chips-card","chips":[$chip]}""").let { assertFalse("$chip: ${it.compat.reasons}", it.inIsland(IslandScripts.ANY)) }
        // What Mushroom's own config check refuses, or CSS can't read, still isn't claimed.
        for (odd in listOf(""","icon_type":"photo"""", ""","primary_info":"age"""", ""","icon_color":"rgb(1,2,3)"""")) assertTrue(odd, card("entity", odd).inIsland(IslandScripts.ANY))
    }

    @Test fun theInfosShowWhatTheConfigAsksFor() {
        val host = host()
        val state = mapOf(
            "entity" to "42%", "light" to "50%", "fan" to "50%", "cover" to "Open ⸱ 60%", "alarm-control-panel" to "Disarmed", "vacuum" to "Cleaning", "number" to "40",
        )
        for ((name, id) in cards.mapValues { it.value.first }) {
            val called = store[id]!!.friendlyName
            for (controls in listOf(true, false)) {
                val swapped = texts(build(host, card(name, ""","primary_info":"state","secondary_info":"name"""", controls)))
                state[name]?.let { assertEquals("$name $controls", listOf(it, called), swapped.take(2)) } ?: assertEquals(called, swapped[1])
                assertEquals("$name $controls", listOf("5 minutes ago", called), texts(build(host, card(name, ""","primary_info":"last-changed","secondary_info":"name"""", controls))).take(2))
                val hidden = texts(build(host, card(name, ""","hide_name":true,"secondary_info":"last-updated"""", controls)))
                assertEquals("$name $controls", "5 minutes ago", hidden.first())
                assertFalse("$name $controls", called in hidden)
                val bare = build(host, card(name, ""","primary_info":"none","secondary_info":"none","icon_type":"none"""", controls)) as MushroomShellCardView
                assertFalse("$name draws no icon", bare.iconView.isAttachedToWindow)
                assertFalse("$name $controls", called in texts(bare))
            }
        }
    }

    /** An info set wins over `hide_state` (`secondary_info || …`), and `layout` over `vertical` (`layout ?? …`), on the tile too. */
    @Test fun theOlderSpellingsGiveWay() {
        val host = host()
        for (name in listOf("light", "fan", "cover", "entity")) {
            assertTrue(name, build(host, card(name, ""","hide_state":true,"secondary_info":"last-changed"""", false)).let { it is TileCardView && "5 minutes ago" in texts(it) })
            assertEquals(name, 1, texts(build(host, card(name, ""","secondary_info":"none"""", false))).size)
            assertFalse(name, (build(host, card(name, ""","layout":"default","vertical":true""", false)) as TileCardView).verticalInfo)
            assertTrue(name, (build(host, card(name, ""","vertical":true""", false)) as TileCardView).verticalInfo)
        }
    }

    @Test fun verticalCardsStackTheShapeTheInfoAndTheControls() = atFiveDensities { host ->
        val dp = host.resources.displayMetrics.density
        for (name in cards.keys) for (hide in listOf("", ""","primary_info":"state","secondary_info":"name"""")) {
            val v = build(host, card(name, ""","layout":"vertical"$hide"""))
            if (v !is MushroomShellCardView) continue
            val shape = v.iconView
            val lines = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.take(2)
            val at = "$name at $dp"
            assertEquals("$at: the shape in the middle", v.width / 2f, left(shape, v) + shape.width / 2f, 1.5f)
            assertEquals("$at: 10 px over the shape", 10 * dp, top(shape, v).toFloat(), 1.5f)
            assertTrue("$at: the lines under the shape", top(lines[0], v) >= top(shape, v) + 46 * dp - 2)
            assertTrue("$at: one under the other", top(lines[1], v) >= top(lines[0], v) + 20 * dp - 2)
            // 10 + 36 + 10 + 36 + 10, and the controls' 42 + 12.
            assertEquals("$at: its height", (102 + if (name == "entity") 0 else 54) * dp, v.height.toFloat(), 2.5f)
        }
    }

    @Test fun aCoverWithNoControlLeftHasNoActionsBlock() {
        val v = build(host(), card("cover", ""","icon_type":"none"""", controls = false)) as MushroomCoverCardView
        assertEquals(56f * v.resources.displayMetrics.density, v.height.toFloat(), 2f)
    }

    @Test fun iconColorTintsTheEntityAndLightCards() {
        val ctx = ctx(host())
        fun color(type: String, options: String, s: EntityState) = mushroomIconColor("custom:mushroom-$type-card", JSONObject("{$options}"), s, ctx)
        val teal = 0xFF009688.toInt()
        val lamp = store["light.lamp"]!!
        val blue = lamp.copy(attributes = lamp.attributes + ("rgb_color" to listOf(0, 0, 255)))
        assertEquals(teal, color("entity", """"icon_color":"teal"""", lamp))
        assertEquals(teal, color("light", """"icon_color":"teal"""", lamp))
        assertEquals("an empty one is none", color("light", "", lamp), color("light", """"icon_color":""""", lamp))
        assertEquals("the light's own color first", 0xFF0000FF.toInt(), color("light", """"icon_color":"teal","use_light_color":true""", blue))
        assertEquals("without one, icon_color", teal, color("light", """"icon_color":"teal","use_light_color":true""", lamp))
        assertNull("off: the disabled look", color("light", """"icon_color":"teal"""", lamp.copy(state = "off")))
        assertEquals("the brightness slider too", teal, mushroomLightTint(ctx, JSONObject("""{"icon_color":"teal"}"""), lamp))
        for (name in listOf("entity", "light")) for (look in listOf("", ""","primary_info":"state"""")) {
            val v = build(ctx.context as Activity, card(name, ""","icon_color":"teal"$look""", controls = false))
            assertTrue("$name$look", all(v).filterIsInstance<MdiIconView>().any { it.tintColor == teal })
        }
    }

    @Test fun talkBackHearsTheNameNoLineShows() {
        val v = build(host(), card("light", ""","primary_info":"last-changed""""))
        val node = android.view.accessibility.AccessibilityNodeInfo.obtain()
        v.onInitializeAccessibilityNodeInfo(node)
        assertEquals("Lamp, 5 minutes ago, 50%", node.contentDescription?.toString())
    }

    @Test fun thePictureStandsWithoutTheIconsDiscAndTheAlarmDoesNotPulseIt() = withPictures {
        store.putLocal(EntityState("alarm_control_panel.shed", "triggered", mapOf("entity_picture" to "/p.png")))
        val v = build(host(), card("alarm-control-panel", ""","icon_type":"entity-picture"""")) as MushroomAlarmControlPanelCardView
        val picture = all(v.iconView).filterIsInstance<ImageView>().first()
        awaitTrue { picture.visibility == View.VISIBLE }
        fun disc() = (v.iconView.background as GradientDrawable).color!!.defaultColor ushr 24
        assertEquals(0, disc())
        assertNull("mushroom-shape-avatar has no pulse", v.pulse?.animator)
        // Another state draws the disc again under it: gone again.
        store.putLocal(EntityState("alarm_control_panel.shed", "disarmed", mapOf("entity_picture" to "/p.png")))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, disc())
        // Without its picture: the icon on its disc.
        store.putLocal(EntityState("alarm_control_panel.shed", "triggered", emptyMap()))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.GONE, picture.visibility)
        assertTrue(disc() > 0)
        assertNotNull(v.pulse)
    }

    /** The vacuum starts, and from now on frames come only with the time a test lets pass. */
    private fun holdFrames() {
        // Robolectric plays an animation that ends to its end at once; the window needs its frames to take the card first.
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        store.putLocal(EntityState("vacuum.dusty", "cleaning", mapOf("supported_features" to 8212)))
        shadowOf(Looper.getMainLooper()).idleFor(50, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    private fun dockedVacuum(host: Activity): MushroomVacuumCardView {
        store.putLocal(EntityState("vacuum.dusty", "docked", mapOf("supported_features" to 8212)))
        return build(host, card("vacuum", ""","icon_animation":true""")) as MushroomVacuumCardView
    }

    @Test fun theVacuumMovesOnlyWhileSomeoneSeesIt() {
        val host = host()
        Settings.Global.putFloat(host.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        fun state(s: String) {
            store.putLocal(EntityState("vacuum.dusty", s, mapOf("supported_features" to 8212)))
            // A frame the window waits for holds what's posted back until it's drawn.
            shadowOf(Looper.getMainLooper()).idleFor(50, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        val v = dockedVacuum(host)
        holdFrames()
        assertEquals(IconMotion.CLEANING, v.spin?.motion)
        assertNotNull(v.spin?.animator)
        assertEquals(5_000L, v.spin?.durationMs)
        state("returning")
        assertEquals(IconMotion.RETURNING, v.spin?.motion)
        assertEquals(2_000L, v.spin?.animator?.duration)
        v.setCulled(true)
        assertNull("off screen", v.spin?.animator)
        state("cleaning")
        assertNull("still off screen", v.spin?.animator)
        v.setCulled(false)
        assertNotNull(v.spin?.animator)
        // Turned off in Android's settings, which is another app: this one was away, and its card waited.
        v.setCulled(true)
        Settings.Global.putFloat(host.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        v.setCulled(false)
        assertNull("animations off", v.spin?.animator)
        v.setCulled(true)
        Settings.Global.putFloat(host.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        v.setCulled(false)
        assertNotNull("and on again", v.spin?.animator)
        v.visibility = View.INVISIBLE
        assertNull("hidden", v.spin?.animator)
        v.visibility = View.VISIBLE
        assertNotNull(v.spin?.animator)
        val parent = v.parent as ViewGroup
        parent.removeView(v)
        assertNull("out of the window", v.spin?.animator)
        parent.addView(v)
        showWindow(v)
        assertNotNull("back in it", v.spin?.animator)
        for (still in listOf("docked", "paused", "idle", "error", "unavailable")) {
            state(still)
            assertNull(still, v.spin?.animator)
            val icon = all(v.iconView).filterIsInstance<MdiIconView>().first()
            assertEquals(still, listOf(0f, 0f, 0f), listOf(icon.rotation, icon.translationX, icon.translationY))
        }
        assertNull("no option, no motion", (build(host, card("vacuum", "")) as MushroomVacuumCardView).spin)
    }

    /** `cleaning` ends with a rest of 1.5 s: no animator asks for frames in it, and nothing starts the next round unseen. */
    @Test fun theCleaningIconRestsWithoutAnAnimator() {
        val host = host()
        Settings.Global.putFloat(host.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val v = dockedVacuum(host)
        holdFrames()
        fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
        /** Lets time pass until [there], ms: how long it took. */
        fun until(what: String, there: () -> Boolean): Int {
            for (ms in 0..12_000 step 50) if (there()) return ms else pass(50)
            throw AssertionError(what)
        }
        fun rest() {
            assertNotNull(v.spin?.animator)
            until("it rests") { v.spin?.animator == null }
        }
        assertEquals("it moves for 3.5 s", 3_500f, until("it rests") { v.spin?.animator == null }.toFloat(), 150f)
        assertEquals("and rests for 1.5 s", 1_500f, until("the next round") { v.spin?.animator != null }.toFloat(), 100f)
        // Animations at double their time: the rest as well.
        Settings.Global.putFloat(host.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 2f)
        rest()
        assertEquals("a rest at twice the time", 3_000f, until("the next round") { v.spin?.animator != null }.toFloat(), 100f)
        Settings.Global.putFloat(host.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        for ((how, away, back) in listOf<Triple<String, () -> Unit, () -> Unit>>(
            Triple("culled", { v.setCulled(true) }, { v.setCulled(false) }),
            Triple("hidden", { v.visibility = View.INVISIBLE }, { v.visibility = View.VISIBLE }),
            (v.parent as ViewGroup).let { home -> Triple("detached", { home.removeView(v) }, { home.addView(v); showWindow(v) }) },
        )) {
            v.setCulled(true)
            v.setCulled(false)
            rest()
            away()
            pass(10_000)
            assertNull("$how in its rest: no next round", v.spin?.animator)
            back()
            assertNotNull("$how, and back", v.spin?.animator)
        }
    }

    @Test fun theCleaningKeyframesAreMushrooms() {
        val v = View(host())
        val dp = v.resources.displayMetrics.density
        fun at(t: Float) = CleaningMotion.set(v, t).let { Triple(v.rotation, v.translationX / dp, v.translationY / dp) }
        fun near(want: Triple<Float, Float, Float>, t: Float) = at(t).let {
            assertTrue("$t: $it", abs(it.first - want.first) < .01f && abs(it.second - want.second) < .01f && abs(it.third - want.third) < .01f)
        }
        near(Triple(0f, 0f, 0f), 0f)
        near(Triple(0f, 0f, -3f), .05f)
        near(Triple(0f, 0f, 1f), .1f)
        near(Triple(15f, 0f, 0f), .175f)
        // rotate(30deg) translate(0, -3px): up along the turned axis.
        near(Triple(30f, 1.5f, -2.598f), .25f)
        near(Triple(-30f, -1.5f, -2.598f), .5f)
        near(Triple(0f, 0f, 0f), .85f)
        near(Triple(0f, 0f, 0f), 1f)
    }

    @Test fun aChipsPictureTakesTheIconsPlace() = atFiveDensities { host ->
        val dp = host.resources.displayMetrics.density
        store.putLocal(EntityState("person.sam", "home", mapOf("friendly_name" to "Sam", "entity_picture" to "/p.png")))
        fun chip(json: String): ViewGroup {
            val v = MushroomChipsCardView(ctx(host), card("""{"type":"custom:mushroom-chips-card","chips":[$json]}"""))
            show(host, v)
            return v.getChildAt(0) as ViewGroup
        }
        fun icon(c: ViewGroup) = all(c).filterIsInstance<MdiIconView>().first().visibility
        val border = 2 * dp.toInt().coerceAtLeast(1)
        val alone = chip("""{"type":"entity","entity":"person.sam","use_entity_picture":true,"content_info":"none"}""")
        // `avatarOnly`: 3.6 + 28.8 px is under the chip's `min-width`.
        assertEquals(36 * dp + border, alone.width.toFloat(), 1f)
        assertEquals(View.GONE, icon(alone))
        assertEquals("Sam", alone.contentDescription?.toString())
        for (json in listOf("""{"type":"entity","entity":"person.sam","use_entity_picture":true}""", """{"type":"template","content":"Home","icon":"mdi:sofa","picture":"/p.png"}""")) {
            val c = chip(json)
            val label = all(c).filterIsInstance<TextView>().first()
            val text = android.text.Layout.getDesiredWidth(label.text, label.paint)
            assertEquals(json, View.GONE, icon(c))
            assertEquals("$json: 3.6 + 28.8, then 9 px around the text", (32.4f + 18f) * dp + text + border, c.width.toFloat(), 1.5f)
            assertEquals(json, border / 2 + 41.4f * dp, label.left.toFloat(), 1.5f)
        }
        // An entity without a picture keeps its icon.
        assertEquals(View.VISIBLE, icon(chip("""{"type":"entity","entity":"light.lamp","use_entity_picture":true}""")))
        assertEquals("an empty picture is none", View.VISIBLE, icon(chip("""{"type":"template","content":"x","icon":"mdi:sofa","picture":""}""")))
    }

    private fun awaitTrue(check: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000L
        while (!check() && System.nanoTime() < end) {
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue(check())
    }

    private fun withPictures(block: () -> Unit) {
        val png = ByteArrayOutputStream().also {
            android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { it.sendResponseHeaders(200, png.size.toLong()); it.responseBody.use { out -> out.write(png) } }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
        try { block() } finally { server.stop(0) }
    }

    private companion object {
        const val NOW = 1_794_499_680_000L
    }
}
