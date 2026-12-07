package dev.glassworks.s1.frame

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import dev.glassworks.radio.SysProps

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RootUpdateInstallerTest {
    /**
     * The boot image's side: `ctl.start s1kiosk_update` moves the status to [afterStart], from the
     * [answerFrom]th start on (the ones before find the service still running, and init ignores them).
     */
    private class Props(val afterStart: String? = null, val answerFrom: Int = 1) : SysProps {
        val p = HashMap<String, String>()
        val sets = ArrayList<Pair<String, String>>()
        var clock = 0L
        val starts get() = sets.count { it.first == "ctl.start" }
        override fun get(name: String) = p[name] ?: ""
        override fun set(name: String, value: String) {
            sets += name to value
            p[name] = value
            if (name == "ctl.start" && afterStart != null && starts >= answerFrom) p["sys.s1kiosk.update.status"] = afterStart
        }
        override fun sleep(ms: Long) { clock += ms }
    }

    private fun installer(props: Props) = RootUpdateInstaller(props, now = { props.clock })

    @Test fun onlyAFailedLastInstallIsReported() {
        val props = Props()
        assertNull(installer(props).lastFailure())
        props.p["sys.s1kiosk.update.status"] = "ok: sh.edm.s1kiosk 10200 -> 10300"
        assertNull(installer(props).lastFailure())
        props.p["sys.s1kiosk.update.status"] = "error: pending.apk is not owned by the kiosk"
        assertEquals("pending.apk is not owned by the kiosk", installer(props).lastFailure())
    }

    @Test fun installStartsTheServiceAndReportsItsError() {
        val props = Props(afterStart = "error: signature mismatch")
        val lines = ArrayList<String>()
        val failure = installer(props).install("1.2.3", installing = { lines += it }, over = { false })
        assertEquals("root update service: signature mismatch", failure)
        assertEquals(
            listOf("sys.s1kiosk.update.status" to "requested", "ctl.start" to "s1kiosk_update"),
            props.sets,
        )
        assertEquals(listOf("Installing 1.2.3 (root update service)"), lines)
    }

    @Test fun anOkStatusSaysRestarting() {
        val props = Props(afterStart = "ok: sh.edm.s1kiosk 10200 -> 10300")
        val lines = ArrayList<String>()
        assertNull(installer(props).install("1.2.3", installing = { lines += it }, over = { false }))
        assertEquals(listOf("Installing 1.2.3 (root update service)", "Installed 1.2.3; restarting"), lines)
    }

    @Test fun aServiceThatNeverStartsFailsAfterThirtySeconds() {
        val props = Props()
        val failure = installer(props).install("1.2.3", installing = {}, over = { false })
        assertEquals("the root update service did not start (s1kiosk_update)", failure)
        assertTrue(props.clock in 30_001L..32_000L)
    }

    @Test fun aRequestTheServiceMissedIsStartedAgainUntilItIsTaken() {
        // The service was finishing a compile: init ignored the first start, the third finds it gone.
        val props = Props(afterStart = "running: checking the request", answerFrom = 3)
        assertNull(installer(props).install("1.2.3", installing = {}, over = { props.clock >= 20_000 }))
        assertEquals(3, props.starts)
        assertTrue(props.clock in 20_000L..21_000L)
        assertEquals("running: checking the request", props.p["sys.s1kiosk.update.status"])
    }

    @Test fun anUnansweredRequestIsStartedAgainEveryFewSecondsWithinTheTimeout() {
        val props = Props()
        installer(props).install("1.2.3", installing = {}, over = { false })
        // 30 s at one start per 4 s: the first, then 7 more, none after the timeout.
        assertEquals(8, props.starts)
    }

    @Test fun aStatusThatMovedOnIsNeverStartedAgain() {
        val props = Props(afterStart = "running: installing")
        installer(props).install("1.2.3", installing = {}, over = { props.clock >= 20_000 })
        assertEquals(1, props.starts)
    }

    @Test fun anAttemptThatEndsStopsFollowingWithoutAFailure() {
        val props = Props(afterStart = "running: installing")
        assertNull(installer(props).install("1.2.3", installing = {}, over = { props.clock >= 5_000 }))
    }
}
