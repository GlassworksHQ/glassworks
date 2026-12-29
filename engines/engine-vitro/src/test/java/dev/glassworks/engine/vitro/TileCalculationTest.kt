/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Process
import dev.glassworks.engine.vitro.cards.HaStateColor
import dev.glassworks.engine.vitro.cards.LiveColors
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ImagePool
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TileCalculationTest {
    private val ctx by lazy {
        VitroCardContext(
            context = Robolectric.buildActivity(Activity::class.java).setup().get(), haBase = FakeHaServer.BASE,
            store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), false), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    @Test fun stateColorsAndAttributeNamesMatchTheOriginalRules() {
        val entity = EntityState("sensor.sample", "on", emptyMap())
        val parts = listOf("", "on", "not_home", "21.5°C", " ID! ", "ip", "id_gps_mac", "İ", "K", "Σ", "𐐀", "مرحبا", "א", "東京", "🌦️", "a\u0308", "42", "!!")
        val separators = Regex("[^a-z0-9]+")
        for (a in parts) for (b in parts) for (join in listOf("", "_", "- ")) {
            val value = a + join + b
            val key = value.lowercase(Locale.ROOT).replace(separators, "_")
            val properties = listOf("state-test-mode-$key-color", "state-test-$key-color", "state-test-active-color", "state-active-color")
            ctx.cardVars = properties.zip(listOf("#123456", "#567890", "#234567", "#345678")).toMap()
            val expected = properties.firstNotNullOfOrNull { HaStateColor.property(ctx, it) }
            assertEquals(value, expected, HaStateColor.of(ctx, "test", "mode", value, true))
            val label = value.replace('_', ' ').replace(Regex("""\bid\b"""), "ID").replace(Regex("""\bip\b"""), "IP")
                .replace(Regex("""\bmac\b"""), "MAC").replace(Regex("""\bgps\b"""), "GPS")
                .replaceFirstChar { it.titlecase(Locale.ROOT) }
            assertEquals(value, label, HaDisplay.attributeName(entity, value))
        }
    }

    @Test fun colorsFallBackInOrderEvenWhenTheInactiveDefaultIsDisabled() {
        val keys = listOf("state-test-mode-low-color", "state-test-low-color", "state-test-inactive-color", "state-inactive-color")
        val colors = keys.zip(listOf("#123456", "#567890", "#234567", "#345678")).toMap()
        for (skip in keys.indices) {
            ctx.cardVars = colors - keys.take(skip).toSet()
            val expected = HaStateColor.property(ctx, keys[skip])
            assertEquals(expected, HaStateColor.of(ctx, "test", "mode", "low", false))
            val limited = HaStateColor.of(ctx, "test", "mode", "low", false, inactiveDefault = false)
            assertEquals(if (skip == keys.lastIndex) null else expected, limited)
        }
    }

    @Test fun onlyUnmodifiedTilesInTheSameThemeReuseTheirLines() {
        fun style(context: VitroCardContext = ctx, extra: String = "") = TileCardView(
            context, CardConfig("tile", JSONObject("""{"entity":"light.desk"$extra}""")),
        ).infoStyle
        val first = style()
        val sibling = VitroCardContext(ctx.session, ctx.scope.forChild(emptyMap(), null))
        assertSame(first.primary, style(sibling).primary)
        assertSame(first.secondary, style(sibling).secondary)
        assertNotSame(first.primary, style(extra = ""","card_mod":{}""").primary)
        assertNotSame(first.secondary, style(extra = ""","theme":"different"""").secondary)
        sibling.scope.colors = LiveColors(null, mapOf("ha-tile-info-primary-color" to "#123456"), ctx.theme)
        assertEquals(0xff123456.toInt(), style(sibling).primary.color)
        sibling.scope.colors = null
        sibling.scope.hostInk = { 0xff123456.toInt() }
        assertNotSame(first.primary, style(sibling).primary)
        sibling.scope.hostInk = null
        sibling.cardVars = mapOf("ha-tile-info-primary-font-size" to "26px")
        assertEquals(26f, style(sibling).primary.size, 0f)
        val theme = ctx.theme.copy(vars = ctx.theme.vars + ("ha-tile-info-secondary-font-size" to "20px"))
        val changed = VitroCardContext(ctx.session, ctx.scope.withTheme(theme))
        assertEquals(20f, style(changed).secondary.size, 0f)
        assertNotSame(first.primary, style().primary)
        assertEquals(first.secondary.size, style().secondary.size, 0f)
    }

    @Test fun pictureWorkYieldsOnePriorityStep() {
        // Robolectric clears its process priority table between tests. Existing pool threads outlive the reset.
        val priority = FutureTask { Process.getThreadPriority(Process.myTid()) }
        (ImagePool.executor as ThreadPoolExecutor).threadFactory.newThread(priority).start()
        assertEquals(Process.THREAD_PRIORITY_DEFAULT + 1, priority.get(5, TimeUnit.SECONDS))
    }
}
