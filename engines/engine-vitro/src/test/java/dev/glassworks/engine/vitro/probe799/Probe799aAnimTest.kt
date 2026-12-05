package dev.glassworks.engine.vitro

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** PROBE (review of #799, not for commit): does button-card's endless animation stop when its view is hidden? */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Probe799aAnimTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun drawAll(v: View) {
        ShadowLooper.idleMainLooper()
        v.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1440, 720)
        val bmp = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp)); bmp.recycle()
        ShadowLooper.idleMainLooper()
    }

    private fun find(v: View): CustomButtonCardView? = when (v) {
        is CustomButtonCardView -> v
        is ViewGroup -> (0 until v.childCount).asSequence().mapNotNull { find(v.getChildAt(it)) }.firstOrNull()
        else -> null
    }

    private fun surfaceOf(v: View): CardSurface? { var p = v.parent; while (p != null) { if (p is CardSurface) return p; p = p.parent }; return null }

    private fun anim(card: CustomButtonCardView): ValueAnimator? =
        CustomButtonCardView::class.java.getDeclaredField("iconAnimator").apply { isAccessible = true }.get(card) as ValueAnimator?

    /** Attributes that throw on any read once [armed]: stands in for any state a card's render can't take. */
    private class ThrowingAttrs(private val base: Map<String, Any?>) : AbstractMap<String, Any?>() {
        @Volatile var armed = false
        override val entries: Set<Map.Entry<String, Any?>>
            get() { if (armed) throw IllegalStateException("probe: render can't take this state"); return base.entries }
        override fun get(key: String): Any? { if (armed) throw IllegalStateException("probe: render can't take this state"); return base[key] }
        override fun containsKey(key: String): Boolean { if (armed) throw IllegalStateException("probe"); return base.containsKey(key) }
    }

    @Test fun lastChangedTickAfterTheCardFailed() {
        val contained = java.util.concurrent.CopyOnWriteArrayList<String>()
        VitroFailures.listener = { where, type, t -> contained += "$where/$type/${t.javaClass.simpleName} via " + t.stackTrace.filter { f -> f.className.contains("glassworks") && !f.className.contains("Probe799a") }.take(6).joinToString(" < ") { f -> "${f.className.substringAfterLast('.')}.${f.methodName}:${f.lineNumber}" } }
        try {
            val store = EntityStore()
            store.putLocal(EntityState("light.x", "on", mapOf("friendly_name" to "Lamp")))
            val vv = VitroView(activity, store, 0xFF000000.toInt())
            vv.contextFactory = { theme ->
                VitroCardContext(context = activity, haBase = "http://127.0.0.1:9", store = store, theme = theme, resources = emptyList(),
                    accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                    fetchHistory = { _, _, done -> done(emptyMap()) }, subscribeTemplate = { _, cb -> cb("x"); {} })
            }
            val btn = JSONObject().put("type", "custom:button-card").put("entity", "light.x").put("show_last_changed", true)
            val dash = JSONObject().put("views", JSONArray().put(JSONObject().put("title", "A").put("path", "a").put("cards", JSONArray().put(btn))))
            vv.setDashboard(LovelaceParser.parseDashboard(dash), "a")
            activity.setContentView(vv)
            drawAll(vv)
            println("PROBE799A tick: built=${find(vv) != null}")
            // A state the card's render throws on: the store update is guarded, and the card shows HA's error card.
            val bad = ThrowingAttrs(mapOf("friendly_name" to "Lamp"))
            val badState = EntityState("light.x", "off", bad)
            bad.armed = true
            store.putLocal(badState)
            drawAll(vv)
            println("PROBE799A tick: contained after the update=$contained")
            // A minute later, button-card's `show_last_changed` tick renders again, straight from View.postDelayed.
            val escaped = runCatching { ShadowLooper.idleMainLooper(61, java.util.concurrent.TimeUnit.SECONDS) }.exceptionOrNull()
            println("PROBE799A tick: escaped from the main looper after 61 s=${escaped?.let { e -> "${e.javaClass.simpleName}: ${e.message} via " + e.stackTrace.filter { f -> (f.className.contains("glassworks") && !f.className.contains("Probe799a")) || f.className.contains("Looper") || f.className.contains("Handler") }.take(10).joinToString(" < ") { f -> "${f.className.substringAfterLast('.')}.${f.methodName}:${f.lineNumber}" } }}")
        } finally {
            VitroFailures.listener = null
        }
    }

    @Test fun rotatingIconAfterItsViewIsHidden() {
        val store = EntityStore()
        store.putLocal(EntityState("fan.x", "on", mapOf("friendly_name" to "Fan")))
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.contextFactory = { theme ->
            VitroCardContext(context = activity, haBase = "http://127.0.0.1:9", store = store, theme = theme, resources = emptyList(),
                accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                fetchHistory = { _, _, done -> done(emptyMap()) }, subscribeTemplate = { _, cb -> cb("x"); {} })
        }
        val btn = JSONObject().put("type", "custom:button-card").put("entity", "fan.x").put("rotate", true)
        val dash = JSONObject().put("views", JSONArray()
            .put(JSONObject().put("title", "A").put("path", "a").put("cards", JSONArray().put(btn)))
            .put(JSONObject().put("title", "B").put("path", "b").put("cards", JSONArray().put(JSONObject().put("type", "markdown").put("content", "b")))))
        vv.setDashboard(LovelaceParser.parseDashboard(dash), "a")
        activity.setContentView(vv)
        drawAll(vv)
        val card = find(vv)
        assertNotNull("button-card built natively", card)
        card!!
        val a0 = anim(card)
        println("PROBE799A anim on view A: animator=$a0 started=${a0?.isStarted} running=${a0?.isRunning} attached=${card.isAttachedToWindow} surface=${surfaceOf(card)?.javaClass?.simpleName}")
        vv.navigateToView("b")
        drawAll(vv)
        val a1 = anim(card)
        println("PROBE799A anim after view B shows: animator=$a1 started=${a1?.isStarted} running=${a1?.isRunning} attached=${card.isAttachedToWindow} shown=${card.isShown} surfacePaused=${surfaceOf(card)?.paused}")
    }
}
