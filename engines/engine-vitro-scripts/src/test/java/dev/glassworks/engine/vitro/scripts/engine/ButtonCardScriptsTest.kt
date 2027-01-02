/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.scripts.engine

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.compat.CardRoute
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.scripts.ScriptCards
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ErrorCardView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.scripts.LocalLink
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** button-cards with JavaScript, drawn by Vitro with the real engine ([LocalLink] in place of its process). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class ButtonCardScriptsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val watched = LinkedHashSet<String>()
    private var watchedAll = 0
    private val opened = ArrayList<String>()
    private var user = JSONObject("""{"id":"u1","name":"Anna","is_admin":true}""")
    private val link = LocalLink()
    private val ctx by lazy { context() }

    private fun context() = VitroCardContext(
        context = activity, haBase = "http://192.0.2.10:8123", store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { null }, haUser = { user }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = { opened += it }, fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} }, watchEntity = { watched += it }, watchAllEntities = { watchedAll++ },
    )

    @Before fun on() { on(link) }
    @After fun off() = reset()

    private fun on(link: LocalLink) {
        ScriptCards.provider = { _, states -> VitroScripts.Runner(link, states) }
        start(EngineSettings(emptyList(), 1f, false, cardScripts = true))
    }

    // ScriptCards' own start and reset are the engine module's.
    private fun start(settings: EngineSettings) { internal("start", EngineSettings::class.java).invoke(ScriptCards, settings) }
    private fun reset() { internal("reset").invoke(ScriptCards) }
    private fun internal(name: String, vararg types: Class<*>) = ScriptCards::class.java.declaredMethods.single { it.name.startsWith(name) && it.parameterTypes.contentEquals(types) }.apply { isAccessible = true }

    private fun put(id: String, state: String, attributes: Map<String, Any?> = mapOf("friendly_name" to "Lamp")) {
        store.putLocal(EntityState(id, state, attributes, 1.0, 1.0))
    }

    private fun config(json: String): CardConfig = LovelaceParser.parseCard(JSONObject(json).put("type", "custom:button-card"))
    private fun card(json: String): CustomButtonCardView = CustomButtonCardView(ctx, config(json)).also { activity.addContentView(it, ViewGroup.LayoutParams(300, 200)) }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!done()) {
            if (System.nanoTime() > end) throw AssertionError("never: $what")
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(2)
        }
    }

    private fun CustomButtonCardView.tap() {
        measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY)); layout(0, 0, 300, 200)
        val at = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) android.view.MotionEvent.obtain(at, at + 20, action, 150f, 60f, 0).let { dispatchTouchEvent(it); it.recycle() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun View.texts(): List<String> = when {
        visibility != View.VISIBLE -> emptyList()
        this is TextView -> listOf(text.toString())
        this is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).texts() }
        else -> emptyList()
    }

    private fun View.shows(vararg texts: String) = until("${texts.toList()}, but ${texts()}") { texts() == texts.toList() }
    private fun View.find(text: String): TextView? = when {
        this is TextView && this.text.toString() == text -> this
        this is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).find(text) }
        else -> null
    }

    @Test fun `texts, a custom field and colors follow the states their scripts read`() {
        put("light.a", "on"); put("sensor.t", "21")
        val card = card("""{"entity":"light.a","show_label":true,"name":"[[[ return entity.state === 'on' ? 'Shines' : 'Dark' ]]]",
            "label":"[[[ return states['sensor.t'].state + ' C' ]]]","custom_fields":{"n":"[[[ return 0 ]]]"},
            "styles":{"name":[{"color":"[[[ return entity.state === 'on' ? '#ff0000' : '#0000ff' ]]]"}]}}""")
        card.shows("Shines", "21 C", "0")
        assertEquals(0xFFFF0000.toInt(), card.find("Shines")!!.currentTextColor)
        put("light.a", "off")
        card.shows("Dark", "21 C", "0")
        assertEquals(0xFF0000FF.toInt(), card.find("Dark")!!.currentTextColor)
        put("sensor.t", "22")
        card.shows("Dark", "22 C", "0")
        assertEquals("what only a script names is followed", setOf("light.a", "sensor.t"), watched)
    }

    @Test fun `only the cards whose states changed run again`() {
        repeat(20) { put("light.l$it", "on") }
        put("sensor.shared", "1")
        val cards = List(20) { card("""{"entity":"light.l$it","name":"[[[ return entity.state + states['sensor.shared'].state ]]]"}""") }
        cards.forEach { it.shows("on1") }
        val before = link.runs.get()
        put("light.l7", "off")
        cards[7].shows("off1")
        assertEquals(1, link.runs.get() - before)
        put("sensor.unrelated", "1"); put("light.l7", "on")
        cards[7].shows("on1")
        assertEquals(2, link.runs.get() - before)
        put("sensor.shared", "2")
        cards.forEachIndexed { i, c -> c.shows("on2") }
        assertEquals(22, link.runs.get() - before)
        assertEquals("one process for all of them", 1, link.opened.get())
    }

    @Test fun `nothing for a text is no text, as in button-card`() {
        put("light.a", "on")
        for (nothing in listOf("undefined", "null", "''", "0", "false")) {
            card("""{"entity":"light.a","show_label":true,"name":"[[[ return $nothing ]]]","label":"[[[ return $nothing ]]]","custom_fields":{"f":"x"}}""").shows("x")
        }
        // `state_display`: only undefined leaves the state's own words.
        val own = card("""{"entity":"light.a","show_state":true,"show_name":false,"state_display":"[[[ return ]]]","custom_fields":{"f":"x"}}""")
        until("its own words: ${own.texts()}") { own.texts().size == 2 }
        card("""{"entity":"light.a","show_state":true,"show_name":false,"state_display":"[[[ return null ]]]","custom_fields":{"f":"x"}}""").shows("x")
        // A custom field shows all but undefined and null.
        card("""{"entity":"light.a","show_name":false,"custom_fields":{"a":"[[[ return false ]]]","b":"[[[ return null ]]]","c":"[[[ return 7 ]]]"}}""").shows("false", "7")
    }

    @Test fun `a script in an option that isn't used never runs`() {
        put("light.a", "on")
        card("""{"entity":"light.a","show_name":false,"label":"[[[ throw 1 ]]]","state_display":"[[[ throw 1 ]]]","name":"[[[ throw 1 ]]]","show_icon":false,"icon":"[[[ throw 1 ]]]",
            "custom_fields":{"f":"x"}}""").shows("x")
        val named = card("""{"entity":"light.a","name":"[[[ throw 1 ]]]","state":[{"value":"on","name":"From the state","styles":{"name":[{"color":"red"}]}}],
            "styles":{"name":[{"color":"[[[ throw 1 ]]]"}]},"custom_fields":{"f":"x"}}""")
        named.shows("From the state", "x")
        put("light.a", "off")
        until("the error card") { named.errorShows() }
    }

    private fun ViewGroup.errorShows() = (0 until childCount).any { getChildAt(it).let { v -> v is ErrorCardView && v.visibility == View.VISIBLE } }

    @Test fun `a script that throws shows the error card until its states change`() {
        put("light.a", "on")
        val card = card("""{"entity":"light.a","name":"[[[ return states['sensor.late'].state ]]]"}""")
        until("the error card") { card.errorShows() }
        assertEquals(CardRoute.NATIVE, config("""{"entity":"light.a","name":"[[[ return states['sensor.late'].state ]]]"}""").compat.route)
        put("sensor.late", "here")
        card.shows("here")
        assertFalse(card.errorShows())
    }

    @Test fun `what only a browser can run or show makes it a web card`() {
        put("light.a", "on", mapOf("access_token" to "abc", "friendly_name" to "Lamp"))
        for (script in listOf("return '<b>x</b>'", "return 'a &hearts; b'", "return document.title", "return hass.callService('light', 'toggle')", "return entity.attributes.access_token",
            "entity.state = 'x'; return 1", "Array.prototype.sum = () => 1; return 1", "variables.seen = 1; return 1", "return eval('1')", "return 1n << 2000000n",
            "return new Intl.NumberFormat().format(1)", "for (;;);", "return { type: 'x' }", "return helpers.formatTime(1)", "return html`x`", "return '[[[[x]]]]'", "return (")) {
            val config = config("""{"entity":"light.a","name":"[[[ $script ]]]"}""")
            assertEquals(script, CardRoute.NATIVE, config.compat.route)
            val parent = FrameLayout(activity).also { activity.addContentView(it, ViewGroup.LayoutParams(300, 200)) }
            parent.addView(CustomButtonCardView(ctx, config))
            until(script) { config.compat.route == CardRoute.ISLAND }
            assertEquals("a reason without the script's own words", 1, config.compat.reasons.size)
            assertFalse(script in config.compat.reasons[0])
        }
    }

    /** An older answer that's drawn once a newer one was judged isn't "the last one": that one waits, and the same again has to let it go. */
    @Test fun `an answer that waits is let go by the same one without a gap`() {
        put("light.a", "1")
        val card = card("""{"entity":"light.a","name":"[[[ return entity.state !== '2' ? 'one' : typeof states['sensor.late'] === 'x' ? 'never' : 'two' ]]]"}""")
        card.shows("one")
        fun ran(what: () -> Unit) {
            val before = link.runs.get()
            what()
            val end = System.nanoTime() + 5_000_000_000
            while (link.runs.get() == before && System.nanoTime() < end) Thread.sleep(2)
            assertTrue("it ran", link.runs.get() > before)
            Thread.sleep(150) // and was judged: the main thread has done nothing of it yet
        }
        ran { put("light.a", "1b") }
        ran { put("light.a", "2") }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("it waits for sensor.late", listOf("one"), card.texts())
        ran { put("sensor.late", "here") }
        shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
        assertEquals(listOf("two"), card.texts())
    }

    /** As when an action fails: what it would have made is gone before the scripts have run for it, but the card was drawn with it meanwhile. */
    @Test fun `a state that's back before the scripts ran is drawn again`() {
        val hold = java.util.concurrent.atomic.AtomicReference<CountDownLatch?>()
        val busy = LocalLink { hold.get()?.await(10, TimeUnit.SECONDS) }
        reset(); on(busy)
        put("light.a", "on"); put("light.b", "on")
        val card = card("""{"entity":"light.a","name":"[[[ return 'Always' ]]]","show_state":true,"styles":{"card":[{"height":"50vh"}]}}""")
        card.shows("Always", "On")
        val other = card("""{"entity":"light.b","name":"[[[ return entity.state ]]]"}""")
        other.shows("on")
        val was = store["light.a"]!!
        hold.set(CountDownLatch(1))
        val before = busy.runs.get()
        put("light.b", "off")
        val end = System.nanoTime() + 5_000_000_000
        while (busy.runs.get() == before && System.nanoTime() < end) Thread.sleep(2)
        put("light.a", "off")
        shadowOf(Looper.getMainLooper()).idle()
        card.viewportChanged()
        assertEquals("drawn by a resize", listOf("Always", "Off"), card.texts())
        store.putLocal(was)
        shadowOf(Looper.getMainLooper()).idle()
        hold.getAndSet(null)!!.countDown()
        card.shows("Always", "On")
    }

    /** Every answer is judged on the one thread the scripts' answers come on. */
    @Test fun `an answer with brackets by the ten thousand holds up no other card`() {
        put("light.a", "on")
        val many = listOf("'['.repeat(60000)", "'['.repeat(60000) + ')'.repeat(60000)", "'[[[' + ']'.repeat(60000) + 'x]]]'", "'[[[' + ']]] '.repeat(20000)")
        for (answer in many) for (place in listOf(""""name":"[[[ return $answer ]]]"""", """"styles":{"name":[{"color":"[[[ return $answer ]]]"}]}""")) {
            val from = System.nanoTime()
            activity.addContentView(CustomButtonCardView(ctx, config("""{"entity":"light.a",$place}""")), ViewGroup.LayoutParams(300, 200))
            card("""{"entity":"light.a","name":"[[[ return 'next' + entity.state ]]]"}""").shows("nexton")
            assertTrue("$answer took ${(System.nanoTime() - from) / 1_000_000} ms", System.nanoTime() - from < 4_000_000_000L)
        }
    }

    /** Whatever goes wrong as an answer is judged, the card is told. It would wait for good. */
    @Test fun `an answer that can't be judged makes it a web card`() {
        put("light.a", "on")
        val config = config("""{"entity":"light.a","custom_fields":{"n":"[[[ return entity.state ]]]"}}""")
        val card = CustomButtonCardView(ctx, config)
        config.raw.put("custom_fields", "gone")
        FrameLayout(activity).also { activity.addContentView(it, ViewGroup.LayoutParams(300, 200)) }.addView(card)
        until("it left") { config.compat.route == CardRoute.ISLAND }
    }

    @Test fun `icons and colors Vitro can't show make it a web card, others don't`() {
        put("light.a", "on")
        fun routed(json: String): CardRoute {
            val config = config(json)
            val before = link.runs.get()
            activity.addContentView(CustomButtonCardView(ctx, config), ViewGroup.LayoutParams(300, 200))
            until("it ran") { link.runs.get() > before }
            repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(2) }
            return config.compat.route
        }
        assertEquals(CardRoute.NATIVE, routed("""{"entity":"light.a","icon":"[[[ return 'mdi:lamp' ]]]"}"""))
        assertEquals(CardRoute.NATIVE, routed("""{"entity":"light.a","icon":"[[[ return ]]]"}"""))
        assertEquals(CardRoute.ISLAND, routed("""{"entity":"light.a","icon":"[[[ return 'fancy:lamp' ]]]"}"""))
        assertEquals(CardRoute.NATIVE, routed("""{"entity":"light.a","styles":{"icon":[{"color":"[[[ return 'var(--accent-color)' ]]]"}]}}"""))
    }

    @Test fun `a script can't have Vitro fetch an address`() {
        put("light.a", "on")
        for (value in listOf("url(https://192.0.2.9/?' + entity.state + ')", "URL( //192.0.2.9/x )", "var(--none, url(https://192.0.2.9/x))", "image-set(/a.png 1x)",
            "u' + String.fromCharCode(92) + '72l(https:' + '/' + '/192.0.2.9/x)", "red; background: url(https://192.0.2.9/x)")) {
            for (property in listOf("background", "background-color", "color")) {
                val config = config("""{"entity":"light.a","styles":{"card":[{"$property":"[[[ return '$value' ]]]"}]}}""")
                activity.addContentView(CustomButtonCardView(ctx, config), ViewGroup.LayoutParams(300, 200))
                until("$property: $value") { config.compat.route == CardRoute.ISLAND }
            }
        }
    }

    @Test fun `places Vitro doesn't run stay with the browser`() {
        for (json in listOf(
            """{"entity":"[[[ return 'light.a' ]]]"}""", """{"color":"[[[ return 'red' ]]]"}""", """{"name":"[[[ return 1 ]]]","tap_action":{"action":"[[[ return 'toggle' ]]]"}}""",
            """{"state":[{"value":"on","name":"[[[ return 1 ]]]"}]}""", """{"styles":{"icon":[{"width":"[[[ return '20px' ]]]"}]}}""", """{"entity_picture":"[[[ return '/a.png' ]]]"}""",
            """{"name":"[[[ return new Date() ]]]","update_timer":"1s"}""", """{"name":"[[[ return 1 ]]]","group_expand":true}""",
            """{"entity":"timer.tea","label":"[[[ return Date.now() ]]]","show_label":true}""", """{"entity":"timer.tea","show_state":true,"state_display":"[[[ return ]]]"}""", """{"custom_fields":{"a":{"card":{"type":"markdown","content":"[[[ return 1 ]]]"}}}}""",
        )) assertEquals(json, CardRoute.ISLAND, config(json).compat.route)
    }

    @Test fun `with the setting off nothing changes and nothing starts`() {
        reset()
        val threads = Thread.getAllStackTraces().keys
        VitroScripts.register()
        start(EngineSettings(emptyList(), 1f, false))
        put("light.a", "on")
        val json = """{"entity":"light.a","name":"[[[ return entity.state ]]]"}"""
        assertEquals(CardRoute.ISLAND, config(json).compat.route)
        assertEquals(listOf("button-card JavaScript templates (`[[[ ]]]`) in `name`"), config(json).compat.reasons)
        // Without the card's own script among the resources it's drawn all the same: its text as it stands, as ever.
        val card = card(json)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("[[[ return entity.state ]]]"), card.texts())
        assertEquals(emptyList<Any>(), shadowOf(activity.application).boundServiceConnections)
        assertNull("no service asked for", shadowOf(activity.application).nextStartedService)
        assertEquals(0, link.opened.get())
        assertEquals(emptyList<Thread>(), (Thread.getAllStackTraces().keys - threads).filter { it.name.startsWith("scripts") })
    }

    @Test fun `the main thread never waits for a script`() {
        put("light.a", "on")
        val hold = CountDownLatch(1)
        val slow = LocalLink { if (Thread.currentThread() !== Looper.getMainLooper().thread) hold.await(10, TimeUnit.SECONDS) }
        reset(); on(slow)
        val card = card("""{"entity":"light.a","name":"[[[ return entity.state ]]]"}""")
        until("it asked") { slow.runs.get() == 1 }
        val from = System.nanoTime()
        repeat(50) { put("light.a", "s$it"); shadowOf(Looper.getMainLooper()).idle() }
        assertTrue("${(System.nanoTime() - from) / 1_000_000} ms", System.nanoTime() - from < 2_000_000_000)
        assertEquals("it follows its entity without them", listOf("Lamp"), card.texts())
        hold.countDown()
        card.shows("s49")
        assertFalse("nothing of it ran on the main thread", Looper.getMainLooper().thread in slow.threads)
        assertTrue("the changes in between weren't each run: ${slow.runs}", slow.runs.get() <= 4)
    }

    @Test fun `a late answer never takes the place of a newer one`() {
        put("light.a", "0")
        val seen = ArrayList<String>()
        val card = card("""{"entity":"light.a","show_state":false,"name":"[[[ return entity.state ]]]"}""")
        card.shows("0")
        for (i in 1..200) {
            put("light.a", "$i")
            if (i % 7 == 0) Thread.sleep(1)
            shadowOf(Looper.getMainLooper()).idle()
            card.texts().singleOrNull()?.let { if (seen.lastOrNull() != it) seen += it }
        }
        card.shows("200")
        assertEquals(seen.map(String::toInt).sorted(), seen.map(String::toInt))
    }

    @Test fun `a card that's built again starts with its last look, and one off the page runs nothing`() {
        put("light.a", "on")
        val json = """{"entity":"light.a","name":"[[[ return 'is ' + entity.state ]]]"}"""
        val first = card(json)
        first.shows("is on")
        assertEquals("before any answer", listOf("is on"), CustomButtonCardView(ctx, config(json)).texts())
        (first.parent as ViewGroup).removeView(first)
        val runs = link.runs.get()
        put("light.a", "off")
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(2) }
        assertEquals(runs, link.runs.get())
        activity.addContentView(first, ViewGroup.LayoutParams(300, 200))
        first.shows("is off")
    }

    @Test fun `a card waits for a state only its script names, and for who the user is`() {
        put("light.a", "on")
        user = JSONObject()
        val named = card("""{"entity":"light.a","name":"[[[ return 'Hi ' + user.name ]]]"}""")
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(2) }
        assertEquals(listOf("Lamp"), named.texts())
        card("""{"entity":"light.a","name":"[[[ return entity.state ]]]"}""").shows("on") // one that doesn't ask who it is needn't wait
        user = JSONObject("""{"id":"u1","name":"Bo"}""")
        named.shows("Hi Bo")
        val late = card("""{"entity":"light.a","name":"[[[ return states['sensor.x'] ? states['sensor.x'].state : 'nothing' ]]]"}""")
        until("it asked for it") { "sensor.x" in watched }
        repeat(10) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(2) }
        assertEquals("nothing wrong shows meanwhile", emptyList<String>(), late.texts())
        put("sensor.x", "5")
        late.shows("5")
        // One that never comes isn't waited for forever, nor again at every change.
        val never = card("""{"entity":"light.a","name":"[[[ return entity.state + typeof states['sensor.never'] ]]]"}""")
        never.shows("onundefined")
        put("light.a", "off")
        val from = shadowOf(Looper.getMainLooper()).lastScheduledTaskTime
        never.shows("offundefined")
        assertNotNull(from)
    }

    @Test fun `a color script that gives nothing takes the color away, button-card's own too`() {
        put("light.a", "on")
        fun icon(styles: String, more: String = "") = card("""{"entity":"light.a","name":"x","icon":"mdi:lamp",$more"styles":{$styles}}""").also { it.shows("x") }
            .let { c -> all(c).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().first().tintColor }
        val own = icon(""""name":[{"color":"[[[ return 'red' ]]]"}]""")
        val text = icon(""""icon":[{"color":"var(--primary-text-color)"}],"name":[{"color":"[[[ return 'red' ]]]"}]""")
        assertTrue("a light that's on has a color of its own", own != text)
        for (nothing in listOf("return", "return null", "return ''", "if (entity.state === 'off') return 'red'")) {
            assertEquals(nothing, text, icon(""""icon":[{"color":"[[[ $nothing ]]]"}]"""))
        }
        // `color_type: card`: no background but the card's.
        val filled = card("""{"entity":"light.a","name":"a","color_type":"card","styles":{"name":[{"color":"[[[ return 'red' ]]]"}]}}""").also { it.shows("a") }
        val plain = card("""{"entity":"light.a","name":"b","color_type":"card","styles":{"card":[{"background-color":"[[[ return ]]]"}]}}""").also { it.shows("b") }
        fun fill(c: CustomButtonCardView) = all(c).filterIsInstance<dev.glassworks.engine.vitro.ui.CardSurface>().first().activeCardMod.backgroundColor
        assertNotNull(fill(filled))
        assertNull(fill(plain))
    }

    @Test fun `blanks and line breaks in a text are one space, as a browser shows them`() {
        put("light.a", "on")
        card("""{"entity":"light.a","name":"[[[ return `\n  first\n\t second\n` ]]]"}""").shows("first second")
        card("""{"entity":"light.a","name":"  a \n b  "}""").shows("a b")
        card("""{"entity":"light.a","name":"[[[ return 'a  \\n b' ]]]","styles":{"name":[{"white-space":"pre-line"}]}}""").shows("a\nb")
        card("""{"entity":"light.a","name":"[[[ return 'a  b' ]]]","styles":{"name":[{"white-space":"pre"}]}}""").shows("a  b")
        card("""{"entity":"light.a","name":"[[[ return 'a&nbsp;&nbsp;b' ]]]"}""").shows("a\u00A0\u00A0b")
    }

    @Test fun `a list shows as Lit renders it`() {
        put("light.a", "on")
        card("""{"entity":"light.a","show_label":true,"show_name":false,"label":"[[[ return ['a', 'b', null, ['c', undefined, false], 1] ]]]","custom_fields":{"f":"[[[ return new Set(['x', 'y']) ]]]","g":"[[[ return ['<b>', '&amp;'] ]]]"}}""")
            .shows("abcfalse1", "xy", "<b>&amp;")
        // Beside a name the state is one text with it, where a list has its commas: that's for the browser.
        val joined = config("""{"entity":"light.a","layout":"name_state","show_state":true,"name":"n","state_display":"[[[ return ['a', 'b'] ]]]"}""")
        activity.addContentView(CustomButtonCardView(ctx, joined), ViewGroup.LayoutParams(300, 200))
        until("it left") { joined.compat.route == CardRoute.ISLAND }
    }

    @Test fun `a script that goes through all states waits until Home Assistant has sent them`() {
        put("light.a", "on")
        val card = card("""{"entity":"light.a","name":"[[[ return Object.values(states).filter((s) => s.state === 'on').length + ' on' ]]]"}""")
        until("it asked") { link.runs.get() > 0 }
        repeat(60) { shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS); Thread.sleep(1) }
        assertEquals("a count of some is wrong", listOf("Lamp"), card.texts())
        put("light.b", "on"); put("light.c", "on")
        store.markSnapshot(emptySet())
        card.shows("3 on")
    }

    /** The states come, then the answer they make: what was worked out without them never shows in between. */
    @Test fun `no error card and no partial count shows before the right answer`() {
        val gate = java.util.concurrent.atomic.AtomicReference<CountDownLatch?>()
        reset(); on(LocalLink { gate.get()?.await(10, TimeUnit.SECONDS) })
        put("light.a", "on")
        val late = card("""{"entity":"light.a","name":"[[[ return states['sensor.late'].state ]]]"}""")
        val count = card("""{"entity":"light.a","name":"[[[ return Object.values(states).filter((s) => s.state === 'on').length + ' on' ]]]"}""")
        until("they asked") { "sensor.late" in watched && watchedAll > 0 }
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(2) }
        shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)
        gate.set(CountDownLatch(1)) // the next runs take a while
        put("sensor.late", "here"); put("light.b", "on"); put("light.c", "on")
        store.markSnapshot(emptySet())
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.MILLISECONDS); Thread.sleep(2)
            assertFalse("an error card", late.errorShows())
            assertEquals(listOf("Lamp", "Lamp"), late.texts() + count.texts())
        }
        gate.getAndSet(null)!!.countDown()
        late.shows("here"); count.shows("3 on")
    }

    /** As on a Shelly XL: once all states are there, going through them in a new process takes longer than a second. */
    @Test fun `a count of some never shows, however long the right one takes`() {
        val gate = java.util.concurrent.atomic.AtomicReference<CountDownLatch?>()
        reset(); on(LocalLink { gate.get()?.await(10, TimeUnit.SECONDS) })
        put("light.a", "on")
        val count = card("""{"entity":"light.a","name":"[[[ return Object.values(states).filter((s) => s.state === 'on').length + ' on' ]]]"}""")
        until("it asked") { watchedAll > 0 }
        gate.set(CountDownLatch(1))
        put("light.b", "on"); put("light.c", "on")
        store.markSnapshot(emptySet())
        shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)
        repeat(50) { shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS); Thread.sleep(1); assertEquals("after ${it * 100} ms", listOf("Lamp"), count.texts()) }
        gate.getAndSet(null)!!.countDown()
        count.shows("3 on")
    }

    /** A new process takes seconds on a slow panel. */
    @Test fun `until its scripts answer a card shows its icon and name, and its actions work`() {
        put("light.a", "on")
        val gate = CountDownLatch(1)
        reset(); on(LocalLink { gate.await(10, TimeUnit.SECONDS) })
        val json = """{"entity":"light.a","show_label":true,"show_state":true,"name":"[[[ return 'Room' ]]]","label":"[[[ return 'x' ]]]","icon":"[[[ return 'mdi:lamp' ]]]",
            "custom_fields":{"f":"[[[ return 'own' ]]]","g":"fixed"},"styles":{"icon":[{"color":"[[[ return 'red' ]]]"}]},"tap_action":{"action":"more-info"}}"""
        val card = card(json)
        assertEquals("with the first frame, and what only a script knows is an empty line", listOf("Lamp", "On", "\u00A0", "\u00A0", "fixed"), card.texts())
        card.tap()
        assertEquals(listOf("light.a"), opened)
        assertTrue("its own icon", all(card).any { it is dev.glassworks.engine.vitro.ui.MdiIconView && it.isShown })
        assertFalse(all(card).any { it is TextView && "[[[" in it.text })
        put("light.a", "off")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("it follows its state", "Off", card.texts()[1])
        gate.countDown()
        card.shows("Room", "Off", "x", "own", "fixed")
        // Seen before, it starts with that look, unless its entity is another by now.
        assertEquals(listOf("Room", "Off", "x", "own", "fixed"), CustomButtonCardView(ctx, config(json)).texts())
        (card.parent as ViewGroup).removeView(card)
        put("light.a", "on")
        assertEquals(emptyList<String>(), CustomButtonCardView(ctx, config(json)).texts())
    }

    /** Once the process runs, an answer takes milliseconds: a card that's new to the page waits for that, and not longer than a moment. */
    @Test fun `a card that comes later shows no other words for a blink, and is drawn once for what it shows meanwhile`() {
        put("light.a", "on")
        val gate = java.util.concurrent.atomic.AtomicReference<CountDownLatch?>()
        reset(); on(LocalLink { gate.get()?.await(10, TimeUnit.SECONDS) })
        card("""{"entity":"light.a","name":"[[[ return 'first' ]]]"}""").shows("first")
        gate.set(CountDownLatch(1))
        val card = card("""{"entity":"light.a","name":"[[[ return 'second' ]]]","tap_action":{"action":"more-info"}}""")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(emptyList<String>(), card.texts())
        card.tap()
        assertEquals("nothing to tap yet", emptyList<String>(), opened)
        val name = all(card).filterIsInstance<TextView>().first { it.text.toString() == "Lamp" }
        name.text = "as it was drawn"
        shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)
        assertEquals("shown, and not drawn again", listOf("as it was drawn"), card.texts())
        card.tap()
        assertEquals(listOf("light.a"), opened)
        gate.getAndSet(null)!!.countDown()
        card.shows("second")
    }

    @Test fun `a script that goes from one state to all of them waits for all`() {
        put("light.a", "on")
        val card = card("""{"entity":"light.a","name":"[[[ return states['sensor.first'] ? Object.values(states).length + ' in all' : 'none' ]]]"}""")
        until("it asked") { "sensor.first" in watched }
        shadowOf(Looper.getMainLooper()).idleFor(1_500, TimeUnit.MILLISECONDS)
        put("sensor.first", "x")
        until("it went through all") { watchedAll > 0 }
        repeat(40) { shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS); Thread.sleep(1) }
        assertEquals("2 s after the first wait began", listOf("Lamp"), card.texts())
        put("light.b", "on")
        store.markSnapshot(emptySet())
        card.shows("3 in all")
    }

    @Test fun `new words for a state draw the card again, though the state is the same`() {
        put("light.a", "on", emptyMap())
        val card = card("""{"entity":"light.a","show_label":true,"label":"[[[ return 'x' ]]]"}""")
        until("it's drawn") { "x" in card.texts() }
        // Home Assistant sends the state again after a reconnect, and then the names.
        put("light.a", "on", emptyMap())
        repeat(10) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(2) }
        dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject("""{"entities": [{"ei": "light.a", "en": "Ceiling"}]}"""))
        store.renotifyAll()
        try { until("${card.texts()}") { "Ceiling" in card.texts() } } finally { dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject("""{"entities": []}""")) }
    }

    @Test fun `a script that names very many states has the card follow all of them`() {
        put("light.a", "on")
        store.markSnapshot(emptySet())
        card("""{"entity":"light.a","name":"[[[ let n = 0; for (let i = 0; i < 300; i++) if (states['sensor.s' + i]) n++; return 'n' + n ]]]"}""").shows("n0")
        assertEquals(1, watchedAll)
        assertEquals(emptySet<String>(), watched)
        card("""{"entity":"light.a","name":"[[[ for (const s of Object.values(states)) s.state; return 'all' ]]]"}""").shows("all")
        assertEquals("with all of them no single one is followed", 2 to emptySet<String>(), watchedAll to watched)
    }

    @Test fun `a card waits two seconds for its states at most, however often it runs again`() {
        put("light.a", "0")
        val card = card("""{"entity":"light.a","name":"[[[ return entity.state + typeof states['sensor.Power_Total'] ]]]"}""")
        until("it asked") { "sensor.Power_Total" in watched }
        var waited = 0
        while (card.texts().isEmpty() && waited < 5_000) {
            put("light.a", "${++waited}")
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS); Thread.sleep(3)
            waited += 99
        }
        assertTrue("$waited ms", waited <= 2_200)
    }

    @Test fun `an answer that changes nothing draws nothing`() {
        put("light.a", "on"); put("sensor.power", "1")
        var asked = 0
        val parent = object : FrameLayout(activity) { override fun requestLayout() { asked++; super.requestLayout() } }
        activity.addContentView(parent, ViewGroup.LayoutParams(300, 200))
        val card = CustomButtonCardView(ctx, config("""{"entity":"light.a","name":"[[[ return states['sensor.power'].state > 100 ? 'much' : 'little' ]]]"}"""))
        parent.addView(card)
        card.shows("little")
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            parent.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY)); parent.layout(0, 0, 300, 200)
        }
        fun power(state: Int): Int {
            settle()
            val (before, runs) = asked to link.runs.get()
            put("sensor.power", "$state")
            until("it ran") { link.runs.get() > runs }
            repeat(5) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(2) }
            return asked - before
        }
        for (i in 2..20) assertEquals("no layout for the same look", 0, power(i))
        assertTrue("one for another", power(200) > 0)
        card.shows("much")
        power(1)
        card.shows("little")
    }

    /** A hundred cards that read one state don't each ask for the main thread's time when it says nothing new to them. */
    @Test fun `an answer that says the same again never gets to the main thread`() {
        put("sensor.shared", "1")
        val cards = List(30) { put("light.l$it", "on"); card("""{"entity":"light.l$it","name":"[[[ void states['sensor.shared'].state; return 'Lamp $it ' + entity.state ]]]"}""") }
        cards.forEachIndexed { i, c -> c.shows("Lamp $i on") }
        repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS); Thread.sleep(2) }
        val before = link.runs.get()
        put("sensor.shared", "2")
        val end = System.nanoTime() + 10_000_000_000
        while (link.runs.get() < before + 30 && System.nanoTime() < end) Thread.sleep(5)
        Thread.sleep(300) // the last one's answer
        assertEquals("all ran", 30, link.runs.get() - before)
        assertTrue("nothing waits for the main thread", shadowOf(Looper.getMainLooper()).isIdle)
        // And each still hears of what's new to it: another word, another state with the same words, and the same again after that.
        put("light.l3", "off"); cards[3].shows("Lamp 3 off")
        put("light.l3", "on"); cards[3].shows("Lamp 3 on")
    }

    @Test fun `the same words for another state of the card's draw it again`() {
        put("light.a", "on", mapOf("friendly_name" to "Lamp", "icon" to "mdi:lamp"))
        val card = card("""{"entity":"light.a","name":"[[[ return 'Always' ]]]","show_state":true}""")
        card.shows("Always", "On")
        put("light.a", "off", mapOf("friendly_name" to "Lamp", "icon" to "mdi:lamp"))
        card.shows("Always", "Off")
        put("light.a", "on", mapOf("friendly_name" to "Lamp", "icon" to "mdi:lamp"))
        card.shows("Always", "On")
    }

    @Test fun `a gradient that the card also places is the browser's`() {
        put("light.a", "on")
        val config = config("""{"entity":"light.a","styles":{"card":[{"background":"[[[ return 'linear-gradient' + '(red, blue)' ]]]"},{"background-size":"cover"}]}}""")
        assertEquals(CardRoute.NATIVE, config.compat.route)
        activity.addContentView(CustomButtonCardView(ctx, config), ViewGroup.LayoutParams(300, 200))
        until("it left") { config.compat.route == CardRoute.ISLAND }
    }

    @Test fun `what a script says is never shown, whatever became of it`() {
        put("light.a", "on")
        val json = """{"entity":"light.a","show_label":true,"label":"fixed","name":"[[[ return '<i>x</i>' ]]]","icon":"[[[ return 'mdi:lamp' ]]]","custom_fields":{"f":"[[[ return 1 ]]]"},"styles":{"label":[{"color":"[[[ return 'red' ]]]"}]}}"""
        val config = config(json)
        activity.addContentView(CustomButtonCardView(ctx, config), ViewGroup.LayoutParams(300, 200))
        until("it left") { config.compat.route == CardRoute.ISLAND }
        val again = CustomButtonCardView(ctx, config(json))
        assertEquals(emptyList<String>(), again.texts().filter { "[[[" in it || "return" in it })
        assertTrue("fixed" in again.texts())
        assertFalse(again.texts().toString(), all(again).any { "[[[" in it.contentDescription?.toString().orEmpty() })
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    @Test fun `a process that stops costs a card nothing but time`() {
        put("light.a", "on")
        val card = card("""{"entity":"light.a","name":"[[[ return entity.state ]]]"}""")
        card.shows("on")
        link.kill()
        put("light.a", "off")
        card.shows("off")
        assertEquals(2, link.opened.get())
    }
}
