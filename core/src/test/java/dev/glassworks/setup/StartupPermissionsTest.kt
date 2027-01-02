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
        return StartupPermissions(activity, 1, { true }, panes, { shards }, { now })
    }
    private var panes: () -> List<PaneDefinition> = { listOf(voice, camera) }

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

    /**
     * One Back says nothing. The second, a start later, is a no, as putting it off twice is. What Android no longer shows looks
     * the same from here, so it's asked for at two starts, where nobody sees it, and then no more.
     */
    @Test fun closedOrNotShownAtTwoStartsItIsANo() {
        SetupPrefs(app).explainsPermissions = false
        start().run { askPlain(); denied(mic) }
        assertEquals("one Back", emptySet<String>(), SetupPrefs(app).refusedPermissions)
        start().run { askPlain(); assertEquals(listOf(mic), asked); denied(mic) }
        assertEquals(setOf(mic), SetupPrefs(app).refusedPermissions)
        start().run { askPlain(); assertEquals(null, asked) }
    }

    /** Turned off and on, the Back from before is over too. */
    @Test fun aPaneTurnedOnAgainStartsFromNothing() {
        SetupPrefs(app).explainsPermissions = false
        start().run { askPlain(); denied(mic) }
        start().run { watch(); voice.switch.on = false; voice.switch.on = true; unwatch() }
        start().run { askPlain(); assertEquals(listOf(mic), asked); denied(mic) }
        assertEquals(emptySet<String>(), SetupPrefs(app).refusedPermissions)
    }

    @Test @Config(sdk = [29]) fun afterANoForGoodAPaneTurnedOnAgainAsksTwiceAndNotAtEachStart() {
        SetupPrefs(app).explainsPermissions = false
        start().run { askPlain(); rationale(mic, true); denied(mic) }
        start().run { watch(); voice.switch.on = false; voice.switch.on = true; unwatch() }
        rationale(mic, false)
        start().run { askPlain(); assertEquals(listOf(mic), asked); denied(mic) }
        start().run { askPlain(); assertEquals("one unclear answer isn't a no", listOf(mic), asked); denied(mic) }
        start().run { askPlain(); assertEquals(null, asked) }
    }

    /** Another language with the question up: the answer comes to an activity that didn't ask. */
    @Test fun anAnswerToTheActivityBeforeIsOnlyTakenWhenItIsAYes() {
        SetupPrefs(app).run { explainsPermissions = false; closedPermissions = setOf(mic) }
        for (reason in listOf(false, true)) {
            start().run { askPlain(); assertEquals(listOf(mic), asked) }
            rationale(mic, reason)
            start().run { denied(mic); askPlain(); assertEquals("answered in this run", null, asked) }
            assertEquals("nothing's written down", emptySet<String>(), SetupPrefs(app).refusedPermissions)
            rationale(mic, false)
        }
        SetupPrefs(app).refusedPermissions = setOf(mic)
        start().result(arrayOf(mic), intArrayOf(PackageManager.PERMISSION_GRANTED))
        assertEquals(emptySet<String>(), SetupPrefs(app).run { refusedPermissions + closedPermissions })
    }

    // ---- location: precise only together with approximate, and approximate alone helps nobody

    private val fine = Manifest.permission.ACCESS_FINE_LOCATION
    private val coarse = Manifest.permission.ACCESS_COARSE_LOCATION
    private val scan = Manifest.permission.BLUETOOTH_SCAN

    /** A panel with the Bluetooth proxy on, set up before. */
    private fun withProxy(needs: Set<String> = setOf(scan, fine, coarse)) {
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).requestedPermissions = arrayOf(scan, fine, coarse)
        val proxy = object : PaneDefinition {
            override val id = "proxy"
            override val requires = setOf(Capability.BLUETOOTH_LE)
            override val switch = PaneSwitch(file, "proxy_enabled", true, "proxy", "proxy", "proxy_pane")
            override val permissions = needs
        }
        panes = { listOf(proxy) }
        shadowOf(app).grantPermissions(scan)
        SetupPrefs(app).explainsPermissions = false
    }

    @Test fun preciseLocationIsAskedForTogetherWithApproximate() {
        withProxy()
        shadowOf(app).grantPermissions(coarse)
        start().run { askPlain(); assertEquals("also where that is allowed already", listOf(fine, coarse), asked) }
        shadowOf(app).denyPermissions(coarse)
        shadowOf(app).grantPermissions(fine)
        start().run { askPlain(); assertEquals("precise is enough", null, asked) }
    }

    @Test fun afterANoToPreciseNobodyIsAskedAboutApproximateAlone() {
        withProxy()
        SetupPrefs(app).locationLooked = true
        SetupPrefs(app).refusedPermissions = setOf(fine)
        start().run { askPlain(); assertEquals(null, asked); assertEquals(none, toExplain()) }
        SetupPrefs(app).run { refusedPermissions = emptySet(); laterPermissions = mapOf(fine to now) }
        start().run { askPlain(); assertEquals("put off", null, asked); assertEquals(none, toExplain()) }
        now += day
        start().run {
            askPlain()
            assertEquals("the card first", null, asked)
            assertEquals(listOf(fine), toExplain())
            ask(toExplain())
            assertEquals(listOf(fine, coarse), asked)
        }
    }

    /** Who wants only approximate location gets it, whatever was said about precise. */
    @Test fun approximateLocationForItsOwnSakeIsStillAskedFor() {
        withProxy(needs = setOf(coarse))
        SetupPrefs(app).run { locationLooked = true; refusedPermissions = setOf(fine) }
        start().run { askPlain(); assertEquals(listOf(coarse), asked) }
    }

    /** Android 12 and newer said no to precise alone, and nobody saw a question: once, both are asked for. */
    @Test fun aNoThatNobodyGaveIsTakenBackOnce() {
        for (putOff in listOf(false, true)) {
            SetupPrefs(app).run { locationLooked = false; refusedPermissions = emptySet(); laterPermissions = emptyMap(); closedPermissions = emptySet() }
            withProxy()
            SetupPrefs(app).run { if (putOff) laterPermissions = mapOf(fine to now) else refusedPermissions = setOf(fine) }
            start().run { askPlain(); assertEquals(listOf(fine, coarse), asked); rationale(fine, true); rationale(coarse, true); denied(fine, coarse) }
            assertEquals(setOf(fine, coarse), SetupPrefs(app).refusedPermissions)
            // For good meanwhile, which looks like the old denial: it isn't taken back again.
            rationale(fine, false); rationale(coarse, false)
            start().run { askPlain(); assertEquals("put off $putOff: once", null, asked) }
        }
    }

    @Test fun aNoThatSomebodyGaveIsNotTakenBack() {
        withProxy()
        fun saved(refused: Set<String>, later: Set<String> = emptySet()) = SetupPrefs(app).run { locationLooked = false; refusedPermissions = refused; laterPermissions = later.associateWith { now } }
        saved(setOf(fine))
        rationale(fine, true)
        start().run { askPlain(); assertEquals("Android knows it", null, asked) }
        rationale(fine, false)
        start().run { askPlain(); assertEquals("nor at a later start, once it's for good", null, asked) }
        saved(setOf(fine, coarse))
        start().run { askPlain(); assertEquals("asked about both", null, asked) }
        shadowOf(app).denyPermissions(scan)
        saved(setOf(fine, scan))
        start().run { askPlain(); assertEquals("location alone wouldn't help", null, asked) }
        saved(emptySet(), later = setOf(fine, scan))
        start().run { askPlain(); assertEquals("Not now, on the card", null, asked) }
        shadowOf(app).grantPermissions(scan, coarse)
        saved(setOf(fine))
        start().run { askPlain(); assertEquals("they chose approximate", null, asked) }
    }

    /**
     * A second no, for good before this version first looked, can't be told from the old denial: it's taken back too. Android shows
     * nobody a question then, and after two starts it isn't asked for anymore.
     */
    @Test fun aNoForGoodTakenBackComesToNobodysEyes() {
        withProxy()
        SetupPrefs(app).refusedPermissions = setOf(fine)
        repeat(2) { start().run { askPlain(); assertEquals(listOf(fine, coarse), asked); denied(fine, coarse) } }
        assertEquals(setOf(fine, coarse), SetupPrefs(app).refusedPermissions)
        start().run { askPlain(); assertEquals(null, asked) }
    }

    @Test @Config(sdk = [30]) fun onAndroid11EveryNoWasSomebodys() {
        withProxy(needs = setOf(fine))
        SetupPrefs(app).refusedPermissions = setOf(fine)
        start().run { askPlain(); assertEquals(null, asked) }
    }
}
