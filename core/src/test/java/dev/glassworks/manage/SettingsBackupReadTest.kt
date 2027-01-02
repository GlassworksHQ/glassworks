/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.Application
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Backup format validation, caps, Android `org.json` null handling, and token-bearing URL omission
 * promised in `docs/manage.md` ("Back up and restore settings").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SettingsBackupReadTest {

    @Test
    fun formatChecksDistinguishNewerAndInvalidFiles() {
        assertEquals(
            SettingsBackup.Read.Newer,
            SettingsBackup.read("""{"glassworks":"settings-backup","format":2,"settings":[]}"""),
        )
        for (bad in listOf(
            """{"glassworks":"settings-backup","format":0,"settings":[]}""",
            """{"glassworks":"settings-backup","format":-1,"settings":[]}""",
            """{"glassworks":"other","format":1,"settings":[]}""",
            """{"glassworks":"settings-backup","format":"1","settings":[]}""",
            """{"glassworks":"settings-backup","format":1}""",
            """not json""",
        )) {
            assertEquals(bad, SettingsBackup.Read.NotOne, SettingsBackup.read(bad))
        }
    }

    @Test
    fun jsonNullPanelMetadataNeverBecomesLiteralNullOnAndroid() {
        val raw = """{"glassworks":"settings-backup","format":1,"saved":null,"panel":{"name":null,"version":null},"settings":[]}"""
        val read = SettingsBackup.read(raw) as SettingsBackup.Read.Ok
        assertEquals("", read.backup.name)
        assertEquals("", read.backup.version)
        assertNull(read.backup.savedMs)
    }

    @Test
    fun capsEntriesAndTextLengthAndDeduplicatesBySectionAndKey() {
        val dup = """{"section":"screen","key":"idle","kind":"duration","value":"30","label":"Idle"}"""
        val second = """{"section":"screen","key":"idle","kind":"duration","value":"60","label":"Idle"}"""
        val longValue = "x".repeat(2001)
        val tooLong = """{"section":"screen","key":"long","kind":"text","value":"$longValue","label":"Long"}"""
        val raw = """{"glassworks":"settings-backup","format":1,"settings":[$dup,$second,$tooLong]}"""
        val read = SettingsBackup.read(raw) as SettingsBackup.Read.Ok
        assertEquals(1, read.backup.entries.size)
        assertEquals("30", read.backup.entries.single().value)
    }

    @Test
    fun addressesWithQueryFragmentOrAtSignAreOmittedWhilePlainUrlsStay() {
        var plainUrl = "https://example.com/wake.json"
        var queryUrl = "https://example.com/sound.mp3?token=secret"
        var hashUrl = "https://example.com/sound.mp3#secret"
        var atUrl = "https://user:pass@example.com/sound.mp3"
        val section = SettingsSection(
            "assist",
            "Assist",
            listOf(
                SettingsItem.Text("Plain", "", SettingsItem.TextKind.ADDRESS, { plainUrl }) { v, done -> plainUrl = v; done(null) },
                SettingsItem.Text("Query", "", SettingsItem.TextKind.ADDRESS, { queryUrl }) { v, done -> queryUrl = v; done(null) },
                SettingsItem.Text("Hash", "", SettingsItem.TextKind.ADDRESS, { hashUrl }) { v, done -> hashUrl = v; done(null) },
                SettingsItem.Text("At", "", SettingsItem.TextKind.ADDRESS, { atUrl }) { v, done -> atUrl = v; done(null) },
            ),
        )
        val status = PanelStatus(
            name = "Kitchen",
            frame = "S1 Plus",
            version = "1.3.0",
            uptimeMs = 0,
            haBase = "http://homeassistant.local:8123",
            tiles = emptyList(),
            panes = emptyList(),
            sections = listOf(section),
            about = emptyList(),
        )
        val written = SettingsBackup.of(status, 0L).write()
        assertFalse("query token omitted", "secret" in written)
        assertFalse("credentials omitted", "user:pass" in written)
        assertTrue("plain URL kept", "wake.json" in written)
        val read = (SettingsBackup.read(written) as SettingsBackup.Read.Ok).backup
        val byKey = read.entries.associateBy { it.key }
        assertFalse(byKey.getValue("Plain").left)
        assertEquals(plainUrl, byKey.getValue("Plain").value)
        for (k in listOf("Query", "Hash", "At")) {
            assertTrue("$k marked left", byKey.getValue(k).left)
            assertEquals("$k has empty value", "", byKey.getValue(k).value)
        }
    }
}
