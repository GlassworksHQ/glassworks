/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.FALLBACK_DOMAIN_ICONS
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.ui.MdiIcons
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The icon of an entity whose domain Home Assistant sends none for, such as `image_processing`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DomainIconsTest {
    @Before @After fun noIconsFromHomeAssistant() = HaDisplay.reset()

    /**
     * The table as it stands in `src/data/icons.ts` of Home Assistant's frontend: the same text in 20260930.5, 20261028.8,
     * 20261125.5 and 20261223.0. Copy it again for a new release, and this test names what's missing.
     */
    private val homeAssistants: Map<String, String> by lazy {
        val text = File("src/test/resources/dev/glassworks/engine/vitro/data/fallback-domain-icons.ts.txt").readText()
        Regex("""(\w+): mdi(\w+),""").findAll(text).associate { (_, domain, name) ->
            domain to "mdi:" + name.replace(Regex("(?<=[a-z])(?=[A-Z0-9])"), "-").lowercase()
        }
    }

    private operator fun MatchResult.component1() = value
    private operator fun MatchResult.component2() = groupValues[1]
    private operator fun MatchResult.component3() = groupValues[2]

    @Test fun theTableIsHomeAssistants() {
        assertEquals(67, homeAssistants.size)
        assertEquals("mdi:brightness-6", homeAssistants["illuminance"])
        assertEquals(homeAssistants, FALLBACK_DOMAIN_ICONS)
    }

    @Test fun everyDomainInItHasAnIcon() {
        for (domain in homeAssistants.keys) {
            assertNotEquals(domain, "mdi:bookmark", MdiIcons.resolveIconName(null, EntityState("$domain.demo", "unknown", emptyMap())))
        }
        for (domain in listOf("image_processing", "air_quality", "ai_task", "plant", "proximity", "simple_alarm", "stt", "tts", "wake_word", "zone")) {
            assertEquals(domain, homeAssistants[domain], MdiIcons.resolveIconName(null, EntityState("$domain.demo", "Hans", emptyMap())))
        }
        assertEquals("mdi:bookmark", MdiIcons.resolveIconName(null, EntityState("made_up.demo", "on", emptyMap())))
    }

    @Test fun theEntitysOwnIconComesFirst() {
        assertEquals("mdi:face-recognition", MdiIcons.resolveIconName(null, EntityState("image_processing.demo_face", "Hans", mapOf("icon" to "mdi:face-recognition"))))
        assertEquals("mdi:cat", MdiIcons.resolveIconName("mdi:cat", EntityState("image_processing.demo_face", "Hans", emptyMap())))
    }
}
