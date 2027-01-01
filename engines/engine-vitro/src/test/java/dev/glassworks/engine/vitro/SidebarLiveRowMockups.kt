/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View.MeasureSpec
import dev.glassworks.engine.SidebarLive
import dev.glassworks.engine.SidebarRow
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaPanels
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import org.json.JSONObject
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/** Glassworks Pocket's update in the sidebar, in each state. Only with -PvitroMockupDir=<dir>. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w412dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SidebarLiveRowMockups(private val name: String) {
    private val ref = JSONObject(File("src/test/resources/dev/glassworks/engine/vitro/dashboard-sidebar.json").readText())
    private val panels = requireNotNull(HaPanels.parse(JSONObject().put("success", true).put("result", ref.get("panels")))).sidebar
    private val dir = System.getProperty("vitro.mockupDir")
    private val words = Catalog("pocket")

    private class News(override val label: String, override val under: String, override val percent: Int?) : SidebarLive {
        override fun listen(changed: () -> Unit) = Unit
        override fun unlisten(changed: () -> Unit) = Unit
    }

    @After fun reset() {
        Language.reset()
        HaLocale.set(FrontendLocale(language = "en"), notify = false)
        HaText.reset()
    }

    private fun news(state: String): SidebarLive? {
        val version = words("pocket.version", "version" to "1.3.1")
        return when (state) {
            "before" -> null
            "available" -> News(words("pocket.update.title"), words("pocket.update.about", "version" to "1.3.1", "size" to words("pocket.update.size", "size" to 85)), null)
            "downloading" -> News(words("pocket.update.downloading"), words("pocket.update.closes"), 45)
            "permission" -> News(words("pocket.update.allow.short"), version, null)
            "ready" -> News(words("pocket.update.install.short"), version, null)
            "installing" -> News(words("pocket.update.installing"), version, null)
            else -> News(words("pocket.update.again"), version, null)
        }
    }

    private fun draw(state: String, dark: Boolean, widthDp: Int = 412, heightDp: Int = 800) {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            MdiIcons.init(activity.get())
            val owner = VitroView(activity.get(), EntityStore(), 0)
            owner.darkMode = dark
            owner.applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
            owner.sidebar.panels = { panels.take(7) }
            owner.sidebar.appRows = { listOfNotNull(
                news(state)?.let { SidebarRow("update", "", UPDATE, live = it) {} },
                SidebarRow("settings", words("pocket.glassworks"), STACK) {}, SidebarRow("app", words("pocket.haApp"), PHONE, leaves = true) {},
            ) }
            owner.useTestSession(testSession(owner.store, haUser = { JSONObject("""{"id":"sam","name":"Sam Rivera","is_admin":true}""") },
                pageStorage = { JSONObject("""{"dockedSidebar":"\"docked\""}""") },
                subscribeWs = { msg, cb, _ ->
                    if (msg.optString("key") == "sidebar") cb(JSONObject().put("value", JSONObject.NULL))
                    val stop: () -> Unit = {}
                    stop
                }))
            owner.setDashboard(LovelaceParser.parseDashboard(JSONObject(DASHBOARD)), null)
            activity.get().setContentView(owner)
            val dp = activity.get().resources.displayMetrics.density
            val w = (widthDp * dp).toInt()
            val h = (heightDp * dp).toInt()
            fun layout() {
                ShadowLooper.idleMainLooper()
                owner.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                owner.layout(0, 0, w, h)
            }
            layout()
            if (widthDp <= 870) { owner.sidebar.toggle(); layout(); owner.sidebar.motion.animator?.end(); layout() }
            owner.viewTreeObserver.dispatchOnPreDraw() // as before each real frame: a centered line of text finds its place there
            val image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            owner.draw(Canvas(image))
            File(dir!!, "sidebar").apply { mkdirs() }.resolve("$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun picture() {
        assumeTrue(dir != null)
        val (look, state) = name.split('-', limit = 2)
        when (look) {
            "light", "dark" -> draw(state, dark = look == "dark")
            "small" -> draw(state, dark = true, widthDp = 320, heightDp = 568)
            "docked" -> draw(state, dark = false, widthDp = 1000, heightDp = 640)
            "german" -> { Language.setProfile("de"); draw(state, dark = false, widthDp = 320, heightDp = 568) }
            else -> { HaLocale.set(FrontendLocale(language = "he"), notify = false); draw(state, dark = false) }
        }
    }

    companion object {
        /** One test each: Robolectric draws some text only in a test's first window. */
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun names() = listOf("light", "dark").flatMap { look -> listOf("before", "available", "downloading", "permission", "ready", "installing", "failed").map { "$look-$it" } } +
            listOf("small-available", "docked-available", "german-available", "german-downloading", "hebrew-downloading")

        private const val DASHBOARD = """{"views":[{"title":"Home","cards":[{"type":"markdown","content":"## Good evening\nThe lights downstairs are on."},{"type":"markdown","content":"The washing machine is done."}]}]}"""
        private const val UPDATE = "M12,3L12,3A1,1,0,0,1,13,4V12.6L16.3,9.3L17.7,10.7L12,16.4L6.3,10.7L7.7,9.3L11,12.6V4A1,1,0,0,1,12,3ZM5,18H19V20H5Z"
        private const val STACK = "M12,2.5L21.5,7.8L12,13.1L2.5,7.8ZM2.5,11.2L12,16.5L21.5,11.2V13.4L12,18.7L2.5,13.4ZM2.5,15.6L12,20.9L21.5,15.6V17.8L12,23.1L2.5,17.8Z"
        private const val PHONE = "M8,2H16A2,2,0,0,1,18,4V20A2,2,0,0,1,16,22H8A2,2,0,0,1,6,20V4A2,2,0,0,1,8,2ZM8,5V18H16V5ZM10.5,19.5V20.5H13.5V19.5Z"
    }
}
