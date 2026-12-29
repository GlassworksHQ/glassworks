/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit

/** With -PvitroMockupDir, capture the tile and the window overlay together, including on the pre-fix branch. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h640dp-port-xhdpi")
class TileBrightnessMockups {
    private val original = HaLocale.current

    @After fun restore() = HaLocale.set(original, notify = false)

    @Test fun brightness() {
        val dir = System.getProperty("vitro.mockupDir")
        assumeTrue("only with -PvitroMockupDir", dir != null)
        val out = File(dir!!).apply { mkdirs() }
        capture(out, "drag", 0.65f)
        capture(out, "edge", 1f)
        capture(out, "rtl", 0.3f, rtl = true)
        capture(out, "missing", null)
    }

    private fun capture(out: File, name: String, dragTo: Float?, rtl: Boolean = false) {
        HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val store = EntityStore()
        val ctx = testContext(activity, store, session = testSession(store, haConfig = { JSONObject().put("version", "2026.12.0") }))
        val lamp = EntityState("light.reading", "on", mapOf(
            "friendly_name" to if (rtl) "מנורת קריאה" else "Reading lamp",
            "supported_color_modes" to listOf("brightness"),
        ))
        store.putLocal(lamp.copy(attributes = lamp.attributes + ("brightness" to 204)))
        val tile = TileCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type":"tile","entity":"light.reading","hide_state":true,"features":[{"type":"light-brightness"}]}""")))
        val pad = ctx.px(12f)
        activity.setContentView(FrameLayout(activity).apply {
            setBackgroundColor(0xFF111111.toInt())
            addView(tile, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(pad, ctx.px(60f), pad, 0)
            })
        })
        ShadowLooper.idleMainLooper()
        val slider = sliderIn(tile)!!
        if (dragTo == null) store.putLocal(lamp) else {
            slider.touch(MotionEvent.ACTION_DOWN, if (rtl) 0.8f else 0.2f)
            slider.touch(MotionEvent.ACTION_MOVE, dragTo)
        }
        ShadowLooper.idleMainLooper(350, TimeUnit.MILLISECONDS)
        val location = IntArray(2).also(tile::getLocationInWindow)
        val image = Bitmap.createBitmap(tile.width + 2 * pad, tile.height + 2 * pad, Bitmap.Config.ARGB_8888)
        tile.rootView.draw(Canvas(image).apply { translate(pad - location[0].toFloat(), pad - location[1].toFloat()) })
        File(out, "$name.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        if (dragTo != null) slider.touch(MotionEvent.ACTION_CANCEL, dragTo)
        controller.pause().stop().destroy()
    }

    private fun sliderIn(view: View): HaHorizontalSliderView? = when (view) {
        is HaHorizontalSliderView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { sliderIn(view.getChildAt(it)) }
        else -> null
    }

    private fun View.touch(action: Int, fraction: Float) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, width * fraction, height / 2f, 0)
        dispatchTouchEvent(event)
        event.recycle()
    }
}
