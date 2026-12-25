package @@PACKAGE@@

import dev.glassworks.shard.testing.FakeShardContext
import dev.glassworks.shard.testing.runShard
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class @@CLASS@@Test {
    private val panel = FakeShardContext(RuntimeEnvironment.getApplication(), id = "@@ID@@")

    @Test fun `it shows and goes`() = panel.runShard(@@CLASS@@()) {
        val view = panel.screensaver.show(RuntimeEnvironment.getApplication())
        assertSame(view, panel.screensaver.showing)
        panel.screensaver.hide()
        assertNull(panel.screensaver.showing)
    }
}
