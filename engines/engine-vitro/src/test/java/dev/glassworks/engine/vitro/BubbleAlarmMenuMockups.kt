/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.BubbleAlarmMenu
import dev.glassworks.engine.vitro.cards.BubbleColors
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.HaDropdown
import dev.glassworks.engine.vitro.ui.MdiIcons
import java.io.File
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

/** Fake alarm, with no command transport. Run with -PvitroMockupDir=<dir>. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h800dp-port-mdpi")
class BubbleAlarmMenuMockups {
    private val before = HaLocale.current

    @After fun restore() {
        HaText.reset()
        HaLocale.set(before, notify = false)
    }

    @Test fun light() = show("light")
    @Test fun dark() = show("dark")
    @Test fun rightToLeft() = show("rtl")

    private fun show(look: String) {
        val dir = System.getProperty("vitro.mockupDir")
        assumeTrue("only with -PvitroMockupDir", dir != null)
        val language = if (look == "rtl") "he" else "en"
        val strings = JSONObject(javaClass.getResource("/dev/glassworks/engine/vitro/locale/strings-$language.json")!!.readText())
        HaText.install(language, strings.keys().asSequence().associateWith { strings.getString(it) })
        HaLocale.set(before.copy(language = language), notify = false)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        MdiIcons.init(activity)
        val anchor = FrameLayout(activity)
        val host = FrameLayout(activity)
        host.addView(anchor, FrameLayout.LayoutParams(40, 36).apply { leftMargin = 180; topMargin = 60 })
        activity.setContentView(host)
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()
        val store = EntityStore()
        val id = "alarm_control_panel.test"
        store.putLocal(EntityState(id, "disarmed", mapOf("supported_features" to 55, "code_format" to "number", "code_arm_required" to true)))
        val ctx = testContext(activity, store, testTheme(look == "dark"), session = testSession(
            store, connection = { store }, callWs = { _, done -> done(true, JSONObject(), null) },
            callService = { _, _, _, _ -> error("A mockup must never send") },
        ))
        BubbleAlarmMenu(ctx, id, anchor, BubbleColors(ctx)) {}.open()
        ShadowLooper.idleMainLooper()
        val window = activity.shownDropdown()
        val view = window.contentView as HaDropdown
        fun picture(name: String) {
            val surface = view.surface
            val image = Bitmap.createBitmap(surface.width + 32, surface.height + 32, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            canvas.drawColor(if (ctx.theme.dark) 0xff121212.toInt() else 0xfff7f7f7.toInt())
            canvas.translate(16f - surface.left, 16f - surface.top)
            view.draw(canvas)
            val file = File(dir, "$look-$name.png")
            file.parentFile?.mkdirs()
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        picture("list")
        window.dropdownRows()[1].performClick()
        ShadowLooper.idleMainLooper()
        picture("pad")
        window.dismiss()
    }
}
