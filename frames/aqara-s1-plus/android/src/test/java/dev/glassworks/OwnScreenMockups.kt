/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.app.Activity
import android.app.Application
import android.view.View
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
    @Before fun prepare() {
        assumeTrue(Mockup.dir != null)
        Mockup.interFromSources()
    }

    @Test fun wide() = screens(1440, 720)
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun square() = screens(480, 480)
    @Test @Config(qualifiers = "w480dp-h900dp-port-mdpi") fun upright() = screens(480, 900)

    private fun screens(w: Int, h: Int) {
        val a = Mockup.activity()
        for (lang in if (w == h) listOf("en", "de") else listOf("en")) {
            Language.setProfile(lang)
            fun save(name: String, view: View) {
                Mockup.idle()
                Mockup.save("$name-${w}x$h-$lang", view, w, h)
            }
            val join = ThreadJoinOverlay(a)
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
                save("licenses-$name", dialog.window!!.decorView)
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
