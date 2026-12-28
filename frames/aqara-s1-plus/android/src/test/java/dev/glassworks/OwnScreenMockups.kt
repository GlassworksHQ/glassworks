/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.frame.Input
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Uplight
import org.junit.Rule
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import android.view.ViewGroup
import dev.glassworks.auth.ThreadJoin.State
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.provisioning.ImprovDone
import dev.glassworks.provisioning.ImprovOverlay
import dev.glassworks.provisioning.ImprovOverlay.Model
import dev.glassworks.setup.ThreadJoinOverlay
import dev.glassworks.ui.Mockup
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = Mockup.LANDSCAPE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OwnScreenMockups {
    @get:Rule val light = LightInPlace()

    @Before fun prepare() = Mockup.interFromSources()

    @Test fun wide() = screens(1440, 720)
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun square() = screens(480, 480)
    @Test @Config(qualifiers = "w480dp-h900dp-port-mdpi") fun upright() = screens(480, 900)

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun allLanguages() = fit()
    @Test @Config(qualifiers = "w320dp-h320dp-hdpi") fun allLanguagesDense() = fit()

    /** Sample the actual light under the lettering, without the lettering itself. */
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun contrast() {
        val a = Mockup.activity()
        val join = ThreadJoinOverlay(a, Input.TOUCH)
        a.setContentView(join)
        val overlay = ImprovOverlay(a).apply { fallbackActivity = { a } }
        val background = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888)
        fun read(root: ViewGroup) {
            Mockup.idle()
            Mockup.layout(root, 480, 480)
            val lamp = views(root).filterIsInstance<Uplight>().single()
            repeat(2) {
                background.eraseColor(Glass.BG)
                lamp.draw(Canvas(background))
                Mockup.idle()
            }
            for (word in views(root).filterIsInstance<TextView>().filter { it.isShown }) {
                val r = Rect()
                word.getDrawingRect(r)
                root.offsetDescendantRectToMyCoords(word, r)
                val fill = (word.background as? GradientDrawable)?.color?.defaultColor
                for (y in r.top + word.paddingTop until r.bottom - word.paddingBottom step 3) {
                    for (x in r.left + word.paddingLeft until r.right - word.paddingRight step 4) {
                        val bg = fill ?: background.getPixel(x, y)
                        check(Themes.contrast(word.currentTextColor, bg) >= 4.5) { "${word.text} at $x, $y over ${bg.toUInt().toString(16)}" }
                    }
                }
            }
        }
        for (state in threadStates().values) {
            join.render(state, ADDRESS, 0)
            read(join)
        }
        join.hide()
        for (model in wifiStates().values) {
            overlay.show(model)
            val decor = a.window.decorView as ViewGroup
            read(decor.getChildAt(decor.childCount - 1) as ViewGroup)
        }
        overlay.hide()
    }

    private fun fit() {
        for (scale in listOf(1f, 1.3f)) {
            RuntimeEnvironment.setFontScale(scale)
            val a = Mockup.activity()
            val dp = a.resources.displayMetrics.density
            val join = ThreadJoinOverlay(a, Input.TOUCH)
            a.setContentView(join)
            val overlay = ImprovOverlay(a).apply { fallbackActivity = { a } }
            for (lang in listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")) {
                Language.setProfile(lang)
                fun checkPage(name: String, root: View) {
                    for ((w, h) in listOf(480 to 480, 480 to 900, 1440 to 720)) {
                        Mockup.layout(root, w, h)
                        val what = "$name $lang $w x $h density $dp scale $scale"
                        val scroll = views(root).filterIsInstance<ScrollView>().single()
                        val content = scroll.getChildAt(0)
                        if ((h >= 720 && (dp == 1f || scale == 1f)) || (dp == 1f && scale == 1f)) {
                            check(content.height <= scroll.height) { "$what needs ${content.height} of ${scroll.height}" }
                        }
                        for (v in views(root).filter { it.isShown && it !== root }) {
                            val p = v.parent as ViewGroup
                            check(v.left >= 0 && v.right <= p.width && v.top >= 0 && (p is ScrollView || v.bottom <= p.height)) {
                                "$what: $v in $p"
                            }
                            if (v is TextView) {
                                Mockup.assertFullText(v)
                                if (v.isClickable) check(v.height >= 48 * dp)
                                val start = v.text.indexOf(ADDRESS)
                                if (start >= 0 && v.paint.measureText("$ADDRESS.") <= v.width) {
                                    check(v.layout.getLineForOffset(start) == v.layout.getLineForOffset(start + ADDRESS.length - 1)) {
                                        "$what split the address"
                                    }
                                }
                            }
                        }
                    }
                }
                Licences.show(a)
                val dialog = ShadowAlertDialog.getLatestAlertDialog()
                val page = dialog.window!!.decorView
                Mockup.layout(page, 480, 480)
                for (v in views(page).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }) {
                    Mockup.assertFullText(v)
                    check(Themes.contrast(v.currentTextColor, Glass.BG) >= 4.5)
                }
                dialog.dismiss()
                for ((name, state) in threadStates()) {
                    join.render(state, ADDRESS, 0)
                    checkPage(name, join)
                }
                for ((name, model) in wifiStates()) {
                    overlay.show(model)
                    val decor = a.window.decorView as ViewGroup
                    checkPage(name, decor.getChildAt(decor.childCount - 1))
                }
            }
            overlay.hide()
            join.hide()
        }
    }

    // Unit tests have no packaged assets. Mount the APK's license tree from the same repo files.
    private fun licenses(a: Activity) {
        val root = dev.glassworks.testing.RepoFiles.root
        val pack = java.io.File(a.cacheDir, "licenses.apk")
        java.util.zip.ZipOutputStream(pack.outputStream()).use { zip ->
            fun include(path: String, file: java.io.File) {
                zip.putNextEntry(java.util.zip.ZipEntry("assets/licenses/$path"))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            include("LICENSE", root.resolve("LICENSE"))
            include("THIRD-PARTY-NOTICES.md", root.resolve("THIRD-PARTY-NOTICES.md"))
            for (file in root.resolve("LICENSES").listFiles().orEmpty().filter { it.extension == "txt" })
                include("texts/${file.name}", file)
        }
        a.assets.javaClass.getMethod("addAssetPath", String::class.java).invoke(a.assets, pack.absolutePath)
        check(!a.assets.list("licenses/texts").isNullOrEmpty())
    }

    private fun screens(w: Int, h: Int) {
        assumeTrue(Mockup.dir != null)
        val a = Mockup.activity()
        licenses(a)
        for (lang in if (w == h) listOf("en", "de") else listOf("en")) {
            Language.setProfile(lang)
            fun save(name: String, view: View) {
                Mockup.layout(view, w, h)
                Mockup.idle()
                Mockup.save("$name-${w}x$h-$lang", view, w, h)
            }
            val join = ThreadJoinOverlay(a, Input.TOUCH)
            a.setContentView(join)
            for ((name, state) in threadStates()) {
                join.render(state, ADDRESS, 0)
                save("thread-$name", join)
            }
            join.hide()
            val overlay = ImprovOverlay(a).apply { fallbackActivity = { a } }
            for ((name, model) in wifiStates()) {
                overlay.show(model)
                val decor = a.window.decorView as ViewGroup
                save("wifi-$name", decor.getChildAt(decor.childCount - 1))
            }
            overlay.hide()
            Mockup.idle()
            for (name in listOf("list", "own", "notices", "error")) {
                if (name == "list") Licences.show(a)
                else {
                    val doc = when (name) {
                        "error" -> Licences.Doc("Apache-2.0", "licenses/missing")
                        "own" -> Licences.documents(emptyList())[1]
                        else -> Licences.documents(emptyList())[0]
                    }
                    Licences::class.java.getDeclaredMethod("showText", Activity::class.java, Licences.Doc::class.java)
                        .apply { isAccessible = true }.invoke(Licences, a, doc)
                }
                val dialog = ShadowAlertDialog.getLatestAlertDialog()
                val root = dialog.window!!.decorView
                val list = views(root).filterIsInstance<ListView>().first()
                val deadline = System.nanoTime() + 5_000_000_000L
                while (list.adapter == null && System.nanoTime() < deadline) {
                    Thread.yield()
                    shadowOf(Looper.getMainLooper()).idle()
                }
                check(list.count > 0)
                save("licenses-$name", root)
                dialog.dismiss()
            }
        }
    }
}

