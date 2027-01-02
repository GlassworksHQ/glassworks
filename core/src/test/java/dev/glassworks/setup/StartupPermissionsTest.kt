/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.pm.PackageManager
import dev.glassworks.frame.Capability
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.PaneSwitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What's asked again, when, and what a no is. The real activity has it in the generic app's StartupPermissionsTest. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StartupPermissionsTest {
    private val app = RuntimeEnvironment.getApplication()
    private val mic = Manifest.permission.RECORD_AUDIO
    private val cam = Manifest.permission.CAMERA
    private val file = app.getSharedPreferences("panes", 0)
    private val day = PermissionAsks.DAY_MS
    private var now = 1_800_000_000_000L
    private val none = emptyList<String>()

    private fun pane(id: String, needs: String, on: Boolean) = object : PaneDefinition {
        override val id = id
        override val requires = setOf(Capability.CAMERA)
        override val switch = PaneSwitch(file, "${id}_enabled", on, id, id, "${id}_pane")
        override val permissions = setOf(needs)
    }

    private val voice = pane("voice", mic, on = true)
    private val camera = pane("camera", cam, on = false)

    /** What the app's shards want. */
    private var shards = none

    @Before fun declared() {
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).requestedPermissions = arrayOf(mic, cam)
        SetupPrefs(app).explainsPermissions = true
    }

    private lateinit var activity: Activity

    /** The app starts: a run of its own. */
    private fun start(): StartupPermissions {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        return StartupPermissions(activity, 1, { true }, { listOf(voice, camera) }, { shards }, { now })
    }

    /** Android has recorded a no, and not yet for good. */
    private fun rationale(permission: String, yes: Boolean) = shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(permission, yes)
    private fun StartupPermissions.denied(vararg permissions: String) = result(permissions, IntArray(permissions.size) { PackageManager.PERMISSION_DENIED })
    private val asked get() = shadowOf(activity).lastRequestedPermission?.requestedPermissions?.toList()

    /** A shard's camera, with the Camera pane off: that took the no back at every look, and the card never closed. */
    @Test fun aNoToAShardsCameraStaysWithTheCameraPaneOff() {
        shards = listOf(cam)
        val run = start()
        assertEquals(listOf(mic, cam), run.toExplain())
        run.later(listOf(mic, cam))
        assertEquals("the card closes", none, run.toExplain())
        assertFalse("and is over", SetupPrefs(app).explainsPermissions)
        now += 2 * day
        start().run { assertEquals(listOf(mic, cam), toExplain()); later(toExplain()) }
        assertEquals(setOf(mic, cam), SetupPrefs(app).refusedPermissions)
        now += 2 * day
        start().run { assertEquals(none, toExplain()); askPlain() }
        assertEquals("for good", null, asked)
    }

    /** The app's shards start after its activity: until then nobody seems to want the camera. */
    @Test fun aNoToAShardsCameraOutlivesTheNextStart() {
        SetupPrefs(app).run { explainsPermissions = false; refusedPermissions = setOf(mic, cam) }
        val run = start()
        run.watch()
        run.askPlain()
        shards = listOf(cam)
        run.askPlain()
        assertEquals(null, asked)
        assertEquals(setOf(mic, cam), SetupPrefs(app).refusedPermissions)
        run.unwatch()
    }

    @Test fun notNowComesBackOnceADayLater() {
        start().run {
            later(toExplain())
            now += 3 * day
            assertEquals("not in this run, however long", none, toExplain())
            askPlain()
            assertEquals(null, asked)
        }
        now += day / 2 - 3 * day
        start().run { assertEquals("too soon", none, toExplain()); askPlain(); assertEquals("nor without the card", null, asked) }
        now += day
        start().run {
            askPlain()
            assertEquals("only with the card", null, asked)
            assertEquals(listOf(mic), toExplain())
            later(listOf(mic))
            assertEquals(none, toExplain())
        }
        now += 30 * day
        start().run { assertEquals("twice is a no", none, toExplain()); askPlain(); assertEquals(null, asked) }
    }

    @Test fun aClockThatWasAheadKeepsNothingWaitingForGood() {
        now += 400 * day
        start().run { later(toExplain()) }
        now -= 400 * day
        start().run { assertEquals(none, toExplain()) }
        now += day
        start().run { assertEquals(listOf(mic), toExplain()) }
    }

    /** On a newer Android, Back or a tap beside its question comes back as a denial: nobody has said no. */
    @Test fun closingAndroidsQuestionIsNotANo() {
        start().run {
            ask(toExplain())
            assertEquals(listOf(mic), asked)
            denied(mic)
            assertEquals("not again in this run", none, toExplain())
        }
        assertEquals(emptySet<String>(), SetupPrefs(app).refusedPermissions)
        now += day
        start().run { assertEquals("as Not now", listOf(mic), toExplain()) }
    }

    @Test fun aRealNoLasts() {
        start().run { ask(toExplain()); rationale(mic, true); denied(mic) }
        assertEquals(setOf(mic), SetupPrefs(app).refusedPermissions)
        now += 2 * day
        start().run { assertEquals(none, toExplain()); askPlain(); assertEquals(null, asked) }
    }

    /** The second no is for good to Android, which then says a reason won't help either. */
    @Test fun soDoesTheSecondOne() {
        rationale(mic, true)
        start().run { ask(toExplain()); rationale(mic, false); denied(mic) }
        assertEquals(setOf(mic), SetupPrefs(app).refusedPermissions)
    }

    /** Android knows a no from before the update. Closed, its question isn't the second one. */
    @Test fun closingTheSecondQuestionIsNotANoEither() {
        rationale(mic, true)
        start().run { ask(toExplain()); denied(mic) }
        assertEquals(emptySet<String>(), SetupPrefs(app).refusedPermissions)
    }

    /** Up to Android 10 a second no looks the same as a closed question, and there it's a no. */
    @Test @Config(sdk = [29]) fun onAnOlderAndroidItIs() {
        rationale(mic, true)
        start().run { ask(toExplain()); denied(mic) }
        assertEquals(setOf(mic), SetupPrefs(app).refusedPermissions)
    }

    /** A panel that was set up before: closed, it's asked at the next start, as it always was. */
    @Test fun withoutTheCardAClosedQuestionComesAtTheNextStart() {
        SetupPrefs(app).explainsPermissions = false
        start().run { askPlain(); assertEquals(listOf(mic), asked); denied(mic); askPlain() }
        start().run { askPlain(); assertEquals(listOf(mic), asked); assertEquals("without the card", none, toExplain()) }
    }

    @Test fun offAndOnWithinATickForgetsTheNo() {
        SetupPrefs(app).run { refusedPermissions = setOf(mic); explainsPermissions = false }
        val run = start()
        run.watch()
        voice.switch.on = true // what it was anyway: setup's Continue writes that
        assertEquals(setOf(mic), SetupPrefs(app).refusedPermissions)
        voice.switch.on = false
        voice.switch.on = true
        assertEquals(emptySet<String>(), SetupPrefs(app).refusedPermissions)
        run.unwatch()
        start().run { askPlain(); assertEquals(listOf(mic), asked) }
    }

    @Test fun anotherPanesSwitchOrAShardsCameraKeepsIt() {
        SetupPrefs(app).run { refusedPermissions = setOf(mic, cam); explainsPermissions = false }
        shards = listOf(cam)
        val run = start()
        run.watch()
        camera.switch.on = true
        camera.switch.on = false
        assertEquals(setOf(mic, cam), SetupPrefs(app).refusedPermissions)
        shards = none
        camera.switch.on = true
        assertEquals(setOf(mic), SetupPrefs(app).refusedPermissions)
        run.unwatch()
    }

    @Test fun whatIsAllowedInAndroidsSettingsIsNoLongerANo() {
        SetupPrefs(app).refusedPermissions = setOf(mic)
        shadowOf(app).grantPermissions(mic)
        start().toExplain()
        assertTrue(SetupPrefs(app).refusedPermissions.isEmpty())
    }

    /** Already denied for good (silent auto-denial, rationale false before and after): stops asking instead of looping at every start. */
    @Test fun aPermanentDenialStopsAskingOnPlainLaunches() {
        SetupPrefs(app).explainsPermissions = false
        start().run { askPlain(); assertEquals(listOf(mic), asked); denied(mic) }
        // Still comes back once (might have been dismissed with Back the first time); a second silent denial is refused for good.
        start().run { askPlain(); assertEquals(listOf(mic), asked); denied(mic) }
        assertEquals(setOf(mic), SetupPrefs(app).refusedPermissions)
        start().run { askPlain(); assertEquals("never asked again", null, asked) }
    }

    /** Toggling a pane off/on after a no for good still stops after one silent denial instead of looping forever. */
    @Test @Config(sdk = [29]) fun aPermanentDenialAfterPaneToggleStopsOnAndroid10() {
        SetupPrefs(app).explainsPermissions = false
        // First real no, then second no ("Don't ask again" -> rationale false)
        start().run { askPlain(); rationale(mic, true); denied(mic) }
        assertEquals(setOf(mic), SetupPrefs(app).refusedPermissions)
        // Toggle off and on forgets refusal, keeps prior-ask memory
        val run = start()
        run.watch()
        voice.switch.on = false
        voice.switch.on = true
        run.unwatch()
        // Android silently auto-denies (rationale false before and after): immediately refused again
        rationale(mic, false)
        start().run { askPlain(); assertEquals(listOf(mic), asked); denied(mic) }
        assertEquals(setOf(mic), SetupPrefs(app).refusedPermissions)
        start().run { askPlain(); assertEquals("no infinite re-ask", null, asked) }
    }

    /** Android 12+ ignores ACCESS_FINE_LOCATION unless ACCESS_COARSE_LOCATION is requested alongside it, even if COARSE is already granted. */
    @Test fun fineLocationAlwaysRequestsCoarseAlongsideItAndAlreadyGrantedFineSkipsCoarse() {
        val fine = Manifest.permission.ACCESS_FINE_LOCATION
        val coarse = Manifest.permission.ACCESS_COARSE_LOCATION
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).requestedPermissions = arrayOf(fine, coarse)
        val proxy = object : PaneDefinition {
            override val id = "proxy"
            override val requires = setOf(Capability.BLUETOOTH_LE)
            override val switch = PaneSwitch(file, "proxy_enabled", true, "proxy", "proxy", "proxy_pane")
            override val permissions = setOf(fine, coarse)
        }
        SetupPrefs(app).explainsPermissions = false
        // COARSE already granted, FINE missing: requestPermissions must still include COARSE beside FINE.
        shadowOf(app).grantPermissions(coarse)
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        StartupPermissions(activity, 1, { true }, { listOf(proxy) }, { none }, { now }).askPlain()
        assertEquals(listOf(fine, coarse), asked)
        // FINE already granted without COARSE (e.g. pre-granted before update): no spurious prompt for COARSE.
        shadowOf(app).denyPermissions(coarse)
        shadowOf(app).grantPermissions(fine)
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        StartupPermissions(activity, 1, { true }, { listOf(proxy) }, { none }, { now }).askPlain()
        assertEquals(null, asked)
    }
}
