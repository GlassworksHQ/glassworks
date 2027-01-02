/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import dev.glassworks.immich.ImmichAlbum
import dev.glassworks.immich.ImmichException
import dev.glassworks.immich.ImmichVersion
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.ShardStatus
import dev.glassworks.shard.Words
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private fun photoSettings(words: Words, source: String, immich: ImmichSource.Status?) = photoSettings(words, source, immich, lightSensor = false)

/** The Photos section for each source and each state of the Immich connection. */
class PhotoSettingsTest {
    /** Words as their keys, with arguments: enough to see which line is shown. */
    private val words = object : Words {
        override val language = "en"
        override fun invoke(key: String, vararg args: Pair<String, Any?>) =
            if (args.isEmpty()) key else key + args.joinToString(prefix = "(", postfix = ")") { "${it.first}=${it.second}" }
    }

    private fun keys(rows: List<Setting>) = rows.mapNotNull {
        when (it) {
            is Setting.Choice -> it.key; is Setting.Text -> it.key; is Setting.Password -> it.key
            is Setting.Number -> it.key; is Setting.Switch -> it.key; else -> null
        }
    }
    private fun notes(rows: List<Setting>) = rows.filterIsInstance<Setting.Note>().map { it.text }

    @Test fun `home assistant is the default source, and the others are immich and no photos`() {
        val rows = photoSettings(words, PhotoKeys.HA, null)
        val source = rows.first() as Setting.Choice
        assertEquals(PhotoKeys.HA, source.default)
        assertEquals(listOf(PhotoKeys.HA, PhotoKeys.IMMICH, PhotoKeys.NONE), source.options.map { it.value })
        assertEquals(listOf("source", "folder", "interval", "clock", "night"), keys(rows))
        assertEquals("1.0's This panel reads as Home Assistant", PhotoKeys.HA, PhotoKeys.source("local"))
    }

    @Test fun `without photos there is nothing to set but the source and night mode`() {
        val rows = photoSettings(words, PhotoKeys.NONE, null)
        assertEquals(listOf("source", "night"), keys(rows))
        assertEquals(listOf("photos.noneHint"), notes(rows))
        assertEquals("a saved choice of it stays", PhotoKeys.NONE, PhotoKeys.source("none"))
        assertEquals("photos.statusNone" to ShardStatus.State.OK, photoStatus(words, PhotoKeys.NONE, null))
    }

    @Test fun `night mode is there and off with every source`() {
        for (source in listOf(PhotoKeys.HA, PhotoKeys.IMMICH, PhotoKeys.NONE)) {
            val night = photoSettings(words, source, null).filterIsInstance<Setting.Switch>().single { it.key == PhotoKeys.NIGHT }
            assertFalse(source, night.default)
            assertEquals("its entity is the shard's own, with an English name", SettingEntity.NONE, night.entity)
        }
    }

    @Test fun `a dark room can turn night mode on, off by default, only on a panel with a light sensor`() {
        for (source in listOf(PhotoKeys.HA, PhotoKeys.IMMICH, PhotoKeys.NONE)) {
            assertFalse(source, PhotoKeys.NIGHT_AUTO in keys(photoSettings(words, source, null, lightSensor = false)))
            val auto = photoSettings(words, source, null, lightSensor = true).last() as Setting.Switch
            assertEquals(source, PhotoKeys.NIGHT_AUTO, auto.key)
            assertFalse(source, auto.default)
        }
    }

    @Test fun `immich asks for an address and a write-only key, then says what it needs`() {
        val rows = photoSettings(words, PhotoKeys.IMMICH, ImmichSource.Status.NotSet)
        assertEquals(listOf("source", "immich_url", "immich_key", "interval", "videos", "clock", "night"), keys(rows))
        assertTrue(rows.any { it is Setting.Password && it.key == "immich_key" })
        assertTrue(notes(rows).contains("photos.connectFirst"))
        assertTrue(notes(rows).any { it.startsWith("photos.immichKeyHint(permissions=album.read, asset.read, asset.view") })
        assertFalse("no album choice before a connection", keys(rows).contains("immich_album"))
    }

