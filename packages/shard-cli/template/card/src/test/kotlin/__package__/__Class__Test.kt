package @@PACKAGE@@

import android.os.Looper
import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.shard.testing.FakeShardContext
import dev.glassworks.shard.testing.press
import dev.glassworks.shard.testing.runShard
import dev.glassworks.shard.testing.settingChanged
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class @@CLASS@@Test {
    private val panel = FakeShardContext(RuntimeEnvironment.getApplication(), id = "@@ID@@")

    @Test fun `the button shows the owner's message`() = panel.runShard(@@CLASS@@()) { shard ->
        panel.settingChanged(shard, "message", "The gate is open")
        panel.press(shard.entities().single() as ButtonEntity)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("The gate is open", panel.overlays.current?.message)
        // runShard then stops the shard, and fails if the card is still up.
    }
}
