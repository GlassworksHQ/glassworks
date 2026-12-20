/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.content.Context
import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.SensorEntity
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A shard's entities: its own namespace, no id twice, a handful uncategorised, and settings as CONFIG entities. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardEntitiesTest {
    private fun button(id: String, category: EntityCategory = EntityCategory.NONE) = ButtonEntity(id, id, category = category) {}

    private fun refused(says: String, block: () -> Unit) {
        try {
            block()
            fail("not refused")
        } catch (e: ShardEntities.Refused) {
            assertTrue(e.message, e.message!!.contains(says))
        }
    }

    @Test fun `entities live under shard_id_`() {
        ShardEntities.check("hello", listOf(button("shard_hello_wave")))
        refused("isn't in its namespace") { ShardEntities.check("hello", listOf(button("screen"))) }
        refused("isn't in its namespace") { ShardEntities.check("hello", listOf(button("shard_other_wave"))) }
        refused("isn't in its namespace") { ShardEntities.check("hello", listOf(button("shard_hello_"))) }
        // Another shard whose id starts the same: the underscore after the id keeps them apart.
        refused("isn't in its namespace") { ShardEntities.check("hel", listOf(button("shard_hello_wave"))) }
    }

    @Test fun `no object id twice`() {
        refused("share the object id shard_hello_wave") { ShardEntities.check("hello", listOf(button("shard_hello_wave"), button("shard_hello_wave"))) }
    }

    @Test fun `at most a handful uncategorised, as panes`() {
        val primary = (1..ShardEntities.MAX_PRIMARY).map { button("shard_hello_b$it") }
        ShardEntities.check("hello", primary + (1..10).map { button("shard_hello_c$it", EntityCategory.CONFIG) })
        refused("more than ${ShardEntities.MAX_PRIMARY}") { ShardEntities.check("hello", primary + button("shard_hello_extra")) }
        ShardEntities.check("hello", primary + SensorEntity("shard_hello_cpu", "CPU", category = EntityCategory.DIAGNOSTIC, get = { 1f }))
    }

    @Test fun `actions don't count toward the cap, and only the panel's Home Assistant may run one`() {
        val primary = (1..ShardEntities.MAX_PRIMARY).map { button("shard_hello_b$it") }
        val called = ArrayList<String>()
        val call = dev.glassworks.esphome.ApiAction("shard_hello_call", listOf(dev.glassworks.esphome.ActionArg("to", dev.glassworks.esphome.ActionArgType.STRING))) { c -> called += c.string("to"); null }
        val hangUp = dev.glassworks.esphome.ApiAction("shard_hello_hang_up") { null }
        val listed = ShardEntities.check("hello", primary + call + hangUp)
        val published = listed.filterIsInstance<dev.glassworks.esphome.ApiAction>()
        assertEquals(listOf("shard_hello_call", "shard_hello_hang_up"), published.map { it.objectId })
        assertTrue("auth-only, whatever the shard set", published.all { it.authOnly })
        // Core's own action stands in front of the shard's, so the shard can't turn that off later.
        assertFalse(published.any { it === call || it === hangUp })
        call.authOnly = false
        assertTrue(published.first().authOnly)
        assertEquals(call.args, published.first().args)
        assertEquals(call.supportsResponse, published.first().supportsResponse)
        // And it runs the shard's handler with the same arguments.
        published.first().invoke(dev.glassworks.esphome.ActionCall(published.first(), mapOf("to" to "101"), false))
        assertEquals(listOf("101"), called)
        // Still in the namespace like any entity.
        refused("isn't in its namespace") { ShardEntities.check("hello", listOf(dev.glassworks.esphome.ApiAction("call") { null })) }
    }

    @Test fun `a sign-in is never an entity`() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("shard_hello", Context.MODE_PRIVATE)
        assertEquals(emptyList<String>(), ShardEntities.forSettings("hello", listOf(Setting.SignIn("account", "Account")), prefs) {}.map { it.objectId })
        assertEquals(emptyList<String>(), ShardEntities.definitions(listOf(Setting.SignIn("account", "Account"))))
    }

    @Test fun `settings that ask for one are CONFIG entities, off unless marked`() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("shard_hello", Context.MODE_PRIVATE)
        val changed = ArrayList<String>()
        val items = listOf(
            Setting.Switch("chime", "Chime", "", true, SettingEntity.DISABLED_BY_DEFAULT),
            Setting.Text("greeting", "Greeting", "", "Hi", SettingEntity.ENABLED),
            Setting.Number("volume", "Volume", "", 0f, 10f, 1f, "", 5f, SettingEntity.NONE),
            Setting.Note("A note"),
        )
        val entities = ShardEntities.forSettings("hello", items, prefs) { changed += it }
        assertEquals(listOf("shard_hello_chime", "shard_hello_greeting"), entities.map { it.objectId })
        assertTrue(entities.all { it.category == EntityCategory.CONFIG })
        assertTrue(entities[0].disabledByDefault)
        assertFalse(entities[1].disabledByDefault)
        // Home Assistant turns the chime off: the value is the shard's, in its prefs, and it hears of it.
        val chime = entities[0] as SwitchEntity
        assertEquals("On", chime.shownState())
        chime.command(dev.glassworks.esphome.ProtoMessage(dev.glassworks.esphome.ProtoWriter().fixed32(1, chime.key, true).bool(2, false).toByteArray()))
        assertFalse(prefs.getBoolean("chime", true))
        assertEquals(listOf("chime"), changed)
        ShardEntities.check("hello", entities)
    }
}
