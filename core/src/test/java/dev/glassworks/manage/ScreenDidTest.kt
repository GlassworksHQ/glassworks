/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.screen.ScreenHistory.Did
import dev.glassworks.screen.ScreenHistory.Entry
import dev.glassworks.screen.ScreenReason
import dev.glassworks.screen.ScreenReason.Why
import dev.glassworks.settings.CoreSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

/** *Screen history* on Manage's Screen page (#5421): its words, and where it stands. */
class ScreenDidTest {
    private val android = Language.android
    private val now = 1_798_704_000_000L // 2026-12-31 08:00 UTC
    private val pages = ManagePages(TimeZone.getTimeZone("UTC")) { now }

    @Before fun english() { Language.android = { Locale.US }; Language.reset() }
    @After fun restore() { Language.android = android; Language.reset() }

    /** One reason of each kind. */
    private val each: Map<Why, ScreenReason> = listOf(
        ScreenReason.APPROACH, ScreenReason.TOUCH, ScreenReason.KEY, ScreenReason.BUTTON, ScreenReason.POWER, ScreenReason.idle(120),
        ScreenReason.MODE, ScreenReason.SETTINGS, ScreenReason.HOME_ASSISTANT, ScreenReason.REMOTE_CONTROL, ScreenReason.PANEL_CODE,
        ScreenReason.INTENT, ScreenReason.NOTIFICATION, ScreenReason.TIMER, ScreenReason.VOICE, ScreenReason.VIDEO, ScreenReason.SHARD,
        ScreenReason.SETUP, ScreenReason.NOT_READY, ScreenReason.UPDATE, ScreenReason.TEST_HOLD,
    ).associateBy { it.why }

    private fun say(did: Did, reason: ScreenReason) = ScreenDid.line(Entry(did, reason.why, now, reason.seconds))

    @Test fun everyKindOfReasonHasItsOwnWords() {
        assertEquals("a reason of each kind is tested", Why.entries.toSet(), each.keys)
        val on = mapOf(
            Why.NEAR to "because someone was near", Why.TOUCH to "because someone touched it", Why.KEY to "because a key was pressed",
            Why.BUTTON to "with the screen button", Why.POWER to "by the power button or Android", Why.IDLE to "nobody around for 2 minutes",
            Why.SLEEP_MODE to "because the sleep mode changed", Why.SETTINGS to "because the settings changed",
            Why.HOME_ASSISTANT to "from Home Assistant", Why.MANAGE to "from Manage", Why.CODE to "to show a code", Why.APP to "from another app",
            Why.NOTIFICATION to "because a notification came in", Why.TIMER to "because a timer finished",
            Why.VOICE to "because of the voice assistant", Why.CALL to "because of a call or a video", Why.SHARD to "for a shard",
            Why.SETUP to "for setup", Why.NOT_READY to "because the dashboard wasn't up yet", Why.UPDATE to "for an app update", Why.TEST to "for a test",
        )
        val stayed = on + mapOf(
            Why.NOTIFICATION to "because a notification was showing", Why.VOICE to "because the voice assistant was in use",
            Why.MANAGE to "because someone was using it from Manage",
        )
        for ((why, reason) in each) {
            assertEquals("On, ${on[why]}", say(Did.ON, reason))
            assertEquals("Bright again, ${on[why]}", say(Did.BRIGHT, reason))
            assertEquals("Off, ${on[why]}", say(Did.OFF, reason))
            assertEquals("Dimmed, ${on[why]}", say(Did.DIMMED, reason))
            assertEquals("Dimmed to black, ${on[why]}", say(Did.BLACK, reason))
            assertEquals("Stayed on, ${stayed[why]}", say(Did.STAYED, reason))
        }
        assertEquals("Someone was near, but that doesn't wake this screen", say(Did.REFUSED, ScreenReason.APPROACH))
        assertEquals("A shard wanted the screen on, but it had been turned off", say(Did.REFUSED, ScreenReason.SHARD))
        for (reason in each.values - ScreenReason.APPROACH - ScreenReason.SHARD) {
            assertEquals("Something wanted the screen on, but it had been turned off", say(Did.REFUSED, reason))
        }
    }

    @Test fun theIdleTimeIsInMinutesWhereItIsWholeOnes() {
        val said = listOf(15, 60, 90, 300).map { say(Did.OFF, ScreenReason.idle(it)) }
        assertEquals(listOf("Off, nobody around for 15 seconds", "Off, nobody around for 1 minute", "Off, nobody around for 90 seconds", "Off, nobody around for 5 minutes"), said)
    }

    @Test fun everyLanguageSaysAllOfIt() {
        val lines = Did.entries.flatMap { did -> each.values.map { did to it } }
        val english = lines.map { (did, r) -> say(did, r) }
        for (l in listOf("de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")) {
            Language.setProfile(l)
            lines.zip(english).forEach { (line, en) ->
                val said = say(line.first, line.second)
                assertFalse("$l: $said", said == en || said.contains('{') || said.contains("manage."))
            }
            assertEquals("$l: a line of its own for each kind", each.size, each.values.map { say(Did.ON, it) }.toSet().size)
        }
    }

