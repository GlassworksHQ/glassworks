/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

/**
 * One reply on a speaker of Home Assistant's, from the call to its end (docs/design/voice/replies-on-a-speaker.md). It hears
 * what Home Assistant says and answers one question: if nothing more is heard, when is this over, and how ([outlook])?
 *
 * That the reply is over may be a guess. That the speaker is quiet may not, because it opens the microphone. So [End.QUIET]
 * needs all of it, in this order: quiet before the call, `playing` after it, for the reply's length, then stopped for [QUIET_MS].
 * Not every player says what it plays, so one that plays for much longer than the reply is played something else, or more.
 *
 * Pure: the caller brings the times, in ms on one clock. Not thread-safe.
 *
 * @param length how long the reply is
 * @param calledAt when Home Assistant was asked to play it
 * @param stateBefore the player's state when the reply was sent, or null before its first report
 * @param answersFirst this player is known to answer before the sound is over, so a missing answer shows sooner
 * @param answeredEarly it did that lately, if only because somebody stopped the reply, so an answer doesn't show the end
 * @param after what the person picked for this speaker. With anything but a tap, [End.CHOSEN] says when that is reached
 * @param ours whether what the player says it plays is this reply
 */
internal class SpeakerReply(
    private val length: Long,
    private val calledAt: Long,
    stateBefore: String?,
    private val answersFirst: Boolean,
    private val after: AfterQuestion = AfterQuestion.TAP,
    private val answeredEarly: Boolean = false,
    private val ours: (String) -> Boolean,
) {
    enum class End {
        /** It was played, and the speaker is quiet. */
        QUIET,

        /** What the person picked ([AfterQuestion]) says that it is over. The extra wait comes after it. */
        CHOSEN,

        /** It should be over. The speaker may still talk. */
        OVER,

        /** The speaker didn't take it. The panel says it, and doesn't listen after: the speaker may still start. */
        SPEAK_HERE,
    }

    private val wait = if (answersFirst) KNOWN_WAIT_MS else length + WAIT_MS
    private var answeredAt: Long? = null
    private var failed = false
    private var lost = false
    private var buffering = false
    private var playingAt: Long? = null
    private var stoppedAt: Long? = null

    /** A new playing report can rule out a fallback even when the player never reported being quiet. */
    val followPlayback = !busy(stateBefore)
    private val quietBefore = stateBefore in AT_REST

    /** Nothing has happened that speaks against [End.QUIET]. */
    private var sure = quietBefore

    /** Something else played, or nobody knows. A stop halfway isn't that: then nobody talks. */
    private var odd = !quietBefore

    /** What the player has said it plays since the call. It can say so before it says `playing`. */
    private var showing = ""

    /** The player answered sooner than the reply is long, so its answer isn't the end of it. */
    var answeredFirst = false
        private set

    /** Home Assistant answered the call. */
    fun answered(success: Boolean, at: Long) {
        if (lost) return
        if (!success) { failed = true; return }
        answeredAt = at
        answeredFirst = at - calledAt < length
    }

    /** The player's state, as Home Assistant has it now. */
    fun state(value: String, at: Long) {
        if (!followPlayback || lost) return // with music before, `playing` says nothing about the reply
        buffering = value == BUFFERING
        val started = playingAt
        when {
            value == PLAYING -> when {
                started == null -> { playingAt = at; if (showing.isNotEmpty() && !ours(showing)) unclear() }
                stoppedAt != null -> { stoppedAt = null; unclear() } // something else, or the rest of it
            }
            started == null -> if (value != BUFFERING && value !in AT_REST) odd = true // else loading, or what it said before the call
            stoppedAt != null -> if (value !in AT_REST) unclear()
            value == BUFFERING -> unclear() // a gap, so its length says nothing
            else -> {
                stoppedAt = at
                if (at - started > length + LATE_MS || value !in AT_REST) unclear()
                if (at - started < length - EARLY_MS) sure = false
            }
        }
    }

    /** What the player says it plays (`media_content_id`), not logged or kept. */
    fun content(value: String) {
        showing = value
        if (playingAt != null && stoppedAt == null && value.isNotEmpty() && !ours(value)) unclear()
    }

    private fun unclear() {
        sure = false
        odd = true
    }

    /** The connection to Home Assistant is gone. What was asked for goes on over there, and nobody tells. */
    fun lost() {
        lost = true
        unclear()
    }

    /** When and how this ends if nothing more is heard. It has ended once that time is here. */
    fun outlook(): Pair<Long, End> {
        if (failed) return calledAt to End.SPEAK_HERE
        chosen()?.let { return it to End.CHOSEN }
        val start = playingAt ?: answeredAt
        val stopped = stoppedAt
        return when {
            start == null -> if (lost) calledAt + length + SPARE_MS to End.OVER else calledAt + wait to End.SPEAK_HERE
            sure && stopped != null -> stopped + QUIET_MS to End.QUIET
            playingAt != null && stopped == null && !lost -> start + length + SPARE_MS + LONGER_MS to End.OVER
            else -> start + length + SPARE_MS to End.OVER
        }
    }

    /** When it is over by what the person picked, or null while that can't be said. */
    private fun chosen(): Long? {
        val played = playingAt
        val stopped = stoppedAt
        val answered = answeredAt
        return when {
            odd || buffering || played != null && stopped == null -> null // still loading or playing
            after == AfterQuestion.TAP -> null
            after == AfterQuestion.LENGTH -> (played ?: answered)?.let { maxOf(it + length, stopped ?: 0) }
            played != null -> stopped.takeIf { sure }
            // It never says `playing`, and it answers when it is done. One that has answered early was maybe only slow this time.
            else -> answered.takeIf { !answeredFirst && !answersFirst && !answeredEarly }
        }
    }

    companion object {
        const val PLAYING = "playing"
        const val BUFFERING = "buffering"

        fun busy(state: String?) = state == PLAYING || state == BUFFERING

        /** The states of a player that is there and makes no sound. */
        val AT_REST = setOf("idle", "off", "standby", "on", "paused")

        /** How much longer than the reply a call may take. Some players answer only after the sound. */
        const val WAIT_MS = 5_000L
        const val KNOWN_WAIT_MS = 8_000L

        /** After the reply's length, before the run is over. */
        const val SPARE_MS = 1_000L

        /** How long a player that still says `playing` moves the end. */
        const val LONGER_MS = 5_000L

        /** How long the player has to be stopped before the panel listens. Not measured on a real speaker yet. */
        const val QUIET_MS = 1_000L

        /** `playing` can reach the panel a little late and its end early, so it may look this much shorter than the reply is. */
        const val EARLY_MS = 250L

        /** It may look this much longer: players say `playing` while they still load the reply, and until their buffer is empty. */
        const val LATE_MS = 2_000L
    }
}