    @Test fun `videos are off by default, and only immich has them`() {
        assertFalse((photoSettings(words, PhotoKeys.IMMICH, null).filterIsInstance<Setting.Switch>().single { it.key == PhotoKeys.VIDEOS }).default)
        for (source in listOf(PhotoKeys.HA, PhotoKeys.NONE)) assertFalse(source, PhotoKeys.VIDEOS in keys(photoSettings(words, source, null)))
    }

    @Test fun `connected, it says the version and offers the albums, with choose first`() {
        val albums = listOf(ImmichAlbum("9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f", "Trips", 2, null),
            ImmichAlbum("1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d", "Family", 40, null))
        val rows = photoSettings(words, PhotoKeys.IMMICH, ImmichSource.Status.Connected(ImmichVersion(3, 4, 2), albums, plainHttp = false))
        assertTrue(notes(rows).contains("photos.connected(version=3.4.2)"))
        val album = rows.filterIsInstance<Setting.Choice>().single { it.key == "immich_album" }
        assertEquals(listOf("", albums[0].id, albums[1].id), album.options.map { it.value })
        assertEquals("photos.chooseAlbum", album.options.first().label)
        assertEquals("", album.default)
        assertFalse(notes(rows).contains("photos.plainHttp"))
    }

    @Test fun `connected without an album it isn't done, and the albums can be looked up again`() {
        val trips = ImmichAlbum("9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f", "Trips", 2, null)
        val connected = ImmichSource.Status.Connected(ImmichVersion(3, 4, 2), listOf(trips), plainHttp = false)
        assertEquals("photos.chooseAlbum" to ShardStatus.State.PROBLEM, photoStatus(words, PhotoKeys.IMMICH, connected, album = false))
        assertEquals("photos.connected(version=3.4.2)" to ShardStatus.State.OK, photoStatus(words, PhotoKeys.IMMICH, connected, album = true))
        assertEquals("photos.noAlbums", photoStatus(words, PhotoKeys.IMMICH, ImmichSource.Status.Connected(ImmichVersion(3, 4, 2), emptyList(), false), album = false).first)
        fun button(s: ImmichSource.Status?) = photoSettings(words, PhotoKeys.IMMICH, s).filterIsInstance<Setting.Button>().singleOrNull()?.label
        assertEquals("photos.refreshNow", button(connected))
        assertEquals("photos.retryNow", button(ImmichSource.Status.Failed(ImmichException.Reason.UNREACHABLE, null)))
        assertEquals("nothing to connect to, or on its way", listOf(null, null), listOf(button(ImmichSource.Status.NotSet), button(null)))
    }

    @Test fun `plain http says so, and no albums says so`() {
        val rows = photoSettings(words, PhotoKeys.IMMICH, ImmichSource.Status.Connected(ImmichVersion(2, 0, 0), emptyList(), plainHttp = true))
        assertTrue(notes(rows).contains("photos.plainHttp"))
        assertTrue(notes(rows).contains("photos.noAlbums"))
        assertFalse(keys(rows).contains("immich_album"))
    }

    @Test fun `each failure has its line`() {
        fun note(s: ImmichSource.Status) = notes(photoSettings(words, PhotoKeys.IMMICH, s)).last()
        assertEquals("photos.errAddress", note(ImmichSource.Status.BadAddress))
        assertEquals("photos.connecting", notes(photoSettings(words, PhotoKeys.IMMICH, null)).last())
        assertEquals("photos.errUnreachable", note(ImmichSource.Status.Failed(ImmichException.Reason.UNREACHABLE, null)))
        assertEquals("photos.errNotImmich", note(ImmichSource.Status.Failed(ImmichException.Reason.NOT_IMMICH, null)))
        assertEquals("photos.errTooOld(version=1.142.1, minimum=2.0.0)", note(ImmichSource.Status.Failed(ImmichException.Reason.TOO_OLD, ImmichVersion(1, 142, 1))))
        assertEquals("photos.errKey", note(ImmichSource.Status.Failed(ImmichException.Reason.BAD_KEY, null)))
        assertTrue(note(ImmichSource.Status.Failed(ImmichException.Reason.MISSING_PERMISSION, null)).startsWith("photos.errPermission"))
        assertEquals("photos.errOther", note(ImmichSource.Status.Failed(ImmichException.Reason.BAD_RESPONSE, null)))
    }
}
