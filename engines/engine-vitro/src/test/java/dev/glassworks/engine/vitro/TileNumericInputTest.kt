package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** The tile's `numeric-input` feature: its number and unit in a right-to-left page (#3464). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h800dp-port-mdpi")
class TileNumericInputTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = mutableListOf<String>()
    private val ctx by lazy {
        testContext(activity, store, session = testSession(store,
            callServiceThen = { domain, service, data, _, done -> calls += "$domain.$service $data"; done(true) }))
    }
    private val language = HaLocale.current

    @After fun restore() = HaLocale.set(language, notify = false)

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) List(v.childCount) { all(v.getChildAt(it)) }.flatten() else emptyList()

    private fun tile(state: String, unit: String, style: String, vararg attributes: Pair<String, Any?>): View {
        store.putLocal(EntityState("number.level", state, mapOf("min" to 10, "max" to 30, "step" to 0.5, "unit_of_measurement" to unit) + attributes))
        val view = TileCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type": "tile", "entity": "number.level", "features": [{"type": "numeric-input", "style": "$style"}]}""")))
        activity.setContentView(view, FrameLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT))
        showWindow(activity.window.decorView)
        idle()
        return view
    }

    private inline fun <reified T : View> shown(v: View) = all(v).filterIsInstance<T>().filter { it.isShown }

    @Test
    fun aRightToLeftPagePutsTheUnitLeftOfTheNumber() {
        fun unitIsLeft(unit: String): Boolean {
            // The feature's value, not the tile's state line.
            val v = shown<TextView>(tile("20", unit, "buttons")).last { "20" in it.text && unit in it.text }
            val text = v.layout.text.toString()
            fun left(c: Char) = FloatArray(4).also { b -> text.indexOf(c).let { v.layout.fillCharacterBounds(it, it + 1, b, 0) } }[0]
            return left(unit[0]) < left('2')
        }
        for (unit in listOf("%", "\u00B0C", "W")) {
            HaLocale.set(language, notify = false)
            assertFalse("English $unit", unitIsLeft(unit))
            HaLocale.set(language.copy(language = "he"), notify = false)
            assertTrue("Hebrew $unit", unitIsLeft(unit))
        }
    }
}
