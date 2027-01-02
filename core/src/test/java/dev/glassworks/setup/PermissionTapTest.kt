/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.pm.PackageManager
import dev.glassworks.platform.PermissionAnswer
import dev.glassworks.platform.PermissionAnswer.CLOSED
import dev.glassworks.platform.PermissionAnswer.NO
import dev.glassworks.platform.PermissionAnswer.NOT_SHOWN
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What a tap's denial was, and that no wrong guess leaves a button that does nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PermissionTapTest {
    private val app = RuntimeEnvironment.getApplication()
    private val cam = Manifest.permission.CAMERA
    private val mic = Manifest.permission.RECORD_AUDIO
    private var clock = 0L
    private var focus = true
    private val said = ArrayList<PermissionAnswer?>()
    private fun tap() = PermissionTap(Robolectric.buildActivity(Activity::class.java).setup().get(), 4, { focus }, { clock })
    private fun rationale(yes: Boolean) = shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(cam, yes)

    /** Asks for [permission]; the denial is back after [ms], with the window focus [away] or not. */
    private fun PermissionTap.denied(ms: Long, away: Boolean = true, permission: String = cam): PermissionAnswer? {
        said.clear()
        ask(listOf(permission)) { said += it }
        clock += ms
        focus = !away
        result(arrayOf(permission), intArrayOf(PackageManager.PERMISSION_DENIED))
        focus = true
        assertEquals("one answer", 1, said.size)
        return said.single()
    }

    /** With the focus still here there was no question, however busy the panel. */
    @Test fun withTheFocusKeptNothingWasShown() {
        for (ms in listOf(80L, 600L, 3_000L)) assertEquals("after $ms ms", NOT_SHOWN, tap().denied(ms, away = false))
    }

    /** Android often takes the focus without a question too (11 to 15, on emulators). */
    @Test fun withTheFocusGoneOnlyAQuickAnswerSaysSo() {
        assertEquals("Android alone", NOT_SHOWN, tap().denied(80))
        assertEquals("somebody read it", CLOSED, tap().denied(3_000))
        tap().run {
            assertEquals("a very quick Back is taken for none", NOT_SHOWN, denied(400))
            assertEquals("and the next tap asks, as ever", CLOSED, denied(3_000))
        }
    }

    /** Android alone on a busy panel looks like a closed question once: the second tap leads on, and at the latest the third. */
    @Test fun aButtonNeverStaysWithoutEffect() {
        tap().run { assertEquals(listOf(CLOSED, NOT_SHOWN), List(2) { denied(600) }) }
        tap().run { assertEquals(listOf(CLOSED, CLOSED, NOT_SHOWN), List(3) { denied(5_000) }) }
    }

    @Test fun somethingElseInBetweenCountsAnew() {
        tap().run {
            assertEquals(CLOSED, denied(600))
            assertEquals("another permission", CLOSED, denied(600, permission = mic))
            assertEquals(CLOSED, denied(600))
            rationale(true)
            assertEquals("closed after an earlier no", NOT_SHOWN, denied(600))
        }
        rationale(false)
        tap().run {
            assertEquals(CLOSED, denied(600))
            said.clear()
            ask(listOf(cam)) { said += it }
            rationale(true)
            result(arrayOf(cam), intArrayOf(PackageManager.PERMISSION_DENIED))
            assertEquals(listOf(NO), said)
            assertEquals("after a no", CLOSED, denied(600))
        }
    }

    /** Another language with the question up: the answer comes to an activity that didn't ask, and its button asks again. */
    @Test fun anAnswerToTheActivityBeforeLeavesTheButtonReady() {
        tap().ask(listOf(cam)) { said += it }
        val next = tap()
        next.result(arrayOf(cam), intArrayOf(PackageManager.PERMISSION_DENIED))
        assertEquals(emptyList<PermissionAnswer?>(), said)
        assertEquals(CLOSED, next.denied(3_000))
    }

    /** Android called the question off (another was up): no answer, and the next tap asks. */
    @Test fun calledOffIsNoAnswer() {
        tap().run {
            ask(listOf(cam)) { said += it }
            result(emptyArray(), IntArray(0))
            assertEquals(emptyList<PermissionAnswer?>(), said)
            assertEquals(CLOSED, denied(3_000))
        }
    }

    @Test fun allowedIsNoDenial() {
        tap().run {
            ask(listOf(cam)) { said += it }
            result(arrayOf(cam), intArrayOf(PackageManager.PERMISSION_GRANTED))
            assertEquals(listOf<PermissionAnswer?>(null), said)
        }
    }
}
