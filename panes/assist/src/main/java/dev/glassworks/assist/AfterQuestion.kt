/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

/**
 * What the panel does after a question on a speaker whose end nobody has tested (`SpeakerCan.PLAY`). The person picks it for the
 * speaker they have, and it starts at [TAP] with every other one (docs/design/voice/replies-on-a-speaker.md).
 *
 * @property id what is stored
 * @property waitS the extra wait it starts with, in seconds. Not measured on a real speaker yet
 */
enum class AfterQuestion(val id: String, val waitS: Float) {
    /** The microphone stays closed until a tap or the wake word. */
    TAP("tap", 1f),

    /** Listens once the speaker shows that it is done, by its state or by a late answer. */
    DONE("done", 1f),

    /** Listens once the reply's length is over. The wait also has to cover how long the speaker takes to start. */
    LENGTH("length", 2f);

    companion object {
        /** The longest extra wait, in seconds. */
        const val MAX_WAIT_S = 5f
        fun of(id: String?) = entries.firstOrNull { it.id == id } ?: TAP
    }
}

/** The last reply a speaker said, for whoever sets the extra wait. In memory only, and nothing of what it said. */
internal class LastReply(
    /** How long it is. */
    val millis: Long,
    /** How long after it was sent to the speaker the panel listened by itself, or null if it didn't. */
    val listenedMs: Long? = null,
    /** The panel waited for the speaker's end ([AfterQuestion.DONE]) and never saw one. */
    val noEnd: Boolean = false,
)

/** Whether the microphone heard the end of the assistant's own reply. Pure. */
internal object OwnWords {
    /**
     * [heard] begins with the words that [reply] ends with, two at least. Somebody who answers "the bedroom light" says the
     * same, so this alone never throws an answer away.
     */
    fun endOf(reply: String, heard: String): Boolean {
        val said = words(reply)
        val got = words(heard)
        return (2..minOf(said.size, got.size)).any { said.takeLast(it) == got.take(it) }
    }

    private fun words(text: String) = text.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.isNotEmpty() }
}
