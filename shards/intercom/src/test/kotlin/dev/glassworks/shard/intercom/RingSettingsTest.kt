/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.ContextWrapper
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.testing.FakeShardContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The ringtone and the ring's volume, from the settings to what rings and how loud. */
class RingSettingsTest {
    private class Stream(override val max: Int = 7, override var index: Int = 6, override var movable: Boolean = true) : CallStream.Stream
    private class Store(override var raisedFrom: Int = -1) : CallStream.Store

    private val context = FakeShardContext(ContextWrapper(null), "intercom")
    private val prefs = context.prefs
    private val stream = Stream()
    private val store = Store()
    private val own = OwnSound(prefs, context.files, {}, { true })
    private var tones = listOf(RingSettings.Tone("No_Limits", "content://a/2"), RingSettings.Tone("Kuma", "content://a/1"))
    private fun make() = RingSettings(prefs, { context.words }, stream, CallStream(stream, store), own) { tones }
    private val ring = make()

    private fun volume() = ring.settings().filterIsInstance<Setting.Number>().single()
    private fun choice() = ring.settings().filterIsInstance<Setting.Choice>().single()

    @Test fun `until the owner sets a volume the ring is Android's, and the setting says how loud that is`() {
        assertEquals("6 of 7, in steps of 5", 85f, volume().default, 0f)
        assertEquals(SettingEntity.DISABLED_BY_DEFAULT, volume().entity)
        assertEquals(1f, ring.begin(), 0f)
        assertEquals("not touched", 6, stream.index)
        ring.end()
        assertEquals(6, stream.index)
    }

    @Test fun `a volume the owner set rings at that level, and Android's comes back after`() {
        prefs.values["ring_volume"] = 50f
        assertEquals(0.25f, ring.begin(), 0.0001f)
        assertEquals("full while it rings, so the level is the setting's alone", 7, stream.index)
        prefs.values["ring_volume"] = 100f
        assertEquals("moved while it rings", 1f, ring.begin(), 0f)
        ring.end()
        assertEquals("the owner's own, not the full it was raised to", 6, stream.index)
    }

    @Test fun `the default never moves, so the setting's entity doesn't change while it rings`() {
        prefs.values["ring_volume"] = 50f
        ring.begin()
        assertEquals(7, stream.index)
        assertEquals(85f, volume().default, 0f)
        // The app died there: the next start's default is the owner's level, not the full it was left at.
        prefs.values.remove("ring_volume")
        assertEquals(85f, make().settings().filterIsInstance<Setting.Number>().single().default, 0f)
        ring.end()
        stream.index = 1
        assertEquals(85f, volume().default, 0f)
    }

    @Test fun `a silenced Android stays silent, and silenced mid-ring its level comes back once it may`() {
        prefs.values["ring_volume"] = 50f
        stream.movable = false
        ring.begin()
        ring.end()
        assertEquals(6, stream.index)
        stream.movable = true
        stream.index = 0
        ring.begin()
        assertEquals("a ring at 0 isn't raised", 0, stream.index)

        stream.index = 6
        ring.begin()
        stream.movable = false
        ring.end()
        assertEquals("not touched while silenced", 7, stream.index)
        stream.movable = true
        ring.begin()
        ring.end()
        assertEquals("the owner's own, after the next ring", 6, stream.index)
    }

    @Test fun `a volume of 0 is silence, with Android's stream left alone`() {
        prefs.values["ring_volume"] = 0f
        assertEquals(0f, ring.begin(), 0f)
        assertEquals(6, stream.index)
    }

    @Test fun `the panel's ringtones are offered by title, after its own and the owner's`() {
        assertEquals("before they're read", listOf("panel", "own"), choice().options.map { it.value })
        ring.load()
        assertEquals(listOf("panel", "own", "title:Kuma", "title:No_Limits"), choice().options.map { it.value })
        assertEquals("No Limits", choice().options.last().label)
        assertEquals("panel", choice().default)
        assertNull("the panel's own", ring.chosen)
    }

    @Test fun `a call before the ringtones are read reads them`() {
        prefs.values["ringtone"] = "title:Kuma"
        assertEquals("content://a/1", ring.chosen)
    }

    @Test fun `a chosen ringtone the panel no longer has stays chosen, and the panel's own rings`() {
        ring.load()
        prefs.values["ringtone"] = "title:Kuma"
        tones = tones.take(1)
        ring.load()
        assertEquals(listOf("panel", "own", "title:No_Limits", "title:Kuma"), choice().options.map { it.value })
        assertNull(ring.chosen)
    }

    @Test fun `the owner's sound rings once it's there, and its address shows only when it's chosen`() {
        prefs.values["ringtone"] = "own"
        assertNull("nothing yet: the panel's own rings", ring.chosen)
        val shown = ring.settings().filterIsInstance<Setting.ShownWhen>().single()
        assertEquals("ringtone" to listOf("own"), shown.key to shown.values)
        assertEquals("ringtone_address", (shown.settings.first() as Setting.Text).key)
        assertEquals("intercom.ringtone.none", (shown.settings.last() as Setting.Note).text)

        context.files.resolve("ringtone").writeText("a sound")
        prefs.values["ringtone_kept"] = "http://192.0.2.5/ring.mp3"
        assertEquals(context.files.resolve("ringtone").path, ring.chosen)
    }
}
