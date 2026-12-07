/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.TypedValue
import android.view.View
import dev.glassworks.engine.vitro.cards.ConfirmView
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.ServiceCallFailure
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.VitroCardContext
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
 * The S1's screen (1440 × 720 px) with an action's confirmation and a failed call's toast, for a PR's screenshots.
 * Only with `-PvitroMockupDir=<dir>`
 * (`./gradlew :engine-vitro:testDebugUnitTest --tests '*WallUxMockups*' -PvitroMockupDir=<dir>`).
 *
 * "Before" draws what Vitro showed until now in the same state: Android's plain AlertDialog (its window dimmed behind
 * and drawn centred, as the window manager composes it) for the confirmation, and no toast for the failed call.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WallUxMockups {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dir: String? = System.getProperty("vitro.mockupDir")
    private val store = EntityStore()

    private fun ctx(dark: Boolean) = ctx(ThemeResolver.resolve(ThemeCatalog(), dark))

    private fun ctx(theme: dev.glassworks.engine.vitro.theme.ResolvedTheme) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = theme,
        resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, done -> done(emptyMap()) }, subscribeTemplate = { _, _ -> {} },
    )

    private fun dashboard(dark: Boolean): VitroView {
        store.putLocal(EntityState("switch.kettle", "off", mapOf("friendly_name" to "Kettle")))
        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen", "brightness" to 180)))
        store.putLocal(EntityState("light.hall", "off", mapOf("friendly_name" to "Hall")))
        store.putLocal(EntityState("lock.front", "locked", mapOf("friendly_name" to "Front door")))
        val vv = VitroView(activity, store, if (dark) 0xFF111111.toInt() else 0xFFFAFAFA.toInt())
        vv.useTestSession(fetchHistory = { _, _, done -> done(emptyMap()) })
        vv.setThemes(ThemeCatalog())
        vv.setUserTheme(null, dark)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Home", "type": "sections", "sections": [
            {"type": "grid", "cards": [
              {"type": "heading", "heading": "Kitchen"},
              {"type": "tile", "entity": "light.kitchen"},
              {"type": "tile", "entity": "light.hall"},
              {"type": "tile", "entity": "switch.kettle", "tap_action": {"action": "toggle", "confirmation": true}}
            ]},
            {"type": "grid", "cards": [
              {"type": "heading", "heading": "Entrance"},
              {"type": "tile", "entity": "lock.front"}
            ]}
        ]}]}""")), null)
        activity.setContentView(vv)
        repeat(2) {
            ShadowLooper.idleMainLooper()
            layout(vv)
        }
        return vv
    }

    private fun layout(v: View) {
        v.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, W, H)
    }

    private fun save(name: String, draw: (Canvas) -> Unit) {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        draw(Canvas(bmp))
        File(dir!!).also { it.mkdirs() }.let { out -> File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private fun confirm(dark: Boolean) {
        val vv = dashboard(dark)
        val mode = if (dark) "dark" else "light"
        // Before: the AlertDialog Vitro built for `confirmation: true`, its message "Are you sure?" and an English "Confirm".
        val old = AlertDialog.Builder(activity)
            .setMessage("Are you sure?")
            .setNegativeButton(HaText.ui("ui.common.cancel"), null)
            .setPositiveButton("Confirm", null)
            .create()
        old.show()
        val decor = old.window!!.decorView
        val minWidth = TypedValue().also { activity.theme.resolveAttribute(android.R.attr.windowMinWidthMajor, it, true) }
            .let { if (it.type == TypedValue.TYPE_FRACTION) it.getFraction(W.toFloat(), W.toFloat()).toInt() else 0 }
            // Android's own `dialog_min_width_major` (65 %) where the test theme gives none.
            .takeIf { it > 0 } ?: (W * 0.65f).toInt()
        decor.measure(View.MeasureSpec.makeMeasureSpec(minWidth, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        val dim = old.window!!.attributes.dimAmount
        save("confirm-before-$mode") { c ->
            vv.draw(c)
            c.drawColor(Color.argb((dim * 255).toInt(), 0, 0, 0))
            c.save()
            c.translate((W - decor.measuredWidth) / 2f, (H - decor.measuredHeight) / 2f)
            decor.draw(c)
            c.restore()
        }
        old.dismiss()
        // After: HA's dialog-box for the same action.
        val view = ConfirmView(
            ctx(dark),
            HaConfirmDialog.Words(
                title = HaText.ui("ui.dialogs.generic.default_confirmation_title"),
                text = HaText.ui("ui.panel.lovelace.cards.actions.action_confirmation", "action" to HaText.ui("ui.panel.lovelace.editor.action-editor.actions.toggle")),
                dismiss = HaText.ui("ui.common.cancel"),
                confirm = HaText.ui("ui.common.ok"),
            ),
            onDismiss = {}, onConfirm = {},
        )
        layout(view)
        save("confirm-after-$mode") { c ->
            vv.draw(c)
            view.draw(c)
        }
    }

    private fun toast(dark: Boolean) {
        val vv = dashboard(dark)
        val mode = if (dark) "dark" else "light"
        save("toast-before-$mode") { vv.draw(it) }
        val error = JSONObject().put("code", "home_assistant_error").put("message", "Entity switch.kettle is unavailable")
        vv.showToast(HaToast(ServiceCallFailure.message("switch", "toggle", error, null), durationMs = ServiceCallFailure.TOAST_MS))
        ShadowLooper.idleMainLooper(400, java.util.concurrent.TimeUnit.MILLISECONDS)
        layout(vv)
        save("toast-after-$mode") { vv.draw(it) }
    }

    @Test fun confirmationAndFailedCall() {
        assumeTrue("only with -PvitroMockupDir", dir != null)
        confirm(dark = true)
        confirm(dark = false)
        toast(dark = true)
        toast(dark = false)
    }

    private companion object {
        const val W = 1440
        const val H = 720
    }
}
