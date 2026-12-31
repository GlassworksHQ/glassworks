/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MushroomFanCardView
import dev.glassworks.engine.vitro.cards.MushroomInputNumberLayout
import dev.glassworks.engine.vitro.cards.MushroomNumberCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.fanSpinDurationMs
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.TimestampText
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
import java.util.concurrent.TimeUnit

/**
 * Branch-by-branch behavioral and 5-density layout tests for the #5510 Mushroom 5.3.0 slice:
 * - `custom:mushroom-number-card` `display_mode: buttons`
 * - `custom:mushroom-fan-card` `icon_animation: true` (control-less and with controls)
 * - `custom:mushroom-entity-card` `secondary_info` (`name`, `state`, `last-changed`, `last-updated`, `none`)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomOptionsSliceTest {
    private val store = EntityStore()
    private val calls = mutableListOf<Triple<String, String, JSONObject>>()
    private val moreInfo = mutableListOf<String>()
    private var clockMs = 1_794_499_680_000L

    @Before fun setUp() {
        HaLocale.reset()
        HaDisplay.reset()
        store.clear()
        calls.clear()
        moreInfo.clear()
        clockMs = 1_794_499_680_000L
    }

    @After fun tearDown() {
        HaLocale.reset()
        HaDisplay.reset()
    }

    private fun ctx(host: Activity, onAnswer: (() -> Boolean)? = null): VitroCardContext = VitroCardContext(
        context = host,
        haBase = FakeHaServer.BASE,
        store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { d, s, data, _ ->
            calls += Triple(d, s, JSONObject(data?.toString() ?: "{}"))
        },
        callServiceThen = { d, s, data, _, done ->
            calls += Triple(d, s, JSONObject(data?.toString() ?: "{}"))
            onAnswer?.let { done(it()) }
        },
        navigate = {},
        openMoreInfo = { moreInfo += it },
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
        now = { clockMs },
    )

    private fun card(json: String): CardConfig = LovelaceParser.parseCard(JSONObject(json))

    private fun show(host: Activity, v: View, widthDp: Int = 246) {
        host.setContentView(FrameLayout(host).apply { addView(v) })
        shadowOf(Looper.getMainLooper()).idle()
        showWindow(v)
        shadowOf(Looper.getMainLooper()).idle()
        val w = Math.round(widthDp * host.resources.displayMetrics.density)
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        v.layout(0, 0, w, v.measuredHeight)
    }

    private fun all(v: View): List<View> = buildList {
        add(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) addAll(all(v.getChildAt(i)))
    }

    private fun atFiveDensities(check: (Activity) -> Unit) {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w800dp-h600dp-${dpi}dpi")
            val controller = Robolectric.buildActivity(Activity::class.java).setup()
            try {
                check(controller.get())
            } finally {
                controller.pause().stop().destroy()
            }
        }
    }

    // ---- 1. custom:mushroom-number-card display_mode: buttons ----

    @Test fun numberButtonsUseSinglePillWithoutUnitAndDebounceStepping() {
        val host = Robolectric.buildActivity(Activity::class.java).setup().get()
        val id = "number.aquarium_light"
        store.putLocal(
            EntityState(
                id, "40",
                mapOf("min" to 0, "max" to 100, "step" to 1, "unit_of_measurement" to "%", "friendly_name" to "Aquarium Light"),
            ),
        )
        val view = MushroomNumberCardView(
            ctx(host),
            card("""{"type":"custom:mushroom-number-card","entity":"$id","display_mode":"buttons"}"""),
        )
        show(host, view)

        // Single MushroomInputNumberLayout pill without clipToOutline (buttons mask their own ripple);
        // value has NO "%" unit while secondary state keeps "40%".
        val pill = all(view).filterIsInstance<MushroomInputNumberLayout>().single()
        assertFalse("pill needs no clipToOutline", pill.clipToOutline)
        assertEquals(3, pill.childCount)
        val minus = pill.getChildAt(0) as FrameLayout
        val label = pill.getChildAt(1) as TextView
        val plus = pill.getChildAt(2) as FrameLayout
        assertEquals("40", label.text.toString())
        assertEquals(1f, label.alpha, 0.001f)
        assertTrue(all(view).filterIsInstance<TextView>().any { it.text.toString() == "40%" })

        // Rapid + taps accumulate into one debounced service call, dimming value to 0.5 while pending.
        plus.performClick()
        assertEquals("41", label.text.toString())
        assertEquals(0.5f, label.alpha, 0.001f)
        assertTrue("not sent before debounce", calls.isEmpty())

        shadowOf(Looper.getMainLooper()).idleFor(1_000, TimeUnit.MILLISECONDS)
        plus.performClick()
        assertEquals("42", label.text.toString())
        assertEquals(0.5f, label.alpha, 0.001f)
        assertTrue("debounce reset by second tap", calls.isEmpty())

        shadowOf(Looper.getMainLooper()).idleFor(2_000, TimeUnit.MILLISECONDS)
        assertEquals(1, calls.size)
        assertEquals("number", calls[0].first)
        assertEquals("set_value", calls[0].second)
        assertEquals(id, calls[0].third.getString("entity_id"))
        assertEquals(42, calls[0].third.getInt("value"))
        assertEquals(1f, label.alpha, 0.001f)

        // Card tap still triggers default more-info without being triggered by stepper taps.
        assertTrue(moreInfo.isEmpty())
        view.performClick()
        assertEquals(listOf(id), moreInfo)
    }

    @Test fun numberButtonsHandleFractionalStepClampUnknownUnavailableAndDetach() {
        val host = Robolectric.buildActivity(Activity::class.java).setup().get()
        val id = "input_number.offset"
        store.putLocal(EntityState(id, "40.0", mapOf("min" to 39.5, "max" to 40.5, "step" to 0.5)))
        val view = MushroomNumberCardView(
            ctx(host),
            card("""{"type":"custom:mushroom-number-card","entity":"$id","display_mode":"buttons"}"""),
        )
        show(host, view)
        val pill = all(view).filterIsInstance<MushroomInputNumberLayout>().single()
        val minus = pill.getChildAt(0)
        val label = pill.getChildAt(1) as TextView
        val plus = pill.getChildAt(2)
        // getNumberFormatOptions uses step precision as maximumFractionDigits: 40.0 with step 0.5 -> "40".
        assertEquals("40", label.text.toString())

        // Fractional step + clamp at max.
        plus.performClick()
        assertEquals("40.5", label.text.toString())
        plus.performClick()
        assertEquals("40.5", label.text.toString())
        shadowOf(Looper.getMainLooper()).idleFor(2_100, TimeUnit.MILLISECONDS)
        assertEquals(1, calls.size)
        assertEquals("input_number", calls[0].first)
        assertEquals(40.5, calls[0].third.getDouble("value"), 1e-6)
        calls.clear()

        // Step precision formatting: 40.125 with step 0.125 -> "40.125"; 40.5 with step 1 -> "41".
        store.putLocal(EntityState(id, "40.125", mapOf("min" to 0, "max" to 100, "step" to 0.125)))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("40.125", label.text.toString())
        store.putLocal(EntityState(id, "40.5", mapOf("min" to 0, "max" to 100, "step" to 1)))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("41", label.text.toString())

        // JS Math.round on negative halves (-8.5 + 1 = -7.5 -> -7, toward +infinity).
        store.putLocal(EntityState(id, "-8.5", mapOf("min" to -20, "max" to 20, "step" to 1)))
        shadowOf(Looper.getMainLooper()).idle()
        plus.performClick()
        assertEquals("-7", label.text.toString())
        shadowOf(Looper.getMainLooper()).idleFor(2_100, TimeUnit.MILLISECONDS)
        assertEquals(-7, calls.last().third.getInt("value"))
        calls.clear()

        // High-precision step (7 decimals) is not cut to 6 decimals when serialized.
        store.putLocal(EntityState(id, "0.0000001", mapOf("min" to 0, "max" to 1, "step" to 0.0000001)))
        shadowOf(Looper.getMainLooper()).idle()
        plus.performClick()
        shadowOf(Looper.getMainLooper()).idleFor(2_100, TimeUnit.MILLISECONDS)
        assertEquals(0.0000002, calls.last().third.getDouble("value"), 1e-12)
        calls.clear()

        // Pending press dropped if entity goes unavailable before debounce fires.
        store.putLocal(EntityState(id, "40.5", mapOf("min" to 39.5, "max" to 40.5, "step" to 0.5)))
        shadowOf(Looper.getMainLooper()).idle()
        minus.performClick()
        assertEquals("40", label.text.toString())
        store.putLocal(EntityState(id, "unavailable", mapOf("min" to 39.5, "max" to 40.5, "step" to 0.5)))
        shadowOf(Looper.getMainLooper()).idleFor(2_500, TimeUnit.MILLISECONDS)
        assertEquals("-", label.text.toString())
        assertFalse(minus.isEnabled)
        assertFalse(plus.isEnabled)
        assertEquals(1f, label.alpha, 0.001f)
        assertTrue("unavailable drops pending press", calls.isEmpty())

        // Unknown, NaN, and Infinity stay enabled visually, show "-", and send nothing on click without throwing.
        for (nonFinite in listOf("unknown", "NaN", "Infinity")) {
            store.putLocal(EntityState(id, nonFinite, mapOf("min" to 39.5, "max" to 40.5, "step" to 0.5)))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("$nonFinite shows dash", "-", label.text.toString())
            assertTrue(minus.isEnabled)
            assertTrue(plus.isEnabled)
            plus.performClick()
            shadowOf(Looper.getMainLooper()).idleFor(2_500, TimeUnit.MILLISECONDS)
            assertTrue("$nonFinite sends nothing", calls.isEmpty())
        }

        // Missing min/max does not clamp to 0..100, and detach flushes pending press once (matching Mushroom).
        store.putLocal(EntityState(id, "250", emptyMap()))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("250", label.text.toString())
        plus.performClick()
        assertEquals("251", label.text.toString())
        (view.parent as ViewGroup).removeView(view)
        assertEquals(1, calls.size)
        assertEquals(251, calls[0].third.getInt("value"))
        shadowOf(Looper.getMainLooper()).idleFor(2_500, TimeUnit.MILLISECONDS)
        assertEquals("flushed on detach does not send twice", 1, calls.size)
    }

    @Test fun numberButtonsFollowHaUpdatesWhileWaitingAndRevertUnconfirmedWrites() {
        val host = Robolectric.buildActivity(Activity::class.java).setup().get()
        val id = "number.level"
        var answer = true
        val attrs = mapOf("min" to 0, "max" to 100, "step" to 1)
        store.putLocal(EntityState(id, "40", attrs))
        val view = MushroomNumberCardView(
            ctx(host, onAnswer = { answer }),
            card("""{"type":"custom:mushroom-number-card","entity":"$id","display_mode":"buttons"}"""),
        )
        show(host, view)
        val pill = all(view).filterIsInstance<MushroomInputNumberLayout>().single()
        val label = pill.getChildAt(1) as TextView
        val plus = pill.getChildAt(2)

        // 1a. HA changes state while waiting (40 -> + -> HA 45 -> display follows 45 -> + -> sends 46).
        plus.performClick()
        assertEquals("41", label.text.toString())
        store.putLocal(EntityState(id, "45", attrs))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("45", label.text.toString())
        plus.performClick()
        assertEquals("46", label.text.toString())
        shadowOf(Looper.getMainLooper()).idleFor(2_100, TimeUnit.MILLISECONDS)
        assertEquals(1, calls.size)
        assertEquals(46, calls[0].third.getInt("value"))
        calls.clear()

        // 1b. HA changes state while waiting and no second tap comes -> timer still sends queued 41 (Mushroom).
        store.putLocal(EntityState(id, "40", attrs))
        shadowOf(Looper.getMainLooper()).idle()
        plus.performClick()
        store.putLocal(EntityState(id, "45", attrs))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("45", label.text.toString())
        shadowOf(Looper.getMainLooper()).idleFor(2_100, TimeUnit.MILLISECONDS)
        assertEquals(1, calls.size)
        assertEquals(41, calls[0].third.getInt("value"))
        calls.clear()

        // 2a. Refused write immediately reverts display to HA's state, and next "+" steps from HA's state.
        store.putLocal(EntityState(id, "40", attrs))
        shadowOf(Looper.getMainLooper()).idle()
        answer = false
        plus.performClick()
        assertEquals("41", label.text.toString())
        shadowOf(Looper.getMainLooper()).idleFor(2_100, TimeUnit.MILLISECONDS)
        assertEquals("refused write reverts immediately", "40", label.text.toString())
        calls.clear()
        answer = true
        plus.performClick()
        assertEquals("41", label.text.toString())
        shadowOf(Looper.getMainLooper()).idleFor(2_100, TimeUnit.MILLISECONDS)
        assertEquals(41, calls.single().third.getInt("value"))
        calls.clear()

        // 2b. Unchanged state delivery after send reverts display to HA's value.
        assertEquals("41", label.text.toString())
        store.putLocal(EntityState(id, "40", attrs))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("40", label.text.toString())

        // 2c. Accepted write with no HA update at all reverts after 5 s settle window.
        plus.performClick()
        shadowOf(Looper.getMainLooper()).idleFor(2_100, TimeUnit.MILLISECONDS)
        assertEquals("41", label.text.toString())
        shadowOf(Looper.getMainLooper()).idleFor(5_100, TimeUnit.MILLISECONDS)
        assertEquals("silent HA reverts after 5 s", "40", label.text.toString())
        calls.clear()
        plus.performClick()
        assertEquals("41", label.text.toString())
    }

    @Test fun numberButtonsLayOutCleanlyAtFiveDensities() = atFiveDensities { host ->
        val id = "number.level"
        store.putLocal(EntityState(id, "40", mapOf("min" to 0, "max" to 100, "step" to 1, "unit_of_measurement" to "%")))
        val dp = host.resources.displayMetrics.density
        for ((layout, widthDp) in listOf("default" to 246, "horizontal" to 360, "default" to 150)) {
            val view = MushroomNumberCardView(
                ctx(host),
                card("""{"type":"custom:mushroom-number-card","entity":"$id","display_mode":"buttons","layout":"$layout"}"""),
            )
            show(host, view, widthDp = widthDp)
            val pill = all(view).filterIsInstance<MushroomInputNumberLayout>().single()
            val minus = pill.getChildAt(0)
            val label = pill.getChildAt(1)
            val plus = pill.getChildAt(2)
            // Mushroom 5.3.0: --control-height is 42 dp in default layout and 36 dp (--icon-size) in horizontal layout.
            val expectedH = Math.round((if (layout == "horizontal") 36f else 42f) * dp)
            assertTrue("$layout@$widthDp pill width", pill.width > 0)
            assertTrue("$layout@$widthDp pill height ${pill.height} vs $expectedH", kotlin.math.abs(pill.height - expectedH) <= 2)
            assertTrue("$layout@$widthDp value vertically inside pill", label.top >= 0 && label.bottom <= pill.height)
            assertTrue("$layout@$widthDp minus before label", minus.right <= label.left + 1)
            assertTrue("$layout@$widthDp label before plus", label.right <= plus.left + 1)
            assertTrue("$layout@$widthDp value horizontally inside pill", label.left >= 0 && label.right <= pill.width)
            assertTrue("$layout@$widthDp plus inside pill", plus.right <= pill.width)
        }
    }

    // ---- 2. custom:mushroom-fan-card icon_animation: true ----

    @Test fun fanSpinDurationMatchesMushroomFormula() {
        fun fan(pct: Any?) = EntityState("fan.bed", "on", if (pct == null) emptyMap() else mapOf("percentage" to pct))
        assertEquals(667L, fanSpinDurationMs(fan(100)))
        assertEquals(814L, fanSpinDurationMs(fan(67)))
        assertEquals(943L, fanSpinDurationMs(fan(50)))
        assertEquals(1333L, fanSpinDurationMs(fan(25)))
        assertEquals(1000L, fanSpinDurationMs(fan(0)))
        assertEquals(1000L, fanSpinDurationMs(fan(null)))
    }

    @Test fun fanIconAnimationSpinsInnerIconOnlyAndFollowsLifecycle() {
        val host = Robolectric.buildActivity(Activity::class.java).setup().get()
        Settings.Global.putFloat(host.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val id = "fan.ceiling"
        // Robolectric ends an animator that repeats for good as soon as frames run by themselves: they come with time here,
        // but the window takes a new card first.
        fun frame() = shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
        fun shown(v: View) {
            val state = store[id]
            store.putLocal(EntityState(id, "off", emptyMap()))
            org.robolectric.shadows.ShadowChoreographer.setPaused(false)
            show(host, v)
            org.robolectric.shadows.ShadowChoreographer.setPaused(true)
            org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
            state?.let(store::putLocal)
            frame()
        }
        store.putLocal(EntityState(id, "on", mapOf("percentage" to 67, "supported_features" to 1, "friendly_name" to "Ceiling Fan")))

        // 1. Control-less fan (TileCardView path)
        val tileCard = card("""{"type":"custom:mushroom-fan-card","entity":"$id","icon_animation":true}""")
        assertFalse(HaGridSize.mushroomHasControls(tileCard.type, tileCard.raw, store[id]))
        val tile = TileCardView(ctx(host), tileCard)
        shown(tile)
        assertNotNull("control-less fan spins when active", tile.fanSpin?.animator)
        assertEquals(814L, tile.fanSpin?.durationMs)

        // Speed updates when percentage changes; stops on off / pause / missing.
        store.putLocal(EntityState(id, "on", mapOf("percentage" to 100, "supported_features" to 1)))
        frame()
        assertEquals(667L, tile.fanSpin?.durationMs)

        tile.setCulled(true)
        assertNull("paused stops fan spin", tile.fanSpin?.animator)
        tile.setCulled(false)
        assertNotNull("resume restarts fan spin", tile.fanSpin?.animator)

        // Reduced motion (ANIMATOR_DURATION_SCALE = 0) stops spinning, and a speed change must not restart it.
        Settings.Global.putFloat(host.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        store.putLocal(EntityState(id, "on", mapOf("percentage" to 50, "supported_features" to 1)))
        frame()
        assertNull("speed change under reduced motion stops spin instead of restarting", tile.fanSpin?.animator)
        Settings.Global.putFloat(host.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        tile.fanSpin?.sync()
        assertNotNull("animations back on restarts fan spin", tile.fanSpin?.animator)

        store.putLocal(EntityState(id, "off", mapOf("percentage" to 0, "supported_features" to 1)))
        frame()
        assertNull("off stops fan spin", tile.fanSpin?.animator)

        // Spin created while card is already paused (e.g. hidden swipe slide) does not start until resumed.
        val pausedTile = TileCardView(ctx(host), tileCard)
        shown(pausedTile)
        pausedTile.setCulled(true)
        store.putLocal(EntityState(id, "on", mapOf("percentage" to 50, "supported_features" to 1)))
        frame()
        assertNull("spin created while paused stays stopped", pausedTile.fanSpin?.animator)
        pausedTile.setCulled(false)
        assertNotNull("resuming starts deferred spin", pausedTile.fanSpin?.animator)

        // 2. Controlled fan (MushroomFanCardView path): spins shapeIcon, NOT shape disc.
        store.putLocal(EntityState(id, "off", mapOf("percentage" to 0, "supported_features" to 1)))
        val controlled = MushroomFanCardView(
            ctx(host),
            card("""{"type":"custom:mushroom-fan-card","entity":"$id","icon_animation":true,"show_percentage_control":true}"""),
        )
        shown(controlled)
        controlled.setCulled(true)
        store.putLocal(EntityState(id, "on", mapOf("percentage" to 50, "supported_features" to 1)))
        frame()
        assertNull("controlled spin created while paused stays stopped", controlled.spin?.animator)
        controlled.setCulled(false)
        assertNotNull("controlled fan spins when resumed", controlled.spin?.animator)
        assertEquals(943L, controlled.spin?.durationMs)
        assertEquals(0f, controlled.iconView.rotation, 0.001f)
        val innerIcon = all(controlled.iconView).filterIsInstance<MdiIconView>().first()
        assertEquals(innerIcon, controlled.spin?.animator?.target)

        // Missing entity stops spin.
        store.clear()
        store.markSnapshot(emptySet())
        frame()
        assertNull("missing fan stops spin", controlled.spin?.animator)
        assertEquals(0f, innerIcon.rotation, 0.001f)

        // icon_animation: false never creates a spin animator.
        store.putLocal(EntityState(id, "on", mapOf("percentage" to 50, "supported_features" to 1)))
        val staticFan = MushroomFanCardView(
            ctx(host),
            card("""{"type":"custom:mushroom-fan-card","entity":"$id","icon_animation":false,"show_percentage_control":true}"""),
        )
        shown(staticFan)
        assertNull(staticFan.spin)
    }

    @Test fun fanIconAnimationLaysOutCleanlyAtFiveDensities() = atFiveDensities { host ->
        val id = "fan.office"
        store.putLocal(EntityState(id, "on", mapOf("percentage" to 67, "supported_features" to 7, "friendly_name" to "Office Fan")))
        val plain = TileCardView(ctx(host), card("""{"type":"custom:mushroom-fan-card","entity":"$id","icon_animation":true}"""))
        show(host, plain)
        assertTrue(plain.width > 0 && plain.height > 0)
        val full = MushroomFanCardView(
            ctx(host),
            card("""{"type":"custom:mushroom-fan-card","entity":"$id","icon_animation":true,"show_percentage_control":true,"show_oscillate_control":true}"""),
        )
        show(host, full)
        assertTrue(full.width > 0 && full.height > 0)
    }

    // ---- 3. custom:mushroom-entity-card secondary_info ----

    @Test fun entityCardSecondaryInfoMatchesMushroomEveryBranch() {
        val host = Robolectric.buildActivity(Activity::class.java).setup().get()
        val id = "light.kitchen"
        val nowSec = clockMs / 1000.0
        store.putLocal(
            EntityState(
                id, "on",
                mapOf("friendly_name" to "Kitchen Pendant"),
                lastChanged = nowSec - 35 * 60,
                lastUpdated = nowSec - 5 * 60,
            ),
        )

        fun build(extra: String): TileCardView {
            val v = TileCardView(ctx(host), card("""{"type":"custom:mushroom-entity-card","entity":"$id"$extra}"""))
            show(host, v)
            return v
        }

        // last-changed (wins over hide_state: true!)
        val lc = build(""","secondary_info":"last-changed","hide_state":true""")
        assertEquals(View.VISIBLE, lc.stateView.visibility)
        assertEquals("35 minutes ago", lc.stateView.text.toString())
        assertTrue(TimestampText.isTicking(lc.stateView))

        // last-updated (distinct from last-changed)
        val lu = build(""","secondary_info":"last-updated"""")
        assertEquals(View.VISIBLE, lu.stateView.visibility)
        assertEquals("5 minutes ago", lu.stateView.text.toString())
        assertTrue(TimestampText.isTicking(lu.stateView))

        // name
        val nm = build(""","secondary_info":"name"""")
        assertEquals(View.VISIBLE, nm.stateView.visibility)
        assertEquals("Kitchen Pendant", nm.stateView.text.toString())
        assertFalse(TimestampText.isTicking(nm.stateView))

        // name with empty name hides secondary
        val emptyNm = build(""","name":"","secondary_info":"name"""")
        assertEquals(View.GONE, emptyNm.stateView.visibility)

        // none hides secondary
        val none = build(""","secondary_info":"none"""")
        assertEquals(View.GONE, none.stateView.visibility)

        // null / "" fall back to hide_state
        assertEquals(View.GONE, build(""","secondary_info":null,"hide_state":true""").stateView.visibility)
        assertEquals(View.VISIBLE, build(""","secondary_info":"","hide_state":false""").stateView.visibility)

        // Missing entity stops ticker and shows "Entity not found", then restores when found again (on an attached view).
        val liveLc = build(""","secondary_info":"last-changed"""")
        assertTrue(TimestampText.isTicking(liveLc.stateView))
        store.clear()
        store.markSnapshot(emptySet())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Entity not found", liveLc.stateView.text.toString())
        assertFalse(TimestampText.isTicking(liveLc.stateView))
        store.putLocal(EntityState(id, "on", mapOf("friendly_name" to "Kitchen Pendant"), lastChanged = nowSec - 120))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("2 minutes ago", liveLc.stateView.text.toString())
        assertTrue(TimestampText.isTicking(liveLc.stateView))
    }

    @Test fun entityCardSecondaryInfoLaysOutCleanlyAtFiveDensities() = atFiveDensities { host ->
        val id = "light.kitchen"
        val nowSec = clockMs / 1000.0
        store.putLocal(EntityState(id, "on", mapOf("friendly_name" to "Kitchen Pendant"), lastChanged = nowSec - 2100))
        for (info in listOf("name", "last-changed", "last-updated", "none")) {
            val v = TileCardView(
                ctx(host),
                card("""{"type":"custom:mushroom-entity-card","entity":"$id","secondary_info":"$info"}"""),
            )
            show(host, v)
            assertTrue("$info card sized", v.width > 0 && v.height > 0)
            if (info == "none") {
                assertEquals(View.GONE, v.stateView.visibility)
            } else {
                assertEquals(View.VISIBLE, v.stateView.visibility)
                assertTrue("$info title above secondary", v.titleView.bottom <= v.stateView.top + 2)
                assertTrue("$info secondary inside card", v.stateView.bottom <= v.height)
            }
        }
    }

    // ---- 4. Compat routing: claimed stay native, odd values stay island ----

    @Test fun claimedOptionsRouteNativeAndOddValuesRouteToIsland() {
        for (nativeJson in listOf(
            """{"type":"custom:mushroom-number-card","entity":"number.a","display_mode":"buttons"}""",
            """{"type":"custom:mushroom-fan-card","entity":"fan.a","icon_animation":true}""",
            """{"type":"custom:mushroom-fan-card","entity":"fan.a","layout":"vertical","icon_animation":true}""",
            """{"type":"custom:mushroom-entity-card","entity":"light.a","secondary_info":"name"}""",
            """{"type":"custom:mushroom-entity-card","entity":"light.a","secondary_info":"last-changed"}""",
            """{"type":"custom:mushroom-entity-card","entity":"light.a","secondary_info":"last-updated"}""",
            """{"type":"custom:mushroom-entity-card","entity":"light.a","secondary_info":"none"}""",
        )) {
            val c = card(nativeJson)
            assertFalse("$nativeJson should be native: ${c.compat.reasons}", c.inIsland(IslandScripts.ANY))
        }
        for (islandJson in listOf(
            """{"type":"custom:mushroom-number-card","entity":"number.a","display_mode":"box"}""",
            """{"type":"custom:mushroom-fan-card","entity":"fan.a","icon_animation":"yes"}""",
            """{"type":"custom:mushroom-entity-card","entity":"light.a","secondary_info":"bogus"}""",
        )) {
            val c = card(islandJson)
            assertTrue("$islandJson should route to island", c.inIsland(IslandScripts.ANY))
        }
    }
}
