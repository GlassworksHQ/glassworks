/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** A page with one card that reads its data and a tile under it, whose place says whether anything moved. */
class FirstReadPage(
    version: String?, card: String, private val density: Float = 1f, private val widthDp: Int = 480,
    states: List<EntityState>, dark: Boolean = true, language: String? = null, sections: Boolean = false,
) {
    /** A subscription or question of the card's. */
    class Asked(val type: String, val message: JSONObject, val event: (JSONObject) -> Unit, val failed: (JSONObject?) -> Unit) {
        var ended = false
    }

    val asked = ArrayList<Asked>()
    val watchers = ArrayList<(Boolean) -> Unit>()
    val services = ArrayList<Pair<String, (Boolean) -> Unit>>()
    val opened = ArrayList<String>()
    val store = EntityStore()
    val activity: Activity
    val page: VitroView
    val root: FrameLayout

    /** Where the tile was at each layout, without repeats. */
    val places = ArrayList<Int>()
    private val left = graphWorkLeft()

    init {
        RuntimeEnvironment.setQualifiers((if (language == "he") "ldrtl-" else "") + "w${widthDp}dp-h1600dp-port-${Math.round(density * 160)}dpi")
        activity = Robolectric.buildActivity(Activity::class.java).setup().visible().get()
        for (s in states + EntityState("light.below", "on", mapOf("friendly_name" to "Below"))) store.putLocal(s)
        page = VitroView(activity, store, if (dark) 0xff111111.toInt() else 0xfffafafa.toInt())
        page.darkMode = dark
        val config = JSONObject().apply { version?.let { put("version", it) } }
            .put("unit_system", JSONObject().put("temperature", "°C"))
        page.useTestSession(testSession(
            store = store, haConfig = { config }, haConnected = { true },
            watchConnection = { heard -> watchers += heard; { watchers -= heard } },
            openMoreInfo = { opened += it },
            callServiceThen = { _, service, _, _, done -> services += service to done },
            callWs = { msg, done ->
                asked += Asked(msg.getString("type"), msg, { done(true, it, null) }, { done(false, null, it) })
            },
            subscribeWs = { msg, onEvent, onError ->
                val ask = Asked(msg.getString("type"), msg, onEvent, onError).also(asked::add)
                val end = { ask.ended = true }
                end
            },
            subscribeForecast = { id, type, onForecast ->
                asked += Asked("forecast", JSONObject().put("entity_id", id).put("forecast_type", type), { onForecast(ForecastDay.parseList(it.optJSONArray("forecast"))) }, {})
                val end = {}
                end
            },
        ))
        page.holdFirstBuildForStatesMs = 0
        root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(page)
        val below = """{"type":"tile","entity":"light.below"}"""
        val view = if (sections) """{"type":"sections","max_columns":1,"sections":[{"type":"grid","cards":[$card,$below]}]}"""
        else """{"cards":[{"type":"vertical-stack","cards":[$card,$below]}]}"""
        page.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$view]}""")), null)
        idle()
    }

    fun layout() {
        val w = Math.round(widthDp * density)
        val h = Math.round(1600 * density)
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        below()?.let { if (places.lastOrNull() != it) places += it }
    }

    /** Everything that's waiting, then [ms] more, laid out as it goes. */
    fun idle(ms: Long = 0) {
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        awaitGraphWork(left)
        layout()
        main.idleFor(Duration.ofMillis(ms))
        awaitGraphWork(left)
        layout()
    }

    fun all(v: View = page): Sequence<View> =
        sequenceOf(v) + if (v is ViewGroup) (0 until v.childCount).asSequence().flatMap { all(v.getChildAt(it)) } else emptySequence()

    fun below(): Int? = all().filterIsInstance<TileCardView>().firstOrNull { it.isAttachedToWindow }?.let { tile ->
        IntArray(2).also(tile::getLocationInWindow)[1] - IntArray(2).also(root::getLocationInWindow)[1]
    }

    fun subscriptions(type: String) = asked.filter { it.type == type }

    fun picture(): Bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }

    /** Send a finger through the page at the actual location, including an invisible placeholder. */
    fun touch(target: View, dy: Int = 0, beforeUp: () -> Unit = {}) {
        val box = Rect(0, 0, target.width, target.height)
        root.offsetDescendantRectToMyCoords(target, box)
        check(!box.isEmpty && root.height > box.centerY())
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, delta: Int) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, box.exactCenterX(), box.exactCenterY() + delta, 0)
            root.dispatchTouchEvent(event)
            event.recycle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
        send(MotionEvent.ACTION_DOWN, 0)
        if (dy != 0) {
            for (i in 1..10) send(MotionEvent.ACTION_MOVE, dy * i / 10)
            repeat(12) { send(MotionEvent.ACTION_MOVE, dy) } // Stop before lifting so the page won't fling.
        }
        beforeUp()
        send(MotionEvent.ACTION_UP, dy)
    }

    fun close() {
        page.closeIslands()
        root.removeAllViews()
        idle()
        activity.finish()
    }

    companion object {
        /** The panels' and tablets' densities. */
        val DENSITIES = listOf(1f, 1.33125f, 1.5f, 2f, 2.625f)
    }
}