    /** For 1, 2 and 5: Polish has a form of its own for each. */
    @Test fun theIdleTimeHasItsPluralFormsInEveryLanguage() {
        val said = mapOf(
            "en" to listOf("nobody around for 1 second", "nobody around for 2 seconds", "nobody around for 5 seconds",
                "nobody around for 1 minute", "nobody around for 2 minutes", "nobody around for 5 minutes"),
            "de" to listOf("1 Sekunde lang niemand da", "2 Sekunden lang niemand da", "5 Sekunden lang niemand da",
                "1 Minute lang niemand da", "2 Minuten lang niemand da", "5 Minuten lang niemand da"),
            "es" to listOf("nadie cerca durante 1 segundo", "nadie cerca durante 2 segundos", "nadie cerca durante 5 segundos",
                "nadie cerca durante 1 minuto", "nadie cerca durante 2 minutos", "nadie cerca durante 5 minutos"),
            "fr" to listOf("personne pendant 1 seconde", "personne pendant 2 secondes", "personne pendant 5 secondes",
                "personne pendant 1 minute", "personne pendant 2 minutes", "personne pendant 5 minutes"),
            "it" to listOf("nessuno per 1 secondo", "nessuno per 2 secondi", "nessuno per 5 secondi",
                "nessuno per 1 minuto", "nessuno per 2 minuti", "nessuno per 5 minuti"),
            "nl" to listOf("1 seconde niemand in de buurt", "2 seconden niemand in de buurt", "5 seconden niemand in de buurt",
                "1 minuut niemand in de buurt", "2 minuten niemand in de buurt", "5 minuten niemand in de buurt"),
            "pl" to listOf("nikogo przez 1 sekundę", "nikogo przez 2 sekundy", "nikogo przez 5 sekund",
                "nikogo przez 1 minutę", "nikogo przez 2 minuty", "nikogo przez 5 minut"),
            "pt-BR" to listOf("ninguém por perto durante 1 segundo", "ninguém por perto durante 2 segundos", "ninguém por perto durante 5 segundos",
                "ninguém por perto durante 1 minuto", "ninguém por perto durante 2 minutos", "ninguém por perto durante 5 minutos"),
            "sv" to listOf("ingen där på 1 sekund", "ingen där på 2 sekunder", "ingen där på 5 sekunder",
                "ingen där på 1 minut", "ingen där på 2 minuter", "ingen där på 5 minuter"),
        )
        for ((language, lines) in said) {
            Language.setProfile(language)
            val off = manageText("manage.history.off")
            assertEquals(language, lines.map { "$off, $it" }, listOf(1, 2, 5, 60, 120, 300).map { say(Did.OFF, ScreenReason.idle(it)) })
        }
    }

    private fun page(did: List<Entry>?, id: String = CoreSettings.SCREEN): String {
        val section = SettingsSection(id, "Page", listOf(
            SettingsItem.Note { "Right now" },
            SettingsItem.Blueprints(emptyList(), { dev.glassworks.pane.blueprintCard(emptyList(), it, dev.glassworks.pane.BlueprintAccess.Admin(emptyList()), "http://homeassistant.local:8123", "v1") }, {}),
        ))
        val status = PanelStatus("Glassworks Panel", "Android", "1.3", 0L, null, emptyList(), emptyList(), listOf(section), emptyList(), screenDid = did)
        return pages.section(status, ManagePages.Viewer("Alex", ""), "/$id", "Page", null, section)
    }

    @Test fun theScreenPageHasItAfterItsRowsAndBeforeTheBlueprints() {
        val html = page(listOf(Entry(Did.OFF, Why.IDLE, now - 60_000, seconds = 120), Entry(Did.STAYED, Why.NOTIFICATION, now - 86_400_000)))
        val at = listOf("Right now", "Screen history", "The latest 10, until the panel restarts.", "<time>07:59</time><span>Off, nobody around for 2 minutes</span>",
            """<div class="shr no"><time>30 Dec 08:00</time><span>Stayed on, because a notification was showing</span>""", manageText("manage.blueprints.title")).map { html.indexOf(it) }
        assertTrue("$at in $html", at.all { it >= 0 } && at == at.sorted())
    }

    @Test fun itSaysSoWhenThereIsNothingYet() {
        val html = page(emptyList())
        assertTrue(html.contains("Screen history") && html.contains("Nothing since the panel restarted."))
        assertFalse(html.contains("The latest 10"))
    }

    @Test fun noOtherPageHasIt() {
        assertFalse(page(emptyList(), "sound").contains("Screen history"))
        assertFalse("a host that keeps none", page(null).contains("Screen history"))
    }
}
