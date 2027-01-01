/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Application
import android.content.Intent
import dev.glassworks.update.ApkDownload
import dev.glassworks.update.GithubRelease
import dev.glassworks.update.ReleaseAsset
import dev.glassworks.update.ReleaseLine
import dev.glassworks.update.UpdateChannel
import dev.glassworks.update.UpdateHttp
import dev.glassworks.update.UpdateOffer
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.UnknownHostException

/** When Glassworks Pocket looks for an update, what it offers, and that no way out of one leaves someone stuck. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PocketUpdatesTest {
    private val app = RuntimeEnvironment.getApplication()

    private fun release(version: String, beta: Boolean = false) = "generic-android-v$version".let { tag ->
        val apk = "glassworks-generic-android-arm64-v8a-$version.apk"
        fun asset(name: String, size: Long) = ReleaseAsset(name, "https://github.com/GlassworksHQ/glassworks/releases/download/$tag/$name", size, if (name == apk) ByteArray(32) { 7 } else null)
        GithubRelease(tag, version, "", "https://github.com/GlassworksHQ/glassworks/releases/tag/$tag", false, beta, listOf(asset(apk, 84_000_000), asset("$apk.sha256", 100)))
    }

    private class Work : UpdateWork {
        var time = 1_800_000_000_000L
        var list: () -> UpdateHttp.Answer = { UpdateHttp.Answer.None }
        var asked = 0
        val etags = mutableListOf<String?>()
        var allowed = true
        var costs = false
        var onDisk = false
        var channel: UpdateChannel? = null
        var got: (ApkDownload.Progress) -> ApkDownload.Result = { ApkDownload.Result.Ready(File("pending.apk"), ByteArray(32)) }
        var downloads = 0
        var refusal: String? = null
        val sessions = mutableListOf<Int>()
        var screens = listOf(Intent("allow"), Intent("details"))

        override fun releases(etag: String?): UpdateHttp.Answer { asked++; etags += etag; return list() }
        override fun download(offer: UpdateOffer, progress: ApkDownload.Progress): ApkDownload.Result { downloads++; return got(progress) }
        override fun recheck(apk: File, sha256: ByteArray, offer: UpdateOffer) = refusal
        override fun install(apk: File, session: (Int) -> Unit) { sessions += sessions.size + 1; session(sessions.last()) }
        override fun tidy(keep: Boolean) = Unit
        override fun here(offer: UpdateOffer) = onDisk
        override fun mayInstall() = allowed
        override fun metered() = costs
        override fun allowScreens() = screens
        override fun picked() = channel
        override val abis = listOf("arm64-v8a")
        override fun now() = time
    }

    private class Front(var starts: Boolean = true) : PocketUpdating.Front {
        val started = mutableListOf<Intent>()
        var settings = 0
        var rows = 0
        override fun start(intent: Intent) = starts.also { if (it) started += intent }
        override fun page() = "home" to "http://homeassistant.local:8123/wall/lights"
        override fun settings() { settings++ }
        override fun rows() { rows++ }
    }

    private val work = Work()
    private val front = Front()

    /** What waits for its time on the main thread. */
    private val waiting = mutableListOf<Pair<Long, () -> Unit>>()

    /** A process of the app at [version]: another one has only what was saved. */
    private fun start(version: String = "1.3.0", line: ReleaseLine = ReleaseLine.GENERIC_ANDROID) = PocketUpdates(
        version, line, PocketUpdateStore(app), work, background = { it() }, later = { ms, task -> if (ms == 0L) task() else waiting += ms to task },
    )

    private fun pass() { val due = waiting.toList(); waiting.clear(); due.forEach { it.second() } }

    private fun PocketUpdates.seen() = apply { shown(front); pass() }

    private fun listed(vararg releases: GithubRelease, etag: String? = null) { work.list = {
        UpdateHttp.Answer.Listed(JSONArray().apply { releases.forEach { put(PocketUpdateStore(app).json(it)) } }.toString(), etag)
    } }

    private inline fun <reified S : PocketUpdates.State> PocketUpdates.expect(): S {
        assertTrue("is ${state.javaClass.simpleName}", state is S)
        return state as S
    }

    // ---- when it looks

    @Test fun nothingIsAskedBeforeTheDashboardIsThereAndThenOnceADay() {
        listed(release("1.3.0"))
        val updates = start()
        updates.resumed(front)
        assertEquals("the app is open, its dashboard isn't there yet", 0, work.asked)
        updates.shown(front)
        assertEquals("the dashboard goes first", 0, work.asked)
        pass()
        assertEquals(1, work.asked)
        updates.seen()
        start().seen()
        work.time += PocketUpdates.DAY_MS - 1
        start().seen()
        assertEquals("not again that day, in a new process either", 1, work.asked)
        work.time += 1
        start().seen()
        assertEquals(2, work.asked)
    }

    @Test fun nothingIsAskedBehindAnotherApp() {
        val updates = start()
        updates.shown(front)
        updates.paused()
        pass()
        assertEquals(0, work.asked)
    }

    @Test fun whenItIsDue() {
        val day = PocketUpdates.DAY_MS
        assertTrue("never looked", PocketUpdates.due(now = 50 * day, checked = 0, until = 0))
        assertFalse(PocketUpdates.due(50 * day, checked = 50 * day - 1, until = 0))
        assertTrue("the clock was set back", PocketUpdates.due(50 * day, checked = 60 * day, until = 0))
        assertFalse("told to wait", PocketUpdates.due(50 * day, checked = 0, until = 50 * day + 1))
        assertTrue("waiting for longer than anyone asks", PocketUpdates.due(50 * day, checked = 0, until = 52 * day))
    }

    @Test fun aCheckThatFailsByItselfSaysNothingAndWaits() {
        work.list = { throw UnknownHostException() }
        val updates = start().seen()
        updates.expect<PocketUpdates.State.None>()
        updates.seen()
        assertEquals(1, work.asked)
        work.time += PocketUpdates.RETRY_MS
        updates.seen()
        assertEquals(2, work.asked)
        work.list = { UpdateHttp.Answer.Failed("rate limit", retryAfterMs = 5 * PocketUpdates.RETRY_MS) }
        work.time += PocketUpdates.RETRY_MS
        updates.seen()
        work.time += 4 * PocketUpdates.RETRY_MS
        updates.seen()
        assertEquals("GitHub said how long", 3, work.asked)
    }

    @Test fun someoneWhoAsksHearsHowItWent() {
        work.list = { throw UnknownHostException() }
        val updates = start()
        updates.checkNow()
        assertTrue(updates.expect<PocketUpdates.State.CheckFailed>().network)
        work.list = { UpdateHttp.Answer.Listed("{}", "a list that isn't one") }
        updates.go()
        assertFalse(updates.expect<PocketUpdates.State.CheckFailed>().network)
        assertNull("its ETag isn't kept", PocketUpdateStore(app).etag("stable"))
        work.list = { UpdateHttp.Answer.Failed("HTTP 500") }
        updates.go()
        assertFalse(updates.expect<PocketUpdates.State.CheckFailed>().network)
        listed(release("1.3.0"))
        updates.go()
        assertTrue(updates.expect<PocketUpdates.State.None>().asked)
        assertNull("the sidebar has nothing to say", updates.news)
    }

    // ---- what it offers

    @Test fun theVersionFoundIsStillThereInTheNextProcessWithoutAskingAgain() {
        listed(release("1.3.1"), etag = "one")
        assertEquals("1.3.1", start().seen().state.offer?.version.toString())
        val next = start().seen()
        assertEquals(1, work.asked)
        assertEquals("1.3.1", next.expect<PocketUpdates.State.Available>().offer.version.toString())
        assertNotNull(next.news)
        work.list = { UpdateHttp.Answer.Same }
        work.time += PocketUpdates.DAY_MS
        next.seen()
        assertEquals(listOf(null, "one"), work.etags)
        next.expect<PocketUpdates.State.Available>()
        assertNull("it's installed", start("1.3.1").seen().news)
    }

    @Test fun neverAnOlderVersionNorTheSame() {
        listed(release("1.2.0"), release("1.3.0"), release("1.3.0-beta.4", beta = true))
        assertNull(start("1.3.0").seen().state.offer)
        work.channel = UpdateChannel.BETA
        start("1.3.0").run { checkNow(); assertNull(state.offer) }
        listed(release("9.0.0"))
        start("a build of my own").run { checkNow(); assertNull("nobody knows if that's newer", state.offer) }
    }

    @Test fun aBetaGetsBetasAndTheNewerStableVersionAndAStableOneOnlyStableOnes() {
        val beta = release("1.3.0-beta.3", beta = true)
        listed(beta, release("1.2.0"))
        assertEquals("1.3.0-beta.3", start("1.3.0-beta.2").seen().state.offer?.version.toString())
        start("1.2.0").run { checkNow(); assertNull(state.offer) }
        listed(beta, release("1.3.0"))
        start("1.3.0-beta.2").run { checkNow(); assertEquals("1.3.0", state.offer?.version.toString()) }
        work.channel = UpdateChannel.STABLE
        listed(beta)
        start("1.3.0-beta.2").run { checkNow(); assertNull("picked as a wall panel", state.offer) }
        work.channel = UpdateChannel.BETA
        start("1.2.0").run { checkNow(); assertEquals("1.3.0-beta.3", state.offer?.version.toString()) }
    }

    @Test fun theSidebarIsDrawnAgainOnlyAsTheRowComesOrGoes() {
        listed(release("1.3.1"))
        var heard = 0
        val updates = start()
        updates.listen { heard++ }
        updates.seen()
        assertEquals(1, front.rows)
        work.got = { it.downloaded(0.25); it.downloaded(0.5); ApkDownload.Result.Ready(File("a"), ByteArray(32)) }
        updates.go()
        assertEquals("its words change in place", 1, front.rows)
        assertTrue(heard > 3)
    }

    // ---- getting it

    private fun available(version: String = "1.3.0"): PocketUpdates {
        listed(release("1.3.1"))
        return start(version).seen().also { it.expect<PocketUpdates.State.Available>() }
    }

    @Test fun nothingIsDownloadedWithoutATap() {
        val updates = available()
        updates.resumed(front); updates.seen()
        assertEquals(0, work.downloads)
        updates.tapped { error("nothing to ask") }
        assertEquals(1, work.downloads)
        updates.expect<PocketUpdates.State.Installing>()
        assertEquals(listOf(1), work.sessions)
    }

    @Test fun whereItMayCostMoneyTheSizeComesFirst() {
        work.costs = true
        val updates = available()
        var settings = 0
        updates.tapped { settings++ }
        updates.expect<PocketUpdates.State.AsksSize>()
        assertEquals("the sidebar has no room for the question", 1, settings)
        assertEquals(0, work.downloads)
        updates.cancel()
        updates.expect<PocketUpdates.State.Available>()
        updates.go(); updates.go()
        assertEquals(1, work.downloads)
    }

    @Test fun oneThatIsHereAlreadyCostsNothing() {
        work.costs = true
        work.onDisk = true
        available().go()
        assertEquals(1, work.downloads)
    }

    @Test fun afterAllowingInstallsItGoesOnByItself() {
        work.allowed = false
        val updates = available()
        updates.go()
        updates.expect<PocketUpdates.State.AsksPermission>()
        updates.resumed(front)
        assertEquals("nobody went to allow it yet", 0, work.downloads)
        updates.go()
        assertEquals("allow", front.started.single().action)
        updates.paused(); updates.resumed(front)
        updates.expect<PocketUpdates.State.AsksPermission>()
        work.allowed = true
        updates.paused(); updates.resumed(front)
        updates.expect<PocketUpdates.State.Installing>()
    }

    @Test fun alsoWhenAndroidEndsTheAppAsThatIsSwitchedOn() {
        work.allowed = false
        available().run { go(); go() }
        work.allowed = true
        val next = start().seen()
        assertEquals("someone sees it go on", 1, front.settings)
        next.expect<PocketUpdates.State.Installing>()
        assertNull("once", PocketUpdateStore(app).wanted)
    }

    @Test fun butNotHoursLaterNorWhenSomeoneSaidNo() {
        work.allowed = false
        available().run { go(); go() }
        work.allowed = true
        work.time += PocketUpdates.WANTED_MS + 1
        start().seen().expect<PocketUpdates.State.Available>()
        work.allowed = false
        available().run { go(); go(); cancel() }
        work.allowed = true
        start().seen().expect<PocketUpdates.State.Available>()
        assertEquals(0, work.downloads)
    }

    @Test fun aPhoneWithoutThatScreenSaysWhereToLook() {
        work.allowed = false
        front.starts = false
        val updates = available()
        updates.go(); updates.go()
        assertTrue(updates.expect<PocketUpdates.State.AsksPermission>().lost)
        work.allowed = true
        updates.go()
        assertEquals(1, work.downloads)
    }

    @Test fun eachWayADownloadFailsCanBeTriedAgain() {
        for ((got, why) in listOf<Pair<(ApkDownload.Progress) -> ApkDownload.Result, PocketUpdates.Why>>(
            { _: ApkDownload.Progress -> throw IOException("reset") } to PocketUpdates.Why.NETWORK,
            { _: ApkDownload.Progress -> throw IOException("write", android.system.ErrnoException("write", android.system.OsConstants.ENOSPC)) } to PocketUpdates.Why.STORAGE,
            { _: ApkDownload.Progress -> ApkDownload.Result.Refused(ApkDownload.Why.SHORT, "") } to PocketUpdates.Why.NETWORK,
            { _: ApkDownload.Progress -> ApkDownload.Result.Refused(ApkDownload.Why.STORAGE, "") } to PocketUpdates.Why.STORAGE,
            { _: ApkDownload.Progress -> ApkDownload.Result.Refused(ApkDownload.Why.RELEASE, "") } to PocketUpdates.Why.RELEASE,
        )) {
            work.got = got
            val updates = available()
            updates.go()
            assertEquals(why, updates.expect<PocketUpdates.State.Failed>().why)
            assertNotNull("the sidebar still has it", updates.news)
            work.got = Work().got
            updates.go()
            updates.expect<PocketUpdates.State.Installing>()
        }
    }

    @Test fun aCanceledDownloadStopsAndWhatItStillBringsCountsForNothing() {
        val updates = available()
        work.got = { p ->
            assertFalse(p.over())
            updates.cancel()
            assertTrue(p.over())
            p.downloaded(0.9)
            ApkDownload.Result.Ready(File("a"), ByteArray(32))
        }
        updates.go()
        updates.expect<PocketUpdates.State.Available>()
        assertTrue(work.sessions.isEmpty())
    }

    @Test fun aProcessThatEndsInTheMiddleLeavesTheUpdateToBeHad() {
        val updates = available()
        work.got = { it.downloaded(0.4); throw Error("killed") }
        runCatching { updates.go() }
        val next = start().seen()
        next.expect<PocketUpdates.State.Available>()
        work.got = Work().got
        next.go()
        next.expect<PocketUpdates.State.Installing>()
        start().seen().expect<PocketUpdates.State.Available>() // and while Android installs
    }

    // ---- installing it

    private fun installing() = available().also { it.go(); it.expect<PocketUpdates.State.Installing>() }

    @Test fun someoneWhoDeclinesKeepsTheDownload() {
        val updates = installing()
        val question = Intent("confirm")
        updates.onAsks(1, question)
        assertEquals(listOf(question), front.started)
        updates.onNotInstalled(1, declined = true, storage = false, reason = "canceled")
        updates.expect<PocketUpdates.State.Ready>()
        updates.tapped { error("nothing to ask") }
        assertEquals("not downloaded again", 1, work.downloads)
        assertEquals(listOf(1, 2), work.sessions)
        updates.expect<PocketUpdates.State.Installing>()
        updates.onNotInstalled(1, declined = true, storage = false, reason = "the first try's session went")
        updates.expect<PocketUpdates.State.Installing>()
    }

    @Test fun whatAndroidRefusesIsSaid() {
        installing().run {
            onNotInstalled(1, declined = false, storage = true, reason = "")
            assertEquals(PocketUpdates.Why.STORAGE, expect<PocketUpdates.State.Failed>().why)
        }
        work.sessions.clear()
        installing().run {
            onNotInstalled(1, declined = false, storage = false, reason = "")
            assertEquals(PocketUpdates.Why.INSTALL, expect<PocketUpdates.State.Failed>().why)
        }
        work.sessions.clear()
        installing().run {
            work.allowed = false
            onNotInstalled(1, declined = false, storage = false, reason = "blocked")
            expect<PocketUpdates.State.AsksPermission>()
        }
    }

    @Test fun aFileThatChangedSinceItWasCheckedIsNotInstalled() {
        val updates = installing()
        updates.onNotInstalled(1, declined = true, storage = false, reason = "")
        work.refusal = "SHA-256 mismatch"
        updates.go()
        assertEquals(PocketUpdates.Why.RELEASE, updates.expect<PocketUpdates.State.Failed>().why)
        assertEquals(1, work.sessions.size)
    }

    @Test fun behindAnotherAppItWaitsForSomeone() {
        val updates = available()
        work.got = { updates.paused(); ApkDownload.Result.Ready(File("a"), ByteArray(32)) }
        updates.go()
        updates.expect<PocketUpdates.State.Ready>()
        updates.resumed(front)
        updates.go()
        updates.paused()
        updates.onAsks(1, Intent("confirm"))
        updates.expect<PocketUpdates.State.Ready>()
        assertTrue(front.started.isEmpty())
    }

    @Test fun androidThatNeverAnswersGivesTheButtonBack() {
        val updates = installing()
        pass()
        updates.expect<PocketUpdates.State.Ready>()
    }

    @Test fun afterTheUpdateItGoesOnWhereSomeoneWas() {
        installing()
        assertNull("another home is open", start("1.3.1").takePage("other"))
        installing()
        assertEquals("http://homeassistant.local:8123/wall/lights", start("1.3.1").takePage("home"))
        assertNull("once", start("1.3.1").takePage("home"))
        installing()
        assertNull("it wasn't installed", start("1.3.0").takePage("home"))
        installing()
        work.time += PocketUpdates.DAY_MS
        assertNull("that was yesterday", start("1.3.1").takePage("home"))
    }
}
