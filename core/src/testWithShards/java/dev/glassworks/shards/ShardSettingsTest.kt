/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.content.Context
import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The richer settings (#2491) as both surfaces get them: each kind made of the items the panel and Manage already draw,
 * saving what `Setting.list` and the shard's prefs read back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardSettingsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs by lazy { app.getSharedPreferences("shard_settings_test", Context.MODE_PRIVATE).apply { edit().clear().commit() } }
    private val secrets by lazy {
        val sealer = dev.glassworks.secrets.SecretStore(javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().let { k -> { k } })
        ShardSecrets("test", app.getSharedPreferences("shard_settings_test_secrets", Context.MODE_PRIVATE), sealer)
    }
    private val changed: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())
    private val entities = ShardEntityList(
        { listOf("light.porch" to "Porch", "light.hallway" to "Hallway", "binary_sensor.hall_motion" to "Hall motion") },
        inBackground = { it.run() },
    )
    private var lines = mapOf<String, ShardButtonLine>()

    @Before fun english() = Language.setProfile("en")
    @After fun reset() = Language.reset()

    private fun section(vararg settings: Setting, list: ShardEntityList = entities, now: ((String) -> Setting?)? = null): SettingsSection {
        val all = settings.toList()
        return shardSection("shard_test", "Test", all, prefs, secrets, current = now ?: { key -> all.flat().firstOrNull { it.settingKey() == key } },
            entities = list, buttonLine = { lines[it] }) { changed += it }
    }

    private fun change(item: SettingsItem, raw: String): String? {
        var answer: String? = "not answered"
        SettingsChange.change(item, raw) { answer = it }
        return answer
    }

    private fun group(s: SettingsSection) = s.items.filterIsInstance<SettingsItem.Group>().single()

    @Test fun `a color is edited as #rrggbb and saved as an Int`() {
        val color = Setting.Color("color", "Color", "The light's color", 0xFFB060)
        val items = section(color).items
        val text = items.first() as SettingsItem.Text
        assertEquals("its detail is a line under it", "The light's color", (items[1] as SettingsItem.Note).text())
        assertEquals(SettingsItem.TextKind.COLOR, text.kind)
        assertEquals("#ffb060", text.value())
        assertNull(change(text, "#00FF80"))
        assertEquals(0x00FF80, prefs.getInt("color", 0))
        assertEquals("#00ff80", (section(color).items.first() as SettingsItem.Text).value())
        assertEquals(listOf("color"), changed)
        assertEquals("SettingsChange checks what's typed first", "Use a color like #38bdf8.", change(text, "orange"))
    }

    @Test fun `a time of day is picked in 15-minute steps and saved as minutes`() {
        val from = Setting.TimeOfDay("from", "From", "When it starts", 22 * 60 + 5)
        val items = section(from).items
        val choice = items.first() as SettingsItem.Choice
        val options = choice.options()
        assertEquals(97, options.size) // 96 steps, and the default between two
        assertEquals("1325" to "22:05", options.first { it.first == "1325" })
        assertEquals("0" to "00:00", options.first())
        assertEquals("1325", choice.value())
        assertNull(change(choice, "390"))
        assertEquals(390, prefs.getInt("from", 0))
        assertTrue("its detail is a line under it", (items[1] as SettingsItem.Note).text() == "When it starts")
        assertEquals(SettingsChange.PICK, change(choice, "1441"))
    }

    @Test fun `one entity is picked from Home Assistant's, in its domains, or none`() {
        val motion = Setting.EntityPicker("motion", "Motion sensor", "", listOf("binary_sensor"), multiple = false)
        val choice = section(motion).items.single() as SettingsItem.Choice
        assertEquals(listOf("" to "None", "binary_sensor.hall_motion" to "Hall motion"), choice.options())
        assertEquals("", choice.value())
        assertNull(change(choice, "binary_sensor.hall_motion"))
        assertEquals("binary_sensor.hall_motion", prefs.getString("motion", null))
        assertNull(change(choice, ""))
        assertFalse(prefs.contains("motion"))
    }

    @Test fun `a picked entity Home Assistant no longer lists stays offered`() {
        prefs.edit().putString("motion", "binary_sensor.gone").commit()
        val motion = Setting.EntityPicker("motion", "Motion sensor", "", listOf("binary_sensor"), multiple = false)
        val choice = section(motion).items.single() as SettingsItem.Choice
        assertTrue(choice.options().contains("binary_sensor.gone" to "binary_sensor.gone"))
    }

    @Test fun `several entities are a list with Remove on each and Add below`() {
        val lights = Setting.EntityPicker("lights", "Lights", "The lights it turns on", listOf("light"), multiple = true)
        var g = group(section(lights))
        assertEquals("Lights", g.title)
        assertEquals("The lights it turns on", (g.items[0] as SettingsItem.Note).text())
        assertEquals("Nothing on the list yet.", (g.items[1] as SettingsItem.Note).text())
        val add = g.items.last() as SettingsItem.Choice
        assertEquals("Add an entity", add.title)
        assertEquals(listOf("light.hallway" to "Hallway", "light.porch" to "Porch"), add.options())
        assertNull(change(add, "light.porch"))
        assertNull(change((group(section(lights)).items.last() as SettingsItem.Choice), "light.hallway"))
        assertEquals(listOf("light.porch", "light.hallway"), Setting.list(prefs, "lights"))

        g = group(section(lights))
        val rows = g.items.filterIsInstance<SettingsItem.Action>()
        assertEquals(listOf("Porch", "Hallway"), rows.map { it.title })
        assertEquals("light.porch", rows[0].detail())
        assertEquals("Remove", rows[0].label)
        assertTrue("a picked one isn't offered again", (g.items.last() as SettingsItem.Choice).options().isEmpty())
        assertNull(change(rows[0], SettingsItem.Action.RUN))
        assertEquals(listOf("light.hallway"), Setting.list(prefs, "lights"))
    }

    @Test fun `without Home Assistant's entities the list says so instead of Add`() {
        val lights = Setting.EntityPicker("lights", "Lights", "", listOf("light"), multiple = true)
        val g = group(section(lights, list = ShardEntityList.NONE))
        assertEquals("Home Assistant's entities can't be listed right now.", (g.items.last() as SettingsItem.Note).text())
    }

    @Test fun `a text list starts from its default, refuses blanks and repeats, and fills up`() {
        val words = Setting.TextList("words", "Greetings", "", listOf("Welcome home"), maxItems = 2)
        var g = group(section(words))
        assertEquals(listOf("Welcome home"), g.items.filterIsInstance<SettingsItem.Action>().map { it.title })
        val add = g.items.last() as SettingsItem.Text
        assertEquals("Add to the list", add.title)
        assertEquals("Type something to add.", change(add, "  "))
        assertEquals("That's already on the list.", change(add, "Welcome home"))
        assertNull(change(add, "Mind the step"))
        assertEquals(listOf("Welcome home", "Mind the step"), Setting.list(prefs, "words"))
        g = group(section(words))
        assertEquals("The list is full. Remove one to add another.", (g.items.last() as SettingsItem.Note).text())
        assertNull(change(g.items.filterIsInstance<SettingsItem.Action>().first(), SettingsItem.Action.RUN))
        assertEquals(listOf("Mind the step"), Setting.list(prefs, "words"))
        assertEquals("an emptied list stays empty, not back to its default", emptyList<String>(),
            Setting.list(prefs.apply { edit().putString("words", "[]").commit() }, "words"))
        assertEquals("Nothing on the list yet.", (group(section(words)).items.first() as SettingsItem.Note).text())
    }

    @Test fun `ShownWhen shows its settings only while the one it follows has one of its values`() {
        val schedule = Setting.Switch("schedule", "Only at night", "", false, SettingEntity.NONE)
        val times = Setting.ShownWhen("schedule", listOf("true"), listOf(Setting.TimeOfDay("from", "From", "", 22 * 60)))
        assertEquals(listOf("Only at night"), section(schedule, times).items.map { SettingsChange.titleOf(it) })
        prefs.edit().putBoolean("schedule", true).commit()
        assertEquals(listOf("Only at night", "From"), section(schedule, times).items.map { SettingsChange.titleOf(it) })
        val mode = Setting.Choice("mode", "Mode", "", listOf(Setting.Option("a", "A"), Setting.Option("b", "B")), "a", SettingEntity.NONE)
        val forB = Setting.ShownWhen("mode", listOf("b"), listOf(Setting.Color("color", "Color", "", 0)))
        assertEquals(1, section(mode, forB).items.size)
        prefs.edit().putString("mode", "b").commit()
        assertEquals(2, section(mode, forB).items.size)
    }

    @Test fun `a button's row says how its work is going, then how it went`() {
        val button = Setting.Button("test", "Try it", "Turns the lights on for 10 seconds", "Try")
        fun detail() = (section(button).items.single() as SettingsItem.Action).detail()
        assertEquals("Turns the lights on for 10 seconds", detail())
        lines = mapOf("test" to ShardButtonLine(null, null, true))
        assertEquals("Working…", detail())
        lines = mapOf("test" to ShardButtonLine(0.4f, null, true))
        assertEquals("Working… 40%", detail())
        lines = mapOf("test" to ShardButtonLine(null, "Both lights answered", true))
        assertEquals("Both lights answered", detail())
        lines = mapOf("test" to ShardButtonLine(null, "The porch light didn't answer", false))
        assertEquals("Didn't work: The porch light didn't answer", detail())
    }

    @Test fun `an editor made for one picker never saves into another kind under the same key`() {
        prefs.edit().putString("lights", "light.porch").commit()
        val single = Setting.EntityPicker("lights", "Lights", "", listOf("light"), multiple = false)
        val multiple = Setting.EntityPicker("lights", "Lights", "", listOf("light"), multiple = true)
        // The page was drawn for one light; the shard's update made it a list before the owner picked.
        var current: Setting = single
        val choice = section(single, now = { current.takeIf { _ -> it == "lights" } }).items.first() as SettingsItem.Choice
        current = multiple
        assertEquals(SettingsChange.CANT_NOW, change(choice, "light.hallway"))
        assertEquals("light.porch", prefs.getString("lights", null))
        // And the other way: a Remove drawn for the list, after the shard made it one light again.
        prefs.edit().putString("lights", "[\"light.porch\"]").commit()
        current = multiple
        val remove = group(section(multiple, now = { current.takeIf { _ -> it == "lights" } })).items.filterIsInstance<SettingsItem.Action>().single()
        current = single
        assertEquals(SettingsChange.CANT_NOW, change(remove, SettingsItem.Action.RUN))
        assertEquals("[\"light.porch\"]", prefs.getString("lights", null))
        assertTrue(changed.isEmpty())
    }

    @Test fun `two list edits at once both land`() {
        val words = Setting.TextList("words", "Greetings", "", emptyList(), maxItems = 100)
        val adds = (0 until 40).map { n -> group(section(words)).items.last() as SettingsItem.Text to "word $n" }
        val threads = adds.chunked(10).map { chunk ->
            Thread { for ((add, word) in chunk) { var answer: String? = "x"; add.save(word) { answer = it }; assertNull(answer) } }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals((0 until 40).map { "word $it" }.toSet(), Setting.list(prefs, "words").toSet())
        assertEquals(40, Setting.list(prefs, "words").size)
    }

    @Test fun `a slow first read says it's reading, and the page built after it has the list`() {
        val queued = ArrayList<Runnable>()
        val slow = ShardEntityList({ listOf("light.porch" to "Porch") }, inBackground = { queued += it })
        val lights = Setting.EntityPicker("lights", "Lights", "", listOf("light"), multiple = true)
        val motion = Setting.EntityPicker("motion", "Light", "", listOf("light"), multiple = false)
        val before = section(lights, motion, list = slow)
        assertEquals("Reading Home Assistant's entities…", (group(before).items.last() as SettingsItem.Note).text())
        assertEquals("Reading Home Assistant's entities…", (before.items.last() as SettingsItem.Note).text())
        queued.forEach { it.run() }
        val after = section(lights, motion, list = slow)
        assertEquals("Add an entity", (group(after).items.last() as SettingsItem.Choice).title)
        assertTrue("the single picker has its line no more", after.items.last() is SettingsItem.Choice)
        assertEquals(listOf("" to "None", "light.porch" to "Porch"), (after.items.last() as SettingsItem.Choice).options())
    }
}
