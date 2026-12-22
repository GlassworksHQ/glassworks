/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * The hand-off's frames for a PR's screenshots (#1892, #3454), at the S1's size over a native dashboard, dark and light: the
 * native view, the veil fading in at 150 ms, the veil with the mark's light at three points of its flow, and the native
 * view half faded over HA's page once it's ready, and half faded back in over it on the way back. Then the veil's wait on a
 * small panel and a tablet: at first, with its Cancel, and slow. Only with `-PvitroMockupDir=<dir>`
 * (`./gradlew :engine-vitro:testDebugUnitTest --tests '*HandoffMockups*' -PvitroMockupDir=<dir>`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HandoffMockups {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dir: String? = System.getProperty("vitro.mockupDir")
    private var w = 960
    private var h = 480

    private fun dashboard(dark: Boolean): Bitmap {
        val store = EntityStore()
        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen", "brightness" to 180)))
        store.putLocal(EntityState("light.hall", "off", mapOf("friendly_name" to "Hall")))
        store.putLocal(EntityState("sensor.living_temp", "21.5", mapOf("friendly_name" to "Living room", "unit_of_measurement" to "°C", "device_class" to "temperature")))
        store.putLocal(EntityState("lock.front", "locked", mapOf("friendly_name" to "Front door")))
        val bg = if (dark) 0xFF111111.toInt() else 0xFFFAFAFA.toInt()
        val vv = VitroView(activity, store, bg)
        vv.useTestSession(fetchHistory = { _, _, done -> done(emptyMap()) })
        vv.setThemes(ThemeCatalog())
        vv.setUserTheme(null, dark)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Home", "type": "sections", "sections": [
            {"type": "grid", "cards": [
              {"type": "heading", "heading": "Living room"},
              {"type": "tile", "entity": "light.kitchen"}, {"type": "tile", "entity": "light.hall"},
              {"type": "tile", "entity": "sensor.living_temp"}
            ]},
            {"type": "grid", "cards": [{"type": "heading", "heading": "Entrance"}, {"type": "tile", "entity": "lock.front"}]}
        ]}]}""")), null)
        return render(vv, bg)
    }

    private fun render(v: View, bg: Int): Bitmap {
        activity.setContentView(v)
        repeat(2) {
            ShadowLooper.idleMainLooper()
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, w, h)
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.eraseColor(bg); v.draw(Canvas(it)) }
    }

    /** The veil at [alpha] over [under], its mark still at [phase] of the flow. */
    private fun veiled(under: Bitmap, dark: Boolean, alpha: Float, phase: Float, wait: HandoffVeil.() -> Unit = {}): Bitmap {
        val veil = HandoffVeil(activity, HandoffLook.of(testTheme(dark)), flowing = true).apply { say("Energy"); wait() }
        fun mark(v: View): GlassMarkView? = v as? GlassMarkView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { mark(g.getChildAt(it)) } }
        val layer = render(veil.also { mark(it)?.phase = phase }, 0)
        return under.copy(Bitmap.Config.ARGB_8888, true).also { out ->
            Canvas(out).drawBitmap(layer, 0f, 0f, Paint().apply { this.alpha = (255 * alpha).toInt() })
        }
    }

    /** [top] at [alpha] over [bottom]: the native view fading out over HA's page. */
    private fun over(bottom: Bitmap, top: Bitmap, alpha: Float): Bitmap = bottom.copy(Bitmap.Config.ARGB_8888, true).also { out ->
        Canvas(out).drawBitmap(top, 0f, 0f, Paint().apply { this.alpha = (255 * alpha).toInt() })
    }

    /** A stand-in for HA's page as it paints: its background and top bar. */
    private fun haPage(dark: Boolean): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
        b.eraseColor(if (dark) 0xFF111111.toInt() else 0xFFFAFAFA.toInt())
        Canvas(b).drawRect(0f, 0f, w.toFloat(), 56f, Paint().apply { color = if (dark) 0xFF1C1C1C.toInt() else 0xFF03A9F4.toInt() })
    }

    private fun save(name: String, b: Bitmap) =
        File(dir!!).also { it.mkdirs() }.let { out -> File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }

    @Test
    fun frames() {
        assumeTrue("only with -PvitroMockupDir", dir != null)
        for (dark in listOf(true, false)) {
            val theme = if (dark) "dark" else "light"
            val native = dashboard(dark)
            save("handoff-$theme-0-native", native)
            save("handoff-$theme-1-veil-fading-in", veiled(native, dark, 0.5f, 0f))
            save("handoff-$theme-2-veil-light-bottom", veiled(native, dark, 1f, 0f))
            save("handoff-$theme-3-veil-light-middle", veiled(native, dark, 1f, 0.375f))
            save("handoff-$theme-4-veil-light-top", veiled(native, dark, 1f, 0.9f))
            save("handoff-$theme-5-reveal-half", over(haPage(dark), veiled(native, dark, 1f, 0.9f), 0.5f))
            // The way back: the native view half faded in over HA's page, which goes once it's in.
            save("handoff-$theme-6-return-half", over(haPage(dark), native, 0.5f))
        }
    }

    private fun waits(size: String, width: Int, height: Int) {
        assumeTrue("only with -PvitroMockupDir", dir != null)
        w = width
        h = height
        for (dark in listOf(true, false)) {
            val native = dashboard(dark)
            val theme = if (dark) "dark" else "light"
            save("handoff-$size-$theme-1-at-first", veiled(native, dark, 1f, 0.9f))
            save("handoff-$size-$theme-2-cancel", veiled(native, dark, 1f, 0.9f) { offerCancel(false) })
            save("handoff-$size-$theme-3-slow", veiled(native, dark, 1f, 0.9f) { offerCancel(false); saySlow(false) })
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h320dp-hdpi")
    fun small() = waits("small", 480, 480)

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun tablet() = waits("tablet", 1280, 800)
}