private const val ADDRESS = "http://192.0.2.10:8099/thread"

private fun threadStates() = mapOf(
    "scan" to State.NeedsAdmin(600_000, ""),
    "working" to State.Working,
    "joined" to State.Joined("Lake House"),
    "warning" to State.Joined("Lake House", false),
    "failed" to State.Failed(Catalog("auth")("auth.thread.none.yet")),
)

private fun wifiStates(): Map<String, Model> {
    val t = Catalog("provisioning")
    fun word(id: String) = t("provisioning.improv.$id")
    fun button(id: String) = word(id) to {}
    val ask = Model(word("label"), word("ask.title"), word("ask.body"), button("allow"), button("not_now"))
    val ready = Model(t("provisioning.improv.allowed_for", "time" to "1:42"), word("ready"), word("ready.body"), secondary = button("stop"))
    fun done(via: ImprovDone.Via): Model {
        val c = ImprovDone.card(via, "Lake House", null)
        return Model(c.label, c.title, c.body, button("done"), accent = ImprovOverlay.GREEN, mark = c.mark)
    }
    return mapOf(
        "ask" to ask,
        "offline" to ask.copy(body = word("ask.body_offline")),
        "none" to Model(word("label"), word("no_touch.title"), word("no_touch.body")),
        "ready" to ready,
        "approve" to ready.copy(body = word("ready.body_approve")),
        "connecting" to Model(word("label.connecting"), t("provisioning.improv.connecting", "network" to "Lake House"),
            word("connecting.body"), accent = ImprovOverlay.AMBER, busy = true),
        "failed" to ready.copy(title = t("provisioning.improv.failed", "network" to "Lake House"),
            body = Catalog("onboarding")("onboarding.wifi.reason.wrong_password"), accent = ImprovOverlay.ROSE),
        "done" to done(ImprovDone.Via.BLUETOOTH),
        "phone" to done(ImprovDone.Via.SETUP_PAGE),
        "kiln" to done(ImprovDone.Via.COMPUTER),
        "other" to done(ImprovDone.Via.OTHER),
    )
}
