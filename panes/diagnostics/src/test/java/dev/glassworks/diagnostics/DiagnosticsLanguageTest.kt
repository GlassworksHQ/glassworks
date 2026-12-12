/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.diagnostics

import android.app.Application
import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.paneSections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DiagnosticsLanguageTest {
    private val app = RuntimeEnvironment.getApplication()
    private val file = app.getSharedPreferences("diagnostics-language", 0)

    @After fun resetLanguage() = Language.reset()

    @Test fun copyFromEnglishToGerman() {
        Language.setProfile("en")
        val def = DiagnosticsDefinition(file)
        val toggle = def.switch
        toggle.on = true
        val source = SettingsChange.keyed(paneSections(listOf(def)).single()).single()
        assertEquals("Diagnostics", toggle.title)
        val value = (source.item as SettingsItem.Switch).value()
        toggle.on = false
        Language.setProfile("de")
        assertEquals("Diagnose", toggle.title)
        assertEquals("Diagnostics", toggle.entityName)
        val target = requireNotNull(SettingsChange.find(paneSections(listOf(def)).single(), source.key))
        val applied = CountDownLatch(1)
        SettingsChange.change(target, if (value) "on" else "off") { if (it == null) applied.countDown() }
        assertTrue(applied.await(5, TimeUnit.SECONDS))
        assertTrue(toggle.on)
        assertEquals("1 T. 2 Std.", DiagnosticsPage.duration(26 * 3_600_000L))
    }
}
