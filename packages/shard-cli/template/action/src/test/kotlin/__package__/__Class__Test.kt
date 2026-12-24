package @@PACKAGE@@

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.esphome.ActionCall
import dev.glassworks.esphome.ApiAction
import dev.glassworks.shard.testing.FakeShardContext
import dev.glassworks.shard.testing.runShard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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

    private fun @@CLASS@@.ask(question: String) {
        val action = entities().filterIsInstance<ApiAction>().single()
        action.invoke(ActionCall(action, mapOf("question" to question), false))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun View.button(text: String): View? = when {
        this is TextView && this.text.toString() == text -> this
        this is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).button(text) }
        else -> null
    }

    @Test fun `the answer goes back to Home Assistant`() = panel.runShard(@@CLASS@@()) { shard ->
        shard.ask("Close the garage?")
        panel.overlays.current!!.view!!.button("ask.yes")!!.performClick()
        assertEquals(listOf("shard_@@ID@@_answer" to "yes"), panel.sentEvents)
    }

    @Test fun `no answer is an answer too`() = panel.runShard(@@CLASS@@()) { shard ->
        shard.ask("Close the garage?")
        panel.overlays.current!!.dismiss()
        assertEquals(listOf("shard_@@ID@@_answer" to "none"), panel.sentEvents)
    }

    @Test fun `an empty question fails the call`() {
        panel.runShard(@@CLASS@@()) { shard -> assertThrows(IllegalArgumentException::class.java) { shard.ask(" ") } }
    }
}
