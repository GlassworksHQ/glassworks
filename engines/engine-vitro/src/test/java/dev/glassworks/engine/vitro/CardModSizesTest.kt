/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** A `card_mod` template that sets Home Assistant's text sizes (#5488): the card's texts take them, not only its title. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1440dp-h720dp-mdpi")
class CardModSizesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply { putLocal(EntityState("sensor.hall", "21", mapOf("friendly_name" to "Hall"))) }

    /** What Home Assistant is asked, and still answers. */
    private val open = ArrayList<(String) -> Unit>()
    private var asked = 0

    private val mod = """"card_mod":{"style":"ha-card { --ha-font-size-m: {{ states('sensor.size') }}; }"}"""
    private val tile = """{"type":"tile","entity":"sensor.hall",$mod}"""

    private fun page(cards: String = tile): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(subscribeTemplate = { _, send -> asked++; open += send; { open -= send } })
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"home","path":"home","cards":[$cards]},
            {"title":"other","path":"other","cards":[{"type":"markdown","content":"Other"}]}]}""")), "home")
        activity.setContentView(vv)
        settle(vv)
        return vv
    }

    private fun settle(vv: VitroView, ms: Long = 0) {
        ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
        repeat(2) {
            vv.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1440, 720)
            ShadowLooper.idleMainLooper()
        }
    }

    private fun VitroView.answer(size: String?, ms: Long = 1_000, selector: String = "ha-card") {
        val css = if (size == null) "$selector { }" else "$selector { --ha-font-size-m: $size; }"
        open.toList().forEach { it(css) }
        settle(this, ms)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun VitroView.name() = all(viewCache[0]!!).filterIsInstance<TextView>().first { it.text.toString() == "Hall" }.textSize

    @Test fun theTextsTakeAnAnswersSizeAndTheViewIsBuiltOnce() {
        val vv = page()
        assertEquals(14f, vv.name(), 0.05f)
        val first = vv.viewCache[0]
        vv.answer("20px")
        assertEquals(20f, vv.name(), 0.05f)
        val second = vv.viewCache[0]
        assertNotSame(first, second)
        assertEquals("the card built again asks again", 2, asked)
        vv.answer("20px", 60_000)
        assertSame("and hears the same: nothing to build", second, vv.viewCache[0])
        assertEquals(1, open.size)
    }

    @Test fun anAnswerThatDrawsTheSameBuildsNothing() {
        val vv = page()
        val first = vv.viewCache[0]
        for (same in listOf("14px", "1rem", null, "nonsense")) {
            vv.answer(same, 40_000)
            assertSame(same, first, vv.viewCache[0])
        }
    }

    @Test fun theSizeGoesWithTheAnswer() {
        val vv = page()
        vv.answer("20px")
        vv.answer(null, 40_000)
        assertEquals(14f, vv.name(), 0.05f)
    }

    /** A sensor's value as the size: the last one is drawn, and the view isn't built for each. */
    @Test fun aSizeThatKeepsChangingBuildsTheViewNowAndThen() {
        val vv = page()
        for (px in 15..24) vv.answer("${px}px", 1_000)
        assertEquals("built with the first, and once more at most", true, asked <= 3)
        vv.answer("30px", 40_000)
        assertEquals(30f, vv.name(), 0.05f)
    }

    @Test fun aLaterBuildHasTheSizeFromTheStart() {
        val vv = page()
        vv.answer("20px")
        vv.navigateToView("other")
        settle(vv)
        vv.keptViews.drop(0)
        settle(vv)
        assertNull(vv.viewCache[0])
        vv.navigateToView("home")
        settle(vv)
        assertEquals("before Home Assistant answers", 20f, vv.name(), 0.05f)
    }

    @Test fun aViewOffTheScreenIsBuiltForItsNextVisit() {
        val vv = page()
        val first = vv.viewCache[0]
        vv.navigateToView("other")
        // The answer was on its way as the view left.
        val answers = open.toList()
        vv.answer("20px")
        answers.forEach { it("ha-card { --ha-font-size-m: 20px; }") }
        settle(vv, 1_000)
        vv.navigateToView("home")
        settle(vv)
        vv.answer("20px")
        assertEquals(20f, vv.name(), 0.05f)
        assertNotSame(first, vv.viewCache[0])
    }

    /** The card that comes is built with the new size. The one that was there still has the old. */
    @Test fun anotherCardWithTheTemplateLeavesTheFirstOneWaiting() {
        val filter = """{"type":"entity-filter","entities":["sensor.late"],"state_filter":["on"],"show_empty":false,"card":{"type":"vertical-stack","cards":[$tile]}}"""
        val vv = page("$tile,$filter")
        fun names() = all(vv.viewCache[0]!!).filterIsInstance<TextView>().filter { it.text.toString() == "Hall" }.map { it.textSize }
        vv.answer("20px")
        assertEquals(listOf(20f), names())
        // The view was just built: the next size waits.
        vv.answer("24px")
        val before = asked
        store.putLocal(EntityState("sensor.late", "on", emptyMap()))
        settle(vv, 1_000)
        assertEquals("the second card is there", listOf(20f, 24f), names())
        assertEquals("and asks for itself", before + 1, asked)
        vv.answer("24px")
        assertEquals(listOf(20f, 24f), names())
        settle(vv, 40_000)
        assertEquals(listOf(24f, 24f), names())
    }

    /** A stack has no `ha-card`: only a rule for `:host` is about it, as in Home Assistant. */
    @Test fun aStacksTemplateReachesTheCardsInIt() {
        val vv = page("""{"type":"vertical-stack",$mod,"cards":[{"type":"tile","entity":"sensor.hall"}]}""")
        val first = vv.viewCache[0]
        vv.answer("20px")
        assertSame(first, vv.viewCache[0])
        vv.answer("20px", selector = ":host")
        assertEquals(20f, vv.name(), 0.05f)
    }

    @Test fun itWaitsForAFinger() {
        val vv = page()
        val first = vv.viewCache[0]
        vv.session!!.stateDraws.touched(true)
        vv.answer("20px", 5_000)
        assertSame(first, vv.viewCache[0])
        vv.session!!.stateDraws.touched(false)
        settle(vv, 1_000)
        assertEquals(20f, vv.name(), 0.05f)
    }

    @Test fun whatSomebodyTypedStays() {
        store.putLocal(EntityState("todo.list", "0", mapOf("friendly_name" to "List", "supported_features" to 127)))
        val vv = page("""$tile,{"type":"todo-list","entity":"todo.list"}""")
        fun field() = all(vv.viewCache[0]!!).filterIsInstance<EditText>().first()
        val before = field()
        before.setText("Mi")
        vv.answer("20px", 20_000)
        assertNotSame(before, field())
        assertEquals("Mi", field().text.toString())
        assertEquals(20f, vv.name(), 0.05f)
    }
}
