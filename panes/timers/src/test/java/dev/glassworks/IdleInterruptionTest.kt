package dev.glassworks

import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IdleInterruptionTest {
    @Test fun idleYieldsToVisibleContent() {
        val layer = TimerOverlay(RuntimeEnvironment.getApplication())
        TimerBoard.reset()
        try {
            assertFalse(layer.interruptsIdle)
            TimerBoard.update(listOf(TimerBoard.Entry("tea", "Tea", 60, 60, true)))
            assertTrue(layer.interruptsIdle)
            TimerBoard.finished("Tea")
            TimerBoard.update(emptyList())
            layer.refresh()
            assertTrue(layer.interruptsIdle)
        } finally { TimerBoard.reset() }
    }
}
