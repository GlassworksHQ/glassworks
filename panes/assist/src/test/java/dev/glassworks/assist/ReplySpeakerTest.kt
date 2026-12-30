/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Application
import dev.glassworks.device.HomeAssistantLink
import dev.glassworks.device.UrlPlayer
import dev.glassworks.esphome.HomeAssistantAction
import dev.glassworks.esphome.HomeAssistantActionResult
import dev.glassworks.esphome.HomeAssistantState
import dev.glassworks.esphome.HomeAssistantStateId
import dev.glassworks.voice.ReplyEnd
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** A reply on a speaker of Home Assistant's: where it goes, how it ends, and what the panel does when it doesn't play. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReplySpeakerTest {
    private val app = RuntimeEnvironment.getApplication()
    private val prefs = VoicePrefs(app.getSharedPreferences("reply-speaker", 0))

    /** Its own time; what is due runs in [pass]. */
    private class Work : ReplyWork {
        override var now = 1_000L
        private class Task(val at: Long, val order: Int, val block: () -> Unit)
        private val tasks = ArrayList<Task>()
        private var count = 0
        override fun post(block: () -> Unit) { after(0, block) }
        override fun after(ms: Long, block: () -> Unit): () -> Unit {
            val t = Task(now + ms, count++, block)
            tasks += t
            return { tasks -= t }
        }
        override fun aside(block: () -> Unit) = post(block)
        override fun close() = tasks.clear()

        fun pass(ms: Long = 0) {
            val end = now + ms
            while (true) {
                val next = tasks.filter { it.at <= end }.minWithOrNull(compareBy({ it.at }, { it.order })) ?: break
                tasks -= next
                now = maxOf(now, next.at)
                next.block()
            }
            now = end
        }
    }

    private class Link : HomeAssistantLink {
        override var listener: HomeAssistantLink.Listener? = null
        var followed: Set<HomeAssistantStateId> = emptySet()
        val calls = ArrayList<HomeAssistantAction>()
        private val answers = ArrayList<(HomeAssistantActionResult) -> Unit>()
        var takes = true
        override fun follow(ids: Set<HomeAssistantStateId>) { followed = ids }
        override fun request(ids: List<HomeAssistantStateId>) = takes
        override fun call(action: HomeAssistantAction, onResult: (HomeAssistantActionResult) -> Unit): Boolean {
            if (takes) { calls += action; answers += onResult }
            return takes
        }
        fun answer(action: String, result: HomeAssistantActionResult) = answers[calls.indexOfLast { it.action == action }](result)
        fun count(action: String) = calls.count { it.action == action }
    }

    private class Panel : UrlPlayer {
        val played = ArrayList<String>()
        var done: ((Boolean) -> Unit)? = null
        override fun play(urls: List<String>, onDone: (Boolean) -> Unit) { played += urls; done = onDone }
        override fun stop() { done?.also { done = null }?.invoke(false) }
    }

    private val work = Work()
    private val link = Link()
    private val panel = Panel()
    private val ends = ArrayList<ReplyEnd>()
    private var length: Long? = 4_000
    private val files = ArrayList<File>()
    private val replies = ReplySpeaker(link, panel, prefs, "02:00:00:00:00:01", load = {
        length?.let { ms -> LoadedReply(File.createTempFile("reply", null).also { files += it }, ms) }
    }, changed = {}, work = work)

    private fun state(value: String, attribute: String? = null, entity: String = KITCHEN) {
        link.listener!!.state(HomeAssistantState(HomeAssistantStateId(entity, attribute), value))
        work.pass()
    }

    private fun players(vararg p: String) = HomeAssistantActionResult(true, "", """{"response": [${p.joinToString()}]}""")
    private fun player(id: String, name: String = "Kitchen", model: String = "Wall panel (Glassworks)", mac: String = "02:00:00:00:00:02") =
        """["$id", "$name", "$model", ["$mac"]]"""

    /** Voice is on, Home Assistant is connected, and the kitchen's panel is picked. */
    private fun ready(state: String = "idle", list: HomeAssistantActionResult = players(player(KITCHEN))) {
        prefs.replySpeaker = KITCHEN
        replies.start()
        link.listener!!.available(true)
        work.pass()
        link.answer(QUESTION, list)
        state("1048576", "supported_features")
        state(state)
    }

    private fun reply() { replies.playReply(URL) { ends += it }; work.pass() }
    private fun accept(success: Boolean = true) { link.answer(PLAY, HomeAssistantActionResult(success, "")); work.pass() }

    @Test fun withoutASpeakerNothingIsAskedAndThePanelSaysIt() {
        replies.start()
        link.listener!!.available(true)
        work.pass()
        assertTrue(link.calls.isEmpty())
        assertTrue(link.followed.isEmpty())
        assertTrue(replies.streamsReplies)
        replies.playReply(URL) { ends += it }
        assertEquals("on the panel's own player, at once", listOf(URL), panel.played)
        panel.done!!(true)
        assertEquals(listOf(ReplyEnd.QUIET), ends)
    }

    @Test fun theSpeakerSaysItAndThePanelMayListenOnceItIsQuiet() {
        ready()
        assertEquals(ReplySpeaker.Status.READY, replies.status)
        assertFalse("its length is needed first", replies.streamsReplies)
        reply()
        val call = link.calls.last()
        assertEquals(PLAY, call.action)
        assertEquals(mapOf("entity_id" to KITCHEN, "media_content_id" to URL, "media_content_type" to "music", "announce" to "true"), call.data)
        accept()
        state("playing")
        work.pass(4_000)
        state("idle")
        work.pass(999)
        assertTrue(ends.isEmpty())
        work.pass(1)
        assertEquals(listOf(ReplyEnd.QUIET), ends)
        assertTrue(panel.played.isEmpty())
        assertTrue("it answers before the sound is over", prefs.speakerAnswersFirst)
        assertFalse(files.single().exists())
        assertFalse(replies.speaking)
    }

    @Test fun anAnswerAloneNeverOpensTheMicrophone() {
        ready()
        reply()
        accept()
        work.pass(5_000)
        assertEquals(listOf(ReplyEnd.UNSURE), ends)
    }

    @Test fun aSpeakerThatDoesNotPlayGetsAStopAndThePanelSaysItButDoesNotListen() {
        ready()
        reply()
        work.pass(9_000) // the reply's length and 5 s
        assertEquals(STOP, link.calls.last().action)
        assertEquals("from the panel's own copy", "file://${files.single().path}", panel.played.single())
        panel.done!!(true)
        work.pass()
        assertEquals(listOf(ReplyEnd.UNSURE), ends)
        assertFalse(files.single().exists())
    }

    @Test fun aReplyThatMayStillTurnUpKeepsTheMicrophoneClosedAfterTheNextOnesToo() {
        ready()
        reply()
        replies.stop() // the speaker was asked, and may not have started
        work.pass()
        state("unavailable")
        reply()
        assertEquals("the panel says this one", 1, panel.played.size)
        panel.done!!(true)
        work.pass()
        assertEquals(listOf(ReplyEnd.FAILED, ReplyEnd.UNSURE), ends)
        state("idle")
        reply()
        accept()
        state("playing")
        work.pass(4_000)
        state("idle")
        work.pass(1_000)
        assertEquals("also after one that the speaker said", ReplyEnd.UNSURE, ends.last())
        work.pass(60_000)
        reply()
        accept()
        state("playing")
        work.pass(4_000)
        state("idle")
        work.pass(1_000)
        assertEquals(ReplyEnd.QUIET, ends.last())
    }

    @Test fun aStoppedReplyThatIsSeenToEndIsNotLate() {
        ready()
        reply()
        accept()
        state("playing")
        replies.stop()
        work.pass()
        state("idle")
        work.pass(1_000)
        reply()
        accept()
        state("playing")
        work.pass(4_000)
        state("idle")
        work.pass(1_000)
        assertEquals(listOf(ReplyEnd.FAILED, ReplyEnd.QUIET), ends)
    }

    @Test fun aFailureHomeAssistantReportsIsSaidOnThePanelAtOnce() {
        ready()
        reply()
        accept(success = false)
        assertEquals(1, panel.played.size)
    }

    @Test fun afterThreeFailuresThePanelSpeaksUntilThePlayersStateChanges() {
        ready()
        repeat(3) { reply(); accept(success = false); panel.done!!(true); work.pass() }
        assertEquals(ReplySpeaker.Status.FAILING, replies.status)
        assertTrue(replies.streamsReplies)
        reply()
        assertEquals("the speaker isn't asked again", 3, link.count(PLAY))
        panel.done!!(true)
        work.pass()
        assertEquals("the speaker may still start the last one", ReplyEnd.UNSURE, ends.last())
        work.pass(60_000)
        reply()
        panel.done!!(true)
        work.pass()
        assertEquals("a normal reply", ReplyEnd.QUIET, ends.last())
        state("off")
        assertEquals(ReplySpeaker.Status.READY, replies.status)
    }

    @Test fun musicIsNeverStoppedAndOnlyAPlayerThatAnnouncesTalksOverIt() {
        ready("playing")
        reply()
        assertEquals(1, link.count(PLAY))
        replies.stop()
        work.pass()
        assertEquals(listOf(ReplyEnd.FAILED), ends)
        assertEquals("that would stop somebody's music", 0, link.count(STOP))
        state("0", "supported_features")
        assertTrue(replies.streamsReplies)
        reply()
        assertEquals(1, link.count(PLAY))
        assertEquals(listOf(URL), panel.played)
    }

    @Test fun aStopEndsTheReplyThereAndNobodySpeaks() {
        ready()
        reply()
        accept()
        state("playing")
        assertTrue(replies.speaking)
        replies.stop()
        work.pass()
        assertEquals(1, link.count(STOP))
        assertEquals(listOf(ReplyEnd.FAILED), ends)
        work.pass(20_000)
        assertTrue(panel.played.isEmpty())
        assertEquals(1, ends.size)
    }

    @Test fun aStopWhileItLoadsAsksTheSpeakerNothing() {
        ready()
        replies.playReply(URL) { ends += it }
        replies.stop()
        work.pass(20_000)
        assertEquals(0, link.count(PLAY))
        assertEquals(listOf(ReplyEnd.FAILED), ends)
        assertFalse(files.single().exists())
    }

    @Test fun aLostConnectionIsWaitedOutAndNotRepeated() {
        ready()
        reply()
        link.listener!!.available(false)
        work.pass(4_999)
        assertTrue(ends.isEmpty())
        work.pass(1)
        assertEquals(listOf(ReplyEnd.UNSURE), ends)
        assertTrue(panel.played.isEmpty())
        assertEquals(ReplySpeaker.Status.NOT_CONNECTED, replies.status)
        assertTrue(replies.streamsReplies)
    }

    @Test fun aReplyThatCannotBeMeasuredStaysOnThePanel() {
        ready()
        length = null
        reply()
        assertEquals(0, link.count(PLAY))
        panel.done!!(true)
        work.pass()
        assertEquals("the speaker wasn't asked", listOf(ReplyEnd.QUIET), ends)
    }

    @Test fun anAnnouncementAlwaysPlaysOnThePanel() {
        ready()
        replies.play(listOf("https://ha.example/a.mp3")) {}
        work.pass()
        assertEquals(0, link.count(PLAY))
        assertEquals(1, panel.played.size)
    }

    @Test fun onlyATestedSpeakerThatIsNotThisPanelGetsReplies() {
        ready(list = players(player(KITCHEN, model = "Voice PE")))
        assertEquals(ReplySpeaker.Status.UNTESTED, replies.status)
        assertTrue(replies.speakers.isEmpty())
        link.answer(QUESTION, players(player(KITCHEN, mac = "02:00:00:00:00:01")))
        work.pass()
        assertEquals(ReplySpeaker.Status.OWN, replies.status)
        assertTrue("it isn't offered either", replies.speakers.isEmpty())
        link.answer(QUESTION, HomeAssistantActionResult(false, "no such action"))
        work.pass()
        assertEquals("the kind is unknown", ReplySpeaker.Status.UNTESTED, replies.status)
        assertTrue(replies.streamsReplies)
        link.answer(QUESTION, players(player(KITCHEN)))
        work.pass()
        assertEquals(ReplySpeaker.Status.READY, replies.status)
        state("unavailable")
        assertEquals(ReplySpeaker.Status.UNAVAILABLE, replies.status)
        assertTrue(replies.streamsReplies)
    }

    @Test fun aPlayerHomeAssistantDoesNotKnowIsSaidSo() {
        prefs.replySpeaker = "media_player.gone"
        replies.start()
        link.listener!!.available(true)
        work.pass()
        assertEquals(ReplySpeaker.Status.ASKING, replies.status)
        link.answer(QUESTION, players(player(KITCHEN)))
        work.pass()
        assertEquals(ReplySpeaker.Status.NOT_FOUND, replies.status)
    }

    @Test fun findingSpeakersSaysWhenHomeAssistantDoesNotAllowIt() {
        var how: ReplySpeaker.Status? = null
        replies.find { how = it }
        work.pass()
        assertEquals(ReplySpeaker.Status.NOT_CONNECTED, how)
        link.listener!!.available(true)
        how = null
        replies.find { how = it }
        work.pass(4_999)
        assertNull(how)
        work.pass(1)
        assertEquals(ReplySpeaker.Status.NOT_ALLOWED, how)
        replies.find { how = it }
        work.pass()
        link.answer(QUESTION, players(player(BEDROOM, "Bedroom"), player(KITCHEN), player("media_player.own", mac = "020000000001")))
        work.pass()
        assertEquals(ReplySpeaker.Status.READY, how)
        assertEquals("by name", listOf("Bedroom", "Kitchen"), replies.speakers.map { it.name })
        assertEquals("nobody picked one yet", ReplySpeaker.Status.PANEL, replies.status)
    }

    @Test fun anotherSpeakerStartsAfresh() {
        ready()
        prefs.speakerAnswersFirst = true
        prefs.replySpeaker = BEDROOM
        replies.picked()
        work.pass()
        assertFalse(prefs.speakerAnswersFirst)
        assertEquals(setOf(BEDROOM), link.followed.map { it.entityId }.toSet())
        assertEquals(ReplySpeaker.Status.NOT_FOUND, replies.status)
        prefs.replySpeaker = ""
        replies.picked()
        work.pass()
        assertTrue(link.followed.isEmpty())
        assertEquals(ReplySpeaker.Status.PANEL, replies.status)
    }

    private companion object {
        const val KITCHEN = "media_player.kitchen"
        const val BEDROOM = "media_player.bedroom"
        const val URL = "https://ha.example/api/tts_proxy/abc.mp3"
        const val QUESTION = "recorder.get_statistics"
        const val PLAY = "media_player.play_media"
        const val STOP = "media_player.media_stop"
    }
}
