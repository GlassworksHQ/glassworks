/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.hello

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.shard.Setting
import dev.glassworks.shard.testing.FakeShardContext
import dev.glassworks.shard.testing.press
import dev.glassworks.shard.testing.runShard
import dev.glassworks.shard.testing.settingChanged
import dev.glassworks.shard.testing.viewChanged
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The shard itself, on a fake panel (shard-sdk-testing): what Home Assistant's Wave button does. Keep tests like this in
 * your own shard; the fake context grows with the SDK, so they keep compiling when you update it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HelloShardTest {
    private val context = FakeShardContext(RuntimeEnvironment.getApplication(), id = "hello")

    private fun texts(view: View): List<String> = when (view) {
        is TextView -> listOf(view.text.toString())
        is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }

    @Test fun `Wave shows the owner's greeting and counts it`() {
        context.runShard(HelloShard()) { shard ->
            val wave = shard.entities().single() as ButtonEntity
            assertEquals("shard_hello_wave", wave.objectId)
            context.settingChanged(shard, "greeting", "Hi from the hallway")
            context.press(wave)
            shadowOf(Looper.getMainLooper()).idle()
            val card = checkNotNull(context.overlays.current?.view)
            assertTrue(texts(card).toString(), "Hi from the hallway" in texts(card))
            // Its picture, from the module's own src/main/shard/assets.
            assertEquals(listOf("wave.png"), context.assets.opened)
            assertEquals(listOf("wave.png"), context.assets.list(""))
            assertEquals("hello.waves(count=1)", (context.settings.current.last() as Setting.Note).text)
        }
        // runShard checked that stop took the greeting down.
    }

    @Test fun `the settings page says which view the dashboard shows`() {
        context.runShard(HelloShard()) { shard ->
            context.viewChanged(shard, "/lovelace/kitchen")
            val notes = context.settings.current.filterIsInstance<Setting.Note>().map { it.text }
            assertEquals(listOf("hello.view(path=/lovelace/kitchen)", "hello.waves(count=0)"), notes)
        }
    }
}
