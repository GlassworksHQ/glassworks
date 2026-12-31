package dev.glassworks.voice

/**
 * Plays audio URLs one after another: the Assist response (TTS) and announcements. The app supplies it
 * ([VoiceAssistantController] takes one), so the app decides which output and player to use.
 */
public interface UrlPlayer {
    /** Plays [urls] in order. [onDone] runs once when they finished (true), failed or were stopped (false). */
    public fun play(urls: List<String>, onDone: (Boolean) -> Unit)

    /**
     * Plays the assistant's reply to a voice command at [url]. [onDone] runs once with how it ended. The same as [play] unless
     * the app sends replies somewhere else, such as a speaker in the room: then it may not know when the sound is over
     * ([ReplyEnd.UNSURE]). Announcements always go to [play].
     */
    public fun playReply(url: String, onDone: (ReplyEnd) -> Unit): Unit = play(listOf(url)) { onDone(if (it) ReplyEnd.QUIET else ReplyEnd.FAILED) }

    /**
     * Whether [playReply] may get an address that Home Assistant is still adding sound to, so long replies start sooner. False:
     * only once the whole reply is ready. Asked for each reply.
     */
    public val streamsReplies: Boolean get() = true

    /** Stops playing; the pending [play]'s or [playReply]'s `onDone` runs, with false or [ReplyEnd.FAILED]. */
    public fun stop()
}

/** How a reply ended ([UrlPlayer.playReply]). It decides whether the microphone may open for the answer to a question. */
public enum class ReplyEnd {
    /** All of it was played, and nothing sounds any more: the panel may listen. */
    QUIET,

    /**
     * It was played, or may have been, but it may still sound. The microphone stays closed. After a question the person can go on
     * with [VoiceAssistantController.answerQuestion].
     */
    UNSURE,

    /** It failed or was stopped. The conversation is over. */
    FAILED,
}
