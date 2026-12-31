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
            if (closed) return {}
            val t = Task(now + ms, count++, block)
            tasks += t
            return { tasks -= t }
        }
        /** What blocks runs only when [run] lets it, as a slow download would. */
        var slow = false
        private val asides = ArrayList<() -> Unit>()
        override fun aside(block: () -> Unit) { if (slow) asides += block else post(block) }
        fun run() { asides.toList().also { asides.clear() }.forEach { it() }; pass() }
        private var closed = false
        override fun close(last: () -> Unit) { pass(); last(); tasks.clear(); closed = true }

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
    private var loads = 0
    private var broken: Throwable? = null
    private val replies = ReplySpeaker(link, panel, prefs, own = { setOf("02:00:00:00:00:01", MUSIC_ID) }, load = {
        object : ReplyLoad {
            private var file: File? = null
            private var closed = false
            override fun get(): LoadedReply? {
                loads++
                broken?.let { throw it }
                if (closed) return null
                return length?.let { ms -> LoadedReply(File.createTempFile("reply", null).also { files += it; file = it }, ms) }
            }
            override fun close() { closed = true; file?.delete() }
        }
    }, changed = {}, work = work)

    private fun state(value: String, attribute: String? = null, entity: String = KITCHEN) {
        link.listener!!.state(HomeAssistantState(HomeAssistantStateId(entity, attribute), value))
        work.pass()
    }

    private fun players(vararg p: String) = HomeAssistantActionResult(true, "", """{"response": [${p.joinToString()}]}""")
    /** ESPHome's own player of a panel. */
    private fun player(id: String, name: String = "Kitchen", mac: String = "02:00:00:00:00:02", area: String = "") =
        other(id, name, area = area, model = "Wall panel (Glassworks)", ids = listOf(mac), esphome = true)
    /** Any other player, such as a Sonos. */
    private fun other(
        id: String, name: String = "Kitchen", area: String = "", model: String = "One", ids: List<String> = listOf("RINCON_1"),
        features: Long = PLAYS or ANNOUNCES, members: List<String> = emptyList(), esphome: Boolean = false,
    ) = """["$id", "$name", "$area", $esphome, "$model", [${ids.joinToString { "\"$it\"" }}], $features, [${members.joinToString { "\"$it\"" }}]]"""

    /** Voice is on, Home Assistant is connected, and the kitchen's panel is picked. */
    private fun ready(state: String = "idle", list: HomeAssistantActionResult = players(player(KITCHEN))) {
        prefs.replySpeaker = KITCHEN
        replies.start()
        link.listener!!.available(true)
        work.pass()
        link.answer(QUESTION, list)
        state("${PLAYS or ANNOUNCES}", "supported_features")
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
        assertEquals("it answers before the sound is over", KITCHEN, prefs.answersFirst)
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
        state("$PLAYS", "supported_features")
        assertEquals("it can still be used once it is quiet", ReplySpeaker.Status.READY, replies.status)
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
        work.slow = true
        reply()
        assertTrue("it is on its way", replies.speaking)
        replies.stop()
        work.pass()
        assertEquals(listOf(ReplyEnd.FAILED), ends)
        work.run() // the download comes in after all
        assertEquals(1, loads)
        work.pass(20_000)
        assertEquals(0, link.count(PLAY))
        assertTrue(panel.played.isEmpty())
        assertEquals(1, ends.size)
        assertTrue("it was told to stop", files.isEmpty())
    }

    @Test fun aReplyThatLoadsTooLongIsSaidByThePanel() {
        ready()
        work.slow = true
        reply()
        work.pass(14_999)
        assertTrue(panel.played.isEmpty())
        work.pass(1)
        assertEquals("from its address", listOf(URL), panel.played)
        work.run()
        assertEquals("the late file changes nothing", 0, link.count(PLAY))
        assertFalse(files.any { it.exists() })
        panel.done!!(true)
        work.pass()
        assertEquals("the speaker wasn't asked", listOf(ReplyEnd.QUIET), ends)
    }

    @Test fun aLoadThatBreaksIsSaidByThePanel() {
        for (why in listOf(java.io.IOException("no space left"), OutOfMemoryError())) {
            broken = why
            ends.clear()
            panel.played.clear()
            ready()
            reply()
            assertEquals("$why", listOf(URL), panel.played)
            panel.done!!(true)
            work.pass()
            assertEquals("$why", listOf(ReplyEnd.QUIET), ends)
        }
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

    @Test fun anyPlayerGetsTheReplyAndOnlyATestedKindOpensTheMicrophone() {
        // The last one is another panel as Music Assistant has it: the same model, but not the player that was tested.
        for (kind in listOf(other(KITCHEN), other(KITCHEN, model = "Voice PE", esphome = true), other(KITCHEN, model = "Wall panel (Glassworks)"))) {
            val before = link.count(PLAY)
            ends.clear()
            ready(list = players(kind))
            assertEquals(kind, ReplySpeaker.Status.READY, replies.status)
            assertFalse(kind, replies.listens)
            reply()
            assertEquals(kind, before + 1, link.count(PLAY))
            accept()
            state("playing")
            work.pass(4_000)
            state("idle")
            work.pass(1_000)
            assertEquals("it looks quiet: $kind", listOf(ReplyEnd.UNSURE), ends)
            // It may have said so too early, so what the panel says itself next opens nothing either.
            state("unavailable")
            reply()
            panel.done!!(true)
            work.pass()
            assertEquals("the next one on the panel: $kind", ReplyEnd.UNSURE, ends.last())
            state("idle")
            reply()
            accept()
            work.pass(5_000)
            assertEquals("only over: $kind", ReplyEnd.UNSURE, ends.last())
            reply()
            accept(success = false)
            panel.done!!(true)
            work.pass()
            assertEquals("the panel had to say it: $kind", ReplyEnd.UNSURE, ends.last())
            assertEquals(4, ends.size)
        }
        link.answer(QUESTION, players(player(KITCHEN)))
        work.pass()
        assertTrue("a Glassworks panel's own player", replies.listens)
    }

    @Test fun aStoppedReplyOnAnUntestedKindStaysLateEvenIfItSeemsToEnd() {
        ready(list = players(other(KITCHEN)))
        reply()
        accept()
        state("playing")
        replies.stop()
        work.pass()
        state("idle")
        work.pass(1_000)
        state("unavailable")
        reply()
        panel.done!!(true)
        work.pass()
        assertEquals(listOf(ReplyEnd.FAILED, ReplyEnd.UNSURE), ends)
    }

    @Test fun aPlayerThatTakesNoMediaIsNotOfferedAndSaysSo() {
        ready(list = players(other(KITCHEN, features = ANNOUNCES), other(BEDROOM, "Bedroom")))
        state("$ANNOUNCES", "supported_features")
        assertEquals(ReplySpeaker.Status.CANNOT_PLAY, replies.status)
        assertTrue(replies.streamsReplies)
        assertEquals(listOf(BEDROOM to "Bedroom"), replies.speakers)
        assertEquals("its name is known all the same", "Kitchen", replies.name(KITCHEN))
        state("$PLAYS", "supported_features")
        assertEquals("some only take media while they are on", ReplySpeaker.Status.READY, replies.status)
    }

    @Test fun aReplyNeverComesBackToThisPanel() {
        val own = player(OWN, mac = "02:00:00:00:00:01")
        val mine = mapOf(
            "its own player" to players(player(KITCHEN, mac = "020000000001")),
            "in Music Assistant, by its ID there" to players(other(KITCHEN, ids = listOf(MUSIC_ID))),
            "in Music Assistant, by its MAC" to players(other(KITCHEN, ids = listOf("up020000000001"))),
            "a group with it" to players(own, other(KITCHEN, members = listOf(BEDROOM, OWN))),
            "a group in a group" to players(own, other(KITCHEN, members = listOf(BEDROOM)), other(BEDROOM, members = listOf(KITCHEN, OWN))),
        )
        for ((what, list) in mine) {
            ready(list = list)
            assertEquals(what, ReplySpeaker.Status.OWN, replies.status)
            assertTrue(what, replies.streamsReplies)
            assertTrue("$what isn't offered either", replies.speakers.isEmpty())
        }
        ready(list = players(own, other(KITCHEN), other(BEDROOM, "Bedroom", members = listOf(BEDROOM, KITCHEN))))
        assertEquals("others do play", ReplySpeaker.Status.READY, replies.status)
        assertEquals(listOf(BEDROOM, KITCHEN), replies.speakers.map { it.first })
        for (attribute in listOf("group_members", "entity_id", "active_child")) {
            state("['$BEDROOM', '$OWN']", attribute)
            assertEquals("the panel joins it later: $attribute", ReplySpeaker.Status.OWN, replies.status)
            state("None", attribute)
            assertEquals("and leaves", ReplySpeaker.Status.READY, replies.status)
        }
        // This panel's player in Music Assistant may be there only since the list.
        val asked = link.count(QUESTION)
        state("['media_player.new']", "group_members")
        assertEquals(asked + 1, link.count(QUESTION))
        link.answer(QUESTION, players(other(KITCHEN), other("media_player.new", ids = listOf(MUSIC_ID))))
        work.pass()
        assertEquals(ReplySpeaker.Status.OWN, replies.status)
    }

    @Test fun aListHomeAssistantCannotGiveKeepsRepliesHere() {
        ready(list = HomeAssistantActionResult(false, "Action recorder.get_statistics not found"))
        assertEquals("it could be this panel's own player", ReplySpeaker.Status.NOT_LISTED, replies.status)
        assertTrue(replies.streamsReplies)
        var how: ReplySpeaker.Status? = null
        replies.find { how = it }
        work.pass()
        link.answer(QUESTION, HomeAssistantActionResult(true, "", """{"response": "no list"}"""))
        work.pass()
        assertEquals(ReplySpeaker.Status.NOT_LISTED, how)
        link.answer(QUESTION, players(player(KITCHEN)))
        work.pass()
        assertEquals(ReplySpeaker.Status.READY, replies.status)
        state("unavailable")
        assertEquals(ReplySpeaker.Status.UNAVAILABLE, replies.status)
        assertTrue(replies.streamsReplies)
    }

    @Test fun aPlayerThatIsNewSinceTheListIsAskedFor() {
        ready()
        prefs.replySpeaker = BEDROOM
        replies.picked()
        work.pass()
        val asked = link.count(QUESTION)
        state("$PLAYS", "supported_features", BEDROOM)
        state("idle", entity = BEDROOM)
        assertEquals("whose it is isn't known", asked + 1, link.count(QUESTION))
        assertEquals(ReplySpeaker.Status.ASKING, replies.status)
        assertTrue(replies.streamsReplies)
        link.answer(QUESTION, players(player(KITCHEN), other(BEDROOM, "Bedroom")))
        work.pass()
        assertEquals(ReplySpeaker.Status.READY, replies.status)
    }

    @Test fun aPlayerThatIsRemovedIsNotFound() {
        ready()
        state("None") // Home Assistant 2026.12 says this for what is gone
        assertEquals(ReplySpeaker.Status.NOT_FOUND, replies.status)
        assertTrue(replies.streamsReplies)
        state("idle")
        assertEquals("back again", ReplySpeaker.Status.READY, replies.status)
    }

    @Test fun manyPlayersComeByNameAndTwoAlikeAreToldApart() {
        ready(list = players(
            other("media_player.z", "Zoë"), other("media_player.o", "Öle"), other("media_player.a", "attic"),
            other("media_player.s1", "Speaker", "Living room"), other("media_player.s2", "speaker", "Office"),
            other("media_player.t1", "TV", "Den"), other("media_player.t2", "TV", "Den"), player(KITCHEN),
        ))
        assertEquals(
            listOf("attic", "Kitchen", "Öle", "Speaker (Living room)", "speaker (Office)", "TV (media_player.t1)", "TV (media_player.t2)", "Zoë"),
            replies.speakers.map { it.second },
        )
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
        link.answer(QUESTION, players(player(KITCHEN), other(BEDROOM, "Bedroom"), player(OWN, mac = "020000000001")))
        work.pass()
        assertEquals(ReplySpeaker.Status.READY, how)
        assertEquals("by name", listOf("Bedroom", "Kitchen"), replies.speakers.map { it.second })
        assertEquals("nobody picked one yet", ReplySpeaker.Status.PANEL, replies.status)
    }

    @Test fun anotherSpeakerBetweenRepliesStartsAfresh() {
        ready()
        prefs.answersFirst = KITCHEN
        pickAnother()
        assertEquals("", prefs.answersFirst)
        assertEquals(setOf(BEDROOM), link.followed.map { it.entityId }.toSet())
        assertEquals(ReplySpeaker.Status.NOT_FOUND, replies.status)
        prefs.replySpeaker = ""
        replies.picked()
        work.pass()
        assertTrue(link.followed.isEmpty())
        assertEquals(ReplySpeaker.Status.PANEL, replies.status)
    }

    /** The kitchen has the reply, and somebody picks the bedroom's. */
    private fun pickAnother() {
        prefs.replySpeaker = BEDROOM
        replies.picked()
        work.pass()
    }

    @Test fun anotherPickDuringAReplyEndsItAndNeverHearsTheNewSpeakerForTheOldOne() {
        ready(list = players(player(KITCHEN), player(BEDROOM, "Bedroom")))
        reply()
        accept()
        state("playing")
        work.pass(4_000)
        pickAnother()
        assertEquals(listOf(ReplyEnd.FAILED), ends)
        assertEquals("the one that talks is stopped", mapOf("entity_id" to KITCHEN), link.calls.last { it.action == STOP }.data)
        assertEquals(1, link.count(STOP))
        state("$PLAYS", "supported_features", BEDROOM)
        state("idle", entity = BEDROOM)
        work.pass(20_000)
        assertEquals("the bedroom's silence says nothing about the kitchen", 1, ends.size)
        // The kitchen may still talk: the bedroom's own start and stop don't change that.
        state("playing", entity = BEDROOM)
        state("idle", entity = BEDROOM)
        work.pass(1_000)
        state("unavailable", entity = BEDROOM)
        reply()
        panel.done!!(true)
        work.pass()
        assertEquals(ReplyEnd.UNSURE, ends.last())
    }

    @Test fun anotherPickWhileAReplyLoadsHasThePanelSayIt() {
        ready(list = players(player(KITCHEN), player(BEDROOM, "Bedroom")))
        work.slow = true
        reply()
        pickAnother()
        state("$PLAYS", "supported_features", BEDROOM)
        state("idle", entity = BEDROOM)
        work.run()
        assertEquals("neither speaker was asked", 0, link.count(PLAY))
        assertEquals(1, panel.played.size)
        panel.done!!(true)
        work.pass()
        assertEquals(listOf(ReplyEnd.QUIET), ends)
    }

    /** A HomePod: it answers after the sound, and at once when somebody stops it. */
    @Test fun afterAReplyWasStoppedTheNextLongOneIsLeftToTheSpeaker() {
        length = 10_000
        ready()
        reply()
        work.pass(1_500)
        accept()
        assertEquals("it was stopped", "", prefs.answersFirst)
        work.pass(11_000)
        for (n in 1..2) {
            reply()
            work.pass(10_600)
            assertTrue("reply $n: the speaker still says it", panel.played.isEmpty())
            accept()
            work.pass(11_000)
        }
        assertEquals(listOf(ReplyEnd.UNSURE, ReplyEnd.UNSURE, ReplyEnd.UNSURE), ends)
        assertEquals(0, link.count(STOP))
    }

    /** Stopped so soon that it looks like a speaker that answers first. */
    @Test fun aLateAnswerPutsItRightEvenAfterThePanelSaidTheReply() {
        length = 10_000
        ready()
        reply()
        work.pass(600)
        accept()
        assertEquals(KITCHEN, prefs.answersFirst)
        work.pass(11_000)
        reply()
        work.pass(8_000)
        assertEquals("taken for a missing answer", 1, panel.played.size)
        work.pass(100)
        accept() // as the panel stopped it
        assertEquals("", prefs.answersFirst)
        panel.done!!(true)
        work.pass()
        reply()
        work.pass(10_600)
        assertEquals("the speaker still says it", 1, panel.played.size)
    }

    @Test fun aReplyThePanelStoppedItselfTeachesNothing() {
        ready()
        reply()
        work.pass(400)
        replies.stop()
        work.pass(100)
        accept()
        assertEquals("", prefs.answersFirst)
    }

    @Test fun whatOneSpeakerDoesIsNotRememberedForTheNext() {
        ready(list = players(player(KITCHEN), player(BEDROOM, "Bedroom")))
        reply()
        prefs.replySpeaker = BEDROOM // stored, and the pane hasn't said so yet
        accept()
        assertEquals("under its own name", KITCHEN, prefs.answersFirst)
    }

    @Test fun afterClosingNothingRunsAndNothingIsLeft() {
        ready()
        work.slow = true
        reply()
        replies.close()
        work.pass()
        work.run()
        work.pass(120_000)
        assertEquals(0, link.count(PLAY))
        assertTrue(panel.played.isEmpty())
        assertFalse(files.any { it.exists() })
    }

    @Test fun theRealThreadRunsWhatIsDueAndDropsTheRestWhenItCloses() {
        val thread = ReplyThread()
        val ran = java.util.Collections.synchronizedList(ArrayList<String>())
        val last = java.util.concurrent.CountDownLatch(1)
        thread.post { ran += "due" }
        thread.after(100) { ran += "later" }
        thread.close { ran += "last"; last.countDown() }
        thread.post { ran += "too late" }
        assertTrue(last.await(5, java.util.concurrent.TimeUnit.SECONDS))
        Thread.sleep(300)
        assertEquals(listOf("due", "last"), ran.toList())
    }

    private companion object {
        const val PLAYS = 512L
        const val ANNOUNCES = 1L shl 20
        const val OWN = "media_player.own"
        const val MUSIC_ID = "q83vEjRWeJASNFZ4kBI0VniQEjRWeJASNFZ4kBI0Vng"
        const val KITCHEN = "media_player.kitchen"
        const val BEDROOM = "media_player.bedroom"
        const val URL = "https://ha.example/api/tts_proxy/abc.mp3"
        const val QUESTION = "recorder.get_statistics"
        const val PLAY = "media_player.play_media"
        const val STOP = "media_player.media_stop"
    }
}
