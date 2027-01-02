/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.scripts.engine

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.ViewGroup
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.scripts.ScriptCards
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.scripts.LocalLink
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** An app that has the engine, with the setting off. Alone in its class, and so in a process of its own: a library stays once it's loaded. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScriptsOffTest {
    private fun libraryLoaded() = File("/proc/self/maps").readText().contains("libscripts.so")
    private fun threads() = Thread.getAllStackTraces().keys.count { it.name.startsWith("scripts") }

    private fun ask(name: String, vararg of: Any) = ScriptCards::class.java.declaredMethods.single { it.name.startsWith(name) && it.parameterCount == of.size }.apply { isAccessible = true }.invoke(ScriptCards, *of)

    private fun card(on: Boolean) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        ask("start", EngineSettings(emptyList(), 1f, false, cardScripts = on))
        val store = EntityStore().apply { putLocal(EntityState("light.a", "on", emptyMap())) }
        val ctx = VitroCardContext(
            context = activity, haBase = "http://192.0.2.10:8123", store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { null },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"custom:button-card","entity":"light.a","name":"[[[ return entity.state ]]]"}"""))
        activity.addContentView(CustomButtonCardView(ctx, config), ViewGroup.LayoutParams(300, 200))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After fun off() { ask("reset") }

    @Test fun `with the setting off no runner is made, no thread starts and the library isn't loaded`() {
        VitroScripts.register()
        var made = 0
        val real = ScriptCards.provider!!
        ScriptCards.provider = { context, states -> made++; real(context, states) }
        card(on = false)
        assertEquals(listOf(0, 0, false), listOf(made, threads(), libraryLoaded()))
        // With it on, this test sees each of them.
        ScriptCards.provider = { _, states -> made++; VitroScripts.Runner(LocalLink(), states) }
        card(on = true)
        val end = System.nanoTime() + 10_000_000_000
        while (!libraryLoaded() && System.nanoTime() < end) Thread.sleep(10)
        assertEquals(listOf(1, true, true), listOf(made, threads() > 0, libraryLoaded()))
    }
}
